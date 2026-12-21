package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.pack.*
import com.artkashin.aiwalkingguide.tour.Poi
import com.artkashin.aiwalkingguide.tour.Position
import com.artkashin.aiwalkingguide.voice.VoiceCommands
import java.net.URI

internal data class LiveTopic(val title: String, val key: String? = null)
internal data class DiscussionTurn(
    val id: String, val time: Long, val topic: LiveTopic, val question: String, val answer: String,
    val research: String = "", val links: Set<String> = emptySet(), val control: Boolean = false
) {
    fun contains(query: String) = listOf(topic.title, question, answer, research).any { it.contains(query.trim(), true) }
}

internal data class LivePlaceDraft(
    val id: String, val title: String, val answer: String, val fix: Position?,
    val links: Set<String>, val location: Position?, val existing: GuideCard?, val base: String,
    val turns: List<DiscussionTurn>
)

internal object LiveDiscussion {
    // Keep provenance in the portable text so it also survives ZIP export and offline narration.
    const val NOTE = "Заметка из разговора. "
    fun appendNote(base: String, extra: String): String {
        val note = extra.trim().removePrefix(NOTE).trim()
        require(note.isNotEmpty())
        return listOf(base,NOTE + note).filter { it.isNotBlank() }.joinToString("\n\n")
    }

    private val save = Regex("""(?:пожалуйста )?(?:(?:сделай|создай|добавь|сохрани) (?:это |новую |локальную )?(?:достопримечательность|карточку места)|сохрани (?:это место|место|(?:интересные )?факты из (?:обсуждения|разговора)))(?: .*)?""")
    fun command(text: String) = save.matches(VoiceCommands.normalize(text))

    fun match(text: String, catalogue: List<Pair<Poi,List<String>>>, cards: List<GuideCard>): LiveTopic? {
        val words = " " + VoiceCommands.normalize(text) + " "
        fun named(name: String) = " ${VoiceCommands.normalize(name)} " in words
        val builtIn = catalogue.filter { (poi, aliases) -> (aliases + poi.title).any(::named) }
        if (builtIn.size > 1) return null
        builtIn.singleOrNull()?.first?.let { return LiveTopic(it.title,it.id) }
        return cards.singleOrNull { named(it.title) }?.let { LiveTopic(it.title,"awg:${it.id}") }
    }

    fun topic(question: String, named: LiveTopic?, last: LiveTopic?): LiveTopic {
        if (named != null) return named
        val title = LiveWeb.subject(question, "", last?.title.orEmpty())
        if (title.isNotBlank() && !title.equals(last?.title,true)) return LiveTopic(title)
        return last ?: LiveTopic(suggestedTitle(question))
    }

    fun draft(turns: List<DiscussionTurn>, topic: LiveTopic, catalogue: List<Pair<Poi,List<String>>>,
              cards: List<GuideCard>, fix: Position?): LivePlaceDraft {
        require(turns.isNotEmpty())
        val poi = catalogue.firstOrNull { it.first.id == topic.key }?.first
        val existing = poi?.let { cards.linkedCard(it) } ?: cards.singleOrNull { topic.key in it.keys }
        val id = existing?.id ?: topic.key?.takeIf { it.startsWith("awg:") }?.removePrefix("awg:")
            ?: conversationId(topic.key ?: turns.last().id)
        val links = (turns.flatMap { it.links } + listOfNotNull(poi?.source)).filter { url ->
            url.length <= 2048 && runCatching {
                val uri = URI(url)
                uri.scheme == "https" && uri.host != null && uri.userInfo == null
            }.getOrDefault(false)
        }.toSet()
        val base = existing?.russian()?.text ?: poi?.extract.orEmpty()
        val seen = base.split(sentences).map { VoiceCommands.normalize(it) }.toMutableSet()
        val facts = turns.flatMap { turn ->
            turn.research.ifBlank { turn.answer }.trim().split(sentences)
        }.map { it.trim() }.filter { it.isNotBlank() && !it.endsWith("?") && seen.add(VoiceCommands.normalize(it)) }
        return LivePlaceDraft(id, existing?.title ?: topic.title, facts.joinToString(" "), fix, links,
            existing?.location ?: poi?.position, existing, base, turns)
    }

    private val sentences = Regex("""(?<=[.!?])\s+|\n+""")
}
