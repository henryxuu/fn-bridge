import test from 'node:test'
import assert from 'node:assert/strict'
import { demoItems } from '../public/demo.js'
import { cacheFeedback, risk, sizeText, timeText, fraction, sampleTime } from '../public/logic.js'

const [regular, high, incomplete] = demoItems.find(item => item.id === 'echo').sources
const preview = { c1: true, demo: true, available: 128 * 1024 ** 3, sources: [regular, high, incomplete] }

test('C1 仅依据演示片源的编码与位深显示预设风险', () => {
  const warning = risk(high, true)
  assert.equal(warning.level, 'warn')
  assert.equal(warning.title, '离线播放可能没有画面')
  assert.match(warning.detail, /模拟设备.*H\.264 10 位/)
  assert.deepEqual(risk(regular, true), { level: 'neutral' })
  assert.equal(risk(incomplete, true).title, '暂时无法判断离线兼容性')
  assert.equal(risk(incomplete, true).level, 'unknown')
  assert.equal(risk({ ...high, bits: 0 }, true).level, 'unknown')
  assert.equal(risk({ ...high, codec: 'HEVC', resolution: '4K' }, true).level, 'neutral')
  assert.equal(risk({ ...regular, audio: [{ codec: 'DTS' }] }, true).level, 'unknown')
  assert.equal(risk(null, true).level, 'unknown')
})

test('单片源示例内嵌字幕，普通片源无需额外提示，切回普通片源后无残留提醒', () => {
  const { sources } = demoItems.find(item => item.id === 'noir')
  assert.equal(sources.length, 1)
  assert.ok(sources[0].subs.length && sources[0].subs.every(track => !track.external))
  assert.deepEqual(cacheFeedback(sources[0], { ...preview, sources }), { notice: null, blocked: '', large: false })
  assert.deepEqual([high, regular, incomplete, regular].map(source =>
    cacheFeedback(source, preview).notice?.level), ['warn', undefined, 'unknown', undefined])
  assert.equal(cacheFeedback(high, { ...preview, c1: false }).notice, null)
})

test('只在存在可用、空间足够且未检出风险的替代文件时建议改选', () => {
  assert.match(cacheFeedback(high, preview).notice.detail, /改选「常规版」/)
  for (const sources of [[high], [high, incomplete], [high, { ...regular, url: '' }],
    [high, { ...regular, size: preview.available + 1 }]]) {
    const { notice, blocked } = cacheFeedback(high, { ...preview, sources })
    assert.equal(notice.level, 'warn')
    assert.doesNotMatch(notice.detail, /常规版|改选/)
    assert.equal(blocked, '')
  }
  const missing = { ...regular, url: '' }
  assert.doesNotMatch(cacheFeedback(missing, { ...preview, sources: [missing] }).blocked, /切换/)
})

test('正常片源仍独立判断 15 GB 阈值和可用空间', () => {
  const size = 15 * 1024 ** 3
  assert.equal(cacheFeedback({ ...regular, size }, preview).large, false)
  assert.deepEqual(cacheFeedback({ ...regular, size: size + 1 }, { ...preview, available: size }),
    { notice: null, blocked: '存储空间不足', large: true })
  assert.equal(cacheFeedback(incomplete, preview).large, true)
})

test('真实片源和未指定模式均不作出头显兼容性结论', () => {
  assert.equal(cacheFeedback({ ...regular, catalog: true }, preview).notice.level, 'unknown')
  assert.equal(cacheFeedback(high, { ...preview, demo: false }).notice.level, 'unknown')
  for (const demo of [false, undefined, 'true']) {
    for (const source of [regular, high, incomplete, undefined]) {
      const result = risk(source, demo)
      assert.equal(result.level, 'unknown')
      assert.match(result.detail, /未连接头显/)
      assert.doesNotMatch(result.detail, /常规版|无法播放|没有画面/)
    }
  }
})

test('按片库大小显示 GB 或 MB，区分未知大小与小文件', () => {
  assert.equal(sizeText(regular.size), '4.8 GB')
  assert.equal(sizeText(high.size), '12.6 GB')
  assert.equal(sizeText(25 * 1024 ** 2), '25.0 MB')
  assert.equal(sizeText(100), '< 0.1 MB')
  for (const bytes of [0, -1, null, undefined, NaN, Infinity]) assert.equal(sizeText(bytes), '大小未知')
})

test('播放时间按整秒显示，跨小时保留分钟和秒数的前导零', () => {
  assert.equal(timeText(4682), '1:18:02')
  assert.equal(timeText(182.9), '03:02')
  assert.equal(timeText(3600), '1:00:00')
  assert.equal(timeText(-1), '00:00')
  assert.equal(timeText(Infinity), '00:00')
})

test('演示续播按原片比例缩放到 180 秒，真实播放保留原始秒数', () => {
  const movie = Object.freeze({ duration: 7200, progress: 1800 })
  assert.equal(fraction(movie), 0.25)
  assert.equal(sampleTime(movie, true), 45)
  assert.equal(sampleTime(movie, false), 1800)
  assert.equal(sampleTime({ progress: 53.25 }, false), 53.25)
  assert.equal(sampleTime({ progress: 53.25 }, true), 0)
  assert.equal(sampleTime({ progress: 181, duration: 180 }, true), 180)
  for (const item of [null, {}, { duration: 5, progress: -2 }, { duration: 0, progress: 80 }]) {
    assert.equal(fraction(item), 0)
  }
})
