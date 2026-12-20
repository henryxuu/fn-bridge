// Fictional library records. Every preview uses the bundled short film and its real tracks.
export const demoLibraries = [
  { id: 'movies', name: '电影' },
  { id: 'series', name: '剧集' },
  { id: 'docs', name: '纪录片' },
]

function source(id, label, file, gb, resolution = '1080p', codec = 'H.264', bits = 8) {
  const [width, height] = resolution === '4K' ? [3840, 2160]
    : resolution === '720p' ? [1280, 720] : [1920, 1080]
  return {
    id, label, file, size: Math.round(gb * 1024 ** 3), resolution, width, height, codec, bits,
    audio: [
      { title: '原声 · 立体声', codec: 'AAC', channels: 2 },
      { title: '轻声 · 单声道', codec: 'AAC', channels: 1 },
    ],
    subs: [{ title: '简体中文', format: 'SRT', external: true }],
    url: '/media/halo.mp4',
  }
}

function film(id, title, year, rating, minutes, genres, cast, overview, options = {}) {
  return {
    id, title, kind: 'movie', library: 'movies', year, rating,
    duration: minutes * 60, progress: 0, overview, genres, cast,
    poster: '/art/' + id + '.svg', backdrop: '/art/' + id + '-wide.svg',
    sources: [source(id + '-hd', '高清版', title + '.1080p.mkv', minutes * 0.052)],
    ...options,
  }
}

function series(show, seasons) {
  const base = { ...show, kind: 'tv', library: 'series' }
  base.seasons = seasons.map((rows, s) => ({
    id: show.id + '-s' + (s + 1),
    title: '第 ' + (s + 1) + ' 季',
    episodes: rows.map(([title, minutes, overview], e) => {
      const id = show.id + '-s' + (s + 1) + 'e' + (e + 1)
      const file = show.title + '.S0' + (s + 1) + 'E0' + (e + 1) + '.1080p.mkv'
      return {
        ...show, id, title, overview, library: 'series', kind: 'episode',
        tvTitle: show.title, season: s + 1, episode: e + 1, year: show.year + s,
        duration: minutes * 60, progress: !s && !e ? show.progress : 0,
        sources: [source(id + '-hd', '高清版', file, minutes * 0.052)],
      }
    }),
  }))
  base.sources = base.seasons[0].episodes[0].sources
  return base
}

