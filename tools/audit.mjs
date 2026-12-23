// Run this against the entire Git index, never just the uncommitted diff.
// No source values are printed. This is a guardrail, not proof of absence.
import {execFileSync} from 'node:child_process'
import {fileURLToPath} from 'node:url'
const cwd=fileURLToPath(new URL('../',import.meta.url))
const git=(...args)=>execFileSync('git',args,{cwd,windowsHide:true,maxBuffer:8*1024*1024})
const index=git('ls-files','--stage','-z').toString().split('\0').filter(Boolean)
const allowed=/\.(?:gitignore|gitattributes|md|java|xml|gradle|properties|tsv|cs|ps1|xaml|mod|go|service|js|cjs|mjs|html|css|rsp|env\.example)$/
const json=/^(?:plugins\/(?:film-finder|baidu-netdisk)\/src\/(?:ghost|locales\/(?:en|zh-CN))|android-tv\/public-assets\/art\/index)\.json$/
const checks=[
  ['private key',/-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----/],
  ['access token',/\b(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[\w]{20,}|AKIA[A-Z0-9]{16}|sk-[A-Za-z0-9_-]{24,})\b/],
  ['credential assignment',/(?:password|secret(?:key)?|(?:access|refresh)[_-]?token|BDUSS|STOKEN|app[_-]?key|private[_-]?key)["']?\s*[:=]\s*["'][\w+/.=-]{12,}["']/i],
  ['home directory',/(?:[a-z]:[\\/]+Users[\\/]+|\/(?:home|Users)\/[\w.-]+\/|\.codex-cindy-[a-f0-9]{8}|AppData[\\/]+Roaming[\\/]+Cindy)/i],
  ['local IP address',/\b(?:192\.168|10\.\d{1,3}|172\.(?:1[6-9]|2\d|3[01]))\.\d{1,3}\.\d{1,3}\b/],
  ['live share',/pan\.baidu\.com\/s\/1[\w-]{12,}|[?&](?:pwd|access_token|secret_key|token)=[a-zA-Z0-9_-]{4,}/i],
  ['private service',/https?:\/\/(?!127\.0\.0\.1\b)(?:\d{1,3}\.){3}\d{1,3}\b/],
  ['embedded authentication',/https?:\/\/[^/\s"']+:[^/\s"']+@/i]
]
let failed=0
function issue(f,label){console.error(f+' : '+label);failed++}
if(!index.length)throw Error('No staged files')
for(const row of index){
 const m=/^100(?:644|755) ([a-f0-9]+) 0\t(.+)$/u.exec(row)
 if(!m){issue('index','non-regular file or unresolved conflict');continue}
 const [,sha,f]=m
 if(!allowed.test(f)&&!json.test(f)&&!/^android-build\/(?:prepare_audio\.py|audio\.sha256list)$/.test(f)&&!/^windows-family\/media\/(?:vlc-modules|COPYING|NOTICE)\.txt$/.test(f)||/(?:^|\/)(?:private-assets|node_modules|private-tools|\.verify|out|build|dist|\.env|\.gradle|local\.properties)(?:\/|$)/.test(f)){
   issue(f,'unexpected file');continue
 }
 const buf=git('cat-file','blob',sha)
 if(buf.length>512*1024||buf.includes(0)){issue(f,'binary or oversized file');continue}
 const content=new TextDecoder('utf8',{fatal:true}).decode(buf)
 for(const [n,line]of content.split('\n').entries()){
  for(const [name,re]of checks)if(re.test(line))issue(f+':'+(n+1),name)
 }
}
console.log(index.length+' tracked files, '+failed+' findings.')
if(failed)process.exitCode=1
