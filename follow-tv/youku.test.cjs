'use strict';
const test=require('node:test');
const assert=require('node:assert/strict');
const current=()=>require('./youku.cjs').current({show:id,title:'山海试播'});
const entry='https://tv.youku.com/';
const id='demo_show_id';
const href='//v.youku.com/video?s='+id+'&amp;scm=card';
const anchor=(label='独播 更新至8集 山海试播',url=href)=>
  '<a data-module="list" href="'+url+'" target="_blank" title="" aria-label="'+label+'">海报</a>';
const page=html=>new Response(html,{headers:{'content-type':'text/html; charset=utf-8'}});
const redirect=location=>new Response(null,{status:302,headers:{location}});

test('one timeout for the full official redirect chain, no video request',async t=>{
  const calls=[],timeouts=[],signals=new Set();
  const timeout=AbortSignal.timeout.bind(AbortSignal);
  t.mock.method(AbortSignal,'timeout',ms=>{timeouts.push(ms);return timeout(ms);});
  t.mock.method(globalThis,'fetch',async (url,opt)=>{
    calls.push([url,opt.redirect]);signals.add(opt.signal);
    if (calls.length===1) return redirect('https://www.youku.com/channel/webtv');
    if (calls.length===2) return redirect('/ku/webtv');
    return page(anchor()+anchor()+anchor('全99集 邻剧'));
  });
  assert.equal(await current(),8);
  assert.deepEqual(calls,[[entry,'manual'],['https://www.youku.com/channel/webtv','manual'],['https://www.youku.com/ku/webtv','manual']]);
  assert.deepEqual(timeouts,[8000]);
  assert.equal(signals.size,1);
});

test('reordered and single-quoted attributes, full episodes and split UTF-8',async t=>{
  const html="<A aria-label='全&nbsp;２４ 集 山海试播' title='' href='https://v.youku.com/video?scm=x&amp;s="+id+"'>正文</A>";
  const data=Buffer.from(html);
  const split=data.indexOf(Buffer.from('隐'))+1;
  t.mock.method(globalThis,'fetch',async ()=>page(new ReadableStream({
    start(c){c.enqueue(data.subarray(0,split));c.enqueue(data.subarray(split));c.close();}
  })));
  assert.equal(await current(),24);
});

test('require exact ID, host, complete title and episode status on one real link',async t=>{
  let body;
  t.mock.method(globalThis,'fetch',async ()=>page(body));
  for (body of [
    anchor('独播 更新至8集 山海试播 第二季'),anchor('独播 更新至8集 山海试播花絮'),
    anchor('预告 更新至99集 山海试播'),anchor('更新至0集 山海试播'),anchor('全2026集 山海试播'),
    anchor('独播 全8集 另一部剧'),anchor('山海试播'),anchor(undefined,href.replace(id,id+'a')),
    anchor(undefined,href.replace('?s=','?xs=')),anchor(undefined,href+'&amp;s=other'),
    anchor(undefined,href.replace('v.youku.com','v.youku.com.invalid')),
    anchor(undefined,href.replace('/video?','/channel?')),
    anchor().replace(' href=',' data-href='),anchor().replace(' aria-label=',' data-aria-label='),
    anchor().replace(' title=""',' href="//v.youku.com/video?s=other"'),
    anchor('独播 全99集 邻剧')+anchor(undefined,href.replace(id,'different')),
    anchor()+anchor('全28集 山海试播'),
    '<script>'+anchor()+'</script><!--'+anchor()+'--><template>'+anchor()+'</template>',
    '<a href="'+href+'"></a><a aria-label="独播 更新至8集 山海试播"></a>'
  ]) assert.equal(await current(),0);
});

test('untrusted or cyclic redirects cannot cause extra downloads',async t=>{
  let location,calls;
  t.mock.method(globalThis,'fetch',async ()=>{calls++;return redirect(location);});
  for (location of ['https://example.invalid/ku/webtv','https://www.youku.com/other',
    'https://www.youku.com/ku/webtv?s=ad','http://www.youku.com/channel/webtv',href,entry]) {
    calls=0;
    assert.equal(await current(),0);
    assert.equal(calls,1);
  }
  calls=0;location='https://www.youku.com/ku/webtv';
  assert.equal(await current(),0);
  assert.equal(calls,2);
});

test('connection failure, timeout, non-HTML, errors and oversized pages fail closed',async t=>{
  let reply;
  t.mock.method(globalThis,'fetch',async ()=>reply());
  for (reply of [
    ()=>{throw new TypeError('connection');},
    ()=>{throw new DOMException('timeout','TimeoutError');},
    ()=>new Response(anchor(),{headers:{'content-type':'application/json'}}),
    ()=>new Response(anchor(),{status:503,headers:{'content-type':'text/html'}}),
    ()=>page(anchor()+' '.repeat(4*1024*1024)),
    ()=>page(new Uint8Array([0xff]))
  ]) assert.equal(await current(),0);
});
