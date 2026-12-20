'use strict';
const fs=require('node:fs'), path=require('node:path'), crypto=require('node:crypto');
const {spawnSync}=require('node:child_process');
const root='/莹莹卫视/', key=s=>crypto.createHash('sha256').update(s,'utf8').digest('hex').slice(0,32);
const base=path.join(process.env.LOCALAPPDATA||require('node:os').homedir(),'YingYingTV-Community');
const dir=process.env.FOLLOW_TV_STATE||path.join(base,'追剧');
const file=path.join(dir,'subscriptions.json'), lock=file+'.lock';
const minute=60000,hour=60*minute;
const validID=s=>typeof s==='string'&&/^[a-f0-9]{32}$/.test(s);
const list=a=>Array.isArray(a)&&a.length<=30&&a.every(validID)&&new Set(a).size===a.length;
function need(value,msg){if(!value) throw Error(msg)}
function load(f){return JSON.parse(fs.readFileSync(f,'utf8').replace(/^\uFEFF/,''))}
function save(db){
  const tmp=file+'.'+process.pid+'.tmp';
  fs.writeFileSync(tmp,JSON.stringify(db,null,2),{mode:0o600});
  fs.renameSync(tmp,file);
}
function read(){const db=load(file);need(db.version===1&&db.shows&&Array.isArray(db.alerts),'追剧记录格式不对，停止本轮');return db}
function atomic(fn) {
  if(fs.existsSync(lock)&&Date.now()-fs.statSync(lock).mtimeMs>2*minute)fs.unlinkSync(lock);
  const fd=fs.openSync(lock,'wx');
  try {const db=read(),result=fn(db);save(db);return result} finally{fs.closeSync(fd);fs.unlinkSync(lock)}
}
function init(){
  fs.mkdirSync(dir,{recursive:true,mode:0o700});
  if(fs.existsSync(file))return read();
  const db={version:1,shows:{},tv:[],unknown:{},alerts:[],lastOfficial:0,lastTv:0,login:'',created:Date.now()};
  save(db);return db;
}
function showAt(folder,manual=false){
  need(typeof folder==='string'&&folder.startsWith(root)&&/^[^/\\\x00-\x1f]{1,100}$/.test(folder.slice(root.length)),'片库目录无效');
  const label=folder.slice(root.length),m=label.match(/^(.*?)\s*\(((?:19|20)\d\d)\)$/);
  need(label!=='.'&&label!=='..'&&label.trim()===label,'无效目录');
  return {dir:folder,title:m?m[1]:label,year:m?+m[2]:undefined,season:1,manual,tv:false,latest:0,
    lastCheck:0,next:0,confirmed:[],failures:0};
}
const enabled=s=>s.manual||s.tv;
function add(db,folder,manual=true){
  const id=key(folder), s=db.shows[id]??=showAt(folder,manual);
  if(manual){s.manual=true;s.next=0}
  return id;
}
function sync(db,ids,now){
  if(!list(ids))return false;
  for(const [id,s] of Object.entries(db.shows)){
    let active=ids.includes(id);
    if(active&&!s.tv)s.next=0;
    if(!active&&s.tv&&s.linked)s.manual=false;
    if(active&&s.manual)s.linked=true;
    s.tv=active;
  }
  for(const id of ids)if(!db.shows[id])db.unknown[id]??=0;
  for(const id of Object.keys(db.unknown))if(!ids.includes(id)||db.shows[id])delete db.unknown[id];
  db.tv=ids;db.lastTv=now;return true;
}
function map(db,listing){
  need(listing.dir==='/莹莹卫视'&&listing.exists===true&&listing.items.length===listing.total_count,'需回读完整片库根目录');
  const mapped=[];
  for(const x of listing.items){
    if(!x.isdir||typeof x.path!=='string'||x.path!==root+x.filename)continue;
    const id=key(x.path);
    if(!db.tv.includes(id)||db.shows[id])continue;
    const s=showAt(x.path);
    s.tv=true;db.shows[id]=s;delete db.unknown[id];mapped.push(s.title);
  }
  for(const id of Object.keys(db.unknown))db.unknown[id]=Date.now()+6*hour;
  return {mapped,unmatched:Object.keys(db.unknown).length};
}
function tv(){
  const host=process.env.YYTV_TV_HOST,reader=process.env.YYTV_READER_CP,link=process.env.YYTV_DIAG_LINK;
  if(!host||!reader||!link||!fs.existsSync(link)||fs.existsSync(path.join(path.dirname(link),'paused')))return null;
  if(!/^(?:\d{1,3}\.){3}\d{1,3}$/.test(host)||host.split('.').some(x=>+x>255)||
     !/^(10\.|192\.168\.|172\.(?:1[6-9]|2\d|3[01])\.)/.test(host))throw Error('请填写家庭内网 IPv4');
  const a=spawnSync('java',['-Dfile.encoding=UTF-8','-cp',reader,'cn.yingying.tv.FollowRead',link,host],
    {windowsHide:true,encoding:'utf8',timeout:5600,maxBuffer:8192});
  if(a.error&&a.error.code==='ENOENT')throw Error('同步组件缺失');
  if(a.status!==0)return null;
  const v=JSON.parse(a.stdout);return v.v===1&&list(v.ids)?v.ids:null;
}
function emit(db,s,kind,episodes=[]){
  if(db.alerts.some(x=>x.title===s.title&&x.kind===kind&&String(x.episodes)===String(episodes)))return;
  db.alerts.push({id:crypto.randomUUID(),title:s.title,kind,episodes,at:Date.now()});
}
function tick(db,now,login,ids,observed){
  const startup=login!==db.login;
  if(startup){db.login=login;for(const s of Object.values(db.shows))s.next=0}
  sync(db,ids,now);
  if(observed){
    db.lastOfficial=now;
    for(const [id,n] of Object.entries(observed)){
      const s=db.shows[id];
      if(!s||!enabled(s)||!Number.isInteger(n)||n<=s.latest||n>999)continue;
      if(s.latest&&n>s.latest)s.release=n;
      s.latest=n;s.next=0;
    }
  }
  db.lastTick=now;
  const pending=jobs(db,now);
  return {due:!!(pending.jobs.length||pending.map||db.alerts.length),startup,active:Object.values(db.shows).filter(enabled).length,tvOnline:!!ids};
}
function jobs(db,now){
  return {map:Object.values(db.unknown).some(t=>now>=t),jobs:Object.entries(db.shows)
    .filter(([,s])=>enabled(s)&&s.next<=now)
    .map(([id,s])=>({id,title:s.title,dir:s.dir,year:s.year,season:s.season,official:s.latest,previous:s.lastStatus,verifyFirst:!!s.pending,source:s.source||undefined,candidate:s.source?undefined:s.candidate})),
    alerts:db.alerts};
}
// A separate, bounded outbox for this household. Only newly confirmed entries
// are eligible. Never forward Cindy messages, source links, paths or credentials.
function queueFamily(db,show,fresh){
  const episodes=[...new Set(fresh.filter(n=>Number.isInteger(n)&&n>0&&n<=9999))].sort((a,b)=>a-b);
  if(!episodes.length)return;
  const title=/^[\p{L}\p{N} ·！？，：、（）《》-]{1,30}$/u.test(show.title)?show.title:'追剧';
  const item={id:crypto.randomUUID(),title,episodes};
  db.familyQueue=[...(db.familyQueue||[]),item].slice(-40);
}
function familyBatch(items){
  if(!items?.length)return null;
  let count=0;const names=new Map();
  for(const it of items){
    count+=it.episodes.length;
    names.set(it.title,Math.max(names.get(it.title)||0,...it.episodes));
  }
  let parts=[...names].map(([t,n])=>'《'+t+'》更新至第 '+n+' 集');
  let text='片库更新 · '+parts.join('，');
  if(text.length>80||/[\r\n]/.test(text))text='片库更新 · '+names.size+' 部剧新增 '+count+' 集';
  const batch=crypto.createHash('sha256').update(items.map(v=>v.id).join(',')).digest('hex');
  return {batch,text};
}
function flushFamily(){
  if(!process.env.YYTV_OWNER_EXE||!process.env.LOCALAPPDATA||process.platform!=='win32')return;
  try{
    const tool=process.env.YYTV_OWNER_EXE;
    if(!fs.existsSync(tool))return;
    const pending=read().familyQueue,payload=familyBatch(pending);
    if(!payload)return;
    const sent=spawnSync(tool,['--episode'],{windowsHide:true,timeout:16000,
      input:payload.batch+'\n'+payload.text+'\n',encoding:'utf8',stdio:['pipe','ignore','ignore']});
    if(sent.status!==0)return;
    const delivered=new Set(pending.map(x=>x.id));
    atomic(db=>{db.familyQueue=(db.familyQueue||[]).filter(x=>!delivered.has(x.id))});
  }catch{ /* A failed cloud notice must not affect checking or local alerts. */ }
}
async function check(){
  const db=read(),now=Date.now(),f=path.join(dir,'login.flag');
  const login=fs.existsSync(f)?fs.readFileSync(f,'utf8').trim():'';
  let observed=null;
  if(login!==db.login||now-db.lastOfficial>=30*minute){
    observed={};
    const targets=Object.entries(db.shows).filter(([,s])=>enabled(s)&&s.reader);
    for(const [id,s] of targets) {
      const provider=s.reader.provider;
      const client=provider==='youku'?require('./youku.cjs'):provider==='iqiyi'?require('./iqiyi.cjs'):null;
      if(client)observed[id]=await client.current({...s.reader,title:s.title});
    }
  }
  const ids=tv();
  const current=atomic(d=>tick(d,now,login,ids,observed));
  flushFamily();
  return current;
}
function prepare(db,id,input){
  const s=db.shows[id];
  need(s&&enabled(s)&&!s.pending,'未订阅或存在待核验的转存');
  const plan=require('./verify.cjs').prepare(s,input);
  if(!plan.files.length)return {selection:null,count:0};
  need(plan.selection.fs_ids.length,'没有新增文件');
  const u=new URL(input.url);
  need(u.origin==='https://pan.baidu.com'&&!u.username&&!u.password&&/^\/s\/1[\w-]+$/.test(u.pathname)&&!u.search&&!u.hash,'分享地址应为百度网盘标准短链，提取码单独传入');
  need(!input.pwd||/^[a-zA-Z0-9]{4}$/.test(input.pwd),'提取码格式不符');
  need(input.source.surl&&u.pathname.split('/').at(-1).slice(1)===String(input.source.surl).replace(/^\/s\/1/,''),'来源与分享不一致');
  const matched=[s.source,s.candidate].find(c=>c&&c.url===u.href&&c.path===input.source.current_path);
  s.source={url:u.href,pwd:input.pwd||undefined,path:input.source.current_path,description:matched?.description||input.description,basis:plan.basis||'measured'};
  delete s.candidate;
  s.pending={files:plan.files,at:Date.now()};
  return {selection:plan.selection,count:plan.files.length};
}
function verify(db,id,listing,commit){
  const s=db.shows[id];
  need(s&&enabled(s)&&s.pending,'没有待核验文件');
  const v=require('./verify.cjs').verify(s,s.pending.files,listing);
  if(commit){
    const fresh=v.episodes.filter(n=>!s.confirmed.includes(n));
    if(fresh.length){s.confirmed.push(...fresh);emit(db,s,'网盘已入库',fresh);queueFamily(db,s,fresh)}
    if(!v.missing.length)delete s.pending;
    else s.pending.files=s.pending.files.filter(x=>v.missing.includes(x.episode));
  }
  return v;
}
function done(db,id,status,now){
  const s=db.shows[id];
  need(s&&enabled(s)&&['checked','hold','error','expired','auth','partial','complete'].includes(status),'任务状态不合法');
  if(status==='expired')delete s.source;
  if(s.pending)status='partial';
  const error=['error','auth','partial'].includes(status);
  s.failures=error?(s.failures||0)+1:0;
  if((status==='auth'||(error&&s.failures>=3))&&!s.warned){emit(db,s,status==='auth'?'需恢复网盘登录':status==='partial'?'部分文件待核验':'检查连续失败');s.warned=true}
  if(!error)delete s.warned;
  if(s.release&&!error){
    if(status==='hold'&&!s.confirmed.includes(s.release))emit(db,s,'平台更新，尚未入库',[s.release]);
    delete s.release;
  }
  s.lastCheck=now;s.lastStatus=status;
  s.next=now+(error&&s.failures<3?20*minute:status==='complete'?24*hour:3*hour);
  return {title:s.title,next:new Date(s.next).toISOString(),status};
}
function status(db){
  return {lastTick:db.lastTick,lastTv:db.lastTv,shows:Object.values(db.shows).filter(enabled)
    .map(s=>({title:s.title,latest:s.latest,verified:s.confirmed,source:!!s.source,status:s.lastStatus,next:s.next,tv:s.tv})),pendingAlerts:db.alerts.length};
}
async function main([op,id,arg]){
  if(op==='init')return status(init());
  if(op==='add'||op==='remove')return atomic(d=>{
    need(typeof id==='string'&&id.trim()===id&&id.length&&id!=='.'&&id!=='..','请填写片库下一层的目录名');
    const folder=root+id;
    if(op==='add'){
      const k=add(d,folder),s=d.shows[k];
      if(arg){
        const {provider,album,albumId,total,show}=JSON.parse(arg);
        need(provider==='youku'||provider==='iqiyi','仅支持 youku / iqiyi');
        if(provider==='youku')need(/^[a-z0-9_-]{1,80}$/i.test(show||''),'栏目编号无效');
        else need(/^a_[\w-]{1,90}$/.test(album||'')&&/^\d{1,30}$/.test(albumId||'')&&Number.isInteger(total)&&total>0&&total<=999,'专辑配置无效');
        s.reader=provider==='youku'?{provider,show}:{provider,album,albumId:String(albumId),total};
      }
      return {id:k,active:true};
    }
    const s=d.shows[key(folder)];
    need(s&&!s.pending,'未登记或仍有未核验的入库任务');
    s.manual=false;delete s.source;delete s.reader;delete s.candidate;
    return {active:enabled(s)};
  });
  if(op==='check')return check();
  if(op==='tasks')return jobs(read(),Date.now());
  if(op==='status')return status(read());
  if(op==='alerts')return read().alerts;
  if(op==='candidate'&&validID(id)){
    const f=path.join(dir,id+'.input.json'),data=load(f);
    const result=atomic(db=>{
      const s=db.shows[id];
      need(s&&enabled(s)&&/^https:\/\/pan\.baidu\.com\/s\/1[\w-]{18,32}$/.test(data.url)&&(!data.pwd||/^\w{4}$/.test(data.pwd))&&typeof data.path==='string'&&data.path.startsWith('/')&&data.path.replace(/\./g,'').includes(s.title),'候选分享不匹配');
      s.candidate={url:data.url,pwd:data.pwd,path:data.path,description:data.description};
      return {title:s.title,saved:true};
    });fs.unlinkSync(f);return result;
  }
  if(op==='ack')return atomic(d=>{const ids=id.split(',');d.alerts=d.alerts.filter(x=>!ids.includes(x.id));return {left:d.alerts.length}});
  if(op==='done'&&validID(id))return atomic(d=>done(d,id,arg,Date.now()));
  if(op==='welcome')return atomic(d=>{if(!d.welcomed){emit(d,{title:'莹莹卫视'},'追剧已开启');d.welcomed=true}return d.alerts.length});
  if(op==='map'||(['prepare','verify','confirm'].includes(op)&&validID(id))){
    const f=path.join(dir,op==='map'?'library.input.json':id+'.input.json');
    const input=load(f);
    const result=atomic(d=>op==='map'?map(d,input):op==='prepare'?prepare(d,id,input):verify(d,id,input,op==='confirm'));
    fs.unlinkSync(f);
    if(op==='confirm')flushFamily();
    return result;
  }
  throw Error('追剧命令不正确');
}
module.exports={init,add,map,sync,tick,key,done,jobs,prepare,verify,main,queueFamily,familyBatch};
if(require.main===module)main(process.argv.slice(2)).then(x=>console.log(JSON.stringify(x))).catch(e=>{console.error('追剧检查未完成',e.code||e.name);process.exitCode=1});
