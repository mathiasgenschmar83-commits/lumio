package app.lumio.data

import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

/** Xtream-Codes-Client (player_api.php). Streamt grosse Listen per JsonReader, um Speicher zu sparen. */
class Xtream(server: String, private val user: String, private val pass: String, private val http: OkHttpClient) {
    val base: String = server.trim().let { if (it.startsWith("http")) it else "http://$it" }
        .removeSuffix("/").removeSuffix("/player_api.php")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun api(action: String?, extra: String = "") =
        "$base/player_api.php?username=${enc(user)}&password=${enc(pass)}" + (action?.let { "&action=$it" } ?: "") + extra

    private fun get(url: String) = http.newCall(Request.Builder().url(url).header("User-Agent", "Lumio/1.0").build()).execute()

    suspend fun login(): String? = withContext(Dispatchers.IO) {
        try {
            get(api(null)).use { r ->
                if (!r.isSuccessful) {
                    val body = r.body?.string()?.take(500) ?: ""
                    android.util.Log.e("Lumio", "Login HTTP ${r.code} von $base - Antwort: $body")
                    return@withContext "Server antwortet mit HTTP ${r.code}" + if (body.isNotBlank()) " ($body)" else ""
                }
                val j = JSONObject(r.body!!.string())
                val ui = j.optJSONObject("user_info") ?: return@withContext "Ungueltige Antwort (kein Xtream-Server?)"
                if (ui.optString("auth") != "1") "Login abgelehnt (Benutzer/Passwort pruefen)"
                else if (ui.optString("status").let { it.isNotEmpty() && !it.equals("Active", true) }) "Konto: ${ui.optString("status")}"
                else null
            }
        } catch (e: Exception) {
            android.util.Log.e("Lumio", "Login-Fehler zu $base", e)
            "Verbindung fehlgeschlagen: ${e.javaClass.simpleName} ${e.message}"
        }
    }

    private fun JsonReader.str(): String? = when (peek()) {
        JsonToken.NULL -> { nextNull(); null }
        JsonToken.STRING, JsonToken.NUMBER -> nextString()
        JsonToken.BOOLEAN -> nextBoolean().toString()
        else -> { skipValue(); null }
    }

