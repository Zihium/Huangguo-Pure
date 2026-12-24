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

Huangguo Pure 是一个第三方黄果短剧客户端。它把黄果的内容搬进一个更干净的壳里：没有开屏广告，没有信息流推荐，界面全部用代码画出来，风格是一套自研的「液态玻璃」——控件会实时采样它背后的画面，做边缘折射、按压形变，拖动时光纹会跟着手指走。

这个项目适合两类人：只想安安静静刷短剧的普通用户，以及想看一套Liquid Glass界面是怎么搭起来的开发者。前半部分讲功能和界面，后半部分有一栏专门讲技术。

## 液态玻璃 Tab

底部Tab栏从 v1.1.0 起基于 Kyant0/AndroidLiquidGlass 重写。它不是一个静态图标栏：按住某个图标时，胶囊会放大到 78dp，上下各探出栏体 7dp，左右对称溢出圆角，胶囊内部还能看见被折射掰弯的栏体边框。

横向拖动能跟手，松手自动吸附回最近的槽位；拖得越快胶囊拉得越长（最多到槽位的 30%，高度不变），松手速度归零就缩回原长。光纹的角度跟着手指落点走，图标的强调色跟着指示器实时切换。

胶囊与栏体两端各留 4dp，放大时向两侧溢出同样的距离，不会出现一端贴边、另一端空一截。

<p align="center"><img src="docs/screenshots/dock-light.jpg" width="46%"></p>

拖动时胶囊跨过相邻图标，边框被折射进胶囊内部，色散沿边缘展开：

<p align="center">
  <img src="docs/screenshots/dock-drag-light-1.jpg" width="34%">
  <img src="docs/screenshots/dock-drag-light-2.jpg" width="34%">
</p>

## 首页

顶部是搜索框和分区标签，往下是瀑布流铺开的剧集卡片，每张带封面、评分和更新状态。往下滑会分页加载更多，切到别的标签再切回来，滚动位置还停在原处。

长按卡片会弹出玻璃菜单：可以只对某一枚标签点「少推这个标签」（写入 `guess_dislike_tags` 并给该标签记负分，之后推荐流会剔掉带这个标签的剧），也可以选「整部都不感兴趣」。

<p align="center"><img src="docs/screenshots/light-home.jpg" width="62%"></p>

## 发现

发现页分三个标签：剧集、专题、博客，左右滑动切换，滑到边界继续滑会接到相邻的一级页面。

<p align="center">
  <img src="docs/screenshots/light-discover.jpg" width="32%">
  <img src="docs/screenshots/light-topics.jpg" width="32%">
  <img src="docs/screenshots/light-blog.jpg" width="32%">
</p>

博客下面又分「全部 / 黑料吃瓜 / 短剧剧评」三类。这个栏目站点没给接口，客户端直接抓栏目页的 HTML 再解析。

## 排行榜

热播、推荐、飙升三个榜单，切榜不跳页。封面加了圆角遮罩，前三名单独配色，一眼能看出谁在前头。

<p align="center"><img src="docs/screenshots/light-rank.jpg" width="62%"></p>

## 搜索

搜索页下半部分直接带上热播榜 TOP10，点条目进详情；点「去排行页」会收起搜索层并切到排行 tab。

输入纯字母或数字时，优先在本地拼音索引（Room 表 `video_index`）里匹配：支持全拼与首字母。索引来自首页池、分页翻到的结果、收藏、观看历史和离线缓存；拼音由系统 ICU 音译（Android 10+）得到，取不到就自动退回「原标题包含」。本地没有命中再走服务端搜索。

<p align="center">
  <img src="docs/screenshots/light-search.jpg" width="42%">
  <img src="docs/screenshots/light-search-local.jpg" width="42%">
</p>

## 详情页

详情页从上到下是封面头图、评分块、剧情简介、选集网格和评论区。大评分块是五颗玻璃星，按住左右拖动打分，松手提交，云端会同步。

选集网格点一下是切集，按住划过去是批量勾选缓存。已经缓存的集右上角有勾标。

<p align="center"><img src="docs/screenshots/light-detail.jpg" width="62%"></p>

## 播放器

播放器自V1.3.0起仿红果短剧的交互与设计全面重构，竖屏横屏共用一套手势。竖屏画面居中，横屏拍的剧在竖屏里不会贴边裁切。

<p align="center"><img src="docs/screenshots/player-portrait.png" width="38%"></p>

横屏（点「全屏观看」或直接旋转手机）：

