import test from 'node:test'
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { request } from 'node:http'
import { buildServer } from '../server.mjs'

const mediaKey = 'M'.repeat(24)
const streamPath = '/api/stream/' + mediaKey
const imagePath = '/api/image/' + mediaKey
const backdropPath = '/api/backdrop/' + mediaKey

function mockClient(name) {
  const calls = []
  return {
    calls,
    closed: false,
    close() { this.closed = true },
    async home() { return { libraries: [{ id: 'library', name }], items: [], recent: [] } },
    async list(input) { calls.push(input); return { items: [], hasMore: false } },
    async detail(id) { return { id, title: name } },
    async episodes(id) { return [{ id, title: name }] },
    async backdrop(key) {
      calls.push({ backdrop: key })
      return new Response('still', { headers: { 'Content-Type': 'image/webp' } })
    },
    async image(key) {
      calls.push({ key })
      return new Response('art', { headers: { 'Content-Type': 'image/jpeg' } })
    },
    async stream(key, range) {
      calls.push({ key, range })
      return new Response('xyz', {
        status: 206, headers: {
          'Content-Type': 'video/mp4', 'Content-Length': '3', 'Content-Range': 'bytes 2-4/8',
          'Accept-Ranges': 'bytes', 'Set-Cookie': 'upstream=discard', Location: '/discard',
          'X-Internal': 'discard',
        },
      })
    },
  }
}

