'use strict';

const https = require('node:https');
const { randomInt, createHash } = require('node:crypto');
const readline = require('node:readline');
const { URL } = require('node:url');
const subtitles = require('./subtitle-source.cjs');
const episodeScan = require('./episode-scan.cjs');
const ocr = require('./subtitle-ocr.cjs');

// Configure only authorized public application identifiers before packing.
// User-specific credentials belong in the Cindy secret bindings.
const APP_ID = '';
const CHANNEL = '';

const USER_AGENT = 'YingYingTV-Netdisk/1.8.3';
const DEFAULT_TARGET_DIR = '/莹莹卫视';
const REQUEST_TIMEOUT_MS = 25000;

const PROMO_EXT_RE = /\.(jpg|jpeg|png|gif|webp|bmp|txt|url|html|htm|qrcode)$/i;
const VIDEO_EXT_RE = /\.(mp4|mkv|avi|mov|wmv|flv|ts|m2ts|rmvb|webm|m4v|iso)$/i;
const PROMO_SIZE_LIMIT = 5 * 1024 * 1024; // 5 MiB

// Reuse HTTPS connections.
const directAgent = new https.Agent({
  keepAlive: true,
  maxSockets: 4,
});

function reply(message) {
  process.stdout.write(JSON.stringify(message) + '\n');
}

function cleanSecret(raw, cookieName) {
  let value = String(raw || '').trim();
  if (!value) return '';
  const prefixRe = new RegExp(`^${cookieName}\\s*=\\s*`, 'i');
  value = value.replace(prefixRe, '').replace(/;.*$/, '').trim();
  if ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith("'") && value.endsWith("'"))) {
    value = value.slice(1, -1).trim();
  }
  return value;
}

function buildCookieHeader(parts) {
  const entries = [];
  for (const [k, v] of Object.entries(parts)) {
    if (v !== undefined && v !== null && String(v).trim() !== '') {
      entries.push(`${k}=${String(v).trim()}`);
    }
  }
  return entries.join('; ');
}

function parseSetCookies(setCookieHeaders) {
  const map = {};
  if (!Array.isArray(setCookieHeaders)) return map;
  for (const raw of setCookieHeaders) {
    const first = String(raw || '').split(';')[0];
    const eq = first.indexOf('=');
    if (eq <= 0) continue;
    const key = first.slice(0, eq).trim();
    const val = first.slice(eq + 1).trim();
    if (key) map[key] = val;
  }
  return map;
}

function formatBytes(bytes) {
  const n = Number(bytes);
  if (!Number.isFinite(n) || n < 0) return '0 B';
  if (n < 1024) return `${n} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let val = n / 1024;
  let idx = 0;
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024;
    idx += 1;
  }
  return `${val >= 100 ? val.toFixed(0) : val >= 10 ? val.toFixed(1) : val.toFixed(2)} ${units[idx]}`;
}

function normalizePanPath(input, fallback = DEFAULT_TARGET_DIR) {
  let p = String(input || '').trim();
  if (!p) p = fallback;
  p = p.replace(/\\/g, '/').replace(/\/+/g, '/');
  if (!p.startsWith('/')) p = '/' + p;
  if (p.length > 1 && p.endsWith('/')) p = p.slice(0, -1);
  return p;
}

function sanitizeSegment(name) {
  return String(name || '')
    .trim()
    .replace(/[\\/:*?"<>|\r\n\t]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 100);
}

function describeErrno(errno, fallbackMsg) {
  const code = Number(errno);
  const map = {
    '-1': '没有访问权限或操作被拒绝',
    '-6': '百度网盘登录已失效（BDUSS/STOKEN 过期或无效），请到插件设置页更新凭证',
    '-7': '文件名或目录名包含非法字符',
    '-8': '目标路径下已存在同名文件或目录',
    '-9': '文件或分享内容不存在',
    '-12': '提取码错误，请核对 4 位提取码',
    '-62': '触发百度网盘风控/验证码限制，请稍后重试或确认 pan.baidu.com 走本机直连',
    2: '请求参数错误',
    4: '分享链接验证失败或提取码无效',
    12: '目标目录已有同名文件（部分或全部已跳过）',
    105: '分享链接已过期或被取消',
    111: '登录令牌（bdstoken）失效，请重试或更新 BDUSS/STOKEN',
    115: '该分享链接涉及违规或已被系统限制访问',
    120: '单次转存文件数量超过当前账号上限（非会员通常为 500 个）',
    130: '网盘剩余空间不足，无法转存所选文件',
    132: '触发百度网盘删除安全验证（authwidget），请先在网页端或客户端手动删除',
    31034: '操作过于频繁，触发限流，请稍后再试',
  };
  return map[code] || fallbackMsg || `百度网盘接口返回错误 (errno=${code})`;
}

function httpsRequest(urlStr, options = {}) {
  return new Promise((resolve, reject) => {
    const parsed = new URL(urlStr);
    if (!/^[1-9][0-9]{0,15}$/.test(APP_ID) ||
        !/^[A-Za-z0-9_-]{1,64}$/.test(CHANNEL)) {
      reject(new Error('请先在 Node 工作进程中填写获授权的应用编号和渠道标识。'));
      return;
    }
    if (parsed.protocol !== 'https:' || !['pan.baidu.com', 'pcs.baidu.com'].includes(parsed.hostname) ||
        parsed.port || parsed.username || parsed.password ||
        parsed.searchParams.get('app_id') !== APP_ID ||
        (parsed.searchParams.has('channel') && parsed.searchParams.get('channel') !== CHANNEL)) {
      reject(new Error('Unexpected Netdisk endpoint or application configuration'));
      return;
    }
    const method = options.method || 'GET';
    const bodyStr = Buffer.isBuffer(options.body) ? options.body : options.body !== undefined ? String(options.body) : undefined;
    const headers = {
      'User-Agent': USER_AGENT,
      Accept: 'application/json, text/plain, */*',
      'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.8',
      ...(options.headers || {}),
    };
    if (bodyStr !== undefined && !headers['Content-Length']) {
      headers['Content-Length'] = Buffer.byteLength(bodyStr, 'utf8');
    }

    const req = https.request(
      {
        protocol: parsed.protocol,
        hostname: parsed.hostname,
        port: parsed.port || 443,
        path: parsed.pathname + parsed.search,
        method,
        headers,
        agent: directAgent,
        timeout: options.timeoutMs || REQUEST_TIMEOUT_MS,
      },
      (res) => {
        const chunks = [];
        let total = 0;
        const maxBytes = 8 * 1024 * 1024;
        res.on('data', (chunk) => {
          total += chunk.length;
          if (total <= maxBytes) chunks.push(chunk);
        });
        res.on('end', () => {
          const text = Buffer.concat(chunks).toString('utf8');
          resolve({
            status: res.statusCode || 0,
            headers: res.headers || {},
            cookies: parseSetCookies(res.headers?.['set-cookie']),
            text,
          });
        });
      }
    );

    req.on('timeout', () => {
      req.destroy(new Error(`Request timed out after ${options.timeoutMs || REQUEST_TIMEOUT_MS}ms`));
    });
    req.on('error', (err) => reject(err));

    if (bodyStr !== undefined) {
      req.write(bodyStr);
    }
    req.end();
  });
}

function safeJsonParse(text) {
  try {
    return JSON.parse(text,(key,value,ctx)=>{
      if(key==='fs_id' && typeof value==='number' && !Number.isSafeInteger(value)) return ctx?.source || '';
      return value;
    });
  } catch {
    return null;
  }
}

function parseShareInput(rawUrl, explicitPwd) {
  const input = String(rawUrl || '').trim();
  if (!input) {
    throw new Error('缺少分享链接 url');
  }

  // Accept a full share message or a URL.
  const urlMatch = input.match(/https?:\/\/pan\.baidu\.com\/[^\s"'<>]+/i);
  const urlCandidate = urlMatch ? urlMatch[0] : input;

  let parsed;
  try {
    parsed = new URL(urlCandidate);
  } catch {
    throw new Error('分享链接格式无效，请提供完整的 https://pan.baidu.com/s/... 链接');
  }

  if (!/^pan\.baidu\.com$/i.test(parsed.hostname)) {
    throw new Error('仅支持 pan.baidu.com 的百度网盘分享链接');
  }

  let surl = '';
  let shorturl = '';

  const sMatch = parsed.pathname.match(/^\/s\/([A-Za-z0-9_-]+)/);
  if (sMatch) {
    const token = sMatch[1];
    shorturl = token;
    surl = token.startsWith('1') && token.length > 1 ? token.slice(1) : token;
  } else if (/^\/share\/init/i.test(parsed.pathname)) {
    const qSurl = parsed.searchParams.get('surl');
    if (qSurl) {
      surl = qSurl.trim();
      shorturl = surl.startsWith('1') ? surl : '1' + surl;
    }
  }

  if (!surl) {
    throw new Error('无法从链接中解析出分享标识（surl），请确认链接为 pan.baidu.com/s/... 或 pan.baidu.com/share/init?surl=...');
  }

  let pwd = String(explicitPwd || '').trim();
  if (!pwd) {
    pwd = (parsed.searchParams.get('pwd') || '').trim();
  }
  if (!pwd) {
    const inlinePwd = input.match(/(?:提取码|密码|pwd)\s*[:：=]?\s*([A-Za-z0-9]{4})/i);
    if (inlinePwd) pwd = inlinePwd[1];
  }

  return {
    surl,
    shorturl,
    pwd,
    canonicalUrl: `https://pan.baidu.com/s/${shorturl}${pwd ? `?pwd=${encodeURIComponent(pwd)}` : ''}`,
  };
}

