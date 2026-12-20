import {readdirSync, readFileSync} from 'node:fs'
import {spawnSync} from 'node:child_process'
import {fileURLToPath} from 'node:url'
import path from 'node:path'
const cwd=fileURLToPath(new URL('../', import.meta.url))
const suites=['follow-tv','plugins/baidu-netdisk','plugins/film-finder']
const tests=suites.flatMap(dir=>readdirSync(path.join(cwd,dir)).filter(f=>/(?:^|\.)test\.cjs$/.test(f)).map(f=>dir+'/'+f))
if(!tests.length)throw Error('No tests found')
const env={...process.env}
for(const k of Object.keys(env))if(/^(YYTV_|FOLLOW_TV_)/i.test(k))delete env[k]
function run(args){
  const result=spawnSync(process.execPath,args,{cwd,env,stdio:'inherit',windowsHide:true})
  if(result.status!==0)process.exit(result.status||1)
}
for(const dir of suites.slice(1)){
  const src=path.join(cwd,dir,'src')
  for(const f of readdirSync(src,{recursive:true})){
    if(f.endsWith('.json'))JSON.parse(readFileSync(path.join(src,f),'utf8').replace(/^\uFEFF/,''))
    if(/\.(?:cjs|js)$/.test(f))run(['--check',path.join(src,f)])
  }
}
run(['--test',...tests.sort()])
