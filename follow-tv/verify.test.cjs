'use strict';
const test=require('node:test');
const assert=require('node:assert/strict');
const {prepare,verify}=require('./verify.cjs');

const show={title:'山海试播',dir:'/莹莹卫视/山海试播 (2026)',season:1};
const folder='/分享/山海试播';
const name='山海试播.S01E16.2160p.WEB-DL';
function item(dir,filename,num,size) {
  return {filename,fs_id:String(9007199254740991000n+BigInt(num)),size,isdir:false,path:dir+'/'+filename};
}
function list(items) {return {dir:show.dir,exists:true,total_count:items.length,items};}
function reference(f) {return {name:f.filename,fs_id:f.fs_id};}
function sample() {
  const items=[item(folder,name+'.mkv',1,2000000),item(folder,name+'.zh-CN.srt',2,37000),
    item(folder,name+'.en.ass',3,41000),item(folder,'山海试播.S01E17.4K.中字.mp4',4,2600000),
    item(folder,'加群广告.txt',5,128)];
  const selection={target_dir:'/莹莹卫视',subfolder:'山海试播 (2026)',ondup:'skip',
    path:folder,fs_ids:items.slice(0,4).map(f=>f.fs_id)};
  return {
    source:{current_path:folder,total_count:items.length,items},
    existing:list([item(show.dir,'山海试播 第15集.mkv',100,4000000)]),
    screen:{delivery:{action:'save',status:'ready',skipped:[],selection},omitted:0,unconfirmedEpisodes:[],
      items:[{...reference(items[0]),season:1,episode:16,status:'清单符合',sidecars:items.slice(1,3).map(reference)},
             {...reference(items[3]),season:1,episode:17,status:'清单符合',sidecars:[]}]}
  };
}
function rejected(change) {
  const d=sample();
  change(d,d.screen.delivery.selection,d.screen.items[0]);
  assert.throws(()=>prepare(show,d),/追剧校验/);
}
function replace(d,index,filename) {
  const f=d.source.items[index];f.filename=filename;f.path=folder+'/'+filename;
  const rows=d.screen.items;
  const row=[rows[0],...rows[0].sidecars,rows[1]][index];
  row.name=filename;
}
function receipt(files,renamed=false) {
  return list(files.map((f,i)=>item(show.dir,renamed?f.targetName:f.name,i+800,f.size)));
}

test('ready selection, exact string IDs, same-episode subtitles, order, no input mutation',()=>{
  const d=sample(), copy=structuredClone(d);
  const out=prepare(show,d);
  assert.deepEqual(d,copy);
  assert.deepEqual(out.selection,d.screen.delivery.selection);
  assert.notEqual(out.selection.fs_ids,d.screen.delivery.selection.fs_ids);
  assert.deepEqual(out.files.map(f=>[f.episode,f.targetName,f.size]),[
    [16,'山海试播 S01E16.mkv',2000000],[16,'山海试播 S01E16.zh-CN.srt',37000],
    [16,'山海试播 S01E16.en.ass',41000],[17,'山海试播 S01E17.mp4',2600000]
  ]);
  assert.equal(out.files[0].name,name+'.mkv');
  d.existing={...list([]),exists:false};
  const s=d.screen.delivery.selection;
  delete s.subfolder;delete s.path;s.target_dir=show.dir;
  assert.deepEqual(prepare(show,d).files,out.files);
});

test('new folder and share roots need complete listings and safe exact paths',()=>{
  for (const change of [
    d=>delete d.existing.exists,d=>d.existing.exists=false,d=>d.existing.dir+='/other',
    d=>d.existing.total_count++,d=>d.existing.has_more=true,d=>d.source.total_count--,
    d=>d.source.truncated=true,d=>delete d.source.current_path,d=>d.source.items[1].path='/elsewhere/a.srt',
    d=>d.existing.items[0].path+='/other',d=>d.screen.omitted=1,d=>d.screen.unconfirmedEpisodes=[17],
    d=>d.screen.delivery.status='hold',d=>d.screen.delivery.action='links',
    (d,s)=>s.target_dir='/other',(d,s)=>s.subfolder='../山海试播 (2026)',
    (d,s)=>s.path='/another',(d,s)=>s.ondup='overwrite',(d,s)=>s.url='other'
  ]) rejected(change);
});

