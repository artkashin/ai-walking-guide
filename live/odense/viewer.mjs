// The shared tab contains only the official player, never the scoring dashboard.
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
const script=document.createElement('script');
script.src='https://www.youtube.com/iframe_api';
script.onerror=()=>bus.postMessage({kind:'error',code:'network'});
document.head.append(script);
