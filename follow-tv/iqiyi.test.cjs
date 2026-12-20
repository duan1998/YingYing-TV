'use strict';
const test=require('node:test');
const assert=require('node:assert/strict');
const current=()=>require('./iqiyi.cjs').current({title:'示例乙',albumId:'12345',album:'a_demo',total:30});

const title='<title>示例乙-电视剧-全集高清正版视频在线观看-爱奇艺</title>';
const episode=order=>({order,name:'示例乙第'+order+'集',contentType:1});
const listing=(n=6)=>({
  albumId:'12345',videoCount:30,total:15,latestOrder:n,
  epsodelist:Array.from({length:n},(_,i)=>episode(i+1)),
  vipprevuelist:[{name:'示例乙 第8集预告',order:8}],clips:[{name:'花絮',order:20}]
});
const card=d=>'<input type="hidden" id="album-avlist-data" value=\''+JSON.stringify(d)+'\'/>';
const page=body=>new Response(body,{headers:{'content-type':'text/html;charset=UTF-8'}});

test('only contact the exact public album, bound request, ignore trailers and schedules',async t=>{
  const timeout=AbortSignal.timeout.bind(AbortSignal);
  const times=[],urls=[];
  t.mock.method(AbortSignal,'timeout',ms=>{times.push(ms);return timeout(ms);});
  t.mock.method(globalThis,'fetch',async (url,opt)=>{
    urls.push([url,opt.redirect,opt.credentials,opt.signal instanceof AbortSignal]);
    return page(title+card(listing())+'会员可观看第7集、第8集。推荐剧集全30集');
  });
  assert.equal(await current(),6);
  assert.deepEqual(times,[8000]);
  assert.deepEqual(urls,[['https://www.iqiyi.com/a_demo.html','error','omit',true]]);
});

test('finale, escaped attributes, split UTF-8, ignore inactive markup',async t=>{
  const d=listing(30);
  d.epsodelist[29].name='示例乙 第３０集';
  const inactive=card(listing());
  const input='<INPUT VALUE="'+JSON.stringify(d).replaceAll('"','&quot;')+'" TYPE="hidden" ID="album-avlist-data">';
  const b=Buffer.from(title+'<!--'+inactive+'--><script>'+inactive+'</script>'+input);
  const n=b.lastIndexOf(Buffer.from('示例乙'))+1;
  t.mock.method(globalThis,'fetch',async()=>page(new ReadableStream({
    start(c){c.enqueue(b.subarray(0,n));c.enqueue(b.subarray(n));c.close();}
  })));
  assert.equal(await current(),30);
});

test('no alert for wrong title, ID, previews, missing episodes or inconsistent metadata',async t=>{
  const d=listing(),a=card(d);
  let body;
  t.mock.method(globalThis,'fetch',async()=>page(body));
  for (body of [
    title.replace('示例乙','示例乙续集')+a,title+a.replace(d.albumId,d.albumId+'9'),title+a+a,
    title+a.replace('album-avlist-data','unrelated'),title+'<template>'+a+'</template>',
    title+a.replace('示例乙第6集','示例乙第6集预告'),title+a.replace('示例乙第2集','别的剧第2集'),
    title+a.replace('"contentType":1','"contentType":2'),title+card({...d,latestOrder:5}),
    title+card({...d,latestOrder:7}),title+card({...d,videoCount:31}),
    title+card({...d,epsodelist:[episode(6),episode(6)]}),title+card(listing(31)),
    title+card({...d,latestOrder:'6'}),title+card({}),title+a.replace('{"albumId"','{broken'),
    title+'更新至6集/共30集'
  ]) assert.equal(await current(),0);
});

test('fail closed on bad responses, oversize HTML, malformed UTF-8 and timeout',async t=>{
  let response;
  t.mock.method(globalThis,'fetch',async()=>response());
  const html=title+card(listing());
  for (response of [
    ()=>new Response(html,{status:403}),()=>new Response(html),
    ()=>new Response(html,{headers:{'content-type':'text/html','content-length':'5000000'}}),
    ()=>page(html+' '.repeat(4*1024*1024)),()=>page(Buffer.concat([Buffer.from(html),Buffer.of(255)])),
    ()=>{throw new DOMException('Timed out','TimeoutError');}
  ]) assert.equal(await current(),0);
});
