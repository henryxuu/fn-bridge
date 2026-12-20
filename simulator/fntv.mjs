// Only imported by the local Node server. The browser receives opaque, session-scoped IDs.
import { createHash, randomBytes, randomInt } from 'node:crypto';
import { isIPv4 } from 'node:net';

const API = '/v/api/v1/';
const IMAGE = API + 'sys/img/';
const PAGE_SIZE = 60;
const MAX_JSON = 6 * 1024 * 1024;
const MAX_IMAGE = 12 * 1024 * 1024;
const USER_AGENT = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36';
const fail = (status, message) => Object.assign(new Error(message), { status });
const nonce = () => String(randomInt(100000, 1000000));
const digest = (algorithm, data) => createHash(algorithm).update(data).digest('hex');
const validGuid = id => typeof id === 'string' && /^[\w-]{1,192}$/.test(id);
const rows = value => (Array.isArray(value) ? value : Array.isArray(value?.list) ? value.list : [])
  .filter(item => item && typeof item === 'object' && !Array.isArray(item));
const number = x => (typeof x === 'number' || typeof x === 'string') && Number.isSafeInteger(+x) && +x > 0 ? +x : 0;
const forbidden = x => x === false || x === 0 || x === '0' || x === 'false';

// Same FntvHttp.AuthxSigner protocol as the Android client. Sign the API path without
// the reverse-proxy mount point. Query values in the digest are sorted and unescaped.
function authx(path, query, body) {
  const key = 'NDzZTVxnRKP8Z0jXg1VAMonaG8akvh';
  const secret = '16CCEB3D-AB42-077D-36A1-F355324E4237';
  const n = nonce(), time = Date.now();
  const values = Object.keys(query).sort().map(k => k + '=' + query[k]).join('&');
  const sign = digest('md5', [key, path, n, time, digest('md5', body ?? values), secret].join('_'));
  return 'nonce=' + n + '&timestamp=' + time + '&sign=' + sign;
}

