import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { authenticatedClient, login, probe } from '../fntv.mjs';

const address = 'https://nas.example.com:5667/proxy/v/';
const token = 'mock-session-key';
const credentials = { address, username: '测试用户', password: 'test password!' };
const api = '/proxy/v/api/v1/';
const ok = data => Response.json({ code: 0, data });
const client = () => authenticatedClient({ address, token });
const key = url => url.split('/').at(-1);
const hash = (alg, s) => createHash(alg).update(s).digest('hex');

// Every test replaces fetch, including tests expected to fail before a request.
function mockFetch(t, handle) {
  const calls = [];
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    const request = { url: new URL(url), ...options };
    calls.push(request);
    return handle(request);
  });
  return calls;
}

test('探测只请求同源服务配置，不携带账号或下发设备信息', async t => {
  let config = { server_guid: 'private-id', nas_oauth: true, server_name: '私人设备' };
  const calls = mockFetch(t, () => ok(config));
  assert.deepEqual(await probe({ address }), { available: true });
  assert.equal(calls[0].method, 'GET');
  assert.equal(calls[0].url.pathname, api + 'sys/config');
  assert.equal(calls[0].headers.Authorization, undefined);
  assert.equal(calls[0].headers.Cookie, undefined);
  assert.match(calls[0].headers.Authx, /^nonce=/);
  config = 'not-a-server';
  await assert.rejects(probe({ address }), { status: 502 });
  config = {};
  await assert.rejects(probe({ address }), { status: 502 });
});

test('HTTPS 端口与反代前缀保留，v1 登录及搜索签名与 Android 一致', async t => {
  const calls = mockFetch(t, req => req.url.pathname.endsWith('/login') ? ok({ token }) : ok([]));
  const session = await login(credentials);
  await session.list({ query: ' 科幻 & 纪录片 ' });
  const [signIn, search] = calls;
  assert.equal(signIn.url.href, 'https://nas.example.com:5667/proxy/v/api/v1/login');
  assert.equal(signIn.method, 'POST');
  assert.equal(signIn.headers.Cookie, undefined);
  assert.equal(signIn.headers.Authorization, undefined);
  const { nonce, ...fields } = JSON.parse(signIn.body);
  assert.match(nonce, /^\d{6}$/);
  assert.deepEqual(fields, { app_name: 'trimemedia-web', username: credentials.username, password: credentials.password });
  assert.equal(search.url.pathname, api + 'search/list');
  assert.equal(search.method, 'GET');
  assert.equal(search.url.searchParams.get('q'), '科幻 & 纪录片');
  assert.equal(search.headers.Authorization, token);
  assert.equal(search.headers.Cookie, 'Trim-MC-token=' + token + '; authorization=' + token);
  const android = readFileSync(new URL('../../app/src/main/java/com/yingqiao/bridge/data/remote/FntvHttp.kt', import.meta.url), 'utf8');
  const [, apiKey] = android.match(/const val API_KEY = "([^"]+)"/);
  const [, shared] = android.match(/const val API_SECRET = "([^"]+)"/);
  for (const call of calls) {
    assert.equal(call.redirect, 'manual');
    assert.equal(call.headers['x-trim-client'], 'web');
    const signature = new URLSearchParams(call.headers.Authx);
    const body = call.body ?? 'q=科幻 & 纪录片';
    const canonical = [apiKey, call.url.pathname.slice('/proxy'.length), signature.get('nonce'),
      signature.get('timestamp'), hash('md5', body), shared].join('_');
    assert.equal(signature.get('sign'), hash('md5', canonical));
  }
  assert.doesNotMatch(JSON.stringify(session), /password|mock-session-key/);
  session.close();
  await assert.rejects(session.home(), { status: 401 });
  assert.equal(calls.length, 2);
});

test('允许明确授权的内网 HTTP 地址，兼容 v2 登录', async t => {
  const calls = mockFetch(t, req => req.url.pathname.endsWith('/login')
    ? new Response(null, { status: 404 }) : ok({ token }));
  for (const origin of ['http://192.168.10.9:5667', 'http://10.0.0.1', 'http://172.31.0.1:5667']) {
    const session = await login({ ...credentials, address: origin + '/v/', allowHttp: true });
    assert.equal(calls.at(-2).url.href, origin + '/v/api/v1/login');
    assert.equal(calls.at(-1).url.href, origin + '/v/api/v2/user/loginByPassword');
    assert.equal(JSON.parse(calls.at(-1).body).password, hash('sha256', credentials.password));
    session.close();
  }
});

