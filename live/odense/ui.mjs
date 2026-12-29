import {check,fix,packet,score,clock} from './core.mjs';
const $=id=>document.getElementById(id);
const [track,config]=await Promise.all(['/track.json','/config'].map(p=>fetch(p).then(r=>r.json())));
check(track);
const clips={pilot:[801,981],start:[20,260],all:[20,2562]};
let handle,bus;
function resetViewer(){
  bus?.close();
  tabReady=false;lastClock=0;
  cleanupStream();
  handle=crypto.randomUUID();
  bus=new BroadcastChannel('odense-'+handle);
  bus.onmessage=receive;
}
const source=()=>$('source').value;
const video=()=>source()!=='control';
const range=()=>video()?clips[$('clip').value]:[20,2562];
const paid=()=>video() && $('mode').value==='live';
const report=msg=>$('status').textContent=msg;
const now=()=>performance.now();
let probe=null;
let frame,ready=false,tabReady=false,stream,run,remote,ctx,deadline,statsTimer,timer,stopReason;
let t,lastClock,started,startedAt,stalled,lastGps,closed=true,closing=false,statsBusy=false;
const canvas=$('map'),g=canvas.getContext('2d');
const project=p=>[48+(p.lon-10.380)*52000,445-(p.lat-55.394)*29800];
function draw(at){
  const pos=fix(track,at);
  if(!pos) return;
  const a=track.anchors;
  $('time').textContent=clock(at);
  $('place').textContent=a.filter(p=>p.t<=at).at(-1).label;
  $('coords').textContent=pos.latitude.toFixed(5)+'° N   '+pos.longitude.toFixed(5)+'° E';
  $('progress').value=at-20;
  if(video() && stream) return;
  g.fillStyle='#15382e';g.fillRect(0,0,900,490);
  g.strokeStyle='#20483e';g.lineWidth=1;
  for(let x=0;x<901;x+=45){g.beginPath();g.moveTo(x,0);g.lineTo(x,490);g.stroke()}
  for(let y=0;y<490;y+=45){g.beginPath();g.moveTo(0,y);g.lineTo(900,y);g.stroke()}
  const xy=project({lat:pos.latitude,lon:pos.longitude});
  g.beginPath();for(const p of a)g.lineTo(...project(p));g.lineWidth=4;g.strokeStyle='#6b9386';g.stroke();
  g.beginPath();for(const p of a.filter(x=>x.t<=at))g.lineTo(...project(p));g.lineTo(...xy);g.strokeStyle='#e2f5ae';g.stroke();
  for(const [i,p] of a.entries()){
    const [x,y]=project(p);
    g.fillStyle=i===0||p.t<=at?'#e2f5ae':'#aecac3';
    g.beginPath();g.arc(x,y,5,0,Math.PI*2);g.fill();
    const label={0:[13,-9],7:[-206,25],11:[-75,34],13:[12,-10],16:[14,8],17:[12,7]}[i];
    if(label){g.font='19px system-ui';g.fillText(p.label,x+label[0],y+label[1])}
  }
  g.beginPath();g.arc(...xy,12,0,Math.PI*2);g.fillStyle='#fc945e';g.fill();g.lineWidth=3;g.strokeStyle='white';g.stroke();
  g.font='15px system-ui';g.fillStyle='#d3eee2';g.fillText('СХЕМА  /  БЕЗ МАСШТАБА',32,40);
}
function display(){
  const [a,b]=range();
  $('external').hidden=!video();
  $('explain').hidden=video();
  $('mode').options[1].disabled=!config.enabled;
  $('badge').textContent=paid()?'Платный API':'Локальная проверка';
  $('pricing').textContent=paid()?'Оценка за видео ≈ $'+((b-a)*0.07/60).toFixed(2)+' плюс подключение. Одна сессия без автоповтора.':
    config.enabled?'Модель отключена.':'Для Live нужен сервер с --allow-live и OPENAI_API_KEY.';
  $('share').disabled=!closed||!tabReady;
  $('start').disabled=!closed||!ready||!!run||video()&&(!tabReady||!stream);
  $('start').textContent=paid()?'Запустить платный Live':'Запустить';
  if(!run) draw(a);
}
function log(text){
  const row=document.createElement('div');row.textContent=clock(t)+'   '+text;
  $('log').append(row);$('log').scrollTop=$('log').scrollHeight;
}
function event(kind,text){
  if(!run||closed) return;
  run.events.push({kind,t:+t.toFixed(2),wallMs:Math.round(now()-startedAt),text});
}
function cleanupStream(){
  if(stream)stream.getTracks().forEach(x=>x.stop());
  stream=null;
  $('preview').srcObject=null;$('preview').hidden=true;canvas.hidden=false;
}
function finish(reason){
  if(closed)return;
  closed=true;
  clearTimeout(deadline);clearInterval(statsTimer);clearInterval(timer);
  bus.postMessage({kind:'stop'});
  cleanupStream();remote?.close();ctx?.close();
  run.end=t;run.stop=stopReason||reason;run.wallMs=Math.round(now()-startedAt);
  run.metrics=score(track,run);
  window.result=run;
  $('stop').disabled=true;$('save').disabled=false;
  report(run.stop+'. Для нового прогона обновите страницу.');
  const m=run.metrics;
  $('lines').textContent=paid()?m.guideTurns:'—';
  $('verdict').textContent=!paid()?'Локальная проверка транспорта. Качество экскурсии не оценивалось.':
    !m.qualityEvidence?'Прогон неполный или нарушены условия. Проверьте отчёт.':
    'Реплик гида: '+m.guideTurns+'. Совпадений с ориентирами: '+m.matchCount+' из '+m.windows.length+'. '+m.caveat;
  if(m.lines.length) for(const x of m.lines) {
    const row=document.createElement('div');
    row.textContent=clock(x.start)+'  '+(x.kind==='output'?'Гид':'Вход')+' · '+x.text;
    $('log').append(row);
  }
  draw(t);
}
function stop(reason,complete=false){
  if(closed||closing)return;
  closing=true;stopReason=reason;
  run.completed=complete;event('stop',reason);
  bus.postMessage({kind:'stop'});
  if(probe){probe=null;finish(reason);return}
  frame.endWalk(reason);
  setTimeout(()=>finish(reason),3000);
}
function constrain(){
  if(!stream)return false;
  const tr=stream.getVideoTracks()[0];
  if(!tr||tr.readyState!=='live')return false;
  if(!video())return true;
  const h=tr.getCaptureHandle?.();
  return h?.origin===location.origin && h?.handle===handle;
}
function position(at,force=false){
  t=Math.min(at,run.limit);draw(t);
  if(force||t-lastGps>=5||t>=run.limit && lastGps!==t){
    const data=packet(track,t);
    frame.gpsUpdate(1,JSON.stringify(data));
    event('gps',data);
    lastGps=t;
    $('fixes').textContent=++run.fixes;
  }
}
function sample(at){
  if(!started||closed||closing)return;
  if(!Number.isFinite(at)||at<run.start-1||at<t-1||at-t>4) return stop('Скачок видеовремени');
  if(at>t) {position(at);stalled=now()}
  if(t>=run.limit)stop('Фрагмент завершён',true);
}
function receive({data}){
  if(data.kind==='error'){
    tabReady=false;
    const message=source()==='local'?'Не удалось воспроизвести файл. Нужна полная запись от 42:42.':'Ошибка YouTube '+data.code+'. Проверьте доступность встраивания ролика.';
    report(message);
    if(!closed)stop(message);
    display();return;
  }
  if(data.kind!=='clock'||!video())return;
  if(data.id!==(source()==='local'?'local':track.videoId)){if(!closed)stop('Источник видео изменился');return}
  lastClock=now();
  if(!tabReady){tabReady=true;display();report('Проигрыватель готов. Выберите его вкладку.')}
  if(probe && !closed && !closing && data.state===1 && data.rate===1 && Number.isFinite(data.t)) {
    const start=run.start;
    if(data.t>=start-4 && data.t<=start+1){
      probe.first??=data.t;
      if(data.t-probe.first>=1) {
        bus.postMessage({kind:'stop'});
        run.probeSec=+(data.t-probe.first).toFixed(2);
        event('sourceReady',run.probeSec);
        probe=null;
        connect();
      }
    }
    return;
  }
  if(started && !closing && !closed) {
    if(data.state===0)return stop('Ролик закончился раньше отметки');
    if(data.state===1){
      if(data.rate!==1)return stop('Изменилась скорость');
      if(t===run.start && data.t<run.start && data.t>=run.start-4)return;
      sample(data.t);
    }
  }
};
$('open').onclick=()=>{
  resetViewer();display();
  window.open('/viewer.html'+(source()==='local'?'?local':'')+'#'+handle,'_blank','noopener');
  report('Вернитесь сюда после загрузки ролика в новой вкладке.');
};
$('share').onclick=async()=>{
  cleanupStream();
  try{
    stream=await navigator.mediaDevices.getDisplayMedia({video:{displaySurface:'browser',frameRate:{ideal:8,max:10},width:{ideal:640}},audio:false,selfBrowserSurface:'exclude',surfaceSwitching:'exclude'});
    const v=stream.getVideoTracks()[0];
    for(let i=0;i<20 && !v.getCaptureHandle?.();i++)await new Promise(r=>setTimeout(r,100));
    window.captureDiagnostic={surface:v.getSettings().displaySurface,handle:!!v.getCaptureHandle?.(),matches:constrain()};
    if(!constrain()) throw Error('WrongTab');
    const lost=()=>{if(!closed)stop('Захват вкладки прекращён');else {cleanupStream();display()}};
    v.onended=lost;v.oncapturehandlechange=()=>{if(!constrain())lost()};
    $('preview').srcObject=stream;$('preview').hidden=false;canvas.hidden=true;
    report('Вкладка подтверждена. Перед сеансом проверим, что ролик воспроизводится.');
  } catch(e) {cleanupStream();report('Нужна вкладка «Odense Video» в обычном окне Chrome. '+(e.message==='WrongTab'?'Вкладка не подтверждена.':e.name))}
  display();
};
$('source').onchange=()=>{
  resetViewer();display();
  report(source()==='local'?'Выберите в новой вкладке полную запись с тем же монтажом.':'Готово к запуску');
};
$('mode').onchange=display;
$('clip').onchange=()=>{bus.postMessage({kind:'cue',start:range()[0]});display()};
$('stop').onclick=()=>stop('Остановлено вручную');
$('save').onclick=()=>{
  const a=document.createElement('a');
  a.href=URL.createObjectURL(new Blob([JSON.stringify(run,null,2)],{type:'application/json'}));
  a.download='odense-'+run.mode+'-'+run.start+'.json';a.click();setTimeout(()=>URL.revokeObjectURL(a.href),1000);
};
window.silentInput=()=>{
  const dest=ctx.createMediaStreamDestination(),osc=ctx.createOscillator(),gain=ctx.createGain();
  gain.gain.value=0;osc.connect(gain);gain.connect(dest);osc.start();
  return dest.stream;
};
window.captureInput=()=>{if(!constrain())throw Error('capture');return stream};
async function localAnswer(sdp){
  const pc=remote=new RTCPeerConnection();
  pc.ondatachannel=({channel:c})=>{
    c.onmessage=({data})=>{
      const e=JSON.parse(data);
      if(e.type==='session.thinking.append') {
        run.received++;
        c.send(JSON.stringify({type:'session.thinking.appended',client_event_id:e.event_id}));
      }
      if(e.type==='session.close')c.send(JSON.stringify({type:'session.closed'}));
    };
    c.send(JSON.stringify({type:'session.started'}));
  };
  await pc.setRemoteDescription({type:'offer',sdp});
  await pc.setLocalDescription(await pc.createAnswer());
  if(pc.iceGatheringState!=='complete')await new Promise(resolve=>{
    pc.onicegatheringstatechange=()=>{if(pc.iceGatheringState==='complete')resolve()};
  });
  return pc.localDescription.sdp;
}
async function stats(){
  if(statsBusy||closed||!started)return;
  statsBusy=true;
  try {
    const rows=await frame.replayStats();
    if(closed)return;
    for(const r of rows.values())if(r.type==='outbound-rtp' && r.kind==='video'){
      run.videoBytes=Math.max(run.videoBytes,r.bytesSent||0);
      run.frames=Math.max(run.frames,r.framesEncoded||0);
    }
    $('bytes').textContent=Math.round(run.videoBytes/1024)+' КБ';
    if(remote)for(const r of (await remote.getStats()).values())
      if(r.type==='inbound-rtp' && r.kind==='video') run.decoded=Math.max(run.decoded,r.framesDecoded||0);
  } finally {statsBusy=false}
}
window.bridge={
  async offer(id,sdp){
    if(closed||closing)return;
    try {
      if(!sdp.includes('m=video ')||!constrain())return stop('Видеоканал недоступен');
      let answer;
      if(paid()){
        const res=await fetch('/offer',{method:'POST',headers:{'x-walk-ticket':config.token},body:sdp});
        if(!res.ok)return stop('Сеанс не открыт · '+await res.text());
        answer=await res.text();
      }else answer=await localAnswer(sdp);
      if(!closing&&!closed) await frame.answer(id,answer,'');
    }catch{stop('Не удалось согласовать WebRTC')}
  },
  connected(){
    setTimeout(async()=>{
      if(closed||closing)return;
      const button=frame.document.getElementById('camera');
      if(button.disabled||!constrain())return stop('Сервер отклонил видео');
      await button.onclick();
      if(!frame.replaySending()||!constrain())return stop('Видео не передаётся');
      started=true;
      stalled=now();
      report('Идёт проверка без микрофона и вопросов');
      log(video()?'Захват вкладки включён':'Локальный канал открыт');
      position(run.start,true);
      if(video()) bus.postMessage({kind:'play',start:run.start});
      statsTimer=setInterval(stats,600);
      const begin=now();
      timer=setInterval(()=>{
        if(closing||closed)return;
        if(!constrain())return stop('Захват недоступен');
        if(!video()) position(run.start+(now()-begin)*(run.limit-run.start)/12000);
        else if(now()-stalled>12000)return stop('Нет движения видео 12 секунд');
        if(now()-begin>9000 && !run.videoBytes)return stop('Нет исходящего видео');
        if(!video()&&t>=run.limit)stop('Проверка канала завершена',true);
      },100);
    },0);
  },
  ack(){if(run&&!closed)run.gpsAcknowledged++},
  transcript(id,user,delta){
    event(user?'input':'output',delta);
    if(user)stop('Неожиданный входной текст');
    else $('lines').textContent=score(track,{...run,end:t}).guideTurns;
  },
  lost(){finish('Связь потеряна')},done(){finish('Сеанс закрыт')},delegate(){event('delegation','Внешние запросы отключены')},
  back(){},interrupted(id,value){if(value)stop('Связь прервалась')}
};
$('start').onclick=async()=>{
  if(run||!ready||video()&&(!constrain()||!lastClock||now()-lastClock>4000))return report('Проверьте вкладку с роликом.');
  const [start,limit]=range();
  if(paid()&&!confirm('Передать только изображение выбранной вкладки и восстановленные GPS в платный GPT Live? Оценка $'+((limit-start)*.07/60).toFixed(2)+' плюс подключение.'))return;
  for(const id of ['source','mode','clip','open','share','start'])$(id).disabled=true;
  $('stop').disabled=false;
  startedAt=now();t=start;closed=false;
  run={source:source(),mode:paid()?'live':'loopback',videoId:source()==='youtube'?track.videoId:null,start,limit,
    recordedAt:new Date().toISOString(),track:track.kind,fixes:0,received:0,videoBytes:0,frames:0,decoded:0,gpsAcknowledged:0,events:[]};
  report('Установка WebRTC…');
  try {
    ctx=new AudioContext();await ctx.resume();
    if(closed||closing)return;
    if(video()){
      // Require actual 1x playback before a paid offer, not just iframe readiness.
      probe={};
      report('Проверяю ход видео до открытия сеанса…');
      bus.postMessage({kind:'play',start:start-3});
      deadline=setTimeout(()=>stop('Плеер не начал воспроизведение. Live не запускался'),15000);
    }else connect();
  }catch{stop('Не удалось создать аудиоканал')}
};
async function connect(){
  clearTimeout(deadline);
  deadline=setTimeout(()=>stop('Достигнут лимит времени'),(video()?run.limit-run.start+30:40)*1000);
  report('Установка WebRTC…');
  try{
    if(!video())stream=canvas.captureStream(8);
    frame.document.getElementById('web').value='off';
    frame.document.getElementById('pocket').value='off';
    await frame.beginWalk(1,'','free');
  }catch{stop('Ошибка подготовки')}
};
window.addEventListener('pagehide',()=>{stop('Выход');cleanupStream()});
$('app').onload=()=>{
  frame=$('app').contentWindow;
  if(!frame.beginWalk)return;
  ready=true;display();report('Готово к запуску');
};
resetViewer();
$('app').src='/guide';
display();
