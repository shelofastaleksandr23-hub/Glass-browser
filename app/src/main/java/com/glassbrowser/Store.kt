package com.glassbrowser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Entry(val title: String, val url: String, val time: Long)

/** Закладки, история, настройки и список вкладок — всё в SharedPreferences. */
class Store(context: Context) {

    private val prefs = context.getSharedPreferences("glass_store", Context.MODE_PRIVATE)

    // ---------- закладки и история ----------

    private fun load(key: String): MutableList<Entry> {
        val out = mutableListOf<Entry>()
        try {
            val arr = JSONArray(prefs.getString(key, "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Entry(o.optString("t"), o.optString("u"), o.optLong("d")))
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun save(key: String, list: List<Entry>) {
        val arr = JSONArray()
        for (e in list) {
            arr.put(JSONObject().put("t", e.title).put("u", e.url).put("d", e.time))
        }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    fun bookmarks(): MutableList<Entry> = load("bookmarks")
    fun history(): MutableList<Entry> = load("history")

    fun isBookmarked(url: String): Boolean = bookmarks().any { it.url == url }

    fun addBookmark(e: Entry) {
        val list = bookmarks()
        if (list.none { it.url == e.url }) {
            list.add(0, e)
            save("bookmarks", list)
        }
    }

    fun removeBookmark(url: String) {
        val list = bookmarks()
        list.removeAll { it.url == url }
        save("bookmarks", list)
    }

    fun addHistory(e: Entry) {
        val list = history()
        list.removeAll { it.url == e.url }
        list.add(0, e)
        while (list.size > 500) list.removeAt(list.lastIndex)
        save("history", list)
    }

    fun removeHistory(url: String) {
        val list = history()
        list.removeAll { it.url == url }
        save("history", list)
    }

    fun clearHistory() {
        prefs.edit().remove("history").apply()
    }

    // ---------- настройки ----------

    var engine: Int
        get() = prefs.getInt("engine", 0).coerceIn(0, ENGINES.lastIndex)
        set(v) {
            prefs.edit().putInt("engine", v).apply()
        }

    var snow: Boolean
        get() = prefs.getBoolean("snow", true)
        set(v) {
            prefs.edit().putBoolean("snow", v).apply()
        }

    // ---------- вкладки (кроме инкогнито) ----------

    fun saveTabs(urls: List<String>, index: Int) {
        val arr = JSONArray()
        for (u in urls) arr.put(u)
        prefs.edit().putString("tabs", arr.toString()).putInt("tabs_index", index).apply()
    }

    fun savedTabs(): List<String> {
        val out = mutableListOf<String>()
        try {
            val arr = JSONArray(prefs.getString("tabs", "[]"))
            for (i in 0 until arr.length()) out.add(arr.getString(i))
        } catch (_: Exception) {
        }
        return out
    }

    fun savedTabIndex(): Int = prefs.getInt("tabs_index", 0)

    // ---------- новые настройки ----------

    private fun flag(key: String, def: Boolean) = prefs.getBoolean(key, def)
    private fun setFlag(key: String, v: Boolean) = prefs.edit().putBoolean(key, v).apply()

    var adblock: Boolean
        get() = flag("adblock", true)
        set(v) = setFlag("adblock", v)

    var popupBlock: Boolean
        get() = flag("popup_block", true)
        set(v) = setFlag("popup_block", v)

    var darkWeb: Boolean
        get() = flag("dark_web", true)
        set(v) = setFlag("dark_web", v)

    var biometricLock: Boolean
        get() = flag("bio_lock", false)
        set(v) = setFlag("bio_lock", v)

    var snowOverPages: Boolean
        get() = flag("snow_over", false)
        set(v) = setFlag("snow_over", v)

    var bgMode: Int
        get() = prefs.getInt("bg_mode", 0).coerceIn(0, 2)
        set(v) = prefs.edit().putInt("bg_mode", v).apply()

    var snowLevel: Int
        get() = prefs.getInt("snow_level", 1).coerceIn(0, 2)
        set(v) = prefs.edit().putInt("snow_level", v).apply()

    var blockedCount: Long
        get() = prefs.getLong("blocked_count", 0L)
        set(v) = prefs.edit().putLong("blocked_count", v).apply()

    // закреплённые вкладки: список флагов в том же порядке, что и savedTabs()
    fun savePinned(flags: List<Boolean>) {
        val arr = JSONArray()
        for (f in flags) arr.put(f)
        prefs.edit().putString("tabs_pinned", arr.toString()).apply()
    }

    fun savedPinned(): List<Boolean> {
        val out = mutableListOf<Boolean>()
        try {
            val arr = JSONArray(prefs.getString("tabs_pinned", "[]"))
            for (i in 0 until arr.length()) out.add(arr.getBoolean(i))
        } catch (_: Exception) {
        }
        return out
    }

    // свои быстрые ссылки на стартовой странице
    fun customLinks(): MutableList<Entry> = load("custom_links")

    fun addCustomLink(e: Entry) {
        val list = customLinks()
        list.removeAll { it.url == e.url }
        list.add(e)
        save("custom_links", list)
    }

    fun removeCustomLink(url: String) {
        val list = customLinks()
        list.removeAll { it.url == url }
        save("custom_links", list)
    }

    // ---------- прокси ----------

    /** Сервер: имя и ссылка (vless://, vmess://, trojan://, ss://). */
    fun servers(): MutableList<Entry> = load("servers")

    fun saveServers(list: List<Entry>) = save("servers", list)

    var activeServer: String
        get() = prefs.getString("active_server", "") ?: ""
        set(v) = prefs.edit().putString("active_server", v).apply()

    var proxyEnabled: Boolean
        get() = flag("proxy_on", false)
        set(v) = setFlag("proxy_on", v)

    /** Адреса подписок: title = имя, url = ссылка. */
    fun subscriptions(): MutableList<Entry> = load("subs")

    fun saveSubscriptions(list: List<Entry>) = save("subs", list)

    companion object {
        val ENGINES = listOf(
            "Google" to "https://www.google.com/search?q=",
            "DuckDuckGo" to "https://duckduckgo.com/?q=",
            "Яндекс" to "https://yandex.ru/search/?text=",
            "Bing" to "https://www.bing.com/search?q="
        )
    }
}