export const demoItems = [
  film('echo', '远海回声', 2026, 8.9, 118, ['冒险', '剧情'], ['方屿', '季云遥', '程知远'],
    '休渔期的最后一天，录音师阿遥在父亲留下的旧磁带里，听见一座早已熄灯的灯塔发出雾号。她借来一艘帆船，沿着声音重走父亲最后一次出海的航线。', {
      progress: 2315,
      sources: [
        source('echo-hd', '常规版', '远海回声.1080p.H264.mp4', 4.8, '1080p', 'H264', 8),
        source('echo-high', '高码率版', '远海回声.1080p.H.264.10bit.mkv', 12.6, '1080p', 'H.264', 10),
        source('echo-uhd', '4K 原版', '远海回声.2160p.mkv', 36.2, '4K', '', 0),
      ],
    }),
  series(film('transit', '零点列车', 2025, 8.6, 46, ['悬疑', '都市'], ['秦越冬', '田星宁', '陆砚'],
    '凌晨零点，一班停运了十年的末班车驶进南港站。值班员在车上捡到一把钥匙，上面挂着自己明天的值班牌。', { progress: 1056 }), [
    [
      ['末班车', 46, '南港站结束运营后，雨夜的隧道里亮起两束车灯。'],
      ['失物招领', 44, '钥匙打开了旧站房的一格信箱，里面有六张车票。'],
      ['第七站', 51, '一张泛黄的施工图，标出了线路上从未开通过的站台。'],
      ['返程', 48, '为了赶上唯一一班返程车，南乔必须给十年前的自己打个电话。'],
    ],
    [
      ['雨季', 45, '雨季再临，铁路沿线的六处信号灯同时熄灭。'],
      ['转辙器', 47, '检修员向南乔出示了两本内容截然不同的行车日志。'],
      ['白昼', 53, '地平线上出现第一束晨光，车窗里映出了真正的终点。'],
    ],
  ]),
  film('dune', '逆风以南', 2024, 8.2, 107, ['公路', '西部'], ['陈陆川', '穆小野'],
    '沙丘吞没旧公路前，一对失联多年的兄妹开着父亲的卡车，替最后一户牧民把钢琴送到百里外的新家。', { progress: 4196 }),
  film('coral', '潮汐之间', 2026, 9.2, 54, ['自然', '海洋'], ['江沐青'],
    '跟随一头刚学会独自换气的幼鲸，沿大陆架一路向北。每一次涨潮，海底的森林都会迎来不同的访客。', {
      library: 'docs', progress: 816,
      sources: [
        source('coral-uhd', '4K 原版', '潮汐之间.2160p.HEVC.mkv', 17.8, '4K', 'HEVC', 10),
        source('coral-sbs', '左右 3D', '潮汐之间.SBS.1080p.mkv', 6.3),
      ],
    }),
  film('halo', '光环之外', 2026, 8.4, 3, ['科幻', '短片'], [],
    '星光散落，远处的圆环渐渐靠近。沿着浅金色的光带，穿过暗影，飞向光环的另一侧。', {
      backdrop: '/media/halo.jpg',
      sources: [{ ...source('halo-hd', '本机演示', 'halo.mp4', 0, '720p'), size: 25122037 }],
    }),
  series(film('summer', '夏日放映室', 2025, 8.5, 31, ['青春', '喜剧'], ['姚沫', '林远星', '黎朝旭'],
    '小镇电影院即将拆除，三个高中生在屋顶架起放映机。他们打算用一个暑假，拍完一部只给街坊们看的电影。'), [[
    ['屋顶上的海', 31, '第一次露天放映，银幕却被傍晚的海风吹进了邻居家。'],
    ['寻找男主角', 32, '寄予厚望的男主角临时退出，镇上最忙的理发师来试镜了。'],
    ['一场阵雨', 28, '一场阵雨把半个小镇的人都留在了片场。'],
    ['最后一卷', 33, '旧相机里仅剩的胶片，只够拍一个镜头。'],
    ['首映夜', 37, '观众带着自己的凳子来了，电却停了。'],
  ]]),
  film('snow', '雪线之上', 2023, 9.0, 82, ['自然', '旅行'], ['章青野', '余牧白'],
    '四名冰川观测员沿着一条消失的冰舌重返北峰。在海拔五千米的山口，他们找到了三十年前留下的第一枚标尺。', {
      library: 'docs',
      sources: [
        source('snow-uhd', '4K 原版', '雪线之上.2160p.HEVC.mkv', 22.6, '4K', 'HEVC', 10),
        source('snow-vr', '360° 全景', '雪线之上.VR360.mp4', 9.1),
      ],
    }),
  film('cedar', '山林来信', 2022, 8.3, 96, ['剧情', '家庭'], ['罗小茴', '苏夏禾', '吴安林'],
    '刚退休的邮递员回到林场，发现空置多年的木屋每个月都会收到一封没有署名的信。地址很熟悉，笔迹也是。', { progress: 2974 }),
  film('noir', '纸上月', 2024, 8.7, 112, ['武侠', '奇幻'], ['叶庭霜', '韩峤', '顾泊舟'],
    '城里接连有人从画像中消失。月圆之夜，一名修复古画的少女提灯入画，循着墨迹走进一座只有影子的宅院。', {
      sources: [{
        ...source('noir-hd', '1080p · H.264', '纸上月.1080p.mkv', 5.8),
        subs: [{ title: '简体中文', format: 'SRT', external: false }],
      }],
    }),
]
