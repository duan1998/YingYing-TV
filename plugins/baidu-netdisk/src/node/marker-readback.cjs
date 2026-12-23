'use strict';
const APP_ID = '';
const CHANNEL = '';
// Reconcile a lost write receipt. This is deliberately not a general-purpose
// file reader. The caller supplies video IDs, never a document name or URL.
const https=require('node:https');
const {input,plan,folder,markerName,eligibleFiles}=require('./episode-scan.cjs');
const {validID}=require('./subtitle-source.cjs');
function check(b){if(!b)throw Error('bad_marker');}
function parse(bytes,key,mask){
  check(Buffer.isBuffer(bytes)&&bytes.length>=50&&bytes.length<=512&&/^[a-f0-9]{24}$/.test(key));
  const body=bytes.toString('utf8'),doc=JSON.parse(body);
  const n=doc.durationMs;
  check(Number.isInteger(n)&&n>=600000&&n<=14400000&&[1,2,3].includes(mask));
  const copy={v:1,key,durationMs:n};
  for(const [name,bit] of [['intro',1],['credits',2]]){
    if(!(mask&bit))continue;
    const x=doc[name];
    check(Array.isArray(x)&&x.length===2&&x.every(Number.isInteger));
    const [a,b]=x;
    check(a>=0&&b>a&&b<=n);
    check(bit===1?a<=245000&&b<=320000&&b<=n*.4&&b-a>=11000&&b-a<=185000:
      a>=n-320000&&a>=n*.6&&b-a>=17000&&b-a<=227000);
    copy[name]=[a,b];
  }
  // Canonical bytes only. Reject extra fields, duplicate keys, a stale
  // identity, altered masks, control characters and replacement strings.
  check(JSON.stringify(copy)===body);
  delete copy.key;delete copy.v;
  return copy;
}
function readable(row,dir){
  return row&&row.isdir===false&&validID(row.fs_id)&&row.path===dir+'/'+row.filename&&
    /^v1-[a-f0-9]{24}-[123]\.json$/.test(row.filename)&&Number.isInteger(row.size)&&row.size>=50&&row.size<=512;
}
function fetchDoc(row,headers,deadline,get=https.get){
  const q=new URLSearchParams({method:'download',app_id:APP_ID,path:row.path});
  const source=new URL('https://pcs.baidu.com/rest/2.0/pcs/file?'+q);
  function request(url,depth){
    check(depth<=3&&deadline-Date.now()>500&&url.protocol==='https:'&&!url.port&&!url.username&&!url.password&&!url.hash);
    const credential=depth===0;
    if(!credential)check(url.hostname==='d.pcs.baidu.com'||/^[a-z0-9.-]+\.baidupcs\.com$/i.test(url.hostname));
    const h={'User-Agent':headers.ua,Accept:'application/json','Accept-Encoding':'identity'};
    if(credential)h.Cookie=headers.cookie;
    return new Promise((resolve,reject)=>{
      const bad=()=>reject(Error('marker_unavailable'));
      const req=get(url,{headers:h},res=>{
        if([301,302,303,307,308].includes(res.statusCode)&&res.headers.location){
          res.destroy();
          try{resolve(request(new URL(res.headers.location,url),depth+1));}catch{bad();}
          return;
        }
        if(res.statusCode!==200||(res.headers['content-length']!=null&&Number(res.headers['content-length'])!==row.size)){
          res.destroy();bad();return;
        }
        let total=0;const pieces=[];
        res.on('error',bad);res.on('aborted',bad);
        res.on('data',piece=>{
          if((total+=piece.length)>row.size){res.destroy();bad();return;}
          pieces.push(piece);
        });
        res.on('end',()=>total===row.size?resolve(Buffer.concat(pieces)):bad());
      });
      const timer=setTimeout(()=>{req.destroy();bad();},Math.max(1,Math.min(9000,deadline-Date.now())));
      req.on('close',()=>clearTimeout(timer));req.on('error',bad);
    });
  }
  return request(source,0);
}
async function verify(p,io,deadline){
  input(p);
  check(p.readback===true&&validID(p.expected_uk)&&p.expected_uk===String(io.owner)&&!p.publish&&!p.neighbors&&
    [p.season_from,p.season_mask,p.season_only,p.preload_fs_ids,p.focus].every(v=>v===undefined));
  const before=await io.list(p.dir);
  const {rows,excluded}=plan(p,before);
  check(!excluded.length&&rows.length===p.fs_ids.length&&rows.length>0);
  const dir=p.dir+'/'+folder;
  const sub=before.find(v=>v.path===dir&&v.isdir);
  const listed=sub?await io.list(dir):[];
  const items=[],used=[];
  for(const r of rows){
    const found={fs_id:r.file.fs_id,season:r.season,episode:r.number,status:'absent'};
    const data={};let mask=0;
    try{
      for(const bit of [1,2,3]){
        const same=listed.filter(v=>v.filename===markerName(r.key,bit));
        if(!same.length)continue;
        check(!(mask&bit)&&same.length===1&&readable(same[0],dir));
        const file=same[0],raw=await (io.fetchDoc||fetchDoc)(file,io.headers,deadline);
        check(raw.length===file.size);
        const mark=parse(raw,r.key,bit);
        check(!mask||mark.durationMs===data.durationMs);
        Object.assign(data,mark);mask|=bit;used.push(file);
      }
      if(mask)Object.assign(found,data,{status:'readback',mask});
    }catch{found.status='unavailable';}
    items.push(found);
  }
  const after=await io.list(p.dir);
  check(eligibleFiles(rows,p.dir,after).length===rows.length);
  if(sub){
    check(after.some(v=>v.isdir&&v.fs_id===sub.fs_id&&v.path===dir));
    const fresh=await io.list(dir);
    check(used.every(f=>fresh.some(v=>readable(v,dir)&&v.fs_id===f.fs_id&&v.path===f.path&&
      f.size===v.size&&f.mtime===v.mtime)));
    const chosen=new Set(rows.flatMap(r=>[1,2,3].map(m=>markerName(r.key,m))));
    const signature=values=>values.filter(v=>chosen.has(v.filename)).map(v=>JSON.stringify(
      [v.filename,v.fs_id,v.size,v.mtime,v.isdir])).sort().join('\n');
    check(signature(listed)===signature(fresh));
  }else check(!after.some(v=>v.path===dir));
  return {dir:p.dir,publish:false,method:'marker_readback_v1',items};
}
module.exports={verify,parse};
