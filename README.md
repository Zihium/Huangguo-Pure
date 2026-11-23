<div align="center">

# Huangguo Pure

**以「液态玻璃」为设计语言的第三方黄果短剧客户端**

原生 Android · 无广告 · 无推荐算法 · 深 / 浅双主题 · 安装包 2.0MB

[![Release](https://img.shields.io/github/v/release/Zihium/Huangguo-Pure?label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC)](https://github.com/Zihium/Huangguo-Pure/releases)
[![License](https://img.shields.io/badge/License-MIT-blue)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%207.0%2B-green)]()
[![Size](https://img.shields.io/badge/APK-2.0MB-orange)]()

</div>

---

## 简介

Huangguo Pure 是一个第三方黄果短剧客户端。界面全部用代码写，没有 XML 布局，也没有广告和推荐流。玻璃控件会采样身下的内容，边缘折射、按压形变、拖动时光纹跟着手指走。

播放器的操作方式照着红果短剧来：竖屏画面居中不裁切，上下滑整页换集，左右双击快退快进 5 秒，单击收起按钮，横屏有锁定键。离线缓存、观看历史、收藏、评分都能用，账号登录后几类数据会同步到云端。

## 液态玻璃 Dock

底部 Dock 从 v1.1.0 起基于 Kyant0/AndroidLiquidGlass 重建。按住时胶囊放大到 78dp，上下各超出栏体 7dp，左右对称溢出圆角，胶囊内部能看见被折射掰弯的栏体边框。横向拖动跟手，松手吸附；拖得越快胶囊拉得越长（最多到槽位的 30%，高度不变），松手速度归零就缩回原长。光纹角度跟着手指落点走，图标强调色跟着指示器实时切换。

胶囊与栏体两端各留 4dp，放大时向两侧溢出同样的距离，不会一端贴边、另一端空一截。

![Dock 演示](docs/screenshots/dock-light.gif)

拖动时胶囊跨过相邻图标，边框被折射进胶囊内部，色散沿边缘展开：

| 跨栏拖动 | 单键按压 |
|:---:|:---:|
| ![拖动](docs/screenshots/dock-drag-light-1.jpg) | ![按压](docs/screenshots/dock-drag-light-2.jpg) |

做法上有点绕：页面是原生 View，Compose 的 `layerBackdrop` 采不到，所以 Java 侧把玻璃所在的矩形从原生视图树截成位图（静止 3 倍降采样、连续采样时 4 倍，30fps，自适应节流倍数 3），Compose 侧画进 `rememberCanvasBackdrop`，再交给 backdrop 库做 vibrancy、blur、lens 和色散。触摸、抬手惯性、切页、启动各有一段逐帧采样窗口；按在 Dock 上拖动时暂停采样，把主线程让给跟手动画。

胶囊的位置、拉伸和速度都在绘制阶段读状态，不进 composition，否则每个 MOVE 事件都会重组整条 Dock 并重新 measure。

## 首页

顶栏是搜索入口和分区标签，下面是瀑布格式的剧集卡片，带评分和更新状态。往下滑是分页加载，滚动位置和标签会记住。

![首页](docs/screenshots/light-home.jpg)

## 发现

三个分类：剧集、专题、博客，左右滑动切换，滑到边界继续滑会接到相邻的一级页面。

| 剧集 | 专题 | 博客 |
|:---:|:---:|:---:|
| ![发现剧集](docs/screenshots/light-discover.jpg) | ![专题](docs/screenshots/light-topics.jpg) | ![博客](docs/screenshots/light-blog.jpg) |

博客分「全部 / 黑料吃瓜 / 短剧剧评」三类。这个栏目没有 JSON 接口，直接抓站点栏目页的 HTML 再用正则解析。

## 排行榜

热播、推荐、飙升三个榜单，切榜不跳页。封面加了圆角遮罩，前三名单独配色。

![排行榜](docs/screenshots/light-rank.jpg)

## 搜索

搜索页下半部分直接带热播榜 TOP10，点条目进详情，点「去排行页」会收起搜索层并切到排行 tab。

![搜索](docs/screenshots/light-search.jpg)

## 详情页

封面头图、评分块、剧情简介、选集网格、评论区。大评分块是五颗玻璃星，按住左右拖动打分，松手提交，云端会同步。

选集网格支持点选切集，也能按住划选批量缓存。已缓存的集右上角有勾标。

![详情页](docs/screenshots/light-detail.jpg)

## 播放器

竖屏横屏共用一套手势。竖屏画面居中，横屏拍的剧不会贴边裁切。

![播放器 · 竖屏](docs/screenshots/light-player.jpg)

横屏（点「全屏观看」或直接旋转手机）：

![播放器 · 横屏](docs/screenshots/light-player-landscape.jpg)

「更多」从底部升起：

![更多菜单](docs/screenshots/player-more.jpg)

| 手势 | 功能 |
| --- | --- |
| 单击画面 | 显示 / 隐藏画面上所有按钮，竖屏横屏一致 |
| 双击中间 | 暂停 / 播放 |
| 双击左 / 右 1/3 | 后退 / 快进 5 秒，画面给出目标时间 |
| 左右横滑 | 拖动进度，带目标时间和秒数差 |
| 长按 | 2.0x 加速，松手恢复 |
| 长按 + 上滑 / 下滑 | 锁定倍速 / 恢复原速。锁定后只有下滑能解开，这段时间的滑动不会被当成换集 |
| 上下滑 | 下一集 / 上一集，整页跟手，下一集的画面和 UI 一起跟进 |
| 长按画面中心 | 打开「更多」 |
| 点竖屏标题、横屏剧名 | 详情面板从右滑入，左滑收回 |
| 横屏右侧锁 | 锁定后只剩锁按钮，点屏幕只把它亮出来，三秒后自己藏回 |

单击和双击共用一套判定：单击等 260ms 确认不是双击才执行，所以双击不会先隐藏再弹出按钮。中间那个播放键只是视觉提示，不抢触摸。

竖屏从上到下是返回、第 N 集、倍速、更多，画面居中，右侧竖排收藏、评论、点赞、分享，底部是剧名、热评行、进度条、选集条。横屏顶栏是返回、剧名加集数、分享、更多，中间一个锁按钮，底部一行点赞、评论、收藏，右端倍速与选集，最下面是全宽进度条。横屏的系统状态栏只在按钮显示时出现，隐藏 UI 时一起收走。

「更多」里有分享、倍速 0.75x – 3x、清屏播放、下载到本地、画幅设置、定时关闭、小窗播放、投屏。画幅和定时各自弹一个面板，选完立刻在「更多」里显示当前值。下载进独立面板，按 30 集一页铺宫格，标出已缓存集，可以全选和连续下载。投屏走应用内 DLNA，先弹设备列表并显示「正在搜索」，不跳系统投屏页。

断点续播是逐集记的。音频焦点变化、插拔耳机会自动暂停。边播边缓存 180MB LRU，播放中就把下一集的地址和头几秒预热好，换集不出现加载文字。上一集和下一集的画面在拖动过程中就跟着进来，松手超过阈值才真正切换。

## 离线缓存

缓存不只是把视频存下来，断网也能打开详情页。缓存一集时同时落一份详情快照，断网进详情页直接渲染快照；没有快照但有缓存记录时，用本地记录拼一份最小的离线详情。

视频按 `Download/Huangguo/<剧名>/第N集.ts` 归档，每集路径单独记表。存 TS 而不是 MP4 是有原因的：MP4 的索引在文件末尾，配合 `content://` 的随机读取在部分机型上会反复缓冲、画面卡在第一帧；TS 是流式容器，顺序读就能播。

下载有通知栏进度，显示已下大小、总大小和实时速度。缓存列表每行有进度条，下完显示占了多大，删除时可以选择只删某几集。

| 离线缓存 | 批量多选 |
|:---:|:---:|
| ![离线缓存](docs/screenshots/light-cache.jpg) | ![批量多选](docs/screenshots/light-batch.jpg) |

进「我的」时会在后台核对文件还在不在（`stat` 或 MediaStore 探活），不占主线程。探活同时看长度和首字节：MediaStore 里文件被外部删掉后记录还在，`openAssetFileDescriptor` 照样能打开，只看「打开成功」会误判。

## 我的

四个分段：我的收藏、观看历史、我的喜欢、离线缓存。点按钮就地切换，不再各开一个页面，左右滑动也能切。长按任意卡片进多选，删除键左边有「取消」，系统返回键同样退出多选。

收藏的剧有更新时，卡片右下角挂「有更新 N 集」角标。

![我的](docs/screenshots/light-mine.jpg)

## 设置

| 设置 | 关于 |
|:---:|:---:|
| ![设置](docs/screenshots/light-settings.jpg) | ![关于](docs/screenshots/light-about.jpg) |

- 外观：跟随系统、浅色、深色，改动即时生效。切主题时先换调色板再重建当前页；播放器不参与，正在播的视频不重建
- 缓存清理：分两级，先按剧名，点进去按集数，可以单集删也可以整剧删；标题下方显示当前缓存路径
- 线路切换：从发布页拉全部可用线路，并发测速后按延迟排序（<300ms 高亮），点击即切
- 检测更新：应用内直接下载 GitHub Release 的 APK 并调起安装，不跳浏览器
- 更新日志：从仓库实时拉取

## 深色模式

深色不是反色。玻璃 tint、描边、文字、chip、进度条各自有一套取值；压在海报 scrim 上的标题与简介保持恒白；Dock 的容器色、指示器着色、图标基础色随主题切换。

![Dock 演示 · 深色](docs/screenshots/dock-dark.gif)

| 跨栏拖动 | 单键按压 |
|:---:|:---:|
| ![深色拖动](docs/screenshots/dock-drag-dark-1.jpg) | ![深色按压](docs/screenshots/dock-drag-dark-2.jpg) |

| 首页 | 发现 · 剧集 | 发现 · 专题 |
|:---:|:---:|:---:|
| ![深色首页](docs/screenshots/dark-home.jpg) | ![深色发现](docs/screenshots/dark-discover.jpg) | ![深色专题](docs/screenshots/dark-topics.jpg) |

| 发现 · 博客 | 排行榜 | 搜索 |
|:---:|:---:|:---:|
| ![深色博客](docs/screenshots/dark-blog.jpg) | ![深色排行榜](docs/screenshots/dark-rank.jpg) | ![深色搜索](docs/screenshots/dark-search.jpg) |

| 详情页 | 评论区 | 我的 |
|:---:|:---:|:---:|
| ![深色详情](docs/screenshots/dark-detail.jpg) | ![深色评论](docs/screenshots/dark-comments.jpg) | ![深色我的](docs/screenshots/dark-mine.jpg) |

| 离线缓存 | 批量多选 | 设置 |
|:---:|:---:|:---:|
| ![深色缓存](docs/screenshots/dark-cache.jpg) | ![深色多选](docs/screenshots/dark-batch.jpg) | ![深色设置](docs/screenshots/dark-settings.jpg) |

| 关于 | 播放器 · 竖屏 | 播放器 · 横屏 |
|:---:|:---:|:---:|
| ![深色关于](docs/screenshots/dark-about.jpg) | ![深色竖屏](docs/screenshots/dark-player.jpg) | ![深色横屏](docs/screenshots/dark-player-landscape.jpg) |

## 账户与云同步

登录后本地数据推送到账号，换设备也在。

| 数据 | 行为 |
|---|---|
| 收藏 | 本地记录立即生效，登录后双向合并；云端新增的条目落回本地 |
| 观看历史 | 播放进度按集存，进「我的」时从云端刷新 |
| 我的喜欢 | 按「剧 + 集」隔离，与站点 `itemKey(videoId, ep)` 对齐 |
| 评分 | 打分先写本地，再提交云端；进详情页先亮本地星，云端返回后覆盖 |

鉴权用站点的 `?token=` 查询参数（`Bearer` 头一律 401）。登录接口 `POST /api/account/loginByPassword`，用户信息 `GET /api/account/me` 带回 counts 与 interactions。token 被服务端判失效时会清掉本地登录态并提示重新登录，不会一直转圈。

## 评论

二级回复、点赞列在右侧、点任意一条评论进入回复该条、长按复制正文。输入框会停在键盘以上可视区的上端，不被输入法盖住。

站内人机号不展示：昵称是「省级行政区 + 网友 / 网页 / 网民 / 网虫」形态的（含数字尾巴）直接跳过，剧集评论、二级回复、博客留言共用同一套解析。

## 缓存自动清理

装久了体积不能一路涨。应用自己管的三块内容都有上限：

| 内容 | 上限 / 策略 |
|---|---|
| 图片缓存 | 常规 64MB、低内存机 40MB，磁盘 LRU，每日启动后收到上限的 80% |
| 边播边缓存 | 180MB LRU |
| 播放副本（`content://` 转 `file://` 用） | 1.5GB，超了从最旧的删 |
| 下载中断的临时分片 | 存放超过 6 小时直接删 |

清理走后台低优先级线程，取图路径上不做目录遍历。写入先落 `.tmp` 再改名，进程被杀不留半张图。

`Download/Huangguo` 里用户下好的剧不在自动清理范围内，那部分由「离线缓存」自己管，删的时候会问你是删某几集还是整部。

## v1.3.1 更新内容

**新增**

1. 离线缓存可以按集删除，删除时会问你是删哪几集还是整部。
2. 下载有了通知栏进度，能看已下大小、总大小和实时速度。
3. 离线缓存列表每行显示进度条和占用大小。
4. 从任何入口点进看过的剧，都从上次停下的位置接着播。
5. 上滑到最后一集、下滑到第一集会提示一句，不再是没反应。
6. 新增几条国内线路，云端历史和我的喜欢不会再因为线路问题打不开。

**修复**

1. 修好了离线视频卡在第一帧、点播放不动的问题，旧缓存删掉重下就能正常播。
2. 换手机后「全屏观看」不再跑到画面上方，和右侧「收藏」对齐。
3. 换集时右侧按钮和底栏不再等视频加载才出现，也不会加载完往上跳一下。
4. 长按锁定倍速时会震动并提示，右上角倍速同步显示 2x。
5. 刚进播放器、左右双击快进时不会再闪一个暂停键。
6. 多选状态下能正常上下滑列表，删除键左边加了「取消」，系统返回键也能退出多选。
7. 横屏播放时左上角返回先退回竖屏，不会直接退出到详情。
8. 设置页把重复的版本行去掉了。

**更快、更省电**

1. 预载下一集加了去重，同一集不会反复请求地址、反复建播放器。
2. 缓存列表刷新只重画有变化的那一行，下载中不再整页闪。
3. 新增启动时的缓存体检，清临时分片、限播放副本、收杂项缓存。

## 构建与体积

工程默认开 R8（full mode）、资源裁剪、单 ABI（arm64-v8a）、语言裁剪（zh）。

| 项 | v1.2.1 | v1.3.0 | v1.3.1 |
|---|---|---|---|
| APK | 2,041,366 字节 | 2,048,338 字节 | 2,064,790 字节 |
| 解压总量 | 3,640,097 字节 | 3,663,536 字节 | 未测 |

体积控制主要靠这几项：`-assumenosideeffects` 删掉全部 `Log.*` 调用和 `System.out` / `printStackTrace`；排除 OkHttp 的 `publicsuffixes.gz`（那份表只服务 Cookie 域名匹配，本项目不用 Cookie）；排除 Kotlin `*.kotlin_builtins`（只有 `kotlin-reflect` 会读，本项目没有反射）；`resConfigs` 只留 `zh`。

## 技术栈

| 项 | 实现 |
|---|---|
| 页面层 | Java（纯代码构建，无 XML 布局） |
| Dock 玻璃栏 | Compose + Kyant0/AndroidLiquidGlass（backdrop 1.0.6 / shapes 1.2.0） |
| 播放器与弹层玻璃 | Java 自研 `LiquidGlassDrawable`（BitmapMesh 折射 + 三通道色散） |
| 播放内核 | Media3 / ExoPlayer 1.4.1（HLS + Progressive） |
| 本地存储 | SQLite（收藏 / 历史 / 点赞 / 缓存 / 评分 / 详情快照，v9 表结构） |
| 图片加载 | 自研 `ImageLoader`（内存 LRU + 磁盘 LRU + 采样解码 + 每日维护） |
| 投屏 | 自研 `Dlna`（SSDP 发现 + `SetAVTransportURI` / `Play`），无第三方库 |
| 最低支持 | Android 7.0（API 24）；玻璃折射与色散的完整体验需 Android 12+ |

第三方依赖只有这些：AndroidLiquidGlass（backdrop / shapes）、Media3、OkHttp、AndroidX。投屏、手势、画幅切换都是自己写的。图片缓存与清理策略参考了 Glide、Coil 的做法（读命中不写时间戳、独立线程低频 trim、临时文件改名后再落地），代码是本项目自己写的，没有引入这两个库。

## 构建

```bash
./gradlew assembleDebug

# Release 签名放本地 gradle.properties（不提交仓库）：
# HG_STORE_FILE=../keystore/your.jks
# HG_STORE_PASS=xxx
# HG_KEY_ALIAS=xxx
# HG_KEY_PASS=xxx
./gradlew assembleRelease
```

## 目录结构

```
app/src/main/java/com/huangguo/pure/
├── MainActivity / HomePage / CategoryPage / RankPage / MinePage   # 一级页面
├── DetailActivity / TopicActivity / TopicPage / PostActivity      # 二级页面
├── MineLibrary / CommentBox / BlogPage                            # 内容组件
├── SearchPage / SettingsActivity / AboutActivity / AccountActivity # 搜索与设置
├── PlayerActivity                                                  # 全手势播放器
├── GlassHeader / GlassSurface / LiquidGlassDrawable / GlassDrawable # 玻璃引擎（Java）
├── DockBackdrop / Backdrop                                         # Dock 原生采样
├── glass/                                                          # Dock Compose 玻璃栏
├── Api / Auth / Sync / Store / Mirror                              # 接口、鉴权、同步、本地库
├── ImageLoader / CryptoImage                                       # 图片加载与图床解密
├── HlsDownloader / Downloads / Dlna / MediaSave / CleanHelper      # 下载、投屏与清理
├── CacheJanitor                                                    # 缓存体检
└── Update                                                          # 版本检测与应用内安装
```

## License

[MIT](LICENSE) © 2026 Zihium
