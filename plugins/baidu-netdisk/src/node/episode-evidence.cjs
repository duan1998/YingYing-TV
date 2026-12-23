'use strict';
const APP_ID = '';
const CHANNEL = '';
// Each column describes a quarter second. Only normalized features are kept
// between comparisons. The worker never returns a video, audio or a fingerprint.
const {decoder,run,fail}=require('./subtitle-ocr.cjs');
const {fullPlaylist,media}=require('./subtitle-source.cjs');
const {normal}=require('./season-cuts.cjs');
const T=4, N=512, hop=2000, band=24, width=32,height=18;
const hann=new Float32Array(N), rev=new Uint16Array(N),cos=new Float32Array(N),sin=new Float32Array(N);
const bins=new Int16Array(N/2);
for(let i=0;i<N;i++){
  const a=Math.PI*2*i/N;
  cos[i]=Math.cos(a);sin[i]=Math.sin(a);hann[i]=0.5-0.5*Math.cos(a);
  for(let j=0;j<9;j++)rev[i]|=((i>>j)&1)<<(8-j);
  if(i<N/2)bins[i]=Math.floor(Math.log(i/5)*band/Math.log(248/5));
}
function spectrum(pcm,offset,r,im,power){
  for(let i=0;i<N;i++){r[rev[i]]=pcm[offset+i]*hann[i];im[i]=0;}
  for(let span=1;span<N;span*=2){
    const step=N/(span*2);
    for(let i=0;i<N;i+=2*span){
      for(let k=i,w=0;k<i+span;k++,w+=step){
        const j=k+span, x=cos[w]*r[j]+sin[w]*im[j], y=cos[w]*im[j]-sin[w]*r[j];
        r[j]=r[k]-x;im[j]=im[k]-y;r[k]+=x;im[k]+=y;
      }
    }
  }
  for(let i=5;i<248;i++)power[bins[i]]+=r[i]*r[i]+im[i]*im[i];
}
function normalize(a){
  let p=0;for(let i=0;i<a.length;i++)p+=a[i]*a[i];
  if(p<1e-9)return null;
  const amp=1/Math.sqrt(p);
  for(let i=0;i<a.length;i++)a[i]*=amp;
  return a;
}
function audioColumns(bytes,phase=0) {
  const pcm=new Int16Array(bytes.buffer,bytes.byteOffset,Math.floor(bytes.length/2));
  const columns=[],r=new Float32Array(N),im=new Float32Array(N);
  for(let start=phase;start+hop<=pcm.length;start+=hop){
    let total=0;
    const powers=new Float64Array(band);
    for(let j=0;j<=1455;j+=485)spectrum(pcm,start+j,r,im,powers);
    for(let j=0;j<band;j++)total+=powers[j];
    if(total<8e8){columns.push(null);continue;}
    // Neighbor differences discard the recording level and broad spectral tilt.
    const v=new Float32Array(band-1);
    for(let j=0;j<band;j++)powers[j]=Math.log(powers[j]+total*0.00004);
    for(let j=0;j<v.length;j++)v[j]=powers[j+1]-powers[j];
    columns.push(normalize(v));
  }
  return columns;
}
function visualColumns(bytes){
  const cols=[],size=width*height;
  for(let offset=0;offset+size<=bytes.length;offset+=size){
    let dark=0,bright=0,mean=0,edges=0;
    const v=new Float32Array(26*14);
    for(let y=2,i=0;y<16;y++)for(let x=3;x<29;x++,i++){
      const p=offset+y*width+x, b=bytes[p];
      if(b<36)dark++;
      if(b>65)bright++;
      if(Math.abs(bytes[p-1]-b)>24)edges++;
      mean+=b; v[i]=b;
    }
    mean/=v.length;
    let energy=0;
    for(let k=0;k<v.length;k++){v[k]-=mean;energy+=v[k]*v[k];}
    // Black bars, flat fades and silence cannot prove a match.
    cols.push({v:energy>100*v.length?normalize(v):null,
      card:dark>v.length*.72&&bright>=3&&edges>=6,blank:mean<17&&bright<2});
  }
  return cols;
}
async function decodePlanes(ts,sec,deadline){
  const ff=decoder(),args=['-hide_banner','-loglevel','error','-nostdin','-protocol_whitelist','pipe',
    '-max_alloc','67108864','-threads','2','-fflags','+genpts','-dts_delta_threshold','0.8',
    '-f','mpegts','-i','pipe:0','-t',String(Math.min(362,sec+2.5))];
  const pass=(opts,limit)=>run(ff,[...args,...opts,'pipe:1'],ts,Math.min(17000,deadline-Date.now()),limit,'decode_failed');
  const [audio,pics]=await Promise.all([
    pass(['-map','0:a:0','-vn','-sn','-dn','-ac','1','-ar','8000','-f','s16le'],6100000),
    pass(['-map','0:v:0','-an','-sn','-dn','-filter_threads','1','-vf','fps=2,scale=32:18:flags=area,format=gray','-threads','1','-f','rawvideo'],440000)
  ]);
  const sa=audio.length/16000,sv=pics.length/(2*width*height);
  if(sa<=0||sv<=0||Math.abs(sa-sec)>1.15||Math.abs(sv-sec)>1.15||Math.abs(sa-sv)>1.15)fail('timeline_mismatch');
  return {audio,pics};
}
function columns({audio,pics}){
  // A second phase covers edits landing halfway between two 250 ms windows.
  // It is used only to refine weak alignments. The PCM does not leave this call.
  return {sound:audioColumns(audio),phase:audioColumns(audio,hop/2),pics:visualColumns(pics)};
}
async function decode(ts,sec,deadline){
  return columns(await decodePlanes(ts,sec,deadline));
}
async function decodeWindow(chunks,segs,deadline,extract=decode){
  const groups=[];
  let elapsed=0;
  for(let i=0;i<segs.length;i++){
    if(!i||segs[i].reset)groups.push({pack:[],offset:elapsed,sec:0});
    const g=groups[groups.length-1];
    g.pack.push(chunks[i]);g.sec+=segs[i].len;
    elapsed+=segs[i].len;
  }
  if(groups.length===1||extract!==decode)return extract(Buffer.concat(chunks),elapsed,deadline);
  // A discontinuity can reset the encoder's PTS without removing any of
  // the movie. Decode each continuous region on its own clock. Reassemble
  // samples on the EXTINF timeline, never by adding rounded frame counts.
  const frame=width*height;
  const audio=Buffer.alloc(2*Math.round(elapsed*8000)),pics=Buffer.alloc(frame*Math.round(elapsed*2));
  for(const g of groups){
    if(deadline-Date.now()<1300)fail('time_budget');
    const result=await decodePlanes(Buffer.concat(g.pack),g.sec,deadline);
    if(Math.abs(result.audio.length/16000-g.sec)>.55||Math.abs(result.pics.length/(frame*2)-g.sec)>.75)
      fail('timeline_mismatch');
    const a=2*Math.round(g.offset*8000),b=frame*Math.round(g.offset*2);
    result.audio.copy(audio,a,0,Math.min(result.audio.length,2*Math.round((g.offset+g.sec)*8000)-a));
    result.pics.copy(pics,b,0,Math.min(result.pics.length,frame*Math.round((g.offset+g.sec)*2)-b));
  }
  return columns({audio,pics});
}
const dot=(a,b)=>{
  if(!a||!b)return 0;
  let n=0;
  for(let k=0;k<a.length;k++)n+=a[k]*b[k];
  return n;
};
// A theme can start under a cold open or carry on through a teaser. A single
// matching studio card on the far side of a scene must not bridge that scene.
// Keep a continuous run of visual support, allowing brief fades and cuts.
function coherent(points,min,rolling){
  const groups=[];
  for(let i=0;i<points.length;){
    let j=i;
    while(j+1<points.length&&points[j+1]-points[j]<=2*T+1)j++;
    const next=j+1;
    const neighbors=rolling?2:3;
    while(i+neighbors<=j && points[i+neighbors]-points[i]>=2*T)i++;
    while(i+neighbors<=j && points[j]-points[j-neighbors]>=2*T)j--;
    const span=points[j]-points[i]+1;
    if(span>=min && j-i+1>=span*(rolling ? .36 : .5))groups.push([points[i],points[j],span]);
    i=next;
  }
  groups.sort((a,b)=>b[2]-a[2]);
  if(groups[1]&&groups[1][2]>=groups[0][2]*.78)return null;
  return groups[0];
}
function match(a,b,outro,metrics){
  const base=aligned(a,b,outro,metrics);
  if(!b.phase||(base&&base.audio>=90&&base.image>=78))return base;
  const alternative={};
  const shifted=aligned(a,{...b,at:b.at+.5/T,sound:b.phase},outro,alternative);
  if(shifted&&(!base||shifted.strength>base.strength||shifted.strength>=.94*base.strength&&shifted.audio>base.audio+8)){
    if(metrics)Object.assign(metrics,alternative);
    return shifted;
  }
  return base;
}
function aligned(a,b,outro,metrics){
  // First align sounds. A cold open / recap can move the same song by minutes.
  // Avoid jumping to an unrelated use of the theme or a reused silent bumper.
  const x=a.sound,y=b.sound, offsets=[];
  const floor=outro?18:12;
  const min=floor*T;
  for(let off=min-x.length;off<=y.length-min;off++){
    const first=Math.max(0,-off),limit=Math.min(x.length,y.length-off);
    let points=0,best=0;
    for(let i=first;i<limit;i+=2){
      const value=dot(x[i],y[i+off]);
      points=Math.max(0,points+(value>.81 ? 1 : value>.67 ? .32 : -.61));
      if(points>best)best=points;
    }
    if(best>=min*.19)offsets.push({off,best});
  }
  offsets.sort((p,q)=>q.best-p.best);
  if(metrics)metrics.peak=Math.round(offsets[0]?.best||0);
  const hits=[];
  for(const {off} of offsets.slice(0,7)){
    const first=Math.max(0,-off),limit=Math.min(x.length,y.length-off);
    const score=new Float32Array(limit);
    for(let i=first;i<limit;i++)score[i]=dot(x[i],y[i+off]);
    let begin=-1,end=-1;
    const flush=()=>{
      if(begin<0||end+1-begin<min)return;
      const n=end+1-begin, secs=n/T;
      if(secs>(outro?227:185))return;
      let strong=0,total=0,visual=0,card=0,moving=0,soundChange=0;
      let leftChanges=0,rightChanges=0;
      const sceneProof=[],creditProof=[];
      for(let p=begin;p<=end;p++){
        total+=score[p];if(score[p]>.79)strong++;
        if(p>=begin+T&&x[p]&&x[p-T]&&dot(x[p],x[p-T])<.75)soundChange++;
        const left=a.pics[p>>1], right=b.pics[(p+off)>>1];
        // Permit a single sampling interval of video jitter across encoders.
        const similarity=Math.max(...[-1,0,1].map(z=>dot(left?.v,b.pics[((p+off)>>1)+z]?.v)));
        if(similarity>.83){
          visual++;sceneProof.push(p);
        }
        if(left?.card&&right?.card){
          card++;creditProof.push(p);
          if(p>=begin+T){
            const before=a.pics[(p-T)>>1],other=b.pics[(p+off-T)>>1];
            if(before?.card&&before.v&&left.v&&dot(before.v,left.v)<.86)leftChanges++;
            if(other?.card&&other.v&&right.v&&dot(other.v,right.v)<.86)rightChanges++;
          }
        }
        if(p>=begin+T&&left?.v&&a.pics[(p-T)>>1]?.v&&dot(left.v,a.pics[(p-T)>>1].v)<.82)moving++;
      }
      const exact=strong/n,avg=total/n,images=visual/n,cards=card/n;
      if(metrics&&secs>(metrics.length||0))Object.assign(metrics,{length:secs,at:Math.round(a.at+begin/T),
        sound:Math.round(exact*100),image:Math.round(images*100),cards:Math.round(cards*100),
        movement:Math.round(moving*100/n),change:Math.round(soundChange*100/n)});
      if(exact<.54||avg<.69||soundChange/n<.12)return;
      const identical=images>=.50&&moving/n>=.055;
      // A recurring music bed under changing scenes is never an intro by itself.
      const rolling=outro&&cards>=.39&&exact>=.67&&secs>=22&&
        Math.min(leftChanges,rightChanges)>=card*.065;
      if(!identical&&!rolling)return;
      // Only skip the common sequence; music can begin under the last scene
      // or continue into new material. Trim isolated notes at either edge.
      const stable=coherent(identical?sceneProof:creditProof,min,!identical);
      if(!stable)return;
      let [lo,hi]=stable;
      while(lo<hi&&(score[lo]<.78||score[lo+1]<.66))lo++;
      while(hi>lo&&(score[hi]<.78||score[hi-1]<.66))hi--;
      if(hi+1-lo<min)return;
      const start=lo/T,stop=(hi+1)/T;
      const atA=a.at+start,atB=b.at+start+off/T;
      if(!outro&&(atA>245||atB>245))return;
      // An interrupted scan boundary is not evidence of an opening or ending.
      if(!outro&&(end+1>=x.length-3||end+1+off>=y.length-3))return;
      if(outro&&(begin<2||begin+off<2))return;
      if(outro&&((a.clippedEnd&&end+1>=x.length-3)||(b.clippedEnd&&end+1+off>=y.length-3)))return;
      const pair=(at,t)=>[Math.max(0,Math.round((at+start+t)*1000)),Math.round((at+stop+t)*1000)];
      hits.push({a:pair(a.at,0),b:pair(b.at,off/T),strength:(hi-lo+1)/T*(avg+.5*images+.25*cards),
        audio:Math.round(exact*100),image:Math.round(images*100),cards:Math.round(cards*100)});
    };
    for(let p=first;p<limit;p++){
      if(score[p]>.74){
        if(begin<0)begin=p;
        end=p;
      }else if(begin>=0&&p-end>=7){flush();begin=end=-1;}
    }
    flush();
  }
  return hits.sort((u,v)=>v.strength-u.strength)[0]||null;
}
const round=sec=>Math.round(sec*1000);
function slices(list){
  const last=list[list.length-1],seconds=last.at+last.len;
  if(seconds<600||seconds>14400)fail('duration_outside_series');
  const span=Math.min(245,seconds*.31);
  return {ms:round(seconds),head:list.filter(s=>s.at<span),tail:list.filter(s=>s.at+s.len>seconds-span)};
}
// For a high-bitrate preview keep the original byte ceiling. Shorten the
// beginning of the tail at a whole segment, never squeeze it onto another
// clock. A match touching that boundary will still be rejected by aligned().
function tailStart(parts,used,budget){
  if(!used)return 0;
  const head=parts.head.reduce((s,x)=>s+x.len,0),end=parts.ms/1000;
  const rate=used/head;
  if((end-parts.tail[0].at)*rate<=budget*.97)return 0;
  const earliest=end-Math.max(40,budget*.94/rate);
  const index=parts.tail.findIndex(x=>x.at>=earliest);
  return index<0?0:index;
}
async function decodeEdge(pack,group,deadline,extract,terminal){
  try{return {feature:await decodeWindow(pack,group,deadline,extract)};}
  catch(e){
    // Only an isolated VOD end fragment may be omitted. No resetting or
    // interpolating timestamps, no skipping through an unknown middle.
    const last=group[group.length-1];
    if(!terminal||e.publicCode!=='timeline_mismatch'||group.length<2||last.len>12||
      deadline-Date.now()<2200)throw e;
    const feature=await decodeWindow(pack.slice(0,-1),group.slice(0,-1),deadline,extract);
    return {feature,clippedMs:round(last.len)};
  }
}
// Hold only decoded features across a request boundary. A stalled segment in one
// lane must not hold back the other lanes. The pool is capped by the HTTP agent.
async function fetchBlock(group,fetchPiece,remaining,deadline,account,recovery=null){
  const pack=new Array(group.length);
  const limitLanes=[1,2,3].includes(recovery?.lanes)?recovery.lanes:4;
  let next=0,problem=null,reserved=0;
  async function lane(){
    while(next<group.length&&!problem){
      if(deadline-Date.now()<3700){problem={publicCode:'time_budget'};break;}
      const pos=next++,i=recovery?.tail?group.length-1-pos:pos;
      const limit=Math.min(7*1024*1024,Math.floor((remaining-reserved)/Math.max(1,Math.min(group.length-pos,limitLanes))));
      if(limit<1){problem={publicCode:'media_limit'};break;}
      reserved+=limit;
      try{
        const bytes=await fetchPiece(group[i].url,limit);
        if(!bytes.length||bytes.length>limit)fail('media_limit');
        pack[i]=bytes;remaining-=bytes.length;account(bytes.length);
      }catch(e){problem=problem||e;}
      finally{reserved-=limit;}
    }
  }
  await Promise.all(Array.from({length:Math.min(limitLanes,group.length)},lane));
  if(problem){
    // Keep only an uninterrupted run from the requested edge. Segments
    // beyond a hole cannot be placed on this clock. Bytes never reach an RPC.
    if(recovery&&['time_budget','network_error','preview_timeout','http_502','http_503','http_504'].includes(problem.publicCode)){
      let n=0;
      while(n<pack.length&&pack[recovery.tail?pack.length-1-n:n])n++;
      if(n>0&&n<pack.length){
        recovery.offset=recovery.tail?pack.length-n:0;
        recovery.data=pack.slice(recovery.offset,recovery.offset+n);
      }
    }
    throw problem;
  }
  return pack;
}
function joinFeatures(segs,blocks){
  if(blocks.length===1)return blocks[0].feature;
  const result={sound:[],phase:[],pics:[]};
  let next=0;
  for(const {index,count,feature} of blocks){
    if(index!==next||!feature.sound||!feature.phase||!feature.pics)fail('timeline_mismatch');
    next+=count;
    for(const field of ['sound','phase','pics']){
      const scale=field==='pics'?2:T;
      const a=Math.round((segs[index].at-segs[0].at)*scale);
      if(Math.abs(result[field].length-a)>Math.ceil(scale*1.15)+1)fail('timeline_mismatch');
      result[field].length=a;
      for(const value of feature[field])result[field].push(value);
    }
  }
  if(next!==segs.length)fail('timeline_mismatch');
  return result;
}
function assembleEdge(segs,blocks){
  const seq=blocks.slice().sort((a,b)=>a.index-b.index),lo=seq[0].index,last=seq[seq.length-1];
  const kept=segs.slice(lo,last.index+last.count);
  const normalized=seq.map(b=>({...b,index:b.index-lo}));
  const output={at:kept[0].at,...joinFeatures(kept,normalized)};
  if(last.clippedMs)output.clippedEnd=true;
  return output;
}
// Reference times are only a read optimization. Stop fetching pieces after
// two independent audio + picture matches agree well inside the sampled
// window. The regular per-episode comparison still decides what to publish.
function sufficient(view,refs,tail){
  if(!Array.isArray(refs)||refs.length<2||!view.sound)return false;
  const proofs=[];
  for(const ref of refs){
    const found=match(view,ref,tail);
    if(!found||found.audio<70||(found.image<70&&!(tail&&found.cards>=68)))continue;
    const [from,to]=found.a;
    if(tail?from-view.at*1000<10000:(view.at+view.sound.length/T)*1000-to<10000)continue;
    if(proofs.some(([a,b])=>Math.abs(a-from)<=1500&&Math.abs(b-to)<=1500))return true;
    proofs.push(found.a);
  }
  return false;
}
async function sample(item,headers,deadline,transport=media,extract=decode,detail={},resume={},anchors={},guide=null){
  const adaptive=headers?.episode===true&&transport===media;
  const fetchPiece=async(url,limit)=>{
    for(let attempt=0;;attempt++){
      // Reserve time to turn a partial contiguous run into reusable features.
      const reserve=adaptive?5200:0;
      if(deadline-Date.now()<1500+reserve)fail('time_budget');
      const started=Date.now();
      try{
        const bytes=await transport(url,headers,deadline-reserve,limit);
        if(adaptive&&detail.stage!=='playlist'){
          const ms=Date.now()-started;
          if(ms>15000)resume.lanes=1;
          else if(ms>5500)resume.lanes=Math.min(2,resume.lanes||2);
          else if(ms<2200)resume.lanes=Math.min(4,(resume.lanes||2)+1);
        }
        return bytes;
      }
      catch(err){
        if(adaptive&&err.publicCode==='preview_timeout'){
          resume.lanes=1;
          if(deadline-Date.now()<reserve+5000)fail('time_budget');
        }
        if(attempt||!['preview_timeout','network_error','http_502','http_503','http_504'].includes(err.publicCode))throw err;
        if(deadline-Date.now()<5500)fail('time_budget');
        detail.retries=(detail.retries||0)+1;
      }
    }
  };
  const query=new URLSearchParams({path:item.path,type:'M3U8_AUTO_480',channel:CHANNEL,web:'1',app_id:APP_ID,clienttype:'0'});
  detail.stage='playlist';
  const raw=await fetchPiece('https://pan.baidu.com/api/streaming?'+query,4*1024*1024);
  const list=fullPlaylist(raw);
  const parts=slices(list),report={ms:parts.ms,bytes:0};
  detail.ms=parts.ms;detail.count=list.length;detail.resets=list.filter(s=>s.reset).length;
  // A transcode still in progress would put "credits" in the middle of the
  // actual episode. Never publish from an incomplete/rolling manifest.
  if(!/(?:^|\n)#EXT-X-ENDLIST\s*$/.test(raw.toString('utf8')))fail('incomplete_playlist');
  if(guide?.focus){
    if(!['intro','credits'].includes(guide.focus)||guide.mask||guide.only)fail('invalid_focus');
    detail.focus=guide.focus;
  }else if(guide&&normal(parts.ms,guide.typical)){
    report.derivedMask=guide.mask;
    detail.derivedMask=guide.mask;
    if(guide.only||guide.mask===3){detail.stage='duration';return report;}
  }else if(guide?.only)fail('duration_outlier');
  const clock=list.map(s=>[s.len,!!s.reset].join(':')).join(',');
  if(resume.clock!==clock){
    for(const k of Object.keys(resume))delete resume[k];
    resume.clock=clock;resume.used=0;resume.saved={head:[],tail:[]};resume.misses={};
  }
  let budget=68*1024*1024-resume.used;
  for(const role of ['head','tail']){
    if(guide?.focus&&(role==='head'?'intro':'credits')!==guide.focus)continue;
    if((report.derivedMask||0)&(role==='head'?1:2))continue;
    if(resume[role]){report[role]=resume[role];detail[role+'Reused']=true;continue;}
    if(resume.misses[role])continue;
    if(role==='tail'&&resume.tailStart===undefined)
      resume.tailStart=tailStart({...parts,head:parts.head.slice(0,resume.headCount)},resume.used,budget);
    const segs=role==='tail'?parts.tail.slice(resume.tailStart):parts.head;
    if(role==='tail'&&resume.tailStart)detail.tailOffsetMs=round(segs[0].at);
    const blocks=resume.saved[role];
    const done=blocks.reduce((s,b)=>s+b.count,0);
    detail.stage=role;detail.completed=done;detail.total=segs.length;
    if(done)detail.reusedSegments=done;
    if(segs.length>128)fail('segment_limit');
    try{
      const blockMax=adaptive&&(resume.lanes||2)<=2?6:12;
      const step=extract===decode?Math.ceil(segs.length/Math.ceil(segs.length/blockMax)):segs.length;
      const fromEnd=role==='tail';
      for(let index=done;index<segs.length;index+=step){
        if(deadline-Date.now()<4200)fail('time_budget');
        detail.stage=role;
        const count=Math.min(step,segs.length-index);
        const i=fromEnd?segs.length-index-count:index;
        const group=segs.slice(i,i+count);
        let pack;
        const recovery={tail:fromEnd,lanes:adaptive?(resume.lanes||2):4};
        try{
          pack=await fetchBlock(group,fetchPiece,budget,deadline,n=>{
            budget-=n;report.bytes+=n;detail.bytes=report.bytes;detail.completed++;
          },recovery);
        }catch(interrupted){
          if(recovery.data&&deadline-Date.now()>=1600){
            const at=i+recovery.offset,cut=segs.slice(at,at+recovery.data.length);
            try{
              const feature=await decodeWindow(recovery.data,cut,deadline,extract);
              // A retry may reuse verified feature columns only, never
              // transport bytes or incomplete decoder output.
              if(feature.sound&&feature.phase&&feature.pics){
                blocks.push({index:at,count:cut.length,feature});
                resume.used+=recovery.data.reduce((s,b)=>s+b.length,0);
                detail.carriedSegments=cut.length;
              }
            }catch{/* An unreadable prefix or suffix gets fetched afresh. */}
          }
          throw interrupted;
        }
        detail.stage='decode_'+role;
        const {feature,clippedMs}=await decodeEdge(pack,group,deadline,extract,
          role==='tail'&&i+group.length===segs.length);
        if(clippedMs)detail.clippedMs=clippedMs;
        blocks.push({index:i,count:group.length,feature,clippedMs});
        resume.used+=pack.reduce((s,b)=>s+b.length,0);
        if(anchors[role]?.length>=2&&segs.length-index-count>=2){
          const view=assembleEdge(segs,blocks);
          if(view.sound?.length>=T*75&&sufficient(view,anchors[role],fromEnd)){
            detail[role+'SavedSegments']=segs.length-index-count;
            break;
          }
        }
      }
      if(role==='head')resume.headCount=blocks.reduce((s,b)=>s+b.count,0);
      report[role]=resume[role]=assembleEdge(segs,blocks);
      resume.saved[role]=[];
    }catch(error){
      // A bad credit track never authorizes a credit skip, but cannot
      // invalidate a verified opening on the same complete VOD timeline.
      if(guide?.focus)throw error;
      if(!['timeline_mismatch','decode_failed'].includes(error.publicCode)&&
        !((report.derivedMask||role==='tail'&&report.head)&&error.publicCode==='media_limit'))throw error;
      resume.misses[role]=error.publicCode;resume.saved[role]=[];
    }
  }
  if(!report.derivedMask&&!report.head&&!report.tail)fail('timeline_mismatch');
  if(Object.keys(resume.misses).length)report.unavailable={...resume.misses};
  detail.stage='complete';
  return report;
}
module.exports={decode,decodeWindow,fetchBlock,joinFeatures,assembleEdge,sufficient,audioColumns,visualColumns,T,match,slices,sample};
