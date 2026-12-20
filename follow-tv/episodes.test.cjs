'use strict';
const test=require('node:test');
const assert=require('node:assert/strict');
const {parse,plan}=require('./episodes.cjs');
const file=(name,fs_id,size=100)=>({name,fs_id,size,isdir:0});
const title='示例剧集';

test('Chinese, Latin and full-width episode labels',()=>{
  for (const name of ['第十六集','第１６话.mp4','第16集.4K.中字.mkv','十六','16.mp4','EP16','E016',
    'Episode Sixteen','第1季第十六集','S01E16.2160p.WEB-DL.H.265.DDP5.1.mkv',
    '示例剧集.2026.16.4K.60帧.高码率.mkv','示例剧集 [16] 1080p.mp4','16.4K.内嵌中字.mkv',
    'S01E16.20Mbps.MKV','E16.60FPS.UHD.mkv','S01.E16.第16集.4k.mp4','第16集.无广告.中英字幕.mkv']) {
    assert.deepEqual(parse(name),{season:1,episode:16},name);
  }
  assert.deepEqual(parse('第一百零六话.mkv',2),{season:2,episode:106});
  assert.deepEqual(parse('第二季 第十七集'),{season:2,episode:17});
  assert.deepEqual(parse('S02.Ep17',3),{season:2,episode:17});
  assert.deepEqual(parse('2x17.mp4'),{season:2,episode:17});
  assert.deepEqual(parse('season two episode twenty-one'),{season:2,episode:21});
  assert.deepEqual(parse('第〇七期.mkv',3),{season:3,episode:7});
});

test('reject years, metadata, invalid season, multi-episode packs and extras',()=>{
  for(const name of [null,'','无集号.mp4','示例剧集.2026.4K.60FPS.10bit.mkv','2023.mp4','2025年.mp4',
    '2026.03.02 预告.mp4','2025-01-02.mkv','2160p.mp4','1080.mp4','4K UHD.mkv',
    '示例剧集.3840x2160.H.265.DDP5.1.AAC2.0.mkv','S2.4K.mp4','S00E16','S01E00',
    '第0集','第十六集（上）','第16集 下 4K.mkv','S01E16(上).mp4','2025年06月.mp4',
    '第16集.part1.mp4','E16-17.mkv','S01E16-E17.mkv','S01E16E17',
    '第16至17集','第16、17集','第16-17集.mp4','第16集+第17集','第十六至十七集','16.17.mkv',
    '全24集','24集全','第16集广告','第16集 先导片','第16集 样片','第16集 花絮','第16集 预告',
    'E16.trailer.mp4','EP16.SAMPLE.mkv','EP16.preview.mkv','扫码加群16.mp4','../16.mp4'])
    assert.equal(parse(name),null,String(name));
});

test('existing 15, unsorted new episodes 17 and 16, no mutation, repeat scan',()=>{
  const existing=[file('示例剧集 第15集.mp4',100)];
  const candidates=[file('示例剧集.S01E17.4K.mkv','90071992547409911'),file('第15集.4k.中字.mkv',102),
    file('示例剧集16.MP4',103),file('第16集.srt',104),file('花絮17.mp4',105),
    {...file('第18集.mp4',106),isdir:1},file('第18集.mp4',107,0),file('1080P.mp4',108)];
  const a=JSON.stringify([existing,candidates]);
  const {items,ignored}=plan({title,season:1,existing,candidates});
  assert.equal(JSON.stringify([existing,candidates]),a);
  assert.deepEqual(items,[
    {...pick(candidates[2]),season:1,episode:16,targetName:'示例剧集 第16集.mp4'},
    {...pick(candidates[0]),season:1,episode:17,targetName:'示例剧集 第17集.mkv'}
  ]);
  assert.equal(ignored.length,6);
  const newFiles=items.map((f,i)=>file(f.targetName,i+500));
  assert.deepEqual(plan({title,existing:existing.concat(newFiles),candidates}).items,[]);
  function pick({name,fs_id,size}){return {name,fs_id,size};}
});

test('dedupe is by season and episode, even if the file container changes',()=>{
  const existing=[file('S01E16.mkv',100),file('第二季 第17集.mp4',101)];
  const candidates=[file('S01E16.mp4',201),file('第十六集.4K.mkv',202),file('S2E17.2160p.mkv',203)];
  const {items}=plan({title,season:2,existing,candidates});
  assert.deepEqual(items.map(i=>[i.fs_id,i.targetName]),[[202,'示例剧集 第2季 第16集.mkv']]);
  assert.deepEqual(plan({title,season:2,existing:[file(items[0].targetName,301)],candidates:[candidates[1]]}).items,[]);
});

test('choose one 4K subtitled high bitrate version regardless of input order',()=>{
  const candidates=[file('EP16.1080p.中字.高码.mkv',1,5000),file('EP16.4K.无字幕.mkv',2,9000),
    file('EP16.4K.简中.mkv',3,800),file('EP16.2160p.中英字幕.高码率.MKV',4,1000),
    file('EP16.4K.简中.高码率.mkv',5,900),file('EP17.4K.CHS.10Mbps.mp4',6),
    file('EP17.4K.CHS.20Mbps.mp4',7),file('EP18.4K.中文字幕.mp4',8,100),
    file('EP18.4K.中文字幕.mp4',9,200)];
  for(const input of [candidates,candidates.slice().reverse()]){
    const {items,ignored}=plan({title,candidates:input});
    assert.deepEqual(items.map(i=>i.fs_id),[4,7,9]);
    assert.equal(ignored.length,6);
  }
});

test('same file id only once, invalid entries excluded, target path is a single component',()=>{
  const input=[file('E1.mkv',9),file('E1.mkv',9),file('E1.mp4',null),null,{},file('E2.exe',4)];
  const p=plan({title:'我的/剧:名',candidates:input});
  assert.equal(p.items.length,1);
  assert.equal(p.ignored.length,5);
  assert.equal(p.items[0].targetName,'我的 剧 名 第01集.mkv');
  assert.throws(()=>plan({title:'..',candidates:input}),TypeError);
});
