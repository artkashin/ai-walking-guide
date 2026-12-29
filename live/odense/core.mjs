// Timeline is always in seconds from the beginning of the source, never wall time.
export function check(track) {
  const a=track.anchors;
  if (!Array.isArray(a)||a.length<2) throw Error('Empty track');
  for(const [i,p] of a.entries()) {
    if(![p.t,p.lat,p.lon].every(Number.isFinite)||p.t<0||(i && a[i-1].t>=p.t)||
       Math.abs(p.lat-55.4)>.1||Math.abs(p.lon-10.39)>.1) throw Error('Bad anchor '+i);
  }
  return track;
}
export function fix(track,t) {
  const a=track.anchors;
  if (!Number.isFinite(t)||t<a[0].t||t>a.at(-1).t) return null;
  let j=a.findIndex(p=>p.t>=t);
  if(!j) j=1;
  const p=a[j-1],q=a[j],f=(t-p.t)/(q.t-p.t);
  const lerp=k=>+(p[k]+(q[k]-p[k])*f).toFixed(6);
  return {latitude:lerp('lat'),longitude:lerp('lon'),age_s:0,
    // Synthetic receiver precision, not a measured error for the reconstruction.
    accuracy_m:15,simulated:true};
}
export function packet(track,t) {
  // Ground truth (names, scores and future waypoints) stays out of model context.
  return {current_location:fix(track,t),nearest:null,nearby:[]};
}
export function clock(t) {
  return Math.floor(t/60)+':'+String(Math.floor(t%60)).padStart(2,'0');
}
export function distance(a,b) {
  const rad=Math.PI/180;
  const h=Math.sin((a.lat-b.lat)*rad/2)**2+
    Math.cos(a.lat*rad)*Math.cos(b.lat*rad)*Math.sin((a.lon-b.lon)*rad/2)**2;
  return 12742000*Math.asin(Math.sqrt(h));
}
export function turns(events) {
  const out=[];
  for(const e of events) {
    if(!['input','output'].includes(e.kind)||!e.text) continue;
    const last=out.at(-1);
    if(last && e.kind===last.kind && e.t-last.end<=4 && e.t>=last.end) {
      last.text+=e.text;
      last.end=e.t;
    } else out.push({kind:e.kind,start:e.t,end:e.t,text:e.text});
  }
  return out;
}
export function score(track,run) {
  const lines=turns(run.events);
  const speech=lines.filter(x=>x.kind==='output' && x.text.replace(/слушаю/gi,'').match(/[а-яa-z]{3}/i));
  const windows=track.anchors.filter(a=>a.t>=run.start && a.t<=run.end).map(a=>{
    const re=new RegExp(a.match,'iu');
    const hits=speech.filter(x=>x.start<=a.t+60 && x.end>=a.t-30 && re.test(x.text));
    return {t:a.t,label:a.label,hits:hits.length,first:hits[0]?.start??null};
  });
  const input=lines.filter(x=>x.kind==='input').length;
  const playable=run.events.filter(e=>e.kind==='gps').length;
  let silence=0, prev=run.start;
  for(const x of speech) { silence=Math.max(silence,x.start-prev); prev=Math.max(prev,x.end); }
  return {source:run.source,mode:run.mode,elapsed:+(run.end-run.start).toFixed(1),gpsPackets:playable,
    userTurns:input,guideTurns:speech.length,firstSpeechSec:speech.length?+(speech[0].start-run.start).toFixed(1):null,
    longestTranscriptGapSec:+Math.max(silence,run.end-prev).toFixed(1),
    matchCount:windows.filter(w=>w.hits).length,windows,lines,
    qualityEvidence:run.mode==='live' && ['youtube','local'].includes(run.source) && input===0 &&
      run.completed && playable>0 && run.videoBytes>0 && run.gpsAcknowledged>0,
    caveat:'Словарные совпадения требуют ручной проверки. Тишина измеряется по расшифровке.'};
}
export function gpx(track) {
  const first=track.anchors[0].t, end=track.anchors.at(-1).t;
  const rows=[];
  for(let t=first;t<=end;t++) {
    const p=fix(track,t);
    const time=new Date(Date.UTC(2000,0,1)+1000*t).toISOString();
    rows.push('<trkpt lat="'+p.latitude+'" lon="'+p.longitude+'"><time>'+time+'</time></trkpt>');
  }
  return '<?xml version="1.0" encoding="UTF-8"?>\n<gpx version="1.1" creator="AI Walking Guide" xmlns="http://www.topografix.com/GPX/1/1"><trk><name>Odense • reconstructed from chapter times, synthetic UTC epoch 2000-01-01</name><trkseg>\n'+rows.join('\n')+'\n</trkseg></trk></gpx>\n';
}
