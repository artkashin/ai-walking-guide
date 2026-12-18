package com.artkashin.aiwalkingguide.tour

import com.artkashin.aiwalkingguide.audio.NarrationItem

private val words = Regex("""[\p{L}\p{N}]+""")
private val sentenceEnd = Regex("""[.!?…](?=\s|$)|[\r\n]""")
private val spaces = Regex("""\s+""")

private fun normalized(text: String) = words.findAll(text.lowercase().replace('ё', 'е'))
    .joinToString(" ") { it.value }

/** All playback paths, including bookmark restoration, must synthesize the same timeline. */
internal fun NarrationItem.spokenText(): String {
    val place = poi ?: return text
    if (kind == "FOLLOW_UP" || text.isBlank() || text.trim().trimEnd('.').equals("SILENCE", true)) return text
    val photo = kind == "MUSEUM" || place.id.startsWith("art:")
    val name = (if (photo) place.title.substringBefore(" — ") else place.title)
        .replace(spaces, " ").trim().trimEnd('.', '!', '?')
    val key = normalized(name)
    if (key.isEmpty() || key == "неизвестно") return text
    val start = text.trimStart().take(180)
    val first = start.take(sentenceEnd.find(start)?.range?.first ?: start.length)
    if (" ${normalized(first)} ".contains(" $key ")) return text
    val topic = if (photo) "На снимке, предположительно, $name." else "Это $name."
    return "$topic\n\n$text"
}
