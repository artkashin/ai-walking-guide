package com.artkashin.aiwalkingguide.audio

import android.content.Context
import android.speech.tts.TextToSpeech
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.media.MediaMetadataRetriever
import androidx.media3.session.MediaSession
import androidx.media3.common.MediaMetadata
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.artkashin.aiwalkingguide.net.ServiceFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class RussianSpeaker(private val context: Context, private val onState: (PlaybackState)->Unit, private val onComplete: (String)->Unit,private val onError: (String)->Unit,transport: PlaybackTransport?=null): NarrationAudio {
    internal val local = AndroidSpeech(context.applicationContext)
    internal val gemini = ExperimentalGemini()
    private val providers = SpeechProviders(local, gemini)
    private val preferences = context.getSharedPreferences("speech-settings", Context.MODE_PRIVATE)
    internal var cloud = SpeechChoice(SpeechSource.GEMINI,
        GeminiSpeech.models.find { it == preferences.getString("cloudModel", null) } ?: GeminiSpeech.models.first(),
        GeminiSpeech.voices.find { it == preferences.getString("cloudVoice", null) } ?: GeminiSpeech.voices.first(),
        Delivery.entries.find { it.name == preferences.getString("cloudStyle", null) } ?: Delivery.NORMAL)
        set(value) {
            field = value
            preferences.edit().putString("cloudModel", value.model).putString("cloudVoice", value.voice)
                .putString("cloudStyle", value.delivery.name).apply()
        }
    private suspend fun selected() = if (gemini.enabled) cloud else local.selected()
    private val preview = Preview()
    private val directory = File(context.cacheDir, "speech").apply { mkdirs() }
    private val preparation = SpeechPreparation(directory, ::duration)
    internal val diagnostics get() = preparation.diagnostics
    private var itemId=""
    private var title=""
    private var explicitlyStopped=false
    private var endedReported=false
    private var durations=emptyList<Long>()
    private val fileDurations=ConcurrentHashMap<String,Long>()
    private val handler=Handler(Looper.getMainLooper())
    private val player=ExoPlayer.Builder(context.applicationContext).build().apply {
        setAudioAttributes(AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).setUsage(C.USAGE_MEDIA).build(),true)
        setHandleAudioBecomingNoisy(true)
        addListener(object: Player.Listener {
            override fun onEvents(player: Player,events: Player.Events) { publish() }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { publish();onError(itemId) }
        })
    }
    private val sessionPlayer=if(transport==null)player else object: ForwardingPlayer(player) {
        override fun play() = transport.resume()
        override fun pause() = transport.pause()
        override fun stop() = transport.stop()
        override fun setPlayWhenReady(playWhenReady: Boolean) = if(playWhenReady)transport.resume() else transport.pause()
    }
    private val mediaSession=MediaSession.Builder(context.applicationContext,sessionPlayer).setId("guide-${java.util.UUID.randomUUID()}").build()
    private val ticker=object: Runnable { override fun run() { publish();handler.postDelayed(this,250) } }
    fun snapshot(): PlaybackState {
        val current=player.currentMediaItemIndex
        if(current in durations.indices && player.duration>0 && durations[current]<=0)durations=durations.toMutableList().also{it[current]=player.duration}
        val total=durations.sum()
        val position=(durations.take(current.coerceAtLeast(0)).sum()+player.currentPosition.coerceAtLeast(0)).coerceIn(0,total.coerceAtLeast(0))
        val phase=when {
            itemId.isEmpty()->PlaybackPhase.EMPTY
            player.playerError!=null->PlaybackPhase.ERROR
            explicitlyStopped->PlaybackPhase.STOPPED
            player.playbackState==Player.STATE_IDLE->PlaybackPhase.STOPPED
            player.playbackState==Player.STATE_ENDED->PlaybackPhase.COMPLETED
            player.playbackState==Player.STATE_BUFFERING && player.playWhenReady->PlaybackPhase.BUFFERING
            player.isPlaying->PlaybackPhase.PLAYING
            else->PlaybackPhase.PAUSED
        }
        return PlaybackState(itemId,title,phase,position,total)
    }
    private fun publish() {
        val s=snapshot();onState(s)
        if(s.phase==PlaybackPhase.COMPLETED && !endedReported) { endedReported=true;onComplete(s.id) }
    }
    init { handler.post(ticker) }

    override suspend fun voiceAvailable() = selected() != null

    internal suspend fun preview(text: String, choice: SpeechChoice) {
        require(text == SAMPLE || text == EXTENDED)
        preview.start({ prepareVoice(text, choice) }) { play(it, "preview", "Пример озвучки") }
    }

    internal fun cancelPreview() {
        preview.cancel()
        if (itemId == "preview") stop(true)
    }

    override suspend fun prepare(text: String): List<File> = withContext(Dispatchers.Main) {
        val choice = selected() ?: throw ServiceFailure("Выберите установленный русский голос в настройках гида.")
        val files = prepareVoice(text, choice)
        if (choice != selected()) throw ServiceFailure("Голос изменён. Повторите озвучку.")
        files
    }

    private suspend fun prepareVoice(text: String, choice: SpeechChoice): List<File> {
        val provider = providers.select(choice, gemini.enabled)
        val engineVersion = if (choice.source == SpeechSource.ANDROID) local.version(choice.model) else 1
        val prepared = preparation.prepare(choice, engineVersion, text, provider,
            minOf(1800, TextToSpeech.getMaxSpeechInputLength() - 1))
        if (choice.source == SpeechSource.GEMINI && !gemini.enabled) throw ServiceFailure("Gemini отключён.")
        fileDurations.clear()
        return prepared.map { (file, ms) -> fileDurations[file.path] = ms; file }
    }
    private fun duration(file: File): Long {
        val reader=MediaMetadataRetriever()
        return try { reader.setDataSource(file.path);reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0L }
        catch(_: Exception){0L} finally { reader.release() }
    }
    override fun play(files: List<File>,id: String,title: String) {
        require(files.isNotEmpty())
        preparation.pinned = files.toSet()
        itemId=id;this.title=title;explicitlyStopped=false;endedReported=false
        durations=files.map{fileDurations[it.path]?:duration(it)}
        player.setMediaItems(files.map { MediaItem.Builder().setUri(Uri.fromFile(it)).setMediaId(id).setMediaMetadata(MediaMetadata.Builder().setTitle(title).build()).build() })
        player.play();player.prepare();publish()
    }
    override fun pause() { player.pause();publish() }
    override fun resume() {
        if(player.mediaItemCount==0)return
        explicitlyStopped=false
        if(player.playbackState==Player.STATE_ENDED){player.seekToDefaultPosition(0);endedReported=false}
        if(player.playbackState==Player.STATE_IDLE)player.prepare()
        player.play();publish()
    }
    override fun seekTo(position: Long) {
        if(durations.isEmpty() || durations.sum()<=0)return
        val playing=player.playWhenReady && player.playbackState!=Player.STATE_ENDED && !explicitlyStopped
        val (index,offset)=PlaybackTimeline.locate(durations,position)
        explicitlyStopped=false;endedReported=false
        player.seekTo(index,offset)
        if(player.playbackState==Player.STATE_IDLE)player.prepare()
        player.playWhenReady=playing;publish()
    }
    override fun stop(clear: Boolean) {
        preview.cancel();local.cancel();gemini.cancel()
        explicitlyStopped=true;player.pause();player.stop()
        if(player.mediaItemCount>0)player.seekToDefaultPosition(0)
        if(clear){preparation.pinned = emptySet();itemId="";title="";durations=emptyList();player.clearMediaItems()}
        publish()
    }
    override fun clearCache() { stop(true);directory.listFiles()?.forEach{it.delete()} }
    override fun release() { handler.removeCallbacks(ticker);stop(true);gemini.disable();local.release();mediaSession.release();player.release() }
}
