import {demoItems, demoLibraries} from './demo.js'
import {cacheFeedback, sizeText, timeText, fraction, sampleTime} from './logic.js'
import {openPlayer} from './player.js'

const mount = document.getElementById('fn-bridge-view')
const $ = s => mount.querySelector(s)
const canConnect=true
const logo='/logo.svg'
const page = $('#page'), dialog = $('#dialog'), player = $('#player')
const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]))
const paths = {
  play:'M6 4v16l14-8z', back:'M15 5l-7 7 7 7', next:'M9 5l7 7-7 7', close:'M6 6l12 12M18 6L6 18',
  search:'M17 10a7 7 0 1 1-14 0 7 7 0 0 1 14 0M15 15l6 6',
  library:'M4 4v16M9 4v16M14 4l5 16', home:'M3 10l9-7 9 7v10h-6v-6H9v6H3z',
  download:'M12 3v12m-5-5 5 5 5-5M4 16v4h16v-4', heart:'M12 21C10 19 2 14 2 8a5 5 0 0 1 10-1 5 5 0 0 1 10 1c0 6-8 11-10 13z',
  person:'M16 8a4 4 0 1 1-8 0 4 4 0 0 1 8 0M4 21v-1a8 6 0 0 1 16 0v1',
  sun:'M17 12a5 5 0 1 1-10 0 5 5 0 0 1 10 0M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5M17.5 17.5 19 19M5 19l1.5-1.5M17.5 6.5 19 5',
  moon:'M20 15A9 9 0 0 1 9 4a9 9 0 1 0 11 11Z',
  scene:'M3 5h18v14H3zM8 5v14M16 12l-3-2v4z', switch:'M4 8h16l-4-4M20 16H4l4 4',
  warn:'M12 3 2 21h20L12 3zm0 6v5m0 3v.4', info:'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0M12 11v6m0-10v.2',
  tick:'M4 12l5 5L20 6', trash:'M3 6h18M9 6V3h6v3M6 6l1 15h10l1-15M10 10v7m4-7v7',
  sort:'M4 6h16M4 12h10M4 18h5m10-7v10m-4-4 4 4 4-4',
  down:'M5 9l7 7 7-7', expand:'M3 9V3h6m6 0h6v6m0 6v6h-6M9 21H3v-6',
  pause:'M8 5v14M16 5v14', refresh:'M20 11A8 8 0 1 0 18 17M20 4v7h-7',
}
const icon = (name,fill=false) => name ? `<svg aria-hidden="true" width="20" height="20" viewBox="0 0 24 24" fill="${fill||name==='play'?'currentColor':'none'}" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="${paths[name]}"/></svg>` : ''
const btn = (action,text='',symbol='',cls='',value='',title='') =>
  `<button type="button" class="fnb-button ${cls}" data-act="${action}" data-val="${esc(value)}" ${title?`aria-label="${esc(title)}" title="${esc(title)}"`:''}>${icon(symbol,symbol==='heart'&&cls.includes('active'))}${text?`<span>${esc(text)}</span>`:''}</button>`
const bare = (a,i,t,v='')=>btn(a,'',i,'round',v,t)
const chip = (a,text,v,selected) => btn(a,text,selected?'tick':'',selected?'chosen':'',v)
const row = (...parts)=>parts.filter(Boolean).map(esc).join('　·　')
const picture = (it,wide=true) => {
  const still=!demo&&wide&&!it.backdrop&&it.kind!=='episode'?'/api/backdrop/'+it.id:''
  const src=wide ? it.backdrop||still||it.poster : it.poster||it.backdrop
  return src ? `<img src="${esc(src)}" data-fallback="${esc(still?it.poster:'')}" alt="" loading="lazy" draggable="false">` : ''
}
const label = i=>i.kind==='episode' ? [i.tvTitle, i.episode&&'第 '+i.episode+' 集', i.title].filter(Boolean).join(' · ') : i.title
const mins = it=>it.duration&&Math.round(it.duration/60)+' 分钟'
const metadata = it=>row(it.year, it.kind==='tv'?'剧集':mins(it), it.genres?.join(' / '), it.rating&&'★ '+it.rating.toFixed(1))
let timer, operation=0, demo=true, c1=true, light=localStorage.getItem('fn-theme')==='light'
let session={}, view={type:'home'}, history=[], currentPlayer, pendingAction
const model=()=>({home:null,items:new Map(),favorites:new Set(),progress:new Map(),jobs:new Map()})
let example=model(), live=model(), db=example
const remember = items=>items.forEach(it=>db.items.set(it.id,{...db.items.get(it.id),...it}))
const read = it=>db.progress.has(it.id)?{...it,progress:db.progress.get(it.id).progress}:it
const preferred = item=>Math.max(0,item.sources?.findIndex(s=>s.url)??0)
function resumeEpisode(episodes){
  return [...db.progress.values()].reverse().find(i=>episodes.some(e=>e.id===i.id)&&i.progress&&fraction(i)<1)
    ||episodes.find(i=>read(i).progress&&fraction(read(i))<1)||episodes[0]
}
const get = id=>read(db.items.get(id)||db.progress.get(id))
const status = msg=>{
  clearTimeout(timer)
  $('#toast').textContent=msg
  $('#toast').classList.add('show')
  timer=setTimeout(()=>$('#toast').classList.remove('show'),3600)
}
async function api(path,body){
  const headers={'X-FN-Bridge':'simulator'}
  if(body)headers['Content-Type']='application/json'
  const res=await fetch('/api/'+path,{headers,method:body?'POST':'GET',body:body?JSON.stringify(body):undefined})
  const data=await res.json()
  if(!res.ok){
    if(res.status===401&&!['login','probe'].includes(path))session.connected=false
    throw Error(data.error||'暂时无法访问飞牛影视')
  }
  return data
}

