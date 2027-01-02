package com.artkashin.aiwalkingguide.m02s;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.app.AlertDialog;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.graphics.Bitmap;
import android.os.*;
import android.widget.ArrayAdapter;
import java.util.*;

/** One foreground Live call owns this connection and its existing CaptureGate token.
 * Discovery and user selection precede signaling. No camera command until Live is ready. */
@SuppressLint("MissingPermission")
public final class WalkCamera implements Ble.Listener, PhotoProbe.Listener, AutoCloseable {
    public interface Host {
        void linked();
        void frame(Bitmap image, long takenAt);
        void failed(String reason);
    }
    private final Host host;
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final ArrayList<BluetoothDevice> devices=new ArrayList<>();
    private BluetoothLeScanner scanner;
    private ArrayAdapter<String> rows;
    private AlertDialog dialog;
    private Ble ble;
    private PhotoProbe photo;
    private Direct video;
    private String mac, label;
    public interface VideoHost {
        void progress(String text);
        void jpeg(byte[] bytes);
    }
    public void stream(Context context,VideoHost listener) {
        if(closed || !linked || video!=null || photo!=null) return;
        video=new Direct(context,ble,mac,label,null,new Direct.Listener() {
            public void note(String text) {}
            public void progress(String text) { if(!closed) listener.progress(text); }
            public void finishVideo(String reason) { fail(reason); }
            public void rendered(int frames,long ms) {}
        });
        // At most one sample awaiting main-thread delivery.
        java.util.concurrent.atomic.AtomicBoolean busy=new java.util.concurrent.atomic.AtomicBoolean();
        video.sample=bytes->{
            if(!busy.compareAndSet(false,true)) return;
            long time=SystemClock.elapsedRealtime();
            timer.post(()->{
                busy.set(false);
                if(!closed && SystemClock.elapsedRealtime()-time<1200) listener.jpeg(bytes);
            });
        };
        try { video.begin(context); }
        catch(RuntimeException e) { fail("Не удалось запустить Wi-Fi Direct"); }
    }
    private boolean closed, linked;
    private String target;
    private Context watching;
    private BluetoothDevice selected;
    private boolean remember;
    private static final String STORE="hub-m02s";
    private static final String DEVICE="address";

    public static boolean remembered(Context screen) {
        return screen.getSharedPreferences(STORE,0).contains(DEVICE);
    }

    /** Only dial a device actually seen now, with a previously selected address or a
     * unique Android bond. A matching advertised name alone is not consent. */
    public void watch(Context screen) {
        try {
            BluetoothManager bm=screen.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter=bm==null?null:bm.getAdapter();
            if(adapter==null || !adapter.isEnabled()) { fail("Bluetooth выключен"); return; }
            target=screen.getSharedPreferences(STORE,0).getString(DEVICE,null);
            if(target==null) {
                for(BluetoothDevice d:adapter.getBondedDevices()) {
                    String name=d.getName();
                    if(name==null || !name.toUpperCase(Locale.ROOT).matches(".*(M02S|YJ02).*")) continue;
                    if(target!=null) { fail("Выберите свои очки в настройках"); return; }
                    target=d.getAddress();
                }
            }
            if(target==null) { fail("Очки не выбраны"); return; }
            watching=screen;
            for(BluetoothDevice d:bm.getConnectedDevices(BluetoothProfile.GATT)) {
                if(target.equals(d.getAddress())) { connect(screen,d); return; }
            }
            scanner=adapter.getBluetoothLeScanner();
            if(scanner==null) { fail("Поиск недоступен"); return; }
            scanner.startScan(Collections.singletonList(new ScanFilter.Builder().setDeviceAddress(target).build()),
                new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(),callback);
            timer.postDelayed(()->fail("Нет сигнала"),9000);
        } catch(RuntimeException e) { fail("Bluetooth недоступен"); }
    }

    public void bind(Activity screen) {
        remember=true;
        watching=screen;
        choose(screen);
    }

