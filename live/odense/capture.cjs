// Runs in a fresh CI-only Chrome profile. The capture target is a separate local
// player tab, never a desktop. No API key, audio, screenshots or video artifacts.
const assert=require('node:assert/strict');
const fs=require('node:fs');
const {chromium}=require('playwright');
const external=process.argv.includes('--embed');
const local=process.argv.includes('--file');
const report={source:external?'official-embed':local?'local-test-pattern':'fixture',ok:false};
(async()=>{
  const srv=(await import('./server.mjs')).server();
  await new Promise(resolve=>srv.listen(0,'127.0.0.1',resolve));
  let browser,app;
  try {
    const origin='http://127.0.0.1:'+srv.address().port;
    browser=await chromium.launchPersistentContext("",{executablePath:process.env.CHROMIUM,headless:false,
      args:['--auto-select-tab-capture-source-by-title=Odense Video']});
    const context=browser;
    if(!external) await context.route('**/*',r=>{
      const u=new URL(r.request().url());
      if(u.origin===origin) return r.continue();
      if(u.href!=='https://www.youtube.com/iframe_api')return r.abort();
      // A paused clock before and during motion covers buffering and recovery.
      return r.fulfill({contentType:'text/javascript',body:`
        window.YT={Player:class {
          constructor(id,opts){
            this.t=0;this.opts=opts;this.state=5;
            document.getElementById(id).textContent='Test clock';
            setTimeout(()=>opts.events.onReady(),100);
          }
          getCurrentTime(){return this.t}
          getPlayerState(){return this.state}
          getVideoData(){return {video_id:this.opts.videoId}}
          getPlaybackRate(){return 1}
          setPlaybackRate(){} mute(){} pauseVideo(){clearInterval(this.timer)}
          loadVideoById({startSeconds}){
            this.t=startSeconds;this.state=1;
            this.timer=setInterval(()=>{
              if(this.t===805 && !this.waited) {
                this.waited=true;this.state=3;
                setTimeout(()=>this.state=1,1300);
              }
              if(this.state===1)this.t+=0.5;
              document.getElementById('video').textContent='Fixture '+this.t;
            },200)
          }
        }};
        window.onYouTubeIframeAPIReady();
      `});
    });
    app=await context.newPage();
    app.setDefaultTimeout(18000);
    await app.goto(origin);
    await app.selectOption('#source',local?'local':'youtube');
    assert.equal(await app.locator('#mode').evaluate(el=>el.options[1].disabled),true);
    report.stage='open';
    const [tab]=await Promise.all([context.waitForEvent('page'),app.click('#open')]);
    if(local)await tab.locator('input[type=file]').setInputFiles(__dirname+'/test-pattern.webm');
    await app.bringToFront();
    await app.waitForFunction(()=>!document.querySelector('#share').disabled);
    report.stage='select';
    report.title=await tab.title();
    report.handleSupport=await tab.evaluate(()=>typeof navigator.mediaDevices.setCaptureHandleConfig);
    await app.bringToFront();
    await app.waitForTimeout(500);
    await app.click('#share');
    await app.waitForFunction(()=>!document.querySelector('#start').disabled);
    report.stage='play';
    await app.click('#start');
    await app.waitForFunction(()=>Number(document.querySelector('#fixes').textContent)>=3 || !!window.result,null,{timeout:35000});
    await app.waitForTimeout(800);
    if(await app.isEnabled('#stop')) await app.click('#stop');
    await app.waitForFunction(()=>!!window.result);
    const r=await app.evaluate(()=>window.result);
    Object.assign(report,{stage:'verify',mode:r.mode,gps:r.fixes,start:r.start,end:r.end,decoded:r.decoded,
      received:r.received,preflight:r.probeSec,reason:r.stop,transcript:r.metrics.guideTurns});
    assert.equal(r.mode,'loopback');
    if(local){assert.equal(r.source,'local');assert.equal(r.videoId,null)}
    if(external && !r.probeSec){
      assert.equal(r.fixes,0);
      assert.equal(r.videoBytes,0);
      report.stage='provider-unavailable';
      return;
    }
    assert.ok(r.probeSec>=1);
    assert.equal(r.metrics.userTurns,0);
    assert.ok(r.received>=3 && r.end>r.start+8 && r.decoded>0);
    await tab.close();
    report.ok=true;
  }catch(e){
    report.error=e.name;report.details=e.message.slice(0,120);
    report.capture=await app?.evaluate(()=>window.captureDiagnostic).catch(()=>null);
    report.status=await app?.locator('#status').textContent({timeout:1500}).catch(()=>null);
    if(!external) throw e;
  }finally{
    fs.writeFileSync(external?'embed.json':local?'file.json':'capture.json',JSON.stringify(report,null,2));
    console.log(JSON.stringify(report));
    await browser?.close();srv.close();
  }
})().catch(e=>{console.error(e.message.slice(0,200));process.exitCode=1});
