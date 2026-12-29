import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {check,distance,fix,gpx,packet,score} from './core.mjs';
import {server,sessionBody} from './server.mjs';
const track=check(JSON.parse(readFileSync(new URL('track.json',import.meta.url))));
test('all chapter anchors, exact video time, no extrapolation',()=>{
  const a=track.anchors;
  assert.equal(a.length,18);
  for(const p of a) {
    const f=fix(track,p.t);
    assert.deepEqual([f.latitude,f.longitude],[p.lat,p.lon]);
  }
  assert.equal(fix(track,19),null);
  assert.equal(fix(track,2562.1),null);
  assert.equal(fix(track,55).latitude,55.39909);
  assert.throws(()=>check({anchors:[a[1],a[0]]}));
  const lengths=a.slice(1).map((p,i)=>distance(p,a[i]));
  const speeds=lengths.map((d,i)=>d/(a[i+1].t-a[i].t));
  console.log('Polyline (metres)',Math.round(lengths.reduce((x,y)=>x+y)), 'max m/s',Math.max(...speeds).toFixed(2));
  assert.ok(Math.max(...speeds)<4);
  const xml=gpx(track);
  assert.equal(xml.match(/<trkpt /g).length,2543);
  assert.match(xml,/2000-01-01T00:42:42.000Z/);
});
test('no hidden answers in GPS or instructions',()=>{
  const body=sessionBody('sdp');
  assert.equal(body.session.store,false);
  assert.equal(body.session.model,'gpt-live-1.2');
  assert.ok(!body.session.input);
  for(const x of track.anchors) {
    const p=packet(track,x.t);
    assert.equal(p.nearest,null);
    assert.deepEqual(p.nearby,[]);
    assert.ok(!JSON.stringify(p).includes(x.label));
    assert.ok(!body.session.instructions.includes(x.label));
  }
});
test('silent runs, fragmented speech, input invalidation and loopback isolation',()=>{
  const r={start:801,end:981,events:[{kind:'gps',t:801}],source:'youtube',mode:'live',completed:true,videoBytes:100,gpsAcknowledged:1};
  assert.equal(score(track,r).longestTranscriptGapSec,180);
  assert.equal(score(track,r).guideTurns,0);
  assert.equal(score(track,r).firstSpeechSec,null);
  for(const [t,text] of [[803,'Слушаю.'],[841,'Кафедр'],[842,'альный собор'],[930,'Ратуша']])r.events.push({kind:'output',t,text});
  const m=score(track,r);
  assert.deepEqual([m.userTurns,m.guideTurns,m.matchCount,m.firstSpeechSec],[0,2,2,40]);
  assert.equal(m.qualityEvidence,true);
  assert.equal(score(track,{...r,source:'local'}).qualityEvidence,true);
  for(const invalid of [{mode:'loopback'},{source:'control'},{videoBytes:0},{completed:false},{gpsAcknowledged:0}])
    assert.equal(score(track,{...r,...invalid}).qualityEvidence,false);
  r.events.push({kind:'input',t:937,text:'вопрос'});
  assert.equal(score(track,r).qualityEvidence,false);
});
test('default server has no paid path or real capture permissions',async()=>{
  const srv=server();
  await new Promise(resolve=>srv.listen(0,'127.0.0.1',resolve));
  try {
    const url='http://127.0.0.1:'+srv.address().port;
    assert.equal((await fetch(url+'/offer',{method:'POST'})).status,403);
    assert.equal((await fetch(url+'/config',{headers:{referer:url+'/viewer.html'}})).status,403);
    assert.deepEqual(await (await fetch(url+'/config',{headers:{referer:url+'/'}})).json(),{enabled:false,token:null});
    const res=await fetch(url+'/guide');
    const page=await res.text();
    assert.match(page,/parent.silentInput\(\)/);
    assert.match(page,/parent.captureInput\(\)/);
    assert.doesNotMatch(page,/navigator.mediaDevices.getUserMedia\(/);
    assert.equal(res.headers.get('permissions-policy'),'camera=(), microphone=()');
    assert.equal((await fetch(url+'/server.mjs')).status,404);
  }finally{srv.close()}
});
