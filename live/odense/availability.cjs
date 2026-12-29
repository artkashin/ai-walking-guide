// One-off source selection. Use the official player, keep only time/error data.
// A different recording always needs a new GPS track before a real replay.
const { chromium }=require('playwright');
const fs=require('node:fs');
(async()=>{
  const srv=(await import('./server.mjs')).server();
  await new Promise(resolve=>srv.listen(0,'127.0.0.1',resolve));
  let browser;
  const results=[];
  try {
    browser=await chromium.launchPersistentContext('',{executablePath:process.env.CHROMIUM,headless:false});
    for(const id of ['2VfxCEqJaOY','iTPDJX_1eO8','-PtjAX-AyOE','Y3-DjYDs3Zc']){
      const tab=await browser.newPage();
      const origin='http://127.0.0.1:'+srv.address().port;
      await tab.route(origin+'/viewer.mjs',r=>r.fulfill({contentType:'text/javascript',
        body:fs.readFileSync(__dirname+'/viewer.mjs','utf8').replace('jDKNarFfquY',id)}));
      await tab.addInitScript(()=>{
        if(window!==window.top)return;
        const ch=new BroadcastChannel('odense-check');
        window.sample={};
        ch.onmessage=({data})=>{
          if(data.kind==='error') window.sample.error=data.code;
          if(data.kind==='clock') {
            if(!window.sample.tried){window.sample.tried=true;ch.postMessage({kind:'play',start:30})}
            if(data.state===1&&data.t>31)window.sample.seconds=data.t;
          }
        };
      });
      await tab.goto(origin+'/viewer.html#check');
      await tab.waitForFunction(()=>window.sample.error||window.sample.seconds,null,{timeout:15000}).catch(()=>{});
      const sample=await tab.evaluate(()=>window.sample);
      results.push({id,...sample});
      await tab.close();
      if(sample.seconds)break;
    }
  }finally{
    fs.writeFileSync('availability.json',JSON.stringify(results,null,2));
    console.log(JSON.stringify(results));
    await browser?.close();srv.close();
  }
})().catch(e=>{console.error(e.message.slice(0,120));process.exitCode=1});
