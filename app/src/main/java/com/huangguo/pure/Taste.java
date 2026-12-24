package com.huangguo.pure;

import android.content.Context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** 本地口味画像：标签权重存在本地库，不上传；猜你喜欢按权重拉候选并每次换一批 */
public final class Taste {

    public interface Cb {
        void ok(List<Models.Video> list);
    }

    private static final AtomicInteger SEQ = new AtomicInteger(0);

    private Taste() {
    }

    public static void noteTags(Context c, String tags, float delta) {
        if (c == null || tags == null || tags.isEmpty() || delta == 0f) return;
        for (String t : tags.split("\\s*·\\s*|[,，]")) {
            String tag = t.trim();
            if (tag.length() >= 2) Store.get(c).addTagWeight(tag, delta);
        }
    }

    public static void noteVideo(Context c, long videoId, String tags, float delta) {
        noteTags(c, tags, delta);
    }

    /** 拆出剧的全部标签（与 noteTags 同一套分隔） */
    public static List<String> tagsOf(Models.Video v) {
        List<String> out = new ArrayList<>();
        if (v == null || v.tags == null || v.tags.trim().isEmpty()) return out;
        for (String raw : v.tags.split("\\s*·\\s*|[,，]")) {
            String t = raw.trim();
            if (t.length() >= 2 && !out.contains(t)) out.add(t);
        }
        return out;
    }

    public static void dislike(Context c, Models.Video v) {
        if (c == null || v == null) return;
        Set<String> dis = new HashSet<>(AppPrefs.sp(c)
                .getStringSet("guess_dislike_ids", new HashSet<>()));
        dis.add(String.valueOf(v.id));
        AppPrefs.sp(c).edit().putStringSet("guess_dislike_ids", dis).apply();
        noteTags(c, v.tags, -5f);
    }

    /** 只对某一个标签不感兴趣：进标签黑名单 + 降权，推荐里带该标签的直接剔除 */
    public static void dislikeTag(Context c, String tag) {
        if (c == null || tag == null) return;
        String t = tag.trim();
        if (t.length() < 2) return;
        Set<String> dis = new HashSet<>(AppPrefs.sp(c)
                .getStringSet("guess_dislike_tags", new HashSet<>()));
        dis.add(t);
        AppPrefs.sp(c).edit().putStringSet("guess_dislike_tags", dis).apply();
        noteTags(c, t, -5f);
    }

    public static Set<String> dislikedTags(Context c) {
        if (c == null) return new HashSet<>();
        return new HashSet<>(AppPrefs.sp(c)
                .getStringSet("guess_dislike_tags", new HashSet<>()));
    }

    private static boolean hasDislikedTag(Models.Video v, Set<String> banned) {
        if (v == null || banned == null || banned.isEmpty()) return false;
        for (String t : tagsOf(v)) if (banned.contains(t)) return true;
        return false;
    }

    public static Set<Long> dislikedIds(Context c) {
        Set<Long> out = new HashSet<>();
        for (String s : AppPrefs.sp(c).getStringSet("guess_dislike_ids", new HashSet<>())) {
            try {
                out.add(Long.parseLong(s));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /**
     * 拉一批「猜你喜欢」：优先按 Top 标签拉新候选，再混入兜底池；剔除已看过/不感兴趣，每次刷新换一批。
     */
    public static void fetchBatch(final Context c, final List<Models.Video> fallbackPool,
                                  final int wanted, final Cb cb) {
        final Store st = Store.get(c);
        List<String> top = st.topTags(3);
        final List<Models.Video> pool = Collections.synchronizedList(new ArrayList<>());
        final Set<Long> watched = st.historyIds();
        final Set<Long> disliked = dislikedIds(c);
        final Set<String> bannedTags = dislikedTags(c);
        final AtomicInteger pending = new AtomicInteger(Math.max(1, top.size()));
        final int round = SEQ.incrementAndGet();

        Api.Cb<Models.Page> collector = new Api.Cb<Models.Page>() {
            @Override
            public void ok(Models.Page p) {
                if (p != null) {
                    for (Models.Video v : p.items) {
                        if (v.id > 0) pool.add(v);
                    }
                }
                if (pending.decrementAndGet() <= 0) finish(c, pool, fallbackPool, watched, disliked, bannedTags, round, wanted, cb);
            }

            @Override
            public void err(String msg) {
                if (pending.decrementAndGet() <= 0) finish(c, pool, fallbackPool, watched, disliked, bannedTags, round, wanted, cb);
            }
        };

        if (top.isEmpty()) {
            finish(c, pool, fallbackPool, watched, disliked, bannedTags, round, wanted, cb);
            return;
        }
        // 每次换页偏移（第 1/2 页交替），让刷新/换一批拿到不同候选
        int page = (round % 2 == 0) ? 2 : 1;
        for (String tag : top) {
            String slug;
            try {
                slug = java.net.URLEncoder.encode(tag, "UTF-8");
            } catch (Exception e) {
                slug = tag;
            }
            Api.listByTag(slug, tag, page, collector);
        }
    }

    private static void finish(Context c, List<Models.Video> pool,
                               List<Models.Video> fallbackPool, Set<Long> watched,
                               Set<Long> disliked, Set<String> bannedTags,
                               int round, int wanted, Cb cb) {
        Map<Long, Models.Video> uniq = new LinkedHashMap<>();
        for (Models.Video v : pool) {
            if (v.id <= 0 || watched.contains(v.id) || disliked.contains(v.id)) continue;
            if (hasDislikedTag(v, bannedTags)) continue;
            uniq.put(v.id, v);
        }
        if (fallbackPool != null) {
            for (Models.Video v : fallbackPool) {
                if (v.id <= 0 || watched.contains(v.id) || disliked.contains(v.id)) continue;
                if (hasDislikedTag(v, bannedTags)) continue;
                uniq.put(v.id, v);
            }
        }
        List<Models.Video> list = new ArrayList<>(uniq.values());
        Collections.shuffle(list, new Random(System.nanoTime() + round * 7919L));
        if (list.size() > wanted) list = new ArrayList<>(list.subList(0, wanted));
        cb.ok(list);
    }
}
