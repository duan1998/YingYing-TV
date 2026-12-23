'use strict';
const APP_ID = '';
const CHANNEL = '';
const https = require('node:https');
const {recognize,extractTs,decoder,fail}=require('./subtitle-ocr.cjs');
const origin='https://pan.baidu.com';
const MAX_MEDIA_BYTES=23*1024*1024;
const ext=/\.(mp4|mkv|mov|avi|ts|webm|m4v|m2ts|wmv|flv|rmvb)$/i;
const validID=x=>typeof x==='string'&&/^[1-9]\d{0,19}$/.test(x);
function validFolder(dir) {
  if(typeof dir!=='string'||!dir.startsWith('/莹莹卫视/')||dir.length>900)return false;
  const parts=dir.slice('/莹莹卫视/'.length).split('/');
  return parts.length<=6&&parts.every(n=>n&&n.trim()===n&&!n.startsWith('.')&&!n.endsWith('.')&&
    !/[\\/:*?"<>|%\p{Cc}\p{Cf}]/u.test(n)&&!['.','..'].includes(n.normalize('NFKC')));
}
function safeVideo(item,dir) {
  return item&&[0,'0',false].includes(item.isdir)&&validID(item.fs_id)&&
    typeof item.filename==='string'&&item.filename.length<=244&&ext.test(item.filename)&&
    !/[\\/\p{Cc}\p{Cf}]/u.test(item.filename)&&!item.filename.startsWith('.')&&
    Number.isSafeInteger(item.size)&&item.size>0&&(!dir||item.path===dir+'/'+item.filename);
}
const notVerified=(item,reason)=>({name:item.filename,fs_id:item.fs_id,source:'netdisk',status:'unavailable',reason,
    method:'windows_ocr_v1',sampled:0,matched:0,distinct:0,times:[]});
function safeUrl(s) {
  let u;try{u=new URL(s);}catch{fail('unsupported_stream');}
  if(u.protocol!=='https:'||u.port||u.username||u.password||u.hash||
    !(u.hostname==='pan.baidu.com'||/^[a-z0-9.-]+\.baidupcs\.com$/i.test(u.hostname)))fail('unsupported_stream');
  return u;
}
function media(url,headers,deadline,limit,depth=0) {
  const u=safeUrl(url);
  if(depth>3||limit<=0)fail('media_limit');
  if(deadline-Date.now()<400)fail('time_budget');
  return new Promise((resolve,reject)=>{
    const err=code=>Object.assign(Error(code),{publicCode:code});
    const h={'User-Agent':headers.ua,Referer:origin+'/disk/main',Accept:'*/*'};
    if(u.origin===origin)h.Cookie=headers.cookie;
    const req=https.get(u,{headers:h,agent:headers.agent},res=>{
      if([301,302,303,307,308].includes(res.statusCode)&&res.headers.location){
        res.destroy();clearTimeout(timer);
        try {resolve(media(new URL(res.headers.location,u).href,headers,deadline,limit,depth+1));}
        catch(e){reject(e);}
        return;
      }
      if(res.statusCode!==200){
        reject(err([401,403].includes(res.statusCode)?'preview_denied':'http_'+Number(res.statusCode)));
        res.destroy();return;
      }
      if(Number(res.headers['content-length'])>limit){reject(err('media_limit'));res.destroy();return;}
      let size=0;const chunks=[];
      res.on('data',b=>{
        if((size+=b.length)>limit){reject(err('media_limit'));res.destroy();return;}
        chunks.push(b);
      });
      res.on('error',()=>reject(err('network_error')));
      res.on('aborted',()=>reject(err('network_error')));
      res.on('end',()=>resolve(Buffer.concat(chunks)));
    });
    // Only episode fingerprints may wait longer for a slow, progressing
    // segment. Never extend the hard deadline or the OCR timeout.
    const timer=setTimeout(()=>req.destroy(err('preview_timeout')),
      Math.min(headers.episode===true?36000:10500,Math.max(1,deadline-Date.now())));
    if(headers.episode===true&&typeof req.setTimeout==='function'){
      req.setTimeout(15500,()=>req.destroy(err('preview_timeout')));
    }
    req.on('error',e=>reject(e.publicCode?e:err('network_error')));
    req.on('close',()=>clearTimeout(timer));
  });
}
function fullPlaylist(bytes) {
  const s=bytes.toString('utf8').trim();
  if(!s.startsWith('#EXTM3U')) {
    let error; try{error=JSON.parse(s).errno;}catch{}
    if(Number.isSafeInteger(error))fail('preview_errno_'+error);
    fail('preview_unavailable');
  }
  if(/#EXT-X-(KEY|SESSION-KEY|MAP|BYTERANGE|STREAM-INF)/.test(s))fail('unsupported_stream');
  let pos=0,d=0,reset=false,end=false;
  const list=[];
  for(const part of s.split(/\r?\n/)) {
    const l=part.trim();
    if(!l)continue;
    if(l==='#EXT-X-DISCONTINUITY'){reset=true;continue;}
    if(l==='#EXT-X-ENDLIST'){
      if(d||end)fail('incomplete_playlist');
      end=true;continue;
    }
    if(l==='#EXT-X-GAP'||l.startsWith('#EXT-X-SKIP:'))fail('missing_segment');
    if(l.startsWith('#EXTINF:')){
      if(end||d||!/^#EXTINF:\d+(?:\.\d+)?,/.test(l))fail('incomplete_playlist');
      d=Number(l.slice(8).split(',')[0]);
      if(!(d>0&&d<61))fail('unsupported_stream');
      continue;
    }
    if(l.startsWith('#'))continue;
    if(end||!(d>0&&d<61)||pos>86400||list.length>=15000)fail('unsupported_stream');
    const partInfo={url:safeUrl(l).href,at:pos,len:d};
    if(reset)partInfo.reset=true;
    list.push(partInfo);pos+=d;d=0;reset=false;
  }
  if(d)fail('incomplete_playlist');
  if(reset&&!end)fail('discontinuous_playlist');
  if(!list.length)fail('preview_unavailable');
  return list;
}
function playlist(bytes) {
  const list=fullPlaylist(bytes);
  // Prefer separate sections well past cold opens and away from end credits.
  return [...new Set([.16,.35,.57,.73,.48,.85].map(p=>list[Math.min(list.length-1,Math.floor(p*list.length))]))];
}
async function probeOne(item,headers,deadline,transport=media) {
  try{
    decoder();
    const query=new URLSearchParams({path:item.path,type:'M3U8_AUTO_480',channel:CHANNEL,web:'1',app_id:APP_ID,clienttype:'0'});
    const manifest=await transport(origin+'/api/streaming?'+query,headers,deadline,4*1024*1024);
    const segments=playlist(manifest);
    let remaining=MAX_MEDIA_BYTES;
    const frames=[];
    let measure;
    for(let i=0;i<segments.length;i++){
      const seg=segments[i];
      if(deadline-Date.now()<4500||remaining<=0)break;
      const bytes=await transport(seg.url,headers,deadline,Math.min(remaining,6*1024*1024));
      remaining-=bytes.length;
      const batch=await extractTs(bytes,seg.at,deadline);
      frames.push(...batch.filter(f=>f.at<seg.at+seg.len+0.1));
      if(frames.length && (i===2||i===segments.length-1||deadline-Date.now()<6500)){
        const packet={fs_id:item.fs_id,name:item.filename,frames:frames.slice().sort((a,b)=>a.at-b.at)};
        measure=await recognize(packet,'netdisk',deadline);
        if(measure.status==='zh_visible')return measure;
      }
    }
    return measure||notVerified(item,frames.length?'time_budget':'decode_failed');
  }catch(e){return notVerified(item,e.publicCode||'preview_unavailable');}
}
async function beforeSave(dir,items,ids,read) {
  if(!validFolder(dir))return null;
  const selected=items.filter(x=>ids.includes(x.fs_id)&&safeVideo(x));
  // A legacy caller may have selected IDs inside a subfolder without
  // passing its path. In that case use only explicit per-file transfer
  // receipts, never an arbitrary new video which appeared concurrently.
  const missing=ids.filter(id=>!items.some(x=>x.fs_id===id)).length;
  if(!selected.length&&!missing)return null;
  try{
    const baseline=await read(dir);
    return {dir,selected,baseline,missing};
  }catch{return {dir,selected,missing,error:'baseline_unavailable'};}
}
async function afterSave(state,resultPaths,read,probe,deadline) {
  const {dir,baseline}=state;
  const selected=state.selected.slice();
  const report={dir,items:[],pending:[],existing:[],unmatched:[]};
  const hold=why=>({...report,reason:why,unmatched:selected.map(x=>x.filename)});
  if(state.error)return hold(state.error);
  let post;
  try{post=await read(dir);}catch{return hold('readback_unavailable');}
  if(state.missing){
    const exact=resultPaths.filter(x=>typeof x?.from==='string'&&typeof x?.to==='string'&&
      !selected.some(v=>v.path===x.from)&&ext.test(x.from)&&x.to.startsWith(dir+'/'));
    if(exact.length<=state.missing){
      for(const row of exact){
        const f=post.find(x=>x.path===row.to&&safeVideo(x,dir));
        if(f&&!selected.some(x=>x.path===row.from))selected.push({...f,path:row.from});
      }
    }
    if(selected.length-state.selected.length<state.missing)report.reason='source_path_required';
  }
  for(const row of selected){
    const to=resultPaths.find(p=>p?.from===row.path&&typeof p.to==='string')?.to||dir+'/'+row.filename;
    if(baseline.some(f=>f.path===to)){report.existing.push(row.filename);continue;}
    const matches=post.filter(f=>safeVideo(f,dir)&&f.path===to&&f.size===row.size&&!baseline.some(b=>b.fs_id===f.fs_id));
    if(matches.length!==1){report.unmatched.push(row.filename);continue;}
    const item=matches[0];
    if(report.items.some(x=>x.fs_id===item.fs_id)||report.pending.includes(item.fs_id))continue;
    if(Date.now()+5500>=deadline){report.pending.push(item.fs_id);continue;}
    try {report.items.push(await probe(item,deadline));}
    catch{report.items.push(notVerified(item,'preview_unavailable'));}
  }
  return report;
}
module.exports={validFolder,safeVideo,validID,notVerified,playlist,fullPlaylist,media,probeOne,beforeSave,afterSave};