function getAuthCookies(request) {
  const secrets = request?.cindy?.secrets || {};
  const bduss = cleanSecret(secrets.bduss, 'BDUSS');
  const stoken = cleanSecret(secrets.stoken, 'STOKEN');
  if (!bduss || !stoken) {
    const missing = [!bduss ? 'BDUSS' : null, !stoken ? 'STOKEN' : null].filter(Boolean).join(' / ');
    const err = new Error(`缺少百度网盘凭证（${missing}），请先在插件设置页或凭证输入卡中填写`);
    err.code = 'MISSING_CREDENTIALS';
    throw err;
  }
  return { BDUSS: bduss, STOKEN: stoken };
}

async function fetchTemplateSession(cookieObj, strict = false) {
  const cookieHeader = buildCookieHeader(cookieObj);
  const url =
    `https://pan.baidu.com/api/gettemplatevariable?fields=%5B%22bdstoken%22%2C%22token%22%2C%22uk%22%2C%22isdocuser%22%2C%22servertime%22%5D&channel=${CHANNEL}&web=1&app_id=${APP_ID}&clienttype=0`;
  const res = await httpsRequest(url, {
    headers: {
      Cookie: cookieHeader,
      Referer: 'https://pan.baidu.com/disk/main',
    },
  });
  const data = safeJsonParse(res.text);
  if (strict && !yySuccess(res,data)) throw Error('session rejected');
  if (!data || Number(data.errno) !== 0 || !data.result || !data.result.bdstoken) {
    const errno = data ? data.errno : res.status;
    const err = new Error(describeErrno(errno, '获取百度网盘会话令牌失败，请检查 BDUSS 和 STOKEN 是否有效'));
    err.errno = errno;
    throw err;
  }
  return {
    bdstoken: String(data.result.bdstoken),
    uk: data.result.uk,
    servertime: data.result.servertime,
  };
}

async function handleStatus(request) {
  const cookieObj = getAuthCookies(request);
  const cookieHeader = buildCookieHeader(cookieObj);

  const session = await fetchTemplateSession(cookieObj);

  const [quotaRes, loginRes] = await Promise.all([
    httpsRequest(
      `https://pan.baidu.com/api/quota?checkfree=1&checkexpire=1&channel=${CHANNEL}&web=1&app_id=${APP_ID}&clienttype=0`,
      {
        headers: {
          Cookie: cookieHeader,
          Referer: 'https://pan.baidu.com/disk/main',
        },
      }
    ),
    httpsRequest(
      `https://pan.baidu.com/api/loginStatus?clienttype=0&app_id=${APP_ID}&web=1&channel=${CHANNEL}`,
      {
        headers: {
          Cookie: cookieHeader,
          Referer: 'https://pan.baidu.com/disk/main',
        },
      }
    ).catch(() => null),
  ]);

  const quotaJson = safeJsonParse(quotaRes.text) || {};
  const loginJson = loginRes ? safeJsonParse(loginRes.text) || {} : {};
  const loginInfo = loginJson.login_info || {};

  const total = Number(quotaJson.total || 0);
  const used = Number(quotaJson.used || 0);
  const free = Math.max(0, total - used);

  return {
    logged_in: true,
    uk: session.uk || loginInfo.uk || null,
    username: loginInfo.username || loginInfo.display_name || null,
    vip_type: loginInfo.vip_type ?? null,
    quota: {
      total_bytes: total,
      used_bytes: used,
      free_bytes: free,
      total_human: formatBytes(total),
      used_human: formatBytes(used),
      free_human: formatBytes(free),
    },
    default_target_dir: normalizePanPath(request.params?.default_target_dir, DEFAULT_TARGET_DIR),
  };
}

async function verifyShareAccess(shareInfo, baseCookies = {}, strict = false) {
  const cookieJar = { ...baseCookies };
  const referer = `https://pan.baidu.com/share/init?surl=${encodeURIComponent(shareInfo.surl)}`;

  if (shareInfo.pwd) {
    const verifyUrl = `https://pan.baidu.com/share/verify?surl=${encodeURIComponent(
      shareInfo.surl
    )}&t=${Date.now()}&channel=${CHANNEL}&web=1&app_id=${APP_ID}&clienttype=0`;
    const body = `pwd=${encodeURIComponent(shareInfo.pwd)}&vcode=&vcode_str=`;
    const verifyRes = await httpsRequest(verifyUrl, {
      method: 'POST',
      body,
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
        Origin: 'https://pan.baidu.com',
        Referer: referer,
        ...(Object.keys(cookieJar).length ? { Cookie: buildCookieHeader(cookieJar) } : {}),
      },
    });
    const verifyJson = safeJsonParse(verifyRes.text);
    if (strict && !yySuccess(verifyRes,verifyJson)) throw Error('verification rejected');
    if (!verifyJson || Number(verifyJson.errno) !== 0) {
      const errno = verifyJson ? verifyJson.errno : verifyRes.status;
      throw new Error(describeErrno(errno, `提取码验证失败 (errno=${errno})`));
    }
    if (verifyRes.cookies.BDCLND) {
      cookieJar.BDCLND = verifyRes.cookies.BDCLND;
    } else if (verifyJson.randsk) {
      cookieJar.BDCLND = encodeURIComponent(String(verifyJson.randsk));
    }
  }

  return cookieJar;
}

async function fetchShareList(shareInfo, cookieJar, sharePath, page = 1, num = 100) {
  const isRoot = !sharePath || sharePath === '/';
  const params = new URLSearchParams({
    shorturl: shareInfo.surl,
    root: isRoot ? '1' : '0',
    page: String(page),
    num: String(Math.min(Math.max(1, Number(num) || 100), 200)),
    order: 'name',
    desc: '0',
    showempty: '0',
    web: '1',
    channel: CHANNEL,
    app_id: APP_ID,
    clienttype: '0',
  });
  if (!isRoot) {
    params.set('dir', sharePath);
  }
  const url = `https://pan.baidu.com/share/list?${params.toString()}`;
  const res = await httpsRequest(url, {
    headers: {
      Cookie: buildCookieHeader(cookieJar),
      Referer: shareInfo.canonicalUrl,
    },
  });
  const data = safeJsonParse(res.text);
  if (!data || Number(data.errno) !== 0) {
    const errno = data ? data.errno : res.status;
    throw new Error(describeErrno(errno, `读取分享目录失败 (errno=${errno})`));
  }
  return data;
}

function mapShareItem(item) {
  const isdir = Number(item.isdir) === 1;
  const size = Number(item.size || 0);
  const filename = String(item.server_filename || '');
  return {
    fs_id: String(item.fs_id),
    filename,
    path: String(item.path || ''),
    isdir,
    size,
    size_human: isdir ? '-' : formatBytes(size),
    mtime: item.server_mtime ? new Date(Number(item.server_mtime) * 1000).toISOString() : null,
    is_video: !isdir && VIDEO_EXT_RE.test(filename),
    is_likely_promo: !isdir && !/^(poster|backdrop)\.jpg$/i.test(filename) && PROMO_EXT_RE.test(filename) && size < PROMO_SIZE_LIMIT,
  };
}

