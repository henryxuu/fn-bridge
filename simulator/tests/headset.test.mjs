import test from 'node:test'
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { get } from 'node:http'
import { buildServer } from '../server.mjs'

// 只检查基础画布尺寸。实际视口缩放、弹层位置和播放状态由浏览器验证。
function checkSize(css, selector, width, height) {
  const dimensions = {}
  for (const [, selectors, body] of css.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    if (!selectors.split(',').some(s => s.trim() === selector)) continue
    for (const [, name, value] of body.matchAll(/(?:^|;)\s*(width|height)\s*:\s*([^;]+)/g)) {
      dimensions[name] = value.trim()
    }
  }
  assert.deepEqual(dimensions, { width: width + 'px', height: height + 'px' }, selector)
}

test('头显仿真首页提供固定比例的舞台、应用窗口与房间背景', async t => {
  const server = buildServer()
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  t.after(() => new Promise(resolve => server.close(resolve)))

  async function resource(path, mime) {
    const req = get({ hostname: '127.0.0.1', port: server.address().port, path, agent: false })
    req.setTimeout(4000, () => req.destroy(new Error('仿真资源请求超时 ' + path)))
    const [response] = await once(req, 'response')
    response.setEncoding('utf8')
    let text = ''
    for await (const chunk of response) text += chunk
    assert.equal(response.statusCode, 200, path)
    assert.equal(response.headers['content-type']?.split(';')[0], mime, path)
    assert.ok(text.trim(), path)
    return text
  }

  const html = (await resource('/', 'text/html')).replace(/<!--[\s\S]*?-->/g, '')
  const ids = Array.from(html.matchAll(/\sid\s*=\s*["']([^"']+)["']/gi), match => match[1])
  for (const id of ['projection', 'stage', 'desk', 'window', 'bar', 'page', 'player', 'tools']) {
    assert.equal(ids.filter(value => value === id).length, 1, '应有唯一的 #' + id)
  }
  assert.match(html, /<link\b[^>]*\shref\s*=\s*["']\/?app\.css\b/i)
  assert.match(html, /<script\b[^>]*\ssrc\s*=\s*["']\/?app\.js\b/i)
  await resource('/app.js', 'text/javascript')
  const css = (await resource('/app.css', 'text/css')).replace(/\/\*[\s\S]*?\*\//g, '')
  checkSize(css, '#stage', 1760, 1100)
  checkSize(css, '#window', 1584, 880)
  assert.match(html + css, /art\/room\.svg\b/)
  assert.match(await resource('/art/room.svg', 'image/svg+xml'), /<svg\b/i)
})