test('unselected files, extra IDs, wrong rows, wrong size, forged ID and unexpected subtitles refused',()=>{
  for (const change of [
    (d,s)=>s.fs_ids.push(s.fs_ids[0]),(d,s)=>s.fs_ids.push(d.source.items[4].fs_id),
    (d,s)=>s.fs_ids.pop(),(d,s)=>s.fs_ids[0]=Number(s.fs_ids[0]),
    (d,s,r)=>r.status='仅标注',(d,s,r)=>r.status='待核',(d,s,r)=>r.fs_id=s.fs_ids[1],
    (d,s,r)=>r.name='山海试播.S01E16.mkv',(d,s,r)=>r.sidecars.pop(),
    (d,s,r)=>r.sidecars[0].name='different.srt',(d,s,r)=>r.sidecars.push(r.sidecars[0]),
    d=>d.source.items[0].isdir=true,d=>d.source.items[1].size=0,d=>d.source.items[0].size='2000000',
    d=>d.source.items[3].fs_id=d.source.items[0].fs_id,d=>replace(d,1,'山海试播.S01E17.zh.srt'),
    d=>replace(d,1,name+'.other.srt'),d=>replace(d,1,name+'.exe'),d=>replace(d,0,'../危险.mkv')
  ]) rejected(change);
});

test('same season dedupe, conflicting season/episode and ambiguous video checks',()=>{
  for (const change of [
    d=>d.existing=list([item(show.dir,'山海试播 16.mp4',101,456)]),
    d=>d.existing=list([item(show.dir,'山海试播 S01E17.mkv',102,456)]),
    d=>d.existing=list([item(show.dir,'山海试播 S01E16.en.ass',103,234)]),
    d=>d.existing=list([item(show.dir,name+'.zh-CN.srt',104,234)]),
    (d,s,r)=>r.season=2,(d,s,r)=>r.episode=17,(d,s,r)=>r.episode=null,
    d=>replace(d,3,'山海试播.S02E17.mp4'),d=>replace(d,3,'山海试播.S01E17-E18.mp4'),
    d=>replace(d,3,'山海试播.花絮.E17.mp4'),d=>replace(d,3,'山海试播.2026.mp4')
  ]) rejected(change);
  const d=sample();
  d.existing=list([item(show.dir,'山海试播 S02E16.mkv',102,456)]);
  assert.equal(prepare(show,d).files.length,4);
  d.existing=list([item(show.dir,d.screen.items[1].name,103,456)]);
  d.screen.delivery.skipped=[d.screen.items[1].name];
  d.screen.delivery.selection.fs_ids.pop();
  assert.equal(prepare(show,d).files.length,3);
});

test('fresh list verifies complete original, partially renamed, and renamed sets',()=>{
  const files=prepare(show,sample()).files;
  const d=receipt(files), before=structuredClone(d);
  const result=verify(show,files,d);
  assert.deepEqual(result,{episodes:[16,17],missing:[],rename:files.map(f=>({path:show.dir+'/'+f.name,newname:f.targetName}))});
  assert.deepEqual(d,before);
  d.items[0]=receipt(files,true).items[0];
  assert.deepEqual(verify(show,files,d).rename,result.rename.slice(1));
  assert.deepEqual(verify(show,files,receipt(files,true)),{episodes:[16,17],missing:[],rename:[]});
});

test('a missing or truncated subtitle withholds the entire episode and all its renames',()=>{
  const files=prepare(show,sample()).files;
  const d=receipt(files);
  const expected={episodes:[17],missing:[16],rename:[{path:d.items[3].path,newname:files[3].targetName}]};
  d.items[1].size--;
  assert.deepEqual(verify(show,files,d),expected);
  d.items.splice(1,1);d.total_count--;
  assert.deepEqual(verify(show,files,d),expected);
  d.items[2].size++;
  assert.deepEqual(verify(show,files,d),{episodes:[],missing:[16,17],rename:[]});
});

test('verification never renames across directories, into a collision, or on an incomplete read',()=>{
  const files=prepare(show,sample()).files;
  for (const change of [
    d=>d.total_count++,d=>d.exists=false,d=>d.dir+='/other',d=>d.items[0].path='/elsewhere/f.mkv',
    d=>{d.items.push(item(show.dir,files[0].targetName,2000,files[0].size));d.total_count++;}
  ]) {
    const d=receipt(files);change(d);
    assert.throws(()=>verify(show,files,d),/追剧校验/);
  }
  const d=receipt(files);
  files[1].targetName='../outside.srt';
  assert.throws(()=>verify(show,files,d),/追剧校验/);
});
