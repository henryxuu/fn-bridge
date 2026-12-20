import { createServer } from 'node:http'
import { randomBytes, randomInt } from 'node:crypto'
import { readFile, stat } from 'node:fs/promises'
import { createReadStream } from 'node:fs'
import { pipeline } from 'node:stream/promises'
import { Readable } from 'node:stream'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { spawn } from 'node:child_process'
import { login, probe } from './fntv.mjs'

const here = name => fileURLToPath(new URL(name, import.meta.url))
const originOf = port => 'http://127.0.0.1:' + port
const port = 19728
const bad = (status, message) => Object.assign(new Error(message), {status})
const ttl = 8 * 3600 * 1000
const type = {js:'text/javascript; charset=utf-8', css:'text/css; charset=utf-8', html:'text/html; charset=utf-8', svg:'image/svg+xml', jpg:'image/jpeg'}
const sources = {
  '/logo.svg':here('../branding/FN-Bridge.svg'),
  '/media/halo.jpg':here('public/halo.jpg'),
  '/media/halo.mp4':here('../app/src/main/assets/showcase/halo.mp4'),
  '/media/halo.vtt':here('../app/src/main/assets/showcase/halo.zh.srt'),
}
const cookie = req => /(?:^|;\s*)fnb_sid=([\w-]{43})(?:;|$)/.exec(req.headers.cookie||'')?.[1]
function json(res, value, status=200) {
  res.writeHead(status,{'Content-Type':'application/json; charset=utf-8'})
  res.end(JSON.stringify(value))
}
async function payload(req) {
  if (req.headers['content-type']?.split(';')[0] !== 'application/json') throw bad(415,'仅支持 JSON 请求')
  let n=0, data=[]
  for await(const c of req) {
    if((n+=c.length)>12288) throw bad(413,'请求过大')
    data.push(c)
  }
  try {
    const p=JSON.parse(Buffer.concat(data).toString('utf8'))
    if(!p || typeof p!=='object' || Array.isArray(p)) throw Error()
    return p
  } catch {throw bad(400,'请求内容无效')}
}
async function demoMovie(req,res,file) {
  const {size}=await stat(file)
  let start=0,end=size-1
  const range=req.headers.range
  if(range) {
    const m=/^bytes=(\d*)-(\d*)$/.exec(range)
    if(!m||(!m[1]&&!m[2])) throw bad(416,'范围无效')
    start=m[1]?+m[1]:Math.max(0,size-Number(m[2]))
    end=m[1]&&m[2]?Math.min(+m[2],size-1):size-1
    if(start>end||start>=size){res.setHeader('Content-Range','bytes */'+size);throw bad(416,'范围无效')}
    res.setHeader('Content-Range','bytes '+start+'-'+end+'/'+size)
  }
  res.writeHead(range?206:200,{'Content-Type':'video/mp4','Accept-Ranges':'bytes','Content-Length':end-start+1})
  if(req.method==='HEAD') return res.end()
  await pipeline(createReadStream(file,{start,end}),res)
}
async function staticResource(req,res,key) {
  if(!['GET','HEAD'].includes(req.method)) throw bad(405,'不支持该请求')
  if(key==='/') key='/index.html'
  const file=Object.hasOwn(sources,key)?sources[key]:/^\/(?:index\.html|[a-z0-9-]+\.(?:js|css)|art\/[a-z0-9-]+\.svg)$/.test(key)?here('public'+key):null
  if(!file) throw bad(404,'文件不存在')
  if(key==='/media/halo.mp4') return demoMovie(req,res,file)
  if(key==='/media/halo.vtt'){
    const text=(await readFile(file,'utf8')).replace(/(\d\d:\d\d:\d\d),(\d{3})/g,'$1.$2')
    res.writeHead(200,{'Content-Type':'text/vtt; charset=utf-8'})
    return res.end('WEBVTT\n\n'+text)
  }
  const body=await readFile(file)
  res.writeHead(200,{'Content-Type':type[file.split('.').pop()],'Cache-Control':'no-cache'})
  res.end(body)
}
async function sendMedia(upstream,req,res) {
  if(res.destroyed||req.method==='HEAD') {
    await upstream.body?.cancel().catch(()=>{})
    if(res.destroyed)return
  }
  for(const k of ['content-type','content-length','content-range','accept-ranges']) {
    const v=upstream.headers.get(k)
    if(v)res.setHeader(k,v)
  }
  res.writeHead(upstream.status)
  if(req.method==='HEAD'||!upstream.body) return res.end()
  await pipeline(Readable.fromWeb(upstream.body),res)
}

