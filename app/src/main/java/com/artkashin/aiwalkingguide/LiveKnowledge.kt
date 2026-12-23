package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.voice.VoiceCommands
import org.json.JSONObject

/** No model or network call here. A delegation carries an opaque ID, never a search instruction. */
internal object LiveKnowledge {
    private val offline = Regex("""(?:^| )(?:без интернета|без веб поиска|не (?:ищи|проверяй|обновляй|гугли|заходи в интернет|лезь в интернет|нужно искать|надо искать|надо обновлять|нужно обновлять|хочу искать)|не (?:надо|нужно) (?:лезть в интернет|в интернет)|только (?:по|из|в) (?:моей |личной |нашей |локальной )?(?:баз[еы]|карточк[еи]|заметок)|по моим заметкам)(?: |$)""")
    private val refresh = Regex("""(?:^| )(?:обнови(?:те)?|перепроверь(?:те)?|проверь(?:те)?|(?:сделай|запусти|выполни) (?:веб поиск|поиск в (?:интернете|сети))|загугли|погугли|поищи(?:те)?|(?:найди|посмотри|уточни|ищи) (?:в интернете|в сети|онлайн|на сайте)|обновить (?:данные|сведения|информацию)|актуализируй|что изменилось|refresh|search the web)(?: |$)""")
    private val localRequest = Regex("""(?:^| )(?:из|по|в) (?:моей |нашей |личной |локальной )?(?:баз[еы]|карточк[еи]|заметках|заметок)(?: |$)""")
    private val shortQuestion = Regex("""^(?:а )?(?:что было дальше|что дальше|продолжай|кто (?:там )?работает|какие (?:компании|фирмы|организации)|часы работы|до скольки|сколько стоит(?: вход| билет)?|когда открыто|какой адрес|расскажи подробнее|что еще|когда (?:открыли|построили)|подробнее)(?: |$)""")
    private val general = Regex("""^(?:расскажи(?:те)?(?: мне)? (?:о|об|про)|что ты знаешь (?:о|об|про)) """)
    private val question = Regex("""(?:^| )(?:расскажи(?:те)? (?:мне )?(?:о|об|про)|достопримечательност[ьяи]|(?:что|кто) (?:находится|работает) в|часы работы|сколько стоит|когда открыто|какие (?:компании|организации|фирмы))(?: |$)""")

    private val cancel = Regex("""(?:пожалуйста )?(?:(?:останови|остановите|остановить|прекрати|прекратить|отмени|отменить|закончи|стоп) (?:веб )?(?:поиск|исследование)|хватит искать|перестань искать|больше не ищи)(?: пожалуйста)?""")
    fun stopSearch(text: String) = cancel.matches(VoiceCommands.normalize(text))

    fun localOnly(text: String): Boolean {
        val q = VoiceCommands.normalize(text)
        return offline.containsMatchIn(q) || localRequest.containsMatchIn(q)
    }

    fun refreshRequested(text: String) = !localOnly(text) && refresh.containsMatchIn(VoiceCommands.normalize(text))

    fun followUp(text: String, previous: String): String {
        if (previous.isBlank() || LiveGuide.asksWhere(text)) return ""
        val q = VoiceCommands.normalize(text)
        val inferred = LiveWeb.subject(text,"",previous)
        if (inferred.isNotBlank()) return if (inferred == previous) previous else ""
        if (Regex(""" (?:про|об|о) """).containsMatchIn(q)) return ""
        return if (shortQuestion.containsMatchIn(q) || refreshRequested(text)) previous else ""
    }

    fun asksForFacts(text: String) = question.containsMatchIn(VoiceCommands.normalize(text))

    // A generic story can always be told from a nonempty card. Questions about a
    // specific detail may need another delegation after Live reads the supplied facts.
    fun generalStory(text: String, title: String): Boolean {
        val q = VoiceCommands.normalize(text)
        return general.containsMatchIn(q) && q.replaceFirst(general,"") == VoiceCommands.normalize(title)
    }

