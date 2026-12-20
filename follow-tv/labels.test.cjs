'use strict';
const test=require('node:test'),assert=require('node:assert/strict');
const {prepare,verify}=require('./verify.cjs');
const show={title:'测试',year:2026,season:1,latest:7,dir:'/莹莹卫视/测试 (2026)'};
const folder='/更新剧集/测.试（2026）/S01';
const item=(dir,n,filename)=>({filename,path:dir+'/'+filename,fs_id:String(n),size:670000000,isdir:false});
function fixture(){
  const items=[6,7,8].map(n=>item(folder,n,'S01E0'+n+'.2026.2160p.60fps.WEB-DL.H265.10bit.AAC.mkv'));
  const existing=[item(show.dir,100,'测试 S01E06.mkv')];
  const rows=items.map(x=>({name:x.filename,season:1,episode:+x.fs_id,fs_id:x.fs_id,notes:['字幕待核','画质仅文件名标注'],status:'待核',sidecars:[]}));
  return {published:true,description:'测试（2026）4K 内封简中',source:{current_path:folder,total_count:3,items},
    existing:{dir:show.dir,exists:true,total_count:1,items:existing},
    screen:{criteria:{quality:'4k',subtitles:'required'},delivery:{status:'hold'},items:rows}};
}
test('按发布说明只补新集，排除已规范命名的旧集和未播集',()=>{
  const f=fixture(),p=prepare(show,f);
  assert.equal(p.basis,'published');assert.deepEqual(p.selection.fs_ids,['7']);
  assert.equal(p.selection.ondup,'skip');assert.equal(p.files[0].targetName,'测试 S01E07.mkv');
  assert.equal(f.screen.items[1].status,'待核');
  const next={...f.existing,total_count:2,items:[...f.existing.items,item(show.dir,101,'测试 S01E07.mkv')]};
  assert.deepEqual(verify(show,p.files,next).episodes,[7]);
  f.existing=next;assert.equal(prepare(show,f).selection,null);
});
test('不能把同名错年份、其它目录、无字幕、预告或低清标注当作证据',()=>{
  for(const description of ['测试 2024 内封简中','测试（2026）无字幕','测试（2026）内封简中 暂无','另一个片名 2026 中文字幕'])assert.throws(()=>prepare(show,{...fixture(),description}));
  const f=fixture();f.source.current_path='/外部剧（2026）';assert.throws(()=>prepare(show,f));
  for(const label of ['1080p','720p','4K.预告','4K.生肉','4K.1080p']){
    const x=fixture(),filename=x.source.items[1].filename.replace('2160p',label);
    x.source.items[1]=item(folder,7,filename);x.screen.items[1].name=filename;
    assert.equal(prepare(show,x).selection,null);
  }
});
test('不能混用来源、选中含有未知证据的项或虚构检查通过',()=>{
  const f=fixture();f.screen.items[1].notes.push('片名待核');assert.equal(prepare(show,f).selection,null);
  const a=fixture();a.screen.items[1].fs_id='99';assert.throws(()=>prepare(show,a));
  const b=fixture();delete b.published;assert.throws(()=>prepare(show,b));
});