async function handleInspectShare(request) {
  const params = request.params || {};
  const shareInfo = parseShareInput(params.url, params.pwd);
  const autoOpenSingleDir = params.auto_open_single_dir !== false;
  const requestedPath = params.path ? String(params.path).trim() : '';

  const cookieJar = await verifyShareAccess(shareInfo, {});
  let data = await fetchShareList(shareInfo, cookieJar, requestedPath, 1, params.limit || 100);
  let currentPath = requestedPath || '/';
  const drilledFolders = [];

  // Convenience: many shares wrap everything in a single folder; drill in automatically up to 2 levels if requestedPath wasn't specified.
  if (!requestedPath && autoOpenSingleDir) {
    for (let depth = 0; depth < 2; depth += 1) {
      const list = Array.isArray(data.list) ? data.list : [];
      if (list.length === 1 && Number(list[0].isdir) === 1 && list[0].path) {
        drilledFolders.push(String(list[0].server_filename || list[0].path));
        currentPath = String(list[0].path);
        data = await fetchShareList(shareInfo, cookieJar, currentPath, 1, params.limit || 100);
      } else {
        break;
      }
    }
  }

  const items = (Array.isArray(data.list) ? data.list : []).map(mapShareItem);
  return {
    share_url: shareInfo.canonicalUrl,
    surl: shareInfo.surl,
    pwd_used: Boolean(shareInfo.pwd),
    share_id: data.share_id ? String(data.share_id) : null,
    uk: data.uk ? String(data.uk) : null,
    title: data.title || drilledFolders[0] || null,
    current_path: currentPath,
    drilled_folders: drilledFolders,
    total_count: items.length,
    items,
  };
}

async function ensurePanDir(targetDir, bdstoken, cookieHeader, leafOnly=false) {
  const cleanDir = normalizePanPath(targetDir, DEFAULT_TARGET_DIR);
  if (cleanDir === '/') return cleanDir;

  const segments = cleanDir.split('/').filter(Boolean);
  let current = '';
  for (const seg of segments) {
    current += '/' + seg;
    if (leafOnly && current !== cleanDir) continue;
    const createUrl = `https://pan.baidu.com/api/create?a=commit&channel=${CHANNEL}&web=1&app_id=${APP_ID}&clienttype=0&bdstoken=${encodeURIComponent(
      bdstoken
    )}`;
    const body = new URLSearchParams({
      path: current,
      isdir: '1',
      block_list: '[]',
      rtype: '0',
    }).toString();
    const res = await httpsRequest(createUrl, {
      method: 'POST',
      body,
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
        Cookie: cookieHeader,
        Origin: 'https://pan.baidu.com',
        Referer: 'https://pan.baidu.com/disk/main',
      },
    });
    const data = safeJsonParse(res.text);
    // errno 0 = created; -8 = already exists (both are fine)
    if (!data || (Number(data.errno) !== 0 && Number(data.errno) !== -8)) {
      const errno = data ? data.errno : res.status;
      throw new Error(`创建目标目录 ${current} 失败: ${describeErrno(errno)}`);
    }
  }
  return cleanDir;
}

