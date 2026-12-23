'use strict';
const $=id=>document.getElementById(id),text=(id,v)=>$(id).textContent=v??'',hide=(id,h=true)=>$(id).hidden=h;
const send=(action,props={})=>window.chrome.webview.postMessage({action,...props});
const rail=$('rail'),grid=$('episodes'),body=$('panelBody');
const sections={home:'我的片库',all:'全部影片',history:'观看历史',anime:'动漫',movie:'电影',drama:'剧集',search:'搜索结果'};
const tracks=['正在追','想看清单','我的收藏','最近新增','有新集','已追平','疑似缺集','已看完','已弃剧','更新日历'];
const moods=['为我挑选','热血爽感','轻松下饭','心动时刻','烟火人间','半小时内','随机一部'];
const words=[null,/热血|复仇|逆袭|奇幻|动作|冒险|都市|成长|玄幻|修仙/,/轻喜|喜剧|搞笑|美食|主厨|厨师|日常/,/浪漫|爱情|恋爱|甜宠|情感|恋人/,/家庭|生活|治愈|家乡|小城|烟火|温情|年代/];
let me={signed:false,autoplay:true,quality:1080},items=[],rows=[],index=0,section='home',tag=0,preview=true;
let page=null,ep=0,query='',modal='',retFocus,toastTimer,loading='',announced=false,dragged=false;
const pad=n=>String(n).padStart(2,'0');
function time(n){n=Math.floor(n||0);return (n>=3600?Math.floor(n/3600)+':':'')+pad(Math.floor(n/60)%60)+':'+pad(n%60)}
function clock(){const d=new Date();text('clock',pad(d.getHours())+':'+pad(d.getMinutes()))}
clock();setInterval(clock,10000);
const el=(tag,cls,value)=>{const e=document.createElement(tag);if(cls)e.className=cls;if(value!=null)e.textContent=value;return e};
const img=(node,url,alt='')=>{
  node.alt=alt;node.draggable=false;
  if(!/^data:image\/(jpeg|png|webp|jpg|gif);base64,/i.test(url||'')){node.removeAttribute('src');node.hidden=true;return}
  if(node.getAttribute('src')!==url){
    node.classList.remove('dark-ink');
    node.src=url;
  }
  node.hidden=false;
};
const posterOf=v=>v.poster||v.backdrop;
const nameOf=v=>v.title||v.name||'未命名影片';
const current=()=>page?items.find(v=>v.id===page.id):rows[index];
const mark=v=>v?.mark||{};
const activity=v=>mark(v).rev?1e14+mark(v).rev:mark(v).watched||0;
const done=v=>!!mark(v).duration&&mark(v).position>=mark(v).duration;
const playing=v=>!!mark(v).position&&!done(v);
const active=v=>mark(v).state==='watching'||(!mark(v).state&&playing(v));
const hay=v=>[nameOf(v),v.folder,v.year,v.kind,v.director,v.cast,v.genre,v.initials,v.summary].join(' ').toLowerCase();
function match(v,q){return hay(v).replace(/\s/g,'').includes(q.trim().toLowerCase().replace(/\s/g,''))}
const byActivity=(a,b)=>activity(b)-activity(a);
function group(filter,k){
  if(filter==='history')return items.filter(v=>activity(v)).sort(byActivity);
  if(filter==='track'){
    const all=items.filter(v=>{
      let f=mark(v);
      return [active(v),f.state==='wish',f.favorite,f.added&&Date.now()-f.added<14*86400000,f.fresh,
       f.caughtUp&&f.state!=='done',f.missing>0,f.state==='done',f.state==='dropped',f.updated>0][k]
    });
    return all.sort(k===3?(a,b)=>mark(b).added-mark(a).added:k===9||k===4?(a,b)=>mark(b).updated-mark(a).updated:byActivity);
  }
  if(filter==='mood'){
    if(k===6)return items.length?[items[Math.floor(Math.random()*items.length)]]:[];
    const liked=items.filter(v=>mark(v).favorite||active(v)).map(v=>v.genre).join(' ');
    function score(v){return (v.genre||'').split(/[ ·，、/]/).filter(t=>t&&liked.includes(t)).length*2+(parseFloat(v.rating)||0)+(mark(v).state==='wish'?4:0)-(done(v)?3:0)}
    return items.filter(v=>k===0||k===5&&mark(v).duration>0&&mark(v).duration<=1800||words[k]?.test(hay(v))).sort((a,b)=>score(b)-score(a));
  }
  if(filter==='search')return items.filter(v=>match(v,query));
  if(filter==='home')return [...items].sort(byActivity);
  return filter==='all'?[...items]:items.filter(v=>v.kind===sections[filter]);
}
function notify(value,ms=2800){
  clearTimeout(toastTimer);text('toast',value);hide('toast',!value);
  if(ms)toastTimer=setTimeout(()=>hide('toast'),ms);
}
function title(){
  text('shelfTitle',page?'选集':section==='track'?'追剧  ·  '+tracks[tag]:section==='mood'?'推荐  ·  '+moods[tag]:section==='search'?'搜索  ·  '+query:preview&&section==='home'?'片库预览':sections[section]);
  const n=page?page.items.length:rows.length;
  text('count',n?(page?(ep+1)+'  /  '+n:pad(index+1)+'   /   '+pad(n)):'');
}
function hero(){
  let v=current(),m=mark(v);title();
  hide('manage',!page||preview);hide('back',!page);hide('nav',!!page);hide('episodes',!page);hide('rail',!!page);
  hide('empty',!!v);hide('choose',!v);hide('play',!v);
  $('app').classList.toggle('detail',!!page);
  text('hint',page?'点击选集播放    ·    Esc 返回':preview?'登录百度网盘后，显示你的片库':'滚轮浏览海报    ·    点击查看详情');
  text('hintRight',page?((me.quality?me.quality+'P':'原画')+'    ·    '+(me.autoplay?'自动连播':'单集播放')):'← → 选片    ·    Enter 选集    ·    F11 全屏');
  if(!v){
    img($('backdrop'));img($('logo'));hide('title',false);
    text('title',sections[section]||'莹莹卫视');text('source','');text('summary','');text('rating','');text('meta','');text('kind','片库');
    text('empty',section==='history'?'播放影片后，可在这里接着看。':section==='anime'?'还没有匹配的动漫，刷新片库可更新分类。':section==='track'?'暂无记录。可在影片详情里设置追剧状态。':'暂时没有匹配的影片。');
    return;
  }
  text('kind',v.kind||'剧集');text('source',page?'影片详情':preview?'片库预览':'百度网盘');
  img($('backdrop'),v.backdrop||v.poster);$('backdrop').classList.toggle('vertical',!v.backdrop);
  text('title',nameOf(v));$('title').title=nameOf(v);img($('logo'),v.logo,nameOf(v));hide('title',!$('logo').hidden);
  text('rating',v.rating&&parseFloat(v.rating)>0?'★ '+v.rating+'  TMDB':'');
  text('meta',[v.year,v.genre].filter(Boolean).join('    ·    '));
  text('summary',v.summary||[v.director&&'导演  '+v.director,v.cast&&'主演  '+v.cast].filter(Boolean).join('     ')||(v.kind==='电影'?'点击播放影片。':'选择一集开始观看。'));
  $('summary').title=v.summary||'';
  let chosen=page?.items[ep],same=chosen?.id===m.episode;
  let play=page?(same&&playing(v)?'继续播放':chosen?.label?'播'+chosen.label:'播放所选'):playing(v)?'继续'+(m.label||'播放'):done(v)&&m.caughtUp?'重新播放':v.kind==='电影'?'播放影片':m.position?'继续观看':'播放首集';
  text('playText',preview?'扫码登录':play);text('choose',page?'从头播放':preview?'影片资料':v.kind==='电影'?'详情':'选集');
  $('play').title=play;
  if(page&&same&&playing(v))text('hint','上次看到  '+time(m.position)+'    ·    '+time(m.duration));
}
// Some transparent wordmarks are black ink. Estimate contrast on the dark
// left edge of the hero and lift dark marks without changing their aspect ratio.
$('logo').onload=function(){
  try{
    const c=document.createElement('canvas');c.width=96;c.height=36;
    const ctx=c.getContext('2d');ctx.drawImage(this,0,0,c.width,c.height);
    const data=ctx.getImageData(0,0,c.width,c.height).data;
    let total=0,dark=0;
    for(let i=0;i<data.length;i+=4){
      const alpha=data[i+3];if(alpha<40)continue;
      total+=alpha;
      if(.213*data[i]+.715*data[i+1]+.072*data[i+2]<84)dark+=alpha;
    }
    this.classList.toggle('dark-ink',total>0&&dark/total>.60);
    if(!total){hide('logo');hide('title',false)}
  }catch(_){this.classList.remove('dark-ink')}
};
$('logo').onerror=()=>{hide('logo');hide('title',false)};
$('backdrop').onerror=()=>hide('backdrop');
function card(v,n){
 let b=el('button','poster'),cover=el('div','cover'),p=el('img'),blank=el('span','blank',nameOf(v)),badge=el('span','badge'),line=el('i');
 b.dataset.id=v.id;b.title=nameOf(v);b.setAttribute('aria-label',b.title);
 p.onerror=()=>{p.hidden=true;blank.hidden=false};img(p,posterOf(v));blank.hidden=!p.hidden;
 const f=mark(v);
 badge.textContent=f.fresh?'有新集':playing(v)?(f.label||time(f.position)):done(v)?'已看':f.favorite?'收藏':'';
 badge.hidden=!badge.textContent;
 line.style.width=(f.duration?Math.max(0,Math.min(100,f.position/f.duration*100)):0)+'%';line.hidden=!f.position;
 cover.append(p,blank,badge,line);b.append(cover,el('span','label',nameOf(v)));
 b.classList.toggle('selected',n===index);
 b.onclick=()=>{if(!dragged){select(n);openShow()}};
 b.onpointerenter=e=>{if(e.pointerType==='mouse'&&!e.buttons&&!dragged&&(!rail.matches(':focus-within')||document.activeElement===b))select(n,false)};
 b.onfocus=()=>select(n,false);
 return b;
}
function select(n,scroll=true){
 if(page||!rows[n])return;
 rail.children[index]?.classList.remove('selected');index=n;let b=rail.children[n];b?.classList.add('selected');
 if(scroll&&b)b.scrollIntoView({inline:'nearest',block:'nearest',behavior:'smooth'});
 hero();
}
function shelf(keep=null){
 const distance=rail.scrollLeft;
 rows=group(section,tag);index=Math.max(0,rows.findIndex(i=>i.id===keep));
 rail.replaceChildren(...rows.map(card));rail.scrollLeft=keep?distance:0;
 for(let b of $('nav').querySelectorAll('button'))b.classList.toggle('active',b.dataset.nav===section);
 hero();
 if(keep&&rows[index]?.id===keep)rail.children[index]?.scrollIntoView({block:'nearest',inline:'nearest'});
}
function show(which,k=0){close();page=null;section=which;tag=k;shelf()}
function updateCard(id){
 let n=rows.findIndex(t=>t.id===id);
 if(n>=0&&rail.children[n])rail.children[n].replaceWith(card(rows[n],n));
 if(current()?.id===id)hero();
}
function episodeSelect(n,scroll=true){
 if(!page||!page.items[n])return;
 grid.children[ep]?.classList.remove('selected');ep=n;grid.children[n].classList.add('selected');
 if(scroll)grid.children[n].scrollIntoView({block:'nearest',inline:'nearest'});
 hero();
}
function updateEpisode(b,e){
 b.title=e.name+(e.seconds?' · 上次看到 '+time(e.seconds):'');
 b.classList.toggle('seen',e.seconds>0);
}
function details(reply){
 page=reply;ep=reply.index;
 grid.replaceChildren(...page.items.map((e,n)=>{
   const b=el('button','episode',e.label);updateEpisode(b,e);
   b.onclick=()=>{episodeSelect(n);play()};
   b.onfocus=()=>episodeSelect(n,false);
   b.onpointerenter=ev=>{if(ev.pointerType==='mouse'&&!ev.buttons)episodeSelect(n,false)};
   return b;
 }));
 hero();episodeSelect(ep);
}
function openShow(){const v=current();if(!v)return;if(preview)manage();else send('open',{id:v.id})}
function play(restart=false){
 if(preview){account();return}
 const v=current();if(!v)return;
 send('play',{id:v.id,index:page?ep:-1,value:restart?'restart':''});
}
function back(){
 if(modal){close();return}
 if(loading){send('cancel');return}
 if(page){const v=page.id;page=null;shelf(v);return}
 if(section!=='home')show('home');
}
let dragX=0,startLeft=0,pointer=null;
rail.addEventListener('wheel',e=>{
 if(Math.abs(e.deltaY)<Math.abs(e.deltaX)||e.ctrlKey)return;
 e.preventDefault();rail.scrollLeft+=e.deltaY*(e.deltaMode===1?35:1.9);
},{passive:false});
rail.onpointerdown=e=>{
 if(e.button!==0||e.pointerType!=='mouse')return;
 dragged=false;dragX=e.clientX;startLeft=rail.scrollLeft;pointer=e.pointerId;
};
rail.onpointermove=e=>{
 if(!e.buttons||e.pointerId!==pointer)return;
 if(Math.abs(dragX-e.clientX)>6&&!dragged){rail.setPointerCapture(pointer);dragged=true;rail.classList.add('dragging')}
 if(dragged)rail.scrollLeft=startLeft+dragX-e.clientX;
};
function release(){pointer=null;rail.classList.remove('dragging');setTimeout(()=>dragged=false,30)}
window.addEventListener('pointerup',release);window.addEventListener('pointercancel',release);
function panel(key,name){
 if(!modal)retFocus=document.activeElement;
 modal=key;$('app').inert=true;hide('overlay',false);text('panelTitle',name);body.replaceChildren();body.scrollTop=0;
 $('closePanel').focus({preventScroll:true});
}
function close(){
 if(modal==='qr')send('cancel');
 if(!modal)return;
 modal='';hide('overlay');$('app').inert=false;body.replaceChildren();
 if(retFocus?.isConnected&&retFocus.tagName!=='BUTTON')retFocus.focus({preventScroll:true});
}
function opt(parent,name,detail,fn,on=false){
 let b=el('button','option');b.append(el('span','',name));if(detail)b.append(el('small','',detail));
 b.onclick=fn;b.classList.toggle('active',!!on);parent.append(b);return b;
}
function action(label,fn){let b=el('button','primary',label);b.onclick=fn;body.append(b);return b}
function note(msg){let t=el('p','note',msg);body.append(t);return t}
function context(v,extra){
 const c=el('div','context');if(v){
  if(posterOf(v)){let p=el('img');img(p,posterOf(v));c.append(p)}
  c.append(el('h3','',nameOf(v)));
  for(let t of [v.genre,v.director&&'导演  '+v.director,v.cast&&'主演  '+v.cast,extra])if(t)c.append(el('p','',t));
 }else c.append(el('h3','','暂无记录'),el('p','',extra||'选择影片后可以收藏或追剧。'));
 const list=el('div','options');body.append(c,list);return list;
}
function manage(){
 const v=current();if(!v)return;
 const f=mark(v);
 panel('manage',preview?'影片资料':'追剧与资料');
 const list=context(v,f.count?f.count+' 个视频'+(f.missing?' · 疑似缺 '+f.missing+' 集':''):'');
 if(preview){list.append(el('p','note',v.summary||'登录后可以查看剧集和观看进度。'));opt(list,'百度网盘扫码登录','',()=>account());return}
 opt(list,f.favorite?'取消收藏':'加入收藏',f.favorite?'已收藏':'',()=>send('favorite',{id:v.id}),f.favorite);
 for(const [val,label] of [['wish','想看清单'],['watching','正在追'],['done','已看完'],['dropped','已弃剧'],['','自动跟踪']]){
  opt(list,label,f.state===val||(!val&&!f.state)?'已选择':'',()=>send('state',{id:v.id,value:val}),val===(f.state||''));
 }
 opt(list,'片头片尾',f.noSkip?'本剧关闭':f.skip?'片头 '+f.skip+' 秒':'逐集识别',()=>{
   panel('skip','片头片尾');note('自动跳过已识别的片头片尾，保留开场剧情和彩蛋。没有可靠时间点的部分完整播放。');
   action('逐集识别',()=>{send('skip',{id:v.id,index:0,value:'auto'});close()});
   action('本剧不跳过',()=>{send('skip',{id:v.id,index:0,value:'off'});close()});
   note('也可以自定本剧片头秒数。填 0 恢复逐集识别，片尾继续自动判断。');
   const input=el('input','field');input.type='number';input.min=0;input.max=480;input.value=f.skip||0;body.append(input);
   action('保存',()=>{let index=Math.floor(+input.value);if(index>=0&&index<=480){send('skip',{id:v.id,index});close()}else notify('请输入 0 到 480 秒')});
 });
}
function chooser(type){
 const tracking=type==='track',labels=tracking?tracks:moods;panel(type,tracking?'追剧中心':'推荐');
 const list=context(current(),tracking?'选择影片后可在详情里管理追剧状态。':'根据片库分类、收藏和观看记录挑选。');
 labels.forEach((label,k)=>{
   let result=group(type,k);
   opt(list,label,k===6&&!tracking?'':result.length+' 部',()=>{
    if(tracking&&k===9){
     panel('calendar','更新日历');
     if(!result.length)note('首次打开一部剧时建立选集记录。刷新片库发现新增剧集后，会在这里记下日期。');
     for(let v of result)opt(body,nameOf(v),new Date(mark(v).updated).toLocaleDateString('zh-CN')+' · '+mark(v).count+' 集',()=>goTo(v));
    }else show(type,k);
   },section===type&&k===tag);
 });
}
function goTo(v){
 close();section='all';page=null;shelf(v.id);openShow();
}
function search(){
 panel('search','搜索');
 let input=el('input','field');input.placeholder='输入片名、首字母、演员或类型';input.maxLength=60;input.autocomplete='off';input.value=query;
 let list=el('div','options');body.append(input,list);
 function filter(){
  list.replaceChildren();const result=items.filter(v=>match(v,input.value));
  if(!result.length)list.append(el('p','note','没有匹配的影片。'));
  result.forEach(v=>opt(list,nameOf(v),[v.year,v.kind].filter(Boolean).join(' · '),()=>{query=input.value;close();section='search';shelf(v.id);openShow()}));
 }
 input.oninput=filter;
 input.onkeydown=e=>{if(e.key==='Enter'&&!e.isComposing){e.preventDefault();e.stopPropagation();query=input.value;show('search')}};
 input.focus();input.select();filter();
}
function account(){
 panel('account',me.signed?'百度网盘':'登录片库');
 if(me.signed){
  note(me.persistent?'已授权这台电脑访问片库，下次打开可直接观看。':'当前仅在本次打开期间保持登录。');
  opt(body,'刷新片库','重新获取网盘内容',()=>{close();send('refresh')});
  opt(body,'家庭管理',me.member||'输入亲情码',family);
  opt(body,'退出本机授权','保留观看档案',()=>{close();send('logout')});
 }else{
  note('用百度网盘 App 扫码授权。登录后就能打开「莹莹卫视」目录，观看自己的影片。');
  let remember=true;
  let b=opt(body,'记住本机登录','开启',()=>{remember=!remember;b.lastChild.textContent=remember?'开启':'关闭';b.classList.toggle('active',remember)},true);
  action('百度网盘扫码登录',()=>{panel('qr','百度网盘扫码登录');note('正在获取二维码…');send('signin',{value:remember?'yes':'no'})});
  opt(body,'本地试播','6 秒静音样片',()=>{close();send('sample')});
  opt(body,'家庭管理',me.member||'输入亲情码',family);
 }
}
function family(){
 panel('family','家庭管理');
 if(me.member){
  note('观看档案  ·  '+me.member);
  note(me.revoked?'这台设备已被移除。请解除关联后重新输入亲情码。':me.online?'同一亲情码的设备共享播放进度。':'暂时离线，当前使用本机进度。');
  if(!me.revoked)opt(body,'同步进度','',()=>send('sync'));
  opt(body,'解除本机关联','恢复本机独立进度',()=>send('unlink'));
  return;
 }
 note('电脑和投影输入同一个亲情码，就能接着看。已过期时，在家庭管理里选中同档的设备，点「续发同档码」。');
 const input=el('input','field');input.placeholder='8 位数字亲情码';input.inputMode='numeric';input.autocomplete='off';input.maxLength=9;
 body.append(input);
 const join=()=>{const value=input.value.replace(/\s/g,'');if(!/^\d{8}$/.test(value)){notify('请输入 8 位数字');return}send('join',{value});input.value=''};
 input.onkeydown=e=>{if(e.key==='Enter')join()};action('加入档案',join);input.focus();
}
function settings(){
 panel('settings','播放设置');
 opt(body,'默认画质',me.quality?me.quality+'P':'原画（自动兼容）',()=>send('quality',{value:me.quality===720?'0':me.quality===1080?'720':'1080'}));
 opt(body,'自动连播',me.autoplay?'开启':'关闭',()=>send('autoplay',{value:me.autoplay?'no':'yes'}),me.autoplay);
 opt(body,'全屏切换','F11',()=>{close();send('fullscreen')});
 opt(body,'本地试播','6 秒静音样片',()=>{close();send('sample')});
 opt(body,'家庭管理',me.member||'输入亲情码',family);
 note('播放时按空格暂停，按 F 切换全屏。倍速、音轨、字幕与定时可在播放窗口调整。');
}
function nav(key){
 if(key==='search')search();
 else if(key==='track'||key==='mood')chooser(key);
 else if(key==='refresh'){if(me.signed)send('refresh');else account()}
 else if(key==='family')family();
 else if(key==='account')account();
 else if(key==='settings')settings();
 else if(key==='history'&&preview)account();
 else show(key);
}
for(let b of $('nav').querySelectorAll('button'))b.onclick=()=>nav(b.dataset.nav);
$('accountChip').onclick=account;$('play').onclick=()=>play();$('choose').onclick=()=>page?play(true):openShow();
$('manage').onclick=manage;$('back').onclick=back;$('closePanel').onclick=close;
$('overlay').onclick=e=>{if(e.target===$('overlay'))close()};
window.addEventListener('keydown',e=>{
 if(e.isComposing||e.altKey||e.metaKey)return;
 if(e.key==='Escape'){e.preventDefault();back();return}
 if(modal){
   if(e.key==='Tab'){
    let all=[...$('panel').querySelectorAll('button,input')].filter(b=>!b.disabled&&!b.hidden),n=all.indexOf(document.activeElement);
    e.preventDefault();all[(n+all.length+(e.shiftKey?-1:1))%all.length].focus();
   }
   return;
 }
 if(e.key==='F11'){e.preventDefault();send('fullscreen');return}
 if(e.key==='/'||e.ctrlKey&&e.key.toLowerCase()==='f'){e.preventDefault();search();return}
 if(e.key==='Backspace'){e.preventDefault();back();return}
 let col=page?getComputedStyle(grid).gridTemplateColumns.split(' ').length:1;
 let key=e.key;
 if(key.startsWith('Arrow')){
   e.preventDefault();
   if(page)episodeSelect(Math.min(page.items.length-1,Math.max(0,ep+({ArrowLeft:-1,ArrowRight:1,ArrowUp:-col,ArrowDown:col}[key]))));
   else if(key==='ArrowLeft'||key==='ArrowRight')select(Math.min(rows.length-1,Math.max(0,index+(key==='ArrowLeft'?-1:1))));
   else if(key==='ArrowUp')$('play').focus();else rail.children[index]?.focus();
   if(key==='ArrowLeft'||key==='ArrowRight'||page)document.activeElement?.blur();
 }else if(key===' '||key==='Enter'){
   if(document.activeElement?.tagName==='BUTTON'&&!rail.contains(document.activeElement)&&!grid.contains(document.activeElement))return;
   e.preventDefault();if(key===' '||page)play();else openShow();
 }
});
function receive(m){
 switch(m.type){
 case 'account':
  const prior=me;me=m;text('cloudLabel',!m.signed?'登录网盘':m.member&&m.online?m.member:'百度网盘');
  if(modal==='settings'&&(prior.quality!==m.quality||prior.autoplay!==m.autoplay))settings();
  if(modal==='family'&&m.member)family();break;
 case 'list':
  close();preview=m.preview;items=m.items;page=null;query='';show('home');
  if(!announced && preview && !items.length){announced=true;requestAnimationFrame(()=>send('shown'))}
  break;
 case 'art':{
  const v=items.find(x=>x.id===m.id);if(!v)break;
  Object.assign(v,m.info);if(['home','history','all'].includes(section)||page)updateCard(m.id);else shelf(current()?.id);
  if(!announced&&items.every(x=>x.title)){
    announced=true;let imgs=[...document.images].filter(i=>i.hasAttribute('src'));
    Promise.allSettled(imgs.map(p=>p.decode())).then(()=>requestAnimationFrame(()=>send('shown')));
  }
  break;
 }
 case 'mark':{
  let v=items.find(x=>x.id===m.id);if(!v)break;
  v.mark=m.mark;
  if(page?.id===m.id&&m.mark.episode){
    const n=page.items.findIndex(x=>x.id===m.mark.episode);
    if(n>=0){
      const e=page.items[n];
      e.seconds=playing(v)?m.mark.position:0;
      updateEpisode(grid.children[n],e);
    }
  }
  if(!page&&['history','track'].includes(section))shelf(current()?.id);
  else updateCard(m.id);
  if(modal==='manage'&&current()?.id===m.id)manage();
  break;
 }
 case 'episodes':close();details(m);break;
 case 'playing':if(page?.id===m.id)episodeSelect(m.index);break;
 case 'stopped':if(page?.id===m.id)episodeSelect(m.index);else if(!page&&section==='home')shelf(m.id);break;
 case 'qr':
  if(modal!=='qr')break;
  body.replaceChildren();
  if(m.src){const p=el('img','qr');img(p,m.src,'百度授权二维码');body.append(p)}
  note('使用百度网盘 App 扫码授权。');let expiry=note('');expiry.id='expires';
  opt(body,'在浏览器中授权','授权码  '+m.code,()=>send('verify'));break;
 case 'expires':if($('expires'))text('expires','二维码剩余 '+m.seconds+' 秒');break;
 case 'logged':modal='logged';close();break;
 case 'joined':close();notify(me.member?'已加入「'+me.member+'」':'已解除本机关联');break;
 case 'busy':
  if(!m.text&&loading&&$('toast').textContent===loading)hide('toast');
  loading=m.text;if(loading)notify(m.text,0);break;
 case 'problem':
  panel('error',m.title);note(m.text);action('知道了',close);break;
 case 'notice':
  if(modal==='qr'){modal='logged';account()}
  notify(m.text,4300);break;
 }
}
window.chrome.webview.addEventListener('message',ev=>receive(ev.data));
send('ready');
