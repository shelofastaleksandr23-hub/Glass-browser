package com.glassbrowser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Фон браузера: тёмное небо, неоново-фиолетовые стеклянные фигуры со светящимися
 * краями, бликами и падающий снег. Если задана картинка (wallpaper), рисуется она
 * и снег поверх неё.
 */
class GlassSnowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var snowEnabled: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    /** false — кадр замирает (когда открыта обычная страница, чтобы не тратить батарею). */
    var animating: Boolean = true
        set(value) {
            field = value
            lastNanos = 0L
            invalidate()
        }

    /** 0 — стеклянные фигуры на чёрном, 1 — чистый чёрный, 2 — своя картинка. */
    var bgMode: Int = 0
        set(value) {
            field = value
            invalidate()
        }

    /** true — рисуем только снег на прозрачном фоне (поверх страниц). */
    var overlayMode: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    /** 0 — мало, 1 — средне, 2 — много. */
    var snowLevel: Int = 1
        set(value) {
            field = value.coerceIn(0, 2)
            invalidate()
        }

    var wallpaper: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    private class Flake(
        var x: Float,
        var y: Float,
        val r: Float,
        val speed: Float,
        val phase: Float,
        val sway: Float,
        val alpha: Int
    )

    private class GlassShape(
        val kind: Int,
        val cx: Float,
        val cy: Float,
        val size: Float,
        val rot0: Float,
        val rotSpeed: Float,
        val dx: Float,
        val dy: Float,
        val phase: Float,
        val tone: Int
    ) {
        var path: Path = Path()
        var fill: Shader? = null
        var radius: Float = 0f
    }

    private val density = resources.displayMetrics.density
    private val rnd = Random(7)
    private var windowVisible = true
    private var lastNanos = 0L
    private var time = 0f

    private val neon = intArrayOf(
        Color.rgb(178, 107, 255),
        Color.rgb(228, 80, 255),
        Color.rgb(112, 132, 255)
    )

    // толщина (dp) и прозрачность слоёв свечения
    private val glowSteps = listOf(14f to 22, 8f to 44, 4f to 90, 2f to 170)

    private val shapes = listOf(
        GlassShape(0, .22f, .20f, .20f, 15f, 6f, .03f, .02f, 0.0f, 0),
        GlassShape(1, .82f, .30f, .17f, 40f, -5f, .02f, .03f, 1.7f, 1),
        GlassShape(2, .70f, .74f, .24f, 0f, 3f, .03f, .025f, 3.1f, 2),
        GlassShape(3, .18f, .70f, .15f, 25f, -8f, .025f, .03f, 4.4f, 0),
        GlassShape(4, .50f, .46f, .11f, 60f, 10f, .02f, .02f, 5.2f, 1),
        GlassShape(0, .90f, .88f, .10f, 10f, -4f, .02f, .02f, 2.2f, 2)
    )

    private var flakes: List<Flake> = emptyList()

    private val bgPaint = Paint()
    private val auroraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var aurora1: Shader? = null
    private var aurora2: Shader? = null
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(210, 255, 255, 255)
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val flakePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val groundPaint = Paint()
    private val dimPaint = Paint().apply { color = Color.argb(110, 5, 2, 14) }
    private val wallRect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        val wf = w.toFloat()
        val hf = h.toFloat()

        bgPaint.color = Color.BLACK
        val big = max(wf, hf)
        aurora1 = RadialGradient(
            0f, 0f, big * .75f,
            Color.argb(120, 150, 70, 255), Color.argb(0, 150, 70, 255),
            Shader.TileMode.CLAMP
        )
        aurora2 = RadialGradient(
            0f, 0f, big * .6f,
            Color.argb(90, 230, 60, 200), Color.argb(0, 230, 60, 200),
            Shader.TileMode.CLAMP
        )
        groundPaint.shader = LinearGradient(
            0f, hf * .88f, 0f, hf,
            Color.argb(0, 235, 225, 255), Color.argb(70, 235, 225, 255),
            Shader.TileMode.CLAMP
        )

        val m = min(wf, hf)
        for (s in shapes) {
            val r = s.size * m
            val c = neon[s.tone]
            s.radius = r
            s.path = makePath(s.kind, r)
            s.fill = LinearGradient(
                -r, -r, r, r,
                intArrayOf(
                    Color.argb(120, 255, 255, 255),
                    Color.argb(85, Color.red(c), Color.green(c), Color.blue(c)),
                    Color.argb(45, 60, 20, 140)
                ),
                floatArrayOf(0f, .5f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        flakes = List(FLAKE_COUNT) {
            Flake(
                rnd.nextFloat() * wf,
                rnd.nextFloat() * hf,
                (1f + rnd.nextFloat() * 2.8f) * density,
                (16f + rnd.nextFloat() * 44f) * density,
                rnd.nextFloat() * 6.28f,
                (6f + rnd.nextFloat() * 14f) * density,
                110 + rnd.nextInt(140)
            )
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == VISIBLE
        if (windowVisible) {
            lastNanos = 0L
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val now = System.nanoTime()
        val dt = if (lastNanos == 0L) 0f else min((now - lastNanos) / 1_000_000_000f, 0.05f)
        lastNanos = now
        if (animating) time += dt

        if (overlayMode) {
            if (snowEnabled) drawSnow(canvas, w, h, if (animating) dt else 0f)
            if (animating && windowVisible) postInvalidateOnAnimation()
            return
        }

        val wp = if (bgMode == 2) wallpaper else null
        if (wp != null) {
            val scale = max(w / wp.width, h / wp.height)
            val dw = wp.width * scale
            val dh = wp.height * scale
            wallRect.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
            canvas.drawBitmap(wp, null, wallRect, null)
            canvas.drawRect(0f, 0f, w, h, dimPaint)
        } else {
            canvas.drawRect(0f, 0f, w, h, bgPaint)
            if (bgMode == 0) for (s in shapes) drawShape(canvas, s, w, h)
        }

        if (bgMode != 1) canvas.drawRect(0f, h * .88f, w, h, groundPaint)
        if (snowEnabled) drawSnow(canvas, w, h, if (animating) dt else 0f)

        if (animating && windowVisible) postInvalidateOnAnimation()
    }

    private fun drawAurora(canvas: Canvas, w: Float, h: Float) {
        val a1 = aurora1 ?: return
        val a2 = aurora2 ?: return
        val big = max(w, h)

        auroraPaint.shader = a1
        canvas.save()
        canvas.translate(w * (.25f + .08f * sin(time * .15f)), h * (.2f + .06f * cos(time * .12f)))
        canvas.drawCircle(0f, 0f, big * .75f, auroraPaint)
        canvas.restore()

        auroraPaint.shader = a2
        canvas.save()
        canvas.translate(w * (.8f + .07f * cos(time * .1f)), h * (.8f + .05f * sin(time * .14f)))
        canvas.drawCircle(0f, 0f, big * .6f, auroraPaint)
        canvas.restore()
    }

    private fun drawShape(canvas: Canvas, s: GlassShape, w: Float, h: Float) {
        val cx = (s.cx + sin(time * .3f + s.phase) * s.dx) * w
        val cy = (s.cy + cos(time * .25f + s.phase) * s.dy) * h
        val r = s.radius
        val c = neon[s.tone]

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(s.rot0 + s.rotSpeed * time)

        // неоновое свечение по краям
        for ((widthDp, alpha) in glowSteps) {
            glowPaint.color = Color.argb(alpha, Color.red(c), Color.green(c), Color.blue(c))
            glowPaint.strokeWidth = widthDp * density
            canvas.drawPath(s.path, glowPaint)
        }

        // стеклянная заливка и светлая кромка
        fillPaint.shader = s.fill
        canvas.drawPath(s.path, fillPaint)
        edgePaint.strokeWidth = 1.4f * density
        canvas.drawPath(s.path, edgePaint)

        // блик, скользящий по стеклу, и яркая точка
        canvas.save()
        canvas.clipPath(s.path)
        canvas.rotate(-28f)
        val bandY = -r * .1f + sin(time * .6f + s.phase) * r * .5f
        sheenPaint.color = Color.argb(46, 255, 255, 255)
        canvas.drawRect(-r * 2f, bandY, r * 2f, bandY + r * .28f, sheenPaint)
        canvas.restore()

        canvas.save()
        canvas.clipPath(s.path)
        sheenPaint.color = Color.argb(190, 255, 255, 255)
        canvas.drawCircle(-r * .42f, -r * .46f, r * .05f + density, sheenPaint)
        canvas.restore()

        canvas.restore()
    }

    private fun drawSnow(canvas: Canvas, w: Float, h: Float, dt: Float) {
        val limit = min(flakes.size, SNOW_COUNTS[snowLevel])
        for (i in 0 until limit) {
            val f = flakes[i]
            f.y += f.speed * dt
            if (f.y - f.r > h) {
                f.y = -f.r * 2f
                f.x = rnd.nextFloat() * w
            }
            val x = f.x + sin(time * .8f + f.phase) * f.sway
            if (f.r > 2.4f * density) {
                flakePaint.alpha = f.alpha / 4
                canvas.drawCircle(x, f.y, f.r * 2.2f, flakePaint)
            }
            flakePaint.alpha = f.alpha
            canvas.drawCircle(x, f.y, f.r, flakePaint)
        }
    }

    private fun makePath(kind: Int, r: Float): Path {
        val p = Path()
        when (kind) {
            0 -> { // шестиугольник
                for (i in 0 until 6) {
                    val a = (PI / 3 * i - PI / 6).toFloat()
                    val x = cos(a) * r
                    val y = sin(a) * r
                    if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                }
                p.close()
            }
            1 -> { // ромб
                p.moveTo(0f, -r)
                p.lineTo(r * .75f, 0f)
                p.lineTo(0f, r)
                p.lineTo(-r * .75f, 0f)
                p.close()
            }
            2 -> p.addCircle(0f, 0f, r, Path.Direction.CW)
            3 -> p.addRoundRect(-r * .8f, -r * .8f, r * .8f, r * .8f, r * .3f, r * .3f, Path.Direction.CW)
            else -> { // треугольник
                for (i in 0 until 3) {
                    val a = (-PI / 2 + i * 2 * PI / 3).toFloat()
                    val x = cos(a) * r
                    val y = sin(a) * r
                    if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                }
                p.close()
            }
        }
        return p
    }

    companion object {
        private const val FLAKE_COUNT = 200
        private val SNOW_COUNTS = intArrayOf(50, 110, 200)
    }
}
