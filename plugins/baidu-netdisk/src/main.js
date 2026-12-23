'use strict';

const DEFAULT_CONFIG = {
  defaultTargetDir: '/莹莹卫视',
  skipPromoImages: true,
};

let cachedConfig = null;
const channel = new BroadcastChannel('baidu-netdisk');

async function loadConfig() {
  if (cachedConfig) return cachedConfig;
  try {
    const res = await fetch('/kv');
    if (res.ok) {
      const raw = await res.json();
      cachedConfig = {
        defaultTargetDir:
          typeof raw.defaultTargetDir === 'string' && raw.defaultTargetDir.trim()
            ? raw.defaultTargetDir.trim()
            : DEFAULT_CONFIG.defaultTargetDir,
        skipPromoImages:
          typeof raw.skipPromoImages === 'boolean' ? raw.skipPromoImages : DEFAULT_CONFIG.skipPromoImages,
      };
      return cachedConfig;
    }
  } catch {
    // Fallback to defaults if /kv is unavailable.
  }
  cachedConfig = { ...DEFAULT_CONFIG };
  return cachedConfig;
}

channel.onmessage = async (event) => {
  const data = event.data || {};
  if (data.type === 'settings-changed') {
    cachedConfig = null;
    return;
  }
  if (data.type === 'test-connection' && data.requestId) {
    try {
      const cfg = await loadConfig();
      const response = await cindy.node.request({
        method: 'pan/status',
        params: { default_target_dir: cfg.defaultTargetDir },
        timeoutMs: 30000,
      });
      if (!response.ok) {
        channel.postMessage({
          type: 'test-connection-result',
          requestId: data.requestId,
          ok: false,
          message: response.message || 'Connection test failed',
        });
        return;
      }
      channel.postMessage({
        type: 'test-connection-result',
        requestId: data.requestId,
        ok: true,
        result: response.result,
      });
    } catch (err) {
      channel.postMessage({
        type: 'test-connection-result',
        requestId: data.requestId,
        ok: false,
        message: err instanceof Error ? err.message : String(err || 'Connection test failed'),
      });
    }
  }
};

function sendError(callId, errorCode, message) {
  return cindy.send({
    type: 'tool-result',
    callId,
    ok: false,
    errorCode,
    message: String(message || 'Operation failed'),
  });
}

// File access belongs to the current tool call. No absolute local path reaches the worker.
async function uploadFile(callId, args) {
  const path = typeof args.local_path === 'string' ? args.local_path.replace(/\\/g, '/') : '';
  const parts = path.split('/');
  const localSegment = s => /^[a-zA-Z0-9_][a-zA-Z0-9._-]{0,63}$/.test(s) &&
    !s.endsWith('.') && !/^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\.|$)/i.test(s);
  if (path.length > 256 || parts.length > 16 || !parts.every(localSegment)) {
    return sendError(callId, 'INVALID_LOCAL_PATH', '当前任务内请使用英文或数字组成的相对路径，例如 art-upload/01.jpg。可先复制文件到此路径，网盘目录和文件名可以用中文。');
  }
  const leaf = args.filename === undefined ? parts[parts.length - 1] : args.filename;
  const dir = args.target_dir;
  const valid = s => typeof s === 'string' && s.length > 0 && s.length <= 255 &&
    s.trim() === s && !s.endsWith('.') && !/[\x00-\x1f\\/:*?"<>|]/.test(s);
  if (!valid(leaf) || typeof dir !== 'string' || dir.length > 1000 || !dir.startsWith('/') ||
      (dir !== '/' && !dir.slice(1).split('/').every(valid)) ||
      (args.expected_uk !== undefined && !/^\d{1,24}$/.test(String(args.expected_uk)))) {
    return sendError(callId, 'INVALID_PARAMS', '请指定任务内的相对文件路径、网盘绝对目录和有效文件名。');
  }
  const send = (method, params) => cindy.node.request({
    method, callId, cancelWithCall: true, params, timeoutMs: 90000,
  });
  try {
    const read = await cindy.fs({callId, root:'workdir', op:'read', path, encoding:'base64'});
    if (!read.ok || typeof read.content !== 'string' || !read.content.length) {
      return sendError(callId, 'FILE_READ_FAILED', read.message || '文件为空或无法读取。');
    }
    const data = read.content;
    const bytes = data.length / 4 * 3 - (data.endsWith('==') ? 2 : data.endsWith('=') ? 1 : 0);
    if (bytes < 1 || bytes > 16 * 1024 * 1024 || (read.bytes != null && read.bytes !== bytes)) {
      return sendError(callId,'INVALID_FILE_SIZE','文件大小无效，单个文件最多 16 MiB。');
    }
    // Stay below the 256 KiB JSON-RPC params limit, even with UTF-8 paths.
    const id = crypto.randomUUID();
    const step = 224000;
    for (let pos = 0; pos < data.length; pos += step) {
      const final = pos + step >= data.length;
      const packet = {id, pos, data:data.slice(pos, pos+step)};
      if (final) Object.assign(packet, {bytes, target_dir:dir, filename:leaf, expected_uk:args.expected_uk});
      const reply = await send(final ? 'pan/upload_file' : 'pan/upload_chunk', packet);
      if (!reply.ok) return sendError(callId, reply.errorCode || 'UPLOAD_FAILED', reply.message || '上传未确认，请先核对目录。');
      if (final) return cindy.send({type:'tool-result', callId, ok:true, result:reply.result});
    }
  } catch {
    return sendError(callId, 'UPLOAD_UNCONFIRMED', '文件读取或上传中断，先检查网盘目录再决定是否重试。');
  }
}

