'use strict';

const DEFAULT_DIR = '/莹莹卫视';
const channel = new BroadcastChannel('baidu-netdisk');
let currentLang = 'en';

const I18N = {
  'zh-CN': {
    credsTitle: '账号凭证（系统加密存储）',
    credsHintHtml:
      '在浏览器打开 <a class="console-link" href="https://pan.baidu.com/">pan.baidu.com ↗</a> 登录后，按 F12 → Application → Cookies → https://pan.baidu.com，分别复制 BDUSS 和 STOKEN。',
    bdussPlaceholder: '粘贴 BDUSS 值（可带或不带 BDUSS= 前缀）',
    stokenPlaceholder: '粘贴 STOKEN 值（可带或不带 STOKEN= 前缀）',
    save: '保存',
    clear: '清除',
    saveSettings: '保存设置',
    testBtn: '测试连接与空间',
    testing: '正在检测登录态与空间...',
    saved: '已保存',
    savedTail: (tail) => `已保存 (…${tail})`,
    notSaved: '未配置',
    dirTitle: '默认转存设置',
    dirLabel: '默认转存目录',
    skipPromo: '未指定具体文件时，自动跳过小于 5MB 的引流广告图片/文本',
    tipsTitle: '保持凭证长期不掉的建议',
    tips: [
      '本插件默认不继承代理环境变量，直接走本机直连；建议在代理分流规则中把 *.baidu.com 设为 DIRECT，避免节点切换触发异地风控。',
      '请勿将登录凭证发到聊天或代码仓库。退出登录或更改密码后，如连接失效，可在这里清除旧凭证。',
      '仅在需要看片时按需调用，不刷高频接口，通常可稳定维持数周至数月。',
    ],
    emptyValue: '请先输入内容后再保存。',
    secretSaved: (k) => `${k.toUpperCase()} 已加密保存到系统保险库。`,
    secretCleared: (k) => `${k.toUpperCase()} 已清除。`,
    secretFailed: (msg) => `操作失败：${msg}`,
    cfgSaved: '默认转存设置已保存。',
    cfgFailed: (msg) => `保存设置失败：${msg}`,
    testTimeout: '检测超时，请稍后再试。',
    testOk: (r) => {
      const user = r.username ? `${r.username} (uk: ${r.uk || '-'})` : `uk: ${r.uk || '-'}`;
      const q = r.quota || {};
      return `连接正常\n账号：${user}\n剩余空间：${q.free_human || '-'} / ${q.total_human || '-'}\n默认目录：${r.default_target_dir || DEFAULT_DIR}`;
    },
    testErr: (msg) => `连接检测失败：${msg}`,
  },
  en: {
    credsTitle: 'Account Credentials (Encrypted Vault)',
    credsHintHtml:
      'Sign in at <a class="console-link" href="https://pan.baidu.com/">pan.baidu.com ↗</a>, open DevTools (F12) -> Application -> Cookies -> https://pan.baidu.com, and copy both BDUSS and STOKEN.',
    bdussPlaceholder: 'Paste BDUSS value',
    stokenPlaceholder: 'Paste STOKEN value',
    save: 'Save',
    clear: 'Clear',
    saveSettings: 'Save Settings',
    testBtn: 'Test Connection & Quota',
    testing: 'Checking login status and storage quota...',
    saved: 'Saved',
    savedTail: (tail) => `Saved (…${tail})`,
    notSaved: 'Not configured',
    dirTitle: 'Default Transfer Settings',
    dirLabel: 'Default Target Directory',
    skipPromo: 'Skip small (<5MB) promotional images/text when transferring without explicit file IDs',
    tipsTitle: 'Tips to Keep Credentials Alive',
    tips: [
      'This plugin disables proxy env inheritance by default so pan.baidu.com stays on your home direct IP; also keep *.baidu.com set to DIRECT in your proxy rules.',
      'Keep credentials out of chat and source control. Clear expired credentials here after signing out or changing your password.',
      'Use on demand without high-frequency polling so the session can stay valid for weeks or months.',
    ],
    emptyValue: 'Please enter a value before saving.',
    secretSaved: (k) => `${k.toUpperCase()} saved to the encrypted vault.`,
    secretCleared: (k) => `${k.toUpperCase()} cleared.`,
    secretFailed: (msg) => `Failed: ${msg}`,
    cfgSaved: 'Transfer settings saved.',
    cfgFailed: (msg) => `Failed to save settings: ${msg}`,
    testTimeout: 'Connection test timed out. Please try again.',
    testOk: (r) => {
      const user = r.username ? `${r.username} (uk: ${r.uk || '-'})` : `uk: ${r.uk || '-'}`;
      const q = r.quota || {};
      return `Connected\nAccount: ${user}\nFree space: ${q.free_human || '-'} / ${q.total_human || '-'}\nDefault folder: ${r.default_target_dir || DEFAULT_DIR}`;
    },
    testErr: (msg) => `Connection check failed: ${msg}`,
  },
};