    private fun readArray(url: String, want: Set<String>, f: (Map<String, String?>) -> Unit) {
        get(url).use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            JsonReader(r.body!!.charStream().buffered(1 shl 16)).use { rd ->
                if (rd.peek() != JsonToken.BEGIN_ARRAY) { rd.skipValue(); return }
                rd.beginArray()
                while (rd.hasNext()) {
                    if (rd.peek() != JsonToken.BEGIN_OBJECT) { rd.skipValue(); continue }
                    rd.beginObject()
                    val m = HashMap<String, String?>(16)
                    while (rd.hasNext()) {
                        val n = rd.nextName()
                        if (n in want) m[n] = rd.str() else rd.skipValue()
                    }
                    rd.endObject()
                    f(m)
                }
                rd.endArray()
            }
        }
    }

    private fun cats(action: String): Map<String, String> {
        val out = HashMap<String, String>()
        readArray(api(action), setOf("category_id", "category_name")) { m ->
            val id = m["category_id"]; val n = m["category_name"]
            if (id != null && n != null) out[id] = n
        }
        return out
    }

    suspend fun live(): List<Item> = withContext(Dispatchers.IO) {
        val c = cats("get_live_categories")
        val out = ArrayList<Item>(4096)
        readArray(api("get_live_streams"), setOf("name", "stream_id", "stream_icon", "category_id")) { m ->
            val id = m["stream_id"] ?: return@readArray
            out.add(Item(m["name"] ?: "?", "$base/live/$user/$pass/$id.m3u8", m["stream_icon"]?.ifBlank { null },
                c[m["category_id"]] ?: "Live", Kind.LIVE, id = id))
        }
        out
    }

    suspend fun movies(): List<Item> = withContext(Dispatchers.IO) {
        val c = cats("get_vod_categories")
        val out = ArrayList<Item>(8192)
        readArray(api("get_vod_streams"),
            setOf("name", "stream_id", "stream_icon", "category_id", "rating", "added", "container_extension", "tmdb", "year", "trailer")) { m ->
            val id = m["stream_id"] ?: return@readArray
            val ext = m["container_extension"]?.ifBlank { null } ?: "mp4"
            out.add(Item(m["name"] ?: "?", "$base/movie/$user/$pass/$id.$ext", m["stream_icon"]?.ifBlank { null },
                c[m["category_id"]] ?: "Filme", Kind.MOVIE, id = id, year = m["year"]?.ifBlank { null },
                rating = m["rating"]?.toDoubleOrNull() ?: 0.0, tmdbId = m["tmdb"]?.takeIf { it.isNotBlank() && it != "0" },
                added = m["added"]?.toLongOrNull() ?: 0L, ext = ext,
                trailer = m["trailer"]?.takeIf { it.isNotBlank() && it != "0" }))
        }
        out
    }

    suspend fun series(): List<Item> = withContext(Dispatchers.IO) {
        val c = cats("get_series_categories")
        val out = ArrayList<Item>(4096)
        readArray(api("get_series"),
            setOf("name", "series_id", "cover", "category_id", "rating", "last_modified", "plot", "tmdb", "year", "releaseDate")) { m ->
            val id = m["series_id"] ?: return@readArray
            out.add(Item(m["name"] ?: "?", "", m["cover"]?.ifBlank { null }, c[m["category_id"]] ?: "Serien", Kind.SERIES,
                id = id, year = (m["year"] ?: m["releaseDate"])?.ifBlank { null },
                rating = m["rating"]?.toDoubleOrNull() ?: 0.0, tmdbId = m["tmdb"]?.takeIf { it.isNotBlank() && it != "0" },
                added = m["last_modified"]?.toLongOrNull() ?: 0L, plot = m["plot"]?.ifBlank { null }))
        }
        out
    }

    /** Jetzt/Danach aus dem EPG des Anbieters (Titel sind base64-kodiert). */
    suspend fun epg(streamId: String): String? = withContext(Dispatchers.IO) {
        try {
            get(api("get_short_epg", "&stream_id=$streamId&limit=2")).use { r ->
                val a = JSONObject(r.body!!.string()).optJSONArray("epg_listings") ?: return@withContext null
                val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.GERMANY)
                val lines = (0 until a.length()).mapNotNull { i ->
                    val o = a.optJSONObject(i) ?: return@mapNotNull null
                    val t = String(android.util.Base64.decode(o.optString("title"), android.util.Base64.DEFAULT), Charsets.UTF_8).trim()
                    val st = o.optString("start_timestamp").toLongOrNull()?.let { fmt.format(java.util.Date(it * 1000)) } ?: ""
                    if (t.isEmpty()) null else (if (i == 0) "Jetzt" else "Danach") + " " + st + "  " + t
                }
                lines.joinToString("\n").ifEmpty { null }
            }
        } catch (e: Exception) { null }
    }

    suspend fun episodes(seriesId: String): List<Episode> = withContext(Dispatchers.IO) {
        get(api("get_series_info", "&series_id=$seriesId")).use { r ->
            val j = JSONObject(r.body!!.string())
            val eps = j.optJSONObject("episodes") ?: return@withContext emptyList()
            val out = ArrayList<Episode>()
            val seasons = eps.keys()
            while (seasons.hasNext()) {
                val sk = seasons.next()
                val arr = eps.optJSONArray(sk) ?: continue
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONObject(i) ?: continue
                    val id = e.optString("id")
                    val ext = e.optString("container_extension").ifBlank { "mp4" }
                    val info = e.optJSONObject("info")
                    out.add(Episode(id, e.optString("title").ifBlank { "Folge ${e.optInt("episode_num")}" },
                        sk.toIntOrNull() ?: e.optInt("season", 1), e.optInt("episode_num", i + 1),
                        "$base/series/$user/$pass/$id.$ext",
                        info?.optString("movie_image")?.ifBlank { null }, info?.optString("plot")?.ifBlank { null },
                        info?.optString("duration")?.ifBlank { null }))
                }
            }
            out.sortedWith(compareBy({ it.season }, { it.num }))
        }
    }
}
