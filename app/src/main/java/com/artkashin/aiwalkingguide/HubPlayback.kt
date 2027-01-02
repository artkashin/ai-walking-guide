package com.artkashin.aiwalkingguide

import android.media.AudioAttributes
import android.media.MediaPlayer
import kotlinx.coroutines.*
import java.io.File

/** Runs on Main. Keep the WebRTC microphone open during synthesis and gate it
 * only when Android is ready to start the local voice. */
internal suspend fun playHubStory(
    files:List<File>,
    canStart:()->Boolean,
    beforeStart:()->Unit,
    onProgress:()->Unit,
    group:com.artkashin.aiwalkingguide.group.GroupHost?=null
) {
    check(files.isNotEmpty())
    var confirmed=false
    for(file in files) {
        currentCoroutineContext().ensureActive()
        val player=MediaPlayer()
        var detach:(()->Unit)?=null
        try {
            val prepared=CompletableDeferred<Unit>()
            val finished=CompletableDeferred<Unit>()
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            player.setOnErrorListener { _,what,extra ->
                val error=IllegalStateException("MediaPlayer $what/$extra")
                prepared.completeExceptionally(error)
                finished.completeExceptionally(error)
                true
            }
            player.setDataSource(file.absolutePath)
            player.setOnPreparedListener { prepared.complete(Unit) }
            player.setOnCompletionListener { finished.complete(Unit) }
            player.prepareAsync()
            withTimeout(8000) { prepared.await() }
            currentCoroutineContext().ensureActive()
            if(!confirmed) {
                if(!canStart()) return
                beforeStart()
            }
            player.start()
            detach=group?.startStory(file) { player.currentPosition }
            withTimeout(8000) {
                while(!finished.isCompleted && player.currentPosition<100) delay(50)
            }
            if(finished.isCompleted) finished.await()
            if(!confirmed) {
                confirmed=true
                onProgress()
            }
            withTimeout(player.duration.coerceAtLeast(1000).toLong()+8000) { finished.await() }
        } finally {
            detach?.invoke()
            player.release()
        }
    }
}