<p align="center"><img src="docs/screenshots/player-landscape.jpg" width="82%"></p>

「更多」从底部升起：

<p align="center"><img src="docs/screenshots/player-more.jpg" width="38%"></p>

| 手势 | 功能 |
| --- | --- |
| 单击画面 | 显示 / 隐藏画面上所有按钮，竖屏横屏一致 |
| 双击中间 | 暂停 / 播放 |
| 双击左 / 右 1/3 | 后退 / 快进 5 秒，画面给出目标时间 |
| 左右横滑 | 拖动进度，带目标时间和秒数差 |
| 长按 | 2.0x 加速，松手恢复 |
| 长按 + 上滑 / 下滑 | 锁定倍速 / 恢复原速。锁定后只有下滑能解开，这段时间的滑动不会被当成换集 |
| 上下滑 | 下一集 / 上一集，整页跟手，下一集的画面和 UI 一起跟进 |
| 横屏左右边缘竖滑 | 左边缘 18% 区域上下滑调亮度（改窗口属性，不写系统设置），右边缘 18% 区域上下滑调音量，屏幕给出百分比提示 |
| 长按画面中心 | 打开「更多」 |
| 点竖屏标题、横屏剧名 | 详情面板从右滑入，左滑收回 |
| 横屏右侧锁 | 锁定后只剩锁按钮，点屏幕只把它亮出来，三秒后自己藏回 |

竖屏布局从上到下是返回、第 N 集、倍速、更多；画面居中；右侧竖排收藏、评论、点赞、分享；底部是剧名、热评行、进度条、选集条。竖屏画面上的「⛶ 全屏观看」按钮，垂直中心与右侧「评论」按钮的图标中心对齐。横屏顶栏是返回、剧名加集数、分享、更多，中间一个锁按钮，底部一行点赞、评论、收藏，右端倍速与选集，最下面是全宽进度条。横屏的系统状态栏只在按钮显示时出现，隐藏 UI 时一起收走。

播放出错时自动换线路重试：把出错线路降到线路列表末尾，最多连切 2 次，仍失败才弹出「播放出错，点击重试」。

「更多」里有分享、倍速 0.75x – 3x、清屏播放、下载到本地、画幅设置、定时关闭、小窗播放、投屏。画幅和定时各自弹面板，选完立刻在「更多」里显示当前值。下载进独立面板，按 30 集一页铺宫格，标出已缓存集，可以全选和连续下载。投屏走应用内 DLNA，先弹设备列表并显示「正在搜索」，不跳系统投屏页。

断点续播是逐集记的，从任何入口点进看过的剧，都从上次停下的位置接着播。音频焦点变化、插拔耳机会自动暂停。边播边缓存 180MB LRU，播放中就把下一集的地址和头几秒预热好，换集不出现加载文字。上一集和下一集的画面在拖动过程中就跟着进来，松手超过阈值才真正切换。

## 投屏

播放器「更多」里点「投屏」，会搜同一 Wi-Fi 下的电视和盒子，小米电视这类标准 DLNA 设备都能认出来。找到的设备列成清单，点一下就把当前这一集推到电视上放，手机本地播放器自动暂停，不会两边一起出声。

<p align="center">
  <img src="docs/screenshots/cast-list.jpg" width="42%">
  <img src="docs/screenshots/cast-remote.jpg" width="42%">
</p>

投出去之后手机就变成遥控器：

| 控件 | 作用 |
| --- | --- |
| 大播放键 | 播放 / 暂停 |
| 上一集 / 下一集 | 直接换集，地址重新推到电视，不用退出重投 |
| 进度条 | 拖到哪就从哪接着放 |
| 音量 − / + | 调电视音量 |
| 重连 | 断线后重新连回 |
| 停止投屏 | 通知电视停止播放并回待机 |

播放器顶部一直挂着一条状态条，写着「投屏中 · 设备名 · 播放中」。电视关机或断网，它会变成「已断开」，点一下就能重连。

<p align="center"><img src="docs/screenshots/cast-status.jpg" width="60%"></p>

弹窗底部有「刷新」重新搜设备，「查不到设备」会给出排查步骤：是不是同一个 Wi-Fi、电视有没有开投屏、电脑防火墙有没有放行端口。

## 离线缓存

缓存不只是把视频存下来，断网也能打开详情页。缓存一集时同时落一份详情快照，断网进详情页直接渲染快照；没有快照但有缓存记录时，用本地记录拼一份最小的离线详情。