const $ = (id) => document.getElementById(id);

function t() {
  return I18N[currentLang] || I18N.en;
}

function showStatus(elId, ok, text) {
  const el = $(elId);
  el.textContent = text;
  el.className = `status-box show ${ok ? 'ok' : 'err'}`;
}

function applyLocale(locale) {
  currentLang = String(locale || '').toLowerCase().startsWith('zh') ? 'zh-CN' : 'en';
  const copy = t();
  $('t-creds-title').textContent = copy.credsTitle;
  $('t-creds-hint').innerHTML = copy.credsHintHtml;
  $('bduss-input').placeholder = copy.bdussPlaceholder;
  $('stoken-input').placeholder = copy.stokenPlaceholder;
  $('bduss-save').textContent = copy.save;
  $('bduss-clear').textContent = copy.clear;
  $('stoken-save').textContent = copy.save;
  $('stoken-clear').textContent = copy.clear;
  $('test-btn').textContent = copy.testBtn;
  $('t-dir-title').textContent = copy.dirTitle;
  $('t-dir-label').textContent = copy.dirLabel;
  $('cfg-save').textContent = copy.saveSettings;
  $('t-skip-promo').textContent = copy.skipPromo;
  $('t-tips-title').textContent = copy.tipsTitle;
  const tipsList = $('t-tips-list');
  tipsList.innerHTML = '';
  for (const line of copy.tips) {
    const li = document.createElement('li');
    li.textContent = line;
    tipsList.appendChild(li);
  }
}

async function refreshContext() {
  try {
    const res = await fetch('/app-context');
    if (res.ok) {
      const data = await res.json();
      const loc = data?.context?.uiLocale ?? data?.context?.locale ?? 'en';
      applyLocale(loc);
      return;
    }
  } catch {
    // fallback
  }
  applyLocale('en');
}

async function refreshSecrets() {
  const copy = t();
  try {
    const res = await fetch('/secrets');
    if (!res.ok) return;
    const list = await res.json();
    const map = {};
    for (const item of Array.isArray(list) ? list : []) {
      map[item.key] = item;
    }
    for (const key of ['bduss', 'stoken']) {
      const badge = $(`${key}-badge`);
      const info = map[key];
      if (info && info.saved) {
        badge.textContent = info.tail ? copy.savedTail(info.tail) : copy.saved;
        badge.className = 'badge saved';
      } else {
        badge.textContent = copy.notSaved;
        badge.className = 'badge';
      }
    }
  } catch {
    // ignore
  }
}

async function refreshConfig() {
  try {
    const res = await fetch('/kv');
    if (!res.ok) return;
    const cfg = await res.json();
    $('dir-input').value = cfg.defaultTargetDir || DEFAULT_DIR;
    $('skip-promo-input').checked = cfg.skipPromoImages !== false;
  } catch {
    $('dir-input').value = DEFAULT_DIR;
    $('skip-promo-input').checked = true;
  }
}