const subtitleHeaders = cookie => ({cookie,ua:USER_AGENT,agent:directAgent});
async function subtitleList(dir,cookie) {
  return (await yyList(dir,cookie,true)).map(mapShareItem);
}
const episodeJobs=new Set();
// Separate from metadata, account, OCR and upload traffic. Each of three
// simultaneous previews reads at most four pieces. Use ordinary HTTPS.
const episodeAgent=new https.Agent({keepAlive:true,maxSockets:12,maxFreeSockets:4});
async function handleEpisodeProbe(request,automatic=null){
  const p=automatic?.params||request.params||{};
  const deadline=automatic?.deadline||Date.now()+89500;
  if(p.readback!==undefined&&(typeof p.readback!=='boolean'||automatic))throw Error('invalid_readback');
  episodeScan.input(p,!!automatic);
  const account=automatic?.account||getAuthCookies(request);
  const cookie=buildCookieHeader(account);
  const session=automatic?.session||await fetchTemplateSession(account,true);
  if(!subtitles.validID(String(session.uk))||(p.publish&&p.expected_uk!==String(session.uk)))
    throw Error('当前网盘账号与目标不符，未执行。');
  const lock=String(session.uk)+'/'+p.dir.normalize('NFKC').toLowerCase();
  if(episodeJobs.has(lock))throw Error('本作品正在比对片头片尾，请勿重复发起。');
  episodeJobs.add(lock);
  try{
    const list=dir=>subtitleList(dir,cookie);
    const folder=p.dir+'/'+episodeScan.folder;
    if(p.readback){
      const reader=require('./marker-readback.cjs');
      const result=await reader.verify(p,{list,owner:String(session.uk),
        headers:{ua:USER_AGENT,cookie:buildCookieHeader({BDUSS:account.BDUSS})}},deadline);
      const current=await fetchTemplateSession(account,true);
      if(String(current.uk)!==p.expected_uk)throw Error('different_account');
      return result;
    }
    let contents;
    const io={list,owner:String(session.uk),headers:{...subtitleHeaders(cookie),agent:episodeAgent,episode:true},
      async prepare(path,latest){
        if(!p.publish||path!==folder)throw Error('invalid_path');
        const current=await fetchTemplateSession(account,true);
        if(String(current.uk)!==p.expected_uk)throw Error('different_account');
        const existing=latest.find(x=>x.filename.toLowerCase()===episodeScan.folder.toLowerCase());
        if(existing&&(!existing.isdir||existing.path!==path))throw Error('folder_conflict');
        if(!existing)await ensurePanDir(path,current.bdstoken,cookie,true);
      },
      async put(doc,until){
        if(!contents)contents=await list(folder);
        const entry=episodeScan.remaining(doc,contents);
        if(!entry)return 'already_present';
        const {filename,bytes}=entry;
        if(!p.publish||!/^v1-[a-f0-9]{24}-[123]\.json$/.test(filename)||bytes.length>512||
            Date.now()+2000>until)throw Error('invalid_marker');
        const path=folder+'/'+filename,key=path.toLowerCase();
        if(uploading.has(key))throw Error('duplicate_request');
        uploading.add(key);
        try{
          const uploaded=await sendUpload(path,bytes,account,Math.min(13500,until-Date.now()+2400));
          if(uploaded.path!==path||Number(uploaded.size)!==bytes.length||!uploaded.fs_id)
            throw Error('unconfirmed');
          const fresh=await yyList(folder,cookie,true);
          const found=fresh.find(f=>f.path===path);
          if(!found||Number(found.isdir)!==0||Number(found.size)!==bytes.length||
              found.fs_id!==String(uploaded.fs_id)||(found.md5&&uploaded.md5&&
              String(found.md5).toLowerCase()!==String(uploaded.md5).toLowerCase()))throw Error('readback');
          // This exact readback is the immediately following duplicate check.
          contents=fresh.map(mapShareItem);
          return 'verified';
        }finally{uploading.delete(key);}
      }};
    return await episodeScan.scan(p,io,deadline,!!automatic);
  }catch{throw Error('片头片尾比对未完成。请核对当前目录和视频 ID，无需再次转存。');}
  finally{episodeJobs.delete(lock);}
}
async function handleSubtitleProbe(request) {
  const {dir,fs_ids}=request.params||{};
  if(!subtitles.validFolder(dir)||!Array.isArray(fs_ids)||fs_ids.length<1||fs_ids.length>12||
      new Set(fs_ids).size!==fs_ids.length||!fs_ids.every(subtitles.validID)) {
    throw Error('只读抽检需提供莹莹卫视作品目录和 1 至 12 个不同的视频 ID。');
  }
  const cookie=buildCookieHeader(getAuthCookies(request));
  const deadline=Date.now()+82000;
  const videos=await subtitleList(dir,cookie).catch(()=>null);
  if(!videos)throw Error('作品目录读取不完整，未抽检。');
  const chosen=fs_ids.map(id=>videos.find(f=>f.fs_id===id));
  if(!chosen.every(f=>subtitles.safeVideo(f,dir)))throw Error('目录下没有精确匹配的视频，未抽检。');
  const result={dir,items:[],pending:[]};
  for(const item of chosen) {
    if(Date.now()+6000>deadline){result.pending.push(item.fs_id);continue;}
    result.items.push(await subtitles.probeOne(item,subtitleHeaders(cookie),Math.min(deadline,Date.now()+39000)));
  }
  return result;
}
// This method has no secret bindings or network access. It shares the same
// evidence rules with post-save checks, even for a short public preview.
const stagedSamples=new Map();
async function readShareSample(request,final) {
  const p=request.params||{};
  try{
    if(!final)return consumeUpload(p,false,stagedSamples);
    const buf=consumeUpload(p,true,stagedSamples);
    if(buf.length>7000000)throw Error();
    const packet=JSON.parse(buf.toString('utf8'));
    if(packet.fs_id!==p.fs_id||packet.name!==p.name)throw Error();
    return await ocr.recognize(packet,'share_preview');
  }catch(e){
    if(['ocr_unavailable','windows_required','language_unavailable','time_budget'].includes(e.publicCode)){
      throw Error('无法完成本机中文 OCR，未确认字幕。');
    }
    throw Error('预览取样包无效、标识不符或读取中断，未确认字幕。');
  }
}
async function handleTransferShare(request) {
  const started=Date.now();
  const params = request.params || {};
  const cookieObj = getAuthCookies(request);
  const shareInfo = parseShareInput(params.url, params.pwd);

  const session = await fetchTemplateSession(cookieObj);
  const cookieJar = await verifyShareAccess(shareInfo, cookieObj);
  const fullCookieHeader = buildCookieHeader(cookieJar);

  // Inspect share to obtain authoritative share_id, uk, and (if fs_ids omitted) selectable files.
  const sharePath = params.path ? String(params.path).trim() : '';
  let shareData = await fetchShareList(shareInfo, cookieJar, sharePath, 1, 200);
  let inspectedPath = sharePath || '/';

  // If user didn't pass fs_ids and root has a single folder, drill into it so we can filter out tiny promo images when videos exist.
  let fsIds = Array.isArray(params.fs_ids)
    ? params.fs_ids.map((id) => String(id).trim()).filter((id) => /^\d+$/.test(id))
    : [];
  const skipPromo = params.skip_promo_images !== false;
  let skippedPromoNames = [];
  let selectedNames = [];

  if (fsIds.length === 0) {
    if (!sharePath) {
      for (let depth = 0; depth < 2; depth += 1) {
        const list = Array.isArray(shareData.list) ? shareData.list : [];
        if (list.length === 1 && Number(list[0].isdir) === 1 && list[0].path) {
          inspectedPath = String(list[0].path);
          shareData = await fetchShareList(shareInfo, cookieJar, inspectedPath, 1, 200);
        } else {
          break;
        }
      }
    }
    const items = (Array.isArray(shareData.list) ? shareData.list : []).map(mapShareItem);
    if (items.length === 0) {
      throw new Error('该分享目录下没有可转存的文件');
    }
    const hasVideoOrDir = items.some((it) => it.is_video || it.isdir);
    const chosen =
      skipPromo && hasVideoOrDir
        ? items.filter((it) => {
            if (it.is_likely_promo) {
              skippedPromoNames.push(it.filename);
              return false;
            }
            return true;
          })
        : items;

    if (chosen.length === 0) {
      throw new Error('过滤引流图片后没有剩余可转存的文件，请显式传入 fs_ids 或设置 skip_promo_images: false');
    }
    fsIds = chosen.map((it) => it.fs_id);
    selectedNames = chosen.map((it) => it.filename);
  }

  const shareId = shareData.share_id ? String(shareData.share_id) : '';
  const fromUk = shareData.uk ? String(shareData.uk) : '';
  if (!shareId || !fromUk) {
    throw new Error('未能从分享页获取 share_id 或分享者 uk，链接可能已失效');
  }

  const baseTargetDir = normalizePanPath(params.target_dir, DEFAULT_TARGET_DIR);
  const subfolder = sanitizeSegment(params.subfolder);
  const finalTargetDir = subfolder ? normalizePanPath(`${baseTargetDir}/${subfolder}`) : baseTargetDir;

  await ensurePanDir(finalTargetDir, session.bdstoken, buildCookieHeader(cookieObj));
  const ownCookie=buildCookieHeader(cookieObj);
  const read=dir=>subtitleList(dir,ownCookie);
  const scope=await subtitles.beforeSave(finalTargetDir,(shareData.list||[]).map(mapShareItem),fsIds,read);

  const ondup = ['newcopy', 'overwrite', 'skip'].includes(params.ondup) ? params.ondup : 'newcopy';
  const transferQuery = new URLSearchParams({
    shareid: shareId,
    from: fromUk,
    ondup,
    async: '1',
    channel: CHANNEL,
    web: '1',
    app_id: APP_ID,
    bdstoken: session.bdstoken,
    clienttype: '0',
  });
  const transferUrl = `https://pan.baidu.com/share/transfer?${transferQuery.toString()}`;
  const fsidlistStr = `[${fsIds.join(',')}]`;
  const body = new URLSearchParams({
    fsidlist: fsidlistStr,
    path: finalTargetDir,
  }).toString();

  const transferRes = await httpsRequest(transferUrl, {
    method: 'POST',
    body,
    headers: {
      'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
      Cookie: fullCookieHeader,
      Origin: 'https://pan.baidu.com',
      Referer: shareInfo.canonicalUrl,
    },
  });

  const transferJson = safeJsonParse(transferRes.text);
  if (!transferJson) {
    throw new Error(`转存接口返回非 JSON 响应 (HTTP ${transferRes.status})`);
  }

  const errno = Number(transferJson.errno);
  if (errno !== 0 && errno !== 12) {
    throw new Error(describeErrno(errno, `转存失败 (errno=${errno})`));
  }

  const transferredList = Array.isArray(transferJson.extra?.list)
    ? transferJson.extra.list.map((entry) => ({
        from: entry.from || null,
        to: entry.to || null,
      }))
    : [];

  const receipt = {
    transferred: true,
    partial_duplicate: errno === 12,
    target_dir: finalTargetDir,
    source_path: inspectedPath,
    file_count: fsIds.length,
    fs_ids: fsIds,
    selected_names: selectedNames,
    skipped_promo_files: skippedPromoNames,
    result_paths: transferredList,
    task_id: transferJson.task_id ? String(transferJson.task_id) : null,
    note:
      errno === 12
        ? `目标目录 ${finalTargetDir} 中部分或全部文件已存在，其余文件已完成转存`
        : `已成功转存 ${fsIds.length} 项到 ${finalTargetDir}`,
  };
  // A saved transfer must never be reissued on a classifier error. Collect
  // only new files with exact readback, on a separate bounded time budget.
  if(scope) {
    try{
      receipt.subtitle_check=await subtitles.afterSave(scope,transferredList,read,
        (item,deadline)=>subtitles.probeOne(item,subtitleHeaders(ownCookie),Math.min(deadline,Date.now()+39000)),started+85000);
    }catch{receipt.subtitle_check={dir:finalTargetDir,items:[],pending:[],reason:'readback_unavailable',unmatched:scope.selected.map(x=>x.filename)};}
    const ids=[...new Set([...receipt.subtitle_check.items.map(x=>x.fs_id),...receipt.subtitle_check.pending])];
    if(ids.length){
      const pending=reason=>({dir:finalTargetDir,items:[],pending:ids,reason});
      if(params.defer_segments===true)receipt.skip_check=pending('season_batch');
      else if(Date.now()+8500>started+89000)receipt.skip_check=pending('time_budget');
      else try{
        receipt.skip_check=await handleEpisodeProbe(null,{account:cookieObj,session,deadline:started+89000,
          params:{dir:finalTargetDir,fs_ids:ids,publish:true,expected_uk:String(session.uk),neighbors:true}});
      }catch{receipt.skip_check=pending('verify_directory_before_retry');}
    }
  }
  return receipt;
}

async function handleListFiles(request, page = 1) {
  const params = request.params || {};
  const cookieObj = getAuthCookies(request);
  const cookieHeader = buildCookieHeader(cookieObj);
  const dir = normalizePanPath(params.dir, DEFAULT_TARGET_DIR);
  const order = ['time', 'name', 'size'].includes(params.order) ? params.order : 'time';
  const desc = params.desc === false ? '0' : '1';
  const num = Math.min(Math.max(1, Number(params.limit) || 50), 200);

  const query = new URLSearchParams({
    dir,
    order,
    desc,
    num: String(num),
    page: String(page),
    showempty: '0',
    web: '1',
    channel: CHANNEL,
    app_id: APP_ID,
    clienttype: '0',
  });
  const url = `https://pan.baidu.com/api/list?${query.toString()}`;
  const res = await httpsRequest(url, {
    headers: {
      Cookie: cookieHeader,
      Referer: 'https://pan.baidu.com/disk/main',
    },
  });
  const data = safeJsonParse(res.text);
  if (!data || Number(data.errno) !== 0) {
    const errno = data ? data.errno : res.status;
    if (Number(errno) === -9) {
      return {
        dir,
        exists: false,
        total_count: 0,
        items: [],
        note: `目录 ${dir} 尚未创建（首次转存时会自动创建）`,
      };
    }
    throw new Error(describeErrno(errno, `读取网盘目录 ${dir} 失败 (errno=${errno})`));
  }

  const items = (Array.isArray(data.list) ? data.list : []).map((item) => {
    const isdir = Number(item.isdir) === 1;
    const size = Number(item.size || 0);
    // Expose a storage checksum only for this application's tiny timing
    // sidecars, so an interrupted upload can be reconciled without editing it.
    const marker = !isdir && dir.startsWith('/莹莹卫视/') && dir.endsWith('/YYTV-首尾') &&
      /^v1-[a-f0-9]{24}-[123]\.json$/.test(item.server_filename||'') &&
      item.path===dir+'/'+item.server_filename && size>=50 && size<=512 && /^[a-f0-9]{32}$/i.test(item.md5||'');
    return {
      fs_id: String(item.fs_id),
      filename: String(item.server_filename || ''),
      ...(marker ? {marker_md5:item.md5.toLowerCase()} : {}),
      path: String(item.path || ''),
      isdir,
      size,
      size_human: isdir ? '-' : formatBytes(size),
      mtime: item.server_mtime ? new Date(Number(item.server_mtime) * 1000).toISOString() : null,
    };
  });

  return {
    dir,
    exists: true,
    total_count: items.length,
    items,
  };
}