test('未经授权的 HTTP、非内网 HTTP 和不合法的输入不发请求', async t => {
  const calls = mockFetch(t, () => ok({ token }));
  for (const input of [
    { address: 'http://192.168.4.1:5667' }, { address: 'http://10.10.10.1', allowHttp: 'true' },
    { address: 'http://172.32.0.1', allowHttp: true }, { address: 'http://nas.example.com', allowHttp: true },
    { address: 'https://user:pw@nas.example.com/' }, { address: 'https://nas.example.com/?secret=1' },
    { address: 'https://127.0.0.1/' }, { address: 'https://[::1]' }, { address: 'file:///tmp' },
    { username: ' ' }, { password: '' },
  ]) await assert.rejects(login({ ...credentials, ...input }), { status: 400 });
  assert.throws(() => authenticatedClient({ address, token: token + '\r\nX-Test: x' }), { status: 401 });
  await assert.rejects(client().list({ query: ['abc'] }), { status: 400 });
  await assert.rejects(client().list({ page: -2 }), { status: 400 });
  assert.equal(calls.length, 0);
});

test('认证失败、重定向、错误入口、证书异常不能将上游原文或凭证带给浏览器', async t => {
  const secret = 'https://other.invalid/redirect?token=' + token;
  let handle;
  const calls = mockFetch(t, () => handle());
  const check = (status, pattern) => assert.rejects(login(credentials), err =>
    err.status === status && pattern.test(err.message) && !/mock-session-key|other.invalid/.test(err.message));
  handle = () => Response.json({ code: -1, msg: secret });
  await check(401, /账号.*密码/);
  assert.equal(calls.length, 2);
  handle = () => Response.redirect(secret, 307);
  await check(502, /跳转/);
  assert.equal(calls.length, 3);
  handle = () => new Response('<html>' + secret + '</html>');
  await check(502, /反向代理/);
  handle = () => { throw new TypeError(secret, { cause: { code: 'DEPTH_ZERO_SELF_SIGNED_CERT' } }); };
  await check(502, /证书/);
  handle = () => Response.json({ code: -2, msg: secret });
  await assert.rejects(client().list(), { status: 401 });
  assert.ok(calls.every(c => c.redirect === 'manual' && c.url.hostname === 'nas.example.com'));
});

const movie = { guid: 'private-movie', type: 'Movie', title: '电影', release_date: '2024-08-09',
  poster: '/posters/one.jpg?width=180', backdrops: ['/v/api/v1/sys/img/bg/a.png'], runtime: 120, vote_average: '8.5' };
const tv = { guid: 'private-tv', type: 'TV', title: '连续剧' };
const ep = { guid: 'private-ep', type: 'Episode', episode_number: 3, season_number: 2, tv_title: '连续剧', ts: 85, duration: 1200 };
const media = {
  files: [{ guid: 'private-a', path: '/volume/video/电影.mp4', size: '8900000000' },
    { guid: 'private-b', file_name: '云端.strm' }, { guid: 'private-c', can_play: 0 }],
  video_streams: [{ media_guid: 'private-a', width: 3840, height: 2160, codec_name: 'hevc', bits_per_raw_sample: '10' },
    { media_guid: 'private-b', codec_name: 'h264', resolution_type: '1080p' }],
  audio_streams: [{ media_guid: 'private-a', language: '中文', codec_name: 'dts', channels: 6 },
    { media_guid: 'private-b', title: '英语', codec_name: 'aac', channels: 2 }],
  subtitle_streams: [{ media_guid: 'private-a', title: '中文字幕', format: 'ass', is_external: 1 }],
};

