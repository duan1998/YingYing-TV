'use strict';
// Stage a fresh source directory for Cindy Forge without changing the checkout.
const fs = require('node:fs');
const path = require('node:path');
const files = [
  'ghost.json', 'main.js', 'settings.html', 'settings.js',
  'locales/en.json', 'locales/zh-CN.json', 'node/worker.cjs',
  'node/episode-evidence.cjs', 'node/episode-scan.cjs', 'node/marker-readback.cjs', 'node/read-lines.ps1', 'node/season-cuts.cjs', 'node/subtitle-ocr.cjs', 'node/subtitle-source.cjs'
];

function prepare(appId, channel) {
  if (typeof appId !== 'string' || !/^[1-9][0-9]{0,15}$/.test(appId) ||
      typeof channel !== 'string' || !/^[A-Za-z0-9_-]{1,64}$/.test(channel)) {
    throw new Error('需要自行配置获授权的 YYTV_BAIDU_APP_ID 和 YYTV_BAIDU_CHANNEL。');
  }
  const result = new Map();
  for (const name of files) {
    let text = fs.readFileSync(path.join(__dirname, 'src', name), 'utf8');
    if (['node/worker.cjs','node/subtitle-source.cjs','node/marker-readback.cjs'].includes(name)) {
      for (const [key, value] of [['APP_ID', appId], ['CHANNEL', channel]]) {
        const placeholder = "const " + key + " = '';";
        if (text.split(placeholder).length !== 2) throw Error('配置模板已变更，停止生成。');
        text = text.replace(placeholder, 'const ' + key + ' = ' + JSON.stringify(value) + ';');
      }
    }
    if (name.endsWith('.json')) JSON.parse(text);
    result.set(name, text);
  }
  return result;
}

if (require.main === module) {
  if (process.argv.length !== 3) throw new Error('请提供一个仓库外、不存在的输出目录。');
  const out = path.resolve(process.argv[2]);
  const parent = fs.realpathSync(path.dirname(out));
  const repo = fs.realpathSync(path.resolve(__dirname, '../..'));
  const rel = path.relative(repo, parent);
  if (!path.isAbsolute(rel) && rel !== '..' && !rel.startsWith('..' + path.sep)) {
    throw new Error('为防止误提交配置，请将输出放在仓库外。');
  }
  const files = prepare(process.env.YYTV_BAIDU_APP_ID, process.env.YYTV_BAIDU_CHANNEL);
  fs.mkdirSync(out, {mode: 0o700});
  for (const [name, contents] of files) {
    const file = path.join(out, name);
    fs.mkdirSync(path.dirname(file), {recursive: true});
    fs.writeFileSync(file, contents, {flag: 'wx', mode: 0o600});
  }
  console.log('已生成供 Cindy Forge 打包的源码目录。');
}
module.exports = {prepare};