// All layouts use the headset's coordinates. Resizing the viewer only changes this projection.
const projection=$('#projection'), stage=$('#stage'), plane=$('#plane')
let magnification=1, scale=1
function fit(){
  if(!projection.clientWidth)return
  const width=projection.clientWidth*magnification
  scale=width/1760
  plane.style.width=width+'px'
  plane.style.height=width*1100/1760+'px'
  stage.style.transform=`scale(${scale})`
}
function magnify(){
  const x=(projection.scrollLeft+projection.clientWidth/2)/scale
  const y=(projection.scrollTop+projection.clientHeight/2)/scale
  magnification=magnification===1?2:magnification===2?3:1
  projection.classList.toggle('magnified',magnification>1)
  fit()
  projection.scrollTo(x*scale-projection.clientWidth/2,y*scale-projection.clientHeight/2)
  tools()
}
new ResizeObserver(fit).observe(projection)
fit()
const empty=text=>`<div class="empty">${esc(text)}</div>`
function tools(){
  mount.classList.toggle('light',light)
  $('#tools').innerHTML=`<span class="data-source">${demo?'模拟片库':'飞牛影视 · 只读'}</span>
    ${canConnect?btn(demo?(session.connected?'live':'connect'):'demo',demo?(session.connected?'返回我的片库':'连接飞牛影视'):'切换演示'):''}
    <div class="tweak">${btn('scenes','演练场景','scene')}${btn('version',c1?'构建 29':'构建 28','switch','',c1?'base':'c1','切换缓存提醒版本')}${btn('zoom',magnification===1?'放大':magnification===2?'2×':'还原','expand','','','切换视野倍率')}</div>`
}
const findForm = q=>`<div id="find" role="search">${icon('search')}<input name="q" maxlength="256" aria-label="搜索关键词" value="${esc(q)}" placeholder="搜索影片、剧集"><button type="button" class="fnb-button primary" data-act="submitSearch">搜索</button>${bare('back','close','退出搜索')}</div>`
function header(){
  tools()
  const v=view, lib=v.type==='library', searching=v.type==='search', bar=$('#bar')
  bar.hidden=v.type==='detail'
  if(bar.hidden)return
  const libs=db.home?.libraries||[]
  if(lib&&!v.lib)v.lib=libs[0]?.id
  const selected=libs.find(l=>l.id===v.lib)
  const tabs=[['home','首页','home'],['library','媒体库','library'],['downloads','下载','download']]
  bar.innerHTML=`<div class="brand"><img src="${logo}" alt="">FN Bridge</div>
    ${lib&&libs.length>1?btn('libs',selected?.name||'媒体库','down','select-lib'):''}
    ${searching?findForm(v.q):`<nav>${tabs.map(([id,name,glyph])=>btn(id,name,glyph,id===v.type?'chosen':'')).join('')}</nav>`}
    <div class="actions">${lib?bare('search','search','搜索')+bare('sort','sort','排序'):''}${bare('account','person','账号')}</div>`
}
const overlay=$('#overlay')
function closeDialog(){
  overlay.hidden=true
  dialog.innerHTML=''
  $('#page').inert=$('#bar').inert=false
  pendingAction=null
}
function show(name,title,html,anchor){
  overlay.hidden=false
  overlay.classList.toggle('anchored',!!anchor)
  dialog.dataset.page=name
  dialog.setAttribute('aria-label',title)
  dialog.innerHTML=(anchor?'':`<div class="line"><h2>${esc(title)}</h2>${bare('dismiss','close','关闭')}</div>`)+html
  dialog.removeAttribute('style')
  if(anchor){
    const box=anchor.getBoundingClientRect(), base=$('#window').getBoundingClientRect()
    dialog.style.top=(box.bottom-base.top)/scale+12+'px'
    dialog.style.left=Math.min(1560-dialog.offsetWidth,Math.max(24,(box.right-base.left)/scale-dialog.offsetWidth))+'px'
  }
  $('#page').inert=$('#bar').inert=true
  dialog.querySelector('button')?.focus({preventScroll:true})
}
function confirmAction(title,info,ok,fn){
  show('confirm',title,`<p>${esc(info)}</p><div class="flex">${btn('yes',ok,'','primary')}${btn('dismiss','取消')}</div>`)
  pendingAction=fn
}
function openScenes(){
  const scenes=[
    ['single','单片源电影','纸上月 · 原片自带字幕，直接确认或取消缓存'],
    ['risk','下载前提醒','远海回声 · 改选三个版本，对照风险、正常、未知'],
    ['batch','剧集缓存','零点列车 · 切换季、按集勾选、加入下载'],
    ['remove','删除确认','我的下载 · 先看确认框，再决定是否移除'],
    ['window','窗口播放','光环之外 · 音轨、字幕、更多与手动格式'],
    ['cinema','进入影院','光环之外 · 调整银幕与映光，返回窗口'],
    ['vr','全景播放','雪线之上 · 拖动画面，切换全景格式'],
  ]
  show('scenes','演练场景',`<p>切到演示片库，保留已连接的飞牛会话。按 Esc 逐层返回。</p><div class="choices">${scenes.map(([id,title,detail])=>`<button data-act="scene" data-val="${id}"><span><b>${title}</b><small>${detail}</small></span>${icon('next')}</button>`).join('')}</div>`)
}
function openLogin(){
  show('connect','连接飞牛影视',`<p>仅在本机连接。不会向飞牛同步观看进度、收藏或下载记录。</p>
  ${session.canPair?`<form id="pair"><label>本机一次性配对码<input name="code" id="pairCode" inputmode="numeric" autocomplete="off" required pattern="[0-9]{8}" placeholder="8 位数字"></label><button class="fnb-button primary">打开已验证的片库</button></form><hr>`:''}
  <form id="login" autocomplete="off">
    <label>服务器地址<input required name="address" placeholder="HTTPS 域名或 http://内网地址:端口" autocomplete="off"></label>
    <label class="checkbox" hidden><input name="allowHttp" type="checkbox">允许可信内网 HTTP，连接未经加密</label>
    <label>账号<input required name="username" autocomplete="off"></label>
    <label>密码<input required name="password" type="password" autocomplete="new-password"></label>
    <div class="flex"><button class="fnb-button primary">登录</button>${btn('probe','检查连接')}</div>
  </form><p role="status" id="message"></p>`)
}

