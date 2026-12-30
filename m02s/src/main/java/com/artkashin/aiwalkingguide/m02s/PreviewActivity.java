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
public final class PreviewActivity extends Activity implements Ble.Listener, Direct.Listener, PhotoProbe.Listener, MicProbe.Listener {
    private final Handler h=new Handler(Looper.getMainLooper());
    private final Map<String,BluetoothDevice> devices=new LinkedHashMap<>();
    private final ArrayDeque<String> records=new ArrayDeque<>();
    private final long created=SystemClock.elapsedRealtime();
    private BluetoothLeScanner scanner;
    private ScanCallback scan;
    private Ble ble;
    // Keep only the device the user selected in this screen. Never resume capture.
    private BluetoothDevice selected;
    private Button retry, details;
    private Direct video;
    private PhotoProbe photo;
    private MicProbe mic;
    private SpeechProbe speech;
    private ImageView snapshot;
    private TextView level;
    private ScrollView scroll;
    private Button hfpPhoto, phonePhoto, hfpVideo, micOnly, directMic;
    private CheckBox narrow;
    private final Runnable stopMic=()->{
        if(this.mode==Mode.HFP_ONLY) finishVideo("Проверка микрофона завершена · сравните сигнал при речи");
    };
    private enum Mode {
        RTSP("Живое видео с очков"),
        HFP_RTSP("Видео и микрофон очков"),
        HFP_ONLY("Только микрофон очков"),
        DIRECT_MIC("Микрофон очков напрямую"),
        HFP_PHOTO("Фото и микрофон очков"),
        PHONE_PHOTO("Фото с очков и микрофон телефона");

