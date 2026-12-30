package com.artkashin.aiwalkingguide.m02s;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Explicit foreground-only test of the glasses' own Opus microphone.
 * One worker owns the decoder. Only levels and counters leave it.
 */
final class SpeechProbe {
    private final Ble ble;
    private final PreviewActivity screen;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final HandlerThread thread=new HandlerThread("M02S-Opus");
    private Handler worker;
    private MediaCodec codec;
    private volatile boolean closed;
    private boolean sent;
    private int frames, rejected;
    private volatile int decoded;
    private long positionUs, started, nextMeter;
    private volatile MicStats stats;
    private int sampleRate=48000, channels=1;
    SpeechProbe(Ble ble, PreviewActivity screen) { this.ble=ble; this.screen=screen; }

    void start() {
        screen.progress("Подготовка прямого микрофона…");
        thread.start();
        worker=new Handler(thread.getLooper());
        ui.postDelayed(()->{ if(!sent) finish("Декодер звука не готов"); },3500);
        worker.post(()->{
            try {
                codec=MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS);
                codec.configure(format(),null,null,0);
                codec.start();
                post(this::listen);
            } catch(Exception ex) { post(()->finish("Декодер Opus недоступен")); }
        });
    }
    static MediaFormat format() {
        MediaFormat f=MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS,16000,1);
        ByteBuffer head=ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN);
        head.put(new byte[]{'O','p','u','s','H','e','a','d',1,1});
        head.putShort((short)0).putInt(16000).putShort((short)0).put((byte)0);
        f.setByteBuffer("csd-0",ByteBuffer.wrap(head.array()));
        f.setByteBuffer("csd-1",ByteBuffer.allocate(8));
        f.setByteBuffer("csd-2",ByteBuffer.wrap(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putLong(80000000L).array()));
        return f;
    }
    private void post(Runnable action) { ui.post(()->{ if(!closed) action.run(); }); }
    private void listen() {
        sent=true;
        started=SystemClock.elapsedRealtime();
        screen.note("Прямой микрофон · 9 с · без камеры и телефонного микрофона");
        screen.progress("После сигнала говорите вслух до конца проверки");
        ui.postDelayed(this::beat,3000);
        ui.postDelayed(()->{
            MicStats data=stats;
            finish(frames==0?"Очки не прислали звук по Bluetooth":decoded==0?"Звук пришёл, но не декодирован":
                data!=null && data.hasSignal()?"Прямой микрофон · есть сигнал после запуска":"Звук получен · нет сигнала после запуска");
        },9000);
        ble.startSpeech();
    }
    private void beat() {
        if(closed) return;
        ble.keepSpeech();
        if(!closed && SystemClock.elapsedRealtime()-started<5500) ui.postDelayed(this::beat,3000);
    }
    void receive(byte[] payload) {
        if(closed || !sent) return;
        long elapsed=SystemClock.elapsedRealtime()-started;
        if(++frames==1) screen.note("Прямой микрофон · получен 59 · "+payload.length+" Б · "+elapsed+" мс");
        int offset=Wire.speechOffset(payload.length);
        if(offset<0) { rejected++; return; }
        worker.post(()->{
            try {
                for(int pos=offset;pos<payload.length && !closed;pos+=40) {
                    drain();
                    int slot=codec.dequeueInputBuffer(8000);
                    if(slot<0) continue;
                    ByteBuffer input=codec.getInputBuffer(slot);
                    input.clear();
                    input.put(payload,pos,40);
                    codec.queueInputBuffer(slot,0,40,positionUs,0);
                    positionUs+=20000;
                    drain();
                }
            } catch(RuntimeException ex) { post(()->finish("Ошибка декодирования Opus")); }
        });
    }
    private void drain() {
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        while(!closed) {
            int slot=codec.dequeueOutputBuffer(info,0);
            if(slot==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat out=codec.getOutputFormat();
                sampleRate=out.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                channels=out.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                if(channels<1 || channels>2) throw new IllegalStateException("channels");
                stats=new MicStats(sampleRate);
                continue;
            }
            if(slot<0) return;
            try {
                int count=info.size/(2*channels);
                if(count==0) continue;
                decoded++;
                // Do not mistake the glasses' startup chime for the user's voice.
                if(info.presentationTimeUs<1600000) continue;
                ByteBuffer pcm=codec.getOutputBuffer(slot).order(ByteOrder.LITTLE_ENDIAN);
                short[] mono=new short[count];
                for(int i=0;i<count;i++) mono[i]=pcm.getShort(info.offset+2*i*channels);
                if(stats==null) stats=new MicStats(sampleRate);
                long now=SystemClock.elapsedRealtime();
                int db=stats.add(mono,count,now);
                if(now>=nextMeter) {
                    nextMeter=now+200;
                    post(()->screen.meter("Прямой микрофон · "+db+" dBFS"));
                }
            } finally { codec.releaseOutputBuffer(slot,false); }
        }
    }
    private void finish(String reason) { if(!closed) screen.finishVideo(reason); }
    void close() {
        if(closed) return;
        closed=true;
        ui.removeCallbacksAndMessages(null);
        if(sent) ble.stopSpeech();
        if(worker!=null) {
            worker.removeCallbacksAndMessages(null);
            worker.post(()->{
                try { if(codec!=null) codec.release(); }
                finally { thread.quitSafely(); }
            });
        }
        screen.note("Прямой микрофон · сообщений "+frames+" · неверный размер "+rejected+" · декодировано "+decoded);
        MicStats data=stats;
        if(data!=null) screen.note("Прямой микрофон после сигнала · "+data.summary());
    }
}
