package app.lumio.data

object M3u {
    private val attr = Regex("([A-Za-z0-9_-]+)=\"([^\"]*)\"")

    private fun kindOf(url: String, group: String): Kind = when {
        url.contains("/series/") || group.contains("serie", true) -> Kind.SERIES
        url.contains("/movie/") || group.contains("film", true) || group.contains("movie", true) || group.contains("vod", true) -> Kind.MOVIE
        else -> Kind.LIVE
    }

    fun parse(text: String): List<Item> {
        val out = ArrayList<Item>(2048)
        var name = ""
        var logo: String? = null
        var group = "Sonstige"
        var pending = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF")) {
                val a = attr.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                name = line.substringAfterLast(',').trim().ifEmpty { a["tvg-name"] ?: "?" }
                logo = a["tvg-logo"]?.ifBlank { null }
                group = a["group-title"]?.ifBlank { null } ?: "Sonstige"
                pending = true
            } else if (line.startsWith("#EXTGRP:")) {
                group = line.substringAfter(':').trim()
            } else if (!line.startsWith("#") && pending) {
                val k = kindOf(line, group)
                // Serien-Einzelfolgen aus M3U als Filme behandeln (kein Staffel-Index vorhanden)
                out.add(Item(name, line, logo, group, if (k == Kind.SERIES) Kind.MOVIE else k))
                pending = false
            }
        }
        return out
    }
}
