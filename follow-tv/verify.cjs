'use strict';

const {parse}=require('./episodes.cjs');
const video=/\.(?:mp4|mkv|m4v|mov|webm|avi|ts|m2ts|wmv|flv|rmvb)$/i;
const subtitle=/\.(?:srt|vtt|ass|ssa|sup)$/i;
const languages=/^(?:[._ -](?:zh|cn|hans|hant|tw|简体|繁体|简中|繁中|中英|双语|chs|cht|chi|zho|eng|en|jpn|ja|forced|default|sdh))*$/i;
const key=s=>s.normalize('NFKC').toLowerCase();
const id=s=>typeof s==='string' && /^[1-9]\d{0,79}$/.test(s);
const amount=n=>Number.isSafeInteger(n) && n>0;
const stem=s=>s.slice(0,s.lastIndexOf('.'));
const ext=s=>s.slice(s.lastIndexOf('.')).toLowerCase();
const pad=n=>String(n).padStart(2,'0');

function check(ok,why) {
  if (!ok) throw new Error('追剧校验未通过：'+why);
}
function leaf(s) {
  return typeof s==='string' && s.length>0 && s===s.trim() &&
    !/[\\/\x00-\x1f\x7f]/.test(key(s)) && !/^\.\.?$/.test(key(s));
}
function directory(s) {
  return typeof s==='string' && s.startsWith('/') && (s==='/' || s.slice(1).split('/').every(leaf));
}
function child(dir,name) { return (dir==='/'?'':dir)+'/'+name; }
function showInfo(show) {
  check(show && leaf(show.title) && !/[<>:"|?*]/.test(show.title) &&
    directory(show.dir) && show.dir!=='/' && amount(show.season) && show.season<=99,'剧集配置');
}

// Require a complete page. A failed or partial listing must never act as an empty folder.
function listing(data,dir,allowAbsent=false) {
  check(directory(dir) && data && Array.isArray(data.items) && data.total_count===data.items.length &&
    !data.has_more && !data.truncated && !data.omitted,'清单不完整');
  if (data.current_path!==undefined) check(data.current_path===dir,'来源目录');
  if (data.dir!==undefined) check(data.dir===dir,'目标目录');
  if (data.exists!==undefined)
    check(data.exists===true || (allowAbsent && data.exists===false && data.items.length===0),'目录状态');
  const byId=new Map(), byName=new Map();
  for (const f of data.items) {
    check(f && leaf(f.filename) && id(f.fs_id) && [false,true,0,1].includes(f.isdir)
      && f.path===child(dir,f.filename) && (f.isdir || (Number.isSafeInteger(f.size)&&f.size>=0)),'清单文件');
    check(!byId.has(f.fs_id) && !byName.has(key(f.filename)),'清单标识或名称重复');
    byId.set(f.fs_id,f);
    byName.set(key(f.filename),f);
  }
  return {byId,byName};
}
function destination(show,data,allowAbsent) {
  check(data && data.dir===show.dir && typeof data.exists==='boolean','目标目录状态');
  return listing(data,show.dir,allowAbsent);
}
function identify(show,name) {
  const s=key(stem(name)), title=key(show.title);
  return parse(s.startsWith(title) ? s.slice(title.length) : s,show.season);
}
function groupFiles(show,files,checking) {
  check(Array.isArray(files) && files.length,'空计划');
  const groups=new Map(), names=new Map();
  for (const f of files) {
    check(f && leaf(f.name) && amount(f.size) && amount(f.episode) && f.episode<=9999,'计划文件');
    if (!groups.has(f.episode)) groups.set(f.episode,[]);
    groups.get(f.episode).push(f);
  }
  for (const [episode,group] of groups) {
    const videos=group.filter(f=>video.test(f.name));
    check(videos.length===1,'每集只允许一个视频');
    const main=videos[0], parsed=identify(show,main.name);
    check(parsed && parsed.episode===episode && parsed.season===show.season,'季集不符');
    const source=stem(main.name).normalize('NFKC');
    const base=show.title+' S'+pad(show.season)+'E'+pad(episode);
    for (const f of group) {
      let suffix='';
      if (f!==main) {
        check(subtitle.test(f.name),'非字幕附件');
        const sub=stem(f.name).normalize('NFKC');
        suffix=sub.slice(source.length);
        check(key(sub.slice(0,source.length))===key(source) && languages.test(suffix),'字幕与视频不配套');
      }
      const target=base+suffix+ext(f.name);
      if (checking) check(f.targetName===target,'重命名目标不符');
      else f.targetName=target;
      for (const name of [f.name,target]) {
        const k=key(name);
        check(!names.has(k) || names.get(k)===f,'计划文件名冲突');
        names.set(k,f);
      }
    }
  }
  return [...groups].sort((a,b)=>a[0]-b[0]);
}

function prepare(show,data) {
  showInfo(show);
  if(data?.published===true)return byLabel(show,data);
  const {source,existing,screen}=data||{};
  const delivery=screen?.delivery, selection=delivery?.selection;
  check(delivery?.status==='ready' && (!delivery.action || delivery.action==='save') &&
    Array.isArray(screen.items) && !screen.omitted && !screen.unconfirmedEpisodes?.length,'尚无可转存清单');
  check(selection && selection.ondup==='skip' && directory(selection.target_dir) &&
    Object.keys(selection).every(k=>['target_dir','subfolder','ondup','fs_ids','path'].includes(k)),'转存参数');
  const {target_dir,subfolder,fs_ids,path}=selection;
  check((subfolder===undefined ? target_dir : leaf(subfolder) && child(target_dir,subfolder))===show.dir,'目标目录不符');
  check(Array.isArray(fs_ids) && fs_ids.length && fs_ids.every(id) && new Set(fs_ids).size===fs_ids.length,'选中标识');
  const sourceDir=source?.current_path;
  check(path===undefined || path===sourceDir,'分享目录不符');
  const src=listing(source,sourceDir);
  const dest=destination(show,existing,true);
  const have=new Set();
  for (const f of dest.byId.values()) {
    if (f.isdir || !video.test(f.filename)) continue;
    const ep=identify(show,f.filename);
    check(ep,'已有视频集号不明确');
    if (ep.season===show.season) have.add(ep.episode);
  }
  const remaining=new Set(fs_ids), files=[];
  function take(row,episode) {
    const f=src.byId.get(row?.fs_id);
    check(f && !f.isdir && amount(f.size) && row.name===f.filename && remaining.delete(f.fs_id),'来源文件或标识不符');
    check(!dest.byId.has(f.fs_id) && !dest.byName.has(key(f.filename)),'目标已存在');
    files.push({name:f.filename,size:f.size,episode});
  }
  for (const row of screen.items) {
    if (row?.status!=='清单符合') continue;
    if (Array.isArray(delivery.skipped) && delivery.skipped.includes(row.name)) {
      check(leaf(row.name) && dest.byName.has(key(row.name)),'跳过项未核实');
      continue;
    }
    check(leaf(row.name) && video.test(row.name) && amount(row.episode) &&
      (row.season===null || row.season===show.season) && !have.has(row.episode),'季集不符或已有同集');
    have.add(row.episode);
    take(row,row.episode);
    check(Array.isArray(row.sidecars),'缺少字幕核验结果');
    for (const sub of row.sidecars) take(sub,row.episode);
  }
  check(remaining.size===0,'选择中有额外文件');
  const groups=groupFiles(show,files,false);
  for (const f of files) check(!dest.byName.has(key(f.targetName)),'目标名称已存在');
  return {selection:{...selection,fs_ids:fs_ids.slice()},files:groups.flatMap(([,group])=>group)};
}

function verify(show,files,data) {
  showInfo(show);
  const groups=groupFiles(show,files,true);
  const dest=destination(show,data,false);
  const episodes=[],rename=[],missing=[];
  for (const [episode,group] of groups) {
    const changes=[];
    let complete=true;
    for (const f of group) {
      const original=dest.byName.get(key(f.name)), target=dest.byName.get(key(f.targetName));
      check(!original || !target || original===target,'原文件和目标同时存在');
      const found=target||original;
      if (!found || found.isdir || found.size!==f.size ||
          (found.filename!==f.name && found.filename!==f.targetName)) {
        complete=false;
        continue;
      }
      if (found.filename!==f.targetName) changes.push({path:found.path,newname:f.targetName});
    }
    if (complete) {episodes.push(episode);rename.push(...changes);}
    else missing.push(episode);
  }
  return {episodes,rename,missing};
}

// The user's published-label rule is independent of a measured-track result.
// Never set a fictitious height/track on the film-finder response.
function byLabel(show,{source,existing,screen,url,description}){
  const ref=[show.source,show.candidate].find(x=>x&&x.url===url&&x.path===source.current_path);
  const label=String(ref?.description||description||'').normalize('NFKC');
  const title=key(show.title),folder=key(source.current_path).replace(/[.\s·]/g,'');
  check(label.length<=200&&key(label).includes(title)&&/(中字|简中|繁中|内封中文|中文字幕|中英|双语字幕|内嵌字幕|内封字幕)/.test(label)
    && !/(无字|无中|无字幕|暂无|不含|无内封|生肉)/.test(label),'未找到同一分享字幕说明');
  check(folder.split('/').some(x=>x===title||x===title+'('+show.year+')')&&
    (!show.year||(folder.includes(String(show.year))&&label.includes(String(show.year)))),'剧名或年份不匹配');
  const src=listing(source,source.current_path),dst=destination(show,existing,true);
  check(Array.isArray(screen?.items)&&!screen.omitted&&screen.criteria?.quality==='4k'&&screen.criteria?.subtitles!=='any','影片筛选缺失');
  const have=new Set(),files=[],ids=[],seen=new Set();
  for(const f of dst.byId.values()){
    if(f.isdir||!video.test(f.filename))continue;
    const ep=identify(show,f.filename);
    check(ep,'片库内集号无法判定');
    if(ep.season===show.season)have.add(ep.episode);
  }
  for(const row of screen.items){
    if(!['仅标注','待核','清单符合'].includes(row.status)||!Array.isArray(row.notes)||
      row.notes.some(n=>!['字幕待核','画质仅文件名标注','字幕仅文件名标注'].includes(n)))continue;
    const f=src.byId.get(row.fs_id);
    check(f&&!f.isdir&&amount(f.size)&&row.name===f.filename,'分享文件不匹配');
    if(!video.test(row.name)||!/(?:^|[^0-9])(?:4k|2160p|3840x2160)(?!\d)/i.test(row.name)||
       /(?:1080|720|无字|无字幕|生肉|预告|广告|升级版|升频|伪4k|假4k)/i.test(row.name))continue;
    const ep=identify(show,row.name);
    if(!ep||ep.season!==show.season||ep.episode!==row.episode||have.has(ep.episode))continue;
    if(show.latest&&ep.episode>show.latest)continue;
    check(!seen.has(ep.episode)&&!dst.byId.has(row.fs_id)&&!dst.byName.has(key(row.name)),'重复集或重复文件');
    seen.add(ep.episode);files.push({name:f.filename,size:f.size,episode:ep.episode});ids.push(row.fs_id);
  }
  if(!files.length)return {files:[],selection:null,basis:'published'};
  const groups=groupFiles(show,files,false);
  for(const f of files)check(!dst.byName.has(key(f.targetName)),'目标名冲突');
  const idx=show.dir.lastIndexOf('/');
  return {basis:'published',selection:{target_dir:show.dir.slice(0,idx),subfolder:show.dir.slice(idx+1),
    fs_ids:ids,ondup:'skip'},files:groups.flatMap(([,group])=>group)};
}
module.exports={prepare,verify};