async function createYYTVShare(callId, args) {
  if (Array.isArray(args) || Object.keys(args).some(k => !['title','period','dry_run','expected_stamp'].includes(k)) ||
      typeof args.title !== 'string' || !args.title.length || args.title.length > 80 ||
      (args.period !== undefined && ![1,7,30,0].includes(args.period)) ||
      (args.expected_stamp !== undefined && (typeof args.expected_stamp !== 'string' || !/^[a-f0-9]{64}$/.test(args.expected_stamp))) ||
      (args.dry_run !== undefined && typeof args.dry_run !== 'boolean')) {
    return sendError(callId,'INVALID_PARAMS','仅支持精确的作品目录名 title、有效期 period、预演开关 dry_run 和预演指纹 expected_stamp。');
  }
  const {title, period = 7, dry_run = true} = args;
  const messages = {
    invalid:'请填写莹莹卫视下的单个作品目录名，保留年份，不要填写路径或分类。',
    busy:'该作品正在处理，请先核对已有分享。',
    check:'未能确认账号和完整作品目录。请核对登录、权限、验证提示及目录名。',
    changed:'作品目录已变化，已停止创建。',
    contents:'目录缺少可确认的正片，或含子目录、无关文件等，已停止创建。',
    unconfirmed:'分享结果尚未确认。请先在百度网盘核对分享记录及私密状态，勿重复创建。',
  };
  try {
    const response = await cindy.node.request({
      method:'pan/create_yytv_share', callId, cancelWithCall:true,
      params:{title,period,dry_run,expected_stamp:args.expected_stamp}, timeoutMs:115000,
    });
    const r = response.result;
    if (response.ok && r && Object.hasOwn(messages,r.failure)) {
      return sendError(callId,'SHARE_' + r.failure.toUpperCase(),messages[r.failure]);
    }
    if (response.ok && r && r.title === title && r.period === period &&
        typeof r.stamp === 'string' && /^[a-f0-9]{64}$/.test(r.stamp) &&
        (args.expected_stamp === undefined || r.stamp === args.expected_stamp) &&
        (dry_run ? r.dry_run === true && !r.link :
          typeof r.link === 'string' && /^https:\/\/pan\.baidu\.com\/s\/1[A-Za-z0-9_-]{5,100}\?pwd=[A-Za-z0-9]{4}$/.test(r.link))) {
      return cindy.send({type:'tool-result',callId,ok:true,result:dry_run ?
        {dry_run:true,title,period,stamp:r.stamp} : {link:r.link,title,period,stamp:r.stamp}});
    }
  } catch { /* No raw network or IPC diagnostics in tool results. */ }
  return sendError(callId,'SHARE_UNCONFIRMED',dry_run ? messages.check : messages.unconfirmed);
}