function account(part='main'){
  const anchor=$('#bar [data-act=account]')
  const name=demo?'本机演示':'飞牛影视'
  const next=btn('account','返回','back')
  const connect=canConnect?btn(session.connected?'live':'connect',session.connected?'返回我的片库':'连接飞牛影视','switch'):''
  let items=btn('theme',light?'切换深色外观':'切换浅色外观',light?'moon':'sun')+btn('refresh','刷新片库','refresh')+
    btn('connection','连接详情','info')+(demo?connect:btn('demo','本机演示','scene'))+btn('about','关于','info')+
    (canConnect&&session.connected?btn('logout','退出登录','switch'):'')
  if(part==='connection')items=`<p>${demo?'演示片库 · 模拟数据':'只读连接 · 浏览器直放原片'}</p><p>${db.home?.libraries.length||0} 个媒体库</p>${next}`
  if(part==='logout')items=`<p>断开飞牛连接并清除本次演练记录？原片与观看记录不受影响。</p>${btn('disconnect','退出登录','switch')}${next}`
  show('account','账号',`<div class="identity">${icon('person')}<div>${name}<small>${demo?'模拟数据':'只读会话'}</small></div></div><hr><div class="choices">${items}</div>`,anchor)
}
function cards(items,wide=false){
  return items.map(it=>`<button class="movie ${wide?'wide':''}" data-act="detail" data-val="${esc(it.id)}" title="${esc(label(it))}">
    <div class="cover">${picture(it,wide)}
      ${!wide&&it.rating?`<b class="score">★ ${esc(Number(it.rating).toFixed(1))}</b>`:''}
      ${!wide&&it.seasons?.length?`<span class="season-count">${it.seasons.length} 季</span>`:''}
      ${progress(read(it))}
    </div><span class="caption">${esc(label(it))}</span></button>`).join('')
}
function progress(it){
  return fraction(it)?`<div class="track"><div style="width:${fraction(it)*100}%"></div></div>`:''
}
const heroes=()=>[...new Map([...Array.from(db.progress.values()).reverse(),...db.home.recent].map(i=>[i.id,read(i)])).values()].slice(0,10)
function hero(){
  const items=heroes(), n=Math.min(items.length-1,view.slide||0), it=items[n]
  if(!it)return ''
  const left=Math.max(0,Math.ceil((it.duration-it.progress)/60))
  const remaining=left?` · 还剩 ${left>=60?Math.floor(left/60)+' 小时 ':''}${left%60?left%60+' 分钟':''}`:''
  const tag=it.kind==='episode'?row(it.season&&'第 '+it.season+' 季',it.episode&&'第 '+it.episode+' 集',it.title):it.kind==='tv'?'剧集':'电影'
  return `${picture(it)}<button class="hit" data-act="detail" data-val="${esc(it.id)}" aria-label="查看${esc(it.title)}"></button>
    <div class="intro"><div>最近播放${remaining}</div><h1>${esc(it.tvTitle||it.title)}</h1><div class="tag">${tag}</div>
    <div class="flex">${btn('direct','继续播放','play','primary',it.id)}${btn('detail','详情','info','',it.id)}</div></div>
    ${items.length>1?`<div class="dots">${items.map((x,i)=>`<button class="${i===n?'now':''}" data-act="slideTo" data-val="${i}" aria-label="第 ${i+1} 部"></button>`).join('')}</div>
    <div class="arrows">${bare('slide','back','上一部','-1').replace('<button',n===0?'<button disabled':'<button')}${bare('slide','next','下一部','1').replace('<button',n===items.length-1?'<button disabled':'<button')}</div>`:''}
    ${progress(it)}`
}
function home(){
  const list=demo?db.home.items.filter(it=>!it.progress):db.home.items
  return `<div class="content home-view">${heroes().length?`<section id="hero">${hero()}</section>`:''}
   ${list.length?`<section class="shelf"><div class="line"><h2>最近添加</h2>${list.length>4?`<div class="flex">${bare('scroll','back','向左','-1')}${bare('scroll','next','向右','1')}</div>`:''}</div>
      <div class="strip">${cards(list,true)}</div></section>`:heroes().length?'':empty('片库暂无影片')}</div>`
}
const columns={created:'添加日期',title:'标题',rating:'评分',year:'年份'}
function sortMenu(v,anchor){
  const column=v.column||'created'
  show('sort','排序',`<div class="choices">
    ${Object.entries(columns).map(([key,name])=>chip('column',name,key,key===column)).join('')}
    <hr>${chip('order','升序','asc',v.asc)}${chip('order','降序','desc',!v.asc)}
    <hr>${btn('reloadList','刷新','refresh')}
  </div>${v.more?'<small>只排列当前已加载的影片</small>':''}`,anchor)
}
function sorted(v){
  const list=[...v.list]
  if(v.column==='title')list.sort((a,b)=>b.title.localeCompare(a.title,'zh'))
  else if(['rating','year'].includes(v.column))list.sort((a,b)=>(Number(b[v.column])||0)-(Number(a[v.column])||0))
  return v.asc?list.reverse():list
}
async function listing(v){
  const q=v.q||''
  if(!v.list){
    if(v.type==='search'&&!q)v.list=[]
    else if(demo)v.list=demoItems.filter(i=>q?[i.title,...i.cast,...i.genres].join(' ').includes(q):!v.lib||i.library===v.lib)
    else{
      const r=await api('list?'+new URLSearchParams({q,library:v.lib||'',page:1}))
      v.list=r.items
      v.more=r.hasMore
      v.page=1
    }
  }
  return `<div class="content">${v.list.length?`<div class="posters">${cards(sorted(v))}</div>${v.more?btn('more','加载更多','next','more'):''}`:empty(v.type==='search'&&!q?'输入关键词，搜索整个片库':'没有找到匹配的影片')}</div>`
}
function sidecars(s){
  return s.subs.filter(t=>t.external&&(!t.format||/^(srt|ass|ssa|vtt|subrip|webvtt|text)$/i.test(t.format)))
}
function sourcePick(v,index){
  v.source=index
  v.side=false
  const options=sidecars(v.item.sources[index])
  const chinese=options.map((t,i)=>/中|国语|zh|chi|chs|cht/i.test(t.title)?i:-1).filter(i=>i>=0)
  v.subs=new Set(chinese.length?chinese.slice(0,6):options.length?[0]:[])
}
function sourceButtons(v){
  return v.item.sources?.length>1?`<div class="flex versions">${v.item.sources.map((s,i)=>chip('source',s.label,i,i===v.source)).join('')}</div>`:''
}
function cachePanel(v,s){
  const available=free(), side=sidecars(s), embedded=s.subs.filter(t=>!t.external).length
  const {notice,blocked,large}=cacheFeedback(s,{sources:v.item.sources,available,demo,c1})
  return `<section id="cache">
    <div>离线缓存　${row(s.label,'原画 '+sizeText(s.size),'可用 '+sizeText(available)+'（模拟）')}</div>
    <div class="filename">${esc(s.file||'未提供文件名')}</div>
    ${notice?`<div class="risk ${notice.level}" role="status"><strong>${icon(notice.level==='warn'?'warn':'info')}${esc(notice.title)}</strong><span>${esc(notice.detail)}</span></div>`:''}
    ${large?'<div>该版本超过 15 GB，请确认存储空间和网络流量</div>':''}
    <div class="secondary">${embedded?'内嵌字幕 '+embedded+' 条随原片保存':'片源未列出内嵌字幕'}${side.length+embedded<s.subs.length?' · 仅支持外挂文本字幕':''}</div>
    ${side.length?btn('side','外挂字幕  '+v.subs.size+' / '+side.length+'  ·  '+(v.side?'收起':'选择')):''}
    ${v.side?`<div class="flex">${side.map((t,i)=>chip('sub',t.title+' '+t.format,i,v.subs.has(i))).join('')}</div>`:''}
    <div class="flex">${blocked?`<strong>${esc(blocked)}</strong>`:btn('confirm','确认下载','download','primary')}${btn('cancelCache','取消')}</div></section>`
}
function mediaInfo(v,s){
  const list=[['文件',s.file||'未提供文件名'],...s.audio.map((a,i)=>['音轨 '+(i+1),[a.title,a.codec,a.channels&&a.channels+' 声道'].filter(Boolean).join(' · ')]),...s.subs.map((a,i)=>['字幕 '+(i+1),[a.title,a.format,a.external?'外挂':'内嵌'].filter(Boolean).join(' · ')])]
  return `<div class="line info"><span>${row(s.resolution,s.codec,s.bits&&s.bits+' 位',sizeText(s.size),s.audio.length&&s.audio.length+' 条音轨',s.subs.length&&s.subs.length+' 条字幕')}</span>${btn('info',v.info?'收起':'文件与音字幕')}</div>
  ${v.info?`<dl id="media-tracks">${list.map(([k,x])=>`<dt>${k}</dt><dd>${esc(x)}</dd>`).join('')}</dl>`:''}`
}

