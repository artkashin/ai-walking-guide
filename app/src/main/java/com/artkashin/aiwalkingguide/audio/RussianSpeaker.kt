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
import com.artkashin.aiwalkingguide.tour.spokenText
import java.util.concurrent.ConcurrentHashMap

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class RussianSpeaker(private val context: Context, private val onState: (PlaybackState)->Unit, private val onComplete: (String)->Unit,private val onError: (String)->Unit,transport: PlaybackTransport?=null): NarrationAudio {
    internal val local = AndroidSpeech(context.applicationContext)
    internal val gemini = ExperimentalGemini()
    private val piper = PiperSpeech(context.applicationContext)
    private val providers = SpeechProviders(local, gemini, piper)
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
    internal suspend fun liveChoice(): SpeechChoice {
        val model = preferences.getString("liveModel", null)
        if (model == "android") local.selected()?.let { return it }
        val voice = bundledVoices.find { it.model == model } ?: dmitri
        return voice.copy(delivery = Delivery.entries.find { it.name == preferences.getString("liveStyle", null) } ?: Delivery.NORMAL)
    }

    internal fun setLive(choice: SpeechChoice) {
        require(choice.source != SpeechSource.GEMINI)
        if (choice.source == SpeechSource.ANDROID) local.choice = choice
        preferences.edit().putString("liveModel", if (choice.source == SpeechSource.ANDROID) "android" else choice.model)
            .putString("liveStyle", choice.delivery.name).apply()
    }
    private val recordings = File(context.noBackupFilesDir, "prepared-gemini").apply { mkdirs() }
    private val archive = SpeechPreparation(recordings, ::duration, 256L * 1024 * 1024)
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

    override suspend fun voiceAvailable() = true

    internal suspend fun preview(text: String, choice: SpeechChoice) {
        require(text == SAMPLE || text == EXTENDED)
        preview.start({ prepareVoice(text, choice) }) { play(it, "preview", "Пример озвучки") }
    }

    internal fun cancelPreview() {
        preview.cancel()
        if (itemId == "preview") stop(true)
    }

    override suspend fun prepare(text: String): List<File> = withContext(Dispatchers.Main) {
        val choice = liveChoice()
        if (choice.source == SpeechSource.ANDROID) return@withContext prepareVoice(text, choice)
        offlinePlayback({ prepareVoice(text, choice) }, {
            val fallback = local.selected() ?: throw ServiceFailure("Встроенный голос недоступен. Установите русский голос Android.")
            prepareVoice(text, fallback)
        })
    }

    internal suspend fun record(item: NarrationItem, choice: SpeechChoice) {
        require(item.recordable && gemini.enabled && choice == cloud)
        archive.prepare(choice, 1, item.spokenText(), gemini)
    }

    internal suspend fun recorded(item: NarrationItem) = item.recordable && archive.cached(cloud, 1, item.spokenText()) != null

    override suspend fun prepareStory(item: NarrationItem): List<File> {
        val text = item.spokenText()
        if (item.recordable) archive.cached(cloud, 1, text)?.let { return rememberFiles(it) }
        return prepare(text)
    }

    private suspend fun prepareVoice(text: String, choice: SpeechChoice): List<File> {
        val provider = providers.select(choice, gemini.enabled)
        val engineVersion = if (choice.source == SpeechSource.ANDROID) local.version(choice.model) else 1
        val prepared = preparation.prepare(choice, engineVersion, text, provider,
            if (choice.source == SpeechSource.PIPER) 320 else minOf(1800, TextToSpeech.getMaxSpeechInputLength() - 1))
        if (choice.source == SpeechSource.GEMINI && !gemini.enabled) throw ServiceFailure("Gemini отключён.")
        return rememberFiles(prepared)
    }
    private fun rememberFiles(prepared: List<Pair<File, Long>>): List<File> {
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
        archive.pinned = preparation.pinned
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
        if(clear){archive.pinned = emptySet();preparation.pinned = emptySet();itemId="";title="";durations=emptyList();player.clearMediaItems()}
        publish()
    }
    override fun clearCache() { stop(true);recordings.listFiles()?.forEach{it.delete()};directory.listFiles()?.forEach{it.delete()} }
    override fun release() { handler.removeCallbacks(ticker);stop(true);gemini.disable();local.release();piper.release();mediaSession.release();player.release() }
}
