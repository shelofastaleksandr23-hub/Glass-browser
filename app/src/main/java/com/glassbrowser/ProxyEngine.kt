package com.glassbrowser

import android.content.Context
import android.os.Build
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
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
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

    private class HttpFail(val code: Int, val text: String) : Exception("HTTP $code")

    /** Клиенты, под которыми пробуем скачать подписку: провайдеры отдают формат по User-Agent. */
    private val agents = listOf("Happ/2.7.0/Android", "v2rayNG/1.9.39", "GlassBrowser/2.0")

    private fun hwid(ctx: Context): String {
        val prefs = ctx.getSharedPreferences("glass_store", Context.MODE_PRIVATE)
        var id = prefs.getString("hwid", null)
        if (id.isNullOrEmpty()) {
            id = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
            prefs.edit().putString("hwid", id).apply()
        }
        return id
    }

    private fun httpGet(ctx: Context, start: String, ua: String): String {
        var url = start
        repeat(6) {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("User-Agent", ua)
            conn.setRequestProperty("Accept", "*/*")
            conn.setRequestProperty("x-hwid", hwid(ctx))
            conn.setRequestProperty("x-device-os", "Android")
            conn.setRequestProperty("x-ver-os", Build.VERSION.RELEASE)
            conn.setRequestProperty("x-device-model", Build.MODEL)
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: throw HttpFail(code, "")
                    url = URL(URL(url), loc).toString()
                    return@repeat
                }
                if (code >= 400) {
                    val text = try {
                        conn.errorStream?.bufferedReader()?.use { it.readText() }?.trim()?.take(150) ?: ""
                    } catch (_: Exception) {
                        ""
                    }
                    throw HttpFail(code, text)
                }
                return conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("слишком много перенаправлений")
    }

    /**
     * Скачивает подписку и возвращает список серверов. Блокирующий вызов.
     * При неудаче бросает исключение с понятным описанием причины.
     */
    fun fetchSubscription(ctx: Context, url: String): List<Entry> {
        var lastError = "нет ответа"
        for (ua in agents) {
            try {
                val body = httpGet(ctx, url, ua)
                val list = parseList(body)
                if (list.isNotEmpty()) return list
                val head = body.trimStart()
                lastError = when {
                    head.startsWith("<") -> "сайт вернул веб-страницу вместо подписки (ссылка устарела или нужен другой клиент)"
                    head.startsWith("happ://") -> "подписка зашифрована (happ://crypt…), нужна обычная https-ссылка"
                    head.startsWith("{") || head.startsWith("[") -> "подписка в формате JSON, он пока не поддерживается"
                    body.contains("://") -> "в подписке нет поддерживаемых серверов (нужны vless, vmess, trojan, ss)"
                    else -> "ответ пустой или в неизвестном формате"
                }
            } catch (e: HttpFail) {
                lastError = "сервер ответил кодом ${e.code}" + if (e.text.isNotBlank()) ": ${e.text}" else ""
            } catch (_: UnknownHostException) {
                lastError = "не найден адрес сервера (нет интернета или адрес заблокирован)"
            } catch (_: SocketTimeoutException) {
                lastError = "сервер не отвечает (возможно, адрес заблокирован у твоего провайдера)"
            } catch (e: SSLException) {
                lastError = "ошибка защищённого соединения: ${e.message}"
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
            }
        }
        throw IllegalStateException(lastError)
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