function series(v){
  const seasons=v.item.seasons||[]
  return `<section id="episodes"><div class="line"><h2>${v.batch?'选集缓存':'选集'}</h2><small>${v.episodes.length} 集</small></div>
  ${seasons.length>1?`<div class="flex">${seasons.map((s,i)=>chip('season',s.title,i,v.season===i)).join('')}</div>`:''}
  ${v.batch?`<div class="flex batch">${btn('all',v.picks.size===v.episodes.length?'取消全选':'全选')}${btn('batchConfirm','确认下载（'+v.picks.size+'）','download','primary')}${btn('cancelCache','取消')}<small>仅模拟下载</small></div>`:''}
  <div class="episodes">${v.episodes.map((ep,i)=>`<button class="movie wide ${v.picks.has(i)?'picked':''}" data-act="${v.batch?'pick':'episode'}" data-val="${i}">
  <div class="cover">${picture(ep.backdrop?ep:v.item)}${progress(read(ep))}${v.picks.has(i)?'<b class="score">已选</b>':''}</div>
  <span class="caption">${i+1}. ${esc(ep.title)}</span><small>${row(mins(ep),read(ep).progress&&'已看 '+timeText(read(ep).progress))}</small></button>`).join('')}</div>
  ${v.episodes.length?'':empty('这一季暂无剧集')}</section>`
}
function detail(v){
  const it=v.item, tv=it.kind==='tv', s=it.sources?.[v.source], job=db.jobs.get(it.id)
  const watched=read(tv&&v.episodes?.length?resumeEpisode(v.episodes):it)
  const playable=tv?v.episodes.length:s?.url
  const start=watched.progress&&fraction(watched)<1
  const action=tv?btn('batch','选集缓存','download'):v.cache&&s?cachePanel(v,s):
    job?btn('downloads','查看下载','download'):s?.url?btn('cache','离线缓存','download'):''
  const specs=[s?.resolution,s?.codec,s?.bits&&s.bits+' 位',s?.subs?.length&&'字幕'].filter(Boolean)
  return `<section class="details">${picture(it)}
    <div class="back">${bare('back','back','返回')}</div>
    <div class="detail-body"><div class="portrait">${picture(it,false)}</div>
    <div class="description"><h1>${esc(label(it))}</h1><div class="meta">${metadata(it)}</div>
    ${!tv&&specs.length?`<div class="specs">${specs.map(x=>`<span>${esc(x)}</span>`).join('')}</div>`:''}
    ${it.overview?`<p class="${v.full?'':'short'}">${esc(it.overview)}</p>${it.overview.length>112?btn('full',v.full?'收起简介':'完整简介','','text'):''}`:''}
    <div class="flex detail-actions">
      ${playable?btn('play',start?'继续播放  '+timeText(watched.progress):'播放','play','primary'):''}
      ${bareFavorite(it)}${action}
    </div>${tv?'':sourceButtons(v)}
    ${!tv&&!s?.url?'<p>未找到可直放的原片地址</p>':''}</div></div></section>
    <div class="content low">${tv?series(v):''}
      ${it.cast?.length?`<section class="cast"><h2>演职人员</h2><div class="strip">${it.cast.map((x,i)=>`<div><div class="profile">${icon('person')}${it.profiles?.[i]?`<img src="${esc(it.profiles[i])}" alt="" loading="lazy">`:''}</div><span class="caption">${esc(x)}</span></div>`).join('')}</div></section>`:''}
      ${!tv&&s?mediaInfo(v,s):''}</div>`
}
function bareFavorite(it){
  const saved=db.favorites.has(it.id)
  return btn('favorite','','heart',saved?'active round':'round','',saved?'取消收藏':'收藏')
}
function free(){
  return Math.max(0,128*1024**3-[...db.jobs.values()].reduce((a,j)=>a+j.src.size,0))
}
function enqueue(item,src,done=false){
  if(db.jobs.has(item.id)||!src?.url||src.size>free())return false
  db.jobs.set(item.id,{item,src,done,paused:false,value:done?100:0})
  return true
}

