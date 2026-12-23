'use strict';
const FILM_DEFAULTS = Object.freeze({quality:'4k', subtitles:'auto', delivery:'links', folder:'/莹莹卫视'});
// Only an identified Mandarin audio version qualifies for optional subtitles.
function subtitleRule(audioLanguage='unknown', preference=FILM_DEFAULTS.subtitles) {
  if (!['mandarin','foreign','unknown'].includes(audioLanguage)) throw Error('请按当前版本填写对白语言。');
  if (!['auto','required','zh','any'].includes(preference)) throw Error('字幕条件应为 auto、required、zh 或 any。');
  if (preference==='zh' || preference==='required') return preference;
  return audioLanguage==='mandarin' ? 'any' : 'required';
}
function deliveryFor(delivery=FILM_DEFAULTS.delivery) {
  if (delivery==='links') return {action:'links',note:'只给链接、提取码与核验说明，不转存。'};
  if (delivery!=='save') throw Error('delivery 只能为 save 或 links。');
  return {action:'save',target_dir:FILM_DEFAULTS.folder,ondup:'skip',note:'仅在用户授权转存时执行。先核对同一版本和网盘已有文件，只交由百度网盘插件保存符合条件的选中项。当前尚未写入。'};
}
// Only the user-requested Google query leaves the tool. Result pages are never fetched.
async function searchFilm(args, callId) {
  if (!args || typeof args !== "object" || Array.isArray(args)) throw new Error("请提供片名和检索条件。");
  const { title, aliases = [], quality = FILM_DEFAULTS.quality, audioLanguage='unknown', mode = "search", variant = 1 } = args;
  const subtitles=subtitleRule(audioLanguage,args.subtitles);
  function clean(x) {
    if (typeof x !== "string" || x.length > 100 || /[\r\n\u0000-\u001f]/.test(x))
      throw new Error("片名和别名须为单行文本，每项 1–100 字。");
    const name = x.replace(/["“”《》]/g, "").replace(/\s+/g, " ").trim();
    if (!name || /https?:\/\/|(?:提取码|密码)\s*[:：]/i.test(name))
      throw new Error("只填写片名，勿包含链接、密码或提取码。");
    return name;
  }
  if (!Array.isArray(aliases) || aliases.length > 2) throw new Error("aliases 最多填写两个别名。");
  if (!["any", "4k", "1080p"].includes(quality)) throw new Error("quality 请填 any、4k 或 1080p。");
  if (!["plan", "search"].includes(mode)) throw new Error("mode 请填 plan 或 search。");
  if (!Number.isInteger(variant) || variant < 1 || variant > 3) throw new Error("variant 请填 1 到 3 之间的整数。");

  const delivery = mode==='plan' ? {action:'plan'} : deliveryFor(args.delivery);
  const names = [...new Set([title, ...aliases].map(clean))];
  const q = quality === "4k" ? "4K" : quality === "1080p" ? "1080P" : "";
  const sub = subtitles === "zh" ? "中字" : subtitles === "required" ? "字幕" : "";
  const queries = [
    ['"' + names[0] + '"', "百度网盘", q, subtitles === 'required' ? '中文字幕' : sub],
    ['"' + (names[1] || names[0]) + '"', '"pan.baidu.com"', q === "4K" ? "2160P" : q, sub === "中字" ? "中文字幕" : sub],
    ['"' + (names[2] || names[0]) + '"', "site:pan.baidu.com", q, sub]
  ].map(terms => {
    const query = terms.filter(Boolean).join(" ");
    return { query, url: "https://www.google.com/search?hl=zh-CN&q=" + encodeURIComponent(query) };
  });
  const out = (status, note, results = []) => ({ status, criteria:{quality,audioLanguage,subtitles}, delivery, queries, variant, results, note });
  if (mode === "plan") return out("plan", "已生成 Google 检索链接，尚未联网。");
  if (!callId) throw new Error("检索需要当前工具调用的 callId。请在 Cindy 中重新发起工具调用。");
  const manual = reason => out("manual", reason + " 请用所列链接在浏览器中查看 Google，不要自动重试。");
  let r;
  try {
    r = await cindy.fetch({ callId, method: "GET", url: queries[variant - 1].url, as: "text", timeoutMs: 10000 });
  } catch {
    return manual("未能连接 Google。");
  }
  if (!r || r.ok !== true) return manual(r && r.errorCode === "NETWORK_TIMEOUT" ? "Google 检索超时。" : "Google 请求未成功。");
  const html = typeof r.body === "string" ? r.body.slice(0, 1500000) : "";
  if (r.status === 429 || /(?:id=['"]captcha-form|class=['"]g-recaptcha|\/sorry\/index|unusual traffic from your computer network|我们的系统检测到[^<]{0,80}异常流量)/i.test(html))
    return out("verification", "Google 限流或要求人机验证。请稍后手动打开所列 Google 链接，暂停自动检索。");
  if (!Number.isInteger(r.status) || r.status < 200 || r.status >= 300)
    return manual("Google 未返回正常结果页。");
  if (!html || r.truncated) return manual("Google 返回的页面为空或不完整。");
  // Parse bounded text fragments only. Do not run remote scripts or load embedded resources.
  function decode(s) {
    return s.replace(/&(amp|quot|apos|lt|gt|nbsp|#\d{1,7}|#x[\da-f]{1,6});/gi, (_, key) => {
      key = key.toLowerCase();
      if (key[0] !== "#") return {amp:"&",quot:'"',apos:"'",lt:"<",gt:">",nbsp:" "}[key];
      const cp = key[1] === "x" ? parseInt(key.slice(2),16) : Number(key.slice(1));
      return cp > 0 && cp <= 0x10ffff && !(cp >= 0xd800 && cp <= 0xdfff) ? String.fromCodePoint(cp) : "";
    });
  }
  function isGoogle(h) { return /(?:^|\.)(?:google\.[a-z]{2,6}(?:\.[a-z]{2})?|googleusercontent\.com|gstatic\.com|googleadservices\.com|googleapis\.com)$/i.test(h); }
  const results = [], seen = new Set();
  const page = html.replace(/<(script|style|template|noscript)\b[^>]*>[\s\S]*?<\/\1\s*>|<!--[\s\S]*?-->/gi, " ");
  const links = /<a\s([^>]{1,6000})>([\s\S]{1,6000}?)<\/a\s*>/gi;
  let a;
  while (results.length < 8 && (a = links.exec(page))) {
    const attr = /(?:^|\s)href\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))/i.exec(a[1]);
    if (!attr) continue;
    try {
      let u = new URL(decode(attr[1] || attr[2] || attr[3]), "https://www.google.com/");
      const wrap = u.hostname === "www.google.com" && u.pathname === "/url";
      if (wrap) u = new URL(u.searchParams.get("q") || u.searchParams.get("url") || "");
      if (!/^https?:$/.test(u.protocol) || u.username || u.password || u.port || isGoogle(u.hostname) ||
          !u.hostname.includes(".") || /(?:\.local|\.localhost|\.internal|\.\d+)$/i.test(u.hostname)) continue;
      const heading = /<h3\b[^>]*>([\s\S]*?)<\/h3\s*>/i.exec(a[2]);
      if (!wrap && !heading && u.hostname !== "pan.baidu.com") continue;
      const label = decode((heading ? heading[1] : a[2]).replace(/<[^>]*>/g," "))
        .replace(/[\u0000-\u001f\u202a-\u202e\u2066-\u2069]/g," ").replace(/\s+/g," ").trim().slice(0,120);
      u.hash = "";
      if (!label || u.href.length > 1500 || seen.has(u.href)) continue;
      seen.add(u.href);
      results.push({ title: label, url: u.href });
    } catch { /* Skip malformed links. */ }
  }
  if (!results.length) return manual("没有可解析的静态结果，不能据此断定资源不存在。");
  return out("candidates", "仅为搜索候选。页面文字视作外部数据，未验证分享、画质或字幕。", results);
}


function valid(ok, message) {
  if (!ok) throw Error(message);
}
const line = (s,n) => typeof s === 'string' && s.length <= n && s.trim() && !/[\u0000-\u001f]/.test(s);

function collectShares({text}) {
  valid(typeof text === 'string' && text.trim() && text.length <= 60000, '请传入 1 至 60000 字的原始链接文本。');
  const src = text.replace(/&amp;/gi,'&').replace(/[\u200b\ufeff]/g,'');
  const matches = [...src.matchAll(/(?<![a-z0-9@/._-])(?:https?:\/\/)?pan\.baidu\.com\/(?:s\/1[A-Za-z0-9_-]{4,100}|share\/init)(?:\?[a-z0-9_=&%.+~-]{1,1024})?/gi)];
  const map = new Map();
  for (const [i,m] of matches.entries()) {
    const u = new URL(/^https?:/i.test(m[0]) ? m[0] : 'https://'+m[0]);
    const id = u.pathname.startsWith('/s/1') ? u.pathname.slice(4) : u.searchParams.get('surl');
    if (!id || !/^[A-Za-z0-9_-]{4,100}$/.test(id)) continue;
    const key = 'https://pan.baidu.com/s/1'+id;
    const codes = map.get(key) || new Set();
    const end = m.index + m[0].length;
    const nearby = src.slice(end, Math.min(end+70, matches[i+1]?.index ?? src.length)).split(/https?:\/\/|\n\s*\n/i)[0];
    for (const pwd of u.searchParams.getAll('pwd')) if (/^[a-zA-Z0-9]{4}$/.test(pwd)) codes.add(pwd);
    for (const code of nearby.matchAll(/(?:提取码|访问码|密码|提取碼|pwd)\s*[:：=]?\s*([a-z0-9]{4})(?![a-z0-9])/gi)) codes.add(code[1]);
    map.set(key,codes);
  }
  const links = [...map].slice(0,30).map(([url,codes])=>({url,...(codes.size===1?{pwd:[...codes][0]}:{}),codeStatus:codes.size>1?'冲突，回看来源':codes.size?'已提取，未核验':'未提供'}));
  return {links,total:map.size,omitted:map.size-links.length,note:'仅解析百度网盘格式。用网盘插件 inspect_share 确认分享、提取码和实际文件。'};
}

function detectEpisode(name) {
  const pair = name.match(/(?:^|[^a-z0-9])S(\d{1,2})[ ._-]*E(?:P)?(\d{1,4})(?!\d)/i) || name.match(/S(\d{1,2})E(\d{1,4})(?!\d)/i);
  if (pair) return {season:+pair[1],episode:+pair[2]};
  const season=name.match(/第\s*(\d{1,2})\s*季|S(\d{1,2})(?!\d)/i);
  const episode=name.match(/第\s*(\d{1,4})\s*[集话話]|(?:^|[^A-Za-z])EP?(\d{1,4})(?!\d)|^(\d{1,3})$/i);
  return {season:season?+(season[1]||season[2]):null,episode:episode?+(episode[1]||episode[2]||episode[3]):null};
}
// Split widely separated cuts before the first comparison. If the first
// three independent references do not agree, try the remaining runs on
// either side of the middle episode. The first three files are never
// included in a second set of guesses, even if a run gets split again.
function segmentSections(rows) {
  if(rows.length<18)return [];
  const sections=[],middle=Math.floor(rows.length/2);
  for(const span of [rows.slice(1,middle),rows.slice(middle+1,-1)]){
    const pieces=Math.max(1,Math.round(span.length/26));
    for(let j=0;j<pieces;j++){
      const list=span.slice(Math.floor(span.length*j/pieces),Math.floor(span.length*(j+1)/pieces));
      if(list.length<4)continue;
      const refs=[list[0],list[Math.floor(list.length/2)],list[list.length-1]];
      sections.push({first:list[0].episode,last:list[list.length-1].episode,count:list.length,
        episodes:refs.map(v=>v.episode),fs_ids:refs.map(v=>v.id)});
    }
  }
  return sections;
}
function planSegments({dir,files}){
  valid(typeof dir==='string'&&dir.startsWith('/莹莹卫视/')&&dir.length<=900&&dir.split('/').slice(2).every(
    s=>s&&s.trim()===s&&!s.startsWith('.')&&!s.endsWith('.')&&s!=='YYTV-首尾'&&!/[\\:*?"<>|%\u0000-\u001f]/.test(s)),'请提供确切作品目录。');
  valid(Array.isArray(files)&&files.length>0&&files.length<=2000,'需要目标文件清单。');
  const groups=new Map(),seen=new Set(),excluded=[],batches=[],samples=[];
  for(const f of files){
    valid(f&&line(f.filename,245)&&!/[\\/]/.test(f.filename)&&typeof f.fs_id==='string'&&/^[1-9]\d{0,19}$/.test(f.fs_id)&&!seen.has(f.fs_id),'文件清单有重复或不完整的 ID。');
    seen.add(f.fs_id);
    if(!/\.(mp4|mkv|mov|avi|ts|webm|m4v|m2ts|wmv|flv|rmvb)$/i.test(f.filename))continue;
    const s=f.filename.normalize('NFKC').replace(/\.[^.]+$/,'');
    const {season,episode}=detectEpisode(s);
    if(!episode||season===0||/预告|特辑|花絮|番外|先导|彩蛋|trailer|sample/i.test(s)){excluded.push(f.fs_id);continue;}
    const prefix=s.split(/s\d{1,3}[ ._-]*ep?\d|第\s*\d+\s*[集话話]|(?:^|[\s_.-])ep?\d/i)[0].replace(/[\s_.-]/g,'').toLowerCase();
    const group=(/^\d+$/.test(s)?'':prefix)+'#'+(season||1);
    if(!groups.has(group))groups.set(group,[]);
    groups.get(group).push({episode,id:f.fs_id,season:season||1});
  }
  for(const list of groups.values()){
    list.sort((a,b)=>a.episode-b.episode);
    const uniqueRows=list.filter((v,i,a)=>v.episode!==a[i-1]?.episode&&v.episode!==a[i+1]?.episode);
    for(const f of list)if(!uniqueRows.includes(f))excluded.push(f.id);
    const runs=[];
    for(const entry of uniqueRows){
      const last=runs[runs.length-1];
      if(!last||entry.episode-last[last.length-1].episode>8)runs.push([entry]);
      else last.push(entry);
    }
    for(const unique of runs){
    if(unique.length>=4){
      const anchors=[unique[0],unique[Math.floor(unique.length/2)],unique[unique.length-1]];
      const ids=anchors.map(t=>t.id);
      const others=unique.filter(row=>!ids.includes(row.id));
      const pending=[];
      for(let i=0;i<others.length;){
        const batch=others.slice(i,i+(others.length-i===4?4:3));
        pending.push({season:batch[0].season,episodes:batch.map(r=>r.episode),
          args:{dir,fs_ids:batch.map(r=>r.id),neighbors:false,publish:false,season_from:ids}});
        i+=batch.length;
      }
      samples.push({season:unique[0].season,episodes:anchors.map(r=>r.episode),sections:segmentSections(unique),
        args:{dir,fs_ids:ids,neighbors:false,publish:false},pending});
    }
    for(let i=0;i<unique.length;){
      const size=unique.length-i===4?4:3;
      const next=unique.slice(i,i+size);i+=next.length;
      batches.push({season:next[0].season,episodes:next.map(f=>f.episode),
        args:{dir,fs_ids:next.map(f=>f.id),publish:false,neighbors:next.length<2&&runs.length===1}});
    }
    }
  }
  return {tool:'probe_segments',batches,samples,excluded,note:'默认只读。按连续集段先用 samples 核验三集。仅当返回 season_pattern 且无已知反例时按 pending 复用一致的部分。长剧不一致时按 sections 分段各验三集，仍不一致的部分用 batches 逐集比对。只处理已委托的作品。获准写入时使用同账号 expected_uk 和 publish=true，明确区分实测和推算。'};
}
// Only produce a selection for the Agent. The netdisk plugin owns all writes.
function planSave({delivery,title,year,existing,folder}, rows, unconfirmed) {
  const route=deliveryFor(delivery);
  if(route.action==='links') return route;
  const hold=note=>({...route,status:'hold',note});
  const name=title.trim().replace(/[<>:"/\\|?*]/g,' ').replace(/\s+/g,' ').replace(/[. ]+$/,'');
  if(!name||name==='..'||name==='.') return hold('先核实作品名。');
  valid(year===undefined || Number.isInteger(year)&&year>=1880&&year<=2200,'year 请传已核实的四位年份或省略。');
  route.subfolder=year && !name.endsWith('('+year+')') ? name+' ('+year+')' : name;
  const selected=rows.filter(eligible);
  if(!selected.length || unconfirmed.length) return hold('缺集或没有核实符合全部条件的版本。继续查证，不降级转存。');
  if(rows.length>50) return hold('分批检查，每批至多 50 个视频，防止遗漏。');
  if(selected.length>1 && (selected.some(r=>r.episode===null) ||
      new Set(selected.map(r=>r.season)).size>1 ||
      new Set(selected.map(r=>r.episode)).size!==selected.length))
    return hold('有多个版本或季集不明确。先按同一季、每集一个版本重新筛选。');
  if(existing===undefined) return {...route,status:'inspect',note:'先用 list_files 核对作品目录和已有文件，再将目标作品目录中的名称传入 existing。仅确认不存在或为空时传空数组。'};
  valid(Array.isArray(existing)&&existing.length<=200&&existing.every(n=>line(n,420)),'existing 请传网盘目标目录已核实的文件名数组。');
  if(existing.length>=200) return hold('目录可能被截断，核实完整清单后再处理。');
  const key=n=>n.normalize('NFKC').trim().toLowerCase();
  const known=new Set(existing.map(key)), planned=new Map(), skipped=[];
  for(const file of selected){
    if(known.has(key(file.name))) { skipped.push(file.name); continue; }
    const conflict=existing.some(n=>{
      if(!/\.(mkv|mp4|m4v|mov|ts|m2ts|avi|wmv|flv|webm|rmvb)$/i.test(n)) return false;
      const other=detectEpisode(n.replace(/\.[^.]+$/,''));
      return file.episode===null || other.episode===null ||
        file.episode===other.episode && (file.season===null || other.season===null || other.season===file.season);
    });
    if(conflict) return hold('目标目录可能已有同一集或电影的其它版本。核对并剔除重复项后再筛选。');
    for(const item of [file,...file.sidecars]){
      if(known.has(key(item.name))) return hold('目标已有同名外挂字幕，先确认版本。');
      if(!item.fs_id || !/^[1-9]\d*$/.test(item.fs_id)) return hold('必须先从同一分享取得视频与配套字幕的精确文件 ID。');
      if(planned.has(key(item.name))) return hold('候选文件同名，请先核实版本。');
      planned.set(key(item.name),item.fs_id);
    }
  }
  if(!planned.size) return {...route,status:'skip',skipped,note:'目标已有同名文件，不重复转存。核对已有版本后报告。'};
  const target={target_dir:route.target_dir,subfolder:route.subfolder,ondup:route.ondup};
  if(typeof folder==='string'&&folder.startsWith('/')&&!folder.includes('\\')&&!folder.split('/').includes('..'))target.path=folder;
  // Keep the video with its own sidecars. One video per call gives the
  // post-save verifier its full time budget, even on a long series.
  const batches=selected.filter(f=>planned.has(key(f.name))).map(f=>({...target,
    fs_ids:[f,...f.sidecars].map(x=>planned.get(key(x.name)))}));
  if(batches.length>=4)for(const part of batches)part.defer_segments=true;
  return {...route,status:'ready',skipped,selection:{...target,fs_ids:[...planned.values()]},batches,
    note:'尚未保存。按 batches 逐项补上相同分享的 url、path 和必要提取码交给 transfer_share，检查 subtitle_check、剧集的 skip_check，再用 list_files 回读。勿重复发送 selection。'};
}
function eligible(row) {
  return row.status==='清单符合' || (row.status==='仅标注' &&
    (row.subtitleEvidence==='zh_visible'||row.subtitles==='any'&&row.audioLanguage==='mandarin') &&
    row.notes.length===1 && row.notes[0]==='画质仅文件名标注');
}
function frameEvidence(f,previewOnly) {
  const p=f.subtitleProbe;
  if(p===undefined)return 'unchecked';
  valid(p&&p.method==='windows_ocr_v1'&&['share_preview','netdisk'].includes(p.source)&&
    p.name===f.name&&!!f.fs_id&&p.fs_id===f.fs_id,'抽帧证据与本视频不匹配，请重新核验。');
  valid(['zh_visible','inconclusive','unavailable'].includes(p.status)&&
    [p.distinct,p.matched,p.sampled].every(n=>Number.isInteger(n)&&n>=0&&n<=48)&&
    p.distinct<=p.matched&&p.matched<=p.sampled&&Array.isArray(p.times)&&
    p.times.length===Math.min(12,p.distinct)&&
    p.times.every((s,i)=>Number.isFinite(s)&&s>=0&&s<=86400&&(!i||s-p.times[i-1]>=1.58)),
    '抽帧统计不一致，请保留原始核验结果。');
  if(previewOnly&&p.source!=='share_preview')return 'wrong_source';
  if(p.status==='zh_visible') {
    valid(p.sampled>=3&&p.distinct>=2&&p.times.at(-1)-p.times[0]>=2.99,'画面证据不足，请复验。');
  }
  return p.status;
}
function screenFiles({title,aliases=[],quality=FILM_DEFAULTS.quality,audioLanguage='unknown',subtitles:preference=FILM_DEFAULTS.subtitles,folder='',season,episodes=[],files,delivery,year,existing,verifyBeforeTransfer=false}) {
  valid(typeof verifyBeforeTransfer==='boolean','先验再存须为布尔值。');
  const norm = s=>s.normalize('NFKC').toLowerCase().replace(/[\p{P}\p{Z}\s]/gu,'');
  valid(Array.isArray(aliases) && aliases.length<=2 && [title,...aliases].every(s=>line(s,100)&&norm(s)), '请传入片名和最多两个别名。');
  valid(['any','4k','1080p'].includes(quality),'请按说明选择画质。');
  const defaultRule=subtitleRule(audioLanguage,preference);
  valid(folder==='' || line(folder,400),'目录名称无效。');
  valid(season===undefined || Number.isInteger(season) && season>=0 && season<=99,'季数应为 0–99 的整数。');
  valid(Array.isArray(episodes) && episodes.length<=300 && episodes.every(e=>Number.isInteger(e)&&e>=0&&e<=9999),'请提供最多 300 个有效集号。');
  valid(Array.isArray(files) && files.length>0 && files.length<=500,'请传入同一目录的 1 至 500 个文件。');
  const titles=[title,...aliases].map(norm);
  const ids=new Set(), video=[], subs=[];
  for (const f of files) {
    valid(f && line(f.name,420) && !/[\\/]/.test(f.name),'将目录放到 folder，只在 name 中传文件名。');
    if(f.fs_id!==undefined) {
      valid(line(f.fs_id,80)&&/^\d+$/.test(f.fs_id)&&!ids.has(f.fs_id),'fs_id 必须是未重复的十进制字符串，请核对原始清单。');
      ids.add(f.fs_id);
    }
    valid(f.height===undefined || Number.isInteger(f.height) && f.height>=1 && f.height<=16384,'height 仅填写真实视频高度整数。');
    valid(f.track===undefined || ['zh','other','none'].includes(f.track),'track 只允许 zh、other 或 none。');
    if (/\.(mkv|mp4|m4v|mov|ts|m2ts|avi|wmv|flv|webm|rmvb)$/i.test(f.name)) video.push(f);
    if (/\.(ass|ssa|srt|vtt|sup)$/i.test(f.name)) subs.push(f);
  }
  const stem = s=>s.replace(/\.[^.]+$/,'').normalize('NFKC').toLowerCase();
  const chinese = /(?:中英|英中|国粤中字|中字|中文字幕|简体|繁体|简中|繁中|简繁|繁简|双语中|(?:^|[._ -])(?:zh(?:[-_](?:cn|tw|hans|hant))?|chs|cht|chi|zho)(?![a-z]))/i;
  const rows=video.map(f=>{
    const s=stem(f.name), reasons=[], gaps=[], labels=[];
    const audio=f.audioLanguage===undefined ? audioLanguage : f.audioLanguage;
    const subtitles=subtitleRule(audio,preference);
    const {episode,season:sn}=detectEpisode(s);
    const hit=t=>norm(s).includes(t);
    if(!titles.some(hit)) {
      const generic=/^(?:s\d{1,2}[._ -]*)?(?:e(?:p)?|第)?\d{1,4}(?:[话集話]|[._ -]|$)/i.test(s);
      if(!generic || !titles.some(t=>norm(folder).includes(t))) gaps.push('片名待核');
    } else if(titles.filter(hit).every(t=>/^(?!(?:4k|2160p|1080p|720p|19\d\d|20\d\d))\d/.test(norm(s).split(t)[1]))) {
      gaps.push('核对续作或年份');
    }
    if(/(?:e(?:p)?|第)\d{1,4}(?:集)?\s*[-~至]\s*(?:e(?:p)?|第)?\d/i.test(s)) gaps.push('多集文件需核对范围');
    if(/预告|花絮|样片|广告|加群|加微|(?:^|[^a-z])(sample|trailer)(?![a-z])/i.test(s)) reasons.push('疑似非正片');
    if(season!==undefined) {
      if(sn===null) gaps.push('季号待核');
      else if(sn!==season) reasons.push('季号不符');
    }
    if(episodes.length) {
      if(episode===null) gaps.push('集号待核');
      else if(!episodes.includes(episode)) reasons.push('指定集数之外');
    }
    const q4=/(?:^|[^0-9])(?:4k|2160p?|3840x2160|4096x2160)(?!\d)/i.test(s);
    const q1=/(?:^|[^0-9])1080p?(?!\d)/i.test(s);
    const low=/(?:^|[^0-9])(?:720|540|480|360)p(?!\d)/i.test(s);
    const h=f.height, want=quality==='4k'?2160:quality==='1080p'?1080:0;
    if(want) {
      if(h!==undefined && h!==want) reasons.push('实测高度不符');
      if((want===2160?q1:q4)||low||/非4k|假4k|伪4k|升频4k/i.test(s)&&want===2160) reasons.push('画质标注冲突');
      if(h===undefined) {
        if(want===2160?q4:q1) labels.push('画质仅文件名标注');
        else gaps.push('画质未知');
      }
    }
    const side=subs.filter(t=>{
      const n=stem(t.name);
      return n===s || n.startsWith(s) && /^(?:[._ -](?:zh|cn|hans|hant|tw|简体|繁体|简中|繁中|中英|双语|chs|cht|chi|zho|eng|en|jpn|ja|forced|default|sdh))+$/i.test(n.slice(s.length));
    });
    const sideMatch=side.filter(t=>subtitles!=='zh'||chinese.test(t.name));
    const subtitleEvidence=frameEvidence(f,verifyBeforeTransfer);
    const visible=subtitleEvidence==='zh_visible';
    if(verifyBeforeTransfer&&!visible)gaps.push('转存前未验到足够中文对白');
    if(subtitles!=='any'||verifyBeforeTransfer) {
      const negative=/无字幕|无字版?|无中[文]?字|无中文|生肉|no[ ._-]?sub/.test(s);
      const label=!negative && (chinese.test(s) || subtitles==='required' && /内封字幕|内嵌字幕|带字幕|双语字幕|英文字幕|英字|字幕版/.test(s));
      const track=f.track==='zh'||subtitles==='required'&&f.track==='other';
      if(!visible&&!track && !sideMatch.length&&subtitles!=='any') {
        if(negative) reasons.push('未见要求的字幕');
        else if(f.subtitleProbe)gaps.push('画面字幕证据不足');
        else if(label) labels.push('字幕仅文件名标注');
        else gaps.push('字幕待核');
      }
      if(negative&&(track||visible||sideMatch.length)) gaps.push('字幕证据冲突');
    }
    return {name:f.name,fs_id:f.fs_id,season:sn,episode,audioLanguage:audio,subtitles,subtitleEvidence,
      status:reasons.length?'排除':gaps.length?'待核':labels.length?'仅标注':'清单符合',
      notes:[...reasons,...gaps,...labels],sidecars:sideMatch.map(t=>({name:t.name,fs_id:t.fs_id}))};
  });
  const candidates=rows.filter(x=>x.status!=='排除');
  const covered=new Set(candidates.filter(eligible).map(x=>x.episode));
  const counts=new Map();
  for(const x of candidates) if(x.episode!==null){
    const k='S'+(x.season??'?')+'E'+x.episode;
    counts.set(k,(counts.get(k)||0)+1);
  }
  const priority=['清单符合','仅标注','待核','排除'];
  rows.sort((a,b)=>priority.indexOf(a.status)-priority.indexOf(b.status)||(a.episode??99999)-(b.episode??99999));
  const unconfirmedEpisodes=[...new Set(episodes)].filter(e=>!covered.has(e));
  const route=planSave({delivery,title,year,existing,folder},rows,unconfirmedEpisodes);
  if(verifyBeforeTransfer&&route.status==='ready'&&candidates.some(r=>!eligible(r))) {
    delete route.selection; delete route.batches;
    route.status='hold';route.note='严格预验还有待核视频，整批暂不转存。';
  }
  return {criteria:{quality,audioLanguage,subtitles:defaultRule,verifyBeforeTransfer},delivery:route,
    counts:Object.fromEntries(priority.map(k=>[k,rows.filter(x=>x.status===k).length])),
    ignored:files.length-video.length-subs.length,unconfirmedEpisodes,
    multipleVersions:[...counts].filter(([,n])=>n>1).map(([k])=>k),
    items:rows.slice(0,50),omitted:Math.max(0,rows.length-50),
    note:'仅标注指文件名信息，zh_visible 指抽样画面有多句中文，不保证全片覆盖或翻译质量。字幕轨、画面字幕和原片分辨率分别判断。未执行写入。'};
}

// Accept only the artwork host and roles used by the TV client. Never trust
// content-type, a remote extension, or a host-returned path on its own.
async function yyStageAsset(callId, deposit, stem, role, url, local=false) {
  const limit = (role==='logo'?2:6) * 1024 * 1024;
  const isLogo = role === 'logo';
  const ext = isLogo ? '.png' : '.jpg';
  if ((!local && (!deposit || typeof deposit.token !== 'string' || !deposit.token)) ||
      typeof stem !== 'string' || !/^[A-Za-z0-9][A-Za-z0-9_-]{0,23}$/.test(stem) ||
      !(isLogo || role === 'poster' || role === 'backdrop') ||
      typeof url !== 'string' || !/^https:\/\/image\.tmdb\.org\/t\/p\/(?:w500|w780|w1280|original)\/[A-Za-z0-9]{1,128}\.(?:jpg|png)$/.test(url) ||
      !url.endsWith(ext)) throw Error('素材地址、用途或保存位置不正确。');
  const suffix = Date.now().toString(36) + '-' + Math.floor(Math.random() * 4294967296).toString(36);
  // A locally collected public image must have the exact basename from
  // the matched listing. No caller-supplied paths or remote hosts.
  const filename = local ? url.split('/').pop() : stem + '-' + role + '-' + suffix + ext;
  let bytes;
  if (!local) {
    let r;
    try {
      r = await cindy.fetch({callId, method: 'GET', url, as: 'file', timeoutMs: 25000,
        saveTo: {token: deposit.token, filename}});
    } catch (_) { throw Error('素材下载失败，请使用本次找片已收集的原图。'); }
    if (!r || r.ok !== true || r.status !== 200 || !r.file || r.file.file_name !== filename)
      throw Error('图片未下载，按已核实的图片名补齐。');
    bytes = r.file.bytes;
    if (!Number.isInteger(bytes) || bytes < 32 || bytes > limit)
      throw Error('图片大小不符合要求，片名图最多 2 MiB，海报和横幅最多 6 MiB。');
  }
  const local_path = 'yy-art/' + filename;
  let data;
  try { data = await cindy.fs({op:'read', root:'workdir', path:local_path, encoding:'base64', callId}); }
  catch (_) { throw Error('没有读到对应的图片。'); }
  if (local) bytes = data?.bytes;
  if (!Number.isInteger(bytes) || bytes < 32 || bytes > limit)
    throw Error('未找到有效原图，片名图最多 2 MiB，海报和横幅最多 6 MiB。');
  const b64 = data && data.content;
  const pad = (3 - bytes % 3) % 3;
  if (!data || data.ok !== true || data.bytes !== bytes || typeof b64 !== 'string' ||
      b64.length !== 4 * Math.ceil(bytes / 3) || /[^A-Za-z0-9+/=]/.test(b64) ||
      b64.indexOf('=') !== (pad ? b64.length - pad : -1) || (pad === 2 && !b64.endsWith('==')))
    throw Error('图片回读不完整，请重新下载。');

  // Read selected bytes in place. No Buffer, atob or large decoded file copy.
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  function invalid() { throw Error('图片格式、尺寸或比例不符合用途。'); }
  if (pad && (alphabet.indexOf(b64[b64.length-pad-1]) & (pad === 2 ? 15 : 3))) invalid();
  function byte(i) {
    if (i < 0 || i >= bytes) invalid();
    const shift = i % 3;
    const p = Math.floor(i / 3) * 4 + shift;
    return ((alphabet.indexOf(b64[p]) << 6 | alphabet.indexOf(b64[p+1])) >>> (4 - 2*shift)) & 255;
  }
  function word(i) { return byte(i)*256 + byte(i+1); }
  function u32(i) { return word(i)*65536 + word(i+2); }
  let width, height;
  if (isLogo) {
    if (bytes < 58 || u32(0) !== 0x89504e47 || u32(4) !== 0x0d0a1a0a ||
        u32(8) !== 13 || u32(12) !== 0x49484452 || u32(bytes-12) !== 0 ||
        u32(bytes-8) !== 0x49454e44 || u32(bytes-4) !== 0xae426082) invalid();
    width = u32(16); height = u32(20);
    const depth = byte(24), color = byte(25);
    const depths = {0:[1,2,4,8,16], 2:[8,16], 3:[1,2,4,8], 4:[8,16], 6:[8,16]};
    if (![3,4,6].includes(color) || !depths[color] || !depths[color].includes(depth) || byte(26) || byte(27) || byte(28)>1) invalid();
    // IHDR CRC covers the type and 13 bytes including the two dimensions.
    let crc = -1;
    for (let i = 12; i < 29; i++) {
      crc ^= byte(i);
      for (let bit = 0; bit < 8; bit++) crc = (crc >>> 1) ^ ((crc & 1) ? 0xedb88320 : 0);
    }
    if ((~crc >>> 0) !== u32(29)) invalid();
    let p = 33, chunks = 0, imageBytes = 0, transparent = color === 4 || color === 6;
    while (p < bytes-12) {
      const length = u32(p), type = u32(p+4);
      if (++chunks > 4096 || p+12+length > bytes-12 || type === 0x49484452 || type === 0x49454e44) invalid();
      if (type === 0x74524e53 && length && color===3) transparent=true;
      if (type === 0x49444154) imageBytes += length;
      p += length + 12;
    }
    if (p !== bytes-12 || !imageBytes || !transparent || width*height>8388608) invalid();
  } else {
    if (word(0) !== 0xffd8 || word(bytes-2) !== 0xffd9) invalid();
    let p = 2, scan = false;
    const end = Math.min(bytes-2, 128 * 1024);
    while (p < end) {
      if (byte(p++) !== 0xff) invalid();
      while (p < end && byte(p) === 0xff) p++;
      const marker = byte(p++), size = word(p);
      if (size < 2 || p+size > end) invalid();
      if (marker === 0xc0 || marker === 0xc1 || marker === 0xc2) {
        const channels = byte(p+7);
        if (width !== undefined || byte(p+2) !== 8 || ![1,3,4].includes(channels) || size !== 8+3*channels) invalid();
        height = word(p+3); width = word(p+5);
      } else if (marker === 0xda) {
        const channels = byte(p+2);
        if (!width || channels < 1 || channels > 4 || size !== 6+2*channels || p+size >= bytes-2) invalid();
        scan = true;
        break;
      } else if (!(marker >= 0xe0 && marker <= 0xef) && ![0xc4,0xdb,0xdd,0xfe].includes(marker)) invalid();
      p += size;
    }
    if (!scan) invalid();
  }
  const ratio = width / height;
  if (!(width >= 10 && height >= 10 && width <= 8192 && height <= 8192 && width * height <= 32000000) ||
      (role === 'poster' && (ratio < 0.4 || ratio > 0.9)) ||
      (role === 'backdrop' && (ratio < 1.2 || ratio > 3.2))) invalid();
  return {local_path, filename: role + ext, bytes, width, height};
}

// Library enrichment. Only the verified public title is sent to search.
// Drive filenames stay in this call. The netdisk plugin owns uploads and account checks.
const yyOrigin='https://www.themoviedb.org/';
const yyNames={poster:'poster.jpg',backdrop:'backdrop.jpg',logo:'logo.png',tags:'yingying.json'};
const yyNorm=v=>String(v).normalize('NFKC').trim().replace(/\s+/g,' ').toLowerCase();
function yyInput(a) {
  const title=a.title,year=String(a.year);
  valid(line(title,90)&&title===title.trim()&&/^[\p{L}\p{N}\p{M} .·！!，、,：:（）()《》&’'-]+$/u.test(title)&&
    !/(?:https?:|access.token|secret.key|[a-zA-Z0-9_]{27,}|^\.{1,2}$)/i.test(title),'只传公开片名，不能含网址、路径或凭据。');
  valid(/^\d{4}$/.test(year)&&+year>=1880&&+year<=2200,'请提供已核实的首映年份。');
  valid(!a.tmdb||/^(tv|movie)\/[1-9][0-9]{0,9}$/.test(a.tmdb),'作品编号必须为 tv/数字 或 movie/数字。');
  return {title,year};
}
function yyDirectory(list,title,year) {
  valid(list&&list.exists===true&&typeof list.dir==='string'&&Array.isArray(list.items)&&
    list.items.length>0&&list.items.length<200&&list.total_count===list.items.length,'只处理已存在、非空且完整回读的作品目录，遇分页或截断先停止。');
  const parts=list.dir.split('/'),leaf=parts.pop();
  valid(parts.length>=2&&parts.length<=4&&parts[0]===''&&parts[1]==='莹莹卫视'&&
    parts.slice(2).every(s=>/^(?:剧集|电视剧|电影|影视|动画|动漫|国漫|番剧|国产剧|韩剧|美剧|日剧|综艺|纪录片|TV|Anime|Movies)$/i.test(s)),'仅允许莹莹卫视片库下的作品目录。');
  const suffix=leaf.match(/\s*[(（]\s*(\d{4})\s*[)）]$/);
  valid((suffix?leaf.slice(0,suffix.index):leaf).trim()===title&&(!suffix||suffix[1]===year),'作品目录的片名或年份不符。');
  let hasMovie=false;
  const byName=new Map();
  for(const f of list.items){
    valid(f&&line(f.filename,420)&&!/[\/\\]/.test(f.filename)&&
      (f.path===undefined||f.path===list.dir+'/'+f.filename),'目录内有无效记录。');
    const k=f.filename.toLowerCase();
    valid(!byName.has(k),'有大小写重复项，请先核对。');
    byName.set(k,f);
    if(!f.isdir&&/\.(mp4|mkv|avi|mov|ts|m4v|flv|webm|wmv|rmvb|m2ts)$/i.test(k))hasMovie=true;
  }
  valid(hasMovie,'尚未回读到正片文件，不准备写入。');
  const missing=Object.keys(yyNames).filter(key=>{
    const re=key==='tags'?/^yingying\.json$/:new RegExp('^'+key+'\\.(?:jpe?g|png|webp)$');
    return ![...byName.keys()].some(n=>re.test(n));
  });
  return {byName,missing,target:list.dir};
}
async function yyPage(url,callId){
  let r;
  try{r=await cindy.fetch({url,callId,method:'GET',as:'text',timeoutMs:11000});}catch(_){}
  const detail=!r?.ok?'未取到公开信息':r.status!==200?'HTTP '+Number(r.status):'响应不完整';
  valid(r&&r.ok&&r.status===200&&!r.truncated&&typeof r.body==='string'&&r.body.length<3500000,
    '资料页暂不可用（'+detail+'），保留现有文件。');
  return r.body;
}
function yySelect(html,title,year){
  const ids=new Set();
  for(const raw of html.split('class="comp:media-card ').slice(1)){
    const card=raw.slice(0,12000);
    const id=card.match(/href="\/((?:movie|tv)\/\d+)(?=[-?"])/)?.[1];
    const label=card.match(/<h2\b[^>]*>\s*<span>([^<]+)<\/span>/)?.[1];
    const date=card.match(/class="release_date[^"]*">\s*(\d{4})/)?.[1];
    if(id&&label&&yyNorm(label.replace(/&amp;/g,'&'))===yyNorm(title)&&date===year)ids.add(id);
  }
  valid(ids.size===1,'同名或无精确匹配，请核实作品编号后再补图。');
  return [...ids][0];
}
function yyFacts(html,id,title,year){
  const hits=[];
  for(const m of html.matchAll(/<script\b[^>]*type=["']application\/ld\+json["'][^>]*>([\s\S]*?)<\/script>/gi)){
    try{
      const f=JSON.parse(m[1]);
      if(f&&f['@type']===(id.startsWith('movie/')?'Movie':'TVSeries')&&yyNorm(f.name)===yyNorm(title))hits.push(f);
    }catch(_){}
  }
  const pageYear=html.match(/<title>[^<]*?\([^()]*?(\d{4})\)\s/)?.[1];
  const f=hits[0],date=String(f?.startDate||f?.datePublished||'').match(/^(\d{4})/)?.[1];
  valid(hits.length===1&&(pageYear||date)===year&&(!date||date===year),
    '详情页片名、年份或类型不符，未采用候选图片。');
  const country=JSON.stringify(f.countryOfOrigin||'');
  const alias={'Animation':'动画','Sci-Fi & Fantasy':'奇幻','Action & Adventure':'冒险','Drama':'剧情',
    'Comedy':'喜剧','Mystery':'悬疑','Romance':'爱情','Fantasy':'奇幻','Action':'动作','Crime':'犯罪',
    'Documentary':'纪录片','Family':'家庭','War & Politics':'战争','Kids':'儿童','Reality':'真人秀',
    'Thriller':'惊悚','Adventure':'冒险','Science Fiction':'科幻','History':'历史','Music':'音乐'};
  const labels=(Array.isArray(f.genre)?f.genre:[f.genre]).filter(s=>typeof s==='string')
    .map(t=>Object.prototype.hasOwnProperty.call(alias,t)?alias[t]:t).filter(s=>/^[\u3400-\u9fff]{1,10}$/.test(s)&&!['动漫','电影','剧集'].includes(s));
  const anime=labels.includes('动画')||labels.includes('国漫');
  const kind=(anime?'动漫':id.startsWith('movie/')?'电影':'剧集');
  if(anime&&/"(?:CN|China|中国|中国大陆)"/.test(country))labels.unshift('国漫');
  const tags=[...new Set(labels.filter(t=>t!=='动画'))].slice(0,6);
  const poster=String(f.image||'').match(/^https:\/\/(?:image\.tmdb\.org|media\.themoviedb\.org)\/t\/p\/[a-z0-9_]+\/([A-Za-z0-9]+\.jpg)$/i)?.[1];
  const bg=html.match(/background-image:\s*url\(['"]https:\/\/media\.themoviedb\.org\/t\/p\/w1920_and_h800_multi_faces\/([A-Za-z0-9]+\.jpg)['"]\)/)?.[1];
  return {meta:{schema:1,title,year,kind,tags,source:yyOrigin+id},images:{
    poster:poster?'https://image.tmdb.org/t/p/w500/'+poster:null,
    backdrop:bg?'https://image.tmdb.org/t/p/w1280/'+bg:null
  }};
}
function yyLogo(html){
  const pool=[];
  for(const m of html.matchAll(/<[^<>]{0,500}data-image-kind="title_logo"[^<>]{1,1350}>/g)){
    const url=m[0].match(/data-image-url="(https:\/\/image\.tmdb\.org\/t\/p\/original\/[A-Za-z0-9]+\.png)"/)?.[1];
    const lang=m[0].match(/data-language="([^"]{0,12})"/)?.[1]?.toLowerCase();
    const w=Number(m[0].match(/data-image-width="(\d+)"/)?.[1]);
    const h=Number(m[0].match(/data-image-height="(\d+)"/)?.[1]);
    if(!url||!w||!h||w>8192||h>8192||w*h>8388608)continue;
    const rank=['zh-cn','zh-hans','zh','zh-tw','zh-hant','zh-hk','en','en-us',''].indexOf(lang);
    if(rank>=0)pool.push({url,rank,width:w});
  }
  return pool.sort((a,b)=>a.rank-b.rank||b.width-a.width)[0]?.url||null;
}
async function yyStageTags(callId,stem,meta){
  const path='yy-art/'+stem+'-'+Date.now().toString(36)+'-'+Math.random().toString(36).slice(2,10)+'.json';
  const content=JSON.stringify(meta,null,2)+'\n';
  const r=await cindy.fs({op:'write',root:'workdir',path,content,callId});
  valid(r&&r.ok&&r.bytes>0&&r.bytes<=16384,'标签写入未完成。');
  const check=await cindy.fs({op:'read',root:'workdir',path,callId});
  valid(check&&check.ok&&check.content===content,'标签未通过本地回读。');
  return {local_path:path,filename:'yingying.json',bytes:r.bytes};
}
// Use only the public fields from the exact title and year when a task
// has already gathered the images. Treat all markup as inert text.
async function yyPublicCopy(id,callId) {
  const path='yy-art/'+id.replace('/','-')+'.json';
  let doc;
  try {
    const r=await cindy.fs({op:'read',root:'workdir',path,callId});
    if(r?.ok&&r.bytes>0&&r.bytes<=262144)doc=JSON.parse(r.content);
  } catch (_) {}
  valid(doc&&doc.id===id&&typeof doc.details==='string'&&
    (doc.logos===undefined||typeof doc.logos==='string'),'未找到本次找片核实的作品信息。');
  return doc;
}
async function yyLibrary(a,callId){
  const {title,year}=yyInput(a);
  const mode=a.mode||'preview';
  valid(['preview','stage','verify'].includes(mode),'未知的片库操作。');
  if(a.delivery==='links')return {status:'links',uploads:[],note:'只给链接，跳过补图和标签。'};
  const dir=(mode!=='preview'||a.listing)?yyDirectory(a.listing,title,year):null;
  if(mode==='verify'){
    valid(Array.isArray(a.expected)&&a.expected.length>=1&&a.expected.length<=4,'请提供准备阶段返回的预期文件名与字节数。');
    const verified=[],unverified=[];
    for(const e of a.expected){
      valid(e&&Object.values(yyNames).includes(e.filename)&&Number.isInteger(e.bytes)&&e.bytes>0&&e.bytes<=6291456,'核验清单格式不正确。');
      const f=dir.byName.get(e.filename);
      (f&&!f.isdir&&f.filename===e.filename&&Number(f.size)===e.bytes?verified:unverified).push(e.filename);
    }
    return {status:unverified.length?'partial':'verified',target_dir:dir.target,verified,unverified,missing:dir.missing};
  }
  const wants=(dir?dir.missing:Object.keys(yyNames)).filter(k=>k!=='logo'||a.include_logo!==false);
  if(!wants.length)return {status:'complete',uploads:[],missing:[],note:'已存在相应文件，不覆盖。'};
  const local=a.local_art===true;
  if(!local&&mode==='stage'&&wants.some(k=>k!=='tags'))valid(a.save_deposit?.token&&a.save_deposit.dir_name==='yy-art',
    '请通过 ghost_call 顶层 save_dir 交付当前工作目录的 yy-art 子目录。');
  let id=a.tmdb,meta,images={};
  try{
    if(!local&&!id)id=yySelect(await yyPage(yyOrigin+'search?language=zh-CN&query='+encodeURIComponent(title),callId),title,year);
    valid(/^(?:tv|movie)\/[1-9]\d{0,9}$/.test(id),'未能确认作品编号。');
    const copy=local?await yyPublicCopy(id,callId):null;
    const details=local?copy.details:await yyPage(yyOrigin+id+'?language=zh-CN',callId);
    ({meta,images}=yyFacts(details,id,title,year));
    if(copy&&wants.includes('logo'))images.logo=yyLogo(copy.logos||'');
  }catch(e){
    return {status:'hold',reason:e.message,uploads:[],missing:wants};
  }
  const problems=[];
  if(!local&&wants.includes('logo')&&!images.logo){
    try{images.logo=yyLogo(await yyPage(yyOrigin+id+'/images/logos?language=zh-CN',callId));}catch(_){}
  }
  if(mode==='preview')return {status:'preview',meta,images,missing:wants,uploads:[]};
  const uploads=[],expected=[],stem=id.replace('/','-');
  for(const role of wants){
    if(role!=='tags'&&!images[role]){problems.push({role,reason:'没有可核实的对应图片'});continue;}
    try{
      const file=role==='tags'?await yyStageTags(callId,stem,meta):
        await yyStageAsset(callId,a.save_deposit,stem,role,images[role],local);
      const {local_path,filename,bytes}=file;
      uploads.push({local_path,filename,target_dir:dir.target});
      expected.push({filename,bytes});
    }catch(err){problems.push({role,reason:role==='tags'?'本地标签写入或回读失败':err.message});}
  }
  return {status:uploads.length?'staged':'hold',meta,uploads,expected,problems,
    pendingImages:Object.fromEntries(problems.filter(p=>images[p.role]).map(p=>[p.role,images[p.role]])),
    note:'仅准备了本地文件。请通过百度网盘 upload_file 逐项补缺，按账号、目标目录、文件名和大小回读核实。'};
}

cindy.onHostMessage(async msg=>{
  if(msg.type!=='tool-call') return;
  const base={type:'tool-result',callId:msg.callId};
  let result;
  try{
    valid(msg.args && typeof msg.args==='object','缺少参数，请按插件说明填写。');
    if(msg.tool==='find_film') result=await searchFilm(msg.args,msg.callId);
    else if(msg.tool==='plan_segments') result=planSegments(msg.args);
    else if(msg.tool==='collect_shares') result=collectShares(msg.args);
    else if(msg.tool==='screen_files') {
      result=screenFiles(msg.args);
      if(['skip','ready'].includes(result.delivery?.status))result.library={tool:'prepare_library',after:'核实正片已入库后，按目录清单补海报、横幅、片名 Logo 和标签，上传后回读。'};
    }
    else if(msg.tool==='prepare_library') result=await yyLibrary(msg.args,msg.callId);
    else throw Error('请使用 find_film、collect_shares、screen_files、plan_segments 或 prepare_library。');
  }catch(err){
    return cindy.send({...base,ok:false,errorCode:'INVALID_INPUT',message:err.message||'格式不正确，请核对参数。'});
  }
  return cindy.send({...base,ok:true,result});
});
