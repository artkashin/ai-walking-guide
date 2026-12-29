package com.artkashin.aiwalkingguide.m02s;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.wifi.WpsInfo;
import android.net.wifi.p2p.*;
import android.os.*;
import android.view.Surface;
import java.net.*;
import java.util.*;

@SuppressLint("MissingPermission")
final class Direct {
    interface Listener {
        void note(String s);
        void finishVideo(String reason);
        void rendered(int frames,long ms);
    }
    private final Listener ui;
    private final WifiP2pManager manager;
    private final Handler h=new Handler(Looper.getMainLooper());
    private final Ble ble;
    private final String address, label;
    private final Surface surface;
    private WifiP2pManager.Channel channel;
    private boolean sent, connected, attempted;
    private volatile boolean closed;
    private String peer;
    private InetAddress remote;
    private long started, first, last;
    private volatile Rtsp client;

    Direct(Context context, Ble ble, String mac,String label,Surface surface,Listener ui) {
        this.ble=ble; this.surface=surface; this.ui=ui;
        manager=context.getSystemService(WifiP2pManager.class);
        address=mac.replace(":","").toUpperCase(Locale.ROOT);
        this.label=label.toUpperCase(Locale.ROOT);
    }
    void begin(Context context) {
        if(manager==null) { end("Wi-Fi Direct недоступен"); return; }
        channel=manager.initialize(context,Looper.getMainLooper(),()->end("Канал Wi-Fi Direct закрыт"));
        if(channel==null) { end("Нет канала Wi-Fi Direct"); return; }
        started=SystemClock.elapsedRealtime();
        h.postDelayed(this::watch,1000);
        manager.requestGroupInfo(channel,group->{
            if(closed) return;
            if(group!=null) { end("Другая группа Wi-Fi Direct уже активна"); return; }
            manager.discoverPeers(channel,new WifiP2pManager.ActionListener() {
                public void onFailure(int n) { end("Поиск P2P · ошибка "+n+". Проверьте Wi-Fi и геолокацию"); }
                public void onSuccess() {
                    if(closed) return;
                    sent=true; ble.start();
                    if(closed) return;
                    ui.note("Старт камеры · поиск M02S в Wi-Fi Direct");
                    h.postDelayed(Direct.this::heartbeat,5000);
                    h.postDelayed(Direct.this::poll,500);
                }
            });
        });
    }
    private void heartbeat() {
        if(closed) return;
        ble.beat(); h.postDelayed(this::heartbeat,5000);
    }
    private void watch() {
        if(closed) return;
        long now=SystemClock.elapsedRealtime();
        if(first==0 && now-started>=30000) {
            end(!connected ? "Нет группы P2P за 30 с" : remote==null ? "Нет IP от очков" : "Нет первого кадра"); return;
        }
        if(first!=0 && now-last>5000) { end("Видео остановилось"); return; }
        if(first!=0 && now-first>=20000) { end("Тест завершён · 20 с видео"); return; }
        h.postDelayed(this::watch,500);
    }
    private void end(String reason) { if(!closed) ui.finishVideo(reason); }
    private boolean matches(WifiP2pDevice p) {
        if(p==null || p.deviceName==null) return false;
        String n=p.deviceName.toUpperCase(Locale.ROOT).replace(":","");
        return (n.contains("M02S") || n.contains("YJ02")) &&
            (n.endsWith(address) || n.endsWith(address.substring(8)) ||
             (label.matches(".*[_-][A-F0-9]{4}") && n.endsWith(label.substring(label.length()-4))));
    }
    private void poll() {
        if(closed || attempted) return;
        try {
            if(peer==null) manager.requestPeers(channel,list->{
                if(closed || peer!=null) return;
                for(WifiP2pDevice d:list.getDeviceList()) {
                    if(!matches(d)) continue;
                    peer=d.deviceAddress;
                    WifiP2pConfig config=new WifiP2pConfig();
                    config.deviceAddress=peer; config.wps.setup=WpsInfo.PBC; config.groupOwnerIntent=15;
                    ui.note("Очки найдены · подтвердите подключение Android");
                    manager.connect(channel,config,new WifiP2pManager.ActionListener() {
                        public void onFailure(int n) { end("Соединение Wi-Fi Direct · код "+n); }
                        public void onSuccess() {}
                    });
                    break;
                }
            });
            else manager.requestGroupInfo(channel,g->{
                if(closed || attempted || !ours(g)) return;
                if(!connected) { connected=true; ui.note("Группа P2P создана · жду адрес камеры"); }
                if(remote==null || g.getInterface()==null) return;
                try {
                    NetworkInterface net=NetworkInterface.getByName(g.getInterface());
                    if(net==null) return;
                    for(InterfaceAddress iface:net.getInterfaceAddresses()) {
                        InetAddress local=iface.getAddress();
                        if(!(local instanceof Inet4Address) || local.equals(remote)) continue;
                        byte[] a=local.getAddress(), b=remote.getAddress();
                        if(a[0]!=b[0] || a[1]!=b[1] || a[2]!=b[2]) continue;
                        attempted=true;
                        ui.note("Подключаю RTSP · TCP 8554");
                        new Thread(()->play(local),"m02s-rtsp").start();
                        break;
                    }
                } catch(SocketException e) { end("Нет интерфейса P2P"); }
            });
            h.postDelayed(this::poll,800);
        } catch(RuntimeException e) { end("P2P · "+e.getClass().getSimpleName()); }
    }
    private boolean ours(WifiP2pGroup g) {
        if(g==null || peer==null) return false;
        if(!g.isGroupOwner()) return g.getOwner()!=null && peer.equalsIgnoreCase(g.getOwner().deviceAddress);
        for(WifiP2pDevice d:g.getClientList()) if(peer.equalsIgnoreCase(d.deviceAddress) || matches(d)) return true;
        return false;
    }
    void event(int kind,byte[] p) {
        if(closed || !sent) return;
        if(kind==8 && p.length>=5 && remote==null && (p[1]&255)==192 && (p[2]&255)==168) {
            try {
                remote=InetAddress.getByAddress(Arrays.copyOfRange(p,1,5));
                ui.note("BLE · получен локальный IP");
            } catch(UnknownHostException ignored) {}
        } else if(kind==9) ui.note("Очки · ошибка "+(p[1]&255)+(p.length>2 ? "/"+(p[2]&255):""));
        else if(kind==11) {
            int raw=p[1]&255;
            ui.note("Датчик очков · "+raw);
            if(raw>=70) end("Стоп · показание датчика ≥ 70");
        }
    }
    private void progress(String s) { h.post(()->{if(!closed) ui.note(s);}); }
    private void play(InetAddress local) {
        for(int i=0;i<3 && !closed;i++) {
            int[] frames={0};
            try(Rtsp r=new Rtsp(this::progress); Decoder decoder=new Decoder(surface,this::progress,()->{
                int count=frames[0]=frames[0]==0?1:frames[0]==1?15:frames[0]+15;
                h.post(()->{
                    if(closed) return;
                    last=SystemClock.elapsedRealtime();
                    if(first==0) { first=last; ui.note("Первый кадр · "+(first-started)+" мс"); }
                    ui.rendered(count,last-first);
                });
            })) {
                client=r;
                if(closed) return;
                r.run(local,remote,new Avc(decoder));
                return;
            } catch(Exception e) {
                if(closed) return;
                if(i<2 && frames[0]==0 && e instanceof ConnectException) {
                    SystemClock.sleep(600); continue;
                }
                String msg=e.getClass().getSimpleName();
                if(e.getClass()==java.io.IOException.class && e.getMessage()!=null) msg=e.getMessage();
                final String error=msg;
                h.post(()->end("RTSP / H.264 · "+error));
                return;
            }
        }
    }
    void close() {
        if(closed) return;
        closed=true; h.removeCallbacksAndMessages(null);
        if(sent) ble.stop();
        Rtsp r=client;
        if(r!=null) r.close();
        if(channel==null) return;
        try {
            if(sent) manager.stopPeerDiscovery(channel,null);
            if(peer!=null) {
                if(!connected) manager.cancelConnect(channel,null);
                manager.requestGroupInfo(channel,g->{
                    if(ours(g)) manager.removeGroup(channel,null);
                });
            }
        } catch(RuntimeException ignored) {}
        if(Build.VERSION.SDK_INT>=27) h.postDelayed(()->channel.close(),1200);
    }
}
