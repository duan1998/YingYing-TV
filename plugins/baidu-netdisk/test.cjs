'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const {prepare} = require('./build.cjs');
const raw = fs.readFileSync(path.join(__dirname, 'src/node/worker.cjs'), 'utf8');

function isolatedWorker(code) {
  const modules = {
    './subtitle-source.cjs': {}, './episode-scan.cjs': {}, './subtitle-ocr.cjs': {},
    'node:https': {Agent: class {}, request() { throw Error('network blocked'); }},
    'node:crypto': require('node:crypto'),
    'node:readline': {},
    'node:url': require('node:url')
  };
  const boundary = code.indexOf('readline.createInterface');
  assert.ok(boundary > 0);
  const sandbox = {URLSearchParams, Buffer, require(name) {
    assert.ok(Object.hasOwn(modules, name));
    return modules[name];
  }};
  vm.runInNewContext(code.slice(0, boundary), sandbox);
  return sandbox;
}

test('the staging step validates settings and includes only plugin sources', () => {
  assert.throws(() => prepare());
  assert.throws(() => prepare('1', 'bad&data'));
  const files = prepare('1', 'offline');
  assert.equal(files.size, 14);
  const manifest = JSON.parse(files.get('ghost.json'));
  assert.equal(manifest.id, 'baidu-netdisk');
  assert.equal(manifest.node.inheritEnv, false);
  for (const entry of [manifest.entry, manifest.node.entry, manifest.settingsHtml, ...Object.values(manifest.locales)]) {
    assert.ok(files.has(entry));
  }
  for (const [name, code] of files) {
    if (/\.c?js$/.test(name)) new vm.Script(code);
    if (name.endsWith('.json')) JSON.parse(code);
  }
  for (const method of ['create_yytv_share', 'cancel_yytv_share']) {
    assert.equal(manifest.tools.find(t => t.name === method).parameters.properties.dry_run.default, true);
  }
});

test('missing setup and unapproved destinations fail before the network stub', async () => {
  await assert.rejects(isolatedWorker(raw).httpsRequest('https://pan.baidu.com/'), /应用编号/);
  const configured = isolatedWorker(prepare('1', 'offline').get('node/worker.cjs'));
  const query = new URLSearchParams({app_id: '1', channel: 'offline'});
  await assert.rejects(configured.httpsRequest('https://example.invalid/?' + query), /Unexpected/);
  await assert.rejects(configured.httpsRequest('https://pan.baidu.com/?' + query), /network blocked/);
});

test('preview enforces a single title and rejects mixed folders', () => {
  const {yyParams, yyVideoFolder, yyStamp} = isolatedWorker(raw);
  const title = '示例作品 (2000)';
  assert.equal(yyParams({title}).dry_run, true);
  for (const bad of ['电影', '备份', '..', 'a/b', 'a%2fb', 'a\\b']) {
    assert.equal(yyParams({title: bad}), null);
  }
  assert.equal(yyParams({title, path: '/'}), null);
  const file = name => ({server_filename: name, size: 10, server_mtime: 2, isdir: 0});
  const rows = [file('示例作品 S01E01.mp4'), file('poster.jpg'), file('示例作品 S01E01.zh.srt')];
  assert.ok(yyVideoFolder(rows, title, 'folder'));
  assert.equal(yyVideoFolder([...rows, file('other.mkv')], title, 'folder'), false);
  assert.equal(yyVideoFolder([...rows, file('notes.txt')], title, 'folder'), false);
  const stamp = yyStamp(rows);
  rows[0].size++;
  assert.notEqual(yyStamp(rows), stamp);
});

test('season estimates require three independent samples and consistent boundaries',()=>{
  const {infer}=require('./src/node/season-cuts.cjs');
  const rows=[1,6,10].map((number,i)=>({group:'demo',number,key:String(number),season:1,
    features:{ms:1200000+5000*i},evidence:{
      intro:{support:1,audio:83,image:80,span:[0,60500+i*250]},
      credits:{support:1,audio:83,image:80,span:[1140000+i*5000,1200000+i*5000]}}}));
  assert.equal(infer(rows.slice(0,2)),null);
  assert.equal(infer(rows).mask,3);
  assert.deepEqual(infer(rows).intro.span,[0,60500]);
  rows[1].evidence.intro.span[1]+=2500;
  assert.equal(infer(rows).mask,2);
  rows[1].features.derivedMask=2;
  assert.equal(infer(rows),null);
});
