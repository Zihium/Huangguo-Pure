package com.huangguo.pure;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 云端同步（全部带独立开关，默认关闭，关闭时严格纯本地）：
 *  - 收藏同步：本地收藏推 true、取消推 false（带本地删除墓碑，拉取合并不复活已删项）；
 *  - 观看历史同步：播放进度推 pushHistory、手动「从云端找回」拉取合并（绝不把本地更靠后的进度往回倒）、
 *    本地删除历史时若开关开启则同步调 deleteHistory。
 */
public final class Sync {

    private static volatile boolean dirty = true;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Long, Long> LAST_PUSH = new ConcurrentHashMap<>();
    private static Runnable pendingPush;
    private static final Object PUSH_LOCK = new Object();

    public interface CountCb {
        void ok(int mergedCount);

        void err(String msg);
    }

    private Sync() {
    }

    public static void markDirty() {
        dirty = true;
    }

    public static void pushIfDirty(Context c) {
        if (!dirty || c == null) return;
        if (!AppPrefs.cloudFav(c) || !Auth.loggedIn()) return;
        push(c);
    }

    /** 本地收藏变动后调用：开关打开且已登录才防抖推送 */
    public static void schedulePush(Context c) {
        if (c == null || !AppPrefs.cloudFav(c) || !Auth.loggedIn()) return;
        dirty = true;
        final Context app = c.getApplicationContext();
        synchronized (PUSH_LOCK) {
            if (pendingPush != null) MAIN.removeCallbacks(pendingPush);
            pendingPush = () -> {
                synchronized (PUSH_LOCK) {
                    pendingPush = null;
                }
                push(app);
            };
            MAIN.postDelayed(pendingPush, 1500L);
        }
    }

    /** 双向推送：本地收藏推 true，删除墓碑推 false */
    public static void push(Context c) {
        if (c == null || !AppPrefs.cloudFav(c) || !Auth.loggedIn()) return;
        final Context app = c.getApplicationContext();
        final List<Object> favs = Store.get(app).favorites();
        final Set<Long> tombs = Store.get(app).tombstoneIds();
        dirty = false;
        final int[] failed = {0};

        for (Object o : favs) {
            if (!(o instanceof Models.Video)) continue;
            final long vid = ((Models.Video) o).id;
            if (vid <= 0) continue;
            Api.collectVideo(vid, true, new Api.Cb<JSONObject>() {
                @Override
                public void ok(JSONObject data) {
                    Auth.setSyncedAt(app, System.currentTimeMillis());
                }

                @Override
                public void err(String msg) {
                    failed[0]++;
                    dirty = true;
                }
            });
        }
        for (Long tv : tombs) {
            if (tv == null || tv <= 0) continue;
            Api.collectVideo(tv, false, new Api.Cb<JSONObject>() {
                @Override
                public void ok(JSONObject data) {
                    Auth.setSyncedAt(app, System.currentTimeMillis());
                }

                @Override
                public void err(String msg) {
                    failed[0]++;
                    dirty = true;
                }
            });
        }
    }

    /** 单个收藏动作直接同步（开关关闭或没登录直接跳过） */
    public static void pushOneFav(Context c, long vid, boolean on) {
        if (c == null || vid <= 0 || !AppPrefs.cloudFav(c) || !Auth.loggedIn()) return;
        Api.collectVideo(vid, on, new Api.Cb<JSONObject>() {
            @Override
            public void ok(JSONObject data) {
            }

            @Override
            public void err(String msg) {
                dirty = true;
            }
        });
    }

    // ---------------------------------------------------------------- 云端观看历史

    public static void pushHistory(Context c, long videoId, int ep, int totalEp,
                                   long posMs, long durMs, boolean force) {
        if (c == null || videoId <= 0 || !AppPrefs.cloudHistory(c) || !Auth.loggedIn()) return;
        long now = System.currentTimeMillis();
        if (!force) {
            Long last = LAST_PUSH.get(videoId);
            if (last != null && now - last < 12000L) return;
        }
        LAST_PUSH.put(videoId, now);
        Api.pushHistory(videoId, ep, totalEp, posMs, durMs);
    }

