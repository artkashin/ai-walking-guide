package com.artkashin.aiwalkingguide.m02s;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.Context;
import android.os.*;
import java.util.*;
import java.nio.charset.StandardCharsets;

@SuppressLint("MissingPermission")
final class Ble extends BluetoothGattCallback {
    interface Listener {
        void note(String text);
        void deviceReady();
        void lost(String problem);
        void event(int kind,byte[] data);
        void thumbnail(byte[] packet);
        void speechFrame(byte[] packet);
    }
    private static UUID serial(int n) { return UUID.fromString("de5bf72"+Integer.toHexString(n)+"-d711-4e47-af26-65e3012a5dc7"); }
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Wire wire=new Wire();
    private final Listener listener;
    private BluetoothGatt link;
    private BluetoothGattCharacteristic tx;
    private final ArrayDeque<byte[]> writes=new ArrayDeque<>();
    private boolean busy, closed, ready, discovering, draining;
    private void discover(BluetoothGatt g) {
        if(discovering || closed) return;
        discovering=true;
        if(!g.discoverServices()) fail("BLE · нет списка сервисов");
    }
    @Override public void onMtuChanged(BluetoothGatt g,int mtu,int status) {
        handle(()->{
            if(status==0) listener.note("BLE · MTU "+mtu);
            discover(g);
        });
    }
    private final Runnable timeout=()->fail("BLE · нет ответа. Закройте другие приложения очков.");
    Ble(Listener listener) { this.listener=listener; }
    void open(Context context,BluetoothDevice device) {
        link=device.connectGatt(context,false,this,BluetoothDevice.TRANSPORT_LE);
        if (link==null) fail("Нет BLE-соединения");
        else ui.postDelayed(timeout,15000);
    }
    private void fail(String reason) {
        if (closed) return;
        release();
        if(!draining) listener.lost(reason);
    }
    // Let a queued camera stop command finish, but isolate late notifications
    // and failures from any new connection the activity has opened.
    void finishWrites() {
        if(closed) return;
        draining=true;
        ui.postDelayed(this::release,700);
    }
    void release() {
        closed=true; ui.removeCallbacksAndMessages(null); writes.clear();
        try { if(link!=null) link.close(); } catch(SecurityException ignored) {}
    }
    private void handle(Runnable action) {
        ui.post(()->{
            if(closed) return;
            try { action.run(); } catch(RuntimeException e) { fail("BLE · "+e.getClass().getSimpleName()); }
        });
    }
    @Override public void onConnectionStateChange(BluetoothGatt g,int status,int state) {
        handle(()->{
            if(status!=0 || state==BluetoothProfile.STATE_DISCONNECTED) fail("BLE · разрыв, код "+status);
            else if(state==BluetoothProfile.STATE_CONNECTED) {
                if(!g.requestMtu(247)) discover(g);
                else ui.postDelayed(()->discover(g),2000);
            }
        });
    }
    @Override public void onServicesDiscovered(BluetoothGatt g,int status) {
        handle(()->{
            BluetoothGattService service=g.getService(serial(8));
            if(status!=0 || service==null) { fail("Нет сервиса M02S · de5bf728"); return; }
            tx=service.getCharacteristic(serial(10));
            BluetoothGattCharacteristic rx=service.getCharacteristic(serial(9));
            if(tx==null || rx==null || !g.setCharacteristicNotification(rx,true)) { fail("Нет канала BLE"); return; }
            BluetoothGattDescriptor c=rx.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"));
            if(c==null) { fail("Нет дескриптора уведомлений"); return; }
            c.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            if(!g.writeDescriptor(c)) fail("BLE · подписка не отправлена");
        });
    }
    @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int status) {
        handle(()->{
            if(status!=0) { fail("BLE · ошибка подписки "+status); return; }
            ui.removeCallbacks(timeout);
            listener.note("BLE · канал M02S открыт");
            requestInfo();
        });
    }
    void requestInfo() {
        send(Wire.encode(0x42,0,0)); send(Wire.encode(0x43,0,0));
    }
    void shoot() { send(Thumbnail.shoot()); }
    void requestBlock(Thumbnail photo) { send(photo.request()); }
    void cancelPhoto() { writes.clear(); }
    void start() { send(Wire.stream(true)); }
    void requestCameraIp() { send(Wire.cameraIp()); }
    void startSpeech() { send(Wire.speech(true)); }
    void keepSpeech() { send(Wire.speechHeartbeat()); }
    void stopSpeech() { writes.clear(); send(Wire.speech(false)); }
    void beat() { send(Wire.encode(0x45,4,1)); }
    void stop() { writes.clear(); send(Wire.stream(false)); }
    private void send(byte[] b) {
        if(closed) return;
        writes.add(b); pump();
    }
    private void pump() {
        if(busy || writes.isEmpty() || closed) return;
        busy=true;
        try {
            tx.setWriteType((tx.getProperties()&BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)!=0 ?
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            tx.setValue(writes.remove());
            if(!link.writeCharacteristic(tx)) { fail("BLE · не удалось записать команду"); return; }
            ui.postDelayed(timeout,4000);
        } catch(RuntimeException e) { fail("BLE · ошибка записи"); }
    }
    @Override public void onCharacteristicWrite(BluetoothGatt g,BluetoothGattCharacteristic c,int status) {
        handle(()->{
            ui.removeCallbacks(timeout);
            if(status!=0) { fail("BLE · ошибка записи "+status); return; }
            int delay=(c.getValue()!=null && c.getValue().length>1 && (c.getValue()[1]&255)==0xfd)?10:210;
            ui.postDelayed(()->{ busy=false; pump(); },delay);
        });
    }
    @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c) {
        receive(c.getValue());
    }
    @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] value) {
        receive(value);
    }
    private void receive(byte[] value) {
        if(value==null) return;
        byte[] copy=value.clone();
        handle(()->{
            if(!draining && wire.feed(copy,this::packet)>0) listener.note("BLE · повреждённый пакет");
        });
    }
    private void packet(int id,byte[] p) {
        if(id==0x42 && p.length>=1) battery(p[0]);
        else if(id==0x43) {
            String[] fields={"Прошивка BT","Плата","Прошивка Wi-Fi","Плата Wi-Fi"};
            int pos=9;
            for(int i=0;i<4 && pos<=p.length;i++) {
                int n=(p[1+2*i]&255)+256*(p[2+2*i]&255);
                if(n>p.length-pos) break;
                String value=new String(p,pos,n,StandardCharsets.UTF_8).replaceAll("[^a-zA-Z0-9._ -]","").trim();
                if(!value.isEmpty()) listener.note(fields[i]+" · "+value.substring(0,Math.min(64,value.length())));
                pos+=n;
            }
        } else if(id==0xfd) listener.thumbnail(p);
        else if(id==0x59) listener.speechFrame(p);
        else if(id==0x73 && (p.length>1 || (p.length==1 && p[0]==2))) {
            if(p[0]==5) battery(p[1]); else listener.event(p[0]&255,p);
        } else if(id==0x41) {
            StringBuilder reply=new StringBuilder("BLE · 41");
            for(int i=0;i<Math.min(p.length,6);i++) reply.append(String.format(Locale.ROOT," %02X",p[i]&255));
            listener.note(reply.toString());
        }
        if(!ready && (id==0x42 || id==0x43)) { ready=true; listener.deviceReady(); }
    }
    private void battery(byte level) {
        if(level>=0 && level<=100) listener.note("Заряд · "+level+" %");
    }
}