function downloads(v){
  const jobs=[...db.jobs.values()]
  return `<div class="content downloads"><div class="line"><div class="flex"><h2>我的下载</h2><small>可用 ${esc(sizeText(free()))} · 模拟空间</small></div>
    <div class="flex">${v.edit&&v.selected.size?btn('removeMany','删除选中（'+v.selected.size+'）','trash'):''}${jobs.length?btn('manage',v.edit?'完成':'管理'):''}</div></div>
    ${jobs.length?`<div class="posters">${jobs.map(({item:it,src,done,paused,value})=>`<div class="download-item">
      <button class="movie ${v.edit&&v.selected.has(it.id)?'picked':''}" data-act="${v.edit?'select':'detail'}" data-val="${esc(it.id)}">
      <div class="cover">${picture(it,false)}${v.edit&&v.selected.has(it.id)?'<b class="score">已选</b>':''}
      <div class="track"><div data-progress="${esc(it.id)}" style="width:${value}%"></div></div></div><span class="caption">${esc(label(it))}</span></button>
      <div class="line"><small><span data-progress-label="${esc(it.id)}">${done?'模拟完成':paused?'已暂停':value?'下载中 '+value+'%':'排队中'}</span> · ${esc(sizeText(src.size))}</small>
      ${!v.edit?`<div class="flex">${done?'':bare('pause',paused?'play':'pause',paused?'继续':'暂停',it.id)}${bare('remove','trash','删除',it.id)}</div>`:''}</div>
    </div>`).join('')}</div>`:empty('暂无下载')}</div>`
}
function tick(){
  if(currentPlayer)return
  const j=[...db.jobs.values()].find(x=>!x.done&&!x.paused)
  if(!j)return
  j.value=Math.min(100,j.value+4)
  if(j.value===100){
    j.done=true
    if(view.type==='downloads'||view.type==='detail'&&view.item?.id===j.item.id)render()
  }else if(view.type==='downloads'){
    const bar=page.querySelector(`[data-progress="${j.item.id}"]`)
    if(bar){
      bar.style.width=j.value+'%'
      page.querySelector(`[data-progress-label="${j.item.id}"]`).textContent='下载中 '+j.value+'%'
    }
  }
}
setInterval(tick,500)
function remove(ids){
  confirmAction('删除缓存',`确定删除选中的 ${ids.length} 项缓存吗？只移除本次演练记录，飞牛原片会保留。`,'确认删除',()=>{
    ids.forEach(id=>db.jobs.delete(id))
    view.edit=false
    render()
    status('已移除模拟缓存')
  })
}

