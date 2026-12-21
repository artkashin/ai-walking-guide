package com.artkashin.aiwalkingguide.pack

import com.artkashin.aiwalkingguide.routes.RouteFormat
import com.artkashin.aiwalkingguide.tour.Position
import com.google.gson.*
import java.net.URI
import java.util.Locale
import java.util.UUID

data class Translation(val title: String? = null, val text: String? = null,
                       val audio: String? = null, val video: String? = null)

data class GuideCard(val id: String, val location: Position? = null,
                     val xrefs: Set<String> = emptySet(), val links: Set<String> = emptySet(),
                     val locales: Map<String, Translation> = emptyMap()) {
    val keys get() = xrefs + "awg:$id"
    val files get() = locales.values.flatMap { listOfNotNull(it.audio, it.video) }
    val title get() = locales.entries.firstOrNull { it.key.startsWith("ru") && it.value.title != null }?.value?.title
        ?: locales.values.firstNotNullOfOrNull { it.title } ?: id
}

internal object GuidePack {
    const val MAX_JSON = 4 * 1024 * 1024
    private val reference = Regex("wd:Q[1-9][0-9]{0,17}|wiki:[a-z][a-z0-9-]{0,19}:[1-9][0-9]{0,17}|odensezoo:[a-z0-9-]{1,100}")
    private val audio = Regex("media/[a-zA-Z0-9_-]{1,120}[.](mp3|wav|m4a|aac|ogg|opus|flac)")
    private val video = Regex("media/[a-zA-Z0-9_-]{1,120}[.](mp4|webm)")
    fun media(path: String) = audio.matches(path) || video.matches(path)
    private fun uuid(s: String) = UUID.fromString(s).toString().also { require(it == s) }
    private fun JsonObject.only(vararg names: String) {
        require(keySet().all { it in names }) { "Неизвестное поле в пакете" }
    }
    private fun JsonObject.field(name: String) = get(name)?.takeUnless { it.isJsonNull }
    private fun JsonElement.string(max: Int): String {
        require(isJsonPrimitive && asJsonPrimitive.isString && asString.length <= max)
        return asString.trim()
    }
    private fun JsonObject.optional(name: String, max: Int) = field(name)?.string(max)?.ifEmpty { null }
    private fun JsonObject.list(name: String) = field(name)?.asJsonArray?.map { it.string(2048) }?.toSet().orEmpty()
    private fun JsonObject.coordinate(name: String) = getAsJsonPrimitive(name).also { require(it.isNumber) }.asDouble

    fun read(bytes: ByteArray): List<GuideCard> {
        val root = RouteFormat.parse(bytes, "pack", MAX_JSON)
        root.only("format", "schemaVersion", "objects")
        return root.getAsJsonArray("objects").map { element ->
            val obj = element.asJsonObject
            obj.only("id", "location", "xrefs", "links", "locales")
            val id = uuid(requireNotNull(obj.optional("id", 36)) { "Сначала присвойте объекту UUID" })
            val location = obj.field("location")?.asJsonObject?.let {
                it.only("lat", "lon")
                Position(it.coordinate("lat"), it.coordinate("lon"))
            }
            val refs = obj.list("xrefs")
            for (ref in refs) {
                if (ref.startsWith("awg:")) uuid(ref.removePrefix("awg:"))
                else require(reference.matches(ref)) { "Проверьте xrefs у $id" }
            }
            val links = obj.list("links")
            for (url in links) {
                val uri = URI(url)
                require(uri.scheme == "https" && uri.host != null && uri.userInfo == null)
            }
            val translations = mutableMapOf<String, Translation>()
            for ((tag, value) in obj.field("locales")?.asJsonObject?.entrySet().orEmpty()) {
                require(tag.length <= 48 && tag.matches(Regex("[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,8})*")))
                val language = Locale.Builder().setLanguageTag(tag).build().toLanguageTag()
                require(language !in translations)
                val entry = value.asJsonObject
                entry.only("title", "text", "audio", "video")
                translations[language] = Translation(entry.optional("title", 240), entry.optional("text", 100000),
                    entry.optional("audio", 160)?.also { require(audio.matches(it)) },
                    entry.optional("video", 160)?.also { require(video.matches(it)) })
            }
            GuideCard(id, location, refs, links, translations)
        }.also { require(it.isNotEmpty()) }
    }

    fun write(cards: List<GuideCard>): ByteArray {
        val rows = cards.map { card ->
            mapOf("id" to card.id, "location" to card.location?.let { mapOf("lat" to it.lat, "lon" to it.lon) },
                "xrefs" to card.xrefs, "links" to card.links, "locales" to card.locales.mapValues { (_, tr) ->
                    mapOf("title" to tr.title, "text" to tr.text, "audio" to tr.audio, "video" to tr.video)
                })
        }
        return Gson().toJson(mapOf("format" to "ai-walking-guide.pack", "schemaVersion" to 1, "objects" to rows)).toByteArray()
    }

    // Additive updates. Never merge by name, coordinates, or a shared bibliography.
    fun merge(existing: List<GuideCard>, incoming: List<GuideCard>): List<GuideCard> {
        val result = existing.toMutableList()
        for (next in incoming) {
            val keys = next.keys
            val hits = result.indices.filter { result[it].keys.any(keys::contains) }
            require(hits.size <= 1) { "Неоднозначные ссылки у ${next.id}" }
            val index = hits.singleOrNull()
            val old = index?.let { result[it] } ?: GuideCard(next.id)
            fun <T> fill(a: T?, b: T?, name: String): T? {
                require(a == null || b == null || a == b) { "Конфликт $name у ${old.id}" }
                return a ?: b
            }
            val aliases = (old.xrefs + keys) - "awg:${old.id}"
            require(aliases.count { it.startsWith("wd:") } <= 1) { "Разные Wikidata ID у ${old.id}" }
            val translations = old.locales.toMutableMap()
            for ((lang, b) in next.locales) {
                val a = translations[lang] ?: Translation()
                translations[lang] = Translation(fill(a.title, b.title, "$lang.title"), fill(a.text, b.text, "$lang.text"),
                    fill(a.audio, b.audio, "$lang.audio"), fill(a.video, b.video, "$lang.video"))
            }
            val card = GuideCard(old.id, fill(old.location, next.location, "location"), aliases, old.links + next.links, translations)
            if (index == null) result.add(card) else result[index] = card
        }
        require(result.size <= 500) { "В библиотеке помещается до 500 объектов" }
        return result
    }
}

// A live place can carry both a Wikidata ID and several language-specific page IDs.
// Ambiguous metadata must not attach an unrelated recording to the place.
internal fun List<GuideCard>.linkedCard(place: com.artkashin.aiwalkingguide.tour.Poi): GuideCard? {
    val identities = place.aliases + place.id
    val keys = identities + identities.filter { it.startsWith("odense:") || it.startsWith("wd:") }
        .map { "awg:${conversationId(it)}" }
    val card = singleOrNull { it.keys.any(keys::contains) } ?: return null
    if ((keys + card.xrefs).count { it.startsWith("wd:") } > 1) return null
    return card
}
