'use strict';

// The caller verifies the show and both directories. This module makes no I/O calls.
const video = /\.(mp4|mkv|m4v|mov|webm|avi|ts|mts|m2ts|mpg|mpeg|wmv|vob)$/i;
const extra = /预告|預告|花絮|彩蛋|片花|片段|片头|片尾|先导|先導|样片|樣片|试看|試看|抢先看|抢鲜看|解说|混剪|宣传|宣傳|(?<![无無去])[广廣]告|扫码|掃碼|加群|加微|公众号|公眾號|二维码|二維碼|推广|推廣|福利|引流|群号|下载app|幕后|幕後|特辑|番外|合集|全集|合辑|合并|打包|(?:^|[^a-z])(?:ad[s]?|sample|promo|preview|trailer|teaser|extras?|specials?|bonus|recap|pv)(?![a-z])/i;
const digits = '零〇一二两兩三四五六七八九十百';
const words = 'zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen'.split(' ');
const tens = 'twenty thirty forty fifty sixty seventy eighty ninety'.split(' ');
const english = '(?:' + tens.join('|') + ')(?:[ -](?:' + words.slice(1,10).join('|') + '))?|' + words.slice().reverse().join('|');
const number = '(?:[0-9]{1,4}(?![0-9])|[' + digits + ']{1,7}|(?:' + english + ')(?![a-z]))';
const seasonTag = new RegExp('(?:第\\s*)?(' + number + ')\\s*季|(?<![a-z0-9])(?:season|s)[ ._-]*(' + number + ')','g');
const episodeTag = new RegExp('(?:第\\s*)?(' + number + ')\\s*[集话話期回]|第\\s*(' + number + ')|(?<![a-z0-9])(?:episode|ep|e)[ ._-]*(' + number + ')','g');
const range = new RegExp('[0-9' + digits + ']\\s*[集话話期回]?\\s*(?:[-~—–+&,、至到]|\\.\\.)\\s*(?:第|ep?)?\\s*[0-9' + digits + ']');
const normalize = s => typeof s === 'string' ? s.normalize('NFKC').trim().toLowerCase() : '';

function value(s) {
  if (/^\d+$/.test(s)) return Number(s);
  if (/^[a-z]/.test(s)) {
    const [a,b] = s.split(/[ -]/);
    return words.includes(a) ? words.indexOf(a) : (tens.indexOf(a)+2)*10 + (b ? words.indexOf(b) : 0);
  }
  const n = s.replace(/[两兩]/g,'二').replace(/[零〇一二三四五六七八九]/g,
    c => String('零一二三四五六七八九'.indexOf(c === '〇' ? '零' : c)));
  if (/^\d+$/.test(n)) return Number(n);
  const m = /^(?:([1-9])百)?(?:([1-9]?)十([1-9]?)|0([1-9]))?$/.exec(n);
  if (!m) return NaN;
  return Number(m[1]||0)*100 + (m[2] === undefined ? 0 : Number(m[2]||1)*10) + Number(m[3]||m[4]||0);
}

function parse(name, defaultSeason=1) {
  let s = normalize(name).replace(video,'');
  if (!s || /[\\/\x00-\x1f]/.test(s) || extra.test(s)) return null;
  if (/(?:全|共)\s*[\d零一二三四五六七八九十百]+\s*集|集全|(?:^|[^a-z])(?:part|cd|pt)[ ._-]*\d|e\d+e\d/.test(s)) return null;
  if (/[\d集话話期回]\s*[(【\[]?\s*[上中下](?:半|部|篇|集|$|[\s._\])】])/.test(s)) return null;
  if (/(?:19|20)\d{2}(?:年\s*\d{1,2}月|[._-](?:0?[1-9]|1[012])[._-](?:0?[1-9]|[12]\d|3[01])(?![a-z0-9]))/.test(s)) return null;
  // Remove technical numbers before looking for an unmarked episode or a multi-episode range.
  s = s.replace(/(?<!\d)\d{3,5}\s*[x×*]\s*\d{3,5}(?!\d)|(?<!\d)(?:[248]k|(?:2160|1440|1080|720|576|480)[pi]\d*|(?:h|x)[. _-]?26[45]|av1|hdr10\+?)/g,' ')
    .replace(/(?<![a-z0-9])\d+(?:\.\d+)?\s*(?:fps|帧|bit|mbps|kbps|gb|mb)|(?:ddp?|eac|ac|aac|dts|atmos)[ ._-]*\d(?:\.\d)?|(?<![a-z0-9])[257]\.1(?!\d)/g,' ');
  const seasons = new Set(), episodes = new Set();
  s = s.replace(/(?<![a-z0-9])(\d{1,2})x(\d{1,3})(?![a-z0-9])/g, (_,a,b) => {
    seasons.add(Number(a)); episodes.add(Number(b)); return ' ';
  });
  s = s.replace(seasonTag, (_,a,b) => { seasons.add(value(a||b)); return ' '; });
  if (seasons.size>1 || range.test(s)) return null;
  const season = seasons.size ? [...seasons][0] : Number(defaultSeason);
  if (!Number.isInteger(season) || season<1 || season>99) return null;
  s = s.replace(episodeTag, (_,a,b,c) => { episodes.add(value(a||b||c)); return ' '; });
  if (episodes.size>1) return null;
  // Avoid treating an unmarked year, codec, resolution or a release date as an episode.
  const bare = [...s.matchAll(/(?<![a-z0-9])(\d{1,4})(?![a-z0-9])/g)].map(m=>Number(m[1]))
    .filter(n => !(n>=1900 && n<=2099) && ![264,265,360,480,576,720,1080,1440,2160,4320].includes(n));
  if (bare.length>1 || bare.some(n => n>999)) return null;
  if (bare.length) episodes.add(bare[0]);
  const chinese = s.trim();
  if (!episodes.size && new RegExp('^['+digits+']+$').test(chinese)) episodes.add(value(chinese));
  if (episodes.size!==1) return null;
  const episode = [...episodes][0];
  if (!Number.isInteger(episode) || episode<1 || episode>9999 || (episode>=1900 && episode<=2099)) return null;
  return {season,episode};
}

