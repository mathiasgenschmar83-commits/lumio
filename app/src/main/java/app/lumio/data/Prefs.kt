package app.lumio.data

import android.content.Context
import android.content.SharedPreferences

class Prefs(ctx: Context) {
    private val p: SharedPreferences = ctx.getSharedPreferences("lumio", Context.MODE_PRIVATE)

    private fun s(k: String, d: String = "") = p.getString(k, d) ?: d
    private fun put(k: String, v: String) { p.edit().putString(k, v).apply() }

    var mode: String
        get() = s("mode").ifBlank { if (app.lumio.BuildConfig.DEFAULT_SERVER.isNotBlank()) "xtream" else "" }
        set(v) = put("mode", v)           // "xtream" | "m3u"
    var server: String
        get() = s("server").ifBlank { app.lumio.BuildConfig.DEFAULT_SERVER }
        set(v) = put("server", v)
    var user: String get() = s("user"); set(v) = put("user", v)
    var pass: String get() = s("pass"); set(v) = put("pass", v)
    var m3u: String get() = s("pl"); set(v) = put("pl", v)
    var omdbKey: String get() = s("omdb"); set(v) = put("omdb", v)
    var enhance: String get() = s("enhance", "auto"); set(v) = put("enhance", v)   // auto | on | off
    var boost: Int get() = p.getInt("boost", 0); set(v) = p.edit().putInt("boost", v).apply()   // 0..100 % Lautstaerke-Verstaerkung
    var bass: Int get() = p.getInt("bass", 0); set(v) = p.edit().putInt("bass", v).apply()       // 0..100 % Bass-Verstaerkung
    var autoLevel: Boolean get() = p.getBoolean("autolevel", false); set(v) = p.edit().putBoolean("autolevel", v).apply()
    var brightness: Int get() = p.getInt("bright", 0); set(v) = p.edit().putInt("bright", v).apply()   // -30..30
    var saturation: Int get() = p.getInt("sat", 10); set(v) = p.edit().putInt("sat", v).apply()        // -40..60, 10 = alter fester Look
    var simpleMode: Boolean get() = p.getBoolean("simple", false); set(v) = p.edit().putBoolean("simple", v).apply()
    var showHints: Boolean get() = p.getBoolean("hints", true); set(v) = p.edit().putBoolean("hints", v).apply()
    var onboarded: Boolean get() = p.getBoolean("onboarded", false); set(v) = p.edit().putBoolean("onboarded", v).apply()
    var tmdbKey: String get() = s("tmdb"); set(v) = put("tmdb", v)

    val configured: Boolean
        get() = (mode == "xtream" && server.isNotBlank() && user.isNotBlank()) || (mode == "m3u" && m3u.isNotBlank())

    fun pos(url: String): Long = p.getLong("pos_" + url.hashCode(), 0L)
    fun setPos(url: String, ms: Long) { p.edit().putLong("pos_" + url.hashCode(), ms).apply() }

    fun cache(key: String): String? = p.getString("c_$key", null)
    fun putCache(key: String, json: String) { p.edit().putString("c_$key", json).apply() }
    fun cacheAge(key: String): Long = System.currentTimeMillis() - p.getLong("t_$key", 0L)
    fun touchCache(key: String) { p.edit().putLong("t_$key", System.currentTimeMillis()).apply() }

    fun favorites(): Set<String> = s("favs").split('\n').filter { it.isNotBlank() }.toSet()
    fun toggleFav(key: String): Set<String> {
        val f = favorites().toMutableSet()
        if (!f.remove(key)) f.add(key)
        put("favs", f.joinToString("\n"))
        return f
    }

    fun history(): List<String> = s("hist").split('\n').filter { it.isNotBlank() }
    fun pushHistory(key: String) {
        val l = (listOf(key) + history().filter { it != key }).take(30)
        put("hist", l.joinToString("\n"))
    }
}
