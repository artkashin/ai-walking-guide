package com.artkashin.aiwalkingguide.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import kotlinx.coroutines.*

/** Private, durable recordings. Never use a document provider's path as a local path. */
internal class LocalTracks(private val context: Context) {
    private val dir get() = File(context.noBackupFilesDir, "local-tracks")
    private val extensions = setOf("mp3", "wav", "m4a", "aac", "ogg", "opus", "flac")

    fun items(): List<NarrationItem> = dir.listFiles().orEmpty()
        .filter { it.isFile && it.extension in extensions }
        .sortedBy { it.name.lowercase() }
        .map { NarrationItem(it.name, null, "", "LOCAL", title = it.nameWithoutExtension.replace('_', ' ')) }

    fun file(item: NarrationItem): File {
        require(item.kind == "LOCAL" && item.id == File(item.id).name)
        return File(dir, item.id).also { require(it.isFile && it.extension in extensions) }
    }

    fun clear() { dir.deleteRecursively() }

    suspend fun add(uri: Uri) = withContext(Dispatchers.IO) {
        require(uri.scheme == "content")
        val resolver = context.contentResolver
        val raw = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: error("No filename")
        val ext = raw.substringAfterLast('.', "").lowercase()
        val title = raw.substringBeforeLast('.').trim()
        require(ext in extensions && title.isNotEmpty() && title.none { it == '/' || it == '\\' || it.isISOControl() })
        dir.mkdirs()
        val dest = File(dir, "$title.$ext")
        val tmp = File.createTempFile("audio", ".part", dir)
        try {
            val job = currentCoroutineContext()
            checkNotNull(resolver.openInputStream(uri)).use { input ->
                tmp.outputStream().buffered().use { output ->
                    val buf = ByteArray(65536)
                    var size = 0L
                    while (true) {
                        job.ensureActive()
                        val count = input.read(buf)
                        if (count < 0) break
                        size += count
                        require(size <= 256L * 1024 * 1024)
                        output.write(buf, 0, count)
                    }
                }
            }
            val media = MediaMetadataRetriever()
            try {
                media.setDataSource(tmp.path)
                require(media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
                require((media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) > 0)
            } finally { media.release() }
            job.ensureActive()
            check(tmp.renameTo(dest))
        } finally { tmp.delete() }
    }
}