async function handleRenameFile(request) {
  const params = request.params || {};
  const cookieObj = getAuthCookies(request);
  const cookieHeader = buildCookieHeader(cookieObj);
  const rawItems = Array.isArray(params.items) ? params.items : [];
  if (rawItems.length === 0) {
    throw new Error('缺少需要重命名的项目列表 items');
  }
  if (rawItems.length > 50) {
    throw new Error('单次最多重命名 50 个项目');
  }

  const filelist = [];
  for (const item of rawItems) {
    const srcPath = normalizePanPath(item?.path, '');
    const newname = sanitizeSegment(item?.newname);
    if (!srcPath || srcPath === '/') {
      throw new Error('重命名路径 path 不能为空且不能为根目录');
    }
    if (!newname) {
      throw new Error(`路径 ${srcPath} 缺少有效的新名称 newname`);
    }
    filelist.push({ path: srcPath, newname });
  }

  const session = await fetchTemplateSession(cookieObj);
  const query = new URLSearchParams({
    opera: 'rename',
    async: '0',
    onnest: 'fail',
    channel: CHANNEL,
    web: '1',
    app_id: APP_ID,
    bdstoken: session.bdstoken,
    clienttype: '0',
  });
  const url = `https://pan.baidu.com/api/filemanager?${query.toString()}`;
  const body = new URLSearchParams({
    filelist: JSON.stringify(filelist),
  }).toString();

  const res = await httpsRequest(url, {
    method: 'POST',
    body,
    headers: {
      'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
      Cookie: cookieHeader,
      Origin: 'https://pan.baidu.com',
      Referer: 'https://pan.baidu.com/disk/main',
    },
  });

  const data = safeJsonParse(res.text);
  if (!data || Number(data.errno) !== 0) {
    const errno = data ? data.errno : res.status;
    throw new Error(describeErrno(errno, `重命名失败 (errno=${errno})`));
  }

  const results = filelist.map((entry, idx) => {
    const infoEntry = Array.isArray(data.info) ? data.info[idx] : null;
    const parent = entry.path.slice(0, entry.path.lastIndexOf('/')) || '';
    return {
      old_path: entry.path,
      new_path: `${parent}/${entry.newname}`,
      newname: entry.newname,
      errno: infoEntry && infoEntry.errno !== undefined ? Number(infoEntry.errno) : 0,
    };
  });

  return {
    renamed: true,
    count: results.length,
    results,
  };
}

async function handleDeleteFiles(request) {
  const params = request.params || {};
  const cookieObj = getAuthCookies(request);
  const cookieHeader = buildCookieHeader(cookieObj);
  const rawPaths = Array.isArray(params.paths) ? params.paths : [];
  if (rawPaths.length === 0) {
    throw new Error('缺少需要删除的文件路径列表 paths');
  }
  if (rawPaths.length > 50) {
    throw new Error('单次最多删除 50 个路径');
  }

  const filelist = [];
  for (const raw of rawPaths) {
    const clean = normalizePanPath(raw, '');
    if (!clean || clean === '/') {
      throw new Error('删除路径不能为空且不能为根目录');
    }
    const depth = clean.split('/').filter(Boolean).length;
    if (depth < 2) {
      throw new Error(`出于安全保护，禁止直接删除顶层目录: ${clean}`);
    }
    filelist.push(clean);
  }

  const session = await fetchTemplateSession(cookieObj);
  const query = new URLSearchParams({
    opera: 'delete',
    async: '0',
    onnest: 'fail',
    channel: CHANNEL,
    web: '1',
    app_id: APP_ID,
    bdstoken: session.bdstoken,
    clienttype: '0',
  });
  const url = `https://pan.baidu.com/api/filemanager?${query.toString()}`;
  const body = new URLSearchParams({
    filelist: JSON.stringify(filelist),
  }).toString();

  const res = await httpsRequest(url, {
    method: 'POST',
    body,
    headers: {
      'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
      Cookie: cookieHeader,
      Origin: 'https://pan.baidu.com',
      Referer: 'https://pan.baidu.com/disk/main',
    },
  });

  const data = safeJsonParse(res.text);
  if (!data || Number(data.errno) !== 0) {
    const errno = data ? data.errno : res.status;
    throw new Error(describeErrno(errno, `删除失败 (errno=${errno})`));
  }

  return {
    deleted: true,
    count: filelist.length,
    paths: filelist,
    task_id: data.taskid ? String(data.taskid) : null,
    note: `已将 ${filelist.length} 项移入百度网盘回收站`,
  };
}

async function handleMoveFiles(request) {
  const params = request.params || {};
  const cookieObj = getAuthCookies(request);
  const cookieHeader = buildCookieHeader(cookieObj);
  const rawPaths = Array.isArray(params.paths) ? params.paths : [];
  if (rawPaths.length === 0) {
    throw new Error('缺少需要移动的文件路径列表 paths');
  }
  if (rawPaths.length > 50) {
    throw new Error('单次最多移动 50 个路径');
  }
  const destDir = normalizePanPath(params.dest, '');
  if (!destDir || destDir === '/') {
    throw new Error('目标目录 dest 不能为空且不能为根目录');
  }

  const filelist = [];
  for (const raw of rawPaths) {
    const clean = normalizePanPath(raw, '');
    if (!clean || clean === '/') {
      throw new Error('移动路径不能为空且不能为根目录');
    }
    const parts = clean.split('/').filter(Boolean);
    if (parts.length < 2) {
      throw new Error(`出于安全保护，禁止直接移动顶层目录: ${clean}`);
    }
    const basename = parts[parts.length - 1];
    filelist.push({
      path: clean,
      dest: destDir,
      newname: basename,
    });
  }

  const session = await fetchTemplateSession(cookieObj);
  await ensurePanDir(destDir, session.bdstoken, cookieHeader);

  const ondup = ['newcopy', 'overwrite', 'skip', 'fail'].includes(params.ondup) ? params.ondup : 'newcopy';
  const query = new URLSearchParams({
    opera: 'move',
    async: '0',
    onnest: 'fail',
    channel: CHANNEL,
    web: '1',
    app_id: APP_ID,
    bdstoken: session.bdstoken,
    clienttype: '0',
  });
  const url = `https://pan.baidu.com/api/filemanager?${query.toString()}`;
  const body = new URLSearchParams({
    filelist: JSON.stringify(filelist.map((it) => ({ ...it, ondup }))),
  }).toString();

  const res = await httpsRequest(url, {
    method: 'POST',
    body,
    headers: {
      'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
      Cookie: cookieHeader,
      Origin: 'https://pan.baidu.com',
      Referer: 'https://pan.baidu.com/disk/main',
    },
  });

  const data = safeJsonParse(res.text);
  if (!data || Number(data.errno) !== 0) {
    const errno = data ? data.errno : res.status;
    throw new Error(describeErrno(errno, `移动失败 (errno=${errno})`));
  }

  return {
    moved: true,
    dest: destDir,
    count: filelist.length,
    paths: filelist.map((it) => it.path),
    task_id: data.taskid ? String(data.taskid) : null,
    note: `已将 ${filelist.length} 项移动到 ${destDir}`,
  };
}

