'use strict';
const {createHash}=require('node:crypto');
const {validFolder,safeVideo,validID}=require('./subtitle-source.cjs');
const {sample,match}=require('./episode-evidence.cjs');
const seasonCuts=require('./season-cuts.cjs');
const folder='YYTV-首尾';
const keyFor=f=>createHash('sha256').update('yycut1/'+f.fs_id+'/'+String(f.size),'utf8').digest('hex').slice(0,24);
const markerName=(key,mask)=>'v1-'+key+'-'+mask+'.json';
const known=new Map();
const lifespan=12*60*1000;
// All callers share three read slots. Preserve the directory order for
// comparisons and writes even if previews finish in a different order.
const readers={used:0,queue:[]};
async function readSlot(task){
  if(readers.used<3)readers.used++;
  else await new Promise(resolve=>readers.queue.push(resolve));
  try{return await task();}
  finally{
    const next=readers.queue.shift();
    if(next)next();else readers.used--;
  }
}
function remember(key,data){
  known.delete(key);
  known.set(key,{...data,expiry:Date.now()+lifespan});
  while(known.size>18)known.delete(known.keys().next().value);
}
function sequence(filename){
  const n=filename.normalize('NFKC').replace(/\.[a-z0-9]{2,5}$/i,'').toLowerCase().trim();
  if(/预告|特辑|花絮|番外|先导|彩蛋|trailer|sample|behind.the.scenes|(?:^|[_. -])(nc[oe]p|nc[oe]d|sp|ova|oad)(?:[_. -]|\d|$)/i.test(n))return null;
  const full=n.match(/^(.*?)s(\d{1,3})[._\s-]*e(?:p)?[._\s-]*(\d{1,5})(?!\d)/i);
  const simple=!full&&(n.match(/^(.*?)(?:第\s*(\d{1,5})\s*[集话回]|(?:^|[._\s-])e(?:p)?[._\s-]*(\d{1,5})(?!\d))/i)||
    n.match(/^()(\d{1,4})$/)||n.match(/^(.+?)[\s_.-]+(\d{1,3})$/));
  if(!full&&!simple)return null;
  const m=full||simple,season=full?Number(m[2]):1,number=full?Number(m[3]):Number(m[2]||m[3]);
  if(!number||!season||number>9999||(!full&&number>=1900&&number<=2100))return null;
  return {group:m[1].replace(/[._\s-]/g,'')+'#'+season,season,number};
}
function input(p,auto=false){
  const {dir,fs_ids:ids}=p||{};
  if(!validFolder(dir)||dir.split('/').includes(folder)||!Array.isArray(ids)||!ids.length||
      ids.length>(auto?200:8)||new Set(ids).size!==ids.length||!ids.every(validID)||
      (p.publish!==undefined&&typeof p.publish!=='boolean')||
      (p.neighbors!==undefined&&typeof p.neighbors!=='boolean')||
      (p.publish&&!validID(p.expected_uk)))throw Error('只接受莹莹卫视作品目录及精确视频 ID，新增时间点需核对当前网盘账号。');
  const ahead=p.preload_fs_ids;
  const refs=p.season_from;
  if(p.expect_preview!==undefined&&(auto||p.readback||!p.publish||typeof p.expect_preview!=='string'||
     !/^[a-f0-9]{64}$/.test(p.expect_preview)))throw Error('只允许在回填时核对上一次完整预览。');
  if(p.focus!==undefined&&(auto||p.neighbors||refs!==undefined||!['intro','credits'].includes(p.focus)))
    throw Error('单端复核只接受指定集，不能同时使用三集推算或自动邻集。');
  if((refs===undefined&&(p.season_mask!==undefined||p.season_only!==undefined))||
    (refs!==undefined&&(auto||p.neighbors||!Array.isArray(refs)||refs.length!==3||
      !refs.every(validID)||new Set(refs).size!==3||refs.some(x=>ids.includes(x)||Array.isArray(ahead)&&ahead.includes(x))||
      (p.season_mask!==undefined&&![1,2,3].includes(p.season_mask))||
      (p.season_only!==undefined&&typeof p.season_only!=='boolean'))))throw Error('三集复用只接受同季的三个独立参考文件。');
  if(ahead!==undefined&&(auto||!p.publish||p.neighbors||!Array.isArray(ahead)||!ahead.length||
      ahead.length>3||ids.length+ahead.length>8||!ahead.every(validID)||
      new Set(ids.concat(ahead)).size!==ids.length+ahead.length))throw Error('预读仅限同季下一批不重复的视频。');
}
function plan(p,files,auto=false){
  input(p,auto);
  const chosen=p.fs_ids.map(id=>files.find(f=>f.fs_id===id));
  if(!chosen.every(f=>safeVideo(f,p.dir)))throw Error('视频不在指定目录，未取样。');
  const byId=new Map();
  for(const file of files)if(safeVideo(file,p.dir)){
    const seq=sequence(file.filename);
    if(seq)byId.set(file.fs_id,{file,...seq,key:keyFor(file)});
  }
  const rows=chosen.map(f=>byId.get(f.fs_id)).filter(Boolean);
  if(auto||p.neighbors){
    for(const target of rows.slice()){
      if(rows.length>=8)break;
      const same=rows.filter(v=>v.group===target.group);
      const used=new Set(same.map(v=>v.number));
      if(used.size>=3)continue;
      const options=[...byId.values()].filter(v=>v.group===target.group&&!used.has(v.number))
        .sort((a,b)=>Math.abs(a.number-target.number)-Math.abs(b.number-target.number));
      for(const v of options){
        if(used.has(v.number))continue;
        used.add(v.number);rows.push(v);
        if(used.size>=3||rows.length>=8)break;
      }
    }
  }
  return {rows:rows.slice(0,8),rest:rows.slice(8).map(r=>r.file.fs_id),
    excluded:chosen.filter(f=>!byId.has(f.fs_id)).map(f=>f.fs_id)};
}
function choose(candidates,role,ms){
  if(!candidates.length)return null;
  const groups=candidates.map(a=>{
    const near=candidates.filter(b=>Math.abs(a.span[0]-b.span[0])<=2800&&Math.abs(a.span[1]-b.span[1])<=2800);
    const count=new Set(near.map(c=>c.episode)).size;
    return {near,count,best:near.reduce((i,j)=>i.strength>j.strength?i:j)};
  }).sort((a,b)=>b.count-a.count||b.best.strength-a.best.strength);
  const {near,count,best}=groups[0];
  // Ambiguous equally strong intervals can be flashbacks. Leave them alone.
  if(groups.some(g=>g.count===count&&g.best.strength>=best.strength*.78&&!near.includes(g.best)))return null;
  if(count===1&&(best.audio<68||(best.image<68&&!(role==='credits'&&best.cards>=65))))return null;
  let from=Math.max(...near.map(a=>a.span[0])),to=Math.min(ms,...near.map(a=>a.span[1]));
  // Always stop just inside the verified region. In particular keep trailers,
  // alternate endings and post-credit material reachable.
  if(from<=900)from=0;
  if(to<ms-750)to-=500;
  if(from<0||to-from<(role==='intro'?11000:17000)||to-from>(role==='intro'?185000:227000)||
      (role==='intro'?(from>245000||to>320000||to>ms*.4):(from<ms-320000||from<ms*.6)))return null;
  return {span:[from,to],support:count,audio:best.audio,image:best.image,cards:best.cards};
}
function compare(rows,diagnostics=[]){
  const marks=new Map(rows.map(r=>[r,{intro:[],credits:[]}]));
  for(let i=0;i<rows.length;i++){
    const a=rows[i];
    for(let j=i+1;j<rows.length;j++){
      const b=rows[j];
      if(!a.features||!b.features||a.group!==b.group||a.number===b.number)continue;
      const pair={season:a.season,episodes:[a.number,b.number]};
      for(const role of ['intro','credits']){
        const tail=role==='credits',side=tail?'tail':'head';
        if(!a.features[side]||!b.features[side])continue;
        const metrics={};
        const hit=match(a.features[side],b.features[side],tail,metrics);
        pair[role]=metrics;
        if(!hit)continue;
        marks.get(a)[role].push({...hit,span:hit.a,episode:b.number});
        marks.get(b)[role].push({...hit,span:hit.b,episode:a.number});
      }
      if(diagnostics.length<10)diagnostics.push(pair);
    }
  }
  for(const [r,m] of marks){
    if(!r.features)continue;
    const doc={v:1,key:r.key,durationMs:r.features.ms},evidence={};
    for(const role of ['intro','credits']){
      const proof=choose(m[role],role,r.features.ms);
      if(!proof)continue;
      doc[role]=proof.span;evidence[role]=proof;
    }
    if(doc.intro||doc.credits){r.marker=doc;r.evidence=evidence;}
  }
}
function eligibleFiles(rows,dir,latest){
  return rows.filter(r=>latest.some(f=>safeVideo(f,dir)&&r.file.fs_id===f.fs_id&&r.file.size===f.size&&
    r.file.path===f.path&&r.file.mtime===f.mtime));
}
function remaining(doc,listing){
  const has=(bit)=>[1,2,3].some(mask=>(mask&bit)&&listing.some(v=>v.filename===markerName(doc.key,mask)));
  const data={v:1,key:doc.key,durationMs:doc.durationMs};
  let mask=0;
  if(doc.intro&&!has(1)){data.intro=doc.intro;mask|=1;}
  if(doc.credits&&!has(2)){data.credits=doc.credits;mask|=2;}
  return mask?{filename:markerName(doc.key,mask),bytes:Buffer.from(JSON.stringify(data),'utf8')}:null;
}
async function scan(p,io,deadline,auto=false){
  input(p,auto);
  if(!io.owner||p.publish&&String(io.owner)!==p.expected_uk)throw Error('当前网盘账号与预期不符，未执行。');
  const files=await io.list(p.dir);
  const {rows,rest,excluded}=plan(p,files,auto);
  const ahead=p.preload_fs_ids?plan({dir:p.dir,fs_ids:p.preload_fs_ids},files).rows:[];
  if(p.season_from&&excluded.length)throw Error('复用对象必须是能识别集号的正片。');
  const model=seasonCuts.get(p,io.owner,rows.concat(ahead),files,eligibleFiles);
  const guide=model?{mask:model.mask,typical:model.pattern.typical,only:!!p.season_only}:
    p.focus?{focus:p.focus}:null;
  if(ahead.length!==(p.preload_fs_ids?.length||0)||ahead.length&&(
    excluded.length||!rows.length||new Set(rows.concat(ahead).map(r=>r.group)).size!==1||
    new Set(rows.concat(ahead).map(r=>r.number)).size!==rows.length+ahead.length))
    throw Error('预读样本必须是本作品同季的不同正片。');
  const report={dir:p.dir,method:'audio_video_v1',publish:p.publish===true,items:[],pending:rest,excluded,bytes:0,pairs:[]};
  if(p.focus)report.focus=p.focus;
  const now=Date.now();
  for(const [k,v] of known)if(v.expiry<=now)known.delete(k);
  async function inspect(r,anchors){
    const f=r.file,out={fs_id:f.fs_id,episode:r.number,season:r.season,status:'unavailable'};
    r.out=out;
    if(!p.fs_ids.includes(f.fs_id))out.reference=true;
    if(!model&&!rows.some(b=>b.group===r.group&&r.number!==b.number)){
      out.status='needs_another_episode';return;
    }
    // A template-only sample is never a decoded reference.
    const cacheKey=[io.owner,p.dir,r.key,f.mtime,guide?JSON.stringify(guide):'direct'].join('/');
    const hit=known.get(cacheKey);
    if(hit?.features){
      r.features=hit.features;out.reused=true;
      // Retain recently inspected features through a slow preview/commit
      // cycle. No transport bytes are retained; the LRU bound still applies.
      if(io.cache!==false)remember(cacheKey,{features:r.features});
    }
    else{
      if(Date.now()+6000>=deadline){out.status='pending';return;}
      const resume=hit?.resume||{},detail={};
      const started=Date.now();
      try{
        r.features=await (io.sample||sample)(f,io.headers,deadline,undefined,undefined,detail,resume,anchors,guide);
        report.bytes+=r.features.bytes;
        if(io.cache!==false)remember(cacheKey,{features:r.features});
      }catch(e){
        if(io.cache!==false&&(resume.head||resume.tail||resume.saved?.head?.length||resume.saved?.tail?.length))
          remember(cacheKey,{resume});
        report.bytes+=detail.bytes||0;
        out.reason=/^[a-z_]+-?[0-9]*$/.test(e.publicCode||'')?e.publicCode:'sample_unavailable';
        if(out.reason==='time_budget')out.status='pending';
        return;
      }finally{
        // Numeric diagnostics only. Never put a segment URL, credential,
        // PCM buffer or image into the RPC result.
        if(detail.stage){detail.elapsedMs=Date.now()-started;out.sample=detail;}
      }
    }
    if(p.focus){
      // Make the restriction independent of the decoder or the cache.
      const side=p.focus==='credits'?'tail':'head';
      out.focus=p.focus;
      if(!r.features[side]||r.features.derivedMask){delete r.features;out.reason='focus_unavailable';return;}
      r.features={ms:r.features.ms,[side]:r.features[side]};
    }
    out.durationMs=r.features.ms;out.status='no_match';
    if(r.features.unavailable)out.unavailable=r.features.unavailable;
  }
  await Promise.all(rows.map(r=>readSlot(()=>{
    // Prior direct observations can limit sampling. They cannot supply a
    // timing: sufficient() requires two independent audio + image matches,
    // then compare() still checks the actual, bounded features of this file.
    const refs=rows.filter(v=>v!==r&&v.group===r.group&&v.number!==r.number&&v.features);
    const anchors={};
    for(const side of ['head','tail']){
      const distinct=new Map();
      for(const v of refs)if(v.features[side])distinct.set(v.number,v.features[side]);
      if(distinct.size>=2)anchors[side]=[...distinct.values()].slice(-3);
    }
    return inspect(r,anchors);
  })));
  for(const r of rows){
    report.items.push(r.out);
    if(r.out.status==='pending')report.pending.push(r.file.fs_id);
  }
  compare(rows,report.pairs);
  if(model){
    for(const row of rows)seasonCuts.apply(row,model);
    report.season_pattern={...model.pattern,mask:model.mask};
  }else if(!auto&&!p.neighbors&&!p.focus&&p.fs_ids.length===3&&rows.length===3&&!excluded.length){
    const result=seasonCuts.learn(io.owner,p.dir,rows);
    if(result)report.season_pattern=result;
  }
  const qualified=rows.filter(r=>r.marker);
  for(const r of qualified){
    r.out.status='matched';r.out.evidence=r.evidence;
  }
  if(!auto&&!excluded.length&&rows.length&&rows.every(r=>r.features)){
    const proposal=rows.map(r=>[r.key,r.file.mtime,r.season,r.number,r.features.ms,r.marker?.intro||null,
      r.marker?.credits||null,r.evidence?.intro?.from||null,r.evidence?.credits?.from||null]);
    report.preview_id=createHash('sha256').update(JSON.stringify(['yy-preview-1',String(io.owner),p.dir,proposal])).digest('hex');
  }
  if(p.expect_preview!==undefined&&report.preview_id!==p.expect_preview){
    report.publish=false;
    report.warning='preview_changed';
    return report;
  }
  if(!p.publish||!qualified.length)return report;
  const dirty=r=>{r.out.saved='pending';report.pending.push(r.file.fs_id);};
  if(Date.now()+6500>deadline){qualified.forEach(dirty);return report;}
  let warming;
  try{
    const latest=await io.list(p.dir);
    if(model&&(model.expires<Date.now()||eligibleFiles(model.refs,p.dir,latest).length!==3))throw Error('sample_changed');
    const valid=eligibleFiles(rows.filter(r=>r.features),p.dir,latest);
    if(valid.length!==rows.filter(r=>r.features).length)throw Error('sources_changed');
    await io.prepare(p.dir+'/'+folder,latest);
    // Overlap the next explicit, read-only batch with serial, verified writes.
    // These features never enter this batch's comparison or publication list.
    if(ahead.length&&eligibleFiles(ahead,p.dir,latest).length===ahead.length){
      const anchors={
        head:qualified.filter(r=>r.marker.intro&&r.features.head).slice(-3).map(r=>r.features.head),
        tail:qualified.filter(r=>r.marker.credits&&r.features.tail).slice(-3).map(r=>r.features.tail)
      };
      warming=Promise.allSettled(ahead.map(r=>readSlot(()=>inspect(r,anchors))));
    }
    for(const r of qualified){
      if(Date.now()+4300>deadline){dirty(r);continue;}
      r.out.saved=await io.put(r.marker,deadline);
      if(!['verified','already_present'].includes(r.out.saved))throw Error('unconfirmed');
    }
  }catch{
    for(const r of qualified)if(!r.out.saved)r.out.saved='check_required';
    report.warning='verify_directory_before_retry';
  }
  if(warming){
    await warming;
    report.preloaded=ahead.filter(r=>r.features).length;
    report.savedSegments=ahead.reduce((n,r)=>n+(r.out?.sample?.headSavedSegments||0)+(r.out?.sample?.tailSavedSegments||0),0);
  }
  return report;
}
module.exports={folder,keyFor,markerName,sequence,input,plan,choose,compare,eligibleFiles,remaining,scan};