function fixture({ url, body }) {
  switch (url.pathname.slice(api.length)) {
    case 'mediadb/list': return ok({ list: [{ guid: 'private-lib-1', title: '电影库' }, { guid: 'private-lib-2', name: '剧集库' }] });
    case 'play/list': return ok([ep]);
    case 'item/list': {
      const { ancestor_guid } = JSON.parse(body);
      if (!ancestor_guid) return ok({ list: [] });
      if (ancestor_guid === 'private-lib-1') return ok({ list: [movie], total: 121 });
      if (ancestor_guid === 'private-lib-2') return ok({ list: [tv] });
      break;
    }
    case 'item/private-tv': return ok(tv);
    case 'season/list/private-tv': return ok([{ guid: 'private-season', season_number: 2 }]);
    case 'episode/list/private-season': return ok({ list: [ep] });
    case 'item/private-ep': return ok(ep);
    case 'stream/list/private-ep': return ok({});
    case 'item/private-movie': return ok({ ...movie, genres: [1], overview: 'https://other.invalid' });
    case 'person/list/private-movie': return ok({ list: [{ name: '演员', profile_path: '/people/portrait.jpg' }] });
    case 'tag/genres': return ok([{ id: 1, value: '纪录片' }]);
    case 'stream/list/private-movie': return ok(media);
    case 'search/list': return ok([movie]);
  }
  return new Response(null, { status: 404 });
}

test('多库首页兼容需指定媒体库的版本，支持分页、季集、影片详情及分片源元数据', async t => {
  const calls = mockFetch(t, fixture);
  const session = client();
  const home = await session.home();
  assert.deepEqual(home.libraries.map(l => l.name), ['电影库', '剧集库']);
  assert.equal(home.recent[0].progress, 85);
  assert.deepEqual(home.items.map(i => i.kind), ['movie', 'tv']);
  const library = home.libraries[0].id;
  const list = await session.list({ library, page: 2 });
  assert.equal(JSON.parse(calls.at(-1).body).ancestor_guid, 'private-lib-1');
  assert.equal(JSON.parse(calls.at(-1).body).page, 2);
  assert.equal(list.hasMore, true);
  assert.equal(list.items[0].id, home.items[0].id);
  assert.equal((await session.list({ library, page: 3 })).hasMore, false);
  const details = await session.detail(list.items[0].id);
  assert.equal(details.duration, 7200);
  assert.equal(details.year, '2024');
  assert.equal(details.rating, 8.5);
  assert.deepEqual(details.cast, ['演员']);
  assert.match(details.profiles[0], /^\/api\/image\/[\w-]{24}$/);
  assert.deepEqual(details.genres, ['纪录片']);
  const [first, second, third] = details.sources;
  assert.equal(first.file, '电影.mp4');
  assert.equal(first.size, 8900000000);
  assert.equal(first.bits, 10);
  assert.equal(first.resolution, '3840×2160');
  assert.equal(first.codec, 'HEVC');
  assert.deepEqual(first.audio, [{ title: '中文', codec: 'DTS', channels: 6 }]);
  assert.deepEqual(first.subs, [{ title: '中文字幕', format: 'ass', external: true }]);
  assert.match(first.url, /^\/api\/stream\/[\w-]{24}$/);
  assert.equal(second.audio[0].codec, 'AAC');
  assert.equal(second.url, undefined);
  assert.equal(third.url, undefined);
  const show = await session.detail(home.items[1].id);
  assert.equal(show.seasons[0].title, '第 2 季');
  const episodes = await session.episodes(show.seasons[0].id);
  assert.equal(episodes[0].title, '第 3 集');
  assert.equal(episodes[0].id, home.recent[0].id);
  assert.deepEqual((await session.detail(episodes[0].id)).sources, []);
  assert.doesNotMatch(JSON.stringify([home, list, details, show, episodes]), /private-|https?:|volume|mock-session-key/);
  const count = calls.length;
  await assert.rejects(session.detail('private-movie'), { status: 404 });
  await assert.rejects(client().detail(details.id), { status: 404 });
  await assert.rejects(session.episodes(details.id), { status: 404 });
  await assert.rejects(session.stream(first.id), { status: 404 });
  await assert.rejects(session.list({ library: '../item' }), { status: 404 });
  assert.equal(calls.length, count);
});

test('首页通过当前会话的影片标识加载详情横图，拒绝其他类型的标识', async t => {
  const calls = mockFetch(t, req => req.url.pathname.endsWith('/bg/a.png')
    ? new Response('wide', { headers: { 'Content-Type': 'image/png' } })
    : fixture(req));
  const session = client();
  const home = await session.home();
  const result = await session.backdrop(home.items[0].id);
  assert.equal(await result.text(), 'wide');
  assert.equal(calls.at(-1).url.pathname, api + 'sys/img/bg/a.png');
  const count = calls.length;
  await assert.rejects(session.backdrop(home.libraries[0].id), { status: 404 });
  assert.equal(calls.length, count);
});

