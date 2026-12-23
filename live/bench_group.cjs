// Desktop transport startup comparison only. No speaker-to-speaker latency claim.
// Run from repo root with ffmpeg, Node, Chromium and Playwright installed.
const {chromium}=require('playwright');
const {execFileSync}=require('node:child_process');
const http=require('node:http');
const fs=require('node:fs');
const samples=execFileSync('ffmpeg',['-v','error','-f','lavfi','-i','sine=frequency=660:sample_rate=16000:duration=12','-f','s16le','pipe:1']);
const mp3=execFileSync('ffmpeg',['-v','error','-f','s16le','-ar','16000','-ac','1','-i','pipe:0','-c:a','libmp3lame','-b:a','64k','-f','mp3','pipe:1'],{input:samples});
const service=http.createServer((req,res)=>{
  if(req.url==='/') return res.writeHead(200,{'Content-Type':'text/html'}).end(fs.readFileSync('app/src/main/assets/group/listen.html'));
  const pcm=req.url==='/audio';
  if(!pcm && req.url!=='/test.mp3') return res.writeHead(404).end();
  res.writeHead(200,{'Content-Type':pcm?'application/octet-stream':'audio/mpeg','Cache-Control':'no-store','X-Content-Type-Options':'nosniff'});
  if(pcm) {const wait=Buffer.alloc(9);wait.writeInt32BE(Date.now()|0,5);res.write(wait)}
  let n=0;
  const timer=setInterval(()=>{
    if(n===120) { clearInterval(timer);res.end();return }
    if(pcm) {
      const header=Buffer.alloc(9);
      header[0]=1;
      header.writeInt32BE(Date.now()|0,5);
      res.write(Buffer.concat([header,samples.subarray(3200*n,3200*(n+1))]));
    } else res.write(mp3.subarray(800*n,800*(n+1)));
    n++;
  },100);
  res.on('close',()=>clearInterval(timer));
});
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM,args:['--autoplay-policy=no-user-gesture-required']});
  try {
    await new Promise(resolve=>service.listen(0,'127.0.0.1',resolve));
    console.log('Chromium',browser.version(),'click to first nonzero audio graph sample, ms');
    for(let i=0;i<3;i++) {
      const values=await Promise.all(['pcm','mp3'].map(async kind=>{
        const page=await browser.newPage();
        await page.goto('http://127.0.0.1:'+service.address().port+'/');
        const result=await page.evaluate(async kind=>{
          let source,player;
          const start=performance.now();
          if(kind==='pcm') {
            by('start').click();
            source=gain;
          } else {
            ctx=new AudioContext();
            await ctx.resume();
            player=new Audio('/test.mp3');
            source=ctx.createMediaElementSource(player);
            player.play().catch(()=>{});
          }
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
        },kind);
        await page.close();
        return [kind,result];
      }));
      console.log(Object.fromEntries(values));
    }
  } finally {service.closeAllConnections();service.close();await browser.close()}
})().catch(err=>{console.error(err);process.exitCode=1});
