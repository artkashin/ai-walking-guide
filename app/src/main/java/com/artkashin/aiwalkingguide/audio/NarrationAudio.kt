package com.artkashin.aiwalkingguide.audio

import java.io.File
import com.artkashin.aiwalkingguide.tour.spokenText

data class PlaybackCallbacks(val state: (PlaybackState)->Unit,val complete: (String)->Unit,val error: (String)->Unit,val transport: PlaybackTransport?=null)
data class PlaybackTransport(val pause: ()->Unit,val resume: ()->Unit,val stop: ()->Unit)
interface NarrationAudio {
    suspend fun voiceAvailable(): Boolean = true
    suspend fun prepare(text: String): List<File>
    suspend fun prepareStory(item: NarrationItem): List<File> = prepare(item.spokenText())
    fun play(files: List<File>,id: String,title: String)
    fun pause()
    fun resume()
    fun seekTo(position: Long)
    fun stop(clear: Boolean=false)
    fun clearCache()
    fun release()
}