视频按 `Download/Huangguo/<剧名>/第N集.ts` 归档。存 TS 而不是 MP4 是有原因的：MP4 的索引在文件末尾，配 `content://` 的随机读取在部分机型上会反复缓冲、画面卡在第一帧；TS 是流式容器，顺序读就能播。

下载有通知栏进度，能看到已下大小、总大小和实时速度。缓存列表每行有进度条，下完显示占用多大。删除时可以选择只删某几集，也可以整部删。

<p align="center">
  <img src="docs/screenshots/light-cache.jpg" width="42%">
  <img src="docs/screenshots/light-batch.jpg" width="42%">
</p>

进「我的」时会在后台核对文件还在不在（`stat` 或 MediaStore 探活），不占主线程。探活同时看长度和首字节：MediaStore 里文件被外部删掉后记录还在，`openAssetFileDescriptor` 照样能打开，只看「打开成功」会误判。

## 我的

四个分段：我的收藏、观看历史、我的喜欢、离线缓存。点按钮就地切换，不再各开一个页面，左右滑动也能切。长按任意卡片进多选，删除键左边有「取消」，系统返回键同样退出多选。

收藏的剧有更新时，卡片右下角挂「有更新 N 集」角标。

<p align="center"><img src="docs/screenshots/light-mine.jpg" width="62%"></p>

## 设置

<p align="center">
  <img src="docs/screenshots/light-settings.jpg" width="42%">
  <img src="docs/screenshots/light-settings-bottom.jpg" width="42%">
</p>

- 搜索设置项：顶部玻璃输入框，边输边过滤（行文字包含即命中，整卡无命中隐藏，分隔线收起；点 × 清空恢复全部）
- 外观：跟随系统、浅色、深色，改动即时生效。切主题时先换调色板再重建当前页；播放器不参与，正在播的视频不重建
- 缓存清理：分两级，先按剧名，点进去按集数，可以单集删也可以整剧删；标题下方显示当前缓存路径；行副标题显示总账 `离线缓存 X（N 部） · 临时缓存 Y`
- 本地备份与恢复：导出/导入 JSON（含收藏、观看历史、我的喜欢逐集、评分、搜索记录与偏好）；导入前自动把当前数据存成 `backup_pre_import.json`，卡片内「回滚到导入前」一键还原
- 线路切换：从发布页拉全部可用线路，并发测速后按延迟排序（<300ms 高亮），点击即切
- 检测更新：应用内直接下载 GitHub Release 的 APK 并调起安装，不跳浏览器
- 更新日志：从仓库实时拉取

## 深色模式

深色不是简单反色。玻璃 tint、描边、文字、chip、进度条各自有一套取值；压在海报 scrim 上的标题与简介保持恒白；Dock 的容器色、指示器着色、图标基础色随主题切换。

<p align="center"><img src="docs/screenshots/dock-dark.jpg" width="46%"></p>

<p align="center">
  <img src="docs/screenshots/dock-drag-dark-1.jpg" width="34%">
  <img src="docs/screenshots/dock-drag-dark-2.jpg" width="34%">
</p>

<p align="center">
  <img src="docs/screenshots/dark-home.jpg" width="32%">
  <img src="docs/screenshots/dark-discover.jpg" width="32%">
  <img src="docs/screenshots/dark-topics.jpg" width="32%">
</p>

<p align="center">
  <img src="docs/screenshots/dark-blog.jpg" width="32%">
  <img src="docs/screenshots/dark-rank.jpg" width="32%">
  <img src="docs/screenshots/dark-search.jpg" width="32%">
</p>

<p align="center">
  <img src="docs/screenshots/dark-detail.jpg" width="32%">
  <img src="docs/screenshots/dark-comments.jpg" width="32%">
  <img src="docs/screenshots/dark-mine.jpg" width="32%">
</p>

<p align="center">
  <img src="docs/screenshots/dark-cache.jpg" width="32%">
  <img src="docs/screenshots/dark-batch.jpg" width="32%">
  <img src="docs/screenshots/dark-settings.jpg" width="32%">
</p>

<p align="center">
  <img src="docs/screenshots/dark-settings-bottom.jpg" width="42%">
</p>

## 账户与云同步

登录后本地数据推送到官网账号，换设备也在。