async function loadHome(){
  const owner=db
  if(owner.home)return
  const h=demo?{libraries:demoLibraries,items:demoItems,recent:demoItems.filter(i=>i.progress)}:await api('home')
  if(owner!==db)return
  owner.home=h
  remember([...h.items,...h.recent])
}
async function full(it){
  if(it.sources?.length||it.seasons?.length||demo)return it
  const owner=db
  const answer=await api('detail?id='+it.id)
  const item={...it,...answer,poster:answer.poster||it.poster,backdrop:answer.backdrop||it.backdrop,progress:answer.progress||it.progress,tvTitle:answer.tvTitle||it.tvTitle}
  owner.items.set(item.id,item)
  return item
}
async function populate(v){
  if(v.type==='detail'){
    if(!v.item){
      v.item=await full(get(v.id))
      v.season=0
      v.picks=new Set()
      if(v.item.sources?.length)sourcePick(v,v.startIndex??preferred(v.item))
    }
    if(v.item.kind==='tv'&&!v.episodes){
      const season=v.item.seasons?.[v.season]
      v.episodes=season?(season.episodes||await api('episodes?id='+season.id)):[]
    }
  }
}
function render(reset=false){
  const n=++operation,v=view, y=reset?view.y||0:page.scrollTop
  header()
  if(reset)page.replaceChildren()
  const showPage=html=>{
    if(n!==operation)return
    page.innerHTML=html
    page.scrollTop=y
    if(reset&&(v.cache||v.batch))reveal(v.batch?'episodes':'cache')
    if(reset&&v.type==='search'&&!v.q)$('#find input')?.focus()
  }
  const loading=setTimeout(()=>{if(n===operation)page.innerHTML=empty('正在读取片库…')},130)
  return (async()=>{
    if(!db.home){await loadHome();if(n===operation)header()}
    if(n!==operation)return
    await populate(v)
    if(n!==operation)return
    if(v.episodes)remember(v.episodes)
    if(v.type==='home')showPage(home())
    else if(v.type==='detail')showPage(detail(v))
    else if(v.type==='downloads')showPage(downloads(v))
    else{
      const html=await listing(v)
      if(n!==operation)return
      if(v.list)remember(v.list)
      showPage(html)
    }
  })().catch(e=>{
    if(n!==operation)return
    showPage(`<div class="empty"><p>${esc(e.message)}</p><div class="flex">${btn('back','返回','back')}${btn('retry','重试','refresh','primary')}${demo?'':btn('connect','重新连接')}</div></div>`)
  }).finally(()=>clearTimeout(loading))
}
function reveal(id){
  const node=$('#'+id)
  if(!node)return
  const box=node.getBoundingClientRect(), frame=page.getBoundingClientRect()
  if(id==='episodes'||box.top<frame.top)page.scrollTop+=(box.top-frame.top)/scale-20
  else if(box.bottom>frame.bottom)page.scrollTop+=(box.bottom-frame.bottom)/scale+20
}
function go(next,push=true){
  if(!overlay.hidden)closeDialog()
  if(push)history.push({...view,y:page.scrollTop})
  else history=[]
  view=next
  return render(true)
}
function back(){
  if(!overlay.hidden)return closeDialog()
  if(view.cache||view.batch)return cancelCache()
  if(view.info){view.info=false;return render()}
  if(view.edit){view.edit=false;return render()}
  if(history.length){
    view=history.pop()
    return render(true)
  }
  return go({type:'home'},false)
}
async function switchLibrary(toDemo){
  if(!toDemo&&!session.connected)return openLogin()
  demo=toDemo
  db=demo?example:live
  return go({type:'home'},false)
}
async function scene(key){
  const preview=key==='risk'||key==='single'
  if(preview)c1=true
  await switchLibrary(true)
  if(preview){
    const id=key==='single'?'noir':'echo'
    return go({type:'detail',id,startIndex:key==='single'?0:1,cache:!example.jobs.has(id)})
  }
  if(key==='batch')return go({type:'detail',id:'transit',batch:true})
  if(key==='remove'){
    const item=get('halo')
    enqueue(item,item.sources[0],true)
    await go({type:'downloads'})
    return remove([item.id])
  }
  await go({type:'detail',id:key==='vr'?'snow':'halo',startIndex:key==='vr'?1:0})
  play(view.item,view.source,key)
}
function play(it,index=0,mode='window',episodes=[]){
  if(currentPlayer)return
  if(!it.sources?.[index]?.url)return status('未找到可用的原片地址')
  const isSample=demo
  player.hidden=false
  $('#desk').inert=true
  $('#tools').classList.add('playing')
  $('#toast').classList.remove('show')
  const close=()=>{
    player.hidden=true
    currentPlayer=null
    $('#desk').inert=false
    $('#tools').classList.remove('playing')
    render()
  }
  currentPlayer=openPlayer(player,{
    item:{...it,title:label(it)},sourceIndex:index,episodes,mode,demo:isSample,
    startTime:sampleTime(read(it),isSample),
    onClose:close,
    onProgress:(seconds,total)=>{
      if(!total)return
      const duration=isSample?it.duration||total:total
      const progress=Math.floor(seconds/total*duration)
      db.progress.delete(it.id)
      db.progress.set(it.id,{...it,progress,duration})
    },
    onEpisode:async (ep,room)=>{
      const v=view
      close()
      status('正在读取剧集…')
      try{
        const next=await full(ep)
        if(view!==v||currentPlayer||!overlay.hidden)return
        const index=preferred(next)
        if(v.type==='detail'&&v.item.kind==='episode'){
          Object.assign(v,{id:ep.id,item:next,cache:false,info:false})
          if(next.sources?.length)sourcePick(v,index)
          render()
        }
        play(next,index,room||mode,episodes)
      }catch(e){status(e.message)}
    }
  })
}
async function startPlay(v=view){
  const origin=view
  if(v.item.kind==='tv'){
    const ep=resumeEpisode(v.episodes)
    if(!ep)return status('没有可播放的剧集')
    const it=await full(ep)
    if(view===origin&&overlay.hidden)play(it,preferred(it),'window',v.episodes)
  }else play(v.item,v.source,'window',v.siblings||[])
}
function cancelCache(){
  view.cache=false
  view.batch=false
  view.picks.clear()
  return render()
}
async function batch(){
  const v=view
  if(!v.picks.size)return status('请先选择一集或多集')
  if(v.saving)return
  v.saving=true
  try{
    let count=0
    const season=v.season, picked=[...v.picks].map(i=>v.episodes[i])
    for(const episode of picked){
      const it=await full(episode)
      if(v!==view||!v.batch||season!==v.season)return
      if(enqueue(it,it.sources?.[preferred(it)]))count++
    }
    status('已加入 '+count+' 集，跳过 '+(picked.length-count)+' 集')
    cancelCache()
  }finally{v.saving=false}
}
const toggle=(set,x)=>set.has(x)?set.delete(x):set.add(x)
async function action(a,value,el){
  const v=view,i=Number(value)
  switch(a){
    case 'version': c1=value==='c1';return render()
    case 'scenes':return openScenes()
    case 'scene':return scene(value)
    case 'account':return account()
    case 'connect':return openLogin()
    case 'probe':return login($('#login'),true)
    case 'logout':case 'connection':return account(a)
    case 'disconnect':
      await api('logout',{})
      session={};live=model()
      return switchLibrary(true)
    case 'zoom':return magnify()
    case 'about':return show('about','FN Bridge 仿真环境','<p>演练 V1.0.1 构建 29 的操作逻辑。离线提醒使用模拟检测结果，切到「构建 28」可对照原有流程。</p><p>飞牛只读模式尝试用浏览器播放原片。演示片库共用 3 分钟内置短片。头显解码、空间声场和佩戴效果须另行实测。</p>')
    case 'theme':
      light=!light
      localStorage.setItem('fn-theme',light?'light':'dark')
      header()
      if(!overlay.hidden)closeDialog()
      return
    case 'dismiss':return closeDialog()
    case 'yes':{
      const fn=pendingAction
      closeDialog()
      return fn?.()
    }
    case 'demo':case 'live':return switchLibrary(a==='demo')
    case 'libs':return show('libraries','选择媒体库',`<div class="choices">${db.home.libraries.map(l=>chip('lib',l.name,l.id,l.id===v.lib)).join('')}</div>`,el)
    case 'refresh':db.home=null;return go({type:'home'},false)
    case 'retry':return render()
    case 'back':return back()
    case 'home':case 'downloads':case 'library':return go({type:a},false)
    case 'search':return go({type:'search'})
    case 'submitSearch':view={type:'search',q:$('#find input').value.trim()};return render(true)
    case 'slide':case 'slideTo':
      v.slide=a==='slideTo'?i:((v.slide||0)+i+heroes().length)%heroes().length
      $('#hero').innerHTML=hero()
      return
    case 'scroll':return el.closest('.shelf').querySelector('.strip').scrollBy({left:i*page.clientWidth*.78,behavior:'smooth'})
    case 'lib':return go({type:'library',lib:value},false)
    case 'sort':return sortMenu(v,el)
    case 'column':case 'order':case 'reloadList':
      closeDialog()
      if(a==='column')v.column=value
      if(a==='order')v.asc=value==='asc'
      if(a==='reloadList')v.list=null
      return render()
    case 'more':{
      el.disabled=true
      try{
        const r=await api('list?'+new URLSearchParams({q:v.q||'',library:v.lib||'',page:v.page+1}))
        if(view!==v)return
        v.page++;v.more=r.hasMore;v.list.push(...r.items)
        return render()
      }finally{el.disabled=false}
    }
    case 'detail':return go({type:'detail',id:value})
    case 'direct':{
      const next={type:'detail',id:value}
      await populate(next)
      if(v===view&&overlay.hidden)return startPlay(next)
      return
    }
    case 'favorite':
      toggle(db.favorites,v.id)
      status(db.favorites.has(v.id)?'已加入本次收藏 · 仅本页可见':'已取消本次收藏')
      return render()
    case 'info':case 'full':case 'side':
      v[a]=!v[a]
      await render()
      if(v===view&&v.info&&a==='info')reveal('media-tracks')
      return
    case 'play':return startPlay()
    case 'source':
      sourcePick(v,i)
      await render()
      if(v.cache)reveal('cache')
      return
    case 'cache':case 'batch':
      v[a]=true
      await render()
      reveal(a==='batch'?'episodes':'cache')
      return
    case 'sub':
      if(v.subs.size>=6&&!v.subs.has(i))return status('每集最多选择 6 条外挂字幕')
      toggle(v.subs,i);return render()
    case 'cancelCache':return cancelCache()
    case 'confirm':{
      const src=v.item.sources[v.source]
      const selected=sidecars(src).filter((s,i)=>v.subs.has(i))
      if(enqueue(v.item,{...src,subs:[...src.subs.filter(s=>!s.external),...selected]})){
        status('已加入「我的下载」 · 仅模拟进度')
        return cancelCache()
      }
      return status('已在下载列表中或模拟空间不足')
    }
    case 'season':v.season=i;v.episodes=null;v.picks.clear();return render()
    case 'episode':return go({type:'detail',id:v.episodes[i].id,siblings:v.episodes})
    case 'pick':toggle(v.picks,i);return render()
    case 'all':v.picks=v.picks.size===v.episodes.length?new Set():new Set(v.episodes.keys());return render()
    case 'batchConfirm':return batch()
    case 'remove':return remove([value])
    case 'pause':{
      const j=db.jobs.get(value)
      j.paused=!j.paused
      return render()
    }
    case 'manage':v.edit=!v.edit;v.selected=new Set();return render()
    case 'select':toggle(v.selected,value);return render()
    case 'removeMany':return remove([...v.selected])
  }
}
async function login(form,probe=false){
  if(form.dataset.busy)return
  const data=new FormData(form)
  const msg=$('#message')
  form.dataset.busy='1'
  msg.textContent=probe?'正在检查…':'正在连接…'
  try{
    if(form.id==='pair')session=await api('pair',{code:data.get('code')})
    else{
      const raw=data.get('address').trim()
      const address=/^https?:\/\//i.test(raw)?raw:'https://'+raw
      const common={address,allowHttp:data.has('allowHttp')}
      if(probe){
        await api('probe',common)
        msg.textContent='已识别飞牛影视服务，可以登录。'
        return
      }
      form.elements.password.value=''
      session=await api('login',{...common,username:data.get('username'),password:data.get('password')})
    }
    live=model()
    await switchLibrary(false)
  }catch(e){msg.textContent=e.message}
  finally{delete form.dataset.busy}
}

