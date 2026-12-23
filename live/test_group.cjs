// Run from the repository root. Uses real Web Audio and the Live peer's sender,
// but injects the incoming track locally, so it also works on hosts without ICE.
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const http=require('node:http');
const root='app/src/main/assets/';
const processor=fs.readFileSync(root+'live/group-processor.js','utf8');
const mixer=new Function('window',processor+';return window.GroupMixer')({});
const listener=fs.readFileSync(root+'group/listen.html','utf8');
const unpack=listener.slice(listener.indexOf('function unpackAudio'),listener.indexOf('function play('));
const decode=new Function(unpack+';return unpackAudio')();
const encode=new Function('window',processor+';return packAudio')({});
function roundtrip(samples) {
  const block=encode(samples,new Uint16Array(24));
  const packet=Buffer.concat([Buffer.alloc(9),Buffer.from(block)]);
  assert.equal(packet.readUInt16BE(9),block.byteLength);
  const channel=new Float32Array(1200);
  decode(new DataView(packet.buffer,packet.byteOffset,packet.length),channel);
  assert.deepEqual(Int16Array.from(channel,v=>v*32768),samples);
  return block.byteLength;
}
assert.equal(roundtrip(new Int16Array(1200)),52);
assert.equal(roundtrip(Int16Array.from({length:1200},(_,i)=>(i*i*16384+13849))),2402);
const mixedWidths=Int16Array.from({length:1200},(_,i)=>Math.sin(i*.27)*[0,100,9000,32767][Math.floor(i/96)%4]);
assert(roundtrip(mixedWidths)<2402);
for(const rate of [44100,48000]) {
  const buffers=[];
  const m=new mixer(rate,true,b=>buffers.push(Buffer.from(b)));
  const samples=new Float32Array(rate).fill(1);
  m.push(samples,samples,rate);
  assert.equal(buffers.length,20);
  const full=Buffer.from(encode(new Int16Array(1200).fill(32767),new Uint16Array(24)));
  assert(buffers.every(b=>full.equals(b)));
}
async function hostTest(browser,fallback) {
  const page=await browser.newPage({viewport:{width:360,height:720}});
  const origin=http.createServer((req,res)=>{
    if(req.url==='/walk.html') return res.writeHead(200,{'Content-Type':'text/html'}).end(fs.readFileSync(root+'live/walk.html'));
    if(req.url==='/group-processor.js') return res.writeHead(200,{'Content-Type':'application/javascript'}).end(processor);
    res.writeHead(403).end();
  });
  await new Promise(resolve=>origin.listen(0,'127.0.0.1',resolve));
  origin.unref();
  await page.goto('http://127.0.0.1:'+origin.address().port+'/walk.html');
  await page.addScriptTag({content:unpack});
  const result=await page.evaluate(async force=>{
    if(force) AudioWorklet.prototype.addModule=()=>Promise.reject(Error());
    const ctx=new AudioContext();
    await ctx.resume();
    function tone(hz) {
      const src=ctx.createOscillator(),dest=ctx.createMediaStreamDestination();
      src.frequency.value=hz;
      src.connect(dest);src.start();
      return dest.stream;
    }
    const wait=ms=>new Promise(r=>setTimeout(r,ms));
    const frames=[],failures=[];
    let mics=0,offers=0;
    navigator.mediaDevices.getUserMedia=async()=>{mics++;return tone(440)};
    window.Walk={offer(){offers++},done(){},connected(){},groupFailure(e){failures.push(e)},
      groupFrame(id,epoch,encoded){
        const raw=Uint8Array.from(atob(encoded),c=>c.charCodeAt(0));
        const packet=new Uint8Array(9+raw.length);
        packet.set(raw,9);
        const channel=new Float32Array(1200);
        unpackAudio(new DataView(packet.buffer),channel);
        const values=Int16Array.from(channel,v=>v*32768);
        function power(hz) {
          let a=0,b=0;
          for(let n=0;n<values.length;n++){
            a+=values[n]*Math.cos(n*hz*Math.PI/12000);
            b+=values[n]*Math.sin(n*hz*Math.PI/12000);
          }
          return Math.round(Math.hypot(a,b)/values.length);
        }
        frames.push({id,epoch,mic:power(440),ai:power(880)});
      }};
    async function turn(id) {
      await beginWalk(id);
      const remote=tone(880);
      current.pc.ontrack({track:remote.getAudioTracks()[0]});
      onEvent(current,{type:'session.started'});
    }
    await turn(1);
    await wait(250);
    const off=groupTap===null && frames.length===0;
    groupMode(1,1,'mixed');
    await wait(980);
    const worklet=!!groupTap?.node?.port;
    const upstream=current.pc.getSenders().filter(s=>s.track?.kind==='audio');
    const original=upstream.length===1 && upstream[0].track===current.mic.getAudioTracks()[0];
    groupMode(1,2,'guide');
    await wait(900);
    groupMode(0,3,'private');
    const count=frames.length;
    await wait(250);
    finish(current,'end');
    await wait(200);
    const quiet=count===frames.length;
    await turn(2);
    groupMode(2,4,'guide');
    await wait(900);
    finish(current,'end');
    await ctx.close();
    return {off,quiet,original,offers,mics,failures,frames,worklet,clean:groupTap===null && !by('audio').srcObject};
  },fallback);
  assert.deepEqual(result.failures,[]);
  assert.equal(result.worklet,!fallback);
  assert(result.off && result.quiet && result.original && result.clean);
  assert.equal(result.mics,2);assert.equal(result.offers,2);
  for(const epoch of [1,2,4]) {
    const group=result.frames.filter(f=>f.epoch===epoch);
    assert(group.length>2 && group.some(f=>f.ai>2000),JSON.stringify(group));
    if(epoch===1) assert(group.some(f=>f.mic>2000 && f.ai>2000));
    else assert(group.every(f=>f.mic<500));
    console.log(fallback?'fallback':'worklet',epoch,group.length,group.at(-1));
  }
  await page.close();
  origin.close();
}
async function guestTest(browser) {
  let joins=0;
  const server=http.createServer((req,res)=>{
    if(req.url==='/test/') return res.end(fs.readFileSync(root+'group/listen.html'));
    if(req.url!=='/test/audio') return res.writeHead(404).end();
    const id=++joins;
    res.writeHead(200,{'Content-Type':'application/octet-stream','Cache-Control':'no-store'});
    const frame=Buffer.concat([Buffer.alloc(9),Buffer.from(encode(new Int16Array(1200).fill(id*1000),new Uint16Array(24)))]);
    frame[0]=2;frame.writeInt32BE(id,1);
    const send=()=>{
      frame.writeInt32BE(Date.now()|0,5);
      res.write(frame.subarray(0,10));res.write(frame.subarray(10));
    };
    const initial=Buffer.alloc(9);initial.writeInt32BE(Date.now()|0,5);res.write(initial);
    const timer=setInterval(send,50);
    if(id===1) setTimeout(()=>res.end(),700);
    res.on('close',()=>clearInterval(timer));
  });
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  try {
    const page=await browser.newPage({viewport:{width:320,height:640}});
    await page.goto('http://127.0.0.1:'+server.address().port+'/test/');
    assert.equal(joins,0);
    await page.click('#start');
    await page.waitForFunction(()=>playing.size>0);
    await page.click('#mute');
    assert(await page.evaluate(()=>gain.gain.value===0));
    await page.waitForFunction(()=>playing.size>0 && [...playing].every(n=>n.buffer.getChannelData(0)[0]>.05),null,{timeout:5000});
    assert.equal(joins,2);
    await page.evaluate(()=>ctx.suspend());
    await page.waitForSelector('#resume',{state:'visible'});
    assert(await page.evaluate(()=>playing.size===0 && muted));
    await page.click('#resume');
    await page.waitForFunction(()=>ctx.state==='running' && playing.size>0);
    assert.equal(joins,2);
    await page.click('#leave');
    assert(await page.evaluate(()=>!ctx && playing.size===0 && document.body.scrollWidth<=320));
    await page.close();
  } finally {server.closeAllConnections();server.close()}
}
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM,args:['--autoplay-policy=no-user-gesture-required']});
  try {
    await hostTest(browser,false);
    await hostTest(browser,true);
    await guestTest(browser);
    console.log('PASS group sources, clipping, mute, rejoin and teardown');
  } finally {await browser.close()}
})().catch(err=>{console.error(err);process.exitCode=1});
