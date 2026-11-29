package com.glassbrowser

import android.content.Context
import android.util.Base64
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import go.Seq
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executor

/**
 * Встроенный прокси-клиент на ядре Xray. Ядро поднимает локальный http-прокси,
 * а весь трафик WebView направляется в него. Это прокси только для браузера,
 * а не VPN на всё устройство.
 */
object ProxyEngine {

    const val SOCKS_PORT = 10808
    const val HTTP_PORT = 10809

    private var controller: CoreController? = null
    private var envReady = false

    @Volatile
    var running: Boolean = false
        private set

    private val handler = object : CoreCallbackHandler {
        override fun startup(): Long = 0
        override fun shutdown(): Long = 0
        override fun onEmitStatus(code: Long, message: String?): Long = 0
    }

    private val direct = Executor { it.run() }

    private fun prepare(ctx: Context) {
        if (envReady) return
        val app = ctx.applicationContext
        Seq.setContext(app)
        val dir = File(app.filesDir, "xray")
        dir.mkdirs()
        for (name in listOf("geoip.dat", "geosite.dat")) {
            val target = File(dir, name)
            if (target.exists()) continue
            try {
                app.assets.open(name).use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            } catch (_: Exception) {
            }
        }
        Libv2ray.initCoreEnv(dir.absolutePath, "")
        envReady = true
    }

    /** Запуск ядра. Блокирующий: вызывать не из UI-потока. Возвращает текст ошибки или null. */
    fun start(ctx: Context, link: String): String? {
        stop()
        val parsed = LinkParser.parse(link) ?: return "Не удалось разобрать ссылку сервера"
        return try {
            prepare(ctx)
            val core = Libv2ray.newCoreController(handler)
            core.startLoop(LinkParser.buildConfig(parsed.outbound, SOCKS_PORT, HTTP_PORT), 0)
            controller = core
            running = true
            null
        } catch (e: Throwable) {
            controller = null
            running = false
            e.message ?: "Не удалось запустить ядро"
        }
    }

    fun stop() {
        try {
            controller?.stopLoop()
        } catch (_: Throwable) {
        }
        controller = null
        running = false
    }

    /** Задержка до сервера в мс или -1. Блокирующий вызов. */
    fun ping(ctx: Context, link: String): Long {
        val parsed = LinkParser.parse(link) ?: return -1
        return try {
            prepare(ctx)
            val cfg = LinkParser.buildConfig(parsed.outbound, SOCKS_PORT + 10, HTTP_PORT + 10)
            Libv2ray.measureOutboundDelay(cfg, "https://www.gstatic.com/generate_204")
        } catch (_: Throwable) {
            -1
        }
    }

    fun webViewProxySupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)

    /** Включает или выключает проксирование всех WebView через локальный порт ядра. */
    fun applyToWebView(on: Boolean, done: () -> Unit) {
        if (!webViewProxySupported()) {
            done()
            return
        }
        val ctl = ProxyController.getInstance()
        if (on) {
            val cfg = ProxyConfig.Builder()
                .addProxyRule("http://127.0.0.1:$HTTP_PORT")
                .addBypassRule("<local>")
                .build()
            ctl.setProxyOverride(cfg, direct) { done() }
        } else {
            ctl.clearProxyOverride(direct) { done() }
        }
    }

    // ------------------------------------------------------------------
    // Подписки
    // ------------------------------------------------------------------

    /** Скачивает подписку и возвращает список серверов. Блокирующий вызов. */
    fun fetchSubscription(url: String): List<Entry> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.setRequestProperty("User-Agent", "GlassBrowser/2.0")
        val body = try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        return parseList(body)
    }

    /** Принимает текст со ссылками (по одной в строке) или всё в base64. */
    fun parseList(text: String): List<Entry> {
        var content = text.trim()
        if (!content.contains("://")) {
            content = try {
                var t = content.replace('-', '+').replace('_', '/').replace("\n", "").replace("\r", "")
                while (t.length % 4 != 0) t += "="
                String(Base64.decode(t, Base64.DEFAULT))
            } catch (_: Exception) {
                content
            }
        }
        val out = mutableListOf<Entry>()
        val now = System.currentTimeMillis()
        for (line in content.lines()) {
            val l = line.trim()
            if (!LinkParser.isLink(l)) continue
            val p = LinkParser.parse(l) ?: continue
            out.add(Entry(p.name, l, now))
        }
        return out
    }
}
