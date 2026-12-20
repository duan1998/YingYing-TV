'use strict';

const entry='https://tv.youku.com/';
// Both observed redirects are the TV index. Never follow individual video links.
const destinations=new Set(['https://www.youku.com/channel/webtv','https://www.youku.com/ku/webtv']);
const limit=4*1024*1024;

function card(tag,show,title) {
  const fields=new Map();
  for (const m of tag.matchAll(/([^\s=/>]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/g)) {
    const key=m[1].toLowerCase();
    if (key!=='href' && key!=='aria-label') continue;
    if (fields.has(key)) return 0;
    fields.set(key,m[2]??m[3]??m[4]);
  }
  const href=fields.get('href');
  if (!href || !/^(?:https:)?\/\/v\.youku\.com\/video\?/i.test(href)) return 0;
  let link;
  try { link=new URL(href.replace(/&(?:amp|#38|#x26);/ig,'&'),entry); } catch { return 0; }
  const ids=link.searchParams.getAll('s');
  if (ids.length!==1 || ids[0]!==show) return 0;
  const label=(fields.get('aria-label')||'').normalize('NFKC')
    .replace(/&(?:nbsp|#160|#xA0|#32);/ig,' ').replace(/\s+/g,' ').trim();
  const match=/^(?:(?:独播|优酷独播|热播|电视剧|新上线|限免中?|会员(?:专享)?|VIP) )*(?:更新至 *第?|全) *([0-9]{1,3}) *集 *(.+)$/i.exec(label);
  return match && match[2]===title.normalize("NFKC") ? Number(match[1]) : 0;
}

function count(html,show,title) {
  const visible=html.replace(/<!--[\s\S]*?-->|<(script|style|template|noscript)\b[^>]*>[\s\S]*?<\/\1\s*>/gi,' ');
  let result=0;
  for (const m of visible.matchAll(/<a\s[^<>]{0,32768}>/gi)) {
    if (!m[0].includes(show)) continue;
    const n=card(m[0],show,title);
    if (!n) continue;
    if (result && result!==n) return 0; // conflicting cards, retry next time
    result=n;
  }
  return result;
}

async function current({show,title}={}) {
  if(!title||!/^[a-z0-9_-]{1,80}$/i.test(show||''))return 0;
  try {
    const started=performance.now();
    const signal=AbortSignal.timeout(8000);
    const seen=new Set();
    let url=entry;
    while (!seen.has(url)) {
      seen.add(url);
      const r=await fetch(url,{signal,redirect:'manual',credentials:'omit',headers:{
        'accept':'text/html','accept-language':'zh-CN,zh;q=0.9',
        'user-agent':'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/127.0.0.0 Safari/537.36'
      }});
      if ([301,302,303,307,308].includes(r.status)) {
        if (r.body) void r.body.cancel().catch(()=>{});
        const next=new URL(r.headers.get('location')||'',url).href;
        if (!destinations.has(next)) return 0;
        url=next;
        continue;
      }
      if (r.status!==200 || !/^text\/html(?:;|$)/i.test(r.headers.get('content-type')||'')
          || Number(r.headers.get('content-length'))>limit || !r.body) {
        if (r.body) void r.body.cancel().catch(()=>{});
        return 0;
      }
      const decoder=new TextDecoder('utf-8',{fatal:true});
      let html='',bytes=0;
      for await (const part of r.body) {
        bytes+=part.length;
        if (bytes>limit || signal.aborted) return 0;
        html+=decoder.decode(part,{stream:true});
      }
      const episodes=count(html+decoder.decode(),show,title);
      return !signal.aborted && performance.now()-started<8000 ? episodes : 0;
    }
  } catch { /* No verified listing this round. */ }
  return 0;
}

module.exports={current};
