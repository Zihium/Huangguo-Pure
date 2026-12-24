package com.huangguo.pure;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 本地库：收藏 + 观看/阅读历史 + 点赞 + 已缓存剧集 + 我的评分。
 *
 * v3：支持混合类型（0=短剧视频，1=博客文章，2=专题）。
 * 表主键仍是 id，但存的是合成键 key = type*10_000_000 + 真实 id，
 * 避免不同类型的 id 撞车；type/slug 列用于「我的」页展示与跳转。
 * v4：点赞表 likes —— 站点对游客同样是本地点赞，登录后才归并，这里与之对齐。
 * v6：缓存表 cached（剧 → 已缓存集数集合，逗号分隔）、评分表 rating，
 *     fav 表加 seen_ep —— 收藏列表里「上次看过之后有没有更新」靠 ep_count 与 seen_ep 比较。
 */
public final class Store extends SQLiteOpenHelper {

    public static final int T_VIDEO = 0;
    public static final int T_POST = 1;
    public static final int T_TOPIC = 2;

    /** 点赞目标 kind：视频（剧+集）用 "video:<vid>"，评论用下面两个常量 */
    public static final String LIKE_VCOMMENT = "vcomment";
    public static final String LIKE_PCOMMENT = "pcomment";

    /** 视频点赞 kind：配合 ep 作为 likeKey(kind, ep) 的入参，落库键为 video:<vid>:<ep> */
    public static String videoLikeKind(long videoId) {
        return "video:" + videoId;
    }

    /** 规范的视频点赞主键：video:<vid>:<ep>（与站点 itemKey(videoId, ep) 对齐） */
    public static String videoLikeKey(long videoId, int ep) {
        return "video:" + videoId + ":" + Math.max(1, ep);
    }

