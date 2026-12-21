"""Make a disposable emulator-only loopback from the CI debug APK. Never upload or release it."""
from zipfile import ZipFile, ZIP_DEFLATED

# The native side starts the production foreground service but rejects the dummy SDP
# before constructing an HTTP call. Keep both audio peers on the emulator.
peer = """
let remote, channel, counts=[], checkCount=0, cues=0, gps=0;
async function measure() {
  const s=current;
  if (!s?.started || !hidden || !remote) return;
  const stats=await s.pc.getStats();
  let rx=0,tx=0;
  stats.forEach(r=>{
    if(r.kind==='audio' && r.type==='inbound-rtp') rx+=r.packetsReceived;
    if(r.kind==='audio' && r.type==='outbound-rtp') tx+=r.packetsSent;
  });
  if(hidden) counts.push([rx,tx]);
}
const pulse=livePulse;
livePulse=function(level){
  pulse(level);
  if(hidden && current?.started) {
    checkCount++;
    measure();
  }
};
const visibility=setHidden;
setHidden=function(value) {
  const report=hidden && !value && current?.started;

  visibility(value);
  if(report) {
    const first=counts[0],last=counts[counts.length-1];
    const ok=counts.length>=2 && last[0]>first[0] && last[1]>first[1] && !current.cam && cues>0;
    statusText((ok?'POCKET_OK':'POCKET_FAILED')+' '+JSON.stringify([counts,cues,checkCount,gps]));
  }
};
async function gather(pc) {
  if(pc.iceGatheringState==='complete') return;
  await new Promise(resolve=>{
    pc.onicegatheringstatechange=()=>{if(pc.iceGatheringState==='complete')resolve()};
    setTimeout(resolve,2500);
  });
}
answer=async function(id,sdp,error) {
  const s=current;
  try {
    if(!error) throw Error('expected invalid offer rejection');
    remote=new RTCPeerConnection();
    remote.ondatachannel=ev=>{
      channel=ev.channel;
      channel.onmessage=({data})=>{
        const msg=JSON.parse(data);
        if(msg.type==='session.commentary.append' && msg.content?.includes('кораблик') && msg.delegation_id==='local-1') cues++;
        if(msg.type==='session.thinking.append' && msg.content.includes('55.39604')) gps++;
        if(msg.type==='session.close') channel.send(JSON.stringify({type:'session.closed', usage:{seconds:30}}));
      };
      channel.send(JSON.stringify({type:'session.started'}));
      channel.send(JSON.stringify({type:'session.input_transcript.delta',delta:'Расскажи про Бумажный '}));
      channel.send(JSON.stringify({type:'session.input_transcript.delta',delta:'кораблик'}));
      channel.send(JSON.stringify({type:'session.delegation.created',delegation:{id:'local-1',target:'client'}}));
    };
    remote.addTrack(s.mic.getAudioTracks()[0],s.mic);
    await gather(s.pc);
    await remote.setRemoteDescription(s.pc.localDescription);
    await remote.setLocalDescription(await remote.createAnswer());
    await gather(remote);
    await s.pc.setRemoteDescription(remote.localDescription);
    // Advance the clock only in this test, so the first hidden pulse can prompt.

  } catch(e) { statusText('Loopback error '+e.name) }
};
"""
with ZipFile("fixture/app-debug.apk") as source, ZipFile("fixture/tmp.apk","w") as dest:
    for info in source.infolist():
        if info.filename.startswith("META-INF/") and info.filename.endswith((".SF",".RSA",".MF",".DSA",".EC")):
            continue
        data=source.read(info)
        if info.filename=="assets/live/walk.html":
            html=data.decode()
            assert html.count("Walk.offer(s.id,offer.sdp);")==1
            html=html.replace("Walk.offer(s.id,offer.sdp);","Walk.offer(s.id,'invalid-local-test');")
            data=html.replace("</script>",peer+"</script>").encode()
        dest.writestr(info,data)