    public static void deleteHistoryIfEnabled(Context c, long videoId) {
        if (c == null || videoId <= 0 || !AppPrefs.cloudHistory(c) || !Auth.loggedIn()) return;
        Api.deleteHistory(videoId, new Api.Cb<JSONObject>() {
            @Override
            public void ok(JSONObject data) {
            }

            @Override
            public void err(String msg) {
            }
        });
    }

    /** 手动从云端找回历史：拉取最多 10 页与本地按进度合并，返回合并/新增条数 */
    public static void restoreHistory(Context c, final CountCb cb) {
        if (c == null || !Auth.loggedIn()) {
            cb.err("请先登录账号后再从云端找回");
            return;
        }
        final Context app = c.getApplicationContext();
        final List<Models.HistoryItem> all = new java.util.ArrayList<>();
        fetchHistoryPage(app, 1, 10, all, cb, false);
    }

    private static void fetchHistoryPage(final Context app, final int page, final int maxPages,
                                          final List<Models.HistoryItem> all,
                                          final CountCb cb, final boolean retried) {
        Api.cloudHistory(page, new Api.Cb<Models.HistoryPage>() {
            @Override
            public void ok(Models.HistoryPage hp) {
                if (hp == null) {
                    cb.err("云端历史返回为空");
                    return;
                }
                all.addAll(hp.items);
                int last = Math.min(maxPages, Math.max(1, hp.pages));
                if (page < last && !hp.items.isEmpty()) {
                    fetchHistoryPage(app, page + 1, maxPages, all, cb, false);
                    return;
                }
                int merged = 0;
                Store st = Store.get(app);
                for (Models.HistoryItem h : all) {
                    if (h.videoId <= 0) continue;
                    if (st.mergeHistoryItem(h.videoId, h.title, h.cover, Math.max(1, h.lastEp),
                            h.positionMs, h.durationMs, h.totalEp)) {
                        merged++;
                    }
                }
                cb.ok(merged);
            }

            @Override
            public void err(String msg) {
                // 偶发网络波动：当前页重试一次；已有页数据先合并返回
                if (!retried) {
                    fetchHistoryPage(app, page, maxPages, all, cb, true);
                    return;
                }
                if (!all.isEmpty()) {
                    int merged = 0;
                    Store st = Store.get(app);
                    for (Models.HistoryItem h : all) {
                        if (h.videoId <= 0) continue;
                        if (st.mergeHistoryItem(h.videoId, h.title, h.cover,
                                Math.max(1, h.lastEp), h.positionMs, h.durationMs, h.totalEp)) {
                            merged++;
                        }
                    }
                    cb.ok(merged);
                } else {
                    cb.err(msg == null || msg.isEmpty() ? "云端历史拉取失败" : msg);
                }
            }
        });
    }

    public static JSONArray favoritesJson(Context c) {
        JSONArray arr = new JSONArray();
        try {
            List<Object> list = Store.get(c).favorites();
            for (Object o : list) {
                JSONObject j = new JSONObject();
                if (o instanceof Models.Video) {
                    Models.Video v = (Models.Video) o;
                    j.put("type", Store.T_VIDEO);
                    j.put("id", v.id);
                    j.put("title", v.title);
                    j.put("cover", v.cover);
                    j.put("score", v.score);
                    j.put("ep_count", v.epCount);
                    j.put("finished", v.finished);
                    j.put("seen_ep", v.seenEp);
                } else if (o instanceof Models.Post) {
                    Models.Post p = (Models.Post) o;
                    j.put("type", Store.T_POST);
                    j.put("id", p.id);
                    j.put("title", p.title);
                    j.put("cover", p.cover);
                } else if (o instanceof Models.Topic) {
                    Models.Topic t = (Models.Topic) o;
                    j.put("type", Store.T_TOPIC);
                    j.put("id", t.id);
                    j.put("slug", t.slug);
                    j.put("title", t.title);
                    j.put("cover", t.cover);
                } else {
                    continue;
                }
                arr.put(j);
            }
        } catch (Exception ignored) {
        }
        return arr;
    }

