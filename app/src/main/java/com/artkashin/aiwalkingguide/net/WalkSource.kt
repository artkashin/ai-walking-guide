package com.artkashin.aiwalkingguide.net

import com.artkashin.aiwalkingguide.tour.*

/** Fetch by a Wikipedia ID already found nearby. Never follow URLs supplied by a route. */
internal object WalkSource {
    private val zones = mapOf(
        "Copenhagen" to "da", "Paris" to "fr", "Berlin" to "de", "Vienna" to "de",
        "Stockholm" to "sv", "Oslo" to "no", "Helsinki" to "fi", "Warsaw" to "pl",
        "Rome" to "it", "Madrid" to "es", "Lisbon" to "pt", "Amsterdam" to "nl",
        "Prague" to "cs", "Budapest" to "hu", "Athens" to "el", "Kyiv" to "uk",
        "Tokyo" to "ja", "Seoul" to "ko", "Istanbul" to "tr", "Vilnius" to "lt",
        "Riga" to "lv", "Tallinn" to "et", "Bucharest" to "ro", "Sofia" to "bg"
    )
    private val languages = zones.values.toSet() + setOf("ru", "en")
    val hosts = languages.map { "$it.wikipedia.org" }.toSet()

    // Offline hints. No coordinates go to a separate geocoding service.
    fun editions(p: Position, zone: String = java.util.TimeZone.getDefault().id): List<String> {
        val local = when {
            p.lat in 54.55..57.78 && p.lon in 8.0..12.65 -> "da"
            p.lat in 54.95..55.32 && p.lon in 14.6..15.2 -> "da"
            p.lat in 48.5..49.2 && p.lon in 1.8..3.0 -> "fr"
            else -> zones[zone.substringAfterLast('/')]
        }
        return listOfNotNull(local, "ru", "en").distinct()
    }

    fun merge(results: List<Poi>) = results.groupBy { it.id }.values.map { group ->
        val best = group.firstOrNull { !WalkEditor.reject(it.extract) } ?: group.first()
        best.copy(aliases = group.flatMap { it.aliases }.toSet())
    }

    private val page = Regex("wiki:(${languages.joinToString("|")}):([1-9][0-9]{0,15})")
    private val skip = Regex("населени|демограф|административ|муниципал|экономик|примечани|ссылки|литератур|источники|см\\. также|befolkning|indbyggertal|erhverv|henvisninger|kilder|noter|eksterne links|références|démographie|population|demograph|administrat|government|economy|references|external links|see also", RegexOption.IGNORE_CASE)
    private val interesting = Regex("истори|архитектур|происхожден|предани|строительств|описани|культур|historie|arkitektur|opførelse|bygning|kultur|beskrivelse|histoire|patrimoine|history|architecture|origin|construction|design|culture", RegexOption.IGNORE_CASE)

    fun pageId(p: Poi): Pair<String, String>? {
        for (alias in p.aliases + p.id) {
            val (_, lang, id) = page.matchEntire(alias)?.groupValues ?: continue
            if (p.source.startsWith("https://$lang.wikipedia.org/wiki/")) return lang to id
        }
        return null
    }

    fun select(article: String, intro: String): String {
        val sections = article.split(Regex("(?m)^==(?!=)")).drop(1)
        val selected = sections.mapNotNull { section ->
            val heading = section.substringBefore("==").trim()
            if (skip.containsMatchIn(heading)) return@mapNotNull null
            val body = section.substringAfter("==", "").trim()
            if (body.isEmpty()) return@mapNotNull null
            interesting.containsMatchIn(heading) to (heading.take(80) + "\n" + body.take(1850))
        }.sortedByDescending { it.first }.take(3)
        if (selected.isEmpty()) {
            val lead = article.substringBefore("\n==").trim()
            return (if (lead.length > intro.length) lead else intro).take(5500)
        }
        return (intro.take(850) + "\n" + selected.joinToString("\n") { it.second }).take(5500)
    }
}