async function cancelYYTVShare(callId, args) {
  if (Array.isArray(args) || Object.keys(args).some(k => !['title','link','dry_run'].includes(k)) ||
      typeof args.title !== 'string' || !args.title || args.title.length>80 ||
      typeof args.link !== 'string' || !/^https:\/\/pan\.baidu\.com\/s\/1[A-Za-z0-9_-]{5,100}(?:\?pwd=[A-Za-z0-9]{4})?$/.test(args.link) ||
      (args.dry_run !== undefined && typeof args.dry_run !== 'boolean')) {
    return sendError(callId,'INVALID_PARAMS','需要精确的一级作品目录名及原分享短链接。');
  }
  const {title,link,dry_run=true}=args;
  const messages={
    invalid:'只允许指定一个作品目录和精确短链接。',
    busy:'该分享正在处理。',
    check:'分享记录不完整、账号不可用或需安全验证，未取消。',
    records:'分享清单无法完整读取，未提交取消。',
    folder:'无法核实作品目录，未提交取消。',
    missing:'分享记录中没有该短链接，未提交取消。',
    ambiguous:'无法唯一确认该分享及其作品目录，未提交取消。',
    unconfirmed:'取消结果未确认，请先核对分享记录，不要重复提交。',
  };
  try {
    const reply=await cindy.node.request({method:'pan/cancel_yytv_share',callId,cancelWithCall:true,
      params:{title,link,dry_run},timeoutMs:115000});
    const r=reply.result;
    if(reply.ok && r && typeof r.failure==='string' && Object.hasOwn(messages,r.failure)) {
      return sendError(callId,'CANCEL_'+r.failure.toUpperCase(),messages[r.failure]);
    }
    if(reply.ok && r && r.matched===true && r.dry_run===dry_run &&
        (dry_run ? r.cancelled===false : r.cancelled===true && r.verified===true)) {
      return cindy.send({type:'tool-result',callId,ok:true,result:dry_run ?
        {matched:true,dry_run:true,cancelled:false} : {matched:true,dry_run:false,cancelled:true,verified:true}});
    }
  } catch { /* Never pass through host or network messages. */ }
  return sendError(callId,'CANCEL_UNCONFIRMED',dry_run ? messages.check : messages.unconfirmed);
}

