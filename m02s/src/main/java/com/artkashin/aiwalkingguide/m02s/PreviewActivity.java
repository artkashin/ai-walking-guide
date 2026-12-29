package com.artkashin.aiwalkingguide.m02s;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.location.LocationManager;
import android.net.wifi.WifiManager;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.util.*;

@SuppressLint({"MissingPermission","SetTextI18n"})
public final class PreviewActivity extends Activity implements Ble.Listener, Direct.Listener {
    private final Handler h=new Handler(Looper.getMainLooper());
    private final Map<String,BluetoothDevice> devices=new LinkedHashMap<>();
    private final ArrayDeque<String> records=new ArrayDeque<>();
    private final long created=SystemClock.elapsedRealtime();
    private BluetoothLeScanner scanner;
    private ScanCallback scan;
    private Ble ble;
    private Direct video;
    private String address,label;
    private boolean ready, visible;
    private TextView status, log, counter;
    private LinearLayout choices;
    private Button find, play, stop, info;
    private SurfaceView view;
    private static final int MINT=0xff58e4bd, INK=0xff0c1a21, WHITE=0xfff1f8fa, GREY=0xffa6bdc8;
    private int dp(int d) { return Math.round(d*getResources().getDisplayMetrics().density); }
    private TextView line(LinearLayout box,String s,int size,int color) {
        TextView t=new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(color); t.setPadding(0,dp(5),0,dp(5));
        box.addView(t,-1,-2); return t;
    }
    private LinearLayout row(LinearLayout box) {
        LinearLayout l=new LinearLayout(this); box.addView(l,-1,-2); return l;
    }
    private Button button(LinearLayout box,String s,int color,Runnable click) {
        Button b=new Button(this); b.setText(s); b.setAllCaps(false); b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD); b.setTextColor(INK);
        GradientDrawable bg=new GradientDrawable(); bg.setColor(color); bg.setCornerRadius(dp(13));
        b.setBackground(bg); b.setPadding(dp(6),dp(8),dp(6),dp(8));
        b.setOnClickListener(v->click.run());
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
        lp.setMargins(dp(2),dp(4),dp(2),dp(4)); box.addView(b,lp); return b;
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll=new ScrollView(this); scroll.setBackgroundColor(INK);
        scroll.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),
                i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom()); return i;
        });
        LinearLayout box=new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18),dp(14),dp(18),dp(24)); scroll.addView(box);
        line(box,"AI WALKING GUIDE    /    01–02",12,MINT).setLetterSpacing(.12f);
        line(box,"Камера M02S",27,WHITE).setTypeface(Typeface.DEFAULT_BOLD);
        line(box,"Закройте CyanBridge и HeyCyan. Включите Bluetooth, Wi-Fi и геолокацию. Для первого теста положите очки на стол.",15,GREY);
        LinearLayout pair=row(box);
        find=button(pair,"1. Найти очки",MINT,this::search);
        info=button(pair,"Данные очков",GREY,()->{if(ble!=null) ble.requestInfo();});
        choices=new LinearLayout(this); choices.setOrientation(LinearLayout.VERTICAL); box.addView(choices,-1,-2);
        status=line(box,"Выберите очки после поиска",16,WHITE);
        LinearLayout controls=row(box);
        play=button(controls,"2. Видео · 20 с",MINT,this::start);
        stop=button(controls,"Стоп",0xffffaa8b,()->finishVideo("Остановлено вручную"));
        FrameLayout screen=new FrameLayout(this) {
            @Override protected void onMeasure(int w,int height) {
                super.onMeasure(w,MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w)*3/4,MeasureSpec.EXACTLY));
            }
        };
        screen.setBackgroundColor(Color.BLACK);
        view=new SurfaceView(this);
        view.getHolder().addCallback(new SurfaceHolder.Callback() {
            public void surfaceCreated(SurfaceHolder holder) { refresh(); }
            public void surfaceChanged(SurfaceHolder holder,int f,int w,int h) {}
            public void surfaceDestroyed(SurfaceHolder holder) { if(video!=null) finishVideo("Экран закрыт"); }
        });
        screen.addView(view,-1,-1);
        counter=new TextView(this); counter.setGravity(Gravity.CENTER); counter.setTextColor(WHITE);
        counter.setTextSize(14); counter.setBackgroundColor(0xa0000000); counter.setText("Камера выключена");
        screen.addView(counter,new FrameLayout.LayoutParams(-1,dp(34),Gravity.BOTTOM)); box.addView(screen,-1,-2);
        line(box,"Только локальный просмотр. Без записи и GPT Live.",13,GREY);
        button(row(box),"Скопировать журнал",GREY,()->{
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("M02S",String.join("\n",records)));
            Toast.makeText(this,"Журнал скопирован",Toast.LENGTH_SHORT).show();
        });
        log=line(box,"",13,GREY); log.setTypeface(Typeface.MONOSPACE);
        setContentView(scroll);
        note("Android "+Build.VERSION.RELEASE+" · "+Build.MANUFACTURER+" "+Build.MODEL);
        refresh();
    }
    private void enable(Button b,boolean on) { b.setEnabled(on); b.setAlpha(on?1f:.38f); }
    private void refresh() {
        enable(find,video==null && scan==null);
        enable(info,ready && video==null);
        enable(play,ready && video==null && view.getHolder().getSurface().isValid());
        enable(stop,video!=null);
        getWindow().getDecorView().setKeepScreenOn(video!=null);
    }
    @Override public void note(String s) {
        if(records.size()>=90) records.removeFirst();
        records.addLast((SystemClock.elapsedRealtime()-created)/1000+" с  "+s);
        List<String> copy=new ArrayList<>(records); Collections.reverse(copy);
        log.setText(String.join("\n",copy));
        if(!s.startsWith("Датчик") && !s.startsWith("Android ")) status.setText(s);
    }
    private void search() {
        ArrayList<String> permissions=new ArrayList<>();
        if(Build.VERSION.SDK_INT>=31) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN);
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if(Build.VERSION.SDK_INT>=33) permissions.add(Manifest.permission.NEARBY_WIFI_DEVICES);
        else {
            permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION);
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        permissions.removeIf(p->checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED);
        if(!permissions.isEmpty()) { requestPermissions(permissions.toArray(new String[0]),51); return; }
        disconnect(); devices.clear(); choices.removeAllViews();
        BluetoothManager bm=getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter=bm==null?null:bm.getAdapter();
        if(adapter==null || !adapter.isEnabled()) { note("Включите Bluetooth"); return; }
        scanner=adapter.getBluetoothLeScanner();
        if(scanner==null) { note("Сканер BLE недоступен"); return; }
        scan=new ScanCallback() {
            @Override public void onScanResult(int t,ScanResult r) {
                if(this!=scan) return;
                String name=r.getScanRecord()==null?null:r.getScanRecord().getDeviceName();
                offer(r.getDevice(),name!=null?name:r.getDevice().getName(),true);
            }
            @Override public void onScanFailed(int code) {
                if(this==scan) { haltScan(); note("Поиск BLE · код "+code); }
            }
        };
        try {
            scanner.startScan(null,new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),scan);
            note("Ищу M02S по Bluetooth · 12 с");
            for(BluetoothDevice d:adapter.getBondedDevices())
                if(d.getType()!=BluetoothDevice.DEVICE_TYPE_CLASSIC) offer(d,d.getName(),false);
            refresh(); h.postDelayed(scanEnd,12000);
        } catch(RuntimeException e) { haltScan(); note("Проверьте разрешения Bluetooth"); }
    }
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] results) {
        super.onRequestPermissionsResult(code,p,results);
        if(code!=51 || results.length==0) return;
        for(int r:results) if(r!=PackageManager.PERMISSION_GRANTED) { note("Разрешите поиск устройств в настройках приложения"); return; }
        search();
    }
    private void offer(BluetoothDevice d,String name,boolean live) {
        if(name==null || !name.toUpperCase(Locale.ROOT).matches(".*(M02S|YJ02).*")) return;
        String mac=d.getAddress();
        if(devices.put(mac,d)!=null) return;
        button(row(choices),(live?"BLE":"Сопряжено")+" · M02S · …"+mac.substring(12),WHITE,()->{
            haltScan(); choices.removeAllViews(); address=mac; label=name;
            note("Подключаю BLE…");
            ble=new Ble(this);
            try { ble.open(this,d); } catch(RuntimeException e) { disconnect(); note("Ошибка подключения BLE"); }
            h.postDelayed(infoTimeout,17000);
        });
    }
    private final Runnable infoTimeout=()->{if(ble!=null && !ready) note("Нет данных M02S. Закройте другие приложения и повторите поиск.");};
    private final Runnable scanEnd=()->{
        haltScan(); note(devices.isEmpty()?"Очки не найдены. Проверьте питание и геолокацию.":"Выберите свои очки выше");
    };
    private void haltScan() {
        h.removeCallbacks(scanEnd);
        if(scan!=null) { try { scanner.stopScan(scan); } catch(RuntimeException ignored) {} scan=null; }
        refresh();
    }
    @Override public void deviceReady() { ready=true; h.removeCallbacks(infoTimeout); refresh(); }
    @Override public void lost(String reason) {
        ble=null; ready=false;
        if(video!=null) finishVideo(reason+" · проверьте, выключилась ли камера"); else note(reason);
        refresh();
    }
    @Override public void event(int kind,byte[] data) { if(video!=null) video.event(kind,data); }
    private void start() {
        if(!visible || video!=null || !ready || ble==null) return;
        WifiManager wifi=getApplicationContext().getSystemService(WifiManager.class);
        if(wifi==null || !wifi.isWifiEnabled()) { note("Включите Wi-Fi на телефоне"); return; }
        if(Settings.Secure.getInt(getContentResolver(),Settings.Secure.LOCATION_MODE,0)==0) {
            note("Включите геолокацию для Wi-Fi Direct"); return;
        }
        counter.setText("Подключение · до 30 с");
        video=new Direct(this,ble,address,label,view.getHolder().getSurface(),this); refresh();
        try { video.begin(this); } catch(RuntimeException e) { finishVideo("Ошибка P2P · "+e.getClass().getSimpleName()); }
    }
    @Override public void rendered(int frames,long ms) {
        counter.setText("LIVE   ·   "+frames+" кадров   ·   "+Math.max(0,20-ms/1000)+" с осталось");
    }
    @Override public void finishVideo(String reason) {
        Direct old=video; video=null;
        if(old!=null) old.close();
        counter.setText("Просмотр завершён");
        view.setVisibility(View.INVISIBLE);
        view.postDelayed(()->view.setVisibility(View.VISIBLE),180);
        note(reason); refresh();
    }
    private void disconnect() {
        haltScan(); h.removeCallbacks(infoTimeout);
        boolean stopping=video!=null;
        if(stopping) finishVideo("Сворачивание · стоп");
        if(ble!=null) {
            Ble old=ble; ble=null;
            if(stopping) h.postDelayed(old::release,700); else old.release();
        }
        ready=false; refresh();
    }
    @Override protected void onStart() { super.onStart(); visible=true; }
    @Override protected void onStop() {
        visible=false; disconnect(); choices.removeAllViews(); note("Соединение закрыто · повторите поиск");
        super.onStop();
    }
}
