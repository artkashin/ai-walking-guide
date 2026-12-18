package com.artkashin.aiwalkingguide.tour

/** A cheap veto for statistical summaries, never used for explicit user questions. */
internal object WalkEditor {
    private val administrative = Regex(
        """населени|численност|\d+\s+(тысяч\S*\s+)?жител[ея]|человек на|ваканси|рабочи[ех] мест|трудоустройств|муниципалитет.{0,50}(работ|услуг|предлага)|занятост|работодател|квадратных километр|км²|процент|%|indbyggere|befolkning|arbejdspladser|ledige stillinger|population|inhabitants|employers|jobs|vacancies|unemployment""",
        RegexOption.IGNORE_CASE
    )
    private val numbers = Regex("""\d+(?:[.,]\d+)?""")
    private val boundary = Regex("""[.!?\n]+\s*""")

    fun reject(text: String): Boolean {
        if (text.trim().trimEnd('.').equals("SILENCE", true)) return true
        val lines = text.split(boundary).filter { it.any(Char::isLetter) || numbers.containsMatchIn(it) }
        return lines.isEmpty() || lines.count {
            administrative.containsMatchIn(it) || numbers.findAll(it).take(3).count() >= 3
        } * 2 >= lines.size
    }

    private val words = Regex("""\p{L}+(?:-\p{L}+)*""")

    // At most two requests, even if a different article is needed.
    suspend fun choose(primary: Poi, alternate: suspend () -> Poi?, detail: String = "Обычный",
                       write: suspend (Poi, Boolean) -> String): Pair<Poi, String> {
        val museum = primary.id.startsWith("art:")
        val minimum = StoryLengths.minimum(detail)
        var fallback = primary to "SILENCE"
        var best = 0
        fun usable(p: Poi) = museum || !reject(p.extract)
        suspend fun attempt(p: Poi, rewrite: Boolean): Boolean {
            val text = write(p, rewrite)
            if (if (museum) text.trim().trimEnd('.').equals("SILENCE", true) else reject(text)) return false
            val count = words.findAll(text).count()
            if (count > best) {
                best = count
                fallback = p to text
            }
            return count >= minimum
        }
        val tried = usable(primary)
        if (tried && attempt(primary, false)) return fallback
        if (museum && best == 0) return fallback
        val other = if (museum) null else alternate()?.takeIf { it.extract != primary.extract && usable(it) }
        val richer = other?.takeIf { best == 0 || it.extract.length > primary.extract.length }
        if (richer != null) {
            attempt(richer, false)
        } else if (best > 0 && words.findAll(primary.extract).take(100).count() >= 100) {
            attempt(primary, true)
        }
        return fallback
    }
}
