// Local interaction model for FN Bridge. The single <video> survives panel and room changes.
const sampleURL = '/media/halo.mp4'
const sampleAudio = [
  {title:'原声 · 立体声', codec:'AAC', channels:2},
  {title:'轻声 · 单声道', codec:'AAC', channels:1}
]
const sampleSubs = [{title:'简体中文', format:'SRT', external:true}]
const formats = {
  auto:'自动识别', flat:'2D 平面', sbs:'左右 3D', tb:'上下 3D', mv:'MV-HEVC 3D',
  vr180:'180° 全景', vr180sbs:'180° 3D 左右', vr180tb:'180° 3D 上下',
  vr360:'360° 全景', vr360sbs:'360° 3D 左右', vr360tb:'360° 3D 上下'
}
const seats = {back:['后排',10.4], mid:['中排',8.5], front:['前排',7.2]}
const cinemaDefaults = {room:'dark', seat:'mid', curve:false, width:100, elevation:0, light:'soft'}
const captionDefaults = {font:100, height:2, delay:0}
const lensNames = ['等距柱状 180°','鱼眼 180°','鱼眼 190°','鱼眼 200° (MKX)']
const list = xs => Array.isArray(xs) ? xs.filter(x => x && typeof x === 'object') : []
const clamp = (n, min, max) => Math.min(max, Math.max(min, Number(n) || 0))
const esc = text => String(text ?? '').replace(/[&<>"']/g, c =>
  ({'&':'&amp;', '<':'&lt;', '>':'&gt;', '"':'&quot;', "'":'&#39;'})[c])
const timecode = value => {
  const t = Math.floor(Math.max(0, Number(value) || 0))
  const pad = n => String(n).padStart(2,'0')
  return (t >= 3600 ? Math.floor(t / 3600) + ':' : '') + pad(Math.floor(t / 60) % 60) + ':' + pad(t % 60)
}
function detectedFormat(source) {
  // Keep the app's file tokens and packing heuristics, without treating 360p as a panorama.
  const name = String(source.file || source.label || '').toLowerCase()
  const ratio = source.height > 0 ? source.width / source.height : 0
  const scope = /360(?!p)|pano|equirect/.test(name) ? 'vr360' : /180(?!p)|vr/.test(name) ? 'vr180' : ''
  let stereo=''
  if (/multiview|mv[-_ ]?hevc/i.test(name+' '+(source.codec || ''))) stereo=scope?'sbs':'mv'
  else if (/左右|side.by.side|(?:^|[^a-z0-9])(?:lr|[hf]?sbs)(?:[^a-z0-9]|$)/.test(name)) stereo='sbs'
  else if (/上下|top.and.bottom|top.bottom|tb3d|(?:^|[^a-z0-9])(?:[hf]?ou|h?ta?b)(?:[^a-z0-9]|$)/.test(name)) stereo='tb'
  else if (name.includes('3d') || ratio>=3.2) stereo='sbs'
  else if (ratio>=.8 && ratio<=.92) stereo='tb'
  return scope+stereo || 'flat'
}
function detectedLens(source) {
  const name=String(source.file || '').toLowerCase()
  if (/mkx200|fisheye200|fe200|200_f/.test(name)) return 3
  if (/fisheye190|fe190|190_f/.test(name)) return 2
  return /fisheye|rf52|180_f/.test(name) ? 1 : 0
}

// No external media URLs or HTML from library records are accepted.
function localURL(url) {
  if (typeof url !== 'string') return ''
  return url === sampleURL || /^\/api\/stream\/[a-zA-Z0-9_-][a-zA-Z0-9_.~-]*$/.test(url) ? url : ''
}
function parseCues(vtt) {
  const seconds = stamp => stamp.replace(',', '.').split(':').reduce((t, n) => t * 60 + Number(n), 0)
  const cues = []
  for (const block of vtt.split(/\r?\n\r?\n/)) {
    const lines = block.trim().split(/\r?\n/)
    const index = lines.findIndex(line => line.includes('-->'))
    if (index === -1) continue
    const [start, , end] = lines[index].split(/\s+/)
    if (start && end) cues.push({start:seconds(start), end:seconds(end), text:lines.slice(index+1).join('\n')})
  }
  return cues
}

const paths = {
  back:'M15 5l-7 7 7 7', close:'M6 6l12 12M18 6L6 18', next:'M9 5l7 7-7 7',
  play:'M8 5l11 7-11 7z', pause:'M7 5h3v14H7zM14 5h3v14h-3z',
  rewind:'M11 6l-6 6 6 6M19 6l-6 6 6 6', forward:'M5 6l6 6-6 6M13 6l6 6-6 6',
  replay:'M4 11a8 8 0 1 1 2 7M4 4v7h7',
  cinema:'M9 3H6Q3 3 3 6v3M15 3h3q3 0 3 3v3M21 15v3q0 3-3 3h-3M9 21H6q-3 0-3-3v-3',
  subs:'M4 5h16q2 0 2 2v10q0 2-2 2H4q-2 0-2-2V7q0-2 2-2zM6 12h5M14 12h4M6 15h2M11 15h7',
  settings:'M9 4l1-2h4l1 2 2 1 2-.3 2 3.4-1.3 1.7V14l1.3 1.8-2 3.5-2.2-.4-1.8 1.2-1 2h-4l-1-2-2-1.2-2 .4-2-3.5L4.4 14v-4L3 8.1l2-3.4L7 5zM15.6 12a3.6 3.6 0 1 1-7.2 0 3.6 3.6 0 1 1 7.2 0',
  lock:'M6 10h12q2 0 2 2v7q0 2-2 2H6q-2 0-2-2v-7q0-2 2-2zM7.5 10V7a4.5 4.5 0 0 1 9 0v3M12 14v3',
  episodes:'M8 6h13M8 12h13M8 18h13M3 6h.6M3 12h.6M3 18h.6',
  source:'M2 8l10-5 10 5-10 5zM2 12l10 5 10-5M2 16l10 5 10-5',
  check:'M4 12l5 5 11-11', move:'M12 2v20M2 12h20M8 6l4-4 4 4M8 18l4 4 4-4M6 8l-4 4 4 4M18 8l4 4-4 4'
}
function icon(name) {
  return `<svg viewBox="0 0 24 24" aria-hidden="true" fill="${['play','pause'].includes(name) ? 'currentColor' : 'none'}"
    stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><path d="${paths[name]}"/></svg>`
}
function btn(action, title, glyph='', kind='', text=!glyph, selected=null) {
  const pressed = selected == null ? '' : `aria-pressed="${!!selected}"`
  return `<button type="button" class="fbp-btn ${kind}" data-act="${esc(action)}" title="${esc(title)}"
    aria-label="${esc(title)}" ${pressed}>${selected ? icon('check') : glyph ? icon(glyph) : ''}${text ? `<span>${esc(title)}</span>` : ''}</button>`
}
const choice = (action,title,on) => btn(action,title,'','fbp-chip',true,on)
function entry(action,title,detail='',selected=null) {
  return `<button type="button" data-act="${esc(action)}" class="fbp-entry" aria-label="${esc(title)}"
    ${selected == null ? '' : `aria-pressed="${!!selected}"`}>
    <span>${esc(title)}${detail ? `<small>${esc(detail)}</small>` : ''}</span>
    ${selected ? '<b>当前</b>' : selected == null ? icon('next') : ''}</button>`
}
function sourceEntry(s,i,current) {
  const size=Number(s.size)
  const memory=size>=2**30 ? (size/2**30).toFixed(1)+' GiB' : size>0 ? (size/2**20).toFixed(1)+' MiB' : ''
  const profile=[s.resolution,s.codec].filter(Boolean).join(' · ')
  const details=[profile!==s.label && profile,s.bits>0 && s.bits+' bit',memory,s.file].filter(Boolean)
  return entry('source:'+i,s.label || '片源 '+(i+1),details.join(' · '),current)
}
const row = (...cells) => `<div class="fbp-row">${cells.join('')}</div>`
const chips = cells => `<div class="fbp-chips">${cells.join('')}</div>`
const toggle = (key,label,on) => `<button type="button" class="fbp-toggle" role="switch" data-act="${key}"
  aria-checked="${on}" aria-label="${label}">${label}<i></i></button>`
function track(key,label,value,min,max,step) {
  return `<input type="range" aria-label="${label}" data-value="${key}" min="${min}" max="${max}" step="${step}"
    value="${value}" style="--fbp-percent:${100 * (value-min) / (max-min || 1)}%">`
}
const rangeLabel = (key,n) => {
  if (key === 'delay') return !n ? '0.0 秒 · 同步' : (n < 0 ? '−' : '+') + (Math.abs(n)/10).toFixed(1) + ' 秒 · ' + (n < 0 ? '提前' : '延后')
  if (key === 'distance') return n + ' 米'
  if (key === 'fov' || key === 'elevation') return n + '°'
  return n + '%'
}
function slider(key,title,value,min,max,step=1,buttons=false) {
  const input = track(key,title,value,min,max,step)
  return `<div class="fbp-slider"><div>${title}<output data-read="${key}">${rangeLabel(key,value)}</output></div>
    ${buttons ? row(btn('dec:'+key,'减小'+title,'','fbp-minus',false), input, btn('inc:'+key,'增大'+title,'','fbp-plus',false)) : input}</div>`
}

// The three staggered rows share a single upholstered seat. All geometry is local.
function theatre() {
  const seatRows = [
    {y:15,scale:.68,count:13,gap:76},
    {y:64,scale:.93,count:10,gap:100},
    {y:146,scale:1.35,count:9,gap:130}
  ]
  const seats = seatRows.map(({y,scale,count,gap},row) =>
    Array.from({length:count}, (_,i) => {
      const col = i - (count-1)/2
      const x = 720 + col*136*scale + (Math.abs(col) > (row===0 ? 3:2) ? Math.sign(col)*gap : 0)
      return `<use href="#fbp-chair" transform="translate(${x} ${y+col*col*1.1}) scale(${scale})"/>`
    }).join('')).join('')
  return `<div class="fbp-auditorium" aria-hidden="true">
    <div class="fbp-wall"></div><div class="fbp-ceiling"><i></i><i></i><i></i><i></i><i></i></div>
    <div class="fbp-wall-side"></div><div class="fbp-wall-side fbp-wall-right"></div>
    <div class="fbp-floor"></div>
    <svg class="fbp-seats" viewBox="0 0 1440 230" preserveAspectRatio="xMidYMin slice">
      <defs>
        <linearGradient id="fbp-leather" x2="0" y2="1"><stop stop-color="#07080b"/><stop offset=".19" stop-color="#232027"/><stop offset=".46" stop-color="#17151d"/><stop offset=".93" stop-color="#0b0911"/></linearGradient>
        <linearGradient id="fbp-wing"><stop stop-color="#07070c"/><stop offset=".18" stop-color="#39313b"/><stop offset=".6" stop-color="#221e26"/><stop offset=".98" stop-color="#0b0a0d"/></linearGradient>
        <linearGradient id="fbp-arm"><stop stop-color="#070609"/><stop offset=".5" stop-color="#302a30"/><stop offset="1" stop-color="#0c0a0d"/></linearGradient>
        <radialGradient id="fbp-head" cx=".5" cy=".05" r=".92"><stop stop-color="#57484c"/><stop offset=".38" stop-color="#362c33"/><stop offset=".88" stop-color="#1c181e"/></radialGradient>
        <g id="fbp-wing-l"><path d="M-58 17Q-46 3-39 13Q-52 62-40 121L-47 178H-57Q-67 57-58 17" fill="url(#fbp-wing)"/>
        <path d="M-48 17Q-57 56-49 141" fill="none" stroke="#827578" opacity=".18"/>
        <path d="M-60 73L-69 105L-69 163L-55 168L-55 78Z" fill="url(#fbp-arm)"/>
        <path d="M-69 104l9-31 5 2-4 32z" fill="#4b4449" opacity=".6"/></g>
        <g id="fbp-chair">
          <rect x="-62" y="32" width="124" height="154" rx="20" fill="#07070b"/>
          <use href="#fbp-wing-l"/><use href="#fbp-wing-l" transform="scale(-1 1)"/>
          <path d="M-48 22Q-47 6-32 6Q0 3 32 6Q47 6 48 22L42 148H-42Z" fill="url(#fbp-leather)"/>
          <path d="M-52 34Q-57 6-42 3Q0-3 42 3Q57 6 52 34Q0 28-52 34" fill="url(#fbp-head)" stroke="#73626a" stroke-width="1.1" stroke-opacity=".18"/>
          <path d="M-51 26Q0 20 51 26M-38 34L-35 130M38 34L35 130" fill="none" stroke="#000" opacity=".33"/>
          <path d="M-50 28Q0 22 50 28" fill="none" stroke="#fff" opacity=".045"/>
        </g>
      </defs>
      ${seats}
    </svg>
  </div>`
}

export function openPlayer(root, {
  item={}, sourceIndex=0, episodes=[], startTime=0, mode='window', demo=true,
  onClose, onProgress, onEpisode
} = {}) {
  const sources = list(item.sources)
  episodes = list(episodes)
  let source = Math.floor(clamp(sourceIndex, 0, Math.max(0,sources.length-1)))
  const current = () => sources[source] ?? {}
  const available = () => sources.length > 1
  const hasEpisodes = episodes.length > 1 && typeof onEpisode === 'function'
  const title = String(item.title || '光环之外')
  const signalController = new AbortController()
  const {signal} = signalController
  const listen = (el,event,fn,options={}) => el.addEventListener(event,fn,{...options,signal})
  const initial = detectedFormat(current())
  let format = mode === 'vr' && !initial.startsWith('vr') ? 'vr180' : 'auto'
  const effective = () => format === 'auto' ? detectedFormat(current()) : format
  if (effective().startsWith('vr')) mode = 'vr'
  else if (mode !== 'cinema') mode = 'window'
  const effects = () => mode !== 'vr' && effective() !== 'mv'
  const settings = {...cinemaDefaults,...captionDefaults, volume:70, brightness:100, ambient:true,
    projection:detectedLens(current()), fov:180, distance:20, speed:1}
  let panel='', parentPanel='', tab='sub', info=false, choosing=false, side='right'
  let audioIndex=0, subIndex=0, subOn=true, cues=[], lastVolume=settings.volume
  let locked=false, visible=true, closed=false, fallback=false, error='', seeking=false
  let pending=Math.max(0,Number(startTime)||0), playingIntent=true, ready=false
  let lastReport=-1, hideTimer, toastTimer, busyTimer
  let yaw=0, pitch=0, drag=null, u=0, v=0
  const sample = () => demo || fallback || current().url === sampleURL
  const tracks = (key,defaults) => {
    const selected = list(current()[key])
    if (!fallback && selected.length) return selected
    return sample() ? defaults : []
  }
  const audio = () => tracks('audio',sampleAudio)
  const subtitles = () => tracks('subs',sampleSubs)
  const player = document.createElement('section')
  player.className = 'fbp-player'
  player.tabIndex = -1
  player.setAttribute('role','dialog')
  player.setAttribute('aria-modal','true')
  player.setAttribute('aria-label','播放 · ' + title)
  player.innerHTML = `
    <div class="fbp-lounge" aria-hidden="true"></div>
    ${theatre()}
    <svg width="0" height="0" aria-hidden="true"><defs>
      <clipPath id="fbp-curved" clipPathUnits="objectBoundingBox"><path d="M0 0 Q.5 .10 1 0 V1 Q.5 .90 0 1 Z"/></clipPath>
    </defs></svg>
    <div class="fbp-film"><div class="fbp-light"></div>
      <div class="fbp-aperture"><video class="fbp-video" playsinline preload="metadata" disablepictureinpicture></video>
      <canvas class="fbp-sphere" hidden></canvas></div>
      <div class="fbp-subtitles"></div>
    </div>
    <div class="fbp-wait" hidden>正在载入影片…</div>
    <div class="fbp-error" role="alert" hidden></div>
    <div class="fbp-ui"></div><div class="fbp-note" role="status" hidden></div>`
  root.replaceChildren(player)
  player.focus({preventScroll:true})
  const find = s => player.querySelector(s)
  const ui = find('.fbp-ui'), video = find('video'), sphere = find('.fbp-sphere')
  const note = find('.fbp-note'), message = find('.fbp-error'), captions = find('.fbp-subtitles')
  const busy = find('.fbp-wait')
  const style = (name,value) => player.style.setProperty('--fbp-'+name, String(value))
  const duration = () => Number.isFinite(video.duration) ? video.duration : 0
  const position = () => ready ? video.currentTime : pending
  let preview
  function notify(text) {
    clearTimeout(toastTimer)
    note.textContent=text
    note.hidden=false
    toastTimer=setTimeout(() => note.hidden=true,2600)
  }
  function report(force=false) {
    if (!ready || closed || fallback || !duration()) return
    const t=video.currentTime
    if (force || Math.abs(t-lastReport) >= 1) {
      lastReport=t
      onProgress?.(t,duration())
    }
  }
  function dispose() {
    if (closed) return
    report(true)
    closed=true
    signalController.abort()
    clearTimeout(hideTimer)
    clearTimeout(toastTimer)
    clearTimeout(busyTimer)
    clearInterval(lightTimer)
    observer.disconnect()
    preview?.destroy()
    video.pause()
    video.removeAttribute('src')
    video.load()
    player.remove()
  }
  function close() {
    if (closed) return
    dispose()
    onClose?.()
  }
  function back() {
    if (closed) return
    if (locked) { locked=false; open('') }
    else if (panel) open(parentPanel)
    else if (error) close()
    else if (mode==='cinema') changeMode('window')
    else if (mode==='vr') { format='flat'; changeMode('window') }
    else close()
  }
  function requestPlay() {
    playingIntent=true
    video.play().catch(e => {
      if (closed || error || e.name==='AbortError') return
      playingIntent=false
      if (e.name==='NotSupportedError') fail('浏览器无法播放这一片源')
      else { show(); notify('请点击播放继续') }
    })
  }
  function togglePlay() {
    if (video.paused || video.ended) {
      if (video.ended) video.currentTime=0
      requestPlay()
    } else { playingIntent=false; video.pause() }
  }
  function seek(target) {
    if (!ready || !duration()) return
    video.currentTime=clamp(target,0,duration())
    sync()
  }
  function waiting(on) {
    clearTimeout(busyTimer)
    busy.hidden=true
    if (on && !error) busyTimer=setTimeout(() => busy.hidden=false,550)
  }
  function fail(text) {
    ready=false
    error=text
    locked=false
    waiting(false)
    message.hidden=false
    message.innerHTML=`<strong>${esc(text)}</strong><p>${sample() ? '请检查本机演示视频是否可用。' : '可切换其他片源，或用本机演示片段体验操作。'}</p>
      ${row(btn('exit','返回'), btn('retry','重试'),available()?btn('sources','片源'):'')}
      ${sample() ? '' : btn('preview','用演示片段预览操作','','fbp-primary')}`
    open('')
  }
  function load(t,autoplay) {
    ready=false
    lastReport=-1
    pending=Math.max(0,Number(t)||0)
    playingIntent=autoplay
    error=''
    message.hidden=true
    message.replaceChildren()
    video.pause()
    video.removeAttribute('src')
    const url=sample() ? sampleURL : localURL(current().url)
    if (!url) {
      video.load()
      fail('当前片源没有可播放的本地地址')
      return
    }
    video.src=url
    video.volume=settings.volume/100
    video.defaultPlaybackRate=settings.speed
    video.playbackRate=settings.speed
    waiting(true)
    video.load()
    if (autoplay) requestPlay()
    open('')
  }
  function setSource(i) {
    if (!available() || !sources[i]) return
    if (i===source && !error && !fallback) return open('')
    const time=position(), auto=ready ? !video.paused : playingIntent
    report(true)
    const previous=sample()
    source=i
    fallback=false
    audioIndex=subIndex=0
    settings.projection=detectedLens(current())
    updateMode()
    if (sample() && previous && ready && !error) {
      selectAudio(0)
      open('')
    } else load(time,auto)
    if (sample()) notify('片源切换仿真 · 继续播放本机演示片段')
  }
  function selectAudio(i) {
    audioIndex=i
    const tracks=video.audioTracks
    if (tracks?.[i] && tracks.length>1 && tracks.length===audio().length) {
      tracks[i].enabled=true
      for (let n=0;n<tracks.length;n++) if (i!==n) tracks[n].enabled=false
    } else if (audio().length>1) notify('音轨选择仿真 · 实际声音由浏览器决定')
  }
  function updateCaption() {
    const t=position()-settings.delay/10
    const line = ready && sample() && subOn && subtitles().length ? cues.find(c=>t>=c.start && t<c.end)?.text : ''
    if (captions.textContent !== (line || '')) captions.textContent=line || ''
  }
  function sync() {
    const t=position(), d=duration()
    const seekbar=find('[data-value="seek"]')
    if (seekbar && !seeking) {
      seekbar.max=String(d || 1)
      seekbar.value=String(t)
      seekbar.disabled=!ready || !d
      seekbar.style.setProperty('--fbp-percent',(d ? 100*t/d : 0)+'%')
      seekbar.setAttribute('aria-valuetext',timecode(t)+' / '+timecode(d))
      find('.fbp-time').textContent=timecode(t)
      find('.fbp-length').textContent=timecode(d)
    }
    const action=find('[data-act="play"]')
    if (action) {
      const label=video.ended?'重新播放':video.paused?'播放':'暂停'
      if (action.title!==label) {
        action.title=label
        action.setAttribute('aria-label',label)
        action.innerHTML=icon(video.ended?'replay':video.paused?'play':'pause')
      }
    }
    updateCaption()
  }
  listen(video,'loadedmetadata',()=>{
    ready=true
    if (duration() && pending>0) video.currentTime = pending>=duration()-0.25 ? 0 : pending
    video.playbackRate=settings.speed
    if (audioIndex>0) selectAudio(audioIndex)
    sync()
  })
  listen(video,'waiting',()=>waiting(true))
  listen(video,'canplay',()=>{ waiting(false); sync(); preview?.paint() })
  listen(video,'playing',()=>{ playingIntent=true; waiting(false); sync(); show(); preview?.paint() })
  listen(video,'pause',()=>{ if(ready && video.paused) { sync(); show(); report(true) } })
  listen(video,'ended',()=>{ sync(); show(); report(true) })
  listen(video,'timeupdate',()=>{ sync(); report() })
  listen(video,'seeked',()=>{ sync(); report(true); preview?.paint() })
  listen(video,'error',()=>{
    if (!video.error || !video.hasAttribute('src')) return
    pending=position()
    fail(video.error.code===2 ? '媒体连接中断' : '浏览器无法读取或解码此片源')
  })
  fetch('/media/halo.vtt',{signal}).then(r=>r.ok?r.text():'').then(vtt=>{
    cues=parseCues(vtt)
    updateCaption()
  }).catch(()=>{})

  function timeline() {
    return `<div class="fbp-line"><span class="fbp-time">${timecode(position())}</span>
      ${track('seek','播放进度',position(),0,duration()||1,.1)}<span class="fbp-length">${timecode(duration())}</span></div>`
  }
  const transport = () => `<div class="fbp-transport">${btn('rewind','后退 10 秒','rewind')}
    ${btn('play','播放','play','fbp-primary')}${btn('forward','前进 10 秒','forward')}</div>`
  const seatRow = () => row(...Object.entries(seats).map(([key,[label]])=>choice('seat:'+key,label,settings.seat===key)))
  function bar() {
    const vr=mode==='vr'
    return `<div class="fbp-dock fbp-glass">
      ${vr ? `<div class="fbp-heading">${btn('exit','结束播放','close')}<strong>${esc(title)}</strong>
        ${btn('drag','拖动播放栏','move')}${btn('lock','锁定','lock')}</div>` : ''}
      ${timeline()}
      <div class="fbp-bar">
        <div class="fbp-left">
          ${!vr ? btn('exit','结束播放并返回','back') + btn('cinema','沉浸观影','cinema') : ''}
          ${hasEpisodes ? btn('episodes','选集','episodes') : ''}
          ${vr && available() ? btn('sources','片源','source') : ''}
        </div>
        ${transport()}
        <div class="fbp-right">${btn('subtitles','音轨与字幕','subs','',true)}${btn('more','更多','settings')}</div>
      </div>
    </div>`
  }
  function remote() {
    return `<div class="fbp-remote fbp-glass">
      <div class="fbp-heading"><strong>影院</strong>${btn('swap','左右换边')}${btn('hide','收起')}</div>
      ${row(choice('room:dark','暗场巨幕',settings.room==='dark'),choice('room:private','私人影厅',settings.room==='private'))}
      ${seatRow()}
      ${row(btn('adjust','银幕调节  '+settings.width+'%','','fbp-wide'),btn('center','回正'))}
      <hr>${timeline()}${transport()}
      ${hasEpisodes || available() ? row(hasEpisodes ? btn('episodes','选集'):'',available() ? btn('sources','片源'):'') : ''}
      ${row(btn('subtitles','音轨与字幕','','fbp-wide'),btn('lock','锁定'),btn('more','更多'))}
      ${row(btn('window','返回窗口'),btn('exit','结束播放'))}
    </div>`
  }
  function adjust() {
    const stepper=(key,label,min,max)=>`<div class="fbp-step"><span>${label}</span><b>${rangeLabel(key,settings[key])}</b>
      <button type="button" data-act="dec:${key}" aria-label="${key==='width'?'缩小':'降低'}银幕" ${settings[key]<=min?'disabled':''}>−</button>
      <button type="button" data-act="inc:${key}" aria-label="${key==='width'?'放大':'升高'}银幕" ${settings[key]>=max?'disabled':''}>＋</button></div>`
    return `<p>${settings.room==='dark'?'暗场巨幕':'私人影厅'} · ${seats[settings.seat][0]} · ${seats[settings.seat][1]} 米</p>
      ${seatRow()}${row(choice('flat','平面',!settings.curve),choice('curve','微曲',settings.curve))}
      ${stepper('width','大小',80,120)}${stepper('elevation','高度',-3,15)}
      ${effects()?row('<span>映光</span>',...['off','soft','normal'].map((k,i)=>choice('light:'+k,['关闭','柔和','标准'][i],settings.light===k))):''}
      <hr>${row(btn('resetScreen','恢复默认'),btn('center','回正'))}`
  }
  function speed() {
    return `<div class="fbp-group"><strong>倍速</strong>
      ${chips([.75,1,1.25,1.5,2].map(rate=>choice('speed:'+rate,rate+'×',settings.speed===rate)))}</div>`
  }
  function more() {
    if (mode!=='window') return speed()+slider('volume','音量',settings.volume,0,100)
      +(effects()?slider('brightness','画面亮度',settings.brightness,25,160):'')+playSettings()
    return speed()+entry('lock','锁定屏幕')+(available()?entry('sources','片源'):'')
      +entry('volume','音量')+entry('brightness','亮度')+entry('settings','播放设置')
  }
  function playSettings() {
    const details = [
      ['播放来源',sample()?'演示片段':'飞牛影视'],
      ['画面格式',formats[effective()]+(effective()!=='flat'?' · 仿真':'')],
      ['实际视频尺寸',video.videoWidth ? video.videoWidth+' × '+video.videoHeight : '未读取'],
      ['播放时长',timecode(duration())],
      ['音视频解码','由浏览器处理'],
      ['音轨选择',audio()[audioIndex]?.title || '由浏览器决定']
    ]
    const formatChoices = vr=>chips(Object.entries(formats)
      .filter(([k])=>k!=='auto' && k.startsWith('vr')===vr).map(([k,label])=>choice('format:'+k,label,k===format)))
    const label = (format==='auto'?'自动识别 · ':'') + formats[effective()]
    return entry('formats','画面格式',label+' · '+(choosing?'收起':'手动校正'))+
      (choosing?`<div class="fbp-group"><p>分屏按单眼预览，VR 可拖动画面环视。这里只模拟空间效果。</p>
        ${choice('format:auto','自动识别',format==='auto')}
        <small>2D / 原生 3D 平面</small>${formatChoices(false)}<small>VR 180° / 360°</small>${formatChoices(true)}</div>`:'')+
      (effective().startsWith('vr180')?`<div class="fbp-group"><strong>VR180 投影方式</strong>
        ${chips(lensNames.map((n,i)=>choice('lens:'+i,n,settings.projection===i)))}
        ${slider('fov','VR 半球视野',settings.fov,90,180)}${slider('distance','VR 屏幕距离',settings.distance,5,30)}</div>`:'')+
      (mode==='vr' && (u || v)?btn('resetDock','复位 VR 播放栏位置'):'')+
      toggle('info','显示视频详细信息',info)+
      (info?`<dl class="fbp-info">${details.map(([name,val])=>`<dt>${name}</dt><dd>${esc(val)}</dd>`).join('')}</dl>
      <p>浏览器预览不代表头显的解码、空间渲染和实际声道输出。</p>`:'')
  }
  function subtitlePanel() {
    const subs=subtitles(), tracks=audio()
    if (!subs.length && !tracks.length) return '<p>本片没有可选音轨或字幕</p>'
    const tabs=subs.length?chips([choice('tab:sub','字幕',tab==='sub'),
      ...(tracks.length?[choice('tab:audio','音轨',tab==='audio')]:[]),choice('tab:style','字幕调节',tab==='style')]):''
    if (tab==='audio' || !subs.length) return tabs + tracks.map((t,i)=>{
      const label=t.title || '音轨 '+(i+1)
      const channels=({1:'单声道',2:'立体声',6:'5.1 声道',8:'7.1 声道'})[t.channels] || (t.channels?t.channels+' 声道':'')
      return entry('audio:'+i,label,[t.codec,channels].filter(Boolean).join(' · '),i===audioIndex)
    }).join('') + '<p>音轨切换为仿真操作。仅在浏览器提供对应音轨时切换实际声音。</p>'
    if (tab==='style') return tabs+slider('font','字幕字号',settings.font,50,200,5,true)
      +slider('height','字幕高度',settings.height,0,100,1,true)+slider('delay','字幕延时',settings.delay,-100,100,1,true)
      +btn('resetSubs','恢复默认') + (!subOn?'<p>字幕已关闭</p>':'')
    return tabs+toggle('subsOn','字幕开关',subOn)
      +subs.map((s,i)=>entry('sub:'+i,s.title || '字幕 '+(i+1),[s.external?'外挂':'内嵌',s.format].filter(Boolean).join(' · '),subOn && subIndex===i)).join('')
      + (sample()?'<p>当前画面使用《光环之外》的中文字幕。</p>':'<p>字幕选项仅供仿真，当前媒体没有可用的网页字幕文件。</p>')
  }
  function panelHTML() {
    const actions = {
      more:['更多',more], settings:['播放设置',playSettings], subtitles:['音轨与字幕',subtitlePanel],
      volume:['音量',()=>slider('volume','音量',settings.volume,0,100)+btn('mute',settings.volume?'静音':'取消静音')],
      brightness:['亮度',()=>slider('brightness','画面亮度',settings.brightness,25,effects()?160:100)
        +chips([[65,'夜间'],[100,'标准'],...(effects()?[[130,'增亮']]:[])].map(([n,l])=>choice('preset:'+n,l+' '+n+'%',settings.brightness===n)))
        +(effects()?toggle('ambient','影片氛围光',settings.ambient):'')],
      adjust:['银幕调节',adjust],
      sources:['片源',()=>sources.map((s,i)=>sourceEntry(s,i,i===source && !error && !fallback)).join('')
        + (demo?'<p>片源选择为仿真，实际播放本机演示片段。</p>':'')],
      episodes:['选集',()=>episodes.map((ep,i)=>entry('episode:'+i,ep.title || '第 '+(i+1)+' 集',
        ep.progress>0 ? '上次看到 '+timecode(ep.progress) : '',String(ep.id)===String(item.id))).join('')]
    }
    const [name,body]=actions[panel]
    const label=panel==='more' && mode==='window' ? esc(title.trim().slice(0,38)) || name : name
    const heading=panel==='adjust'? `<strong>银幕调节</strong>${btn('back','完成')}`
      : `${parentPanel?btn('back','返回更多','back','',true):''}<strong>${label}</strong>${btn('dismiss','关闭菜单','close')}`
    return `<div class="fbp-popup fbp-glass" aria-label="${name}">
      <div class="fbp-heading">${heading}</div><div class="fbp-scroll">${body()}</div></div>`
  }
  function render() {
    const prev=find('.fbp-scroll')?.scrollTop || 0
    const focus=ui.contains(document.activeElement) ? document.activeElement.dataset.act : null
    style('x',u+'px')
    style('y',v+'px')
    player.dataset.locked=locked
    player.dataset.side=side
    player.dataset.panel=panel
    ui.innerHTML=locked?btn('unlock','解除锁定','lock','fbp-unlock fbp-primary'):
      ((panel && mode!=='window') || error?'':mode==='cinema'?remote():bar()) + (panel?panelHTML():'')
    if (panel && mode==='window') {
      const anchor=panel==='episodes' || panel==='subtitles' ? panel : 'more'
      find('.fbp-dock [data-act="'+anchor+'"]')?.setAttribute('aria-expanded','true')
    }
    if (find('.fbp-scroll')) find('.fbp-scroll').scrollTop=prev
    if (focus) Array.from(ui.querySelectorAll('[data-act]')).find(b=>b.dataset.act===focus)?.focus({preventScroll:true})
    sync()
    updateView()
  }
  function open(page,prev='') {
    panel=page
    parentPanel=prev
    choosing=info=false
    if (panel==='subtitles') tab=subtitles().length?'sub':'audio'
    if (find('.fbp-scroll')) find('.fbp-scroll').scrollTop=0
    render()
    show()
  }
  function visibility(on) {
    visible=on
    player.dataset.visible=on
    ui.hidden=!on
  }
  function show() {
    visibility(true)
    clearTimeout(hideTimer)
    if (error || panel || (!locked && video.paused)) return
    hideTimer=setTimeout(()=>{
      if (!locked && (drag || ui.matches(':hover') || ui.querySelector(':focus-visible') || seeking)) return show()
      visibility(false)
    }, mode==='window' && !locked ? 5500 : 5000)
  }
  function changeMode(next) {
    if (mode==='cinema' || next==='cinema') settings.elevation=0
    mode=next
    locked=false
    yaw=pitch=0
    open('')
  }
  function updateMode() {
    changeMode(effective().startsWith('vr')?'vr':mode==='vr'?'window':mode)
  }
  function updateView() {
    const fmt=effective()
    player.dataset.mode=mode
    player.dataset.room=settings.room
    player.dataset.curved=settings.curve && mode==='cinema'
    player.dataset.split=fmt.endsWith('sbs')?'sbs':fmt.endsWith('tb')?'tb':''
    style('size',settings.width/100*8.5/seats[settings.seat][1])
    style('elevation',settings.elevation*-.85+'cqh')
    style('seat-shift',({front:10,mid:0,back:-6})[settings.seat]+'cqh')
    style('brightness',mode==='window'&&!effects()?Math.min(1,settings.brightness/100):effects()?settings.brightness/100:1)
    const light=mode==='window' ? (settings.ambient ? .25 : 0) : ({off:0,soft:.48,normal:.92})[settings.light]
    style('glow',effects() ? light : 0)
    style('caption-size',settings.font/100)
    style('caption-top',(96-settings.height*.92)+'%')
    style('caption-offset',(settings.height-100)+'%')
    if (mode==='vr') {
      if (!preview) preview=panorama(video,sphere,()=>({fmt:effective(),settings,yaw,pitch}))
      sphere.hidden=!preview.available
      if (!preview.available) {
        style('pan-x',(-yaw*(fmt.endsWith('sbs')?5:10))+'%')
        style('pan-y',(pitch*(fmt.endsWith('tb')?9:18))+'%')
        style('zoom',fmt.startsWith('vr180')?1.25+settings.fov/350+(30-settings.distance)/70:1.7)
      }
      preview.paint()
    } else sphere.hidden=true
  }

  // At most two tiny readbacks per second for the simulated frame light.
  const swatch=document.createElement('canvas')
  swatch.width=swatch.height=1
  const sampleContext=swatch.getContext('2d',{willReadFrequently:true})
  let sampledAt=-1
  const lightTimer=setInterval(()=>{
    if (!sampleContext || !ready || video.readyState<2 || video.currentTime===sampledAt || !effects() || document.hidden ||
        (mode==='cinema'?settings.light==='off':!settings.ambient)) return
    try {
      sampleContext.drawImage(video,0,0,1,1)
      sampledAt=video.currentTime
      const rgb=sampleContext.getImageData(0,0,1,1).data
      style('reflection',Array.from(rgb.slice(0,3),n=>Math.min(255, n*2+18)).join(' '))
    } catch { clearInterval(lightTimer) }
  },500)

  function setValue(key,n) {
    if (key==='seek') return seek(n)
    settings[key]=n
    if (key==='volume') {
      video.volume=n/100
      video.muted=!n
      if (n) lastVolume=n
      const mute=find('[data-act="mute"]')
      if (mute) {
        mute.title=n?'静音':'取消静音'
        mute.setAttribute('aria-label',mute.title)
        mute.textContent=mute.title
      }
    }
    const output=find('[data-read="'+key+'"]')
    if (output) output.textContent=rangeLabel(key,n)
    updateCaption()
    updateView()
  }
  function run(action) {
    const [key,val]=action.split(':'), i=Number(val)
    switch (key) {
      case 'exit': return close()
      case 'back': return back()
      case 'dismiss': return open('')
      case 'hide': return visibility(false)
      case 'retry': return load(pending,true)
      case 'preview':
        fallback=true
        audioIndex=subIndex=0
        format='flat'
        changeMode('window')
        return load(0,true)
      case 'play': return togglePlay()
      case 'rewind': return seek(position()-10)
      case 'forward': return seek(position()+10)
      case 'lock': locked=true; return open('')
      case 'unlock': locked=false; return open('')
      case 'swap': side=side==='right'?'left':'right'; break
      case 'cinema': return changeMode('cinema')
      case 'window': return changeMode('window')
      case 'center': settings.elevation=0; notify('已回正 · 恢复水平视线'); break
      case 'resetScreen': Object.assign(settings,cinemaDefaults); break
      case 'room': case 'seat': case 'light': settings[key]=val; break
      case 'curve': case 'flat': settings.curve=key==='curve'; break
      case 'more': case 'subtitles': case 'adjust': case 'episodes':
        return open(panel===key || parentPanel===key ? '' : key)
      case 'sources':
      case 'volume': case 'brightness': case 'settings':
        return open(panel===key?'':key,panel==='more'?'more':'')
      case 'speed': settings.speed=i; video.playbackRate=i; return open('')
      case 'source': return setSource(i)
      case 'episode': {
        const ep=episodes[i]
        if (!ep || String(ep.id)===String(item.id)) return open('')
        dispose()
        return onEpisode(ep,mode)
      }
      case 'tab': tab=val; break
      case 'subsOn': subOn=!subOn; break
      case 'sub': subIndex=i; subOn=true; return open('')
      case 'audio': selectAudio(i); return open('')
      case 'resetSubs': Object.assign(settings,captionDefaults); break
      case 'mute': setValue('volume',settings.volume?0:lastVolume); break
      case 'preset': setValue('brightness',i); break
      case 'ambient': settings.ambient=!settings.ambient; break
      case 'formats': choosing=!choosing; break
      case 'info': info=!info; break
      case 'format':
        format=val
        if (val==='auto') settings.projection=detectedLens(current())
        return updateMode()
      case 'lens': settings.projection=i; break
      case 'resetDock': u=v=0; break
      case 'drag': return
      case 'inc': case 'dec': {
        const sign=key==='inc'?1:-1
        if (val==='width') settings.width=clamp(settings.width+5*sign,80,120)
        else if (val==='elevation') settings.elevation=clamp(settings.elevation+3*sign,-3,15)
        else {
          const input=find('[data-value="'+val+'"]')
          setValue(val,clamp(settings[val]+Number(input.step)*sign,input.min,input.max))
        }
        break
      }
      default: return
    }
    render()
  }
  listen(player,'input',ev=>{
    const input=ev.target
    if (!input.matches('input[data-value]')) return
    input.style.setProperty('--fbp-percent',100*(input.value-input.min)/(input.max-input.min)+'%')
    setValue(input.dataset.value,Number(input.value))
    if (input.dataset.value==='seek') find('.fbp-time').textContent=timecode(Number(input.value))
    show()
  })
  let skipClick=false
  listen(player,'click',ev=>{
    ev.stopPropagation()
    if (skipClick) { skipClick=false; return }
    const button=ev.target.closest('button[data-act]')
    if (button) {
      run(button.dataset.act)
      if (!closed && visible) show()
    } else if (!ui.contains(ev.target) && !message.contains(ev.target)) {
      if (locked || !visible) show()
      else if (panel) open('')
      else if (!error) visibility(false)
    }
  })
  listen(player,'pointerdown',ev=>{
    skipClick=false
    if (ev.target.matches('[data-value="seek"]')) seeking=true
    if (mode!=='vr' || locked || error || ev.button!==0 || panel) return
    const handle=ev.target.closest('[data-act="drag"]')
    if (!handle && ui.contains(ev.target)) return
    const target=handle || player
    target.setPointerCapture(ev.pointerId)
    // Pointer units reflect the scaled viewport, whereas the VR HUD uses logical stage pixels.
    const rect=player.getBoundingClientRect()
    drag={x:ev.clientX, y:ev.clientY, handle, yaw, pitch, u, v, id:ev.pointerId,
      sx:player.clientWidth/rect.width, sy:player.clientHeight/rect.height}
  })
  function boundDock(x,y) {
    const dock=find('.fbp-dock')
    const dx=Math.max(0,(player.clientWidth-(dock?.offsetWidth || 880))/2-8)
    const dy=Math.max(0,player.clientHeight-(dock?.offsetHeight || 200)-60)
    u=clamp(x,-dx,dx)
    v=clamp(y,-dy,10)
    style('x',u+'px'); style('y',v+'px')
  }
  listen(player,'pointermove',ev=>{
    if (!drag || ev.pointerId!==drag.id) return
    const px=ev.clientX-drag.x,py=ev.clientY-drag.y
    if (!skipClick && Math.hypot(px,py)<4) return
    const dx=px*drag.sx,dy=py*drag.sy
    skipClick=true
    if (drag.handle) boundDock(drag.u+dx,drag.v+dy)
    else {
      const limit=effective().startsWith('vr180')?1.4:Math.PI
      yaw=clamp(drag.yaw-dx/player.clientWidth*3.1,-limit,limit)
      pitch=clamp(drag.pitch+dy/player.clientHeight*2,-1.2,1.2)
      updateView()
    }
  })
  function release() { drag=null; seeking=false }
  listen(window,'pointerup',release)
  listen(window,'pointercancel',release)
  listen(document,'keydown',ev=>{
    if (closed || ev.altKey || ev.ctrlKey || ev.metaKey) return
    if (ev.key==='Escape') { ev.preventDefault(); ev.stopImmediatePropagation(); back(); return }
    if (ev.key==='Tab') {
      ev.preventDefault()
      ev.stopImmediatePropagation()
      show()
      const area=panel?find('.fbp-popup'):error?message:ui
      const controls=Array.from(area.querySelectorAll('button:enabled,input:enabled'))
      const start=controls.indexOf(document.activeElement)
      const next=start<0 ? (ev.shiftKey?controls.length-1:0) : (start+(ev.shiftKey?-1:1)+controls.length)%controls.length
      controls[next]?.focus()
      return
    }
    if (ev.target instanceof HTMLInputElement || ev.key===' ' && ev.target instanceof HTMLButtonElement) return
    const action=({' ':'play',k:'play',ArrowRight:'forward',ArrowLeft:'rewind',m:'mute',l:'lock'})[ev.key]
    if (!action || error) return
    ev.preventDefault()
    ev.stopImmediatePropagation()
    if (locked) return show()
    run(action); show()
  },{capture:true})
  function resize() {
    if (mode==='vr') { boundDock(u,v); preview?.paint() }
  }
  const observer=new ResizeObserver(resize)
  observer.observe(player)
  load(pending,true)
  return {close,back}
}

// Project a single eye of the video onto a virtual sphere. This is a mouse/touch
// preview, with a simple pan fallback on browsers without a WebGL context.
function panorama(video, canvas, readPose) {
  const gl=canvas.getContext('webgl',{alpha:false,antialias:false,preserveDrawingBuffer:true})
  let available=false, frame, lastFrame=-1
  const cancel=()=>{ if(frame) cancelAnimationFrame(frame); frame=0 }
  function shader(type,code) {
    const s=gl.createShader(type)
    gl.shaderSource(s,code)
    gl.compileShader(s)
    if (!gl.getShaderParameter(s,gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s))
    return s
  }
  let program
  try {
    if (!gl) throw new Error('WebGL unavailable')
    program=gl.createProgram()
    const vert=shader(gl.VERTEX_SHADER,`
      attribute vec2 xy;
      varying vec2 pos;
      void main(){ pos=xy; gl_Position=vec4(xy,0.,1.); }
    `)
    const frag=shader(gl.FRAGMENT_SHADER,`
      precision highp float;
      uniform sampler2D tex;
      uniform vec2 rot, eye;
      uniform float aspect, arc, lens, zoom;
      varying vec2 pos;
      const float pi=3.14159265;
      void main(){
        vec3 r=normalize(vec3(pos.x*aspect,pos.y,zoom));
        r.yz=mat2(cos(rot.y),-sin(rot.y),sin(rot.y),cos(rot.y))*r.yz;
        r.xz=mat2(cos(rot.x),-sin(rot.x),sin(rot.x),cos(rot.x))*r.xz;
        vec2 uv=vec2(atan(r.x,r.z)/arc, -asin(clamp(r.y,-1.,1.))/pi);
        if(lens>0.){
          uv=vec2(r.x,-r.y)/max(length(r.xy),.0001)*acos(clamp(r.z,-1.,1.))/lens;
          if(length(uv)>.5){ gl_FragColor=vec4(.01,.01,.014,1.);return; }
        }
        uv+=.5;
        if(uv.x<0.||uv.x>1.||uv.y<0.||uv.y>1.){gl_FragColor=vec4(.01,.01,.014,1.);return;}
        gl_FragColor=texture2D(tex,uv*eye);
      }
    `)
    gl.attachShader(program,vert)
    gl.attachShader(program,frag)
    gl.linkProgram(program)
    gl.deleteShader(vert)
    gl.deleteShader(frag)
    if (!gl.getProgramParameter(program,gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(program))
    gl.useProgram(program)
    const xy=gl.getAttribLocation(program,'xy')
    gl.bindBuffer(gl.ARRAY_BUFFER,gl.createBuffer())
    gl.bufferData(gl.ARRAY_BUFFER,new Float32Array([-1,-1,3,-1,-1,3]),gl.STATIC_DRAW)
    gl.vertexAttribPointer(xy,2,gl.FLOAT,false,0,0)
    gl.enableVertexAttribArray(xy)
    gl.bindTexture(gl.TEXTURE_2D,gl.createTexture())
    for (const key of [gl.TEXTURE_WRAP_S,gl.TEXTURE_WRAP_T]) gl.texParameteri(gl.TEXTURE_2D,key,gl.CLAMP_TO_EDGE)
    gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MIN_FILTER,gl.LINEAR)
    available=true
  } catch { available=false }
  const uniform=key=>gl.getUniformLocation(program,key)
  function paint(force=true) {
    cancel()
    if (canvas.hidden || !available || !canvas.isConnected) return
    const w=canvas.clientWidth,h=canvas.clientHeight
    if (video.readyState>=2 && w && h && (force || video.currentTime!==lastFrame)) {
      const ratio=Math.min(devicePixelRatio || 1,1920/w,1080/h)
      if (canvas.width!==Math.round(w*ratio) || canvas.height!==Math.round(h*ratio)) {
        canvas.width=Math.round(w*ratio); canvas.height=Math.round(h*ratio)
      }
      const {fmt,settings,yaw,pitch}=readPose(), half=fmt.startsWith('vr180')
      gl.viewport(0,0,canvas.width,canvas.height)
      gl.uniform2f(uniform('rot'),yaw,pitch)
      gl.uniform2f(uniform('eye'),fmt.endsWith('sbs') ? .5 : 1,fmt.endsWith('tb') ? .5 : 1)
      gl.uniform1f(uniform('aspect'),w/h)
      gl.uniform1f(uniform('arc'),half?settings.fov*Math.PI/180:Math.PI*2)
      const lens=settings.fov===180 ? [0,180,190,200][settings.projection] : settings.fov
      gl.uniform1f(uniform('lens'),half && settings.projection ? lens*Math.PI/180 : 0)
      gl.uniform1f(uniform('zoom'),half?1.4-settings.distance/60:1)
      try {
        gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,gl.RGBA,gl.UNSIGNED_BYTE,video)
        gl.drawArrays(gl.TRIANGLES,0,3)
        lastFrame=video.currentTime
      } catch { available=false; canvas.hidden=true; return }
    }
    if (!video.paused && !video.ended) frame=requestAnimationFrame(()=>paint(false))
  }
  return {
    get available(){return available},
    paint,
    destroy() { cancel(); gl?.getExtension('WEBGL_lose_context')?.loseContext() }
  }
}
