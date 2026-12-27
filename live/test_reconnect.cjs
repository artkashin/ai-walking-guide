// Exercise the packaged UI with real Chromium media tracks and a synthetic Android bridge.
// Deliberately keep both the OpenAI API and ICE connectivity out of this failure test.
const { chromium } = require('playwright');
const assert = require('node:assert/strict');
const path = require('node:path');
(async()=>{
  const browser=await chromium.launch({
    ...(process.env.CHROMIUM ? {executablePath:process.env.CHROMIUM} : {}),
    args:['--use-fake-device-for-media-stream','--use-fake-ui-for-media-stream']
  });
  try {
    const page=await browser.newPage({viewport:{width:360,height:740}});
    page.setDefaultTimeout(6000);
    const errors=[];
    page.on('pageerror',e=>errors.push(e.message));
    await page.route('**/*',r=>r.fulfill({path:path.resolve('app/src/main/assets/live/walk.html'),contentType:'text/html'}));
    await page.addInitScript(()=>{
      window.losses=[]; window.calls=[]; window.finished=[]; window.manual=[];
      window.Walk={
        requestStart(...args){window.startFlags=args},
        talkNow(){window.direct=true},
        interrupted(id,blocked){window.blocked=blocked},
        offer(id){calls.push(id)}, connected(){},
        lost(id,transport){losses.push(id);window.retryable=transport},
        retry(id){manual.push(id)},
        done(id,resume){finished.push([id,resume])},
        disarm(){window.disarmed('Остановлено')}
      };
    });
    await page.goto('https://appassets.androidplatform.net/');
    await page.evaluate(()=>keyState(true));
    async function start(id) {
      await page.evaluate(async id=>{
        await beginWalk(id);
        onEvent(current,{type:'session.started'});
        window.state=value=>{
          Object.defineProperty(current.pc,'connectionState',{value,configurable:true});
          current.pc.onconnectionstatechange();
        };
      },id);
      assert(await page.isEnabled('#stop'));
    }
    assert(await page.isVisible('#price'));
    assert(await page.isHidden('#groupPause'));
    await page.click('#wake');
    assert.deepEqual(await page.evaluate(()=>startFlags.slice(-3,-1)),[false,false]);
    await page.click('#start');
    assert.deepEqual(await page.evaluate(()=>startFlags.slice(-3,-1)),[false,true]);
    await page.evaluate(()=>waiting('Ожидание'));
    await page.click('#talkNow');
    assert(await page.evaluate(()=>direct));
    await start(1);
    await page.evaluate(()=>{window.first=current; state('disconnected')});
    assert.equal(await page.evaluate(()=>current===first && !first.closing),true,'temporary loss must not end the call');
    await page.evaluate(()=>state('connected'));
    assert.match(await page.innerText('#status'),/восстановлена/);
    assert.deepEqual(await page.evaluate(()=>[calls,losses,finished]),[[1],[],[]]);
    await page.evaluate(()=>{livePulse(0,1,false);current.lostAt=performance.now()-12000;livePulse(0,1,false)});
    assert(await page.evaluate(()=>blocked && current===first && first.mic.getTracks()[0].readyState==='live'));
    await page.evaluate(()=>{livePulse(0,1,true);livePulse(0,999,false,true)});
    assert(await page.evaluate(()=>!blocked && current===first && calls.length===1));
    await page.evaluate(()=>{state('disconnected'); current.lostAt=performance.now()-26000; livePulse(0)});
    assert(await page.isVisible('#retry'));
    assert.deepEqual(await page.evaluate(()=>[losses,first.mic.getTracks()[0].readyState,first.pc.connectionState==='closed'||first.pc.signalingState==='closed']),[[1],'ended',true]);
    await start(2);
    await page.evaluate(()=>{
      first.dc.onclose?.(); onEvent(first,{type:'session.closed'});
      recoveryStatus(1,'old');
      window.second=current;
      second.dc.onclose();
      second.dc.onerror?.();
    });
    assert.deepEqual(await page.evaluate(()=>losses),[1,2]);
    assert(await page.isEnabled('#retry'));
    await page.click('#retry');
    assert.deepEqual(await page.evaluate(()=>manual),[2]);
    await page.evaluate(()=>recoveryStatus(2,'Нет сети'));
    assert(await page.isEnabled('#retry'));
    await start(3);
    await page.evaluate(()=>{
      Object.defineProperty(current.dc,'readyState',{value:'open'});
      current.dc.send=()=>{throw new Error('transport closed')};
    });
    await page.click('#stop');
    await page.waitForFunction(()=>finished.length===1);
    assert.deepEqual(await page.evaluate(()=>[losses,finished]),[[1,2],[[3,false]]]);
    assert(await page.isEnabled('#start'));
    await start(4);
    // Keep the call controls ahead of transport setup and privacy above both.
    const above = (first,second)=>page.evaluate(([a,b])=>
      by(a).getBoundingClientRect().bottom<=by(b).getBoundingClientRect().top,[first,second]);
    assert(await above('stop','groupTransport'));
    await page.evaluate(()=>groupStatus('mixed','Гид и ваш микрофон'));
    assert(await page.isVisible('#broadcast #groupHint'));
    assert(await page.isVisible('#groupPause'));
    assert(await above('groupPause','meter'));
    await page.evaluate(()=>groupStatus('private','Гости вас не слышат'));
    assert.equal(await page.innerText('#groupPause'),'Вернуться к группе');
    await page.evaluate(()=>groupStatus('','Трансляция завершена'));
    assert(await page.isHidden('#groupPause'));
    assert(await page.isVisible('#group #groupHint'));
    await page.evaluate(()=>state('failed'));
    await page.click('#cancelRetry');
    assert(await page.isVisible('#start'));
    assert(await page.isHidden('#retry'));
    await page.evaluate(async()=>{await beginWalk(5);await answer(5,'','Нет сети',true)});
    assert(await page.evaluate(()=>retryable && recoveryId===5));
    await page.evaluate(async()=>{await beginWalk(6);livePulse(0,6,true,true)});
    assert(await page.evaluate(()=>retryable && recoveryId===6));
    assert.deepEqual(errors,[]);
    console.log('PASS: transient disconnect, persistent loss, duplicate callbacks, retry, stop and cleanup');
  } finally { await browser.close() }
})().catch(err=>{console.error(err);process.exitCode=1});
