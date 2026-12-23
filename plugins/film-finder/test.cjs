'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const read = name => fs.readFileSync(path.join(__dirname, 'src', name), 'utf8');
const manifest = JSON.parse(read('ghost.json'));
const source = read(manifest.entry);
const boundary = source.indexOf('cindy.onHostMessage');
assert.ok(boundary > 0);
const logic = {URL, URLSearchParams};
vm.runInNewContext(source.slice(0, boundary), logic);
const title = '示例作品';
const year = '2000';
const video = title + ' S01E01.mp4';

test('manifest and screening default to links only', () => {
  new vm.Script(source);
  assert.equal(manifest.id, 'film-finder');
  const skill = manifest.skill.items[0];
  assert.ok(read(skill.dir + '/SKILL.md').includes(skill.description));
  for (const method of ['find_film', 'screen_files']) {
    assert.equal(manifest.tools.find(t => t.name === method).parameters.properties.delivery.default, 'links');
  }
  const input = {title, year: Number(year), files: [{name: video, height: 2160, track: 'zh', fs_id: '1'}]};
  assert.equal(logic.screenFiles(input).delivery.action, 'links');
  assert.equal(logic.screenFiles({...input, delivery: 'save'}).delivery.status, 'inspect');
  const args = {...input, delivery: 'save', existing: []};
  assert.equal(logic.screenFiles(args).delivery.status, 'ready');
  assert.equal(logic.screenFiles({...args, existing: [video]}).delivery.status, 'skip');
  assert.equal(logic.screenFiles({...args, episodes: [1,2]}).delivery.status, 'hold');
});

test('classification comes from a matching title, type and year', () => {
  const facts = {'@type':'TVSeries', name:title, startDate:year, genre:['Animation'], countryOfOrigin:'CN'};
  const html = '<script type="application/ld+json">' + JSON.stringify(facts) + '</script>';
  const meta = logic.yyFacts(html, 'tv/example', title, year).meta;
  assert.equal(meta.kind, '动漫');
  assert.ok(meta.tags.includes('国漫'));
  assert.throws(() => logic.yyFacts(html, 'tv/example', title, '2001'));
  assert.throws(() => logic.yyFacts(html, 'movie/example', title, year));
  assert.throws(() => logic.yyInput({title:'../demo', year}));
});

test('the offline verifier refuses unrelated paths and incorrect byte counts', async () => {
  const items = [{filename:video}, {filename:'poster.jpg',size:100}];
  const listing = {dir:'/莹莹卫视/' + title + ' (' + year + ')', exists:true, total_count:2, items};
  const expected = [{filename:'poster.jpg',bytes:100}];
  const params = {mode:'verify', title, year, listing, expected};
  const result = await logic.yyLibrary(params);
  assert.equal(result.status, 'verified');
  assert.ok(result.missing.includes('tags'));
  assert.ok(!result.missing.includes('poster'));
  items[1].size++;
  assert.equal((await logic.yyLibrary(params)).status, 'partial');
  listing.dir = '/other/' + title;
  await assert.rejects(logic.yyLibrary(params));
  assert.equal((await logic.yyLibrary({...params, delivery:'links'})).status, 'links');
});

test('segment plan separates seasons, samples start/middle/end and defaults to read only',()=>{
  const files=[1,2].flatMap(season=>[1,2,3,4,5].map(n=>({filename:title+' S0'+season+'E0'+n+'.mp4',fs_id:String(100*season+n)})));
  const plan=logic.planSegments({dir:'/莹莹卫视/'+title,files});
  assert.equal(plan.samples.length,2);
  assert.deepEqual([...plan.samples[0].episodes],[1,3,5]);
  assert.deepEqual([...plan.samples[1].pending[0].args.season_from],['201','203','205']);
  for(const batch of [...plan.batches,...plan.samples,...plan.samples.flatMap(s=>s.pending)])assert.equal(batch.args.publish,false);
});
