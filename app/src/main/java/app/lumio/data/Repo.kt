package app.lumio.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class Repo(private val prefs: Prefs) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    fun xtream() = Xtream(prefs.server, prefs.user, prefs.pass, http)

    suspend fun loadM3u(url: String): List<Item> = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).header("User-Agent", "Lumio/1.0").build()).execute().use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            M3u.parse(r.body!!.string())
        }
    }

    /** IMDb-Wertung und Kurzbeschreibung ueber OMDb, dauerhaft gecacht (Limit 1000/Tag). */
    suspend fun meta(item: Item): Meta? = withContext(Dispatchers.IO) {
        val key = prefs.omdbKey
        val title = item.cleanTitle
        if (key.isBlank() || title.isBlank()) return@withContext null
        val ck = "om" + (title + "|" + (item.yearGuess ?: "")).lowercase().hashCode()
        prefs.cache(ck)?.let { return@withContext if (it == "-") null else parseMeta(it) }
        try {
            val u = HttpUrl.Builder().scheme("https").host("www.omdbapi.com")
                .addQueryParameter("apikey", key)
                .addQueryParameter("t", title)
                .addQueryParameter("plot", "short")
                .apply { item.yearGuess?.let { addQueryParameter("y", it) } }
                .build()
            http.newCall(Request.Builder().url(u).build()).execute().use { r ->
                val s = r.body!!.string()
                if (JSONObject(s).optString("Response") != "True") {
                    prefs.putCache(ck, "-"); null
                } else {
                    prefs.putCache(ck, s); parseMeta(s)
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun parseMeta(s: String): Meta {
        val j = JSONObject(s)
        fun f(k: String) = j.optString(k).takeIf { it.isNotBlank() && it != "N/A" }
        return Meta(j.optString("Title"), f("imdbRating"), f("Plot"), f("Poster"), f("Year"), f("Genre"))
    }

    /** TMDB-Liste (2 Seiten), 12 h gecacht. */
    suspend fun tmdb(path: String, tv: Boolean): List<Tm> = withContext(Dispatchers.IO) {
        val key = prefs.tmdbKey
        if (key.isBlank()) return@withContext emptyList()
        val ck = "tm" + path.hashCode()
        var json = prefs.cache(ck)
        if (json == null || prefs.cacheAge(ck) > 12 * 3600_000L) {
            try {
                val sb = StringBuilder("[")
                for (page in 1..2) {
                    val u = "https://api.themoviedb.org/3$path?api_key=$key&language=de-DE&region=DE&page=$page"
                    http.newCall(Request.Builder().url(u).build()).execute().use { r ->
                        if (r.isSuccessful) {
                            val res = JSONObject(r.body!!.string()).optJSONArray("results")
                            if (res != null) for (i in 0 until res.length()) {
                                if (sb.length > 1) sb.append(',')
                                sb.append(res.getJSONObject(i).toString())
                            }
                        }
                    }
                }
                sb.append(']')
                json = sb.toString()
                prefs.putCache(ck, json); prefs.touchCache(ck)
            } catch (e: Exception) {
                if (json == null) return@withContext emptyList()
            }
        }
        val arr = org.json.JSONArray(json)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = o.optString(if (tv) "name" else "title")
            if (title.isBlank()) return@mapNotNull null
            val date = o.optString(if (tv) "first_air_date" else "release_date")
            Tm(
                o.optInt("id"), title, o.optString(if (tv) "original_name" else "original_title").ifBlank { title },
                date.take(4).ifBlank { null },
                o.optString("poster_path").takeIf { it.isNotBlank() && it != "null" }?.let { "https://image.tmdb.org/t/p/w342$it" },
                o.optString("backdrop_path").takeIf { it.isNotBlank() && it != "null" }?.let { "https://image.tmdb.org/t/p/w780$it" },
                o.optString("overview").ifBlank { null }, o.optDouble("vote_average", 0.0), o.optDouble("popularity", 0.0), tv
            )
        }
    }
}