// No persistent accounts. A supervised desktop launch may hand an already authenticated
// client to one browser using a short-lived one-time code. Regular launches use the login form.
export function buildServer({paired, signIn=login, check=probe, onPairCode}={}) {
  const sessions=new Map()
  let code, attempts=0
  const expirePair=()=>{paired?.close();paired=null;code=null}
  if(paired) {
    code=String(randomInt(10000000,100000000))
    onPairCode?.(code)
    setTimeout(expirePair,10*60*1000).unref()
  }
  function drop(sid){sessions.get(sid)?.client.close();sessions.delete(sid)}
  const sweep=setInterval(()=>{for(const [sid,s] of sessions) if(s.until<Date.now())drop(sid)},60000)
  sweep.unref()
  const server=createServer(async(req,res)=>{
    res.setHeader('X-Content-Type-Options','nosniff')
    res.setHeader('Cross-Origin-Resource-Policy','same-origin')
    res.setHeader('Referrer-Policy','no-referrer')
    res.setHeader('Cache-Control','private, no-store')
    res.setHeader('Content-Security-Policy', "default-src 'self'; img-src 'self' data:; media-src 'self' blob:; connect-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'")
    try {
      const host='127.0.0.1:'+server.address().port
      const origin='http://'+host
      if(req.headers.host!==host||req.url.startsWith('//')) throw bad(403,'仅限本机访问')
      const {pathname:path,searchParams:q}=new URL(req.url,origin)
      if(!path.startsWith('/api/')) return await staticResource(req,res,path)
      if(req.headers.origin && req.headers.origin!==origin || ['cross-site','same-site'].includes(req.headers['sec-fetch-site'])) throw bad(403,'请从仿真环境内操作')
      const sid=cookie(req)
      const s=sessions.get(sid)
      if(s && s.until<=Date.now())drop(sid)
      const current=sessions.get(sid)
      if(current)current.until=Date.now()+ttl
      const read=req.method==='GET'||req.method==='HEAD'
      const media=/^\/api\/(image|backdrop|stream)\/([A-Za-z0-9_-]{24})$/.exec(path)
      if(read&&media){
        if(!current) throw bad(401,'会话已结束')
        const source=media[1]==='stream'?await current.client.stream(media[2],req.headers.range):await current.client[media[1]](media[2])
        return await sendMedia(source,req,res)
      }
      if(req.headers['x-fn-bridge']!=='simulator'||!read && req.headers.origin!==origin)throw bad(403,'请在本机仿真环境中操作')
      if(read&&path==='/api/state')return json(res,{service:'fn-bridge-sim',connected:!!current,canPair:!!paired,scope:current?.scope})
      if(req.method==='POST'){
        const input=await payload(req)
        if(path==='/api/logout'){
          drop(sid)
          res.setHeader('Set-Cookie','fnb_sid=; Path=/api; Max-Age=0; SameSite=Strict; HttpOnly')
          return json(res,{connected:false})
        }
        if(path==='/api/probe')return json(res,await check(input))
        if(path==='/api/login'||path==='/api/pair'){
          let client
          if(path==='/api/pair'){
            if(!paired||code!==input.code){
              if(++attempts>=4)expirePair()
              throw bad(403,'配对码错误或已过期，请使用账号登录')
            }
            client=paired;paired=null;code=null
          }else client=await signIn(input)
          drop(sid)
          if(sessions.size>=12)drop(sessions.keys().next().value)
          const id=randomBytes(32).toString('base64url')
          const scope=randomBytes(12).toString('hex')
          sessions.set(id,{client,scope,until:Date.now()+ttl})
          res.setHeader('Set-Cookie','fnb_sid='+id+'; Path=/api; HttpOnly; SameSite=Strict')
          return json(res,{connected:true,scope})
        }
      }
      if(!read)throw bad(405,'不支持该操作')
      if(!current)throw bad(401,'登录已失效，请重新连接飞牛影视')
      const client=current.client
      if(path==='/api/home')return json(res,await client.home())
      if(path==='/api/list')return json(res,await client.list({library:q.get('library')||'',query:q.get('q')||'',page:Number(q.get('page')||1)}))
      if(path==='/api/detail')return json(res,await client.detail(q.get('id')))
      if(path==='/api/episodes')return json(res,await client.episodes(q.get('id')))
      throw bad(404,'未提供这个操作')
    }catch(error){
      if(res.headersSent || res.destroyed){res.destroy();return}
      if(error.status===401 && !['/api/login','/api/probe'].includes(req.url.split('?')[0]))drop(cookie(req))
      if(error.code==='ENOENT') return json(res,{error:'资源不存在'},404)
      const known=Number.isInteger(error.status)&&error.status>=400&&error.status<=599
      json(res,{error:known?error.message:'暂时无法读取，请稍后重试'},known?error.status:500)
    }
  })
  server.on('close',()=>{clearInterval(sweep);expirePair();for(const id of sessions.keys())drop(id)})
  return server
}

export async function start({paired,open=false}={}) {
  const url=originOf(port)
  const server=buildServer({paired,onPairCode:c=>console.log('仅本机一次性配对（十分钟内有效）',c)})
  try{
    await new Promise((resolve,reject)=>server.once('error',reject).listen(port,'127.0.0.1',resolve))
  }catch(e){
    if(e.code!=='EADDRINUSE'||paired)throw e
    const active=await fetch(url+'/api/state',{headers:{'X-FN-Bridge':'simulator'},redirect:'error',signal:AbortSignal.timeout(1800)}).then(r=>r.json()).catch(()=>null)
    if(active?.service!=='fn-bridge-sim')throw e
  }
  console.log('FN Bridge 仿真环境  '+url+'/')
  if(open&&process.platform==='darwin')spawn('/usr/bin/open',[url+'/'],{stdio:'ignore'}).unref()
  return server
}
if(process.argv[1] && import.meta.url===pathToFileURL(process.argv[1]).href) {
  start({open:process.argv.includes('--open')}).catch(e=>{
    console.error(e.code==='EADDRINUSE'?'端口 19728 已被占用，请先关闭占用它的程序。':'仿真服务启动失败，请检查本机权限。')
    process.exitCode=1
  })
}