function rank(file) {
  const s = normalize(file.name);
  const res = /4k|uhd|2160|3840[×x*]/.test(s) ? 4 : /1080|fhd/.test(s) ? 3 : /720/.test(s) ? 2 : 1;
  const sub = /无字|無字|无字幕|生肉|(?<![a-z])raw(?![a-z])/.test(s) ? -1 :
    /中字|简中|繁中|簡中|简繁|中英|字幕|双语|雙語|内封|内嵌|內嵌|(?<![a-z])(?:chs|cht|subbed|zh[-_.]?(?:cn|tw|hans|hant))(?![a-z])/.test(s) ? 1 : 0;
  const rate = /(?<![a-z0-9])(\d+(?:\.\d+)?)\s*([km])bps/.exec(s);
  const bps = rate ? Number(rate[1])*(rate[2]==='m' ? 1000 : 1) : 0;
  const high = /高码|高碼|原盘|原盤|remux/.test(s) ? 1 : 0;
  return [res,sub,high,bps,Number(file.size)];
}
function compare(a,b) {
  const x=rank(a),y=rank(b);
  for (let i=0;i<x.length;i++) if (x[i]!==y[i]) return y[i]-x[i];
  const key = f => f.name+'\0'+String(f.fs_id);
  return key(a)<key(b) ? -1 : key(a)>key(b) ? 1 : 0;
}

function plan({title,season=1,existing=[],candidates=[]}) {
  const items=[], ignored=[], have=new Set(), ids=new Set(), picked=new Map();
  const label=typeof title==='string' ? title.replace(/[\\/:*?"<>|\x00-\x1f]+/g,' ').trim().replace(/[. ]+$/,'') : '';
  season=Number(season);
  if (!label || !Number.isInteger(season) || season<1 || season>99) throw new TypeError('Invalid show or season');
  const prefix=normalize(title);
  const describe=f => {
    const s=normalize(f.name);
    return parse(s.startsWith(prefix) ? s.slice(prefix.length) : s,season);
  };
  const file=f => f && Number(f.isdir ?? 0)===0 && video.test(normalize(f.name));
  const ignore=(f,reason)=>ignored.push({name:f && f.name || '',reason});
  for (const f of existing) {
    if (!file(f)) continue;
    const ep=describe(f);
    if (ep && ep.season===season) have.add(ep.episode);
    if (f.fs_id!=null) ids.add(String(f.fs_id));
  }
  for (const f of candidates) {
    if (!file(f)) {ignore(f,'non-video');continue;}
    if (!f.fs_id || !Number.isSafeInteger(Number(f.size)) || Number(f.size)<=0) {ignore(f,'invalid-file');continue;}
    const ep=describe(f);
    if (!ep) {ignore(f,'ambiguous-or-extra');continue;}
    if (ep.season!==season) {ignore(f,'different-season');continue;}
    if (have.has(ep.episode) || ids.has(String(f.fs_id))) {ignore(f,'already-exists');continue;}
    const prior=picked.get(ep.episode);
    if (!prior || compare(f,prior)<0) {
      if (prior) ignore(prior,'duplicate');
      picked.set(ep.episode,f);
    } else ignore(f,'duplicate');
  }
  const base=label+(season>1 && !/季$/.test(label) ? ' 第'+season+'季' : '');
  for (const [episode,f] of [...picked].sort((a,b)=>a[0]-b[0])) {
    if (ids.has(String(f.fs_id))) {ignore(f,'duplicate');continue;}
    ids.add(String(f.fs_id));
    const ext=video.exec(normalize(f.name))[1];
    const targetName=base+' 第'+String(episode).padStart(2,'0')+'集.'+ext;
    items.push({name:f.name,fs_id:f.fs_id,size:f.size,season,episode,targetName});
  }
  return {items,ignored};
}
module.exports={parse,plan};
