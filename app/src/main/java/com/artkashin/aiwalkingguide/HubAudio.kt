package com.artkashin.aiwalkingguide

import android.content.Context
import android.media.*
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

/** The group tap and the local output consume the same post-pause Realtime samples.
 * Only the writer touches the AudioTrack. Never block WebView or the UI on a device. */
internal class HubAudio(private val app:Context, private val glasses:Boolean) {
    private val manager=app.getSystemService(AudioManager::class.java)
    private val thread=HandlerThread("Guide-media",Process.THREAD_PRIORITY_AUDIO).apply { start() }
    private val writer=Handler(thread.looper)
    private val pending=AtomicInteger()
    @Volatile private var peer=0
    @Volatile private var closed=false
    @Volatile private var played=0
    @Volatile private var last="Выход ещё не проверен"
    @Volatile private var warning=false
    private var track:AudioTrack?=null
    private var submitted=0L
    private var target=0L
    private var sequence=0
    private var testing=false
    private var preferred:Int?=null

    fun bind(id:Int) {
        peer=id
        played=0
        writer.post { if(!testing) release() }
    }
    fun ready(id:Int,seq:Int)=id>0 && peer==id && seq>0 && played>=seq
    fun offer(id:Int,rate:Int,seq:Int,data:String):Boolean {
        if(closed || id<=0 || peer!=id || seq<0 || rate !in 16000..96000 || data.length!=5464) return false
        if(pending.incrementAndGet()>20) { pending.decrementAndGet(); return false }
        return writer.post {
            try {
                if(!closed && id==peer) {
                    if(testing) release()
                    val pcm=Base64.decode(data,Base64.NO_WRAP)
                    check(pcm.size==4096)
                    play(rate,pcm,seq)
                }
            } catch(_:Exception) { failed() }
            finally { pending.decrementAndGet() }
        }
    }

    // A local signal only. Never sent to the model, microphone stream or group.
    fun test() = tone(false)
    fun signal() = tone(true)
    private fun tone(short:Boolean) {
        writer.post {
            if(closed || (track!=null && !short)) return@post
            try {
                testing=track==null || testing
                val rate=track?.sampleRate ?: 48000
                val count=if(short) rate/6 else 28800
                val pcm=ByteArray(if(short) rate/2 else rate*2)
                for(i in 0 until count) {
                    val fade=minOf(1.0,i/960.0,(count-i)/960.0)
                    val value=(4800*fade*sin(2*PI*620*i/rate)).toInt()
                    pcm[2*i]=value.toByte()
                    pcm[2*i+1]=(value shr 8).toByte()
                }
                play(rate,pcm,0)
            } catch(_:Exception) { failed() }
        }
    }

    private fun bluetooth(d:AudioDeviceInfo)=d.type==AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
        (Build.VERSION.SDK_INT>=31 && d.type==AudioDeviceInfo.TYPE_BLE_HEADSET)
    private fun route(t:AudioTrack) {
        if(!glasses) return
        val choice=runCatching {
            val devices=manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter(::bluetooth)
            val saved=app.getSharedPreferences("hub-m02s",0).getString("address",null)
            devices.singleOrNull { Build.VERSION.SDK_INT>=28 && !saved.isNullOrBlank() && it.address.equals(saved,true) }
                ?: devices.singleOrNull { Regex("M02S|A02S|YJ02",RegexOption.IGNORE_CASE).containsMatchIn(it.productName) }
        }.getOrNull()
        if(preferred!=choice?.id && t.setPreferredDevice(choice)) preferred=choice?.id
    }
    private fun start(rate:Int):AudioTrack {
        val mono=AudioFormat.CHANNEL_OUT_MONO
        val format=AudioFormat.ENCODING_PCM_16BIT
        val size=AudioTrack.getMinBufferSize(rate,mono,format)
        check(size>0)
        val t=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(format).setChannelMask(mono).setSampleRate(rate).build())
            .setBufferSizeInBytes(maxOf(size,rate/3)).setTransferMode(AudioTrack.MODE_STREAM).build()
        track=t
        route(t)
        t.play()
        last=if(testing) "Проверяю выход…" else "Получен звук GPT-Live…"
        writer.postDelayed(probe,100)
        return t
    }
    private fun play(rate:Int,pcm:ByteArray,seq:Int) {
        val t=track ?: start(rate)
        check(t.sampleRate==rate)
        check(t.write(pcm,0,pcm.size,AudioTrack.WRITE_BLOCKING)==pcm.size)
        submitted+=pcm.size/2
        if(seq>0) { sequence=seq; target=submitted }
        writer.removeCallbacks(idle)
        writer.postDelayed(idle,1500)
    }
    private fun observe(t:AudioTrack) {
        val head=t.playbackHeadPosition.toLong() and 0xffffffffL
        if(head<=0L) return
        if(!testing && head>=target && sequence>0) played=sequence
        val out=t.routedDevice ?: return
        val label=when {
            bluetooth(out) -> "Bluetooth · ${out.productName}"
            out.type==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "динамик телефона"
            out.type==AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "разговорный динамик"
            out.type==AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth (звонки) · ${out.productName}"
            else -> out.productName.toString()
        }
        warning=glasses && !bluetooth(out)
        last=(if(testing) "Проверка" else "GPT-Live")+" → "+label
    }
    private val probe:Runnable=object:Runnable {
        override fun run() {
            val t=track ?: return
            try { observe(t); writer.postDelayed(this,120) }
            catch(_:Exception) { failed() }
        }
    }
    private val idle:Runnable=Runnable {
        try {
            val t=track ?: return@Runnable
            observe(t)
            if(t.playbackHeadPosition==0 || sequence>played) last="Android не подтвердил воспроизведение"
        } catch(_:Exception) { failed() } finally { release() }
    }
    private fun failed() {
        last="Ошибка звука Android · проверьте мультимедиа"
        release()
    }
    private fun release() {
        writer.removeCallbacks(probe)
        writer.removeCallbacks(idle)
        track?.let { t -> runCatching { t.pause(); t.flush() }; t.release() }
        track=null
        preferred=null
        submitted=0
        sequence=0
        target=0
        testing=false
    }
    fun status():String {
        if(!closed && glasses) writer.post { track?.let { runCatching { route(it) } } }
        val volume=manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max=manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return "Последний выход · $last · $volume/$max"+
            (if(volume==0) " · включите громкость мультимедиа" else "")+
            (if(warning) " · Для очков включите Bluetooth → M02S → Мультимедиа" else "")
    }
    fun close() {
        closed=true
        peer=0
        writer.post { release(); thread.quitSafely() }
    }
}