    /** 从 likes.k 解析视频 id：兼容 video:117、video:117:3 与旧的 video:117:117，非法返回 null */
    public static Long videoIdFromLikeKey(String k) {
        if (k == null || !k.startsWith("video:")) return null;
        String rest = k.substring(6);
        int colon = rest.indexOf(':');
        String head = colon >= 0 ? rest.substring(0, colon) : rest;
        try {
            long v = Long.parseLong(head.trim());
            return v > 0 ? v : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 从 video:<vid>:<ep> 解析集号，缺省/非法回 1 */
    public static int episodeFromVideoLikeKey(String k) {
        if (k == null || !k.startsWith("video:")) return 1;
        String rest = k.substring(6);
        int colon = rest.indexOf(':');
        if (colon < 0 || colon + 1 >= rest.length()) return 1;
        try {
            int e = Integer.parseInt(rest.substring(colon + 1).trim());
            return e > 0 ? e : 1;
        } catch (Exception ex) {
            return 1;
        }
    }

    public static class History {
        public long id;
        public int type = T_VIDEO;
        public String slug = "";
        public String title = "";
        public String cover = "";
        public int ep = 1;
        public long positionMs;
        public long durationMs;
        public long updatedAt;
        public int epCount;

        public int percent() {
            if (durationMs <= 0) return 0;
            return (int) Math.min(100, positionMs * 100 / durationMs);
        }
    }

    /** 一部剧的缓存记录：eps 为已缓存的集数（升序） */
    public static class Cached {
        public long id;
        public String title = "";
        public String cover = "";
        public int epCount;
        public long updatedAt;
        /** 已缓存文件的字节总和（0 = 老记录还没记大小） */
        public long totalSize;
        public final Set<Integer> eps = new LinkedHashSet<>();

        public int count() {
            return eps.size();
        }

        /** "1, 2, 3 · 共 3 集" */
        public String epsText() {
            StringBuilder sb = new StringBuilder();
            int i = 0;
            for (Integer e : eps) {
                if (i > 0) sb.append(", ");
                sb.append(e);
                i++;
                if (i >= 8) {
                    sb.append("…");
                    break;
                }
            }
            return sb.toString();
        }
    }

    private static Store instance;

    public static synchronized Store get(Context c) {
        if (instance == null) instance = new Store(c.getApplicationContext());
        return instance;
    }

    private final Context appCtx;

    private Store(Context c) {
        super(c, "huangguo_local.db", null, 12);
        appCtx = c.getApplicationContext();
    }

    /** 校验缓存会 stat 文件、查 MediaStore，全部挪出主线程；单线程保证不会并发跑两遍 */
    private static final java.util.concurrent.ExecutorService IO =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "hg-store-verify");
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            });
    private static final android.os.Handler MAIN =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.util.concurrent.atomic.AtomicBoolean verifying =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * 后台校验缓存并回主线程回调；同一时刻只跑一份，重复调用直接忽略。
     * 界面可以先把列表画出来，几百毫秒后文件真丢了的条目自己消失。
     */
    public void verifyCacheFilesAsync(final Runnable onDone) {
        if (!verifying.compareAndSet(false, true)) return;
        IO.execute(() -> {
            try {
                verifyCacheFiles();
            } catch (Throwable ignored) {
            } finally {
                verifying.set(false);
            }
            if (onDone != null) MAIN.post(onDone);
        });
    }

    /**
     * 校验「离线缓存」是否还在：
     * 每集去本地文件表 / MediaStore 里确认文件存在，缺失的集从记录里剔掉；
     * 整部都没有文件了就删掉这条缓存记录。进入「我的」时自动跑一次。
     */
    public void verifyCacheFiles() {
        for (Cached c : cachedList()) {
            Set<Integer> alive = new LinkedHashSet<>();
            for (Integer ep : c.eps) {
                String uri = localFile(c.id, ep);
                if (uri == null || uri.isEmpty()) {
                    uri = MediaSave.findDownloaded(appCtx, c.title, "第" + ep + "集.mp4");
                }
                if (uri != null && !uri.isEmpty() && fileAlive(uri)) alive.add(ep);
            }
            if (alive.isEmpty()) {
                removeCached(c.id);
                continue;
            }
            if (alive.size() == c.eps.size()) continue;
            // 部分文件被外部删掉了：记录收缩到还剩的集
            ContentValues cv = new ContentValues();
            cv.put("eps", joinEps(alive));
            cv.put("ep_count", Math.max(alive.size(), c.epCount));
            cv.put("updated_at", System.currentTimeMillis());
            try {
                getWritableDatabase().update("cached", cv, "vid=?",
                        new String[]{String.valueOf(c.id)});
            } catch (Exception ignored) {
            }
            for (Integer ep : c.eps) {
                if (!alive.contains(ep)) {
                    try {
                        getWritableDatabase().delete("cached_file", "vid=? AND ep=?",
                                new String[]{String.valueOf(c.id), String.valueOf(ep)});
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    /** 清掉某一集的本地文件记录（文件被外部删了） */
    public void clearLocalFile(long videoId, int ep) {
        try {
            getWritableDatabase().delete("cached_file", "vid=? AND ep=?",
                    new String[]{String.valueOf(videoId), String.valueOf(ep)});
        } catch (Exception ignored) {
        }
    }

    /** 播放前探活：本地缓存文件还在不在 */
    public boolean isFileAlive(String uriOrPath) {
        return fileAlive(uriOrPath);
    }

    /**
     * content:// 走 resolver 探一次，绝对路径走 File.exists。
     *
     * 关键：MediaStore 里文件被外部删掉后，content:// 记录还在、openAssetFileDescriptor
     * 依然能成功打开，但长度是 0 / 读不出字节 —— 只看「fd != null」会把已经没了的
     * 缓存判断成还在，播放器于是指着空文件播，表现为黑屏。这里补长度与首字节校验。
     */
    private boolean fileAlive(String uriOrPath) {
        if (uriOrPath == null || uriOrPath.isEmpty()) return false;
        try {
            if (uriOrPath.startsWith("content://")) {
                android.net.Uri u = android.net.Uri.parse(uriOrPath);
                try (android.content.res.AssetFileDescriptor fd =
                             appCtx.getContentResolver().openAssetFileDescriptor(u, "r")) {
                    if (fd == null) return false;
                    long len = fd.getLength();
                    if (len == 0) return false;
                    if (len > 0) return true;
                    // 长度未知（-1）：实际读一个字节，能读到才算文件真的在
                    try (java.io.InputStream in = fd.createInputStream()) {
                        return in != null && in.read() != -1;
                    }
                }
            }
            java.io.File f = new java.io.File(uriOrPath);
            if (f.isFile() && f.length() > 0) return true;
            // "Download/Huangguo/xxx/第1集.mp4" 这类相对路径：Android 10+ 用 File 探不到，
            // 交给 MediaStore 查一次
            return MediaSave.exists(appCtx, uriOrPath);
        } catch (Exception e) {
            return false;
        }
    }

    /** 不同类型的 id 用不同命名空间，避免主键冲突 */
    private static long key(int type, long id) {
        return type * 10000000L + id;
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE fav (id INTEGER PRIMARY KEY, title TEXT, cover TEXT,"
                + " score REAL, ep_count INTEGER, finished INTEGER DEFAULT 0,"
                + " type INTEGER DEFAULT 0, slug TEXT DEFAULT '', updated_at INTEGER,"
                + " seen_ep INTEGER DEFAULT 0)");
        db.execSQL("CREATE TABLE history (id INTEGER PRIMARY KEY, title TEXT, cover TEXT,"
                + " ep INTEGER, position INTEGER, duration INTEGER, ep_count INTEGER,"
                + " type INTEGER DEFAULT 0, slug TEXT DEFAULT '', updated_at INTEGER)");
        // 点赞表：必须在 onCreate 里建 —— 全新安装直接以当前版本创建，不会走 onUpgrade
        db.execSQL("CREATE TABLE IF NOT EXISTS likes ("
                + "k TEXT PRIMARY KEY, updated_at INTEGER)");
        db.execSQL("CREATE TABLE IF NOT EXISTS cached ("
                + "vid INTEGER PRIMARY KEY, title TEXT, cover TEXT, eps TEXT,"
                + " ep_count INTEGER DEFAULT 0, updated_at INTEGER)");
        db.execSQL("CREATE TABLE IF NOT EXISTS rating ("
                + "vid INTEGER PRIMARY KEY, stars INTEGER, updated_at INTEGER)");
        // v7：详情快照（离线打开已缓存剧集时不用联网）
        db.execSQL("CREATE TABLE IF NOT EXISTS detail ("
                + "vid INTEGER PRIMARY KEY, json TEXT, updated_at INTEGER)");
        // v8：每集本地文件 uri（离线播放用）
        db.execSQL("CREATE TABLE IF NOT EXISTS cached_file ("
                + "vid INTEGER, ep INTEGER, uri TEXT, size INTEGER DEFAULT 0,"
                + " updated_at INTEGER, PRIMARY KEY(vid, ep))");
          createV10Tables(db);
        createV12Tables(db);
    }

    private static void createV12Tables(SQLiteDatabase db) {
        try {
            // v12：见过的剧名索引（含全拼/首字母），给本地拼音搜索用
            db.execSQL("CREATE TABLE IF NOT EXISTS video_index ("
                    + "vid INTEGER PRIMARY KEY, title TEXT, cover TEXT, score REAL,"
                    + " ep_count INTEGER DEFAULT 0, tags TEXT DEFAULT '', finished INTEGER DEFAULT 0,"
                    + " full TEXT DEFAULT '', initials TEXT DEFAULT '', updated_at INTEGER)");
        } catch (Exception ignored) {
        }
    }

    private static void createV10Tables(SQLiteDatabase db) {
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS fav_tomb ("
                    + "vid INTEGER PRIMARY KEY, deleted_at INTEGER)");
            db.execSQL("CREATE TABLE IF NOT EXISTS search_history ("
                    + "word TEXT PRIMARY KEY, updated_at INTEGER)");
            db.execSQL("CREATE TABLE IF NOT EXISTS follow_state ("
                    + "vid INTEGER PRIMARY KEY, notified_ep INTEGER DEFAULT 0,"
                    + " notified_fin INTEGER DEFAULT 0, updated_at INTEGER)");
            db.execSQL("CREATE TABLE IF NOT EXISTS tag_weight ("
                    + "tag TEXT PRIMARY KEY, weight REAL DEFAULT 0, updated_at INTEGER)");
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // v2：收藏多存一个「是否完结」，避免连载剧在列表里被写成「全 N 集」
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE fav ADD COLUMN finished INTEGER DEFAULT 0");
            } catch (Exception ignored) {
            }
        }
        // v3：混合收藏/历史（博客文章、专题）+ 专题 slug
        if (oldVersion < 3) {
            try {
                db.execSQL("ALTER TABLE fav ADD COLUMN type INTEGER DEFAULT 0");
            } catch (Exception ignored) {
            }
            try {
                db.execSQL("ALTER TABLE fav ADD COLUMN slug TEXT DEFAULT ''");
            } catch (Exception ignored) {
            }
            try {
                db.execSQL("ALTER TABLE history ADD COLUMN type INTEGER DEFAULT 0");
            } catch (Exception ignored) {
            }
            try {
                db.execSQL("ALTER TABLE history ADD COLUMN slug TEXT DEFAULT ''");
            } catch (Exception ignored) {
            }
        }
        // 全部用 ALTER 增量迁移，不 drop，收藏与历史数据保留
        // v4/v5：点赞表（IF NOT EXISTS 兼容已损坏的旧库）
        if (oldVersion < 5) {
            try {
                db.execSQL("CREATE TABLE IF NOT EXISTS likes ("
                        + "k TEXT PRIMARY KEY, updated_at INTEGER)");
            } catch (Exception ignored) {
            }
        }
        // v6：缓存记录 + 评分 + 收藏的「上次看到第几集」
        if (oldVersion < 6) {
            try {
                db.execSQL("ALTER TABLE fav ADD COLUMN seen_ep INTEGER DEFAULT 0");
            } catch (Exception ignored) {
            }
            try {
                db.execSQL("CREATE TABLE IF NOT EXISTS cached ("
                        + "vid INTEGER PRIMARY KEY, title TEXT, cover TEXT, eps TEXT,"
                        + " ep_count INTEGER DEFAULT 0, updated_at INTEGER)");
            } catch (Exception ignored) {
            }
            try {
                db.execSQL("CREATE TABLE IF NOT EXISTS rating ("
                        + "vid INTEGER PRIMARY KEY, stars INTEGER, updated_at INTEGER)");
            } catch (Exception ignored) {
            }
        }
        // v8：每集本地文件 uri
        if (oldVersion < 8) {
            try {
                db.execSQL("CREATE TABLE IF NOT EXISTS cached_file ("
                        + "vid INTEGER, ep INTEGER, uri TEXT, size INTEGER DEFAULT 0,"
                        + " updated_at INTEGER, PRIMARY KEY(vid, ep))");
            } catch (Exception ignored) {
            }
        }
        // v9：缓存文件大小（离线缓存列表显示「已缓存 70.1 MB」）
        if (oldVersion < 9) {
            try {
                db.execSQL("ALTER TABLE cached_file ADD COLUMN size INTEGER DEFAULT 0");
            } catch (Exception ignored) {
            }
        }
        // v7：详情快照表（老库增量建表，不 drop）
        if (oldVersion < 7) {
            try {
                db.execSQL("CREATE TABLE IF NOT EXISTS detail ("
                        + "vid INTEGER PRIMARY KEY, json TEXT, updated_at INTEGER)");
            } catch (Exception ignored) {
            }
        }
        if (oldVersion < 10) {
            createV10Tables(db);
        }
        // v11：修复 v1.3.x 把 videoId 当集号重复拼接产生的 "video:117:117" 脏键，
        // 并收编 v1.2.0 时期的 "videolike:<vid>:<ep>" 键，统一成 video:<vid>:<ep>
        if (oldVersion < 11) {
            migrateLegacyVideoLikes(db);
        }
        if (oldVersion < 12) {
            createV12Tables(db);
        }
    }

    private static void migrateLegacyVideoLikes(SQLiteDatabase db) {
        List<String> keys = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT k FROM likes WHERE k LIKE 'video:%' OR k LIKE 'videolike:%'", null)) {
            while (c.moveToNext()) keys.add(c.getString(0));
        } catch (Exception ignored) {
            return;
        }
        for (String k : keys) {
            if (k == null) continue;
            String target = null;
            long ts = System.currentTimeMillis();
            if (k.startsWith("videolike:")) {
                String rest = k.substring(10);
                int colon = rest.indexOf(':');
                try {
                    long vid = Long.parseLong(colon >= 0 ? rest.substring(0, colon) : rest);
                    int ep = colon >= 0 ? Integer.parseInt(rest.substring(colon + 1)) : 1;
                    if (vid > 0) target = videoLikeKey(vid, ep);
                } catch (Exception ignored) {
                }
            } else {
                Long vid = videoIdFromLikeKey(k);
                if (vid != null) {
                    String rest = k.substring(6);
                    String expectedBugSuffix = ":" + vid;
                    // v1.3.x 唯一写入形式就是 video:<vid>:<vid>，这里只迁移这一确定形态
                    if (rest.endsWith(expectedBugSuffix)
                            && rest.indexOf(':') == rest.lastIndexOf(':')) {
                        target = videoLikeKey(vid, 1);
                    } else if (rest.indexOf(':') < 0) {
                        target = videoLikeKey(vid, 1);
                    } else {
                        target = videoLikeKey(vid, episodeFromVideoLikeKey(k));
                    }
                }
            }
            if (target == null || target.equals(k)) continue;
            try (Cursor uc = db.rawQuery("SELECT updated_at FROM likes WHERE k=?",
                    new String[]{k})) {
                if (uc.moveToFirst()) ts = Math.max(1L, uc.getLong(0));
            } catch (Exception ignored) {
            }
            try {
                ContentValues cv = new ContentValues();
                cv.put("k", target);
                cv.put("updated_at", ts);
                db.insertWithOnConflict("likes", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
                db.delete("likes", "k=?", new String[]{k});
            } catch (Exception ignored) {
            }
        }
    }

    /** 存一份详情 JSON 快照：断网也能打开已缓存的剧集 */
    public void saveDetailSnapshot(long vid, String json) {
        if (vid <= 0 || json == null || json.isEmpty()) return;
        try {
            ContentValues cv = new ContentValues();
            cv.put("vid", vid);
            cv.put("json", json);
            cv.put("updated_at", System.currentTimeMillis());
            getWritableDatabase().insertWithOnConflict("detail", null, cv,
                    SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    /** 读详情快照；没有返回 null */
    public String detailSnapshot(long vid) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT json FROM detail WHERE vid=?", new String[]{String.valueOf(vid)})) {
            if (c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        }
        return null;
    }

    // ---------------------------------------------------------------- 点赞

    private static String likeKey(String kind, long id) {
        return kind + ":" + id;
    }

    /** 返回操作后的点赞状态 */
    public boolean toggleLike(String kind, long id) {
        String k = likeKey(kind, id);
        SQLiteDatabase db = getWritableDatabase();
        if (isLiked(kind, id)) {
            db.delete("likes", "k=?", new String[]{k});
            return false;
        }
        ContentValues cv = new ContentValues();
        cv.put("k", k);
        cv.put("updated_at", System.currentTimeMillis());
        db.insertWithOnConflict("likes", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        return true;
    }

    /** 本地已点赞的视频 id（按最近点赞时间倒序去重）：没登录 / 没网时「我的喜欢」也能看到 */
    public List<Long> likedVideoIds() {
        Set<Long> out = new LinkedHashSet<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT k FROM likes WHERE k LIKE 'video:%' ORDER BY updated_at DESC, rowid DESC", null)) {
            while (c.moveToNext()) {
                Long vid = videoIdFromLikeKey(c.getString(0));
                if (vid != null) out.add(vid);
            }
        } catch (Exception ignored) {
        }
        return new ArrayList<>(out);
    }

    public boolean isLiked(String kind, long id) {
        return isKeyLiked(likeKey(kind, id));
    }

    private boolean isKeyLiked(String key) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM likes WHERE k=?", new String[]{key})) {
            return c.moveToFirst();
        }
    }

    /** 指定「剧+集」是否已在本地喜欢 */
    public boolean isVideoLiked(long videoId, int ep) {
        if (videoId <= 0) return false;
        return isKeyLiked(videoLikeKey(videoId, ep));
    }

    /** 显式设置某剧某集的本地喜欢状态（不用 toggle，避免并发/切集后状态翻错） */
    public void setVideoLiked(long videoId, int ep, boolean on) {
        if (videoId <= 0) return;
        String key = videoLikeKey(videoId, ep);
        try {
            SQLiteDatabase db = getWritableDatabase();
            if (!on) {
                db.delete("likes", "k=?", new String[]{key});
                return;
            }
            ContentValues cv = new ContentValues();
            cv.put("k", key);
            cv.put("updated_at", System.currentTimeMillis());
            db.insertWithOnConflict("likes", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    /** 本地喜欢过某剧的所有集号（升序） */
    public List<Integer> likedEpisodesOf(long videoId) {
        Set<Integer> set = new java.util.TreeSet<>();
        if (videoId > 0) {
            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT k FROM likes WHERE k LIKE ?",
                    new String[]{"video:" + videoId + ":%"})) {
                while (c.moveToNext()) {
                    set.add(episodeFromVideoLikeKey(c.getString(0)));
                }
            } catch (Exception ignored) {
            }
        }
        return new ArrayList<>(set);
    }

    /** 删除某剧在本地的全部喜欢记录（所有集），返回删除条数 */
    public int removeVideoLike(long videoId) {
        if (videoId <= 0) return 0;
        try {
            return getWritableDatabase().delete("likes", "k LIKE ? OR k=?",
                    new String[]{"video:" + videoId + ":%", "video:" + videoId});
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- 收藏

    public boolean isFavorite(int type, long id) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM fav WHERE id=?", new String[]{String.valueOf(key(type, id))})) {
            return c.moveToFirst();
        }
    }

    /** 返回操作后的收藏状态 */
    public boolean toggleFavorite(Models.Video v) {
        SQLiteDatabase db = getWritableDatabase();
        long k = key(T_VIDEO, v.id);
        if (isFavorite(T_VIDEO, v.id)) {
            db.delete("fav", "id=?", new String[]{String.valueOf(k)});
            markFavTomb(v.id);
            return false;
        }
        clearFavTomb(v.id);
        ContentValues cv = new ContentValues();
        cv.put("id", k);
        cv.put("title", v.title);
        cv.put("cover", v.cover);
        cv.put("score", v.score);
        cv.put("ep_count", v.epCount);
        cv.put("finished", v.finished ? 1 : 0);
        cv.put("type", T_VIDEO);
        cv.put("slug", "");
        cv.put("seen_ep", v.epCount);   // 收藏那一刻的集数即「已看过」的基线
        cv.put("updated_at", System.currentTimeMillis());
        db.insertWithOnConflict("fav", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        return true;
    }

    /** 博客文章 / 专题收藏：返回操作后的收藏状态 */
    public boolean toggleItem(int type, long id, String title, String cover, String slug) {
        SQLiteDatabase db = getWritableDatabase();
        long k = key(type, id);
        if (isFavorite(type, id)) {
            db.delete("fav", "id=?", new String[]{String.valueOf(k)});
            return false;
        }
        ContentValues cv = new ContentValues();
        cv.put("id", k);
        cv.put("title", title);
        cv.put("cover", cover);
        cv.put("score", 0);
        cv.put("ep_count", 0);
        cv.put("finished", 1);
        cv.put("type", type);
        cv.put("slug", slug == null ? "" : slug);
        cv.put("seen_ep", 0);
        cv.put("updated_at", System.currentTimeMillis());
        db.insertWithOnConflict("fav", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        return true;
    }

    /** 混合收藏列表：Models.Video / Models.Post / Models.Topic */
    public List<Object> favorites() {
        List<Object> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,title,cover,score,ep_count,finished,type,slug,seen_ep"
                        + " FROM fav ORDER BY updated_at DESC", null)) {
            while (c.moveToNext()) {
                int type = c.getInt(6);
                String slug = c.getString(7) == null ? "" : c.getString(7);
                long realId = c.getLong(0) - type * 10000000L;
                if (type == T_POST) {
                    Models.Post p = new Models.Post();
                    p.id = realId;
                    p.title = c.getString(1);
                    p.cover = c.getString(2);
                    out.add(p);
                } else if (type == T_TOPIC) {
                    Models.Topic t = new Models.Topic();
                    t.id = realId;
                    t.slug = slug;
                    t.title = c.getString(1);
                    t.cover = c.getString(2);
                    out.add(t);
                } else {
                    Models.Video v = new Models.Video();
                    v.id = realId;
                    v.title = c.getString(1);
                    v.cover = c.getString(2);
                    v.score = c.getDouble(3);
                    v.epCount = c.getInt(4);
                    v.finished = c.getInt(5) == 1;
                    v.seenEp = c.getInt(8);
                    out.add(v);
                }
            }
        }
        return out;
    }

    /** 详情页看到最新集数后：把收藏里的 ep_count 刷新，并推进 seen_ep（看过即不再提示更新） */
    public void refreshFavoriteEpCount(long videoId, int epCount, boolean markSeen) {
        if (epCount <= 0) return;
        ContentValues cv = new ContentValues();
        cv.put("ep_count", epCount);
        if (markSeen) cv.put("seen_ep", epCount);
        try {
            getWritableDatabase().update("fav", cv, "id=?",
                    new String[]{String.valueOf(key(T_VIDEO, videoId))});
        } catch (Exception ignored) {
        }
    }

    public void removeFavorite(int type, long id) {
        getWritableDatabase().delete("fav", "id=?",
                new String[]{String.valueOf(key(type, id))});
        if (type == T_VIDEO) markFavTomb(id);
    }

    /** 收藏删除墓碑：云同步开启时用来向服务端推「取消收藏」，避免拉回云端旧收藏复活 */
    public void markFavTomb(long vid) {
        if (vid <= 0) return;
        try {
            ContentValues cv = new ContentValues();
            cv.put("vid", vid);
            cv.put("deleted_at", System.currentTimeMillis());
            getWritableDatabase().insertWithOnConflict("fav_tomb", null, cv,
                    SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    public void clearFavTomb(long vid) {
        try {
            getWritableDatabase().delete("fav_tomb", "vid=?",
                    new String[]{String.valueOf(vid)});
        } catch (Exception ignored) {
        }
    }

    public Set<Long> tombstoneIds() {
        Set<Long> out = new LinkedHashSet<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT vid FROM fav_tomb", null)) {
            while (c.moveToNext()) out.add(c.getLong(0));
        } catch (Exception ignored) {
        }
        return out;
    }

    /** 合并远端收藏到本地（不做 toggle，幂等；清掉墓碑） */
    public void addFavoriteLocal(Models.Video v, int seenEp) {
        if (v == null || v.id <= 0) return;
        clearFavTomb(v.id);
        ContentValues cv = new ContentValues();
        cv.put("id", key(T_VIDEO, v.id));
        cv.put("title", v.title == null ? "" : v.title);
        cv.put("cover", v.cover == null ? "" : v.cover);
        cv.put("score", v.score);
        cv.put("ep_count", v.epCount);
        cv.put("finished", v.finished ? 1 : 0);
        cv.put("type", T_VIDEO);
        cv.put("slug", "");
        cv.put("seen_ep", seenEp > 0 ? seenEp : v.seenEp);
        cv.put("updated_at", System.currentTimeMillis());
        try {
            getWritableDatabase().insertWithOnConflict("fav", null, cv,
                    SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- 搜索历史

    public void addSearchHistory(String word) {
        if (word == null) return;
        word = word.trim();
        if (word.isEmpty()) return;
        ContentValues cv = new ContentValues();
        cv.put("word", word);
        cv.put("updated_at", System.currentTimeMillis());
        try {
            getWritableDatabase().insertWithOnConflict("search_history", null, cv,
                    SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    public List<String> searchHistory(int limit) {
        List<String> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT word FROM search_history ORDER BY updated_at DESC LIMIT ?",
                new String[]{String.valueOf(Math.max(1, limit))})) {
            while (c.moveToNext()) out.add(c.getString(0));
        } catch (Exception ignored) {
        }
        return out;
    }

    public void deleteSearchHistory(String word) {
        try {
            getWritableDatabase().delete("search_history", "word=?", new String[]{word});
        } catch (Exception ignored) {
        }
    }

    public void clearSearchHistory() {
        try {
            getWritableDatabase().delete("search_history", null, null);
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- 追更通知状态

    /** 返回 {notified_ep, notified_fin}，无记录返回 null */
    public long[] followNotified(long vid) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT notified_ep, notified_fin FROM follow_state WHERE vid=?",
                new String[]{String.valueOf(vid)})) {
            if (c.moveToFirst()) return new long[]{c.getLong(0), c.getLong(1)};
        } catch (Exception ignored) {
        }
        return null;
    }

    public void setFollowNotified(long vid, long notifiedEp, boolean notifiedFin) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("vid", vid);
            cv.put("notified_ep", notifiedEp);
            cv.put("notified_fin", notifiedFin ? 1 : 0);
            cv.put("updated_at", System.currentTimeMillis());
            getWritableDatabase().insertWithOnConflict("follow_state", null, cv,
                    SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- 口味标签权重

    public void addTagWeight(String tag, float delta) {
        if (tag == null || tag.isEmpty() || Math.abs(delta) < 0.001f) return;
        SQLiteDatabase db = getWritableDatabase();
        float cur = 0f;
        boolean found = false;
        try (Cursor c = db.rawQuery("SELECT weight FROM tag_weight WHERE tag=?",
                new String[]{tag})) {
            if (c.moveToFirst()) {
                cur = c.getFloat(0);
                found = true;
            }
        } catch (Exception ignored) {
        }
        ContentValues cv = new ContentValues();
        cv.put("tag", tag);
        cv.put("weight", Math.max(-20f, Math.min(500f, cur + delta)));
        cv.put("updated_at", System.currentTimeMillis());
        try {
            db.insertWithOnConflict("tag_weight", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    /** 按权重从高到低返回标签名 */
    public List<String> topTags(int limit) {
        List<String> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT tag FROM tag_weight WHERE weight>0 ORDER BY weight DESC LIMIT ?",
                new String[]{String.valueOf(Math.max(1, limit * 3))})) {
            while (c.moveToNext()) {
                String t = c.getString(0);
                if (t != null && t.length() >= 2 && !out.contains(t)) out.add(t);
                if (out.size() >= limit) break;
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public java.util.Map<Long, Integer> ratingsMap() {
        java.util.Map<Long, Integer> out = new java.util.LinkedHashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT vid, stars FROM rating", null)) {
            while (c.moveToNext()) out.put(c.getLong(0), c.getInt(1));
        } catch (Exception ignored) {
        }
        return out;
    }

    public Set<Long> historyIds() {
        Set<Long> out = new LinkedHashSet<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id FROM history WHERE type=0", null)) {
            while (c.moveToNext()) out.add(c.getLong(0));
        } catch (Exception ignored) {
        }
        return out;
    }

    /** 云端找回历史合并：只补没有或比本地更靠后的记录，绝不把本地进度往回倒 */
    public boolean mergeHistoryItem(long videoId, String title, String cover, int ep,
                                    long positionMs, long durationMs, int epCount) {
        if (videoId <= 0) return false;
        History local = historyOf(videoId);
        if (local != null && !(ep > local.ep
                || (ep == local.ep && positionMs > local.positionMs + 2000L))) {
            return false;
        }
        if (title == null || title.isEmpty()) title = local != null ? local.title : "";
        if (cover == null || cover.isEmpty()) cover = local != null ? local.cover : "";
        if (epCount <= 0) epCount = local != null ? local.epCount : 0;
        if (positionMs <= 0 && local != null && ep == local.ep) positionMs = local.positionMs;
        if (durationMs <= 0 && local != null) durationMs = local.durationMs;
        recordHistory(videoId, title, cover, Math.max(1, ep),
                Math.max(0L, positionMs), durationMs, epCount);
        return true;
    }

    // ---------------------------------------------------------------- 评分

    /** 我的评分（0 = 未评分） */
    public int ratingOf(long videoId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT stars FROM rating WHERE vid=?",
                new String[]{String.valueOf(videoId)})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    public void setRating(long videoId, int stars) {
        ContentValues cv = new ContentValues();
        cv.put("vid", videoId);
        cv.put("stars", Math.max(0, Math.min(5, stars)));
        cv.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("rating", null, cv,
                SQLiteDatabase.CONFLICT_REPLACE);
    }

    // ---------------------------------------------------------------- 缓存

    /** 一集缓存完成：并入这部剧的集数集合 */
    public void cacheEpisode(long videoId, String title, String cover, int ep, int epCount) {
        if (videoId <= 0 || ep <= 0) return;
        Set<Integer> eps = cachedEps(videoId);
        eps.add(ep);
        ContentValues cv = new ContentValues();
        cv.put("vid", videoId);
        cv.put("title", title);
        cv.put("cover", cover);
        cv.put("eps", joinEps(eps));
        cv.put("ep_count", epCount);
        cv.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("cached", null, cv,
                SQLiteDatabase.CONFLICT_REPLACE);
    }

    /**
     * 用本地缓存记录拼一份最小详情（断网兜底）：
     * 有快照走快照，没有快照时至少能打开详情页看到剧名 + 已缓存集数。
     */
    public Models.Detail offlineDetail(long videoId) {
        Set<Integer> eps = cachedEps(videoId);
        if (eps.isEmpty()) return null;
        Models.Detail d = new Models.Detail();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT title, cover, ep_count FROM cached WHERE vid=?",
                new String[]{String.valueOf(videoId)})) {
            if (c.moveToFirst()) {
                d.info.id = videoId;
                d.info.title = c.getString(0) == null ? "" : c.getString(0);
                d.info.cover = c.getString(1) == null ? "" : c.getString(1);
                d.info.epCount = Math.max(c.getInt(2), eps.size());
            }
        } catch (Exception ignored) {
        }
        if (d.info.title.isEmpty()) d.info.title = "已缓存剧集";
        for (Integer e : eps) {
            Models.Episode ep = new Models.Episode();
            ep.ep = e;
            ep.title = "第" + e + "集";
            d.episodes.add(ep);
        }
        return d;
    }

    /** 记录某集下载后的本地 uri（离线播放直接用它） */
    public void saveLocalFile(long videoId, int ep, String uri) {
        saveLocalFile(videoId, ep, uri, 0L);
    }

    /** 记录本地 uri + 文件大小；size &lt;= 0 时保留原值 */
    public void saveLocalFile(long videoId, int ep, String uri, long size) {
        if (videoId <= 0 || ep <= 0 || uri == null || uri.isEmpty()) return;
        try {
            ContentValues cv = new ContentValues();
            cv.put("vid", videoId);
            cv.put("ep", ep);
            cv.put("uri", uri);
            if (size > 0) cv.put("size", size);
            cv.put("updated_at", System.currentTimeMillis());
            getWritableDatabase().insertWithOnConflict("cached_file", null, cv,
                    SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    /** 某集缓存文件大小；没有返回 0 */
    public long localSize(long videoId, int ep) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT size FROM cached_file WHERE vid=? AND ep=?",
                new String[]{String.valueOf(videoId), String.valueOf(ep)})) {
            if (c.moveToFirst()) return c.getLong(0);
        } catch (Exception ignored) {
        }
        return 0L;
    }

    /** 这部剧已缓存文件的总大小 */
    public long cachedTotalSize(long videoId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT SUM(size) FROM cached_file WHERE vid=?",
                new String[]{String.valueOf(videoId)})) {
            if (c.moveToFirst()) return c.getLong(0);
        } catch (Exception ignored) {
        }
        return 0L;
    }

    /** 某集的本地文件 uri；没有返回 null */
    public String localFile(long videoId, int ep) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT uri FROM cached_file WHERE vid=? AND ep=?",
                new String[]{String.valueOf(videoId), String.valueOf(ep)})) {
            if (c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        }
        return null;
    }

    public Set<Integer> cachedEps(long videoId) {
        Set<Integer> out = new LinkedHashSet<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT eps FROM cached WHERE vid=?",
                new String[]{String.valueOf(videoId)})) {
            if (c.moveToFirst()) out.addAll(splitEps(c.getString(0)));
        }
        return out;
    }

    public boolean isEpCached(long videoId, int ep) {
        return cachedEps(videoId).contains(ep);
    }

    public void removeCached(long videoId) {
        getWritableDatabase().delete("cached", "vid=?",
                new String[]{String.valueOf(videoId)});
    }

    /** 只删某几集的缓存记录（cached_file + cached.eps），集数删空则整条记录移除 */
    public void removeCachedEpisodes(long videoId, java.util.Collection<Integer> eps) {
        if (videoId <= 0 || eps == null || eps.isEmpty()) return;
        Set<Integer> left = cachedEps(videoId);
        left.removeAll(eps);
        SQLiteDatabase db = getWritableDatabase();
        for (Integer e : eps) {
            try {
                db.delete("cached_file", "vid=? AND ep=?",
                        new String[]{String.valueOf(videoId), String.valueOf(e)});
            } catch (Exception ignored) {
            }
        }
        if (left.isEmpty()) {
            db.delete("cached", "vid=?", new String[]{String.valueOf(videoId)});
            return;
        }
        try {
            ContentValues cv = new ContentValues();
            cv.put("eps", joinEps(left));
            cv.put("updated_at", System.currentTimeMillis());
            db.update("cached", cv, "vid=?", new String[]{String.valueOf(videoId)});
        } catch (Exception ignored) {
        }
    }

    /** 已缓存剧集列表（新的在前） */
    public List<Cached> cachedList() {
        List<Cached> out = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT vid,title,cover,eps,ep_count,updated_at FROM cached"
                        + " ORDER BY updated_at DESC", null)) {
            while (c.moveToNext()) {
                Cached k = new Cached();
                k.id = c.getLong(0);
                k.title = c.getString(1);
                k.cover = c.getString(2);
                k.eps.addAll(splitEps(c.getString(3)));
                k.epCount = c.getInt(4);
                k.updatedAt = c.getLong(5);
                k.totalSize = cachedTotalSize(k.id);
                if (!k.eps.isEmpty()) {
                    out.add(k);
                    seen.add(k.id);
                }
            }
        }
        // cached_file 里有文件、cached 表却缺记录的（老版本删记录没删文件、或迁移中断）：
        // 用文件表补一条，列表里不会凭空少一部剧
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT vid, GROUP_CONCAT(ep), SUM(size), MAX(updated_at)"
                        + " FROM cached_file GROUP BY vid", null)) {
            while (c.moveToNext()) {
                long vid = c.getLong(0);
                if (seen.contains(vid)) continue;
                Cached k = new Cached();
                k.id = vid;
                k.eps.addAll(splitEps(c.getString(1)));
                k.totalSize = c.getLong(2);
                k.updatedAt = c.getLong(3);
                if (k.eps.isEmpty()) continue;
                // 标题 / 封面从观看历史里补
                try (Cursor h = getReadableDatabase().rawQuery(
                        "SELECT title,cover,ep_count FROM history WHERE id=?",
                        new String[]{String.valueOf(key(T_VIDEO, vid))})) {
                    if (h.moveToFirst()) {
                        k.title = h.getString(0) == null ? "" : h.getString(0);
                        k.cover = h.getString(1) == null ? "" : h.getString(1);
                        k.epCount = h.getInt(2);
                    }
                } catch (Exception ignored) {
                }
                if (k.title == null || k.title.isEmpty()) k.title = "已缓存剧集";
                out.add(k);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static String joinEps(Set<Integer> eps) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (Integer e : eps) {
            if (i++ > 0) sb.append(',');
            sb.append(e);
        }
        return sb.toString();
    }

    private static Set<Integer> splitEps(String s) {
        Set<Integer> out = new LinkedHashSet<>();
        if (s == null || s.isEmpty()) return out;
        for (String part : s.split(",")) {
            try {
                out.add(Integer.parseInt(part.trim()));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- 历史

    public void recordHistory(long id, String title, String cover, int ep,
                              long positionMs, long durationMs, int epCount) {
        record(T_VIDEO, id, "", title, cover, ep, positionMs, durationMs, epCount);
        // 看过第 ep 集：seen_ep 推进到「看过的最大集数」，ep_count 刷新为最新集数
        if (epCount > 0) markWatchedEp(id, ep, epCount);
    }

    /**
     * 详情页「看过」：进过详情就落一条观看历史，但不覆盖已有的播放进度。
     * 已有记录只刷新标题 / 封面 / 总集数并把时间顶到最前；没有记录则按第 1 集 0 秒插入。
     */
    public void touchHistory(long id, String title, String cover, int epCount) {
        if (id <= 0) return;
        History last = historyOf(id);
        if (last == null) {
            recordHistory(id, title == null ? "" : title, cover == null ? "" : cover,
                    1, 0L, 0L, epCount);
            return;
        }
        if (title == null || title.isEmpty()) title = last.title;
        if (cover == null || cover.isEmpty()) cover = last.cover;
        if (epCount <= 0) epCount = last.epCount;
        recordHistory(id, title, cover, Math.max(1, last.ep), last.positionMs,
                last.durationMs, epCount);
    }

    /** 记录「看过第几集」：收藏列表的「有更新」角标 = ep_count > seen_ep */
    public void markWatchedEp(long videoId, int ep, int epCount) {
        if (videoId <= 0) return;
        int seen;
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT seen_ep FROM fav WHERE id=?",
                new String[]{String.valueOf(key(T_VIDEO, videoId))})) {
            if (!c.moveToFirst()) return;   // 没收藏就不用维护角标
            seen = c.getInt(0);
        }
        ContentValues cv = new ContentValues();
        cv.put("seen_ep", Math.max(seen, ep));
        if (epCount > 0) cv.put("ep_count", epCount);
        try {
            getWritableDatabase().update("fav", cv, "id=?",
                    new String[]{String.valueOf(key(T_VIDEO, videoId))});
        } catch (Exception ignored) {
        }
    }

    /** 博客 / 专题阅读记录：无进度、无集数 */
    public void recordRead(int type, long id, String slug, String title, String cover) {
        record(type, id, slug, title, cover, 0, 0L, 0L, 0);
    }

    private void record(int type, long id, String slug, String title, String cover,
                        int ep, long positionMs, long durationMs, int epCount) {
        if (id <= 0) return;
        ContentValues cv = new ContentValues();
        cv.put("id", key(type, id));
        cv.put("title", title);
        cv.put("cover", cover);
        cv.put("ep", ep);
        cv.put("position", positionMs);
        cv.put("duration", durationMs);
        cv.put("ep_count", epCount);
        cv.put("type", type);
        cv.put("slug", slug == null ? "" : slug);
        cv.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("history", null, cv,
                SQLiteDatabase.CONFLICT_REPLACE);
    }

    /** 短剧视频的进度记录（续播用） */
    public History historyOf(long videoId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,title,cover,ep,position,duration,ep_count,updated_at,type,slug"
                        + " FROM history WHERE id=?",
                new String[]{String.valueOf(key(T_VIDEO, videoId))})) {
            if (!c.moveToFirst()) return null;
            return read(c, videoId);
        }
    }

    public List<History> history() {
        List<History> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,title,cover,ep,position,duration,ep_count,updated_at,type,slug"
                        + " FROM history ORDER BY updated_at DESC LIMIT 200", null)) {
            while (c.moveToNext()) {
                int type = c.getInt(8);
                out.add(read(c, c.getLong(0) - type * 10000000L));
            }
        }
        return out;
    }

    private static History read(Cursor c, long realId) {
        History h = new History();
        h.id = realId;
        h.title = c.getString(1);
        h.cover = c.getString(2);
        h.ep = c.getInt(3);
        h.positionMs = c.getLong(4);
        h.durationMs = c.getLong(5);
        h.epCount = c.getInt(6);
        h.updatedAt = c.getLong(7);
        h.type = c.getInt(8);
        h.slug = c.getString(9) == null ? "" : c.getString(9);
        return h;
    }

    public void deleteHistory(int type, long id) {
        getWritableDatabase().delete("history", "id=?",
                new String[]{String.valueOf(key(type, id))});
    }

    public void clearHistory() {
        getWritableDatabase().delete("history", null, null);
    }

    // ---------------------------------------------------------------- 本地拼音索引

    private static final java.util.concurrent.ExecutorService INDEX_POOL =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    /** 把见过的剧名写进本地拼音索引（后台单线程，不卡列表滚动）；同一部剧更新封面/评分 */
    public void rememberVideos(List<Models.Video> list) {
        if (list == null || list.isEmpty()) return;
        final List<Models.Video> copy = new ArrayList<>(list);
        try {
            INDEX_POOL.execute(() -> rememberVideosBlocking(copy));
        } catch (Exception ignored) {
        }
    }

    private void rememberVideosBlocking(List<Models.Video> list) {
        if (list == null || list.isEmpty()) return;
        boolean py = Pinyin.available();
        try {
            SQLiteDatabase db = getWritableDatabase();
            long now = System.currentTimeMillis();
            db.beginTransaction();
            try {
                for (Models.Video v : list) {
                    if (v == null || v.id <= 0 || v.title == null || v.title.isEmpty()) continue;
                    ContentValues cv = new ContentValues();
                    cv.put("vid", v.id);
                    cv.put("title", v.title);
                    cv.put("cover", v.cover == null ? "" : v.cover);
                    cv.put("score", v.score);
                    cv.put("ep_count", v.epCount);
                    cv.put("tags", v.tags == null ? "" : v.tags);
                    cv.put("finished", v.finished ? 1 : 0);
                    cv.put("full", py ? Pinyin.full(v.title) : "");
                    cv.put("initials", py ? Pinyin.initials(v.title) : "");
                    cv.put("updated_at", now);
                    db.insertWithOnConflict("video_index", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * 拼音本地检索：先查「见过的剧名索引」，再合并收藏 / 观看历史 / 离线缓存里
     * 还没进索引的老数据；只接受纯字母数字的查询，中文查询仍走服务端。
     */
    public List<Models.Video> searchLocalByPinyin(String query) {
        List<Models.Video> out = new ArrayList<>();
        if (query == null || query.trim().isEmpty()) return out;
        String q = query.trim();
        if (!Pinyin.isLatinQuery(q)) return out;
        Set<Long> ids = new LinkedHashSet<>();

        if (Pinyin.available()) {
            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT vid,title,cover,score,ep_count,tags,finished,full,initials"
                            + " FROM video_index ORDER BY updated_at DESC LIMIT 500", null)) {
                while (c.moveToNext() && out.size() < 30) {
                    String title = c.getString(1);
                    if (title == null || title.isEmpty()) continue;
                    String full = c.getString(7) == null ? "" : c.getString(7);
                    String ini = c.getString(8) == null ? "" : c.getString(8);
                    if (!Pinyin.matchesForms(title.toLowerCase(java.util.Locale.US), full, ini, q)) continue;
                    Models.Video v = new Models.Video();
                    v.id = c.getLong(0);
                    v.title = title;
                    v.cover = c.getString(2) == null ? "" : c.getString(2);
                    v.score = c.getDouble(3);
                    v.epCount = c.getInt(4);
                    v.tags = c.getString(5) == null ? "" : c.getString(5);
                    v.finished = c.getInt(6) != 0;
                    if (v.id > 0 && ids.add(v.id)) out.add(v);
                }
            } catch (Exception ignored) {
            }
        }
        try {
            for (Object o : favorites()) {
                if (out.size() >= 30) break;
                if (!(o instanceof Models.Video)) continue;
                Models.Video v = (Models.Video) o;
                if (v.id > 0 && !ids.contains(v.id) && Pinyin.matchesTitle(v.title, q)
                        && ids.add(v.id)) {
                    out.add(v);
                }
            }
        } catch (Exception ignored) {
        }
        try {
            for (History h : history()) {
                if (out.size() >= 30) break;
                if (h == null || h.type != T_VIDEO || h.id <= 0 || ids.contains(h.id)) continue;
                if (!Pinyin.matchesTitle(h.title, q) || !ids.add(h.id)) continue;
                Models.Video v = new Models.Video();
                v.id = h.id;
                v.title = h.title == null ? "" : h.title;
                v.cover = h.cover == null ? "" : h.cover;
                v.epCount = h.epCount;
                out.add(v);
            }
        } catch (Exception ignored) {
        }
        try {
            for (Cached k : cachedList()) {
                if (out.size() >= 30) break;
                if (k == null || k.id <= 0 || ids.contains(k.id)) continue;
                if (!Pinyin.matchesTitle(k.title, q) || !ids.add(k.id)) continue;
                Models.Video v = new Models.Video();
                v.id = k.id;
                v.title = k.title == null ? "" : k.title;
                v.cover = k.cover == null ? "" : k.cover;
                v.epCount = k.epCount;
                out.add(v);
            }
        } catch (Exception ignored) {
        }
        return out;
    }
}
