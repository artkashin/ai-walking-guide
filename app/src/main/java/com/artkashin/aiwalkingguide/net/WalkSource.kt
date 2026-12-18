package com.artkashin.aiwalkingguide.net

import com.artkashin.aiwalkingguide.tour.Poi

/** Fetch by a Wikipedia ID already found nearby. Never follow URLs supplied by a route. */
internal object WalkSource {
    private val page = Regex("wiki:(ru|en):([1-9][0-9]{0,15})")
    private val skip = Regex("населени|демограф|административ|муниципал|экономик|примечани|ссылки|литератур|источники|см\\. также|population|demograph|administrat|government|economy|references|external links|see also", RegexOption.IGNORE_CASE)
    private val interesting = Regex("истори|архитектур|происхожден|предани|строительств|описани|культур|history|architecture|origin|construction|design|culture", RegexOption.IGNORE_CASE)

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
