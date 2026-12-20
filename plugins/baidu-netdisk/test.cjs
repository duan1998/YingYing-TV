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
  assert.equal(files.size, 7);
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
