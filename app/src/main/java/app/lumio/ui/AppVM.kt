package app.lumio.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.lumio.data.Episode
import app.lumio.data.Item
import app.lumio.data.Kind
import app.lumio.data.Meta
import app.lumio.data.Prefs
import app.lumio.data.Rail
import app.lumio.data.Repo
import app.lumio.data.Tm
import app.lumio.player.Engine
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Calendar

enum class Tab(val label: String) { HOME("Start"), MOVIES("Filme"), SERIES("Serien"), LIVE("Live"), SEARCH("Suche") }

private val RX_NORM_YEAR = Regex("\\s(19|20)\\d{2}$")
private val RX_NORM_PUNCT = Regex("[^\\p{L}\\p{N}]")

class AppVM(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    private val repo = Repo(prefs)
    private val engineLazy = lazy { Engine(app, prefs) }
    val engine: Engine by engineLazy

    val items = MutableStateFlow<List<Item>>(emptyList())
    val homeRails = MutableStateFlow<List<Rail>>(emptyList())
    val featured = MutableStateFlow<List<Item>>(emptyList())
    val tmMap = MutableStateFlow<Map<String, Tm>>(emptyMap())
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val tab = MutableStateFlow(Tab.HOME)
    val query = MutableStateFlow("")
    val focus = MutableStateFlow<Item?>(null)
    val meta = MutableStateFlow<Meta?>(null)
    val detail = MutableStateFlow<Item?>(null)
    val category = MutableStateFlow<Rail?>(null)
    val episodes = MutableStateFlow<List<Episode>>(emptyList())
    val playing = MutableStateFlow<Item?>(null)
    val settings = MutableStateFlow(false)
    val favs = MutableStateFlow(prefs.favorites())
    val epgInfo = MutableStateFlow("")
    /** Fertig berechnete Reihen fuer den aktuellen Tab - IMMER im Hintergrund berechnet.
     *  Vorher lief das in einem Compose-remember-Block direkt beim Tab-Wechsel auf dem UI-Thread
     *  und hat bei vielen tausend Eintraegen zu einem ANR gefuehrt ("Filme" angeklickt -> Absturz). */
    val visibleRails = MutableStateFlow<List<Rail>>(emptyList())
    private var railsJob: Job? = null

    private var metaJob: Job? = null
    private var tmLists: List<List<Tm>> = emptyList()

    private var altIndex = 0

    init {
        if (prefs.configured) load() else settings.value = true
        // Faellt ein Sender dauerhaft aus, automatisch dieselbe Sendung in anderer Aufloesung/Backup probieren,
        // statt den Nutzer endlos vor einem haengenden Bild warten zu lassen.
        engine.onCycleExhausted = { tryAlternate() }
    }

    private fun tryAlternate() {
        val cur = playing.value ?: return
        if (!cur.isLive) return
        val alts = items.value.filter { it.kind == Kind.LIVE && it.zapKey == cur.zapKey && it.zapKey.isNotBlank() && it.key != cur.key }
        if (alts.isEmpty()) return
        altIndex = (altIndex + 1) % alts.size
        val next = alts[altIndex]
        epgInfo.value = "${next.cleanTitle} (andere Aufloesung/Backup)"
        playing.value = next
        engine.play(next)
    }

    fun save(mode: String, server: String, user: String, pass: String, m3u: String, omdb: String, tmdb: String) {
        prefs.mode = mode; prefs.server = server.trim(); prefs.user = user.trim(); prefs.pass = pass.trim()
        prefs.m3u = m3u.trim(); prefs.omdbKey = omdb.trim(); prefs.tmdbKey = tmdb.trim()
        load()
    }

    /** Nur den Zugang neu setzen - fuer das kategorisierte Einstellungsmenue, ohne die Metadaten-Keys anzufassen. */
    fun saveAccount(mode: String, server: String, user: String, pass: String, m3u: String) {
        prefs.mode = mode; prefs.server = server.trim(); prefs.user = user.trim(); prefs.pass = pass.trim(); prefs.m3u = m3u.trim()
        load()
    }

    fun saveMeta(tmdb: String, omdb: String) {
        prefs.tmdbKey = tmdb.trim(); prefs.omdbKey = omdb.trim()
        loadTmdb()
    }

    // Fuer Filme/Serien/Live einmal im Hintergrund fertig berechnet und zwischengespeichert.
    // Vorher wurde bei JEDEM Tab-Klick neu dedupliziert/gruppiert/sortiert - bei tausenden
    // Eintraegen spuerbar traege ("von Filme auf Serien - passiert erstmal lange nichts").
    private var tabCache: Map<Tab, List<Rail>> = emptyMap()

    fun setTab(t: Tab) {
        tab.value = t
        visibleRails.value = tabCache[t] ?: emptyList()
        if (t != Tab.HOME && t != Tab.SEARCH && tabCache.isEmpty() && items.value.isNotEmpty()) rebuildTabCache()
    }

    fun setQuery(q: String) {
        query.value = q
        railsJob?.cancel()
        railsJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val all = items.value
            visibleRails.value = if (q.isBlank()) emptyList() else {
                val f = all.filter { it.name.contains(q, true) }
                listOf(
                    Rail("Filme", f.filter { it.kind == Kind.MOVIE }.take(60)),
                    Rail("Serien", f.filter { it.kind == Kind.SERIES }.take(60)),
                    Rail("Live-TV", f.filter { it.kind == Kind.LIVE }.take(60)),
                ).filter { it.items.isNotEmpty() }
            }
        }
    }

    /** Deutsche Kategorien zuerst, darunter nach Qualitaet sortiert (4K/UHD > FHD > HD > SD/Rest). */
    private fun deCategory(name: String) = Regex("(?i)^\\s*\\[?(de|ger|deutsch)\\b").containsMatchIn(name) || name.contains("Deutschland", true)
    private fun qualityRank(name: String) = when {
        Regex("(?i)\\b(4k|uhd)\\b").containsMatchIn(name) -> 0
        Regex("(?i)\\bfhd\\b|full\\s?hd").containsMatchIn(name) -> 1
        Regex("(?i)\\bhd\\b").containsMatchIn(name) -> 2
        else -> 3
    }

    private fun rebuildTabCache() {
        railsJob?.cancel()
        railsJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val all = items.value
            val favSet = prefs.favorites()
            val cache = HashMap<Tab, List<Rail>>()
            for (t in listOf(Tab.MOVIES, Tab.SERIES, Tab.LIVE)) {
                val kind = when (t) { Tab.MOVIES -> Kind.MOVIE; Tab.SERIES -> Kind.SERIES; else -> Kind.LIVE }
                val byKind = all.filter { it.kind == kind }
                val dedup = if (kind == Kind.LIVE) byKind else dedupe(byKind) // Live-Qualitaetsvarianten bewusst behalten
                val cats = dedup.groupBy { it.group }.entries
                    .sortedWith(compareBy({ !deCategory(it.key) }, { qualityRank(it.key) }, { it.key }))
                    .take(120).map { Rail(it.key, it.value) } // volle Liste - RailRow zeigt in der Reihe nur eine Vorschau
                val favHere = dedup.filter { it.key in favSet }
                cache[t] = if (favHere.isNotEmpty()) listOf(Rail("Favoriten", favHere)) + cats else cats
            }
            tabCache = cache
            if (tab.value != Tab.HOME && tab.value != Tab.SEARCH) visibleRails.value = cache[tab.value] ?: emptyList()
        }
    }

    fun load() {
        viewModelScope.launch {
            loading.value = true
            error.value = null
            items.value = emptyList()
            try {
                if (prefs.mode == "xtream") {
                    val x = repo.xtream()
                    val err = x.login()
                    if (err != null) { error.value = err; settings.value = true; loading.value = false; return@launch }
                    settings.value = false
                    // Nacheinander laden: viele Anbieter (wie dieser) erlauben nur eine gleichzeitige Verbindung.
                    // Parallel abgefragt wuerden Filme/Serien/Live sich gegenseitig blockieren und die App haengt fest.
                    items.value = runCatching { x.movies() }.getOrElse { error.value = "Filme: ${it.message}"; emptyList() }
                    rebuild()
                    items.value = items.value + runCatching { x.series() }.getOrElse { error.value = "Serien: ${it.message}"; emptyList() }
                    rebuild()
                    items.value = items.value + runCatching { x.live() }.getOrElse { error.value = "Live: ${it.message}"; emptyList() }
                } else {
                    items.value = repo.loadM3u(prefs.m3u)
                    settings.value = false
                }
                if (items.value.isEmpty()) error.value = "Keine Inhalte gefunden"
                loadTmdb()
            } catch (e: Exception) {
                error.value = "Laden fehlgeschlagen: ${e.message}"
                settings.value = true
            }
            loading.value = false
            rebuild()
            rebuildTabCache()
        }
    }

    private fun loadTmdb() {
        if (prefs.tmdbKey.isBlank()) return
        viewModelScope.launch {
            val a = async { repo.tmdb("/trending/movie/week", false) }
            val b = async { repo.tmdb("/movie/now_playing", false) }
            val c = async { repo.tmdb("/movie/popular", false) }
            val d = async { repo.tmdb("/trending/tv/week", true) }
            val e = async { repo.tmdb("/tv/popular", true) }
            tmLists = listOf(a.await(), b.await(), c.await(), d.await(), e.await())
            rebuild()
        }
    }

    private fun norm(s: String) = s.lowercase().replace(RX_NORM_YEAR, "").replace(RX_NORM_PUNCT, "")

    /** Derselbe Film/dieselbe Serie liegt bei manchen Anbietern mehrfach vor (verschiedene Mirror-Server
     *  wegen Last). Das soll nur einmal auftauchen - der beste Treffer gewinnt (Bewertung, dann Poster, dann neuester). */
    fun dedupe(list: List<Item>): List<Item> {
        val seen = LinkedHashMap<String, Item>()
        for (it in list) {
            val k = norm(it.cleanTitle) + "|" + (it.yearGuess ?: "")
            val ex = seen[k]
            val better = ex == null || when {
                it.rating != ex.rating -> it.rating > ex.rating
                (it.logo != null) != (ex.logo != null) -> it.logo != null
                else -> it.added > ex.added
            }
            if (better) seen[k] = it
        }
        return seen.values.toList()
    }

    /** Startseite: TMDB-Trends mit der Mediathek abgleichen, statt nach Upload-Datum zu sortieren.
     *  Bei tausenden Eintraegen ist das rechenintensiv - deshalb im Hintergrund, sonst friert die
     *  Oberflaeche ein (hat vorher beim Klick auf "Abspielen" zu einem ANR gefuehrt). */
    private fun rebuild() { viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) { rebuildNow() } }

    private fun rebuildNow() {
        val all = items.value
        if (all.isEmpty()) return
        val movies = dedupe(all.filter { it.kind == Kind.MOVIE })
        val series = dedupe(all.filter { it.kind == Kind.SERIES })
        val byKey = all.associateBy { it.key }
        val mIdx = HashMap<String, Item>(); val sIdx = HashMap<String, Item>()
        movies.forEach { mIdx.putIfAbsent(norm(it.cleanTitle), it) }
        series.forEach { sIdx.putIfAbsent(norm(it.cleanTitle), it) }
        val tmFound = HashMap<String, Tm>()
        fun match(t: Tm): Item? {
            val idx = if (t.tv) sIdx else mIdx
            val hit = idx[norm(t.title)] ?: idx[norm(t.orig)]
            if (hit != null) tmFound.putIfAbsent(hit.key, t)
            return hit
        }
        fun matched(list: List<Tm>): List<Pair<Tm, Item>> = list.mapNotNull { t -> match(t)?.let { t to it } }
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val rails = ArrayList<Rail>()

        val fav = prefs.favorites().mapNotNull { byKey[it] }
        if (fav.isNotEmpty()) rails.add(Rail("Favoriten", fav))
        val hist = prefs.history().mapNotNull { byKey[it] }
        if (hist.isNotEmpty()) rails.add(Rail("Weiter ansehen", hist))

        if (tmLists.size == 5) {
            val trend = matched(tmLists[0] + tmLists[3]).sortedByDescending { it.first.pop }.map { it.second }.distinct()
            if (trend.isNotEmpty()) rails.add(Rail("Gerade angesagt", trend.take(30)))
            val tipps = matched(tmLists.flatten()).filter { it.first.vote >= 7.0 }
                .sortedByDescending { it.first.vote }.map { it.second }.distinct()
            if (tipps.isNotEmpty()) rails.add(Rail("Heisse Tipps", tipps.take(30)))
            val kino = matched(tmLists[1]).map { it.second }.distinct()
            if (kino.isNotEmpty()) rails.add(Rail("Neu im Kino & Stream", kino.take(30)))
            val tv = matched(tmLists[3] + tmLists[4]).sortedByDescending { it.first.pop }.map { it.second }.distinct()
            if (tv.isNotEmpty()) rails.add(Rail("Beliebte Serien", tv.take(30)))
        }
        val fresh = movies.filter { it.added > 0 && (it.yearGuess?.toIntOrNull() ?: year) >= year - 2 }
            .sortedByDescending { it.added }.take(40)
        if (fresh.isNotEmpty()) rails.add(Rail("Neu hinzugefuegt", fresh))
        val top = movies.filter { it.rating >= 7.0 && (it.yearGuess?.toIntOrNull() ?: 0) >= year - 6 }
            .sortedByDescending { it.rating }.take(40)
        if (top.isNotEmpty()) rails.add(Rail("Gut bewertet", top))
        val upd = series.filter { it.added > 0 }.sortedByDescending { it.added }.take(30)
        if (upd.isNotEmpty()) rails.add(Rail("Serien mit neuen Folgen", upd))

        tmMap.value = tmFound
        homeRails.value = rails
        featured.value = (rails.firstOrNull { it.title == "Gerade angesagt" }?.items
            ?: rails.firstOrNull { it.title != "Weiter ansehen" }?.items ?: emptyList()).take(6)
    }

    fun onFocus(i: Item) {
        if (focus.value?.key == i.key) return
        focus.value = i
        meta.value = null
        metaJob?.cancel()
        metaJob = viewModelScope.launch {
            delay(350) // erst nach kurzer Ruhe abfragen, spart OMDb-Limit
            meta.value = if (i.isVod) repo.meta(i) else null
        }
    }

    fun open(i: Item) {
        if (i.isLive) { play(i); return }
        detail.value = i
        episodes.value = emptyList()
        metaJob?.cancel()
        metaJob = viewModelScope.launch { meta.value = repo.meta(i) }
        if (i.kind == Kind.SERIES && prefs.mode == "xtream") {
            viewModelScope.launch { episodes.value = runCatching { repo.xtream().episodes(i.id) }.getOrDefault(emptyList()) }
        }
    }

    fun toggleFav(i: Item) { favs.value = prefs.toggleFav(i.key); rebuild(); rebuildTabCache() }

    /** Kanalwechsel innerhalb der Gruppe (Hoch/Runter oder Kanal+/-). */
    fun zap(delta: Int) {
        val cur = playing.value ?: return
        if (!cur.isLive) return
        val list = items.value.filter { it.kind == Kind.LIVE && it.group == cur.group }
        if (list.size < 2) return
        val idx = list.indexOfFirst { it.key == cur.key }.coerceAtLeast(0)
        play(list[(idx + delta + list.size) % list.size])
    }

    fun play(i: Item, histFor: Item = i) {
        altIndex = 0
        epgInfo.value = ""
        if (i.isLive && prefs.mode == "xtream") viewModelScope.launch {
            val e = repo.xtream().epg(i.id)
            epgInfo.value = i.cleanTitle + (e?.let { "\n$it" } ?: "")
            delay(7000); epgInfo.value = ""
        }
        if (histFor.isVod) { prefs.pushHistory(histFor.key); rebuild() }
        playing.value = i
        engine.play(i)
    }

    fun playEpisode(series: Item, e: Episode) {
        val it = Item("${series.cleanTitle}  S${e.season} E${e.num}", e.url, e.img ?: series.logo, series.group, Kind.MOVIE, id = "ep" + e.id)
        play(it, series)
    }

    fun stop() {
        engine.stop()
        playing.value = null
    }

    fun back(): Boolean = when {
        playing.value != null -> { stop(); true }
        settings.value && items.value.isNotEmpty() -> { settings.value = false; true }
        detail.value != null -> { detail.value = null; true }
        category.value != null -> { category.value = null; true }
        tab.value != Tab.HOME -> { tab.value = Tab.HOME; true }
        else -> false
    }

    override fun onCleared() {
        if (engineLazy.isInitialized()) engine.release()
    }
}
