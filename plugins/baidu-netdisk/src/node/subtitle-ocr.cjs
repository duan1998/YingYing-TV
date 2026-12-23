'use strict';
// Only bounded JPEG bands and an ASCII script go to the local child. Its
// stdout is private to this process. No utterance is included in an RPC.
const { spawn } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { createHash } = require('node:crypto');
const MAX_FRAMES = 48;
const SHA = '3256173f3f8bffd7df12227c68adf68025edb1832273a9530688a7bb1ed8edec';
function fail(reason) { const err = Error(reason); err.publicCode = reason; throw err; }
const system = process.env.SystemRoot || 'C:\\Windows';
const childEnv = {SystemRoot:system, WINDIR:system, PATH:path.join(system,'System32'),
  TEMP:os.tmpdir(),TMP:os.tmpdir(),USERPROFILE:os.homedir()};
const script = fs.readFileSync(path.join(__dirname,'read-lines.ps1'),'utf8');
let checked;
function decoder() {
  if (process.platform !== 'win32') fail('windows_required');
  const exe = [
    path.join(os.homedir(),'AppData','Local','YingYingTV','SubtitleKit','ffmpeg.exe'),
  ].find(p=>fs.existsSync(p));
  if(!exe)fail('decoder_unavailable');
  try {
    const st = fs.statSync(exe);
    if (!st.isFile() || st.size > 180*1024*1024) fail('decoder_unavailable');
    const key = [exe,st.size,st.mtimeMs,st.ctimeMs,st.ino].join(':');
    if (checked !== key) {
      if (createHash('sha256').update(fs.readFileSync(exe)).digest('hex') !== SHA) fail('decoder_mismatch');
      checked = key;
    }
  } catch (e) { fail(e.publicCode || 'decoder_unavailable'); }
  return exe;
}
async function run(exe,args,input,ms,limit,code) {
  if (ms < 300) fail('time_budget');
  return new Promise((resolve,reject)=>{
    const child = spawn(exe,args,{env:childEnv,windowsHide:true,stdio:['pipe','pipe','pipe'],shell:false});
    let count=0,parts=[],failure='';
    const stop=why=>{failure=why;child.kill();};
    const timer=setTimeout(()=>stop('time_budget'),ms);
    child.stdout.on('data',b=>{
      count+=b.length;
      if(count<=limit)parts.push(b); else stop('output_limit');
    });
    child.stderr.resume();
    child.on('error',()=>{failure=code;});
    child.stdin.on('error',()=>{});
    child.on('close',status=>{
      clearTimeout(timer);
      if(failure||status!==0) return reject(Object.assign(Error(code),{publicCode:failure||(status===42?'language_unavailable':code)}));
      resolve(Buffer.concat(parts));
    });
    child.stdin.end(input);
  });
}
// Restrict the decoded dimensions before handing images to GDI+/WinRT.
function validateJpeg(buf) {
  if(buf.length<128||buf.length>220000||buf.readUInt16BE(0)!==0xffd8||buf.readUInt16BE(buf.length-2)!==0xffd9) fail('bad_image');
  let dims=null;
  for(let i=2;i+9<buf.length;) {
    if(buf[i++]!==0xff)fail('bad_image');
    const marker=buf[i++],len=buf.readUInt16BE(i);
    if(len<2||i+len>buf.length)fail('bad_image');
    if(marker===0xda)break;
    if(marker===0xc0||marker===0xc2) {
      const h=buf.readUInt16BE(i+3),w=buf.readUInt16BE(i+5);
      if(dims||w<240||w>2048||h<48||h>720||h/w<0.06||h/w>0.42)fail('bad_image');
      dims=w+'x'+h;
    }
    i+=len;
  }
  if(!dims)fail('bad_image');
  return dims;
}
function checkFrames(packet) {
  if (!packet||typeof packet.name!=='string'||!/^([^/\\\p{Cc}\p{Cf}]{1,240})\.(mp4|mkv|mov|avi|ts|webm|m4v|m2ts|wmv|flv|rmvb)$/iu.test(packet.name)||
     typeof packet.fs_id!=='string'||!/^[1-9]\d{0,19}$/.test(packet.fs_id)||
     !Array.isArray(packet.frames)||packet.frames.length<1||packet.frames.length>MAX_FRAMES) fail('bad_packet');
  let last=-1,dim='',size=0;
  const seen=new Set(),frames=[];
  for(const f of packet.frames) {
    if(!f||!Number.isFinite(f.at)||f.at<0||f.at>86400||f.at<=last||typeof f.jpeg!=='string'||
        f.jpeg.length>300000||!/^[A-Za-z0-9+/]+={0,2}$/.test(f.jpeg)||(size+=f.jpeg.length)>6800000)fail('bad_packet');
    last=f.at;
    const d=validateJpeg(Buffer.from(f.jpeg,'base64'));
    if(dim&&d!==dim)fail('mixed_frames');
    dim=d;
    if(seen.has(f.jpeg))continue;
    seen.add(f.jpeg);frames.push({at:f.at,jpeg:f.jpeg});
  }
  return frames;
}
const meta=/剧名|电视剧|集数|剧集|电影名|片名|字幕组|字幕社|字幕网|压制|调校|校对|时间轴|片源|资源群|翻译[:：]|仅供|禁止|严禁|请勿|转载|交流学习|片头|片尾|版权所有|出品|制片|发行|导演|主演|编剧|监制|企划|片长|本片|特别鸣谢|第[零一二三四五六七八九十百\d]+[集季话]|片段|上集回顾|前情提要|剧情回顾|[0-9]{2,4}年|[0-9]+月[0-9日四曰]|[0-9]+点[0-9]+分|广告|试看|客户端下载|关注我们|公众号|加群|网盘|取码|版权|请支持正版|[.．]com|www[.．]|https?/iu;
// The Windows Chinese recognizer can transcribe Hangul production credits
// as CJK glyphs. Look for Chinese dialogue grammar in each changing cue,
// then require independent support across cues. Prefer an uncertain result
// to counting arbitrary Han-looking shapes, names or dates.
function linguisticWeight(t) {
  if(/[丿乀乁亅乚丶冂阝彐灬讠纟氵扌艹亻忄刂卩丨]/u.test(t))return 0;
  const core=new Set(t.match(/[我你您妳他她它們们的了吗嗎吧呢啊呀着著這这那沒没麼么誰谁哪什怎為为還还別别會会說说讓让從从给給]/gu)||[]);
  const grammar=new Set(t.match(/[不在是有都要把就被能過过跟比又到得只也很真再可請请如果已經经才或應应但因敢想知道看來来出需該该聽听問问]/gu)||[]);
  const phrase=/(怎[么麼]|[没沒]有|可以|真的|到底|[现現]在|但是|[為为]什|起[来來]|好像|[时時]候|这里|這裡|还是|還是|不是|[沒没]事|一下|知道|[发發]生|警察|[對对]不起|谢谢|謝謝|收到|早上|[马馬]上|快[点點]|一定|[万萬]一|小心|等等|[明昨今]天|不用|不[会會]|好了|[刚剛]才|因[为為]|[回原][来來]|大概|看[见見]|好吧|其[实實]|另外|非常)/u.test(t);
  // A dangling modifier ending in 的 often continues as the next cue.
  // Count grammatical placement only on a complete, substantial line.
  const endsInParticle=t.length>=5&&/[的嗎吗吧呢啊呀了]$/u.test(t);
  return core.size*2+grammar.size+(phrase?3:0)+Number(endsInParticle);
}
function candidate(l) {
  const t=String(l?.text||'').normalize('NFKC').replace(/\s+/gu,'');
  const chars=t.match(/\p{Script=Han}/gu)||[];
  if(chars.length<3||chars.length>41||meta.test(t)||/[\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}]/u.test(t))return null;
  const han=chars.join('');
  const weight=linguisticWeight(han);
  if(weight<2)return null;
  const units=t.match(/[\p{L}\p{N}]/gu)?.length||0;
  if(chars.length/units<0.72||new Set(chars).size<2||/^[（(【\[]/.test(t))return null;
  if(![l.cx,l.cy,l.w,l.h].every(Number.isFinite) || Math.abs(l.cx-.5)>.125 ||
      l.cy<.20||l.cy>.95||l.w<.046||l.w>.94||l.h<.043||l.h>.34||l.w/l.h<.29)return null;
  return {han,weight,cy:l.cy,h:l.h,unit:l.w/units};
}
function similar(a,b) {
  if(a===b||a.includes(b)||b.includes(a))return true;
  const aa=Array.from(a),bb=Array.from(b);
  let costs=Array.from({length:bb.length+1},(_,k)=>k);
  for(let i=0;i<aa.length;i++) {
    const next=[i+1];
    for(let j=0;j<bb.length;j++) next.push(Math.min(next[j]+1,costs[j+1]+1,costs[j]+Number(aa[i]!==bb[j])));
    costs=next;
  }
  return costs[bb.length]<=Math.max(1,Math.floor(Math.max(aa.length,bb.length)*.30));
}
function summarize(info,frames,output,source) {
  const hits=[],unique=[],times=[];
  let sampled=0;
  for(let i=0;i<frames.length;i++) {
    const lines=output[i]?.lines;
    if(!Array.isArray(lines))continue;
    sampled++;
    const choices=lines.map(candidate).filter(Boolean);
    if(!choices.length)continue;
    hits.push({at:frames[i].at,choices});
  }
  // At least two changing lines from different moments on a consistent
  // baseline. Count only one cue per frame, even for bilingual overlays.
  let best=[];
  for(const anchor of hits.flatMap(x=>x.choices)) {
    const found=[];
    for(const f of hits) {
      const c=f.choices.find(x=>Math.abs(x.cy-anchor.cy)<=.085&&Math.max(anchor.h,x.h)/Math.min(anchor.h,x.h)<1.75&&
        Math.max(x.unit,anchor.unit)/Math.min(x.unit,anchor.unit)<1.75&&!found.some(z=>similar(z.text,x.han)||Math.abs(z.at-f.at)<1.6));
      if(c)found.push({text:c.han,at:f.at,weight:c.weight});
    }
    if(found.length>best.length||found.length===best.length&&found.reduce((s,x)=>s+x.weight,0)>best.reduce((s,x)=>s+x.weight,0))best=found;
  }
  for(const hit of best){unique.push(hit.text);times.push(Number(hit.at.toFixed(2)));}
  const strong=unique.length>=2&&times[times.length-1]-times[0]>=3&&sampled>=3&&
    best.filter(x=>x.weight>=3).length>=2;
  return {method:'windows_ocr_v1',source,fs_id:info.fs_id,name:info.name,
    status:strong?'zh_visible':sampled?'inconclusive':'unavailable',
    sampled,matched:hits.length,distinct:unique.length,times:times.slice(0,12),
    ...(sampled?{}:{reason:'ocr_unavailable'})};
}
async function recognize(packet,source,deadline=Date.now()+35000) {
  const frames=checkFrames(packet);
  if(process.platform!=='win32')fail('windows_required');
  const powershell=path.join(system,'System32','WindowsPowerShell','v1.0','powershell.exe');
  const lines=await run(powershell,['-NoLogo','-NoProfile','-NonInteractive','-Command',script],
    Buffer.from(frames.map(f=>f.jpeg).join('\n')+'\n','ascii'),Math.min(35000,deadline-Date.now()),1024*1024,'ocr_unavailable');
  const values=lines.toString('utf8').replace(/^\uFEFF/,'').trim().split(/\r?\n/);
  if(values.length!==frames.length)fail('ocr_unavailable');
  const output=values.map(line=>{try{return JSON.parse(line);}catch{return null;}});
  return summarize(packet,frames,output,source);
}
async function extractTs(bytes,start,deadline) {
  const output=await run(decoder(),['-hide_banner','-loglevel','error','-nostdin','-protocol_whitelist','pipe',
    '-max_alloc','67108864','-threads','2','-f','mpegts','-i','pipe:0','-map','0:v:0','-an','-sn','-dn',
    '-vf','fps=1/2,crop=iw:floor(ih*0.33/2)*2:0:ih-oh,scale=trunc(min(1280\\,iw)/2)*2:-2',
    '-frames:v','6','-threads','2','-q:v','3','-c:v','mjpeg','-f','image2pipe','pipe:1'],
    bytes,Math.min(9500,deadline-Date.now()),1700000,'decode_failed');
  const frames=[];
  for(let i=0;i<output.length;){
    if(output.readUInt16BE(i)!==0xffd8)fail('decode_failed');
    const end=output.indexOf(Buffer.from([255,217]),i+2);
    if(end<0)fail('decode_failed');
    frames.push({at:Number((start+1+frames.length*2).toFixed(2)),jpeg:output.subarray(i,end+2).toString('base64')});
    i=end+2;
  }
  return frames;
}
module.exports={recognize,extractTs,checkFrames,summarize,decoder,fail,run};
