// Keep the scoring dashboard and its labels outside the shared tab.
const bus=new BroadcastChannel('odense-'+location.hash.slice(1));
const id='jDKNarFfquY';
let player,ready=false;
navigator.mediaDevices?.setCaptureHandleConfig?.({exposeOrigin:true,handle:location.hash.slice(1),permittedOrigins:[location.origin]});
function report() {
  if(!ready) return;
  bus.postMessage({kind:'clock',t:player.getCurrentTime(),state:player.getPlayerState(),
    id:player.getVideoData().video_id,rate:player.getPlaybackRate()});
}
bus.onmessage=({data})=>{
  if(!ready) return;
  if(data.kind==='cue') {
    player.mute();
    player.cueVideoById({videoId:id,startSeconds:data.start});
  }
  if(data.kind==='play') {
    player.mute();
    player.loadVideoById({videoId:id,startSeconds:data.start});
    player.setPlaybackRate(1);
  }
  if(data.kind==='stop') player.pauseVideo();
  report();
};
window.onYouTubeIframeAPIReady=()=>{
  player=new YT.Player('video',{width:'100%',height:'100%',videoId:id,
    playerVars:{origin:location.origin,playsinline:1,rel:0,start:20},
    events:{onReady(){ready=true;player.mute();report();setInterval(report,250)},
      onStateChange:report,onError:e=>bus.postMessage({kind:'error',code:e.data})}});
};
function useFile(){
  const target=document.getElementById('video');
  const label=document.createElement('label');
  label.textContent='Выберите разрешённую копию записи Flexxen с исходными отметками времени от 00:00 до 42:42. ';
  const input=document.createElement('input');
  input.type='file';input.accept='video/*';
  label.append(input);target.replaceChildren(label);
  input.onchange=()=>{
    const file=input.files[0];
    if(!file)return;
    const v=document.createElement('video');
    v.muted=true;v.playsInline=true;v.disablePictureInPicture=true;
    v.style.cssText='width:100vw;height:100vh;object-fit:contain';
    target.replaceChildren(v);
    const url=URL.createObjectURL(file);
    window.addEventListener('pagehide',()=>URL.revokeObjectURL(url),{once:true});
    const fail=()=>{
      ready=false;
      v.pause();
      target.textContent='Проверьте формат и длительность файла. Откройте плеер заново.';
      bus.postMessage({kind:'error',code:'file'});
    };
    v.onerror=fail;
    v.onloadedmetadata=()=>{
      if(!Number.isFinite(v.duration)||v.duration<2562)return fail();
      player={
        getCurrentTime:()=>v.currentTime,
        getPlayerState:()=>v.ended?0:v.paused?2:v.seeking||v.readyState<2?3:1,
        getVideoData:()=>({video_id:'local'}),
        getPlaybackRate:()=>v.playbackRate,
        setPlaybackRate:rate=>{v.playbackRate=rate},
        mute:()=>{v.muted=true},pauseVideo:()=>v.pause(),
        cueVideoById:({startSeconds})=>{v.pause();v.currentTime=startSeconds},
        loadVideoById:({startSeconds})=>{v.currentTime=startSeconds;v.play().catch(fail)}
      };
      ready=true;report();setInterval(report,250);
    };
    v.src=url;
  };
}
if(location.search==='?local') useFile();
else {
const script=document.createElement('script');
script.src='https://www.youtube.com/iframe_api';
script.onerror=()=>bus.postMessage({kind:'error',code:'network'});
document.head.append(script);
}
