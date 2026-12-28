function(options) {
  'use strict';
  if (location.protocol !== 'https:' || !['www.youtube.com','youtube.com'].includes(location.hostname) || !location.pathname.startsWith('/tv')) return {};
  if (window.__refliteControls) { window.__refliteControls.update(options); return window.__refliteState(); }
  let cfg=options, lastPlayer=null,lastVideo=null,lastId='',lastApply=0,lastChoice='',frameSample=null;
  let measured=0, sampleTimes=[], frameHandle=null, lastScan=0, guessed=0;
  let captionVideo=null,captionId="",captionApplied=false,captionDisable=false,captionRetry=0;
  const style=document.createElement('style');
  style.id='reflite-local-style';
  style.textContent='.reflite-hide{display:none!important}.reflite-compact{zoom:0.78!important}';
  (document.head||document.documentElement).appendChild(style);
  const shelfSel='ytlr-shelf-renderer,ytlr-rich-shelf-renderer,ytlr-grid-shelf-renderer';
  const cardSel='ytlr-video-renderer,ytlr-tile-renderer,ytlr-compact-video-renderer,ytlr-grid-video-renderer';
  const qualityRank={highres:4320,hd4320:4320,hd2880:2880,hd2160:2160,hd1440:1440,hd1080:1080,hd720:720,large:480,medium:360,small:240,tiny:144};
  function getPlayer(){
    for(const el of document.querySelectorAll('#movie_player,#player,.html5-video-player,ytlr-player'))if(typeof el.getAvailableQualityLevels==='function')return el;
    return null;
  }
  function activeVideo(){
    return Array.from(document.querySelectorAll('video')).find(v=>v.videoWidth>0 && v.getBoundingClientRect().width>100 && (location.hash.includes('watch') || v.getBoundingClientRect().width>=innerWidth*0.7)) || null;
  }
  function isAd(p){
    return Boolean(p && (p.classList.contains('ad-showing')||p.classList.contains('ad-interrupting')))||
      Boolean(document.querySelector('.html5-video-player.ad-showing,.html5-video-player.ad-interrupting'));
  }
  function applyQuality(p,v){
    if(!p||!cfg.quality||!v||isAd(p))return;
    let now=Date.now(),id='';
    try{id=(p.getVideoData&&p.getVideoData().video_id)||v.currentSrc||location.href;}catch(e){}
    if(id!==lastId||p!==lastPlayer){lastId=id;lastChoice='';lastApply=0;measured=0;sampleTimes=[];frameSample=null;}
    lastPlayer=p;
    if(now-lastApply<2500)return;
    try{
      const levels=p.getAvailableQualityLevels().filter(k=>qualityRank[k]&&qualityRank[k]<=2160);
      if(!levels.length)return;
      levels.sort((a,b)=>qualityRank[b]-qualityRank[a]);const best=levels[0];
      // Only reapply for a new video or if the available resolution has improved.
      if(best!==lastChoice){
        if(typeof p.setPlaybackQualityRange==='function')p.setPlaybackQualityRange(best,best);
        else if(typeof p.setPlaybackQuality==='function')p.setPlaybackQuality(best);
        else return;
        lastChoice=best;
      }
      lastApply=now;
      if(typeof p.getAvailableQualityData==='function'){
        const choices=p.getAvailableQualityData();
        if(Array.isArray(choices)){
          const current=p.getPlaybackQuality&&p.getPlaybackQuality();
          const f=choices.find(x=>x.quality===current && typeof x.fps==='number');
          guessed=f&&f.fps||0;
        }
      }
    }catch(e){}
  }
  function measure(v){
    if(v===lastVideo)return;
    lastVideo=v;frameSample=null;sampleTimes=[];measured=0;
    if(!v||typeof v.requestVideoFrameCallback!=='function')return;
    const cb=(_,m)=>{
      if(v!==lastVideo)return;
      if(frameSample){
        const d=m.mediaTime-frameSample.mediaTime, frames=m.presentedFrames-frameSample.presentedFrames;
        if(d>0&&d<0.3&&frames>0&&frames<=5){
          const per=d/frames;
          if(per>0.006&&per<0.065){sampleTimes.push(per);if(sampleTimes.length>45)sampleTimes.shift();}
          if(sampleTimes.length>=20){
            const sorted=sampleTimes.slice().sort((a,b)=>a-b);
            const raw=1/sorted[Math.floor(sorted.length/2)];
            const rates=[23.976,24,25,29.97,30,48,50,59.94,60,100,119.88,120];
            const closest=rates.reduce((a,b)=>Math.abs(a-raw)<Math.abs(b-raw)?a:b);
            if(Math.abs(closest-raw)<0.8)measured=closest;
          }
        }
      }
      frameSample=m; frameHandle=v.requestVideoFrameCallback(cb);
    };
    frameHandle=v.requestVideoFrameCallback(cb);
  }
  const headingSelector='ytlr-shelf-header-renderer,ytlr-shelf-header,[role="heading"],h1,h2,h3,.shelf-title,.shelf-header-title';
  function hideShelf(el){
    const h=el.querySelector(headingSelector);if(!h)return false;
    const s=(h.textContent||'').trim().toLowerCase().replace(/\s+/g,' ');
    return (cfg.news&&/^(breaking news|top news|news)(?:$|\s*[:·])/.test(s))||
      (cfg.shorts&&/^(shorts|youtube shorts|short videos)(?:$|\s*[:·])/.test(s))||
      (cfg.mixes&&/^(mixes|your mixes|youtube mixes|mix -)/.test(s))||
      (cfg.channels&&/^top channels you watch/.test(s));
  }
  function fullyWatched(el){
    const spans=el.querySelectorAll('[aria-label],[title],ytlr-thumbnail-overlay-resume-playback-renderer');
    for(const s of spans){
      const label=(s.getAttribute('aria-label')||s.getAttribute('title')||'').trim().toLowerCase();
      if(/^(watched|fully watched|100% watched)$/.test(label))return true;
      if(s.tagName==='YTLR-THUMBNAIL-OVERLAY-RESUME-PLAYBACK-RENDERER'){
        const progress=s.querySelector('[style*="width"]');
        if(progress&&/^100%$/.test(progress.style.width))return true;
      }
    }return false;
  }
  function scan(){
    if(Date.now()-lastScan<700)return;lastScan=Date.now();
    const playing=activeVideo();
    const home=!playing && !/\/watch|shorts\//.test(location.hash);
    for(const el of document.querySelectorAll(shelfSel)){
      // Never hide a shelf while it holds keyboard focus or while playing.
      const hidden=home&&hideShelf(el)&&!el.contains(document.activeElement);
      el.classList.toggle('reflite-hide',hidden);
      el.classList.toggle('reflite-compact',home&&cfg.compact&&!hidden);
    }
    for(const el of document.querySelectorAll(cardSel)){
      const hidden=home&&cfg.watched&&fullyWatched(el)&&!el.contains(document.activeElement);
      el.classList.toggle('reflite-hide',hidden);
    }
  }
  function skipAd(p,v){
    if(!cfg.ads||!isAd(p))return;
    const b=document.querySelector('.ytp-ad-skip-button-modern,.ytp-ad-skip-button,.ytp-skip-ad-button,[aria-label="Skip ad"],[aria-label="Skip ads"]');
    if(b&&b.getBoundingClientRect().width>0&&!b.disabled){b.click();return;}
    // Do not seek or alter speed: unknown or stitched ad states can be the actual video.
  }
  function applyCaptions(p,v){
    if(!p||!v||isAd(p))return;
    let id='';try{id=p.getVideoData?.().video_id||v.currentSrc||location.href;}catch(e){}
    if(v!==captionVideo||id!==captionId){captionVideo=v;captionId=id;captionApplied=false;captionRetry=0;}
    if(!cfg.captions&&!captionDisable)return;
    if(captionApplied&&!captionDisable)return;
    if(Date.now()-captionRetry<2200)return;captionRetry=Date.now();
    try{
      if(typeof p.getOption==='function'&&typeof p.setOption==='function'){
        if(captionDisable){p.setOption('captions','track',{});captionDisable=false;captionApplied=true;return;}
        if(typeof p.loadModule==='function')p.loadModule('captions');
        const current=p.getOption('captions','track');
        if(current&&(current.languageCode||current.language_code)){captionApplied=true;return;}
        const tracks=p.getOption('captions','tracklist');
        if(Array.isArray(tracks)&&tracks.length){
          const t=tracks.find(x=>/^en(?:-|$)/i.test(x.languageCode||''))||tracks[0];
          if(t&&t.languageCode){p.setOption('captions','track',{languageCode:t.languageCode,...(t.kind?{kind:t.kind}:{})});captionApplied=true;return;}
        }
      }
      const button=document.querySelector('.ytp-subtitles-button,[aria-label="Subtitles/closed captions"]');
      if(button&&button.hasAttribute('aria-pressed')){
        const on=button.getAttribute('aria-pressed')==='true';
        if(on!==cfg.captions)button.click();
        captionApplied=true;captionDisable=false;return;
      }
      const tracks=Array.from(v.textTracks||[]).filter(t=>t.kind==='captions'||t.kind==='subtitles');
      if(tracks.length){
        const wanted=tracks.find(t=>/^en(?:-|$)/i.test(t.language))||tracks[0];
        for(const t of tracks)t.mode=cfg.captions&&t===wanted?'showing':'disabled';
        captionApplied=true;captionDisable=false;
      }
    }catch(e){}
  }
  function tick(){
    try{const p=getPlayer(),v=activeVideo();measure(v);applyQuality(p,v);applyCaptions(p,v);skipAd(p,v);scan();}catch(e){}
  }
  window.__refliteState=()=>{
    const v=activeVideo(),p=getPlayer();
    return {video:!!v&&!isAd(p),fps:measured||guessed||0,quality:lastChoice,connected:true};
  };
  window.__refliteControls={update(o){if(cfg.quality!==o.quality){lastChoice='';lastApply=0;}if(cfg.captions!==o.captions){captionDisable=cfg.captions&&!o.captions;captionApplied=false;captionRetry=0;}cfg=o;tick();}};
  setInterval(tick,750);tick();return window.__refliteState();
}
