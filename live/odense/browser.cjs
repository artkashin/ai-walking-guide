// Public browser APIs only. No external requests, hardware, keys or fabricated narration.
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const fs=require('node:fs');
(async()=>{
  const srv=(await import('./server.mjs')).server();
  await new Promise(resolve=>srv.listen(0,'127.0.0.1',resolve));
  let browser;
  try {
    const origin='http://127.0.0.1:'+srv.address().port;
    browser=await chromium.launch({executablePath:process.env.CHROMIUM});
    const p=await browser.newPage({viewport:{width:1250,height:950}});
    const errors=[],outside=[];
    p.on('pageerror',e=>{errors.push(e.message);console.log(String(e))});
    p.on('console',m=>{if(m.type()==='error')console.log(m.text().slice(0,200))});
    await p.route('**/*',r=>{
      const u=new URL(r.request().url());
      if(u.origin!==origin||u.pathname==='/offer') {outside.push(u.pathname);return r.abort()}
      return r.continue();
    });
    await p.goto(origin);
    await p.waitForFunction(()=>!document.querySelector('#start').disabled,null,{timeout:5000});
    await p.click('#start');
    await p.waitForFunction(()=>!!window.result,null,{timeout:40000});
    const r=await p.evaluate(()=>window.result);
    console.log(JSON.stringify({...r,events:r.events.length,metrics:undefined}));
    fs.writeFileSync('odense-loopback.json',JSON.stringify(r,null,2));
    await p.screenshot({path:'odense-loopback.png',fullPage:true});
    assert.deepEqual(errors,[]);assert.deepEqual(outside,[]);
    assert.equal(r.completed,true);
    assert.equal(r.metrics.qualityEvidence,false);
    assert.equal(r.metrics.guideTurns,0);
    assert.equal(r.metrics.userTurns,0);
    assert.ok(r.received>30 && r.gpsAcknowledged>30);
    assert.ok(r.frames>0 && r.videoBytes>0 && r.decoded>0);
    assert.equal(r.start,20);assert.equal(r.end,2562);
    assert.equal(await p.evaluate(()=>document.querySelector('#app').contentWindow.replaySending()),false);
  }finally{await browser?.close();srv.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
