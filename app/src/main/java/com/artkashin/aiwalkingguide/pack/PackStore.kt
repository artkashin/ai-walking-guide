package com.artkashin.aiwalkingguide.pack

import kotlinx.coroutines.*
import java.io.*
import java.security.MessageDigest
import java.util.zip.*

/** Only generated names are written to disk. Commit the index last. */
internal class PackStore(private val dir: File) {
    private val index get() = File(dir, "manifest.json")
    fun read() = if (index.exists()) GuidePack.read(index.readBytes()) else emptyList()
    fun clear() { dir.deleteRecursively() }
    fun file(path: String): File {
        require(GuidePack.media(path))
        return File(dir, path).also { require(it.isFile) }
    }

    private suspend fun copy(input: InputStream, output: OutputStream, limit: Long, entry: ZipEntry? = null): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val crc = CRC32()
        val block = ByteArray(65536)
        var size = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(block)
            if (n < 0) break
            size += n
            require(size <= limit) { "Файл слишком большой" }
            output.write(block, 0, n)
            crc.update(block, 0, n)
            hash.update(block, 0, n)
        }
        require(size > 0 && (entry == null || (entry.size == size && entry.crc == crc.value))) { "Повреждён файл в ZIP" }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun install(input: InputStream, checkMedia: (File) -> Unit = {}): List<GuideCard> {
        val stage = java.nio.file.Files.createTempDirectory(dir.parentFile!!.toPath(), "incoming").toFile()
        try {
            val archive = File(stage, "input.zip")
            archive.outputStream().use { copy(input, it, 1050L * 1024 * 1024) }
            val incoming = ZipFile(archive).use { zip ->
                require(zip.size() in 1..1002)
                val entries = zip.entries().asSequence().toList()
                require(entries.distinctBy { it.name }.size == entries.size)
                val manifest = requireNotNull(zip.getEntry("manifest.json")) { "Нет manifest.json в корне ZIP" }
                val bytes = ByteArrayOutputStream()
                zip.getInputStream(manifest).use { copy(it, bytes, GuidePack.MAX_JSON.toLong(), manifest) }
                val cards = GuidePack.read(bytes.toByteArray())
                val media = entries.filterNot { it.name == "manifest.json" || it.name == "media/" && it.size == 0L }
                require(media.map { it.name }.toSet() == cards.flatMap { it.files }.toSet()) {
                    "Проверьте список медиафайлов в manifest.json"
                }
                var remaining = 1024L * 1024 * 1024
                val paths = media.associate { e ->
                    val temp = File(stage, "payload")
                    val hash = zip.getInputStream(e).use { stream ->
                        temp.outputStream().use { copy(stream, it, minOf(remaining, 512L * 1024 * 1024), e) }
                    }
                    remaining -= temp.length()
                    val name = hash + "." + e.name.substringAfterLast('.')
                    val ready = File(stage, name)
                    check(temp.renameTo(ready))
                    checkMedia(ready)
                    e.name to "media/$name"
                }
                cards.map { c -> c.copy(locales = c.locales.mapValues { (_, tr) ->
                    tr.copy(audio = tr.audio?.let(paths::getValue), video = tr.video?.let(paths::getValue))
                }) }
            }
            val merged = GuidePack.merge(read(), incoming)
            val payload = GuidePack.write(merged)
            require(GuidePack.read(payload) == merged)
            val files = merged.flatMap { it.files }.distinct()
            require(files.size <= 1000 && files.sumOf { path ->
                val dest = File(dir, path)
                (if (dest.exists()) dest else File(stage, dest.name)).length()
            } <= 1024L * 1024 * 1024) { "Медиатека превышает лимит 1 ГиБ" }
            val pending = File(stage, "manifest.json").apply { writeBytes(payload) }
            currentCoroutineContext().ensureActive()
            File(dir, "media").mkdirs()
            val added = mutableListOf<File>()
            try {
                for (path in files) {
                    val dest = File(dir, path)
                    if (!dest.isFile) {
                        check(File(stage, dest.name).renameTo(dest))
                        added.add(dest)
                    }
                }
                check(pending.renameTo(index))
            } catch (e: Exception) {
                added.forEach { it.delete() }
                throw e
            }
            return merged
        } finally { stage.deleteRecursively() }
    }

    suspend fun addCard(card: GuideCard, existing: GuideCard? = null): List<GuideCard> {
        val current = read()
        // Only an explicit edit of the exact snapshot may extend text. ZIP imports remain additive.
        val merged = if (existing == null) GuidePack.merge(current, listOf(card)) else {
            require(existing.id == card.id && existing in current)
            val tr = requireNotNull(card.russian())
            val tag = existing.locales.keys.firstOrNull { it == "ru" }
                ?: existing.locales.keys.firstOrNull { it.startsWith("ru-") } ?: "ru"
            val old = existing.locales[tag] ?: Translation()
            require(tr.text.orEmpty().startsWith(old.text.orEmpty()))
            val updated = existing.copy(location = existing.location ?: card.location, links = existing.links + card.links,
                locales = existing.locales + (tag to old.copy(title = old.title ?: tr.title, text = tr.text)))
            current.map { if (it.id == existing.id) updated else it }
        }
        val bytes = GuidePack.write(merged)
        require(GuidePack.read(bytes) == merged)
        dir.mkdirs()
        val tmp = File.createTempFile("card-", ".tmp", dir)
        try {
            tmp.writeBytes(bytes)
            currentCoroutineContext().ensureActive()
            check(tmp.renameTo(index))
        } finally { tmp.delete() }
        return merged
    }

    suspend fun export(output: OutputStream) {
        val cards = read()
        require(cards.isNotEmpty())
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(GuidePack.write(cards))
            zip.closeEntry()
            zip.setLevel(0)
            for (path in cards.flatMap { it.files }.distinct()) {
                zip.putNextEntry(ZipEntry(path))
                file(path).inputStream().use { copy(it, zip, 512L * 1024 * 1024) }
                zip.closeEntry()
            }
        }
    }
}
