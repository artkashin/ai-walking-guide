package com.artkashin.aiwalkingguide.m02s;

import android.graphics.*;
import android.os.*;

final class PhotoProbe {
    interface Listener {
        void note(String text);
        void progress(String text);
        void image(Bitmap bitmap);
        void finishVideo(String reason);
    }
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final Ble ble;
    private final Listener listener;
    private final Thumbnail photo=new Thumbnail();
    private final long started=SystemClock.elapsedRealtime();
    private boolean ready, receiving, done, closed;
    private int retries;
    PhotoProbe(Ble ble, Listener listener) {
        this.ble=ble; this.listener=listener;
    }
    void start() {
        listener.note("Снимок · говорите до появления фото и ещё 2 с");
        listener.progress("Жду новый снимок · до 6 с");
        timer.postDelayed(()->{
            if(!ready) listener.finishVideo("Нет подтверждения нового фото (02) за 6 с");
        },6000);
        timer.postDelayed(()->listener.finishVideo("Лимит загрузки фото · 25 с"),25000);
        ble.shoot();
    }
    void ready() {
        if(ready || closed) return;
        ready=true;
        listener.note("Фото готово за "+elapsed()+" мс · получаю JPEG");
        listener.progress("Загрузка фото по Bluetooth");
        timer.postDelayed(()->{ receiving=true; request(); },350);
    }
    private long elapsed() { return SystemClock.elapsedRealtime()-started; }
    private final Runnable stalled=this::retry;
    private void retry() {
        if(retries++==0) {
            listener.note("Повтор блока "+photo.received());
            request();
        } else listener.finishVideo("Нет ответа JPEG · блок "+photo.received());
    }
    private void request() {
        timer.postDelayed(stalled,2200);
        ble.requestBlock(photo);
    }
    void receive(byte[] p) {
        if(!receiving || closed || done) return;
        try {
            if(!photo.accept(p)) return;
            timer.removeCallbacks(stalled);
            retries=0;
            if(photo.received()!=photo.total()) {
                listener.progress("Загрузка фото · "+photo.received()+" / "+photo.total()+" блоков");
                request();
                return;
            }
            byte[] jpeg=photo.complete();
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,opts);
            if(opts.outWidth<=0 || opts.outHeight<=0 || (long)opts.outWidth*opts.outHeight>12000000)
                throw new IllegalArgumentException("Недопустимый размер фото");
            opts.inJustDecodeBounds=false;
            int width=opts.outWidth, height=opts.outHeight;
            opts.inSampleSize=1;
            while(Math.max(width,height)/opts.inSampleSize>1536)
                opts.inSampleSize*=2;
            Bitmap bitmap=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,opts);
            if(bitmap==null) throw new IllegalArgumentException("Ошибка декодирования");
            done=true;
            timer.removeCallbacksAndMessages(null);
            listener.image(bitmap);
            if(closed) return;
            listener.note("JPEG · "+width+"×"+height+" · "+jpeg.length+" Б · "+photo.total()+" блоков · "+elapsed()+" мс");
            listener.progress("Фото получено · говорите ещё 2 с");
            timer.postDelayed(()->listener.finishVideo("Фото получено · проверьте сигнал в журнале"),2000);
        } catch(IllegalArgumentException ex) { listener.finishVideo("Фото · "+ex.getMessage()); }
    }
    void close() {
        closed=true;
        timer.removeCallbacksAndMessages(null);
        ble.cancelPhoto();
    }
}