async function checkPreview(callId,args) {
  const {local_path:path,fs_id,name}=args;
  if(typeof path!=='string'||path.length>220||!/^([a-z0-9_-]{1,64}\/){0,8}[a-z0-9_-]{1,64}\.json$/i.test(path)||
     typeof fs_id!=='string'||!/^[1-9]\d{0,19}$/.test(fs_id)||typeof name!=='string'||!name||name.length>245) {
    return sendError(callId,'INVALID_PARAMS','请指定本任务内的预览取样包相对路径和视频原名、ID。');
  }
  try{
    const r=await cindy.fs({callId,root:'workdir',op:'read',path,encoding:'base64'});
    if(!r.ok||!r.content||r.content.length>9333336)throw Error();
    const bytes=r.content.length/4*3-(r.content.endsWith('==')?2:r.content.endsWith('=')?1:0);
    const id=crypto.randomUUID();
    for(let pos=0;pos<r.content.length;pos+=224000) {
      const final=pos+224000>=r.content.length,params={id,pos,data:r.content.slice(pos,pos+224000)};
      if(final)Object.assign(params,{bytes,fs_id,name});
      const result=await cindy.node.request({method:final?'pan/preview_subtitles':'pan/preview_chunk',params,
        callId,cancelWithCall:true,timeoutMs:55000});
      if(!result.ok) return sendError(callId,'OCR_UNCONFIRMED',result.message||'未能确认预览字幕。');
      if(final)return cindy.send({type:'tool-result',callId,ok:true,result:result.result});
    }
  } catch {return sendError(callId,'PREVIEW_ERROR','预览取样文件读取失败或过大，未能确认字幕。');}
}
cindy.onHostMessage(async function (msg) {
  if (!msg) return;
  if (msg.type === 'host-context-changed') {
    channel.postMessage({ type: 'host-context-changed' });
    return;
  }
  if (msg.type !== 'tool-call') return;

  const args = msg.args && typeof msg.args === 'object' ? msg.args : {};
  if (msg.tool === 'preview_subtitles') return checkPreview(msg.callId,args);
  if (msg.tool === 'cancel_yytv_share') return cancelYYTVShare(msg.callId,args);
  if (msg.tool === 'create_yytv_share') return createYYTVShare(msg.callId,args);
  const cfg = await loadConfig();

  if (msg.tool === 'upload_file') return uploadFile(msg.callId, args);
  let method = '';
  let params = {};
  let timeoutMs = 45000;

  if (msg.tool === 'probe_segments') {
    method='pan/probe_segments';
    params={dir:args.dir,fs_ids:args.fs_ids,publish:args.publish===true,
      neighbors:args.neighbors===true,expected_uk:args.expected_uk,preload_fs_ids:args.preload_fs_ids,
      season_from:args.season_from,season_mask:args.season_mask,season_only:args.season_only,focus:args.focus,
      readback:args.readback,expect_preview:args.expect_preview};
    timeoutMs=115000;
  } else if (msg.tool === 'probe_subtitles') {
    method='pan/probe_subtitles';
    params={dir:args.dir,fs_ids:args.fs_ids};
    timeoutMs=110000;
  } else if (msg.tool === 'check_status') {
    method = 'pan/status';
    params = { default_target_dir: cfg.defaultTargetDir };
  } else if (msg.tool === 'inspect_share') {
    if (!args.url || typeof args.url !== 'string' || !args.url.trim()) {
      await sendError(msg.callId, 'INVALID_PARAMS', 'Parameter "url" is required and must be a non-empty Baidu Netdisk share URL.');
      return;
    }
    method = 'pan/inspect_share';
    params = {
      url: args.url.trim(),
      pwd: typeof args.pwd === 'string' ? args.pwd.trim() : '',
      path: typeof args.path === 'string' ? args.path.trim() : '',
      auto_open_single_dir: args.auto_open_single_dir !== false,
    };
  } else if (msg.tool === 'transfer_share') {
    if (!args.url || typeof args.url !== 'string' || !args.url.trim()) {
      await sendError(msg.callId, 'INVALID_PARAMS', 'Parameter "url" is required and must be a non-empty Baidu Netdisk share URL.');
      return;
    }
    method = 'pan/transfer_share';
    params = {
      url: args.url.trim(),
      pwd: typeof args.pwd === 'string' ? args.pwd.trim() : '',
      fs_ids: Array.isArray(args.fs_ids) ? args.fs_ids : [],
      path: typeof args.path === 'string' ? args.path.trim() : '',
      target_dir:
        typeof args.target_dir === 'string' && args.target_dir.trim()
          ? args.target_dir.trim()
          : cfg.defaultTargetDir,
      subfolder: typeof args.subfolder === 'string' ? args.subfolder.trim() : '',
      defer_segments: args.defer_segments === true,
      skip_promo_images:
        typeof args.skip_promo_images === 'boolean' ? args.skip_promo_images : cfg.skipPromoImages,
      ondup: typeof args.ondup === 'string' ? args.ondup : 'newcopy',
    };
    timeoutMs = 115000;
  } else if (msg.tool === 'list_files') {
    method = 'pan/list_files';
    params = {
      dir:
        typeof args.dir === 'string' && args.dir.trim()
          ? args.dir.trim()
          : cfg.defaultTargetDir,
      order: typeof args.order === 'string' ? args.order : 'time',
      desc: args.desc !== false,
      limit: typeof args.limit === 'number' ? args.limit : 50,
    };
  } else if (msg.tool === 'rename_file') {
    const items = Array.isArray(args.items) ? args.items : [];
    if (items.length === 0) {
      await sendError(msg.callId, 'INVALID_PARAMS', 'Parameter "items" is required and must be a non-empty array of { path, newname }.');
      return;
    }
    method = 'pan/rename_file';
    params = { items };
  } else if (msg.tool === 'delete_files') {
    const paths = Array.isArray(args.paths) ? args.paths : [];
    if (paths.length === 0) {
      await sendError(msg.callId, 'INVALID_PARAMS', 'Parameter "paths" is required and must be a non-empty array of full file paths.');
      return;
    }
    method = 'pan/delete_files';
    params = { paths };
  } else if (msg.tool === 'move_files') {
    const paths = Array.isArray(args.paths) ? args.paths : [];
    if (paths.length === 0) {
      await sendError(msg.callId, 'INVALID_PARAMS', 'Parameter "paths" is required and must be a non-empty array of full file paths.');
      return;
    }
    if (!args.dest || typeof args.dest !== 'string' || !args.dest.trim()) {
      await sendError(msg.callId, 'INVALID_PARAMS', 'Parameter "dest" is required and must be a destination folder path.');
      return;
    }
    method = 'pan/move_files';
    params = {
      paths,
      dest: args.dest.trim(),
      ondup: typeof args.ondup === 'string' ? args.ondup : 'newcopy',
    };
  } else {
    await sendError(msg.callId, 'UNKNOWN_TOOL', `Unknown tool: ${msg.tool}`);
    return;
  }

  const response = await cindy.node.request({
    method,
    callId: msg.callId,
    cancelWithCall: true,
    params,
    timeoutMs,
  });

  if (!response.ok) {
    await sendError(
      msg.callId,
      response.errorCode || 'BAIDU_NETDISK_ERROR',
      response.message || 'Baidu Netdisk request failed.'
    );
    return;
  }

  await cindy.send({
    type: 'tool-result',
    callId: msg.callId,
    ok: true,
    result: response.result,
  });
});