    // A distinctive name in a saved note can identify the card even when the
    // question doesn't name the place (for example "Где работает Adaptive?").
    private val properName = Regex("""[a-zA-Z]{4,}|[А-ЯЁ][а-яё]{4,}""")
    fun names(text: String): Set<String> = properName.findAll(text)
        .filter { it.range.first > 0 || it.value.first() in 'A'..'Z' }
        .map { it.value.lowercase() }.filterNot { it in uninformative }.toSet()

    private val split = Regex("""(?<=[.!?])\s+|\n+""")
    private val uninformative = setOf("расскажи","какой","какая","какие","когда","здесь","этого","подробнее","сейчас","место","покажи","находится")

    /** Use the full local text to find details before bounding the Live context. */
    fun excerpt(facts: String, query: String, title: String = "", limit: Int = 1200): String {
        if (facts.length <= limit) return facts
        val skip = VoiceCommands.normalize(title).split(' ').toSet() + uninformative
        val terms = VoiceCommands.normalize(query).split(' ').filter { it.length >= 4 && it !in skip }
            .map { it.take(5) }.toSet()
        val pieces = facts.split(split).filter { it.isNotBlank() }
        val best = if (terms.isEmpty()) null else pieces.maxByOrNull { part ->
            terms.count { part.contains(it,ignoreCase = true) }
        }?.takeIf { part -> terms.any { part.contains(it,true) } }
        if (best == null) return facts.take(limit/2-2) + " … " + facts.takeLast(limit/2-2)
        val index = facts.indexOf(best)
        val offset = terms.map { best.indexOf(it,ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: 0
        val start = (index + (offset - limit/3).coerceAtLeast(0)).coerceAtMost(facts.length-limit)
        return facts.substring(start, start + limit)
    }
}

internal enum class LookupRoute { LOCAL, CHECK_CARD, WEB, DISABLED, NONE }

/** One spoken question owns this state. Duplicate IDs and transcript fragments cannot escalate a lookup. */
internal class QuestionSearch {
    var stopped = false
        private set
    fun stop() { stopped = true }

    var attempted = false
        private set
    var result: JSONObject? = null
    var notice: String? = null
    private var offeredText = ""
    private var offeredTitle = ""
    private var offeredFacts = ""
    private var offeredToken = ""

    fun route(text: String, token: String, place: JSONObject?, enabled: Boolean): LookupRoute {
        if (stopped || LiveKnowledge.stopSearch(text)) return LookupRoute.NONE
        val hasFacts = !place?.optString("facts").isNullOrBlank()
        val fallback = if (hasFacts) LookupRoute.LOCAL else LookupRoute.NONE
        if (text.isBlank() || LiveKnowledge.localOnly(text) ||
            text.contains("куда дальше",true) || LiveDiscussion.command(text)) return fallback
        val external = if (enabled) LookupRoute.WEB else LookupRoute.DISABLED
        if (LiveGuide.asksWhere(text) && (place == null || !LiveKnowledge.refreshRequested(text))) return fallback
        if (LiveKnowledge.refreshRequested(text)) return external
        if (!hasFacts) return if (token.isNotEmpty() || LiveKnowledge.asksForFacts(text)) external else fallback
        val title = place?.optString("title").orEmpty()
        if (!enabled || LiveKnowledge.generalStory(text,title) || place?.optBoolean("story") == true) return LookupRoute.LOCAL
        // Only a new request AFTER the local answer to a client delegation indicates
        // missing detail. A delayed first delegation must still get the local card.
        if (offeredText == text && offeredTitle == title && offeredFacts == place?.optString("facts") &&
            offeredToken.isNotEmpty() &&
            token.isNotEmpty() && token != offeredToken) return LookupRoute.WEB
        return LookupRoute.CHECK_CARD
    }

    fun offered(text: String, place: JSONObject, token: String) {
        if (token.isBlank()) return
        offeredText = text
        offeredTitle = place.optString("title")
        offeredFacts = place.optString("facts")
        offeredToken = token
    }

    fun claim(): Boolean {
        if (attempted || stopped) return false
        attempted = true
        return true
    }
}