        final String title;
        Mode(String title) { this.title=title; }
    }
    private Mode mode, pending;
    private int frameCount;
    private long testStart;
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
        b.setSingleLine(false); b.setMaxLines(4); b.setMinHeight(dp(48));
        b.setOnClickListener(v->click.run());
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
        lp.setMargins(dp(2),dp(4),dp(2),dp(4)); box.addView(b,lp); return b;
    }
    private Button testButton(LinearLayout box,Mode test,int color) {
        return button(row(box),test.title,color,()->runTest(test));
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        scroll=new ScrollView(this); scroll.setBackgroundColor(INK);
        scroll.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),
                i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom()); return i;
        });
        LinearLayout box=new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18),dp(14),dp(18),dp(24)); scroll.addView(box);
        line(box,"AI WALKING GUIDE    /    M02S",12,MINT).setLetterSpacing(.12f);
        TextView back=line(box,"‹  Назад в гид",16,MINT);
        back.setMinHeight(dp(48));
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setOnClickListener(v->finish());
        line(box,"M02S · звук и камера",25,WHITE).setTypeface(Typeface.DEFAULT_BOLD);
        line(box,"Закройте HeyCyan и CyanBridge. Для микрофона очков включите «Звонки» в настройках Bluetooth.",15,GREY);
        LinearLayout pair=row(box);
        find=button(pair,"1. Найти очки",MINT,this::search);
        info=button(pair,"Данные очков",GREY,()->{
            if(ble!=null) { showDetails(true); ble.requestInfo(); }
        });
        choices=new LinearLayout(this); choices.setOrientation(LinearLayout.VERTICAL); box.addView(choices,-1,-2);
        status=line(box,"Выберите очки после поиска",16,WHITE);
        retry=button(row(box),"Подключить те же очки",MINT,this::connectSelected);
        line(box,"2. Выберите одну проверку",18,WHITE).setTypeface(Typeface.DEFAULT_BOLD);
        line(box,"Сначала попробуйте видео без звука. Для видео включите Wi-Fi и геолокацию.",14,GREY);
        play=testButton(box,Mode.RTSP,MINT);
        directMic=testButton(box,Mode.DIRECT_MIC,WHITE);
        line(box,"Отдельный тест звука по Bluetooth. После сигнала говорите 9 секунд. Камера выключена.",14,GREY);
        line(box,"Микрофон очков в режиме гарнитуры",16,WHITE);
        line(box,"Говорите вслух. Индикатор покажет громкость. Звук не воспроизводится, GPT не подключается.",14,GREY);
        narrow=new CheckBox(this);
        narrow.setText("Микрофон очков · 8 кГц вместо 16");
        narrow.setTextColor(WHITE);
        narrow.setButtonTintList(android.content.res.ColorStateList.valueOf(MINT));
        narrow.setTextSize(15);
        narrow.setMinHeight(dp(48));
        narrow.setBackgroundColor(0xff18333b);
        box.addView(narrow,-1,-2);
        line(box,"По умолчанию 16 кГц. В динамики очков подаётся тишина для проверки двусторонней связи.",13,GREY);
        hfpVideo=testButton(box,Mode.HFP_RTSP,WHITE);
        micOnly=testButton(box,Mode.HFP_ONLY,WHITE);
        hfpPhoto=testButton(box,Mode.HFP_PHOTO,WHITE);
        line(box,"С микрофоном телефона",16,WHITE);
        phonePhoto=testButton(box,Mode.PHONE_PHOTO,WHITE);
        stop=button(row(box),"Стоп",0xffffaa8b,()->finishVideo("Остановлено вручную"));
        level=line(box,"Микрофон выключен",15,MINT);
        line(box,"Для видео ждите до 30 с. Подтвердите запрос Android, только если он появится. Говорите во время теста микрофона. Гид не сохраняет звук и кадры на диск. Очки могут сохранить фото.",13,GREY);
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
        snapshot=new ImageView(this);
        snapshot.setScaleType(ImageView.ScaleType.FIT_CENTER);
        snapshot.setBackgroundColor(Color.BLACK);
        snapshot.setVisibility(View.GONE);
        screen.addView(snapshot,-1,-1);
        counter=new TextView(this); counter.setGravity(Gravity.CENTER); counter.setTextColor(WHITE);
        counter.setTextSize(14); counter.setBackgroundColor(0xa0000000); counter.setText("Нет активной проверки");
        screen.addView(counter,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        counter.setPadding(dp(6),dp(6),dp(6),dp(6)); box.addView(screen,-1,-2);
        line(box,"При нагреве остановите тест. Если камера осталась включённой, выключите очки.",13,GREY);
        button(row(box),"Скопировать журнал",GREY,()->{
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("M02S","Android "+Build.VERSION.RELEASE+" · "+Build.MANUFACTURER+" "+Build.MODEL+" · M02S 0.4\n"+String.join("\n",records)));
            Toast.makeText(this,"Журнал скопирован",Toast.LENGTH_SHORT).show();
        });
        details=button(row(box),"Показать технический журнал",GREY,()->{});
        log=line(box,"",13,GREY); log.setTypeface(Typeface.MONOSPACE);
        log.setVisibility(View.GONE);
        details.setOnClickListener(v->showDetails(log.getVisibility()!=View.VISIBLE));
        setContentView(scroll);
        note("Android "+Build.VERSION.RELEASE+" · "+Build.MANUFACTURER+" "+Build.MODEL+" · M02S 0.4");
        refresh();
    }
    private void showDetails(boolean show) {
        log.setVisibility(show?View.VISIBLE:View.GONE);
        details.setText(show?"Скрыть технический журнал":"Показать технический журнал");
        if(show) log.post(()->scroll.smoothScrollTo(0,details.getTop()+((View)details.getParent()).getTop()));
    }
    private void enable(Button b,boolean on) { b.setEnabled(on); b.setAlpha(on?1f:.38f); }
    private void refresh() {
        boolean idle=mode==null, connected=ready && idle;
        boolean surface=connected && view.getHolder().getSurface().isValid();
        boolean canRetry=idle && !ready && selected!=null && ble==null && scan==null;
        retry.setVisibility(canRetry?View.VISIBLE:View.GONE);
        find.setText(ble!=null && ready?"Другие очки":"1. Найти очки");
        enable(find,idle && scan==null && (ble==null || ready));
        enable(info,connected);
        enable(micOnly,connected);
        enable(directMic,connected);
        narrow.setEnabled(idle);
        enable(hfpPhoto,connected);
        enable(phonePhoto,connected);
        enable(hfpVideo,surface);
        enable(play,surface);
        enable(stop,!idle);
        getWindow().getDecorView().setKeepScreenOn(!idle);
    }
    @Override public void note(String s) {
        if(records.size()>=90) records.removeFirst();
        records.addLast((SystemClock.elapsedRealtime()-created)/1000+" с  "+s);
        List<String> copy=new ArrayList<>(records); Collections.reverse(copy);
        log.setText(String.join("\n",copy));
        if(!s.startsWith("Адрес ·") && !s.startsWith("Датчик") && !s.startsWith("Android ") && !s.startsWith("BLE") &&
            !s.startsWith("Прошивка") && !s.startsWith("Плата") && !s.startsWith("Заряд") &&
            !s.contains("PCM") && !s.startsWith("RTSP")) status.setText(s);
    }
    private void search() {
        if(!visible || mode!=null || scan!=null) return;
        ArrayList<String> permissions=new ArrayList<>();
        if(Build.VERSION.SDK_INT>=31) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN);
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if(Build.VERSION.SDK_INT<31) {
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
        if(scanner==null) { note("Поиск по Bluetooth недоступен"); return; }
        scan=new ScanCallback() {
            @Override public void onScanResult(int t,ScanResult r) {
                if(this!=scan) return;
                String name=r.getScanRecord()==null?null:r.getScanRecord().getDeviceName();
                offer(r.getDevice(),name!=null?name:r.getDevice().getName(),true);
            }
            @Override public void onScanFailed(int code) {
                if(this==scan) { haltScan(); note("Поиск по Bluetooth · код "+code); }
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
        if(code==52) {
            Mode requested=pending; pending=null;
            if(results.length>0 && java.util.stream.IntStream.of(results).allMatch(r->r==PackageManager.PERMISSION_GRANTED)) {
                if(requested!=null) runTest(requested);
            } else note("Разрешите запрошенный доступ для выбранной проверки");
            return;
        }
        if(code!=51 || results.length==0) return;
        for(int r:results) if(r!=PackageManager.PERMISSION_GRANTED) { note("Разрешите поиск устройств в настройках приложения"); return; }
        search();
    }
    private void offer(BluetoothDevice d,String name,boolean live) {
        if(name==null || !name.toUpperCase(Locale.ROOT).matches(".*(M02S|YJ02).*")) return;
        String mac=d.getAddress();
        if(devices.put(mac,d)!=null) return;
        button(row(choices),(live?"Рядом":"Сопряжено")+" · M02S · …"+mac.substring(12),WHITE,()->{
            if(!visible || ble!=null || mode!=null) return;
            haltScan();
            selected=d; address=mac; label=name;
            connectSelected();
        });
        refresh();
    }
    private void connectSelected() {
        if(!visible || ready || selected==null || mode!=null || ble!=null || scan!=null) return;
        if(Build.VERSION.SDK_INT>=31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    !=PackageManager.PERMISSION_GRANTED) {
            note("Нажмите «Найти очки» и разрешите подключение по Bluetooth"); return;
        }
        choices.removeAllViews();
        pending=null;
        ready=false;
        ble=new Ble(this);
        refresh();
        note("Подключаю выбранные очки…");
        h.postDelayed(infoTimeout,17000);
        try { ble.open(this,selected); }
        catch(RuntimeException e) {
            if(ble!=null) ble.release();
            lost("Ошибка подключения Bluetooth");
        }
    }
    private final Runnable infoTimeout=()->{
        if(ble==null || ready) return;
        ble.release();
        lost("Очки не ответили. Закройте другие приложения очков.");
    };
    private final Runnable scanEnd=()->{
        haltScan(); note(devices.isEmpty()?"Очки не найдены. Проверьте питание и геолокацию.":"Выберите свои очки выше");
    };
    private void haltScan() {
        h.removeCallbacks(scanEnd);
        if(scan!=null) { try { scanner.stopScan(scan); } catch(RuntimeException ignored) {} scan=null; }
        refresh();
    }
    @Override public void deviceReady() {
        ready=true;
        h.removeCallbacks(infoTimeout);
        note("Очки подключены · выберите проверку");
        counter.setText("Нет активной проверки");
        refresh();
    }
    @Override public void lost(String reason) {
        h.removeCallbacks(infoTimeout);
        ble=null; ready=false; pending=null;
        boolean camera=video!=null || photo!=null;
        boolean externalMic=speech!=null;
        if(mode!=null) finishVideo("Связь с очками прервалась");
        note(reason);
        String message=camera?"Связь потеряна. Проверьте, выключилась ли камера.":
            externalMic?"Связь потеряна. Проверьте, выключился ли микрофон очков.":
            "Нет связи с очками. Повторите подключение или выберите «Найти очки».";
        status.setText(message);
        counter.setText(message);
        refresh();
        scroll.post(()->{ if(visible && ble==null && scan==null) scroll.smoothScrollTo(0,0); });
    }
    @Override public void event(int kind,byte[] data) {
        if(video!=null) { video.event(kind,data); return; }
        if(mode==null) return;
        if(kind==11 && data.length>1) {
            int raw=data[1]&255;
            note("Датчик очков · "+raw);
            if(raw>=70) finishVideo("Стоп · показание датчика ≥ 70");
        } else if(kind==9 && data.length>1) note("Очки · ошибка "+(data[1]&255));
        else if(kind==2 && photo!=null) photo.ready();
    }
    @Override public void speechFrame(byte[] packet) {
        if(speech!=null && mode==Mode.DIRECT_MIC) speech.receive(packet);
    }
    @Override public void thumbnail(byte[] packet) { if(photo!=null) photo.receive(packet); }
    @Override public void progress(String text) { counter.setText(text); }
    @Override public void image(Bitmap bitmap) {
        mic.imageReady();
        snapshot.setImageBitmap(bitmap);
        note("Получена миниатюра с очков · исходная яркость без коррекции");
        snapshot.setVisibility(View.VISIBLE);
    }
    @Override public void meter(String text) { level.setText(text); }
    @Override public void failed(String reason) { finishVideo(reason); }
    private final Object captureToken = new Object();
    private void runTest(Mode requested) {
        if(!visible || mode!=null || !ready || ble==null) return;
        ArrayList<String> permissions=new ArrayList<>();
        if(requested!=Mode.RTSP) permissions.add(Manifest.permission.RECORD_AUDIO);
        if(requested==Mode.RTSP || requested==Mode.HFP_RTSP) {
            if(Build.VERSION.SDK_INT>=33) permissions.add(Manifest.permission.NEARBY_WIFI_DEVICES);
            else {
                permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION);
                permissions.add(Manifest.permission.ACCESS_FINE_LOCATION);
            }
        }
        permissions.removeIf(p->checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED);
        if(!permissions.isEmpty()) {
            pending=requested;
            requestPermissions(permissions.toArray(new String[0]),52);
            return;
        }
        if(requested != Mode.RTSP && !CaptureGate.device.acquire(captureToken)) {
            note("Микрофон занят. Завершите Live или выключите голосовое управление.");
            return;
        }
        snapshot.setImageDrawable(null);
        snapshot.setVisibility(View.GONE);
        mode=requested;
        frameCount=0;
        testStart=SystemClock.elapsedRealtime();
        note("Старт · "+mode.title);
        scroll.post(()->{ if(mode==requested) scroll.smoothScrollTo(0,Math.max(0,stop.getTop()+((View)stop.getParent()).getTop()-dp(8))); });
        refresh();
        if(mode==Mode.RTSP) { startVideo(); return; }
        progress("Говорите вслух · проверяю микрофон");
        meter("Подключаю звук…");
        if(mode==Mode.DIRECT_MIC) {
            speech=new SpeechProbe(ble,this);
            try { speech.start(); } catch(RuntimeException e) { finishVideo("Не удалось запустить прямой микрофон"); }
            return;
        }
        boolean hfp=mode!=Mode.PHONE_PHOTO;
        int rate=hfp && narrow.isChecked()?8000:16000;
        note((hfp?"Микрофон очков":"Микрофон телефона")+" · запрос "+rate/1000+" кГц · говорите вслух");
        mic=new MicProbe(this,hfp,address,rate,this);
        try { mic.start(); }
        catch(RuntimeException e) { finishVideo("Маршрут · "+e.getClass().getSimpleName()); }
    }
    @Override public void stable() {
        if(mode==null || ble==null) return;
        if(mode==Mode.HFP_ONLY) {
            note("Есть сигнал с очков · камера выключена");
            progress("Говорите ещё 3 с");
            h.postDelayed(stopMic,3000);
            return;
        }
        note("До камеры · "+mic.summary());
        mic.cameraStarted();
        if(mode==Mode.HFP_RTSP) startVideo();
        else {
            photo=new PhotoProbe(ble,this);
            photo.start();
        }
    }
    private void startVideo() {
        if(!view.getHolder().getSurface().isValid()) { finishVideo("Нет поверхности видео"); return; }
        WifiManager wifi=getApplicationContext().getSystemService(WifiManager.class);
        if(wifi==null || !wifi.isWifiEnabled()) { finishVideo("Включите Wi-Fi на телефоне"); return; }
        if(Settings.Secure.getInt(getContentResolver(),Settings.Secure.LOCATION_MODE,0)==0) {
            finishVideo("Включите геолокацию для Wi-Fi Direct"); return;
        }
        counter.setText("Жду видео · до 30 с");
        video=new Direct(this,ble,address,label,view.getHolder().getSurface(),this); refresh();
        try { video.begin(this); } catch(RuntimeException e) { finishVideo("Ошибка Wi-Fi Direct · "+e.getClass().getSimpleName()); }
    }
    @Override public void rendered(int frames,long ms) {
        frameCount=frames;
        counter.setText("LIVE   ·   "+frames+" кадров   ·   "+Math.max(0,20-ms/1000)+" с осталось");
    }
    @Override public void finishVideo(String reason) {
        if(mode==null) return;
        Mode ending=mode; mode=null;
        h.removeCallbacks(stopMic);
        if(speech!=null) {
            SpeechProbe current=speech;
            speech=null;
            try { current.close(); }
            finally { CaptureGate.device.release(captureToken); }
            level.setText("Прямая проверка завершена");
        }
        if(mic!=null) {
            try { mic.close(); mic.report(); }
            finally { mic=null; CaptureGate.device.release(captureToken); }
            level.setText("Микрофон выключен");
        }
        if(photo!=null) { photo.close(); photo=null; }
        if(video!=null) {
            Direct old=video; video=null; old.close();
            note("Видео · кадров ≥ "+frameCount);
            view.setVisibility(View.INVISIBLE);
            view.postDelayed(()->view.setVisibility(View.VISIBLE),180);
        }
        counter.setText(snapshot.getVisibility()==View.VISIBLE?"Миниатюра с очков":reason);
        note(ending.title+" · "+(SystemClock.elapsedRealtime()-testStart)+" мс · "+reason);
        refresh();
    }
    private void disconnect() {
        haltScan(); h.removeCallbacks(infoTimeout);
        boolean stopping=video!=null || speech!=null;
        if(mode!=null) finishVideo("Сворачивание · стоп");
        snapshot.setImageDrawable(null); snapshot.setVisibility(View.GONE);
        counter.setText("Нет активной проверки");
        if(ble!=null) {
            Ble old=ble; ble=null;
            if(stopping) old.finishWrites(); else old.release();
        }
        ready=false; refresh();
    }
    @Override protected void onStart() { super.onStart(); visible=true; }
    @Override protected void onStop() {
        visible=false; pending=null; disconnect(); choices.removeAllViews();
        if(selected!=null) note("Проверка остановлена. Можно подключить те же очки.");
        super.onStop();
    }
}
