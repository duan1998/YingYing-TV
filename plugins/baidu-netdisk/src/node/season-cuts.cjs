'use strict';
// No timing value from an RPC request is trusted. Only three independently
// decoded, same-edition records can seed the short-lived in-process catalog.
const models=new Map(),life=2*60*60*1000,slack=1000;
const index=(owner,dir,ids)=>JSON.stringify([String(owner),dir,ids.slice().sort()]);
const middle=xs=>xs.slice().sort((a,b)=>a-b)[1];
const normal=(ms,typical)=>Number.isInteger(ms)&&ms>=600000&&ms<=14400000&&
  Math.abs(ms-typical)<=Math.max(90000,Math.round(typical*.25));
function infer(rows){
  if(rows.length!==3||new Set(rows.map(r=>r.group)).size!==1||
    new Set(rows.map(r=>r.number)).size!==3||new Set(rows.map(r=>r.key)).size!==3||
    !rows.every(r=>r.features?.ms&&!r.features.derivedMask))return null;
  const typical=middle(rows.map(r=>r.features.ms));
  if(!rows.every(r=>normal(r.features.ms,typical)))return null;
  const result={episodes:rows.map(r=>r.number),season:rows[0].season,typical,mask:0};
  for(const [role,bit] of [['intro',1],['credits',2]]){
    const tail=bit===2;
    if(!rows.every(r=>{
      const m=r.evidence?.[role];
      return m&&!m.inferred&&m.support>=1&&m.audio>=68&&(m.image>=68||(tail&&m.cards>=65))&&
        !r.features.unavailable?.[tail?'tail':'head'];
    }))continue;
    const spans=rows.map(r=>r.evidence[role].span.map(t=>tail?t-r.features.ms:t));
    const first=spans.map(p=>p[0]),last=spans.map(p=>p[1]);
    const shift=Math.max(Math.max(...first)-Math.min(...first),Math.max(...last)-Math.min(...last));
    if(shift>slack)continue;
    // Intersection leaves any borderline content visible.
    const span=[Math.max(...first),Math.min(...last)];
    if(span[1]-span[0]<(tail?17000:11000))continue;
    result[role]={span,shift};result.mask|=bit;
  }
  return result.mask?result:null;
}
function learn(owner,dir,rows,allow=true){
  const pattern=infer(rows);
  if(rows.length!==3)return null;
  const key=index(owner,dir,rows.map(v=>v.file.fs_id));
  if(allow){
    models.delete(key);
    if(pattern){
      const refs=rows.map(r=>({file:{fs_id:r.file.fs_id,path:r.file.path,size:r.file.size,mtime:r.file.mtime}}));
      models.set(key,{pattern,refs,group:rows[0].group,expires:Date.now()+life});
      while(models.size>48)models.delete(models.keys().next().value);
    }
  }
  return pattern;
}
function get(p,owner,targets,files,eligible){
  if(!p.season_from)return null;
  const model=models.get(index(owner,p.dir,p.season_from));
  if(!model||model.expires<Date.now()||eligible(model.refs,p.dir,files).length!==3)
    throw Error('请先重新核验同一季三集样本。');
  if(!targets.length||targets.some(r=>r.group!==model.group||model.pattern.episodes.includes(r.number))||
     new Set(targets.map(r=>r.number)).size!==targets.length)
    throw Error('不能跨作品、季、版本或覆盖样本。');
  const mask=p.season_mask??model.pattern.mask;
  if(!mask||(model.pattern.mask&mask)!==mask)throw Error('三集未同时确认该段。');
  return {...model,mask};
}
function apply(row,model){
  const f=row.features;
  if(!model||!f||!normal(f.ms,model.pattern.typical))return;
  for(const [role,bit] of [['intro',1],['credits',2]]){
    if(!(bit&model.mask)||!(bit&f.derivedMask)||row.marker?.[role])continue;
    const tail=bit===2;
    const from=model.pattern[role];
    const span=from.span.map(x=>tail?f.ms+x:x),[a,b]=span;
    if(!Number.isInteger(a)||!Number.isInteger(b)||a<0||b>f.ms||
        (tail?(a<f.ms-320000||a<f.ms*.6||b-a<17000||b-a>227000):
              (a>245000||b>320000||b>f.ms*.4||b-a<11000||b-a>185000)))continue;
    row.marker??={v:1,key:row.key,durationMs:f.ms};
    row.evidence??={};
    row.marker[role]=span;
    row.evidence[role]={span,inferred:true,from:model.pattern.episodes,shift:from.shift};
  }
}
module.exports={infer,learn,get,apply,normal};
