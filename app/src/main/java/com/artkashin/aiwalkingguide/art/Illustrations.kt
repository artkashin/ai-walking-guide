package com.artkashin.aiwalkingguide.art

import com.artkashin.aiwalkingguide.tour.Poi
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class Crop(val ratio: Float) { COVER(2f), DETAIL(1.5f) }

data class ArtStyle(
    val version: String = "sketchbook-1",
    val direction: String = "Eye-level ink and watercolor on ivory with soft clear edges, forest green #176B59, " +
        "ochre, brick and muted sky blue. Natural daylight, one subject. No lettering, signage, logos or collage."
)

data class Reference(
    val localityId: String, val locality: String, val subjectId: String, val subject: String,
    val details: String, val provenance: String, val asset: String
)

data class Illustration(val reference: Reference, val crop: Crop, val style: ArtStyle = ArtStyle()) {
    val prompt = with(reference) {
        "Paint $subject in $locality. Follow $details. Omit unverified features. " +
            "Keep the subject centered within ${crop.ratio}:1. ${style.direction}"
    }
    val key = MessageDigest.getInstance("SHA-256").digest(
        with(reference) {
            listOf(localityId, locality, subjectId, subject, details, provenance, asset,
                crop.name, style.version, prompt).joinToString("") { "${it.length}:$it" }
        }.toByteArray()
    ).joinToString("") { "%02x".format(it) }
}

/** Only curated identities from the existing authorized search or saved plan. Never match on names. */
class ArtCatalog(private val references: List<Reference>) {
    fun resolve(current: Poi?, plan: List<Poi>, nearby: List<Poi>): Illustration? {
        fun matches(poi: Poi, id: String) = poi.id == id || id in poi.aliases
        fun known(poi: Poi) = references.firstOrNull { matches(poi, it.subjectId) }
            ?: references.firstOrNull { matches(poi, it.localityId) }
        current?.let { poi ->
            // Never show a different stop or a different city during a story.
            return references.firstOrNull { matches(poi, it.subjectId) }?.let { Illustration(it, Crop.DETAIL) }
                ?: references.firstOrNull { matches(poi, it.localityId) }?.let { Illustration(it, Crop.COVER) }
        }
        plan.firstNotNullOfOrNull(::known)?.let { return Illustration(it, Crop.COVER) }
        val cities = nearby.mapNotNull(::known).map { it.localityId }.distinct()
        val city = cities.singleOrNull() ?: return null
        return Illustration(references.first { it.localityId == city }, Crop.COVER)
    }
}

val travelCatalog = ArtCatalog(listOf(
    Reference("wd:Q25331", "Odense, Funen, Denmark", "wd:Q490485", "Andersen museum",
        "yellow corner cottage, tiled roof", "https://en.wikipedia.org/wiki/Hans_Christian_Andersen_Museum", "odense-v1.png"),
    Reference("wd:Q90", "Paris, Île-de-France, France", "wd:Q243", "Eiffel Tower",
        "tapering iron lattice and arches", "https://en.wikipedia.org/wiki/Eiffel_Tower", "paris-v1.png")
))

fun interface IllustrationProvider {
    suspend fun prepare(request: Illustration): ByteArray?
}

class LocalAssets(private val read: (String) -> ByteArray) : IllustrationProvider {
    override suspend fun prepare(request: Illustration): ByteArray? {
        if (request.style != ArtStyle()) return null
        return read("illustrations/" + request.reference.asset)
    }
}

data class ArtAccess(
    val speaking: Boolean = false, val online: Boolean = false, val consent: Boolean = false,
    val entitled: Boolean = false, val quota: Boolean = false
)

private data class Selection(val request: Illustration?, val access: ArtAccess, val generation: Long)

class ArtCache(private val directory: File, private val maxBytes: Long = 8L * 1024 * 1024) {
    private var epoch = 0L
    @Synchronized fun generation() = epoch

    @Synchronized fun clear() {
        epoch++
        directory.deleteRecursively()
    }

    @Synchronized fun read(key: String): ByteArray? {
        val file = File(directory, key)
        if (!file.isFile || file.length() !in 1..maxBytes) return null
        return file.readBytes().also { file.setLastModified(System.currentTimeMillis()) }
    }

    @Synchronized fun write(key: String, bytes: ByteArray, generation: Long) {
        if (generation != epoch || bytes.isEmpty() || bytes.size > maxBytes) return
        directory.mkdirs()
        val temp = File.createTempFile("art", ".tmp", directory)
        try {
            temp.writeBytes(bytes)
            val target = File(directory, key)
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            val older = directory.listFiles().orEmpty().filter { it != target }.sortedBy { it.lastModified() }
            var size = older.sumOf { it.length() } + target.length()
            for (file in older) {
                if (size <= maxBytes) break
                val length = file.length()
                if (file.delete()) size -= length
            }
        } finally {
            temp.delete()
        }
    }
}

/** One visible slot. StateFlow conflates pending selections and collectLatest joins cancelled work. */
class IllustrationSlot(
    scope: CoroutineScope, private val cache: ArtCache, private val local: IllustrationProvider,
    private val remote: IllustrationProvider? = null
) {
    private val selection = MutableStateFlow(Selection(null, ArtAccess(), 0))
    private val result = MutableStateFlow<Pair<String, ByteArray>?>(null)
    val image = result.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            selection.collectLatest { task ->
                val request = task.request ?: return@collectLatest
                val access = task.access
                if (access.speaking || result.value?.first == request.key) return@collectLatest
                try {
                    val cached = cache.read(request.key)
                    val bytes = cached ?: local.prepare(request) ?: if (
                        access.online && access.consent && access.entitled && access.quota
                    ) remote?.prepare(request) else null
                    currentCoroutineContext().ensureActive()
                    if (bytes != null && bytes.isNotEmpty() && task == selection.value) {
                        if (cached == null) cache.write(request.key, bytes, task.generation)
                        publish(task, request.key, bytes)
                    }
                } catch (_: IOException) {
                    // Optional art can disappear during eviction or be absent from an offline pack.
                }
            }
        }
    }

    @Synchronized private fun publish(task: Selection, key: String, bytes: ByteArray) {
        if (task == selection.value && task.generation == cache.generation()) result.value = key to bytes
    }

    @Synchronized fun show(request: Illustration?, access: ArtAccess) {
        if (request?.key != result.value?.first) result.value = null
        selection.value = Selection(request, access, cache.generation())
    }

    @Synchronized fun clear() {
        show(null, ArtAccess())
        cache.clear()
    }
}