    public static JSONArray historyJson(Context c) {
        JSONArray arr = new JSONArray();
        try {
            for (Store.History h : Store.get(c).history()) {
                JSONObject j = new JSONObject();
                j.put("type", h.type);
                j.put("id", h.id);
                j.put("slug", h.slug);
                j.put("title", h.title);
                j.put("cover", h.cover);
                j.put("ep", h.ep);
                j.put("position", h.positionMs);
                j.put("duration", h.durationMs);
                j.put("ep_count", h.epCount);
                j.put("updated_at", h.updatedAt);
                arr.put(j);
            }
        } catch (Exception ignored) {
        }
        return arr;
    }

    // ---------------------------------------------------------------- 云端喜欢（按 剧+集 同步）

    /** 单个点赞动作：只有「云端喜欢」开关开启且已登录才推云端；本地写入由调用方先完成 */
    public static void pushOneLike(Context c, long videoId, int ep, boolean on) {
        if (c == null || videoId <= 0 || !AppPrefs.cloudLike(c) || !Auth.loggedIn()) return;
        final Context app = c.getApplicationContext();
        Api.likeVideo(videoId, Math.max(1, ep), on, new Api.Cb<JSONObject>() {
            @Override
            public void ok(JSONObject data) {
                Auth.setSyncedAt(app, System.currentTimeMillis());
            }

            @Override
            public void err(String msg) {
            }
        });
    }

    /** 开启云端喜欢时：把本地已有的「剧+集」批量并入账号（最多 100 条，失败降级逐集推） */
    public static void pushLocalLikes(Context c) {
        if (c == null || !AppPrefs.cloudLike(c) || !Auth.loggedIn()) return;
        final Context app = c.getApplicationContext();
        Store st = Store.get(app);
        final List<long[]> pairs = new java.util.ArrayList<>();
        for (Long vid : st.likedVideoIds()) {
            if (vid == null || vid <= 0) continue;
            for (Integer e : st.likedEpisodesOf(vid)) {
                if (e == null || e <= 0) continue;
                pairs.add(new long[]{vid, e});
                if (pairs.size() >= 100) break;
            }
            if (pairs.size() >= 100) break;
        }
        if (pairs.isEmpty()) return;
        JSONArray items = new JSONArray();
        try {
            for (long[] p : pairs) {
                JSONObject o = new JSONObject();
                o.put("video_id", p[0]);
                o.put("ep", (int) p[1]);
                items.put(o);
            }
        } catch (Exception ignored) {
        }
        Api.syncLikeItems(items, new Api.Cb<JSONObject>() {
            @Override
            public void ok(JSONObject data) {
                Auth.setSyncedAt(app, System.currentTimeMillis());
            }

            @Override
            public void err(String msg) {
                int n = Math.min(50, pairs.size());
                for (int i = 0; i < n; i++) {
                    long[] p = pairs.get(i);
                    pushOneLike(app, p[0], (int) p[1], true);
                }
            }
        });
    }

    /** 在「我的喜欢」删除某部剧：按已知集号逐集取消云端喜欢（仅开关开启且已登录时执行） */
    public static void pushUnlikeVideo(Context c, long videoId, List<Integer> eps) {
        if (c == null || videoId <= 0 || !AppPrefs.cloudLike(c) || !Auth.loggedIn()) return;
        Set<Integer> uniq = new java.util.LinkedHashSet<>();
        if (eps != null) {
            for (Integer e : eps) if (e != null && e > 0) uniq.add(e);
        }
        if (uniq.isEmpty()) uniq.add(1);
        int n = 0;
        for (Integer e : uniq) {
            Api.likeVideo(videoId, e, false, new Api.Cb<JSONObject>() {
                @Override
                public void ok(JSONObject data) {
                }

                @Override
                public void err(String msg) {
                }
            });
            if (++n >= 50) break;
        }
    }
}
