// The demo models one device. A browser cannot inspect the decoder list on a headset.
export function risk(source, demo) {
  const unknown = detail => ({ level: 'unknown', title: '暂时无法判断离线兼容性', detail })
  if (demo !== true || source?.catalog) return unknown('未连接头显，无法确认这台设备能否离线播放原片。')

  const codec = String(source?.codec ?? '').trim().toUpperCase()
  const bits = positive(source?.bits)
  if (!codec || !bits) return unknown('缺少视频编码或位深信息，无法仅凭分辨率判断。')

  const h264 = ['H264', 'H.264', 'AVC'].includes(codec)
  if (h264 && bits === 10) {
    return {
      level: 'warn', title: '离线播放可能没有画面',
      detail: '模拟设备没有匹配 H.264 10 位视频的解码器。',
    }
  }
  const audio = source?.audio
  if (Array.isArray(audio) && audio.length && audio.every(track => /^DTS/i.test(track?.codec))) {
    return unknown('此片源仅有 DTS 音轨，演示未验证离线音频解码能力。')
  }
  if ((h264 && bits === 8) || (codec === 'HEVC' && bits === 10)) {
    return { level: 'neutral' }
  }
  return unknown('模拟设备未验证这种视频格式。')
}

// Recompute on every selection. Compatibility never overrides the existing storage checks.
export function cacheFeedback(source, { sources = [], available, demo, c1 }) {
  const result = c1 ? risk(source, demo) : null
  const notice = result?.level === 'neutral' ? null : result
  const usable = other => other.id !== source.id && other.url && other.size <= available
  if (notice?.level === 'warn') {
    const alternative = sources.find(other =>
      usable(other) && other.label && risk(other, demo).level === 'neutral')
    if (alternative) notice.detail += '可改选「' + alternative.label + '」。'
  }
  const blocked = !source.url
    ? (sources.some(usable) ? '无可用原片地址，请切换片源' : '无可用原片地址')
    : source.size > available ? '存储空间不足' : ''
  return { notice, blocked, large: source.size > 15 * 1024 ** 3 }
}

function positive(value) {
  const n = typeof value === 'string' ? Number(value) : value
  return Number.isFinite(n) && n > 0 ? n : 0
}

export function sizeText(bytes) {
  const mb = positive(bytes) / 1024 ** 2
  if (!mb) return '大小未知'
  if (mb < 0.1) return '< 0.1 MB'
  return mb >= 1024 ? (mb / 1024).toFixed(1) + ' GB' : mb.toFixed(1) + ' MB'
}

export function timeText(seconds) {
  const t = Math.floor(positive(seconds))
  const pad = n => String(n).padStart(2, '0')
  const hours = Math.floor(t / 3600)
  return (hours ? hours + ':' : '') + pad(Math.floor(t / 60) % 60) + ':' + pad(t % 60)
}

export function fraction(item) {
  const duration = positive(item?.duration)
  return duration ? Math.min(1, positive(item?.progress) / duration) : 0
}

export function sampleTime(item, demo) {
  return demo === true ? fraction(item) * 180 : positive(item?.progress)
}