| 数据 | 行为 |
|---|---|
| 收藏 | 本地记录立即生效，登录后双向合并；云端新增的条目落回本地 |
| 观看历史 | 播放进度按集存，进「我的」时从云端刷新 |
| 我的喜欢 | 按「剧 + 集」隔离（主键 `video:<vid>:<ep>`，与站点 `itemKey(videoId, ep)` 对齐）；默认仅本地保存，可在「设置 - 云同步」里的「云端喜欢同步」开关切换为云端保存 |
| 评分 | 打分先写本地，再提交云端；进详情页先亮本地星，云端返回后覆盖 |

鉴权用站点的 `?token=` 查询参数（`Bearer` 头一律 401）。登录接口 `POST /api/account/loginByPassword`，用户信息 `GET /api/account/me` 带回 counts 与 interactions。token 被服务端判失效时会清掉本地登录态并提示重新登录，不会一直转圈。

## 评论

二级回复、点赞列在右侧、点任意一条评论进入回复该条、长按复制正文。输入框会停在键盘以上可视区的上端，不被输入法盖住。

站内人机号不展示：昵称是「省级行政区 + 网友 / 网页 / 网民 / 网虫」形态的（含数字尾巴）直接跳过，剧集评论、二级回复、博客留言共用同一套解析。

## 缓存自动清理

装久了体积不能一路涨。应用自己管的内容都有上限：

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

---

## 开发者技术细节

上面是面向使用者的介绍。这一栏给想了解实现、或者想复刻这套界面的人看。

### 玻璃效果怎么实现的

页面层是纯 Java 原生 View，玻璃控件要采样「它身后」的内容做折射，但 Compose 的 `layerBackdrop` 采不到原生视图树。所以做法是：Java 侧把玻璃所在的矩形从原生视图树截成位图（静止 3 倍降采样、连续采样时 4 倍，30fps，自适应节流倍数 3），Compose 侧画进 `rememberCanvasBackdrop`，再交给 backdrop 库做 vibrancy、blur、lens 和色散。触摸、抬手惯性、切页、启动各有一段逐帧采样窗口；按在 Dock 上拖动时暂停采样，把主线程让给跟手动画。胶囊的位置、拉伸和速度都在绘制阶段读状态，不进 composition，否则每个 MOVE 事件都会重组整条 Dock 并重新 measure。

播放器和弹层里的玻璃是另一套：Java 自研 `LiquidGlassDrawable`，用 BitmapMesh 做折射 + 三通道色散。

### 播放内核

Media3 / ExoPlayer 1.4.1，HLS 和 Progressive 都走。离线播放专门存 TS 而不是 MP4，是因为 MP4 的 moov 索引在文件末尾，配 `content://` 的 seek 在部分机型上会反复缓冲；TS 是流式容器，顺序读就能播。播放前会把 `content://` 复制到私有目录走 `file://`，FileDataSource 的 seek 更稳。

### 本地存储

SQLite，表结构到 v9：收藏、历史、点赞、缓存、评分、详情快照，外加一张每集文件路径表。缓存记录和真实文件可能脱节，所以探活同时看长度和首字节，删除时会把文件、路径记录、剧集记录三处一起清。

### 网络与线路

站点域名经常换，客户端内置一批线路，启动时从发布页抓最新域名，并发测速后按延迟排序。所有请求会依次尝试各线路，`invalid token` 不会被误当成线路挂了，会继续试下一条，全挂才清登录态。

### 耗电与流畅度

- 播放器进度 1 秒刷一次，值没变就不重画；进度落盘 10 秒一次
- 极光背景自调度（66ms 一步），不用 `ValueAnimator`；窗口不可见、手指在屏上、列表滚动期间不重绘
- 预载下一集有 20 秒节流和集号去重，避免每秒重复请求地址
- 缓存列表刷新只通知变化的那一行，不整表重建
- Dock 采样 30fps、连续采样降 4 倍

### 体积控制

工程默认开 R8（full mode）、资源裁剪、单 ABI（arm64-v8a）、语言只留 `zh`。`-assumenosideeffects` 删掉全部 `Log.*` 和 `System.out` / `printStackTrace`；排除 OkHttp 的 `publicsuffixes.gz`（那份表只服务 Cookie 域名匹配，本项目不用 Cookie）；排除 Kotlin `*.kotlin_builtins`（只有 `kotlin-reflect` 会读，本项目没有反射）。

## 构建与体积

| 项 | v1.2.1 | v1.3.0 | v1.3.1 |
|---|---|---|---|
| APK | 2,041,366 字节 | 2,048,338 字节 | 2,064,790 字节 |
| 解压总量 | 3,640,097 字节 | 3,663,536 字节 | 未测 |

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
