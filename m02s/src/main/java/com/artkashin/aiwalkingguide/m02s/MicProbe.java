package com.artkashin.aiwalkingguide.m02s;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.*;
import android.os.*;
import java.util.*;

/** One foreground test. Keep only scalar metering, never persist or transmit the audio. */
@SuppressLint("MissingPermission")
final class MicProbe {
    interface Listener {
        void note(String text);
        void meter(String text);
        void stable();
        void failed(String reason);
    }
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final AudioManager am;
    private final Listener listener;
    private final boolean hfp;
    private final String mac;
    private final MicStats stats=new MicStats();
    private volatile MicStats camera, after;
    void cameraStarted() { camera=new MicStats(); }
    void imageReady() { after=new MicStats(); }
    private AudioDeviceInfo target;
    private volatile boolean closed;
    private boolean legacySco, requested, changedMode, confirmed;
    private volatile long lastRead;
    private long started;
    private int priorMode;

    MicProbe(Context ctx,boolean hfp,String mac,Listener listener) {
        this.am=ctx.getSystemService(AudioManager.class);
        this.hfp=hfp;
        this.listener=listener;
        this.mac=mac;
    }
    private static String address(AudioDeviceInfo d) {
        return Build.VERSION.SDK_INT>=28 ? d.getAddress() : "";
    }
    static boolean glassesName(String s) {
        String name=s.toUpperCase(Locale.ROOT);
        return name.contains("M02S") || name.contains("YJ02");
    }
    private AudioDeviceInfo select(AudioDeviceInfo[] options) {
        AudioDeviceInfo found=null;
        int matches=0;
        for(AudioDeviceInfo d:options) {
            if(!hfp && d.getType()==AudioDeviceInfo.TYPE_BUILTIN_MIC) return d;
            if(!hfp || d.getType()!=AudioDeviceInfo.TYPE_BLUETOOTH_SCO) continue;
            if(mac.equalsIgnoreCase(address(d))) return d;
            if(glassesName(String.valueOf(d.getProductName()))) {
                found=d; matches++;
            }
        }
        return matches==1?found:null;
    }
    void start() {
        started=SystemClock.elapsedRealtime();
        if(am==null || am.getMode()!=AudioManager.MODE_NORMAL) {
            listener.failed("Аудиоканал занят · завершите звонок или голосовой чат"); return;
        }
        priorMode=am.getMode();
        if(hfp) {
            am.setMode(AudioManager.MODE_IN_COMMUNICATION);
            changedMode=true;
            if(Build.VERSION.SDK_INT>=31) {
                target=select(am.getAvailableCommunicationDevices().toArray(new AudioDeviceInfo[0]));
                if(target==null || !am.setCommunicationDevice(target)) {
                    listener.failed("HFP M02S недоступен · включите «Звонки» в Bluetooth и отключите другие гарнитуры"); return;
                }
                requested=true;
            } else {
                if(!am.isBluetoothScoAvailableOffCall()) {
                    listener.failed("Android не поддерживает SCO вне звонка"); return;
                }
                legacySco=true;
                am.startBluetoothSco();
                am.setBluetoothScoOn(true);
            }
        } else {
            target=select(am.getDevices(AudioManager.GET_DEVICES_INPUTS));
            if(target==null) { listener.failed("Микрофон телефона недоступен"); return; }
        }
        ui.post(this::awaitRoute);
        ui.postDelayed(this::watch,500);
    }
    private void awaitRoute() {
        if(closed) return;
        try {
            if(hfp && Build.VERSION.SDK_INT>=31) {
                AudioDeviceInfo active=am.getCommunicationDevice();
                if(active==null || active.getId()!=target.getId()) {
                    ui.postDelayed(this::awaitRoute,150); return;
                }
            } else if(legacySco && SystemClock.elapsedRealtime()-started<1200) {
                ui.postDelayed(this::awaitRoute,150); return;
            }
            new Thread(this::read,"M02S-meter").start();
        } catch(RuntimeException e) { listener.failed("Маршрут Android · "+e.getClass().getSimpleName()); }
    }
    private void watch() {
        if(closed) return;
        long now=SystemClock.elapsedRealtime();
        if(!confirmed && now-started>9000) {
            listener.failed("Нет подтверждения микрофона за 9 с · проверьте маршрут и разрешения"); return;
        }
        if(confirmed && now-lastRead>1400) { listener.failed("Нет аудиоданных более 1,4 с"); return; }
        ui.postDelayed(this::watch,300);
    }
    private boolean correct(AudioDeviceInfo d) {
        if(d==null) return false;
        if(!hfp) return d.getType()==AudioDeviceInfo.TYPE_BUILTIN_MIC;
        if(d.getType()!=AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return false;
        String actual=address(d);
        if(Build.VERSION.SDK_INT<31) return mac.equalsIgnoreCase(actual) || glassesName(String.valueOf(d.getProductName()));
        String chosen=address(target);
        if(!chosen.isEmpty() && !actual.isEmpty()) return chosen.equalsIgnoreCase(actual);
        AudioDeviceInfo active=am.getCommunicationDevice();
        return active!=null && active.getId()==target.getId();
    }
    private void post(Runnable action) { ui.post(()->{ if(!closed) action.run(); }); }
    private void read() {
        AudioRecord recorder=null;
        try {
            int channel=AudioFormat.CHANNEL_IN_MONO, pcm=AudioFormat.ENCODING_PCM_16BIT;
            int min=AudioRecord.getMinBufferSize(MicStats.RATE,channel,pcm);
            if(min<=0) throw new IllegalStateException("PCM 16k");
            recorder=new AudioRecord(hfp?MediaRecorder.AudioSource.VOICE_COMMUNICATION:MediaRecorder.AudioSource.MIC,
                    MicStats.RATE,channel,pcm,Math.max(min*2,6400));
            if(!hfp && !recorder.setPreferredDevice(target)) throw new IllegalStateException("built-in");
            if(closed) return;
            recorder.startRecording();
            if(recorder.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException();
            short[] buf=new short[320];
            long since=-1, nextUpdate=0;
            int route=-1, lastType=-1, high=-96;
            boolean reported=false;
            String name=hfp?"HFP / SCO":"Микрофон телефона";
            while(!closed) {
                int n=recorder.read(buf,0,buf.length,AudioRecord.READ_NON_BLOCKING);
                if(n<0) { post(()->listener.failed("Ошибка чтения PCM · "+n)); return; }
                if(n==0) { SystemClock.sleep(6); continue; }
                long now=SystemClock.elapsedRealtime();
                AudioDeviceInfo source=recorder.getRoutedDevice();
                int type=source==null?0:source.getType();
                if(!correct(source) || (route!=-1 && route!=source.getId())) {
                    if(route!=-1) { post(()->listener.failed("Вход изменился · тип "+type+" · тест прерван")); return; }
                    if(type!=lastType) { post(()->listener.note("Жду "+name+" · текущий тип входа "+type)); lastType=type; }
                    continue;
                }
                if(route==-1) {
                    route=source.getId();
                    since=now;
                    post(()->listener.note("Вход подтверждён · "+name+" · тип "+type+" · PCM 16 кГц"));
                }
                lastRead=now;
                high=Math.max(high,stats.add(buf,n,now));
                MicStats part=after!=null?after:camera;
                if(part!=null) part.add(buf,n,now);
                if(now>=nextUpdate) {
                    int db=high; high=-96; nextUpdate=now+250;
                    post(()->listener.meter(name+"   ·   "+db+" dBFS"));
                }
                if(!reported && now-since>=1200) {
                    reported=true;
                    post(()->{ confirmed=true; listener.stable(); });
                }
            }
        } catch(RuntimeException e) {
            post(()->listener.failed("Микрофон · "+e.getClass().getSimpleName()));
        } finally {
            if(recorder!=null) recorder.release();
        }
    }
    String summary() { return stats.summary(); }
    void report() {
        if(camera!=null) listener.note("Во время камеры · "+camera.summary());
        if(after!=null) listener.note("После JPEG · "+after.summary());
        listener.note("Итого · "+stats.summary());
    }
    void close() {
        closed=true;
        ui.removeCallbacksAndMessages(null);
        try {
            if(requested && Build.VERSION.SDK_INT>=31) am.clearCommunicationDevice();
            if(legacySco) { am.setBluetoothScoOn(false); am.stopBluetoothSco(); }
        } catch(RuntimeException ignored) {}
        try { if(changedMode) am.setMode(priorMode); } catch(RuntimeException ignored) {}
    }
}
