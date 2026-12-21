package com.artkashin.aiwalkingguide.pack

import com.artkashin.aiwalkingguide.audio.NarrationItem
import com.artkashin.aiwalkingguide.tour.*
import java.util.UUID

internal fun suggestedTitle(question: String): String {
    val subject = question.trim().replace(Regex(
        """(?iu)^.*?(?:расскажи(?:те)?|рассказать|знаешь|знаете|поищи|найди)\s+(?:мне\s+)?(?:о|об|про)\s+"""), "")
    return subject.split(Regex("""(?iu)[,?!\n]|\s+как о\s+"""), limit = 2).first()
        .trim(' ', '«', '»', '"', '.').take(120)
}

internal fun conversationId(answerId: String): String =
    UUID.nameUUIDFromBytes("guide-answer:$answerId".toByteArray()).toString()

internal fun Position.freshForPlace(now: Long) =
    accuracy in 0.1f..25f && fixElapsedRealtimeMs?.let { now - it in 0..30000L } == true

internal fun GuideCard.russian() = locales["ru"] ?: locales.entries.firstOrNull { it.key.startsWith("ru-") }?.value

internal fun GuideCard.walkPlace(): Poi? {
    val point = location ?: return null
    val tr = russian() ?: return null
    val title = tr.title ?: return null
    val text = tr.text ?: return null
    return Poi("awg:$id", title, point, text, "guide-pack:$id")
}

internal fun GuideState.withLocalPlaces(): List<Poi> {
    val here = position ?: return pois
    if (!active || replay || cards.isEmpty()) return pois
    val linked = pois.mapNotNull { cards.linkedCard(it)?.id }.toSet()
    val visible = pois.map { p ->
        val card = cards.linkedCard(p)
        if (p.id.startsWith("awg:") || card?.id == conversationId(p.id)) card?.walkPlace() ?: p else p
    }
    return visible + cards.filterNot { it.id in linked }.mapNotNull { it.walkPlace() }
        .filter { here.distance(it.position) <= 2000 }
}

internal fun GuideState.localNarration(p: Poi): NarrationItem? {
    if (!p.source.startsWith("guide-pack:")) return null
    val card = cards.firstOrNull { "awg:${it.id}" == p.id } ?: return null
    val tr = card.russian() ?: return null
    return NarrationItem(tr.audio ?: p.id, p, tr.text ?: return null,
        if (tr.audio == null) "PACK_TEXT" else "PACK")
}