// Upload staging is memory-only. Intermediate calls never receive account credentials.
const MAX_UPLOAD = 16 * 1024 * 1024;
const staged = new Map();
const uploading = new Set();
function consumeUpload(p, final, stagedQueue=staged) {
  const { id, pos, data } = p;
  if (typeof id !== 'string' || !/^[0-9a-f-]{36}$/i.test(id) ||
      !Number.isSafeInteger(pos) || pos < 0 || typeof data !== 'string' ||
      !data.length || data.length > 224000 || data.length % 4 !== 0 ||
      !/^[A-Za-z0-9+/]+={0,2}$/.test(data) || (!final && data.includes('='))) {
    throw new Error('无效的文件分段');
  }
  let parts = stagedQueue.get(id);
  if (!parts) {
    if (pos !== 0 || staged.size >= 4) throw new Error('上传队列已满或分段已失效');
    parts = { offset:0, blocks:[] };
  }
  clearTimeout(parts.timer);
  stagedQueue.delete(id);
  if (parts.offset !== pos || pos + data.length > Math.ceil(MAX_UPLOAD / 3) * 4) {
    throw new Error('文件分段顺序或大小错误');
  }
  parts.blocks.push(Buffer.from(data, 'base64'));
  parts.offset += data.length;
  if (!final) {
    parts.timer = setTimeout(() => stagedQueue.delete(id), 60000);
    parts.timer.unref();
    stagedQueue.set(id, parts);
    return { buffered:true };
  }
  const body = Buffer.concat(parts.blocks);
  if (!body.length || body.length > MAX_UPLOAD || body.length !== p.bytes) throw new Error('文件大小校验失败');
  return body;
}

async function lookupTarget(request, dir, filename) {
  // Refuse to assume a missing name when directory listing was truncated.
  for (let page=1; page<=100; page++) {
    const list = await handleListFiles({cindy:request.cindy, params:{dir, order:'name', desc:false, limit:200}}, page);
    if (!list.exists) throw new Error('目标文件夹不存在，请核对目录');
    const match = list.items.find(item => item.filename.toLowerCase() === filename.toLowerCase());
    if (match) return match;
    if (list.items.length < 200) return null;
  }
  throw new Error('未能完成目录查重，已停止');
}

function multipart(bytes) {
  const boundary = '----YYNetdisk' + require('node:crypto').randomBytes(18).toString('hex');
  return {
    mime:'multipart/form-data; boundary=' + boundary,
    body:Buffer.concat([
      Buffer.from('--' + boundary + '\r\nContent-Disposition: form-data; name="file"; filename="upload.bin"\r\nContent-Type: application/octet-stream\r\n\r\n'),
      bytes, Buffer.from('\r\n--' + boundary + '--\r\n')
    ])
  };
}

async function sendUpload(path, bytes, account) {
  const query = new URLSearchParams({method:'upload',app_id:APP_ID,path,ondup:'newcopy'});
  const part = multipart(bytes);
  const response = await httpsRequest('https://pcs.baidu.com/rest/2.0/pcs/file?' + query, {
    method:'POST', body:part.body, timeoutMs:40000,
    headers:{Cookie:buildCookieHeader({BDUSS:account.BDUSS}), 'Content-Type':part.mime}
  });
  const result = safeJsonParse(response.text);
  const errno = Number(result?.error_code ?? result?.errno ?? 0);
  if (errno || response.status !== 200 || !result?.path) {
    throw new Error('上传未确认 (HTTP ' + response.status + ', errno=' + errno + ')，请先回读目录。');
  }
  return result;
}

