package com.artkashin.aiwalkingguide.routes

import com.artkashin.aiwalkingguide.tour.*
import com.google.gson.*
import com.google.gson.stream.*
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.Locale

internal const val MAX_BYTES = 1024 * 1024

internal fun InputStream.routeBytes(): ByteArray = use {
    val result = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        require(result.size() + n <= MAX_BYTES) { "Файл больше 1 МиБ" }
        result.write(buffer,0,n)
    }
    result.toByteArray()
}

internal fun ByteArray.digest() = MessageDigest.getInstance("SHA-256").digest(this)
    .joinToString("") { "%02x".format(it) }

internal data class Summary(val id: String, val revision: Int, val title: String, val city: String,
    val language: String, val minutes: Int?, val distanceM: Int?, val count: Int) {
    fun caption() = listOfNotNull(city, minutes?.let { "$it мин" }, distanceM?.let { "≈ $it м" },
        "Остановок · $count").joinToString("  ·  ")
}

internal data class WalkFile(val info: Summary, val description: String, val stops: List<Poi>,
    val hash: String, val origin: String)
internal data class CatalogEntry(val info: Summary, val href: String, val hash: String)

internal object RouteFormat {
    private val place = Regex("wd:Q[1-9][0-9]{0,17}")
    private val slug = Regex("[a-zA-Z0-9_-]{1,80}")

    // Check duplicate keys before constructing a tree. Limit depth even for unknown extensions.
    private fun JsonReader.value(depth: Int): JsonElement {
        require(depth <= 12)
        return when (peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().also { obj ->
                beginObject()
                while (hasNext()) {
                    val key = nextName()
                    require(!obj.has(key)) { "В файле повторяется поле JSON" }
                    obj.add(key, value(depth+1))
                }
                endObject()
            }
            JsonToken.BEGIN_ARRAY -> JsonArray().also { items ->
                beginArray()
                while (hasNext()) { require(items.size() < 500); items.add(value(depth+1)) }
                endArray()
            }
            JsonToken.STRING -> JsonPrimitive(nextString())
            JsonToken.NUMBER -> JsonPrimitive(nextString().also { require(it.length <= 40) }
                .toBigDecimal().also { require(it.scale() in -100..100) })
            JsonToken.BOOLEAN -> JsonPrimitive(nextBoolean())
            JsonToken.NULL -> { nextNull(); JsonNull.INSTANCE }
            else -> error("Ожидалось значение JSON")
        }
    }

    internal fun parse(bytes: ByteArray, kind: String, limit: Int = MAX_BYTES): JsonObject {
        require(bytes.size <= limit)
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        require(!text.trimStart().startsWith("<")) { "Получена веб-страница. Скачайте файл и нажмите «Открыть файл»." }
        return JsonReader(text.reader()).use {
            it.strictness = Strictness.STRICT
            val obj = it.value(0).asJsonObject
            require(it.peek() == JsonToken.END_DOCUMENT)
            require(obj.string("format") == "ai-walking-guide.$kind" && obj.int("schemaVersion") == 1) {
                "Неверный тип файла или версия формата. Поддерживается v1."
            }
            obj
        }
    }

    private fun JsonObject.string(key: String, max: Int = 160): String {
        val p = getAsJsonPrimitive(key)
        require(p != null && p.isString && p.asString.isNotBlank() && p.asString.length <= max)
        return p.asString.trim()
    }
    private fun JsonObject.number(key: String) = getAsJsonPrimitive(key).also { require(it.isNumber) }.asBigDecimal
    private fun JsonObject.int(key: String) = number(key).intValueExact().also { require(it > 0) }
    private fun JsonObject.optional(key: String) = if (has(key)) int(key) else null
    private fun JsonObject.summary(count: Int): Summary {
        require(count in 1..150)
        val id = string("id")
        require(UUID.fromString(id).toString() == id.lowercase())
        val language = string("language")
        Locale.Builder().setLanguageTag(language).build()
        return Summary(id.lowercase(), int("revision"), string("title"), string("city"), language,
            optional("minutes"), optional("distanceM"), count)
    }

    fun catalog(bytes: ByteArray): List<CatalogEntry> {
        val entries = parse(bytes, "catalog").getAsJsonArray("routes").map {
            val item = it.asJsonObject
            val path = item.string("href", 512)
            require(path.split('/').all { part -> part.matches(Regex("[a-zA-Z0-9_-][a-zA-Z0-9_.-]*")) })
            val hash = item.string("sha256")
            require(hash.matches(Regex("[0-9a-f]{64}")))
            CatalogEntry(item.summary(item.int("stopCount")), path, hash)
        }
        require(entries.distinctBy { it.info.id to it.info.revision }.size == entries.size)
        return entries
    }

    fun read(bytes: ByteArray, origin: String = "file", expected: CatalogEntry? = null): WalkFile {
        val hash = bytes.digest()
        require(expected == null || expected.hash == hash) { "Контрольная сумма маршрута не совпадает" }
        val root = parse(bytes, "route")
        val list = root.getAsJsonArray("stops")
        val info = root.summary(list.size())
        require(expected == null || expected.info == info) { "Описание в каталоге не совпадает с файлом" }
        val ids = mutableSetOf<String>()
        val places = mutableSetOf<String>()
        val stops = list.mapIndexed { index, item ->
            try {
                val p = item.asJsonObject
                val id = p.string("id")
                require(slug.matches(id) && ids.add(id))
                val key = if (p.has("placeId")) p.string("placeId").also { require(place.matches(it)) }
                    else "route:${info.id}:$id"
                require(places.add(key))
                val source = if (p.has("source")) p.string("source", 2048).also {
                    val uri = URI(it)
                    require(uri.scheme == "https" && uri.host != null && uri.userInfo == null)
                } else ""
                Poi(key, p.string("title"), Position(p.number("lat").toDouble(), p.number("lon").toDouble()), "", source)
            } catch (_: Exception) { throw IllegalArgumentException("Проверьте остановку №${index+1} и повторы мест") }
        }
        return WalkFile(info, if (root.has("description")) root.string("description",2000) else "", stops, hash, origin)
    }

    // Construct an allowlist from scratch. Never serialize a Poi, session or source URL.
    fun export(plan: ProgramVersion, city: String, stops: List<Poi>): ByteArray {
        require(stops.isNotEmpty() && stops.all { it in plan.stops })
        val complete = stops == plan.stops
        val root = JsonObject().apply {
            addProperty("format","ai-walking-guide.route")
            addProperty("schemaVersion",1)
            addProperty("id",if (complete) plan.program else UUID.randomUUID().toString())
            addProperty("revision",if (complete) plan.number else 1)
            addProperty("title",plan.name)
            addProperty("city",city.trim())
            addProperty("language","ru")
            add("stops", JsonArray().also { array ->
                stops.forEachIndexed { index, poi ->
                    array.add(JsonObject().apply {
                        addProperty("id","stop-${index+1}")
                        if (place.matches(poi.id)) addProperty("placeId",poi.id)
                        addProperty("title",poi.title)
                        addProperty("lat",poi.position.lat)
                        addProperty("lon",poi.position.lon)
                    })
                }
            })
        }
        return root.toString().toByteArray().also { read(it) }
    }
}