async function serve(t, options = {}) {
  const clients = []
  const server = buildServer({
    async check() { return { available: true } },
    async signIn({ username }) {
      const client = mockClient(username)
      clients.push(client)
      return client
    },
    ...options,
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  t.after(() => new Promise(resolve => server.close(resolve)))
  const port = server.address().port
  const origin = 'http://127.0.0.1:' + port

  // Always connect directly to this test's loopback port, including when checking a bad Host.
  function send(path, { method = 'GET', body, cookie, headers = {} } = {}) {
    return new Promise((resolve, reject) => {
      const req = request({
        hostname: '127.0.0.1', port, method, path, agent: false,
        headers: { ...(cookie && { cookie }), ...headers },
      }, res => {
        const chunks = []
        res.on('data', c => chunks.push(c))
        res.on('error', reject)
        res.on('end', () => {
          const bytes = Buffer.concat(chunks)
          resolve({ status: res.statusCode, headers: res.headers, bytes, json: () => JSON.parse(bytes.toString()) })
        })
      })
      req.on('error', reject)
      req.setTimeout(4000, () => req.destroy(new Error('本机仿真服务请求超时')))
      req.end(body)
    })
  }
  const api = (path, cookie) => send('/api/' + path, { cookie, headers: { 'X-FN-Bridge': 'simulator' } })
  const post = (path, data, cookie, headers) => send('/api/' + path, {
    method: 'POST', cookie, body: JSON.stringify(data),
    headers: { Origin: origin, 'X-FN-Bridge': 'simulator', 'Content-Type': 'application/json', ...headers },
  })
  async function connect(username, previous) {
    const response = await post('login', { username }, previous)
    assert.equal(response.status, 200)
    return { cookie: sessionCookie(response), scope: response.json().scope }
  }
  return { clients, send, api, post, connect }
}

function sessionCookie(response) {
  const value = response.headers['set-cookie']?.[0] ?? ''
  assert.ok(/^fnb_sid=[\w-]{43};/.test(value))
  assert.ok(value.includes('HttpOnly') && value.includes('SameSite=Strict') && value.includes('Path=/api'))
  return value.split(';')[0]
}

test('会话隔离、重新登录换号和退出仅影响本浏览器', async t => {
  const { clients, api, post, connect } = await serve(t)
  assert.equal((await api('state')).json().connected, false)
  assert.equal((await api('home')).status, 401)
  const a = await connect('甲')
  const b = await connect('乙')
  assert.ok(a.cookie !== b.cookie && a.scope && a.scope !== b.scope)
  assert.equal((await api('state', a.cookie)).json().scope, a.scope)
  assert.equal((await api('home', a.cookie)).json().libraries[0].name, '甲')
  assert.equal((await api('home', b.cookie)).json().libraries[0].name, '乙')
  await api('list?library=library&q=A%20%26%20B&page=2', a.cookie)
  assert.deepEqual(clients[0].calls, [{ library: 'library', query: 'A & B', page: 2 }])
  assert.deepEqual(clients[1].calls, [])
  assert.deepEqual((await api('detail?id=movie', a.cookie)).json(), { id: 'movie', title: '甲' })
  assert.deepEqual((await api('episodes?id=season', b.cookie)).json(), [{ id: 'season', title: '乙' }])
  const c = await connect('丙', a.cookie)
  assert.ok(c.cookie !== a.cookie && c.scope !== a.scope)
  assert.equal(clients[0].closed, true)
  assert.equal((await api('home', a.cookie)).status, 401)
  const logout = await post('logout', {}, c.cookie)
  assert.equal(logout.json().connected, false)
  assert.ok(logout.headers['set-cookie'][0].includes('Max-Age=0'))
  assert.equal(clients[2].closed, true)
  assert.equal((await api('home', c.cookie)).status, 401)
  assert.equal((await api('home', b.cookie)).status, 200)
  assert.equal(clients[1].closed, false)
})

test('Host、来源、自定义请求头及 JSON 格式在登录前校验', async t => {
  const { clients, send, post } = await serve(t)
  assert.equal((await send('/logo.svg', { headers: { Host: 'invalid.example' } })).status, 403)
  assert.equal((await send('//invalid.example/api/state')).status, 403)
  assert.equal((await send('/api/state')).status, 403)
  for (const headers of [
    { Host: 'invalid.example' }, { Origin: 'https://invalid.example' }, { Origin: 'null' },
    { 'Sec-Fetch-Site': 'cross-site' }, { 'Sec-Fetch-Site': 'same-site' }, { 'X-FN-Bridge': 'other' },
  ]) assert.equal((await post('login', {}, null, headers)).status, 403)
  const noOrigin = await send('/api/login', {
    method: 'POST', body: '{}', headers: { 'X-FN-Bridge': 'simulator', 'Content-Type': 'application/json' },
  })
  assert.equal(noOrigin.status, 403)
  assert.equal((await post('login', {}, null, { 'Content-Type': 'text/plain' })).status, 415)
  assert.equal((await post('login', [])).status, 400)
  assert.equal((await post('login', { data: 'x'.repeat(13000) })).status, 413)
  assert.equal(clients.length, 0)
  assert.deepEqual((await post('probe', {})).json(), { available: true })
})

test('配对码只可消费一次，配对中不公开凭据，配对后退出释放客户端', async t => {
  const paired = mockClient('配对')
  let code
  const { api, post } = await serve(t, { paired, onPairCode: value => { code = value } })
  assert.ok(/^\d{8}$/.test(code))
  const state = await api('state')
  assert.equal(state.json().canPair, true)
  assert.ok(!state.bytes.includes(code))
  assert.equal((await post('pair', { code: 'invalid' })).status, 403)
  const success = await post('pair', { code })
  assert.equal(success.status, 200)
  const cookie = sessionCookie(success)
  assert.equal((await api('state')).json().canPair, false)
  assert.equal((await post('pair', { code })).status, 403)
  assert.equal((await api('home', cookie)).json().libraries[0].name, '配对')
  assert.equal(paired.closed, false)
  await post('logout', {}, cookie)
  assert.equal(paired.closed, true)
})

test('连续错误配对达到限制即释放预登录会话', async t => {
  const paired = mockClient('配对')
  let code
  const { api, post } = await serve(t, { paired, onPairCode: value => { code = value } })
  for (let i = 0; i < 4; i++) assert.equal((await post('pair', { code: 'invalid' })).status, 403)
  assert.equal(paired.closed, true)
  assert.equal((await api('state')).json().canPair, false)
  assert.equal((await post('pair', { code })).status, 403)
})

test('静态资源仅限白名单，源代码、目录和其他文件不可访问', async t => {
  const { send } = await serve(t)
  for (const [path, mime] of [
    ['/logo.svg', 'image/svg+xml'], ['/art/echo.svg', 'image/svg+xml'],
    ['/player.js', 'text/javascript'], ['/player.css', 'text/css'], ['/media/halo.jpg', 'image/jpeg'],
  ]) {
    const response = await send(path)
    assert.equal(response.status, 200)
    assert.equal(response.headers['content-type'].split(';')[0], mime)
    assert.equal(response.headers['cross-origin-resource-policy'], 'same-origin')
    assert.equal(response.headers['x-content-type-options'], 'nosniff')
    assert.match(response.headers['content-security-policy'], /frame-ancestors 'none'/)
  }
  for (const path of ['/server.mjs', '/fntv.mjs', '/.git/config', '/art/', '/%2e%2e/server.mjs',
    '/art/%2e%2e%2ffntv.mjs', '/tests/server.test.mjs', '/README.md', '/media/halo.zh.srt']) {
    assert.equal((await send(path)).status, 404)
  }
  assert.equal((await send('/player.js', { method: 'POST' })).status, 405)
  const subtitles = await send('/media/halo.vtt')
  assert.match(subtitles.headers['content-type'], /^text\/vtt/)
  assert.match(subtitles.bytes.toString(), /^WEBVTT\n\n[\s\S]*\d\d:\d\d:\d\d\.\d{3} -->/)
})

test('演示影片支持 HEAD、分段、尾段及超出文件范围的反馈', async t => {
  const { send } = await serve(t)
  const head = await send('/media/halo.mp4', { method: 'HEAD' })
  assert.equal(head.status, 200)
  assert.equal(head.bytes.length, 0)
  const size = Number(head.headers['content-length'])
  assert.ok(size > 32)
  const part = range => send('/media/halo.mp4', { headers: { Range: range } })
  const first = await part('bytes=0-15')
  assert.equal(first.status, 206)
  assert.equal(first.headers['content-range'], 'bytes 0-15/' + size)
  assert.equal(first.headers['accept-ranges'], 'bytes')
  assert.equal(first.bytes.length, 16)
  const tail = await part('bytes=-8')
  assert.equal(tail.status, 206)
  assert.deepEqual(tail.bytes, (await part('bytes=' + (size - 8) + '-')).bytes)
  const outside = await part('bytes=' + size + '-')
  assert.equal(outside.status, 416)
  assert.equal(outside.headers['content-range'], 'bytes */' + size)
  assert.equal((await part('bytes=1-2,7-8')).status, 416)
})

test('已授权媒体 GET 和 HEAD 转发 Range，只下发允许的响应头，退出后拒绝访问', async t => {
  const { send, connect, post, clients } = await serve(t)
  assert.equal((await send(streamPath)).status, 401)
  assert.equal((await send(imagePath)).status, 401)
  assert.equal((await send(backdropPath)).status, 401)
  const { cookie } = await connect('甲')
  const headers = { Range: 'bytes=2-4' }
  assert.equal((await send(streamPath, { cookie, headers: { Origin: 'https://invalid.example' } })).status, 403)
  assert.equal((await send(imagePath, { cookie, headers: { 'Sec-Fetch-Site': 'cross-site' } })).status, 403)
  assert.equal(clients[0].calls.length, 0)
  const stream = await send(streamPath, { cookie, headers })
  assert.equal(stream.status, 206)
  assert.equal(stream.bytes.toString(), 'xyz')
  assert.equal(stream.headers['content-range'], 'bytes 2-4/8')
  assert.equal(stream.headers['content-length'], '3')
  assert.equal(stream.headers['accept-ranges'], 'bytes')
  assert.equal(stream.headers['content-type'], 'video/mp4')
  assert.match(stream.headers['cache-control'], /no-store/)
  for (const header of ['set-cookie', 'location', 'x-internal']) assert.equal(stream.headers[header], undefined)
  const head = await send(streamPath, { cookie, headers, method: 'HEAD' })
  assert.equal(head.status, 206)
  assert.equal(head.headers['content-length'], '3')
  assert.equal(head.bytes.length, 0)
  const image = await send(imagePath, { cookie })
  assert.equal(image.bytes.toString(), 'art')
  const still = await send(backdropPath, { cookie })
  assert.equal(still.bytes.toString(), 'still')
  assert.deepEqual(clients[0].calls, [
    { key: mediaKey, range: 'bytes=2-4' }, { key: mediaKey, range: 'bytes=2-4' }, { key: mediaKey },
    { backdrop: mediaKey },
  ])
  await post('logout', {}, cookie)
  assert.equal((await send(streamPath, { cookie, headers })).status, 401)
  assert.equal((await send(imagePath, { cookie })).status, 401)
})
