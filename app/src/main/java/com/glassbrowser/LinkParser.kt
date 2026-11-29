package com.glassbrowser

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

/** Разбор ссылок vless://, vmess://, trojan://, ss:// в конфиг ядра Xray. */
object LinkParser {

    class Parsed(val name: String, val outbound: JSONObject)

    private val SCHEMES = listOf("vless://", "vmess://", "trojan://", "ss://")

    fun isLink(s: String): Boolean = SCHEMES.any { s.trim().startsWith(it) }

    fun parse(raw: String): Parsed? {
        val link = raw.trim()
        return try {
            when {
                link.startsWith("vless://") -> vless(link)
                link.startsWith("vmess://") -> vmess(link)
                link.startsWith("trojan://") -> trojan(link)
                link.startsWith("ss://") -> shadowsocks(link)
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------

    private class Parts(
        val user: String,
        val host: String,
        val port: Int,
        val query: Map<String, String>,
        val name: String
    )

    private fun dec(s: String): String =
        try {
            URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            s
        }

    private fun b64(s: String): ByteArray {
        var t = s.trim().replace('-', '+').replace('_', '/')
        while (t.length % 4 != 0) t += "="
        return Base64.decode(t, Base64.DEFAULT)
    }

    private fun Map<String, String>.v(key: String, def: String): String =
        this[key]?.takeIf { it.isNotEmpty() } ?: def

    private fun split(link: String, scheme: String): Parts {
        var rest = link.removePrefix("$scheme://")
        var name = ""
        val hash = rest.indexOf('#')
        if (hash >= 0) {
            name = dec(rest.substring(hash + 1))
            rest = rest.substring(0, hash)
        }
        var query = ""
        val qi = rest.indexOf('?')
        if (qi >= 0) {
            query = rest.substring(qi + 1)
            rest = rest.substring(0, qi)
        }
        rest = rest.trimEnd('/')
        val at = rest.lastIndexOf('@')
        val user = if (at >= 0) dec(rest.substring(0, at)) else ""
        val hp = if (at >= 0) rest.substring(at + 1) else rest
        val host: String
        val port: Int
        if (hp.startsWith("[")) {
            val e = hp.indexOf(']')
            host = hp.substring(1, e)
            port = hp.substring(e + 2).toInt()
        } else {
            val c = hp.lastIndexOf(':')
            host = hp.substring(0, c)
            port = hp.substring(c + 1).toInt()
        }
        val map = HashMap<String, String>()
        for (kv in query.split('&')) {
            val e = kv.indexOf('=')
            if (e > 0) map[kv.substring(0, e)] = dec(kv.substring(e + 1))
        }
        return Parts(user, host, port, map, name)
    }

    // ------------------------------------------------------------------

    private fun stream(net0: String, security: String, q: Map<String, String>, host: String): JSONObject {
        val net = when (net0) {
            "h2" -> "http"
            "splithttp" -> "xhttp"
            "" -> "tcp"
            else -> net0
        }
        val st = JSONObject().put("network", net)
        val hostHeader = q["host"]?.takeIf { it.isNotEmpty() }
        when (net) {
            "ws" -> {
                val ws = JSONObject().put("path", q.v("path", "/"))
                if (hostHeader != null) ws.put("headers", JSONObject().put("Host", hostHeader))
                st.put("wsSettings", ws)
            }
            "grpc" -> st.put(
                "grpcSettings",
                JSONObject().put("serviceName", q.v("serviceName", q.v("path", "")))
            )
            "http" -> {
                val h = JSONObject().put("path", q.v("path", "/"))
                if (hostHeader != null) h.put("host", JSONArray().put(hostHeader))
                st.put("httpSettings", h)
            }
            "xhttp" -> {
                val x = JSONObject().put("path", q.v("path", "/")).put("mode", q.v("mode", "auto"))
                if (hostHeader != null) x.put("host", hostHeader)
                st.put("xhttpSettings", x)
            }
            "kcp" -> {
                val k = JSONObject().put("header", JSONObject().put("type", q.v("headerType", "none")))
                q["seed"]?.takeIf { it.isNotEmpty() }?.let { k.put("seed", it) }
                st.put("kcpSettings", k)
            }
        }
        when (security) {
            "tls" -> {
                val tls = JSONObject()
                    .put("serverName", q.v("sni", hostHeader ?: host))
                    .put("fingerprint", q.v("fp", "chrome"))
                    .put("allowInsecure", q["allowInsecure"] == "1" || q["insecure"] == "1")
                q["alpn"]?.takeIf { it.isNotEmpty() }?.let { tls.put("alpn", JSONArray(it.split(','))) }
                st.put("security", "tls").put("tlsSettings", tls)
            }
            "reality" -> st.put("security", "reality").put(
                "realitySettings",
                JSONObject()
                    .put("serverName", q.v("sni", host))
                    .put("fingerprint", q.v("fp", "chrome"))
                    .put("publicKey", q.v("pbk", ""))
                    .put("shortId", q.v("sid", ""))
                    .put("spiderX", q.v("spx", ""))
            )
            else -> st.put("security", "none")
        }
        return st
    }

    private fun vless(link: String): Parsed {
        val p = split(link, "vless")
        val user = JSONObject().put("id", p.user).put("encryption", p.query.v("encryption", "none"))
        p.query["flow"]?.takeIf { it.isNotEmpty() }?.let { user.put("flow", it) }
        val server = JSONObject().put("address", p.host).put("port", p.port)
            .put("users", JSONArray().put(user))
        val out = JSONObject().put("tag", "proxy").put("protocol", "vless")
            .put("settings", JSONObject().put("vnext", JSONArray().put(server)))
            .put("streamSettings", stream(p.query.v("type", "tcp"), p.query.v("security", "none"), p.query, p.host))
        return Parsed(p.name.ifBlank { "${p.host}:${p.port}" }, out)
    }

    private fun vmess(link: String): Parsed {
        val j = JSONObject(String(b64(link.removePrefix("vmess://").substringBefore('#'))))
        val host = j.getString("add")
        val port = j.get("port").toString().toInt()
        val q = HashMap<String, String>()
        q["host"] = j.optString("host")
        q["path"] = j.optString("path")
        q["serviceName"] = j.optString("path")
        q["sni"] = j.optString("sni")
        q["alpn"] = j.optString("alpn")
        q["fp"] = j.optString("fp")
        q["headerType"] = j.optString("type")
        val security = if (j.optString("tls") == "tls") "tls" else "none"
        val user = JSONObject().put("id", j.getString("id"))
            .put("alterId", j.optString("aid", "0").toIntOrNull() ?: 0)
            .put("security", j.optString("scy", "auto").ifEmpty { "auto" })
        val server = JSONObject().put("address", host).put("port", port)
            .put("users", JSONArray().put(user))
        val out = JSONObject().put("tag", "proxy").put("protocol", "vmess")
            .put("settings", JSONObject().put("vnext", JSONArray().put(server)))
            .put("streamSettings", stream(j.optString("net", "tcp"), security, q, host))
        return Parsed(j.optString("ps").ifBlank { "$host:$port" }, out)
    }

    private fun trojan(link: String): Parsed {
        val p = split(link, "trojan")
        val server = JSONObject().put("address", p.host).put("port", p.port).put("password", p.user)
        val out = JSONObject().put("tag", "proxy").put("protocol", "trojan")
            .put("settings", JSONObject().put("servers", JSONArray().put(server)))
            .put("streamSettings", stream(p.query.v("type", "tcp"), p.query.v("security", "tls"), p.query, p.host))
        return Parsed(p.name.ifBlank { "${p.host}:${p.port}" }, out)
    }

    private fun shadowsocks(link: String): Parsed {
        var rest = link.removePrefix("ss://")
        var name = ""
        val hash = rest.indexOf('#')
        if (hash >= 0) {
            name = dec(rest.substring(hash + 1))
            rest = rest.substring(0, hash)
        }
        rest = rest.substringBefore('?').trimEnd('/')

        val method: String
        val pass: String
        val host: String
        val port: Int
        if (rest.contains('@')) {
            val at = rest.lastIndexOf('@')
            val ui = rest.substring(0, at)
            val cred = if (ui.contains(':')) dec(ui) else String(b64(ui))
            method = cred.substringBefore(':')
            pass = cred.substringAfter(':')
            val hp = rest.substring(at + 1)
            host = hp.substringBeforeLast(':').trim('[', ']')
            port = hp.substringAfterLast(':').toInt()
        } else {
            val all = String(b64(rest))
            val at = all.lastIndexOf('@')
            val cred = all.substring(0, at)
            method = cred.substringBefore(':')
            pass = cred.substringAfter(':')
            val hp = all.substring(at + 1)
            host = hp.substringBeforeLast(':').trim('[', ']')
            port = hp.substringAfterLast(':').toInt()
        }
        val server = JSONObject().put("address", host).put("port", port)
            .put("method", method).put("password", pass)
        val out = JSONObject().put("tag", "proxy").put("protocol", "shadowsocks")
            .put("settings", JSONObject().put("servers", JSONArray().put(server)))
        return Parsed(name.ifBlank { "$host:$port" }, out)
    }

    // ------------------------------------------------------------------

    /** Полный конфиг Xray: локальные socks и http входы и выбранный сервер. */
    fun buildConfig(outbound: JSONObject, socksPort: Int, httpPort: Int): String {
        val inbounds = JSONArray()
            .put(
                JSONObject().put("tag", "socks").put("listen", "127.0.0.1").put("port", socksPort)
                    .put("protocol", "socks")
                    .put("settings", JSONObject().put("auth", "noauth").put("udp", true))
            )
            .put(
                JSONObject().put("tag", "http").put("listen", "127.0.0.1").put("port", httpPort)
                    .put("protocol", "http").put("settings", JSONObject())
            )
        val outbounds = JSONArray()
            .put(outbound)
            .put(JSONObject().put("tag", "direct").put("protocol", "freedom"))
            .put(JSONObject().put("tag", "block").put("protocol", "blackhole"))
        val privateIps = JSONArray()
            .put("127.0.0.0/8").put("10.0.0.0/8").put("172.16.0.0/12")
            .put("192.168.0.0/16").put("169.254.0.0/16")
        val routing = JSONObject().put("domainStrategy", "AsIs").put(
            "rules",
            JSONArray().put(
                JSONObject().put("type", "field").put("ip", privateIps).put("outboundTag", "direct")
            )
        )
        return JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put("dns", JSONObject().put("servers", JSONArray().put("1.1.1.1").put("8.8.8.8")))
            .put("inbounds", inbounds)
            .put("outbounds", outbounds)
            .put("routing", routing)
            .toString()
    }
}
