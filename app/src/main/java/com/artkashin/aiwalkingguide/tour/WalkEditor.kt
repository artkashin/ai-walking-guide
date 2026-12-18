package com.artkashin.aiwalkingguide.tour

/** A cheap veto for statistical summaries, never used for explicit user questions. */
internal object WalkEditor {
    private val administrative = Regex(
        """населени|численност|\d+\s+(тысяч\S*\s+)?жител[ея]|человек на|ваканси|рабочи[ех] мест|трудоустройств|муниципалитет.{0,50}(работ|услуг|предлага)|занятост|работодател|квадратных километр|км²|процент|%|population|inhabitants|employers|jobs|vacancies|unemployment""",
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

    suspend fun choose(primary: Poi, alternate: suspend () -> Poi?, write: suspend (Poi) -> String): Pair<Poi, String> {
        suspend fun attempt(material: Poi): String? {
            if (reject(material.extract)) return null
            return write(material).takeUnless(::reject)
        }
        attempt(primary)?.let { return primary to it }
        val other = alternate()
        if (other != null && other.extract != primary.extract) {
            attempt(other)?.let { return other to it }
        }
        return primary to "SILENCE"
    }
}