mount.addEventListener('click',e=>{
  const b=e.target.closest('button[data-act]')
  if(currentPlayer&&b?.dataset.act!=='zoom')return
  if(e.target===overlay)return closeDialog()
  if(b)action(b.dataset.act,b.dataset.val||'',b).catch(e=>status(e.message))
})
document.addEventListener('input',e=>{
  if(e.target.name==='address'){
    const check=$('.checkbox')
    check.hidden=!/^http:\/\//i.test(e.target.value.trim())
    if(check.hidden)check.querySelector('input').checked=false
  }
})
document.addEventListener('submit',e=>{
  e.preventDefault()
  login(e.target)
})
mount.addEventListener('keydown',e=>{
  if(e.key==='Enter'&&!e.isComposing&&e.target.matches('#find input')){
    e.preventDefault()
    $('#find button').click()
  }
})
document.addEventListener('keydown',e=>{
  if(e.defaultPrevented||currentPlayer||e.key!=='Escape')return
  e.preventDefault()
  back()
})
mount.addEventListener('error',e=>{
  const img=e.target
  if(img.tagName!=='IMG')return
  if(img.dataset.fallback){
    img.src=img.dataset.fallback
    delete img.dataset.fallback
  }else img.hidden=true
},true)
async function init(){
  try{session=await api('state')}catch{status('本机服务不可用，当前仅支持演示片库')}
  const selected=new URLSearchParams(location.search).get('scene')
  if(selected==='risk'||selected==='single')return scene(selected)
  await switchLibrary(!session.connected)
  if(session.canPair&&!session.connected)openLogin()
}
init()
