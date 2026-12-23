// Desktop transport startup comparison only. No speaker-to-speaker latency claim.
// Run from repo root with ffmpeg, Node, Chromium and Playwright installed.
const {chromium}=require('playwright');
const {execFileSync}=require('node:child_process');
const http=require('node:http');
const fs=require('node:fs');
const samples=execFileSync('ffmpeg',['-v','error','-f','lavfi','-i','sine=frequency=660:sample_rate=16000:duration=12','-f','s16le','pipe:1']);
const source=fs.readFileSync('app/src/main/assets/live/group-processor.js','utf8');
const mixer=new Function('window',source+';return window.GroupMixer')({});
const blocks=[];
const m=new mixer(48000,false,b=>blocks.push(Buffer.from(b)));
const tone=Float32Array.from({length:48000*12},(_,i)=>.125*Math.sin(2*Math.PI*660*i/48000));
m.push(tone,null,tone.length);
const service=http.createServer((req,res)=>{
  if(req.url==='/pcm/' || req.url==='/packed/') return res.writeHead(200,{'Content-Type':'text/html'}).end(fs.readFileSync('app/src/main/assets/group/listen.html'));
  const pcm=req.url==='/pcm/audio';
  if(!pcm && req.url!=='/packed/audio') return res.writeHead(404).end();
  res.writeHead(200,{'Content-Type':'application/octet-stream','Cache-Control':'no-store','X-Content-Type-Options':'nosniff'});
  {const wait=Buffer.alloc(9);wait.writeInt32BE(Date.now()|0,5);res.write(wait)}
  let n=0;
  const timer=setInterval(()=>{
    if(n===(pcm?120:240)) { clearInterval(timer);res.end();return }
    const header=Buffer.alloc(9);
    header[0]=pcm?1:2;
    header.writeInt32BE(Date.now()|0,5);
    res.write(Buffer.concat([header,pcm?samples.subarray(3200*n,3200*(n+1)):blocks[n]]));
    n++;
  },pcm?100:50);
  res.on('close',()=>clearInterval(timer));
});
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM,args:['--autoplay-policy=no-user-gesture-required']});
  try {
    await new Promise(resolve=>service.listen(0,'127.0.0.1',resolve));
    console.log('Chromium',browser.version(),'click to first nonzero audio graph sample, ms');
    for(let i=0;i<3;i++) {
      const values=await Promise.all(['pcm','packed'].map(async kind=>{
        const page=await browser.newPage();
        await page.goto('http://127.0.0.1:'+service.address().port+'/'+kind+'/');
        const result=await page.evaluate(async ()=>{
          const start=performance.now();
          by('start').click();
          const source=gain;
          const analyser=ctx.createAnalyser();
          source.connect(analyser);
          analyser.connect(ctx.destination);
          const data=new Float32Array(analyser.fftSize);
          while(performance.now()-start<11500) {
            analyser.getFloatTimeDomainData(data);
            if(data.some(x=>Math.abs(x)>.01)) return Math.round(performance.now()-start);
            await new Promise(r=>setTimeout(r,10));
          }
          return 'timeout';
        });
        await page.close();
        return [kind,result];
      }));
      console.log(Object.fromEntries(values));
    }
  } finally {service.closeAllConnections();service.close();await browser.close()}
})().catch(err=>{console.error(err);process.exitCode=1});