async function handleUpload(request) {
  const p = request.params || {};
  const bytes = consumeUpload(p, true);
  const {target_dir:dir, filename} = p;
  const safe = s => typeof s === 'string' && s.length > 0 && s.length <= 255 && s === s.trim() &&
    !s.endsWith('.') && !/[\x00-\x1f\\/:*?"<>|]/.test(s);
  if (typeof dir !== 'string' || !dir.startsWith('/') || dir.length > 1000 ||
      (dir !== '/' && !dir.slice(1).split('/').every(safe)) || !safe(filename)) {
    throw new Error('无效的目标目录或文件名');
  }
  const path = (dir === '/' ? '' : dir) + '/' + filename;
  const lock = path.toLowerCase();
  if (uploading.has(lock)) throw new Error('该文件正在上传，请稍后核对目录');
  uploading.add(lock);
  try {
    const account = getAuthCookies(request);
    const session = await fetchTemplateSession(account);
    if (!session.uk || (p.expected_uk != null && String(session.uk) !== String(p.expected_uk))) {
      throw new Error('当前百度网盘账号与预期不符，未上传');
    }
    const old = await lookupTarget(request, dir, filename);
    if (old) return {status:'skipped', reason:'already_exists', uploaded:false, ...old};
    const result = await sendUpload(path, bytes, account, session);
    if (result.path !== path || Number(result.size) !== bytes.length || !result.fs_id) {
      throw new Error('网盘返回的路径或大小不符，请先核对目录，勿重复上传');
    }
    const found = await lookupTarget(request, dir, filename);
    if (!found || found.isdir || found.path !== path || found.size !== bytes.length ||
        found.fs_id !== String(result.fs_id)) {
      throw new Error('上传已受理，但目录回读尚未确认，请先核对目录，勿重复上传');
    }
    return {status:'uploaded', uploaded:true, verified:true, ...found};
  } finally {
    uploading.delete(lock);
  }
}

// A single library title only. Never consume a caller-provided path, account,
// password, URL or file ID, and never fall back to sharing a parent directory.
const YYTV_ROOT = '/莹莹卫视';
const yySharing = new Set();
const yyCategories = /^(?:莹莹卫视|片库|影库|私人影库|影视(?:资源|合集|剧)?|影片|剧集|电视剧|连续剧|短剧|网剧|电影|电影合集|动画(?:片)?|动漫|国漫|日漫|美漫|番剧|新番|综艺|纪录片|纪录|国产剧|国产|国产电影|华语电影|港台剧|港剧|台剧|泰剧|韩剧|美剧|日剧|英剧|外语电影|欧美剧|欧美电影|日韩剧|儿童|少儿|视频|我的视频|个人视频|家庭视频|照片|相册|图片|文件|文档|备份|我的资源|全部|收藏|其他|其它|movies?|tv(?:shows?)?|shows?|series|films?|anime|videos?|photos?)$/i;

function yyParams(p) {
  if (!p || typeof p !== 'object' || Array.isArray(p) || !Object.hasOwn(p, 'title') ||
      Object.keys(p).some(k => !['title', 'period', 'dry_run', 'expected_stamp'].includes(k))) return null;
  const {title, period = 7, dry_run = true, expected_stamp} = p;
  if (expected_stamp !== undefined && (typeof expected_stamp !== 'string' || !/^[a-f0-9]{64}$/.test(expected_stamp))) return null;
  if (typeof title !== 'string' || title.length < 1 || title.length > 80 || title !== title.trim() ||
      ![0, 1, 7, 30].includes(period) || typeof dry_run !== 'boolean' ||
      !/^[\p{L}\p{N}\p{M} .·！!，、,：（）()《》&’'_-]+$/u.test(title) ||
      !/[\p{L}\p{N}]/u.test(title) || title.includes('..') || title.startsWith('.') || title.endsWith('.')) return null;
  const label = title.normalize('NFKC').replace(/\s+/g, '').replace(/\(\d{4}\)$/, '');
  if (!label || yyCategories.test(label) || /^\d{11,}$/.test(label) || /(?:https?:|pan\.baidu\.com)/i.test(label)) return null;
  return {title, period, dry_run, expected_stamp};
}

function yySuccess(res, data) {
  return res.status === 200 && data && (data.errno === 0 || data.errno === '0') &&
    !data.vcode && !data.vcode_str && !data.captcha && !data.verify_url && !data.need_verify;
}

const YY_PAGE = 200;
const YY_MAX = 2000;
async function yyPage(dir, cookie, page) {
  const q = new URLSearchParams({dir, order:'name', desc:'0', num:String(YY_PAGE), page:String(page), showempty:'1',
    web:'1', channel:CHANNEL, app_id:APP_ID, clienttype:'0'});
  const res = await httpsRequest('https://pan.baidu.com/api/list?' + q, {
    headers:{Cookie:cookie, Referer:'https://pan.baidu.com/disk/main'}, timeoutMs:10000,
  });
  // Preserve integer digits, including IDs beyond Number.MAX_SAFE_INTEGER.
  const data = JSON.parse(res.text, (k,v,ctx) => {
    if (k === 'fs_id' && typeof v === 'number') return ctx?.source ?? (Number.isSafeInteger(v) ? String(v) : '');
    return v;
  });
  if (!yySuccess(res,data) || !Array.isArray(data.list) || data.list.length > YY_PAGE ||
      (data.page != null && Number(data.page) !== page) ||
      [data.truncated,data.is_truncated].some(v => v != null && ![0,'0',false].includes(v)) ||
      (data.dir != null && data.dir !== dir)) throw Error('incomplete');
  return data;
}

async function yyList(dir, cookie, allowEmpty=false) {
  const names = new Set(), ids = new Set(), rows = [];
  let total, promised = false;
  // Without a declared total a full page requires a following page. Never
  // share when a page was duplicated, omitted, truncated or changed mid-read.
  for (let page=1; page<=YY_MAX / YY_PAGE + 1; page++) {
    const data = await yyPage(dir,cookie,page);
    for (const value of [data.total_count,data.total]) {
      if (value === undefined) continue;
      if (!/^\d+$/.test(String(value)) || Number(value) > YY_MAX ||
          (total !== undefined && Number(value) !== total)) throw Error('bad total');
      total = Number(value);
    }
    let more;
    for (const flag of [data.has_more,data.hasmore,data.hasMore]) {
      if (flag === undefined) continue;
      if (![0,'0',false,1,'1',true].includes(flag) || (more !== undefined && more !== !!Number(flag))) throw Error('bad page');
      more = !!Number(flag);
    }
    if (promised && !data.list.length) throw Error('missing page');
    for (const f of data.list) {
      const n = f?.server_filename;
      if (typeof n !== 'string' || !n || /[/\\\p{Cc}\p{Cf}]/u.test(n) || n === '.' || n === '..' ||
          f.path !== dir + '/' + n || ![0,1,'0','1'].includes(f.isdir) ||
          [f.islink,f.is_symlink].some(v => v != null && ![0,'0',false].includes(v)) ||
          typeof f.fs_id !== 'string' || !/^[1-9]\d{0,19}$/.test(f.fs_id) ||
          names.has(n.toLowerCase()) || ids.has(f.fs_id)) throw Error('invalid entry');
      names.add(n.toLowerCase());
      ids.add(f.fs_id);
      rows.push(f);
    }
    if (rows.length > YY_MAX || (total !== undefined && (rows.length > total ||
        (more !== undefined && more !== (rows.length < total))))) throw Error('count mismatch');
    if (data.list.length < YY_PAGE || more === false || total === rows.length) {
      if ((!rows.length && !allowEmpty) || more || (total !== undefined && rows.length !== total)) throw Error('incomplete');
      return rows.sort((a,b)=>a.server_filename < b.server_filename ? -1 : a.server_filename > b.server_filename ? 1 : 0);
    }
    promised = more || total !== undefined;
  }
  throw Error('incomplete');
}

function yyStamp(files) {
  const tuples = files.map(f => [f.server_filename, Number(f.size), Number(f.server_mtime)]);
  return createHash('sha256').update(JSON.stringify(tuples),'utf8').digest('hex');
}

async function yyFolderId(title, cookie) {
  const list = await yyList(YYTV_ROOT,cookie);
  const hit = list.find(f => f.server_filename === title);
  if (!hit || Number(hit.isdir) !== 1) throw Error('folder missing');
  return hit.fs_id;
}

function yyVideoFolder(list, title, id) {
  const normalize = s => s.normalize('NFKC').toLowerCase().replace(/[\s.《》_-]+/g, '');
  const movie = normalize(title).replace(/\(\d{4}\)$/, '');
  const videos = new Set(), captions = [];
  for (const f of list) {
    const name = f.server_filename;
    if (f.fs_id === id || Number(f.isdir) !== 0 ||
        [f.size,f.server_mtime].some(v => !['string','number'].includes(typeof v) ||
          !/^[1-9]\d*$/.test(String(v)) || !Number.isSafeInteger(Number(v)))) return false;
    if (/^(?:(?:poster|backdrop|logo)\.(?:jpe?g|webp|png)|yingying\.json)$/i.test(name)) continue;
    if (/\.(srt|ass|ssa|vtt|sub|idx)$/i.test(name)) {
      captions.push(name.slice(0,name.lastIndexOf('.')).toLowerCase());
      continue;
    }
    if (!VIDEO_EXT_RE.test(name)) return false;
    const stem = name.slice(0,name.lastIndexOf('.')).toLowerCase();
    if (!movie || (!normalize(stem).includes(movie) && !/^(?:s\d{1,3})?e(?:p)?\d{1,4}$|^第?\d{1,4}(?:集|话)?$/i.test(normalize(stem)))) return false;
    videos.add(stem);
  }
  return videos.size > 0 && captions.every(s => videos.has(s) ||
    videos.has(s.replace(/(?:[._-](?:zh|cn|en|zh-cn|zh-hans|zh-hant|chs|cht|eng|简中|繁中|简体|繁体|双语))+$/i,'')));
}

async function handleYYTVShare(request) {
  const p = yyParams(request.params);
  if (!p) return {failure:'invalid'};
  const {title, period, dry_run, expected_stamp} = p;
  const started = Date.now();
  const lock = title.toLowerCase();
  if (yySharing.has(lock)) return {failure:'busy'};
  yySharing.add(lock);
  let submitted = false;
  try {
    const account = getAuthCookies(request);
    const cookie = buildCookieHeader(account);
    const id = await yyFolderId(title,cookie);
    const files = await yyList(YYTV_ROOT + '/' + title,cookie);
    if (!yyVideoFolder(files,title,id)) return {failure:'contents'};
    const stamp = yyStamp(files);
    if (expected_stamp !== undefined && stamp !== expected_stamp) return {failure:'changed'};
    if (dry_run) return {dry_run:true, title, period, stamp};
    const session = await fetchTemplateSession(account, true);
    if (!session.uk || !session.bdstoken) return {failure:'check'};
    // Validate every entry again after session setup. Never follow a moved
    // folder or include additions that were absent from the first listing.
    const latest = await yyList(YYTV_ROOT + '/' + title,cookie);
    if (!yyVideoFolder(latest,title,id) || stamp !== yyStamp(latest) ||
        files.some((f,i) => f.fs_id !== latest[i].fs_id)) return {failure:'changed'};
    if (await yyFolderId(title,cookie) !== id) return {failure:'changed'};
    if (Date.now()-started > 70000) return {failure:'check'};
    const alphabet = 'abcdefghjkmnpqrstuvwxyz23456789';
    const pwd = Array.from({length:4},()=>alphabet[randomInt(alphabet.length)]).join('');
    const q = new URLSearchParams({channel:CHANNEL,clienttype:'0',web:'1',app_id:APP_ID});
    const body = new URLSearchParams({fid_list:'[' + id + ']', schannel:'4', channel_list:'[]',
      period:String(period), pwd, bdstoken:session.bdstoken}).toString();
    submitted = true;
    const res = await httpsRequest('https://pan.baidu.com/share/set?' + q, {
      method:'POST', body, timeoutMs:15000, headers:{
        Cookie:cookie, 'Content-Type':'application/x-www-form-urlencoded; charset=UTF-8',
        Origin:'https://pan.baidu.com', Referer:'https://pan.baidu.com/disk/main',
      },
    });
    const data = safeJsonParse(res.text);
    if (!yySuccess(res,data) || (data.period != null && String(data.period) !== String(period)) ||
        (data.schannel != null && String(data.schannel) !== '4') ||
        (data.pwd != null && data.pwd !== pwd) || (data.public != null && ![0,'0',false].includes(data.public))) {
      return {failure:'unconfirmed'};
    }
    const match = typeof data.link === 'string' &&
      /^https:\/\/pan\.baidu\.com\/s\/(1[a-zA-Z0-9_-]{5,100})(?:\?pwd=([a-zA-Z0-9]{4}))?$/.exec(data.link);
    if (!match || (match[2] && match[2] !== pwd)) return {failure:'unconfirmed'};
    // Some responses omit the code. Verify once without the owner's cookies.
    if (data.pwd !== pwd && match[2] !== pwd) {
      const access = await verifyShareAccess({surl:match[1].slice(1),pwd}, {}, true);
      if (!access.BDCLND) return {failure:'unconfirmed'};
    }
    return {link:'https://pan.baidu.com/s/' + match[1] + '?pwd=' + pwd, title, period, stamp};
  } catch {
    return {failure:submitted ? 'unconfirmed' : 'check'};
  } finally {
    yySharing.delete(lock);
  }
}

// Cancel through the signed-in owner's record list only. The caller's link
// is a local comparison key; it is never requested, logged or returned.
const yyCancelLinks = new Set();
const yyShort = /^https:\/\/pan\.baidu\.com\/s\/(1[A-Za-z0-9_-]{5,100})(?:\?pwd=([a-zA-Z0-9]{4}))?$/;
function yyRecordToken(row) {
  const links = new Set();
  for (const v of [row.shortlink,row.shortLink,row.shorturl,row.shortUrl,row.link]) {
    if (typeof v !== 'string') continue;
    const match = /^(?:https?:\/\/pan\.baidu\.com\/s\/)?(1[A-Za-z0-9_-]{5,100})(?:\?pwd=[a-zA-Z0-9]{4})?$/.exec(v);
    if (match) links.add(match[1]);
  }
  if (links.size>1) throw Error('inconsistent');
  return links.values().next().value;
}

async function yyRecords(cookie, session, token, deadline) {
  const ids=new Set(), matches=[];
  let total, promised=false;
  for (let page=1;page<=30;page++) {
    if (Date.now()>deadline) throw Error('timeout');
    const query=new URLSearchParams({channel:CHANNEL,web:'1',app_id:APP_ID,clienttype:'0',
      page:String(page),num:'100',order:'time',desc:'1',bdstoken:session.bdstoken});
    const res=await httpsRequest('https://pan.baidu.com/share/record?'+query,{
      headers:{Cookie:cookie,Referer:'https://pan.baidu.com/disk/main','Cache-Control':'no-cache'},timeoutMs:10000});
    const data=JSON.parse(res.text,(k,v,ctx)=>typeof v==='number' && !Number.isSafeInteger(v) ? (ctx?.source ?? '') : v);
    if (!yySuccess(res,data) || !Array.isArray(data.list) || data.list.length>100 ||
        (promised && !data.list.length) || (data.page!=null && Number(data.page)!==page) ||
        (data.truncated && data.truncated!=='0')) throw Error('incomplete');
    for (const n of [data.total,data.total_count]) {
      if (n===undefined)continue;
      if (!/^\d+$/.test(String(n)) || Number(n)>3000 || (total!==undefined && Number(n)!==total)) throw Error('total');
      total=Number(n);
    }
    for (const row of data.list) {
      const fields=[row.shareId,row.shareid,row.share_id].filter(v=>v!=null);
      const id=String(fields[0]);
      if (!/^[1-9]\d{0,19}$/.test(id) || fields.some(v=>!['string','number'].includes(typeof v) ||
          String(v)!==id) || ids.has(id)) throw Error('invalid');
      ids.add(id);
      if (yyRecordToken(row)===token) matches.push({id,row});
    }
    const flag=data.has_more ?? data.hasmore ?? data.hasMore;
    if (flag!==undefined && ![0,1,'0','1',true,false].includes(flag))throw Error('invalid');
    if (total!==undefined && (ids.size>total || (flag!==undefined && !!Number(flag)!==(ids.size<total))))throw Error('total');
    if (total===ids.size || (flag!==undefined && !Number(flag)) ||
        (!data.list.length && total===undefined && !Number(flag))) return {matches,ids};
    if (!data.list.length)throw Error('incomplete');
    promised=Number(flag)===1 || total!==undefined;
  }
  throw Error('incomplete');
}

async function yyRecordFolder(row,title,cookie) {
  const expected=YYTV_ROOT+'/'+title;
  const paths=[row.typicalPath,row.typical_path,row.path].filter(v=>v!=null && v!=='');
  if (paths.some(p=>p!==expected)) return false;
  const counts=[row.fileCount,row.file_count,row.fileNum,row.file_num].filter(v=>v!=null);
  if (counts.some(n=>n!==1 && n!=='1')) return false;
  let fileId;
  for (let files of [row.fsIds,row.fs_ids,row.fid_list]) {
    if (files==null)continue;
    if (typeof files==='string' && /^\[\s*\d+\s*\]$/.test(files)) files=[files.slice(1,-1).trim()];
    else if (typeof files==='string' && files.startsWith('[')) files=JSON.parse(files);
    else if (typeof files==='string' && /^[1-9]\d{0,19}$/.test(files)) files=[files];
    if (!Array.isArray(files) || files.length!==1 || !['number','string'].includes(typeof files[0]) ||
        !/^[1-9]\d{0,19}$/.test(String(files[0])) || (fileId && String(files[0])!==fileId)) return false;
    fileId=String(files[0]);
  }
  if (Array.isArray(row.files) && row.files.length!==1) return false;
  if (fileId) return fileId===await yyFolderId(title,cookie);
  // A representative path alone cannot prove a multi-file share is safe to cancel.
  return paths.length>0 && counts.length>0;
}

async function handleCancelYYTVShare(request) {
  const p=request.params;
  if (!p || typeof p!=='object' || Array.isArray(p) || Object.keys(p).some(k=>!['title','link','dry_run'].includes(k)) ||
      !yyParams({title:p.title,dry_run:p.dry_run}) || typeof p.link!=='string') return {failure:'invalid'};
  const match=yyShort.exec(p.link);
  if (!match) return {failure:'invalid'};
  const {title,dry_run=true}=p;
  const token=match[1], lock=title.toLowerCase();
  if (yyCancelLinks.has(token) || yySharing.has(lock)) return {failure:'busy'};
  yyCancelLinks.add(token);yySharing.add(lock);
  let submitted=false, phase='check';
  const start=Date.now();
  try {
    const account=getAuthCookies(request), cookie=buildCookieHeader(account);
    const session=await fetchTemplateSession(account,true);
    if (!session.uk || !session.bdstoken) return {failure:'check'};
    phase='records';
    const {matches}=await yyRecords(cookie,session,token,start+55000);
    if (matches.length===0) return {failure:'missing'};
    if (matches.length!==1) return {failure:'ambiguous'};
    const {row,id}=matches[0];
    phase='folder';
    if (!await yyRecordFolder(row,title,cookie)) return {failure:'ambiguous'};
    if (dry_run) return {matched:true,dry_run:true,cancelled:false};
    if (Date.now()-start>65000) return {failure:'check'};
    const query=new URLSearchParams({channel:CHANNEL,clienttype:'0',web:'1',app_id:APP_ID,bdstoken:session.bdstoken});
    submitted=true;
    const res=await httpsRequest('https://pan.baidu.com/share/cancel?'+query,{
      method:'POST',timeoutMs:15000,body:new URLSearchParams({shareid_list:'['+id+']'}).toString(),
      headers:{Cookie:cookie,Origin:'https://pan.baidu.com',Referer:'https://pan.baidu.com/disk/main',
        'Content-Type':'application/x-www-form-urlencoded; charset=UTF-8'},
    });
    if (!yySuccess(res,safeJsonParse(res.text))) return {failure:'unconfirmed'};
    const after=await yyRecords(cookie,session,token,start+102000);
    if (after.matches.length || after.ids.has(id))return {failure:'unconfirmed'};
    return {matched:true,dry_run:false,cancelled:true,verified:true};
  } catch {
    return {failure:submitted ? 'unconfirmed' : phase};
  } finally {
    yyCancelLinks.delete(token);yySharing.delete(lock);
  }
}

async function dispatch(request) {
  switch (request.method) {
    case 'pan/probe_segments':
      return await handleEpisodeProbe(request);
    case 'pan/probe_subtitles':
      return await handleSubtitleProbe(request);
    case 'pan/preview_chunk':
      return await readShareSample(request,false);
    case 'pan/preview_subtitles':
      return await readShareSample(request,true);
    case 'pan/cancel_yytv_share':
      return await handleCancelYYTVShare(request);
    case 'pan/create_yytv_share':
      return await handleYYTVShare(request);
    case 'pan/upload_chunk':
      return consumeUpload(request.params, false);
    case 'pan/upload_file':
      return await handleUpload(request);
    case 'pan/status':
      return await handleStatus(request);
    case 'pan/inspect_share':
      return await handleInspectShare(request);
    case 'pan/transfer_share':
      return await handleTransferShare(request);
    case 'pan/list_files':
      return await handleListFiles(request);
    case 'pan/rename_file':
      return await handleRenameFile(request);
    case 'pan/delete_files':
      return await handleDeleteFiles(request);
    case 'pan/move_files':
      return await handleMoveFiles(request);
    default: {
      const err = new Error(`Method not found: ${request.method}`);
      err.rpcCode = -32601;
      throw err;
    }
  }
}

readline.createInterface({ input: process.stdin }).on('line', async function (line) {
  if (!line.trim()) return;
  let request;
  try {
    request = JSON.parse(line);
  } catch {
    reply({ jsonrpc: '2.0', id: null, error: { code: -32700, message: 'Parse error' } });
    return;
  }

  try {
    const result = await dispatch(request);
    reply({ jsonrpc: '2.0', id: request.id, result });
  } catch (err) {
    reply({
      jsonrpc: '2.0',
      id: request.id,
      error: {
        code: typeof err?.rpcCode === 'number' ? err.rpcCode : -32000,
        message: err instanceof Error ? err.message : String(err || 'Unknown worker error'),
      },
    });
  }
});
