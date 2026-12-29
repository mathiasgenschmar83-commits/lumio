package app.lumio.data

enum class Kind { LIVE, MOVIE, SERIES }

data class Item(
    val name: String,
    val url: String,
    val logo: String?,
    val group: String,
    val kind: Kind,
    val id: String = "",
    val year: String? = null,
    val rating: Double = 0.0,
    val tmdbId: String? = null,
    val added: Long = 0,
    val plot: String? = null,
    val ext: String = "",
    val trailer: String? = null,
) {
    val key: String get() = kind.name + ":" + (if (id.isNotEmpty()) id else url)
    val isLive: Boolean get() = kind == Kind.LIVE
    val isVod: Boolean get() = kind != Kind.LIVE

    val cleanTitle: String
        get() = name
            .replace(Regex("^\\s*[|\\[(]?[A-Za-z]{2,3}[|\\])]?\\s*[:|\\-]\\s*"), "")
            .replace(Regex("[\\[(][^\\])]*[\\])]"), " ")
            .replace(Regex("(?i)\\b(4k|uhd|fhd|hd|sd|multi|german|deutsch)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim()

    val yearGuess: String?
        get() = year?.takeIf { it.length >= 4 }?.take(4)
            ?: Regex("\\b(19|20)\\d{2}\\b").find(name)?.value

    /** Gleicher Sender in anderer Aufloesung/Backup erkennen (z.B. "RTL HD" / "RTL FHD" / "RTL SD"). */
    val zapKey: String
        get() = cleanTitle.lowercase()
            .replace(Regex("(?i)\\b(hd|fhd|uhd|4k|sd|full\\s?hd|hevc|h265|backup|bak|\\d+)\\b"), "")
            .replace(Regex("\\s+"), " ").trim()
}

data class Episode(
    val id: String,
    val title: String,
    val season: Int,
    val num: Int,
    val url: String,
    val img: String?,
    val plot: String?,
    val dur: String?,
)

data class Meta(
    val title: String,
    val rating: String?,
    val plot: String?,
    val poster: String?,
    val year: String?,
    val genre: String?,
)

/** Eintrag aus TMDB (Trending/Kino/Beliebt). */
data class Tm(
    val id: Int,
    val title: String,
    val orig: String,
    val year: String?,
    val poster: String?,
    val backdrop: String?,
    val overview: String?,
    val vote: Double,
    val pop: Double,
    val tv: Boolean,
)

data class Rail(val title: String, val items: List<Item>)
