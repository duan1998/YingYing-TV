'use strict';

const limit=4*1024*1024;

// The album also lists trailers and future broadcast dates. Its "total" field
// includes preview entries. Only accept latestOrder backed by the main episodes.
function count(html,{title,albumId:id,total}) {
  const page=html.replace(/<!--[\s\S]*?-->|<(script|style|template|noscript)\b[^>]*>[\s\S]*?<\/\1\s*>/gi,' ');
  const titles=[...page.matchAll(/<title\b[^>]*>([^<]*)<\/title\s*>/gi)];
  if (titles.length!==1 || !titles[0][1].trim().startsWith(title+'-电视剧-') || !titles[0][1].trim().endsWith('爱奇艺')) return 0;
  let result=0;
  for (const [tag] of page.matchAll(/<input\b[^<>"']*(?:(?:"[^"]*"|'[^']*')[^<>"']*)*>/gi)) {
    if (!tag.includes('album-avlist-data')) continue;
    const attrs=new Map();
    for (const [,key,a,b] of tag.matchAll(/\s+([^\s=/>]+)\s*=\s*(?:"([^"]*)"|'([^']*)')/g)) {
      const name=key.toLowerCase();
      if (attrs.has(name)) return 0;
      attrs.set(name,a??b);
    }
    if (attrs.get('id')!=='album-avlist-data' || attrs.get('type')?.toLowerCase()!=='hidden') continue;
    if (result || !attrs.has('value')) return 0;
    const data=JSON.parse(attrs.get('value').replace(/&(?:quot|#34|#x22);/gi,'"')
      .replace(/&(?:apos|#39|#x27);/gi,"'").replace(/&amp;/gi,'&'));
    if (String(data.albumId)!==id || data.videoCount!==total || !Number.isInteger(data.latestOrder)
        || data.latestOrder<1 || data.latestOrder>total || !Array.isArray(data.epsodelist)) return 0;
    const seen=new Set();
    for (const e of data.epsodelist) {
      if (e.contentType!==1) continue;
      if (!Number.isInteger(e.order) || e.order<1 || e.order>data.latestOrder || seen.has(e.order)
          || typeof e.name!=='string' || e.name.normalize('NFKC').replace(/\s+/g,'')!==title.normalize('NFKC').replace(/\s+/g,'')+'第'+e.order+'集') return 0;
      seen.add(e.order);
    }
    if (seen.size!==data.latestOrder) return 0;
    result=data.latestOrder;
  }
  return result;
}

async function current(config={}) {
  const {title,album:slug,albumId,total}=config;
  if(!title||!/^a_[\w-]{1,90}$/.test(slug||'')||!/^\d{1,30}$/.test(albumId||'')||!Number.isInteger(total)||total<1||total>999)return 0;
  const album='https://www.iqiyi.com/'+slug+'.html';
  try {
    const start=performance.now(),signal=AbortSignal.timeout(8000);
    const r=await fetch(album,{signal,redirect:'error',credentials:'omit',headers:{
      'accept':'text/html','accept-language':'zh-CN,zh;q=0.9'
    }});
    if (r.status!==200 || !r.body || !/^text\/html(?:;|$)/i.test(r.headers.get('content-type')||'')
        || Number(r.headers.get('content-length'))>limit) {
      if (r.body) void r.body.cancel().catch(()=>{});
      return 0;
    }
    const decoder=new TextDecoder('utf-8',{fatal:true});
    let html='',bytes=0;
    for await (const chunk of r.body) {
      bytes+=chunk.length;
      if (signal.aborted || bytes>limit) return 0;
      html+=decoder.decode(chunk,{stream:true});
    }
    const n=count(html+decoder.decode(),config);
    return !signal.aborted && performance.now()-start<8000 ? n : 0;
  } catch { return 0; }
}

module.exports={current};
