package com.artkashin.aiwalkingguide.m02s;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
        void progress(String text);
        void finishVideo(String reason);
        void rendered(int frames,long ms);
    }
    private final Listener ui;
    private final WifiP2pManager manager;
    private final Handler h=new Handler(Looper.getMainLooper());
    private final Ble ble;
    private final String address, label;
    private final Surface surface;
    java.util.function.Consumer<byte[]> sample;
    private WifiP2pManager.Channel channel;
    private boolean sent, connected, attempted;
    private volatile boolean closed;
    private String peer;
    private InetAddress remote, ownerIp;
    private boolean ownerQuery, rejected, ipEvent, lookupUnavailable;
    private boolean addressSeen, hasLocal, heardGroup;
    private String previousState="";
    private final CameraAddress lease=new CameraAddress();
    private Context registration;
    private final BroadcastReceiver changes=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) {
            if(Build.VERSION.SDK_INT<35 || closed || attempted || peer==null
                    || !WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION.equals(intent.getAction())) return;
            WifiP2pGroup group=intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_GROUP,WifiP2pGroup.class);
            if(group==null || !group.isGroupOwner()) return;
            WifiP2pDevice client=selectedClient(group);
            if(client==null) return;
            heardGroup=true;
            InetAddress ip=clientIp(client);
            lease.remember(group.getNetworkName(),group.getInterface(),client.deviceAddress,ip);
            ui.note("Android · обновление группы · "+family(ip));
            // An event alone never starts a socket. Check live group membership too.
            try { manager.requestGroupInfo(channel,Direct.this::checkGroup); }
            catch(RuntimeException ignored) { /* periodic refresh is still active */ }
        }
    };
    private long started, first, last;
    private Rtsp stalled;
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
        if(Build.VERSION.SDK_INT>=35) {
            try {
                context.registerReceiver(changes,new IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION),
                        Context.RECEIVER_NOT_EXPORTED);
                registration=context;
            } catch(RuntimeException ignored) { ui.note("События группы недоступны · проверяю через опрос"); }
        }
        started=SystemClock.elapsedRealtime();
        h.postDelayed(this::watch,1000);
        attempt(false,0);
    }
    static int retryDelay(int reason,int retries) {
        return reason==WifiP2pManager.BUSY && retries>=0 && retries<3 ? 1000<<retries : 0;
    }
    // Android may still be releasing an earlier session. Re-check the group
    // before each attempt so a late success never triggers another negotiation.
    private void attempt(boolean joining,int retries) {
        if(closed || connected || attempted) return;
        try {
            manager.requestGroupInfo(channel,group->{
                if(closed || connected || attempted) return;
                if(group!=null) {
                    if(ours(group)) checkGroup(group);
                    else if(!joining) end("Другая группа Wi-Fi Direct уже активна");
                    // During negotiation the selected peer may not be listed yet.
                    // poll() checks membership again until the normal deadline.
                    return;
                }
                try {
                    WifiP2pManager.ActionListener action=new WifiP2pManager.ActionListener() {
                        public void onFailure(int n) {
                            if(closed || connected || attempted) return;
                            String phase=joining?"Подключение":"Поиск";
                            int delay=retryDelay(n,retries);
                            if(delay==0) {
                                end(phase+" · "+(n==WifiP2pManager.BUSY?
                                    "Wi-Fi Direct занят (2). Проверьте Wi-Fi. Если включена точка доступа, попробуйте без неё.":
                                    "Wi-Fi Direct · код "+n+". Проверьте Wi-Fi и геолокацию."));
                                return;
                            }
                            if(joining && retries==0) {
                                try { manager.stopPeerDiscovery(channel,null); }
                                catch(RuntimeException ignored) {}
                            }
                            String status=phase+" · Wi-Fi Direct занят (2) · повтор "+(retries+1)+"/3 через "+delay/1000+" с";
                            ui.progress(status);
                            ui.note(status);
                            h.postDelayed(()->attempt(joining,retries+1),delay);
                        }
                        public void onSuccess() {
                            if(closed || joining || sent) return;
                            sent=true; ble.start();
                            if(closed) return;
                            ui.progress("Ищу M02S по Wi-Fi Direct");
                            ui.note("Старт камеры · поиск M02S в Wi-Fi Direct");
                            h.postDelayed(Direct.this::askAddress,350);
                            h.postDelayed(Direct.this::heartbeat,5000);
                            h.postDelayed(Direct.this::poll,500);
                        }
                    };
                    if(joining) {
                        WifiP2pConfig config=new WifiP2pConfig();
                        config.deviceAddress=peer;
                        config.wps.setup=WpsInfo.PBC;
                        // Prefer glasses as owner in Live so Android supplies the owner IP.
                        config.groupOwnerIntent=sample==null?15:1;
                        ui.progress("Подключаю очки по Wi-Fi Direct");
                        manager.connect(channel,config,action);
                    } else manager.discoverPeers(channel,action);
                } catch(RuntimeException e) { end("Wi-Fi Direct · "+e.getClass().getSimpleName()); }
            });
        } catch(RuntimeException e) { end("Wi-Fi Direct · "+e.getClass().getSimpleName()); }
    }
    private int addressRequests;
    private void askAddress() {
        if(closed || !sent || attempted || addressRequests>=10) return;
        addressRequests++;
        ui.note("BLE · запрашиваю адрес камеры · "+addressRequests);
        ble.requestCameraIp();
        if(!closed) h.postDelayed(this::askAddress,3000);
    }
    private void heartbeat() {
        if(closed) return;
        ble.beat(); h.postDelayed(this::heartbeat,5000);
    }
    private void watch() {
        if(closed) return;
        long now=SystemClock.elapsedRealtime();
        if(first==0 && now-started>=30000) {
            if(connected && !attempted) {
                ui.note("Адрес · событие Android "+(heardGroup?"есть":"нет")+" · сообщение очков 08 "+
                    (ipEvent?"есть":"нет")+" · локальный IPv4 "+(hasLocal?"есть":"нет"));
            }
            end(!connected ? "Нет группы Wi-Fi Direct за 30 с" : attempted ? "Нет первого кадра" :
                !hasLocal ? "У телефона нет адреса IPv4 в группе Wi-Fi Direct" :
                rejected ? "Адрес камеры вне сети Wi-Fi Direct" :
                addressSeen ? "У камеры нет подходящего адреса IPv4" :
                "Сеть подключена. Адрес камеры не получен."); return;
        }
        if(first!=0 && now-last>5000) {
            if(sample==null || now-last>20000) { end("Видео остановилось"); return; }
            // Force a blocked reader or a stream without usable access units
            // through the same bounded recovery path, keeping BLE and P2P up.
            Rtsp active=client;
            if(active!=null && stalled!=active && now-last>6500 && active.playingSince>0 &&
                    System.nanoTime()/1000000L-active.playingSince>6500) {
                stalled=active;
                active.close();
            }
        }
        if(sample==null && first!=0 && now-first>=20000) { end("Тест завершён · 20 с видео"); return; }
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
                    ui.note("Очки найдены · ожидаю соединение по Wi-Fi Direct");
                    attempt(true,0);
                    break;
                }
            });
            else manager.requestGroupInfo(channel,this::checkGroup);
            h.postDelayed(this::poll,800);
        } catch(RuntimeException e) { end("Wi-Fi Direct · "+e.getClass().getSimpleName()); }
    }
    private WifiP2pDevice selectedClient(WifiP2pGroup g) {
        Collection<WifiP2pDevice> clients=g.getClientList();
        for(WifiP2pDevice d:clients)
            if(CameraAddress.sameClient(peer,d.deviceAddress,matches(d),clients.size())) return d;
        return null;
    }
    private InetAddress clientIp(WifiP2pDevice d) {
        if(Build.VERSION.SDK_INT<35 || d==null) return null;
        try { return d.getIpAddress(); }
        catch(RuntimeException ignored) { return null; }
    }
    private static String family(InetAddress ip) {
        return ip==null?"без адреса":ip instanceof Inet4Address?"IPv4":"IPv6";
    }
    private void checkGroup(WifiP2pGroup g) {
        if(closed || attempted || !ours(g)) return;
        if(!connected) {
            connected=true;
            ui.progress("Соединение есть · жду адрес камеры");
            ui.note("Wi-Fi Direct подключён · владелец группы — "+
                (g.isGroupOwner()?"телефон":"очки")+" · жду адрес камеры");
        }
        WifiP2pDevice client=g.isGroupOwner()?selectedClient(g):null;
        String iface=g.getInterface();
        InetAddress systemIp=g.isGroupOwner()?clientIp(client):ownerAddress();
        InetAddress notified=client==null?null:lease.lookup(g.getNetworkName(),iface,client.deviceAddress);
        addressSeen|=systemIp!=null || notified!=null || remote!=null;
        boolean localV4=false;
        try {
            NetworkInterface net=iface==null?null:NetworkInterface.getByName(iface);
            if(net!=null) for(InterfaceAddress row:net.getInterfaceAddresses()) {
                InetAddress local=row.getAddress();
                if(!(local instanceof Inet4Address)) continue;
                hasLocal=localV4=true;
                InetAddress chosen=CameraAddress.choose(local,row.getNetworkPrefixLength(),systemIp,notified,remote);
                if(chosen==null) {
                    rejected|=systemIp instanceof Inet4Address || notified!=null || remote!=null;
                    continue;
                }
                String via=chosen==systemIp?"опрос Android":chosen==notified?"событие Android":"Bluetooth";
                remote=chosen;
                attempted=true;
                ui.progress("Адрес получен · жду видео");
                ui.note("Адрес камеры получен · "+via+" · подключаю видео");
                new Thread(()->play(local),"m02s-rtsp").start();
                return;
            }
        } catch(SocketException|SecurityException ex) { end("Нет доступа к интерфейсу Wi-Fi Direct"); return; }
        String state="Адрес · телефон "+(localV4?"IPv4":"без IPv4")+" · клиент "+
            (client==null?"владелец":peer.equalsIgnoreCase(client.deviceAddress)?"найден по адресу":"найден по имени")+
            " · опрос "+family(systemIp)+" · событие "+family(notified)+" · Bluetooth "+family(remote);
        if(!state.equals(previousState)) { previousState=state; ui.note(state); }
    }
    private InetAddress ownerAddress() {
        if(lookupUnavailable) return null;
        try {
            // ours(g) has already matched the owner to the selected peer.
            if(ownerIp==null && !ownerQuery) {
                ownerQuery=true;
                manager.requestConnectionInfo(channel,info->{
                    ownerQuery=false;
                    if(!closed && !attempted && info!=null && info.groupFormed && !info.isGroupOwner)
                        ownerIp=info.groupOwnerAddress;
                });
            }
            return ownerIp;
        } catch(RuntimeException ignored) {
            lookupUnavailable=true;
            ui.note("Android не сообщил адрес камеры · жду ответ очков");
            return null;
        }
    }
    private boolean ours(WifiP2pGroup g) {
        if(g==null || peer==null) return false;
        if(!g.isGroupOwner()) return g.getOwner()!=null && peer.equalsIgnoreCase(g.getOwner().deviceAddress);
        return selectedClient(g)!=null;
    }
    void event(int kind,byte[] p) {
        if(closed || !sent || p.length<2) return;
        if(kind==8 && !attempted) {
            if(!ipEvent) ui.note("BLE · сообщение адреса камеры · байт "+p.length);
            ipEvent=true;
            if(p.length<5) return;
            try {
                InetAddress ip=InetAddress.getByAddress(Arrays.copyOfRange(p,1,5));
                if(ip.isSiteLocalAddress()) remote=ip;
            } catch(UnknownHostException ignored) {}
        } else if(kind==9) ui.note("Очки · ошибка "+(p[1]&255)+(p.length>2 ? "/"+(p[2]&255):""));
        else if(kind==11) {
            int raw=p[1]&255;
            ui.note("Датчик очков · "+raw);
            if(raw>=70) end("Стоп · показание датчика ≥ 70");
        }
    }
    private void progress(String s) {
        h.post(()->{if(!closed) { ui.note(s); if(first==0 || s.startsWith("Восстанавливаю")) ui.progress(s); }});
    }
    private void play(InetAddress local) {
        // The P2P address can arrive several seconds before RTSP is listening.
        boolean software=false;
        int startup=0, recoveries=0;
        boolean streamed=false;
        while(!closed) {
            int[] frames={0};
            Rtsp r=new Rtsp(this::progress);
            try(r; Decoder decoder=new Decoder(surface,this::progress,()->{
                int count=frames[0]=sample!=null ? frames[0]+1 : frames[0]==0?1:frames[0]==1?15:frames[0]+15;
                h.post(()->{
                    if(closed) return;
                    last=SystemClock.elapsedRealtime();
                    if(first==0) { first=last; ui.note("Первый кадр · "+(first-started)+" мс"); }
                    ui.rendered(count,last-first);
                });
            })) {
                decoder.sample=sample;
                decoder.software=software;
                client=r;
                if(closed) return;
                r.run(local,remote,new Avc(decoder));
                if(closed)return;
                throw new java.io.EOFException();
            } catch(Exception e) {
                if(closed) return;
                boolean codec=e instanceof IllegalStateException || e instanceof IllegalArgumentException ||
                    e instanceof IndexOutOfBoundsException || "Декодер занят".equals(e.getMessage());
                streamed |= frames[0]>0;
                if(streamed && sample!=null && recoveries<3 && (codec || r.retry(e))) {
                    if(codec) software=true;
                    recoveries++;
                    progress("Восстанавливаю видео · "+recoveries+"/3 · "+r.problem(e));
                    SystemClock.sleep(500L*recoveries);
                    continue;
                }
                if(!streamed && startup<4 && !software && sample!=null && codec) {
                    startup++;
                    software=true;
                    progress("Повторяю с программным декодером H.264");
                    SystemClock.sleep(500);
                    continue;
                }
                if(!streamed && startup<4 && r.retry(e)) {
                    int i=startup++;
                    progress(r.problem(e)+" · повтор "+(i+1)+"/4");
                    SystemClock.sleep(Math.min(3000,750L<<i));
                    continue;
                }
                final String error=r.problem(e)+(software?" · программный декодер":"");
                h.post(()->{
                    if(closed) return;
                    ui.note(error);
                    end(error);
                });
                return;
            }
        }
    }
    void close() {
        if(closed) return;
        closed=true; h.removeCallbacksAndMessages(null);
        if(registration!=null) {
            try { registration.unregisterReceiver(changes); } catch(IllegalArgumentException ignored) {}
            registration=null;
        }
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