function baseAddress(address, allowHttp, relay) {
  const bad = () => fail(400, '请填写飞牛影视直连地址，例如 https://nas.example.com:5667/v/');
  if (typeof address !== 'string' || address.length > 2048) throw bad();
  const raw = address.trim();
  if (!/^https?:\/\//i.test(raw) || /[\s\\?#@]/.test(raw)) throw bad();
  let url;
  try { url = new URL(raw); } catch { throw bad(); }
  const host = url.hostname.replace(/\.$/, '');
  if (!host || url.username || url.password || /(?:^|\.)localhost$|^(?:127|0)\.|^169\.254\.|^\[(?:::|::1|::ffff:[^\]]+|fe[89ab].*)\]$/.test(host)) throw bad();
  if (!relay && /(?:^|\.)(?:5ddd\.com|fnos\.net)$/.test(host)) {
    throw fail(400, '直连登录请使用自己的 NAS 地址或 HTTPS 反向代理域名。');
  }
  if (url.protocol !== 'https:') {
    const lan = (isIPv4(host) && /^(?:10|172\.(?:1[6-9]|2\d|3[01])|192\.168)\./.test(host))
      || /^\[f[cd][a-f\d]{2}:/.test(host);
    if (url.protocol !== 'http:' || !lan || relay || allowHttp !== true) {
      throw fail(400, '请使用 HTTPS。仅在明确允许后，才可用 HTTP 连接可信的内网 IP 地址。');
    }
  }
  const prefix = url.pathname.replace(/\/+$/, '').replace(/\/v$/, '');
  if (/\/\/|\/v\/api(?:\/|$)|%(?:2f|5c|00)/i.test(prefix)) throw bad();
  return url.origin + prefix;
}

function cancel(response) {
  response.body?.cancel().catch(() => {});
}

async function readLimited(response, max) {
  const large = () => fail(502, '服务器响应过大，请换用较小的片库或图片。');
  if (Number(response.headers.get('content-length')) > max) {
    cancel(response);
    throw large();
  }
  let size = 0;
  const chunks = [];
  if (response.body) for await (const chunk of response.body) {
    if ((size += chunk.byteLength) > max) throw large();
    chunks.push(chunk);
  }
  return Buffer.concat(chunks, size);
}

function connectionError(error) {
  if (error?.name === 'TimeoutError') return fail(504, '连接飞牛影视超时，请检查网络及端口。');
  if (/CERT|TLS|SSL|SELF_SIGNED/.test(error?.cause?.code ?? '')) {
    return fail(502, 'HTTPS 证书校验失败，请检查证书、域名和反向代理配置。');
  }
  return fail(502, '无法连接飞牛影视，请检查地址、端口和网络。');
}

function checkStatus(response) {
  if (response.ok) return;
  cancel(response);
  const status = response.status;
  if (status >= 300 && status < 400) throw fail(502, '服务器要求跳转，请直接填写最终的飞牛影视 HTTPS 地址。');
  if (status === 401) throw fail(401, '飞牛影视登录已失效，请重新登录。');
  if (status === 403) throw fail(403, '无权读取此资源，请检查账号权限。');
  if (status === 404) throw fail(404, '未找到资源，请核对飞牛影视地址或刷新片库。');
  if (status === 416) throw fail(416, '该片源不支持请求的播放范围。');
  if (status === 429) throw fail(429, '服务器请求过于频繁，请稍后再试。');
  throw fail(502, '飞牛影视暂时无法处理请求，请稍后重试。');
}

function transport(base, session, relay, accessCookie = '') {
  const lifetime = new AbortController();
  if (typeof accessCookie !== 'string' || accessCookie.length > 8192 || /[^\x20-\x7E]/.test(accessCookie)) {
    throw fail(400, '访问凭据格式不正确。');
  }
  async function request(path, { body, query = {}, range, accept = 'application/json', stream = false, timeoutMs = 15_000 } = {}) {
    if (lifetime.signal.aborted) throw fail(401, '登录已结束，请重新登录。');
    const url = new URL(base + path);
    const encoded = new URLSearchParams(query);
    if (encoded.size) url.search = encoded.toString();
    const headers = { 'User-Agent': USER_AGENT, Accept: accept, 'Accept-Encoding': 'identity' };
    if (!stream) headers.Authx = authx(path, query, body);
    if (accept === 'application/json') {
      headers['Content-Type'] = 'application/json';
      headers['x-trim-client'] = 'web';
      headers['x-trim-client-version'] = '616';
    }
    if (range) headers.Range = range;
    if (session.token) {
      headers.Authorization = session.token;
      const cookies = ['Trim-MC-token=' + session.token, 'authorization=' + session.token];
      if (accessCookie) cookies.push(accessCookie);
      if (relay && !/(?:^|;\s*)mode=relay(?:;|$)/i.test(accessCookie)) cookies.push('mode=relay');
      headers.Cookie = cookies.join('; ');
    }
    // Limit time to response headers for a movie, not the duration of the movie.
    const timeout = stream ? new AbortController() : null;
    const timer = timeout && setTimeout(() => timeout.abort(new DOMException('', 'TimeoutError')), timeoutMs);
    const signal = AbortSignal.any([lifetime.signal, timeout?.signal ?? AbortSignal.timeout(timeoutMs)]);
    try {
      return await fetch(url, { headers, method: body ? 'POST' : 'GET', body, redirect: 'manual', signal });
    } catch (error) {
      throw connectionError(error);
    } finally {
      clearTimeout(timer);
    }
  }

  async function api(path, input, query, signingIn = false, timeoutMs) {
    const body = input && JSON.stringify({ ...input, nonce: nonce() });
    const response = await request(path, { body, query, timeoutMs });
    if (signingIn && [400, 401, 403, 404, 405].includes(response.status)) {
      cancel(response);
      return null;
    }
    checkStatus(response);
    let envelope;
    try {
      envelope = JSON.parse((await readLimited(response, MAX_JSON)).toString('utf8'));
    } catch (error) {
      if (error.status) throw error;
      if (!(error instanceof SyntaxError)) throw connectionError(error);
      throw fail(502, '服务器未返回飞牛影视数据，请检查 /v/ 入口和反向代理配置。');
    }
    if (!envelope || typeof envelope !== 'object' || Array.isArray(envelope)) {
      throw fail(502, '飞牛影视响应格式不正确。');
    }
    const code = Number(envelope.code ?? 0);
    if (code === 0) return envelope.data;
    if (signingIn) return null;
    if (code === -2 || code === 401) throw fail(401, '飞牛影视登录已失效，请重新登录。');
    throw fail(502, '飞牛影视接口未返回数据，请确认账号有权读取该片库。');
  }
  return { api, request, close() { lifetime.abort(); session.token = ''; accessCookie = ''; } };
}

export async function login({ address, username, password, allowHttp } = {}) {
  const base = baseAddress(address, allowHttp, false);
  if (typeof username !== 'string' || !username.trim() || username.length > 256 ||
      typeof password !== 'string' || !password || password.length > 4096) {
    throw fail(400, '请填写飞牛影视账号和密码。');
  }
  const { api } = transport(base, {}, false);
  const user = { app_name: 'trimemedia-web', username: username.trim() };
  let result = await api(API + 'login', { ...user, password }, undefined, true);
  if (!result?.token) {
    result = await api('/v/api/v2/user/loginByPassword', { ...user, password: digest('sha256', password) }, undefined, true);
  }
  if (!result?.token) throw fail(401, '影视账号未通过验证，请核对影视账号、密码和直连地址。');
  return authenticatedClient({ address, token: result.token, allowHttp });
}

// A value stored in one account's index has no meaning in another account's session.
function index() {
  const values = new Map(), keys = new Map();
  return {
    save(kind, value) {
      const name = kind + ':' + value;
      if (keys.has(name)) return keys.get(name);
      if (values.size >= 20_000) {
        const oldest = values.keys().next().value;
        keys.delete(values.get(oldest).name);
        values.delete(oldest);
      }
      const id = randomBytes(18).toString('base64url');
      values.set(id, { name, kind, value });
      keys.set(name, id);
      return id;
    },
    get(kind, id) {
      const entry = values.get(id);
      if (!entry || entry.kind !== kind) throw fail(404, '该项目已失效，请刷新片库。');
      return entry.value;
    },
    clear() { values.clear(); keys.clear(); },
  };
}

function imagePath(base, value) {
  if (typeof value !== 'string' || !value || value.length > 2048 || /[\\#\x00-\x1f]|^\/\//.test(value)) return;
  const root = new URL(base + IMAGE);
  let url;
  try {
    if (/^[a-z][\w+.-]*:/i.test(value)) url = new URL(value);
    else if (value.startsWith(root.pathname)) url = new URL(value, root.origin);
    else if (value.startsWith('/v/api/')) url = new URL(base + value);
    else url = new URL(root.href + value.replace(/^\//, ''));
  } catch { return; }
  if (url.origin !== root.origin || url.username || url.password ||
      !url.pathname.startsWith(root.pathname) || /%(?:2f|5c|25|00)/i.test(url.pathname)) return;
  return IMAGE + url.pathname.slice(root.pathname.length) + url.search;
}

async function poster(http, path) {
  const [file, query] = path.split('?');
  const response = await http.request(file, {
    accept: 'image/avif,image/webp,image/*', query: Object.fromEntries(new URLSearchParams(query)),
  });
  checkStatus(response);
  const type = response.headers.get('content-type')?.split(';')[0].trim().toLowerCase();
  if (!/^image\/(?:jpeg|png|webp|avif|gif|bmp)$/.test(type)) {
    cancel(response);
    throw fail(502, '海报图片格式不可用。');
  }
  let image;
  try { image = await readLimited(response, MAX_IMAGE); }
  catch (error) { throw error.status ? error : connectionError(error); }
  return new Response(image, { headers: {
    'Content-Type': type, 'Content-Length': String(image.length),
    'Cache-Control': 'private, no-store', 'X-Content-Type-Options': 'nosniff',
  } });
}

async function movie(http, guid, range) {
  if (range != null) {
    const match = typeof range === 'string' && /^bytes=(\d{0,16})-(\d{0,16})$/.exec(range);
    if (!match || (!match[1] && !Number(match[2])) ||
        (match[1] && match[2] && BigInt(match[1]) > BigInt(match[2]))) {
      throw fail(416, '请指定单个有效的播放范围。');
    }
  }
  const response = await http.request(API + 'media/range/' + guid, { range, stream: true, accept: '*/*' });
  checkStatus(response);
  const type = response.headers.get('content-type')?.split(';')[0].trim().toLowerCase() || 'application/octet-stream';
  const partial = response.headers.get('content-range');
  if (![200, 206].includes(response.status) ||
      !/^(?:video\/[\w.+-]+|application\/(?:octet-stream|mp4))$/.test(type) ||
      (response.status === 206 && !/^bytes \d+-\d+\/(?:\d+|\*)$/.test(partial))) {
    cancel(response);
    throw fail(502, '未取得可用的原片。浏览器预览不支持此片源或需要服务端转码。');
  }
  const headers = { 'Content-Type': type, 'Cache-Control': 'private, no-store', 'X-Content-Type-Options': 'nosniff' };
  if (response.status === 206) headers['Content-Range'] = partial;
  if (response.status === 206 || response.headers.get('accept-ranges') === 'bytes') headers['Accept-Ranges'] = 'bytes';
  const length = response.headers.get('content-length');
  if (/^\d+$/.test(length) && !response.headers.has('content-encoding')) headers['Content-Length'] = length;
  return new Response(response.body, { status: response.status, headers });
}

export function authenticatedClient({ address, token, accessCookie = '', isFnConnect = false, allowHttp } = {}) {
  const base = baseAddress(address, allowHttp, isFnConnect);
  if (typeof token !== 'string' || !token.trim() || token.length > 8192 || /[^\x20-\x7e]|;/.test(token)) {
    throw fail(401, '影视登录凭据无效，请重新登录。');
  }
  const session = { token };
  const http = transport(base, session, isFnConnect, accessCookie);
  const keys = index();
  const api = (path, body, query, timeoutMs) => http.api(API + path, body, query, false, timeoutMs);
  let genres;

  function text(value, max = 240) {
    if (typeof value !== 'string' || /(?:https?|file|smb|rtsp):|^\s*\/\/|[?&](?:token|auth)=/i.test(value)) return '';
    if (session.token.length >= 8 && value.includes(session.token)) return '';
    return value.trim().slice(0, max);
  }

  function artwork(value) {
    const path = imagePath(base, Array.isArray(value) ? value[0] : value);
    return path ? '/api/image/' + keys.save('image', path) : undefined;
  }

  function item(row, fallback = '') {
    const guid = row?.guid || row?.item_guid || fallback;
    if (!validGuid(guid)) return;
    const type = text(row.type).toLowerCase();
    if (['directory', 'folder', 'mediadb', 'season'].includes(type)) return;
    const kind = type === 'tv' ? 'tv' : type === 'episode' || number(row.episode_number) ? 'episode' : 'movie';
    const ep = number(row.episode_number);
    const title = text(row.title) || text(row.name) || (ep ? '第 ' + ep + ' 集' : '未命名影片');
    return {
      id: keys.save('item', guid), title, kind,
      year: text(row.release_date || row.air_date).match(/^\d{4}/)?.[0],
      rating: Number(row.vote_average) > 0 && Number(row.vote_average) <= 10 ? Number(row.vote_average) : undefined,
      duration: number(row.duration) || number(row.runtime) * 60,
      progress: number(row.watched_ts) || number(row.ts),
      overview: text(row.overview, 4000),
      poster: artwork(row.poster || row.posters || row.still_path),
      backdrop: artwork(row.still_path || row.backdrops),
      ...(kind === 'episode' && { episode: ep, season: number(row.season_number), tvTitle: text(row.tv_title) }),
    };
  }

  const items = data => rows(data).map(row => item(row)).filter(Boolean);

  function sources(data, canPlay) {
    const files = rows(data?.files), tracks = rows(data?.video_streams);
    const ids = new Set([...tracks.map(t => t.media_guid), ...files.map(f => f.guid)].filter(validGuid));
    return Array.from(ids, (guid, i) => {
      const file = files.find(f => f.guid === guid) || {};
      const track = tracks.find(t => t.media_guid === guid) || (tracks.length === 1 && ids.size === 1 ? tracks[0] : {});
      const same = t => t.media_guid === guid || (!t.media_guid && ids.size === 1);
      const name = text(file.file_name || file.fileName || file.path || track.title, 4096).split(/[\\/]/).pop();
      const codec = text(track.codec_name).toUpperCase();
      const resolution = text(track.resolution_type) || (number(track.width) && number(track.height) ?
        number(track.width) + '×' + number(track.height) : '');
      const id = keys.save('source', guid);
      const playable = !forbidden(canPlay) && !forbidden(file.can_play) && !forbidden(track.can_play) &&
        !/\.(strm|url|m3u8|iso|mpls)$/i.test(name);
      return {
        id, label: [resolution, codec].filter(Boolean).join(' · ') || '片源 ' + (i + 1),
        file: name, size: number(file.size), resolution, codec,
        width: number(track.width), height: number(track.height),
        bits: number(track.bit_depth) || number(track.bits_per_raw_sample),
        audio: rows(data.audio_streams).filter(same).map((audio, j) => ({
          title: text(audio.title || audio.language) || '音轨 ' + (j + 1),
          codec: text(audio.codec_name).toUpperCase(), channels: number(audio.channels),
        })),
        subs: rows(data.subtitle_streams).filter(same).map((sub, j) => ({
          title: text(sub.title || sub.language) || '字幕 ' + (j + 1),
          format: text(sub.format), external: [1, '1', true, 'true'].includes(sub.is_external),
        })),
        url: playable ? '/api/stream/' + keys.save('stream', guid) : undefined,
      };
    });
  }

  function browse(guid, page, limit = PAGE_SIZE) {
    return api('item/list', {
      ancestor_guid: guid, tags: { type: ['Movie', 'TV', 'Video'] }, exclude_grouped_video: 1,
      sort_type: 'DESC', sort_column: 'create_time', page, page_size: limit,
    });
  }

  async function optional(promise) {
    try { return await promise; }
    catch (error) {
      if (error.status === 401 || error.status === 429) throw error;
      return null;
    }
  }

  async function genreNames(ids) {
    if (!Array.isArray(ids) || ids.length === 0) return [];
    if (!genres && ids.some(id => number(id))) {
      const names = await optional(api('tag/genres', undefined, { lan: 'zh-CN' }, 3500));
      if (names) genres = new Map(rows(names).map(g => [number(g.id), text(g.value)]));
    }
    return ids.map(id => number(id) ? genres?.get(number(id)) : text(id)).filter(Boolean);
  }

  return {
    async home() {
      const [db, history] = await Promise.all([api('mediadb/list'), optional(api('play/list'))]);
      const available = rows(db).filter(lib => validGuid(lib.guid));
      const libraries = available.map(lib => ({
        id: keys.save('library', lib.guid), name: text(lib.title || lib.name) || '媒体库',
      }));
      const recent = items(history);
      if (!libraries.length) return { libraries, recent, items: [] };
      let added = await optional(browse(libraries.length === 1 ? available[0].guid : '', 1, 28));
      if (!rows(added).length && libraries.length > 1) {
        // Older servers require an explicit library ID. Use three slots and
        // interleave results where timestamps are missing, like RecentAdditions.kt.
        const pages = [];
        for (let start = 0; start < available.length; start += 3) {
          const group = available.slice(start, start + 3);
          pages.push(...await Promise.all(group.map(async lib => rows(await optional(browse(lib.guid, 1, 28))))));
        }
        const fallback = [];
        for (let rank = 0; rank < 28; rank++) for (const page of pages) if (page[rank]) fallback.push(page[rank]);
        added = fallback.sort((a, b) => number(b.create_time) - number(a.create_time));
      }
      const seen = new Set(recent.map(it => it.id));
      const fresh = items(added).filter(it => {
        if (seen.has(it.id) || it.kind === 'episode') return false;
        seen.add(it.id);
        return true;
      });
      return { libraries, recent, items: fresh.slice(0, 16) };
    },
    async list({ library, query = '', page = 1 } = {}) {
      if (typeof query !== 'string' || query.length > 256 || !Number.isSafeInteger(page) || page < 1 || page > 100000) {
        throw fail(400, '搜索内容或页码无效。');
      }
      if (query.trim()) {
        const all = items(await api('search/list', undefined, { q: query.trim() }));
        return { items: all.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE), hasMore: all.length > page * PAGE_SIZE };
      }
      const data = await browse(library ? keys.get('library', library) : '', page);
      return {
        items: items(data),
        hasMore: number(data?.total) ? page * PAGE_SIZE < number(data.total) : rows(data).length === PAGE_SIZE,
      };
    },
    async detail(id) {
      const guid = keys.get('item', id);
      const data = await api('item/' + guid);
      const info = data && item(data, guid);
      if (!info || info.id !== id) throw fail(404, '影片详情已失效，请刷新片库。');
      const tv = info.kind === 'tv';
      const [media, people, names] = await Promise.all([
        tv ? api('season/list/' + guid) : optional(api('stream/list/' + guid)),
        optional(api('person/list/' + guid, { page: 1, page_size: 200 }, undefined, 3500)),
        genreNames(data.genres),
      ]);
      info.genres = names;
      const credits = rows(people).map(p => ({
        name: text(p.name || p.original_name), photo: artwork(p.profile_path),
      })).filter(p => p.name).slice(0, 30);
      info.cast = credits.map(p => p.name);
      info.profiles = credits.map(p => p.photo);
      if (tv) info.seasons = rows(media).filter(s => validGuid(s.guid)).map(s => ({
        id: keys.save('season', s.guid), title: text(s.title) || '第 ' + number(s.season_number) + ' 季',
      }));
      else info.sources = sources(media, data.can_play);
      return info;
    },
    async episodes(seasonId) {
      const guid = keys.get('season', seasonId);
      return rows(await api('episode/list/' + guid)).map(ep => item({ ...ep, type: 'episode' })).filter(Boolean);
    },
    // List results often only contain a vertical poster. Resolve a still lazily like HomeShelf.
    async backdrop(key) {
      const guid = keys.get('item', key);
      const data = await api('item/' + guid);
      const still = item(data, guid);
      const image = still?.backdrop || still?.poster;
      if (!image || still.id !== key) throw fail(404, '暂无横图');
      return poster(http, keys.get('image', image.split('/').pop()));
    },
    async image(key) { return poster(http, keys.get('image', key)); },
    async stream(key, range) { return movie(http, keys.get('stream', key), range); },
    close() { http.close(); keys.clear(); genres = null; },
  };
}

export async function probe({ address, allowHttp } = {}) {
  const api = transport(baseAddress(address, allowHttp, false), {}, false);
  try {
    const data = await api.api(API + 'sys/config');
    if (!data || typeof data !== 'object' || !['server_guid', 'server_name', 'nas_oauth', 'server_version'].some(key => key in data)) {
      throw fail(502, '此地址未提供可识别的飞牛影视配置，请检查服务端口。');
    }
    return { available: true };
  } finally { api.close(); }
}