    private long shotAt;
    private final ScanCallback callback=new ScanCallback() {
        @Override public void onScanResult(int type,ScanResult result) {
            if(closed || scanner==null) return;
            try {
                if(target!=null) {
                    if(target.equals(result.getDevice().getAddress())) connect(watching,result.getDevice());
                    return;
                }
                String name=result.getScanRecord()==null?null:result.getScanRecord().getDeviceName();
                offer(result.getDevice(),name!=null?name:result.getDevice().getName());
            } catch(SecurityException e) { fail("Нет доступа к Bluetooth"); }
        }
        @Override public void onScanFailed(int code) {
            if(scanner!=null) fail("Ошибка поиска M02S · "+code);
        }
    };
    public WalkCamera(Host host) { this.host=host; }
    public void choose(Activity screen) {
        try {
            BluetoothManager bm=screen.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter=bm==null?null:bm.getAdapter();
            if(adapter==null || !adapter.isEnabled() || (scanner=adapter.getBluetoothLeScanner())==null) {
                fail("Включите Bluetooth и повторите"); return;
            }
            rows=new ArrayAdapter<>(screen,android.R.layout.simple_list_item_1);
            dialog=new AlertDialog.Builder(screen).setTitle("Поиск M02S · 12 с")
                .setAdapter(rows,(d,i)->connect(screen,devices.get(i)))
                .setNegativeButton("Отмена",(d,i)->fail("Запуск отменён"))
                .setOnCancelListener(d->fail("Запуск отменён")).show();
            scanner.startScan(null,new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),callback);
            for(BluetoothDevice d:adapter.getBondedDevices())
                if(d.getType()!=BluetoothDevice.DEVICE_TYPE_CLASSIC) offer(d,d.getName());
            timer.postDelayed(()->{
                stopScan();
                if(devices.isEmpty()) fail("Очки M02S не найдены. Проверьте Bluetooth и питание.");
            },12000);
        } catch(RuntimeException e) { fail("Не удалось начать поиск M02S"); }
    }
    private void offer(BluetoothDevice d,String name) {
        if(name==null || !name.toUpperCase(Locale.ROOT).matches(".*(M02S|YJ02).*") || devices.contains(d)) return;
        devices.add(d);
        rows.add("M02S · …"+d.getAddress().substring(12));
        dialog.setTitle("Выберите очки для Live");
    }
    private void stopScan() {
        BluetoothLeScanner old=scanner;
        scanner=null;
        if(old!=null) try { old.stopScan(callback); } catch(RuntimeException ignored) {}
    }
    private void connect(Context screen,BluetoothDevice d) {
        if(closed || ble!=null || screen==null || (screen instanceof Activity && ((Activity)screen).isFinishing())) return;
        timer.removeCallbacksAndMessages(null);
        stopScan();
        dialog=null;
        rows=null;
        devices.clear();
        selected=d;
        mac=d.getAddress();
        String name=d.getName();
        label=name==null?"M02S":name;
        ble=new Ble(this);
        timer.postDelayed(()->fail("Очки не ответили. Закройте другие приложения очков."),17000);
        try { ble.open(screen.getApplicationContext(),d); }
        catch(RuntimeException e) { fail("Ошибка подключения M02S"); }
    }
    @Override public void deviceReady() {
        if(closed || linked) return;
        timer.removeCallbacksAndMessages(null);
        linked=true;
        if(remember && watching!=null && selected!=null)
            watching.getSharedPreferences(STORE,0).edit().putString(DEVICE,selected.getAddress()).apply();
        watching=null; selected=null;
        host.linked();
    }
    public void take() {
        if(closed || !linked || photo!=null) return;
        shotAt=SystemClock.elapsedRealtime();
        photo=new PhotoProbe(ble,this);
        photo.start();
    }
    @Override public void event(int kind,byte[] data) {
        if(closed) return;
        if(kind==11 && data.length>1 && (data[1]&255)>=70) fail("Остановка по датчику очков");
        else if(video!=null) video.event(kind,data);
        else if(kind==2 && photo!=null) photo.ready();
    }
    @Override public void thumbnail(byte[] packet) { if(photo!=null) photo.receive(packet); }
    @Override public void image(Bitmap image) {
        if(closed || photo==null) { image.recycle(); return; }
        photo.close();
        photo=null;
        host.frame(image,shotAt);
    }
    @Override public void speechFrame(byte[] packet) {}
    @Override public void progress(String text) {}
    @Override public void note(String text) {}
    @Override public void finishVideo(String reason) { fail(reason); }
    @Override public void lost(String reason) { fail(reason); }
    private void fail(String reason) {
        if(closed) return;
        close();
        host.failed(reason);
    }
    @Override public void close() {
        if(closed) return;
        closed=true; watching=null; selected=null;
        timer.removeCallbacksAndMessages(null);
        stopScan();
        if(dialog!=null) dialog.dismiss();
        dialog=null; rows=null; devices.clear();
        if(photo!=null) photo.close();
        photo=null;
        if(video!=null) {
            video.close();
            video=null;
            ble.finishWrites();
        } else if(ble!=null) ble.release();
        ble=null;
    }
}