async function saveSecret(key) {
  const copy = t();
  const input = $(`${key}-input`);
  const value = input.value.trim();
  if (!value) {
    showStatus('test-status', false, copy.emptyValue);
    return;
  }
  try {
    const res = await fetch(`/secrets/${key}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ value }),
    });
    if (!res.ok) {
      showStatus('test-status', false, copy.secretFailed(`HTTP ${res.status}`));
      return;
    }
    input.value = '';
    await refreshSecrets();
    showStatus('test-status', true, copy.secretSaved(key));
  } catch (err) {
    showStatus('test-status', false, copy.secretFailed(err.message || String(err)));
  }
}

async function clearSecret(key) {
  const copy = t();
  try {
    const res = await fetch(`/secrets/${key}`, { method: 'DELETE' });
    if (!res.ok) {
      showStatus('test-status', false, copy.secretFailed(`HTTP ${res.status}`));
      return;
    }
    await refreshSecrets();
    showStatus('test-status', true, copy.secretCleared(key));
  } catch (err) {
    showStatus('test-status', false, copy.secretFailed(err.message || String(err)));
  }
}

async function saveConfig() {
  const copy = t();
  let dir = $('dir-input').value.trim() || DEFAULT_DIR;
  dir = dir.replace(/\\/g, '/').replace(/\/+/g, '/');
  if (!dir.startsWith('/')) dir = '/' + dir;
  if (dir.length > 1 && dir.endsWith('/')) dir = dir.slice(0, -1);
  $('dir-input').value = dir;

  const payload = {
    defaultTargetDir: dir,
    skipPromoImages: $('skip-promo-input').checked,
  };
  try {
    const res = await fetch('/kv', {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    });
    if (!res.ok) {
      showStatus('cfg-status', false, copy.cfgFailed(`HTTP ${res.status}`));
      return;
    }
    channel.postMessage({ type: 'settings-changed' });
    showStatus('cfg-status', true, copy.cfgSaved);
  } catch (err) {
    showStatus('cfg-status', false, copy.cfgFailed(err.message || String(err)));
  }
}

let pendingTest = null;

channel.onmessage = (event) => {
  const data = event.data || {};
  if (data.type === 'host-context-changed') {
    refreshContext().then(refreshSecrets);
    return;
  }
  if (data.type === 'test-connection-result' && pendingTest && data.requestId === pendingTest.id) {
    const { timer } = pendingTest;
    clearTimeout(timer);
    pendingTest = null;
    $('test-btn').disabled = false;
    const copy = t();
    if (data.ok && data.result) {
      showStatus('test-status', true, copy.testOk(data.result));
    } else {
      showStatus('test-status', false, copy.testErr(data.message || 'Unknown error'));
    }
  }
};

async function testConnection() {
  const copy = t();
  const btn = $('test-btn');
  btn.disabled = true;
  showStatus('test-status', true, copy.testing);

  try {
    await fetch('/wake', { method: 'POST' }).catch(() => {});
  } catch {
    // ignore wake errors
  }

  const requestId = `test-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
  const timer = setTimeout(() => {
    if (pendingTest && pendingTest.id === requestId) {
      pendingTest = null;
      btn.disabled = false;
      showStatus('test-status', false, copy.testTimeout);
    }
  }, 32000);

  pendingTest = { id: requestId, timer };
  channel.postMessage({ type: 'test-connection', requestId });
}

$('bduss-save').addEventListener('click', () => saveSecret('bduss'));
$('bduss-clear').addEventListener('click', () => clearSecret('bduss'));
$('stoken-save').addEventListener('click', () => saveSecret('stoken'));
$('stoken-clear').addEventListener('click', () => clearSecret('stoken'));
$('cfg-save').addEventListener('click', saveConfig);
$('test-btn').addEventListener('click', testConnection);

refreshContext().then(() => Promise.all([refreshSecrets(), refreshConfig()]));