test('海报和原画代理只返回媒体及必要响应头，支持单段 Range', async t => {
  let binary;
  const calls = mockFetch(t, req => binary ? binary() : fixture(req));
  const session = client();
  const result = await session.list({ query: '电影' });
  const film = await session.detail(result.items[0].id);
  assert.match(film.poster, /^\/api\/image\/[\w-]{24}$/);
  const image = key(film.poster), stream = key(film.sources[0].url);
  const secretHeaders = { 'Set-Cookie': 'value=' + token, Location: 'https://other.invalid' };
  binary = () => new Response('image', { headers: { 'Content-Type': 'image/jpeg', ...secretHeaders } });
  const poster = await session.image(image);
  assert.equal(await poster.text(), 'image');
  assert.equal(calls.at(-1).url.pathname, api + 'sys/img/posters/one.jpg');
  assert.equal(calls.at(-1).url.search, '?width=180');
  assert.equal(calls.at(-1).headers.Authorization, token);
  assert.equal(poster.headers.has('set-cookie'), false);
  assert.equal(poster.headers.has('location'), false);
  binary = () => new Response('video', { status: 206, headers: {
    'Content-Type': 'video/mp4', 'Content-Range': 'bytes 10-14/80', 'Content-Length': '5', ...secretHeaders,
  } });
  const res = await session.stream(stream, 'bytes=10-14');
  assert.equal(res.status, 206);
  assert.equal(res.headers.get('content-range'), 'bytes 10-14/80');
  assert.equal(res.headers.get('accept-ranges'), 'bytes');
  assert.equal(res.headers.has('set-cookie'), false);
  assert.equal(res.headers.has('location'), false);
  assert.equal(await res.text(), 'video');
  assert.equal(calls.at(-1).url.pathname, api + 'media/range/private-a');
  assert.equal(calls.at(-1).headers.Range, 'bytes=10-14');
  assert.equal(calls.at(-1).headers.Authorization, token);
  const count = calls.length;
  await assert.rejects(session.stream(stream, 'bytes=4-8,10-15'), { status: 416 });
  await assert.rejects(session.stream(stream, 'bytes=1-\r\nHost:x'), { status: 416 });
  await assert.rejects(session.stream(stream, 'bytes=25-14'), { status: 416 });
  await assert.rejects(session.stream(stream, 'bytes=-0'), { status: 416 });
  assert.equal(calls.length, count);
  binary = () => Response.redirect('https://other.invalid', 302);
  await assert.rejects(session.stream(stream), { status: 502 });
  binary = () => ok({ token });
  await assert.rejects(session.stream(stream), { status: 502 });
  binary = () => new Response('<svg/>', { headers: { 'Content-Type': 'image/svg+xml' } });
  await assert.rejects(session.image(image), { status: 502 });
  assert.ok(calls.every(c => c.redirect === 'manual' && c.url.hostname === 'nas.example.com'));
});

test('外域图片、越界路径、异常标识不生成可用的请求入口', async t => {
  const paths = ['https://other.invalid/img', '//other.invalid/img', '/v/api/v1/user/logout', '../logout', '/%2e%2e/logout'];
  const calls = mockFetch(t, () => ok([...paths.map((poster, i) => ({ guid: 'id-' + i, poster })),
    { guid: '../logout', title: 'bad' }]));
  const items = (await client().list({ query: '电影' })).items;
  assert.equal(items.length, paths.length);
  assert.ok(items.every(it => !it.poster));
  assert.equal(calls.length, 1);
});

test('保留已有账号的播放限制，详情无可用片源时界面仍可读取片名', async t => {
  const calls = mockFetch(t, req => req.url.pathname.endsWith('/item/private-movie')
    ? ok({ ...movie, can_play: 0 }) : fixture(req));
  const session = client();
  const { items } = await session.list({ query: '电影' });
  const info = await session.detail(items[0].id);
  assert.equal(info.title, '电影');
  assert.ok(info.sources.length > 0 && info.sources.every(source => !source.url));
  assert.equal(calls.some(c => c.url.pathname.includes('/media/range/')), false);
});
