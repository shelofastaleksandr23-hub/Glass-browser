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

    companion object {
        val ENGINES = listOf(
            "Google" to "https://www.google.com/search?q=",
            "DuckDuckGo" to "https://duckduckgo.com/?q=",
            "Яндекс" to "https://yandex.ru/search/?text=",
            "Bing" to "https://www.bing.com/search?q="
        )
    }
}
