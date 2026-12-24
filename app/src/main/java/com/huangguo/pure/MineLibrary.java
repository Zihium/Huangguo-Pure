package com.huangguo.pure;

import android.content.Context;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 我的资料库：我的收藏 / 观看历史 / 我的喜欢 / 离线缓存 四个分段共用一套列表。
 *
 * 不再各开一个页面 —— 点 chip 就地换数据源。
 * 长按任意一条进入多选，手指上下划可以连续勾选；多选时在「离线缓存」右边出现「全部删除」。
 */
public class MineLibrary extends FrameLayout {

    private static final int MODE_FAV = 0;
    private static final int MODE_HIS = 1;
    private static final int MODE_LIKE = 2;
    private static final int MODE_CACHE = 3;

    private static final String[] LABELS = {"我的收藏", "观看历史", "我的喜欢", "离线缓存"};

    /** 统一行模型：不管数据来自本地库、云端还是缓存表，都归一成这一种 */
    static class Item {
        /** 业务类型：10 视频收藏 / 11 博客收藏 / 12 专题收藏 / 20 历史 / 30 喜欢 / 40 缓存 */
        int kind;
        long id;
        String title = "";
        String cover = "";
        String meta = "";
        int ep;
        /** 上次看到的毫秒位置（观看历史续播 / 展示用） */
        long posMs;
        long durationMs;
        boolean hasNew;
        /** 正在下载：行内显示进度条 + 速度 */
        boolean downloading;
        int percent;
        String dlLine = "";
    }

    private final LinearLayout chipBar;
    private final TextView[] chips = new TextView[LABELS.length];
    private final FrameLayout clearAll;
    private final TextView cancelBtn;
    private final RecyclerView rv;
    private final TextView empty;
    private final Adapter adapter = new Adapter();
    private final List<Item> items = new ArrayList<>();
    private final Set<Integer> selected = new LinkedHashSet<>();

    private int mode = MODE_FAV;
    /** 每次切分段/刷新 +1：异步回调回来发现对不上就丢掉，避免上一个分段的云端结果串到当前列表 */
    private int loadGen = 0;
    private SwipeFrame swipeHost;
    private boolean selecting;
    private int lastToggled = -1;
    private final Map<Long, Set<Integer>> cloudLikeEps = new HashMap<>();
    /** 本次会话里刚删掉的喜欢剧 id：防止紧随删除发出的 Api.me 旧快照把它们重新插回列表 */
    private final Set<Long> removedLikeIds = new LinkedHashSet<>();

    public MineLibrary(Context c) {
        super(c);
        LinearLayout root = Ui.col(c);
        addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        chipBar = Ui.row(c);
        chipBar.setPadding(Ui.dp(c, 14), Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 8));
        // 左边 chips 可横滚，右边删除图标固定在边缘（留 14dp 安全区）
        android.widget.HorizontalScrollView chipScroll = new android.widget.HorizontalScrollView(c);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setClipToPadding(false);
        chipScroll.addView(chipBar);

        LinearLayout chipRow = Ui.row(c);
        LinearLayout.LayoutParams cslp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        cslp.weight = 1f;
        chipRow.addView(chipScroll, cslp);
        root.addView(chipRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        for (int i = 0; i < LABELS.length; i++) {
            final int idx = i;
            TextView t = segment(LABELS[i], i == mode);
            LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(c, 6);
            t.setOnClickListener(v -> selectMode(idx));
            chips[i] = t;
            chipBar.addView(t, lp);
        }

        // 批量删除：圆框内的垃圾桶图标（多选时出现在「离线缓存」右边同一行）
        clearAll = new FrameLayout(c);
        // 强调色圆钮：和「立即播放」「确定下载」同一套琥珀
        clearAll.setBackground(Ui.round(Ui.C_AMBER, Ui.dp(c, 17)));
        clearAll.setVisibility(GONE);
        ImageView trash = new ImageView(c);
        trash.setImageResource(R.drawable.ic_trash);
        trash.setColorFilter(Ui.onAmber());
        clearAll.addView(trash, new FrameLayout.LayoutParams(
                Ui.dp(c, 16), Ui.dp(c, 16), Gravity.CENTER));
        clearAll.setClickable(true);
        clearAll.setOnClickListener(v -> confirmClear());
        LinearLayout.LayoutParams calp = Ui.lp(Ui.dp(c, 34), Ui.dp(c, 34));
        calp.leftMargin = Ui.dp(c, 6);
        calp.rightMargin = Ui.dp(c, 14);   // 与屏幕右缘留出安全区

        // 取消：删除键左边，点了退出多选（系统返回键同样退出）
        TextView cancelSelect = Ui.text(c, "取消", 11.5f, Ui.C_SUB);
        cancelSelect.setGravity(Gravity.CENTER);
        cancelSelect.setPadding(Ui.dp(c, 10), 0, Ui.dp(c, 10), 0);
        cancelSelect.setBackground(Ui.subtle(c, Ui.dp(c, 17)));
        cancelSelect.setClickable(true);
        cancelSelect.setOnClickListener(v -> exitSelect());
        cancelBtn = cancelSelect;
        cancelBtn.setVisibility(GONE);
        LinearLayout.LayoutParams cnlp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.dp(c, 34));
        cnlp.leftMargin = Ui.dp(c, 6);

        chipRow.addView(cancelBtn, cnlp);
        chipRow.addView(clearAll, calp);

        FrameLayout box = new FrameLayout(c);
        root.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        rv = new RecyclerView(c);
        rv.setItemViewCacheSize(6);
        rv.setLayoutManager(new LinearLayoutManager(c));
        rv.setAdapter(adapter);
        rv.setClipToPadding(false);
        rv.setPadding(0, Ui.dp(c, 2), 0, Ui.dp(c, 96));
        rv.setOverScrollMode(OVER_SCROLL_NEVER);

        // 左右滑动快速切分段：我的收藏 → 观看历史 → 我的喜欢 → 离线缓存
        SwipeFrame swipe = new SwipeFrame(c);
        swipeHost = swipe;
        swipe.setOnSwipe(dir -> {
            if (selecting) return;         // 多选中不切页，避免误触
            int next = mode + dir;
            if (next >= 0 && next < LABELS.length) selectMode(next);
        });
        swipe.addView(rv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        box.addView(swipe, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        empty = Ui.text(c, "", 13f, Ui.C_DIM);
        empty.setGravity(Gravity.CENTER);
        box.addView(empty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        // 多选不再拦截触摸：上下滑照常滚动列表，只有点在行上才勾选
        load(MODE_FAV);
    }

    // ------------------------------------------------------------------ 下载进度

    private final Runnable dlTick = new Runnable() {
        @Override
        public void run() {
            if (mode != MODE_CACHE) return;
            refreshCacheItems();
        }
    };

    /** 下载进度变化 / 下载完成：只更新有变化的行，避免整表重建带来的闪烁与掉帧 */
    private void refreshCacheItems() {
        if (selecting) {
            // 多选中不重建列表：selected 存的是下标，重建会错位
            adapter.notifyDataSetChanged();
            return;
        }
        List<Item> fresh = new ArrayList<>();
        fillCacheInto(fresh);
        if (fresh.size() != items.size()) {
            items.clear();
            items.addAll(fresh);
            adapter.notifyDataSetChanged();
            empty.setVisibility(items.isEmpty() ? VISIBLE : GONE);
            return;
        }
        for (int i = 0; i < fresh.size(); i++) {
            Item old = items.get(i);
            Item now = fresh.get(i);
            if (old.id != now.id || old.kind != now.kind
                    || !old.title.equals(now.title) || !old.meta.equals(now.meta)
                    || old.downloading != now.downloading || old.percent != now.percent
                    || !old.dlLine.equals(now.dlLine)) {
                items.set(i, now);
                adapter.notifyItemChanged(i);
            }
        }
        empty.setVisibility(items.isEmpty() ? VISIBLE : GONE);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        Downloads.addListener(dlTick);
        downloadsHooked = true;
    }

    @Override
    protected void onDetachedFromWindow() {
        downloadsHooked = false;
        Downloads.removeListener(dlTick);
        super.onDetachedFromWindow();
    }

    private boolean downloadsHooked;

    /** 宿主 Activity 按返回键时调用：多选中就只退出多选，返回 true 表示这次返回被消耗 */
    public boolean cancelSelectionIfNeeded() {
        if (!selecting) return false;
        exitSelect();
        return true;
    }

    // ------------------------------------------------------------------ 分段

    private TextView segment(String text, boolean active) {
        // 字号与内边距压缩过：4 个分段 + 「全部删除」要在同一行里放得下
        TextView t = Ui.text(getContext(), text, 11.5f, active ? 0xFF1A1206 : Ui.C_TEXT);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(getContext(), 11), Ui.dp(getContext(), 7),
                Ui.dp(getContext(), 11), Ui.dp(getContext(), 7));
        t.setBackground(active
                ? Ui.round(Ui.C_AMBER, Ui.dp(getContext(), 16))
                : Ui.subtle(getContext(), Ui.dp(getContext(), 16)));
        return t;
    }

    private void selectMode(int m) {
        if (m == mode) return;
        exitSelect();
        mode = m;
        paintChips();
        load(m);
    }

    private void paintChips() {
        Context c = getContext();
        for (int i = 0; i < chips.length; i++) {
            boolean on = i == mode;
            chips[i].setTextColor(on ? 0xFF1A1206 : Ui.C_TEXT);
            chips[i].setBackground(on
                    ? Ui.round(Ui.C_AMBER, Ui.dp(c, 16))
                    : Ui.subtle(c, Ui.dp(c, 16)));
        }
    }

    public void refresh() {
        load(mode);
    }

    // ------------------------------------------------------------------ 数据

    private void load(int m) {
        loadGen++;
        items.clear();
        selected.clear();
        empty.setText("加载中…");
        empty.setVisibility(VISIBLE);
        adapter.notifyDataSetChanged();

        if (m == MODE_FAV) loadFav();
        else if (m == MODE_CACHE) loadCache();
        else if (m == MODE_HIS) loadHistory();
        else loadLikes();
    }

    private void loadFav() {
        // 先铺本地收藏（含博客/专题），云端收藏回来再补
        final java.util.Set<Long> haveIds = new java.util.HashSet<>();
        for (Object o : Store.get(getContext()).favorites()) {
            if (o instanceof Models.Video) haveIds.add(((Models.Video) o).id);
            Item it = new Item();
            if (o instanceof Models.Video) {
                Models.Video v = (Models.Video) o;
                it.kind = 10;
                it.id = v.id;
                it.title = v.title;
                it.cover = v.cover;
                StringBuilder sb = new StringBuilder();
                if (v.score > 0) sb.append(v.scoreText()).append(" 分");
                if (v.epCount > 0) {
                    if (sb.length() > 0) sb.append("  ·  ");
                    sb.append(v.epText());
                }
                if (v.seenEp > 0 && v.epCount > v.seenEp) {
                    sb.append("  ·  有更新 ").append(v.epCount - v.seenEp).append(" 集");
                    it.hasNew = true;
                }
                it.meta = sb.toString();
                it.ep = v.epCount;
            } else if (o instanceof Models.Post) {
                Models.Post p = (Models.Post) o;
                it.kind = 11;
                it.id = p.id;
                it.title = p.title;
                it.cover = p.cover;
                it.meta = "博客收藏";
            } else if (o instanceof Models.Topic) {
                Models.Topic t = (Models.Topic) o;
                it.kind = 12;
                it.id = t.id;
                it.title = t.title;
                it.cover = t.cover;
                it.meta = "专题收藏";
            } else {
                continue;
            }
            items.add(it);
        }
        finish("还没有收藏，去详情页点 ★");

        if (!Auth.loggedIn() || !AppPrefs.cloudFav(getContext())) return;
        final int g = loadGen;
        final Set<Long> tombs = Store.get(getContext()).tombstoneIds();
        // 云端收藏（开关开启时）：本地没有的补进来，但本地已取消过收藏的墓碑不复活
        Api.me(new Api.Cb<org.json.JSONObject>() {
            @Override
            public void ok(org.json.JSONObject data) {
                if (g != loadGen) return;
                Models.Me me = Models.me(data);
                for (Long vid : me.favoriteVideoIds) {
                    if (vid != null && vid > 0 && !tombs.contains(vid) && haveIds.add(vid)) {
                        addCloudFavItem(vid, g);
                    }
                }
                if (!items.isEmpty()) empty.setVisibility(GONE);
            }

            @Override
            public void err(String msg) {
            }
        });
    }

    /** 用详情补齐云端收藏那一条（本地没有时） */
    private void addCloudFavItem(final long vid, final int g) {
        if (g != loadGen) return;
        Models.Detail c = cachedDetail(vid);
        if (c != null) {
            Item it = new Item();
            it.kind = 10;
            it.id = vid;
            it.title = c.info.title;
            it.cover = c.info.cover;
            it.ep = c.info.epCount;
            it.meta = "云端收藏";
            items.add(it);
            adapter.notifyDataSetChanged();
            empty.setVisibility(GONE);
            return;
        }
        Api.detail(vid, new Api.Cb<Models.Detail>() {
            @Override
            public void ok(Models.Detail d) {
                if (g != loadGen) return;
                Item it = new Item();
                it.kind = 10;
                it.id = vid;
                it.title = d.info.title;
                it.cover = d.info.cover;
                it.ep = d.info.epCount;
                it.meta = "云端收藏";
                items.add(it);
                adapter.notifyDataSetChanged();
                empty.setVisibility(items.isEmpty() ? VISIBLE : GONE);
            }

            @Override
            public void err(String msg) {
            }
        });
    }

    private void loadCache() {
        // 文件探活已由 MinePage.refresh() 在后台线程跑完；这里只读记录，先把列表画满
        fillCacheItems();
        finish("还没有离线缓存，去详情页选集下载");
    }

    private void fillCacheItems() {
        items.clear();
        fillCacheInto(items);
    }

    private void fillCacheInto(List<Item> out) {
        for (Store.Cached c : Store.get(getContext()).cachedList()) {
            Item it = new Item();
            it.kind = 40;
            it.id = c.id;
            it.title = c.title;
            it.cover = c.cover;
            it.ep = c.count();
            StringBuilder meta = new StringBuilder();
            meta.append("已缓存 ").append(c.count()).append(" 集  ·  第 ")
                    .append(c.epsText()).append(" 集");
            if (c.totalSize > 0) meta.append("  ·  ").append(Downloads.fmtBytes(c.totalSize));
            it.meta = meta.toString();
            Downloads.Task t = runningTaskOf(c.id);
            if (t != null) {
                it.downloading = true;
                it.percent = t.percent();
                it.dlLine = t.line();
            }
            out.add(it);
        }
        // 还没缓存完第 1 集的新剧：也要在列表里看到进度，否则只能干等通知栏
        for (Downloads.Task t : Downloads.active()) {
            boolean found = false;
            for (Item it : out) {
                if (it.id == t.videoId) {
                    found = true;
                    break;
                }
            }
            if (found) continue;
            Item it = new Item();
            it.kind = 40;
            it.id = t.videoId;
            it.title = t.title.isEmpty() ? t.series : t.title;
            it.cover = t.cover;
            it.ep = t.ep;
            it.meta = "正在缓存第 " + t.ep + " 集";
            it.downloading = true;
            it.percent = t.percent();
            it.dlLine = t.line();
            out.add(it);
        }
    }

    /** 这部剧当前是否有下载中的任务 */
    private Downloads.Task runningTaskOf(long videoId) {
        Downloads.Task best = null;
        for (Downloads.Task t : Downloads.active()) {
            if (t.videoId != videoId) continue;
            if (best == null || t.ep > best.ep) best = t;
        }
        return best;
    }

    /**
     * 观看历史只读本机记录：集数、播放位置都在本地库里，离线可用，不依赖登录/云端。
     * 云端历史接口只记了个 last_ep，没有进度秒数，混进来反而让「看到多久」时有时无。
     */
    private void loadHistory() {
        items.clear();
        for (Store.History h : Store.get(getContext()).history()) {
            if (h.type != Store.T_VIDEO) continue;
            items.add(historyItem(h));
        }
        finish("还没有观看记录，播放几集就会出现在这里");
    }

    /** 本地观看记录 → 列表行（第 N 集 + 看到的具体时间） */
    private Item historyItem(Store.History h) {
        Item it = new Item();
        it.kind = 20;
        it.id = h.id;
        it.title = h.title;
        it.cover = h.cover;
        it.ep = Math.max(1, h.ep);
        it.posMs = Math.max(0L, h.positionMs);
        it.durationMs = Math.max(0L, h.durationMs);
        StringBuilder sb = new StringBuilder();
        sb.append("上次看到第 ").append(it.ep).append(" 集");
        if (it.posMs > 1000) sb.append("  ·  看到 ").append(Ui.hhmmss(it.posMs));
        if (h.epCount > 0) sb.append("  ·  全 ").append(h.epCount).append(" 集");
        it.meta = sb.toString();
        return it;
    }

    private void loadLikes() {
        // 播放器点赞先写本地，这里先把本地那份铺出来：没登录、没网也不会显示成「空」
        final int g = loadGen;
        cloudLikeEps.clear();
        final Set<Long> seen = new LinkedHashSet<>(Store.get(getContext()).likedVideoIds());
        seen.removeAll(removedLikeIds);
        for (Long vid : seen) addLikedItem(vid, g);
        finish("还没有喜欢的剧集，播放页点「点赞」");

        // 只有显式开启云端喜欢且已登录时才合并账号喜欢
        if (!Auth.loggedIn() || !AppPrefs.cloudLike(getContext())) return;
        Api.me(new Api.Cb<org.json.JSONObject>() {
            @Override
            public void ok(org.json.JSONObject data) {
                if (g != loadGen) return;
                Models.Me me = Models.me(data);
                for (Map.Entry<Long, Set<Integer>> en : me.likeEpisodeMap.entrySet()) {
                    if (en.getKey() != null && en.getKey() > 0) {
                        cloudLikeEps.put(en.getKey(), new LinkedHashSet<>(en.getValue()));
                    }
                }
                Set<Long> ids = new LinkedHashSet<>(me.likeVideoIds);
                ids.addAll(me.likeEpisodeMap.keySet());
                for (Long vid : ids) {
                    if (vid != null && vid > 0 && !removedLikeIds.contains(vid)
                            && seen.add(vid)) {
                        addLikedItem(vid, g);
                    }
                }
                finish("还没有喜欢的剧集，播放页点「点赞」");
            }

            @Override
            public void err(String msg) {
                if (g != loadGen) return;
                if (items.isEmpty()) finish("喜欢列表拉取失败：" + msg);
            }
        });
    }

    /** 详情快照（详情页看过的剧有本地缓存）：命中就不用等网络 */
    private Models.Detail cachedDetail(long vid) {
        try {
            String j = Store.get(getContext()).detailSnapshot(vid);
            if (j == null || j.isEmpty()) return null;
            Models.Detail d = Models.detail(new org.json.JSONObject(j));
            return d != null && d.info != null && !d.info.title.isEmpty() ? d : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private boolean hasLikeItem(long vid) {
        for (Item it : items) {
            if (it.kind == 30 && it.id == vid) return true;
        }
        return false;
    }

    private List<Integer> knownLikedEps(long vid) {
        Set<Integer> set = new LinkedHashSet<>(Store.get(getContext()).likedEpisodesOf(vid));
        Set<Integer> ce = cloudLikeEps.get(vid);
        if (ce != null) set.addAll(ce);
        List<Integer> list = new ArrayList<>(set);
        java.util.Collections.sort(list);
        return list;
    }

    private void fillLikeItemMeta(Item it, long vid, String epText) {
        List<Integer> eps = knownLikedEps(vid);
        it.ep = eps.isEmpty() ? 1 : eps.get(0);
        if (eps.size() > 1) {
            it.meta = "喜欢第 " + it.ep + " 集等 " + eps.size() + " 集  ·  " + epText;
        } else {
            it.meta = "喜欢第 " + it.ep + " 集  ·  " + epText;
        }
    }

    /** 用详情补齐标题与封面（单条失败就跳过；按 vid 去重） */
    private void addLikedItem(final long vid, final int g) {
        if (g != loadGen || vid <= 0 || hasLikeItem(vid) || removedLikeIds.contains(vid)) return;
        Models.Detail c = cachedDetail(vid);
        if (c != null) {
            Item it = new Item();
            it.kind = 30;
            it.id = vid;
            it.title = c.info.title;
            it.cover = c.info.cover;
            fillLikeItemMeta(it, vid, c.info.epText());
            items.add(it);
            adapter.notifyDataSetChanged();
            empty.setVisibility(GONE);
            return;
        }
        Api.detail(vid, new Api.Cb<Models.Detail>() {
            @Override
            public void ok(Models.Detail d) {
                if (g != loadGen || hasLikeItem(vid) || removedLikeIds.contains(vid)) return;
                Item it = new Item();
                it.kind = 30;
                it.id = vid;
                it.title = d.info.title;
                it.cover = d.info.cover;
                fillLikeItemMeta(it, vid, d.info.epText());
                it.hasNew = false;
                items.add(it);
                adapter.notifyDataSetChanged();
                empty.setVisibility(items.isEmpty() ? VISIBLE : GONE);
            }

            @Override
            public void err(String msg) {
            }
        });
    }

    private void finish(String emptyText) {
        adapter.notifyDataSetChanged();
        empty.setText(emptyText);
        empty.setVisibility(items.isEmpty() ? VISIBLE : GONE);
        clearAll.setVisibility(selecting ? VISIBLE : GONE);
    }

    // ------------------------------------------------------------------ 多选

    private void enterSelect(int pos) {
        selecting = true;
        if (swipeHost != null) swipeHost.setSwipeEnabled(false);
        selected.clear();
        selected.add(pos);
        clearAll.setVisibility(VISIBLE);
        cancelBtn.setVisibility(VISIBLE);
        adapter.notifyDataSetChanged();
    }

    private void exitSelect() {
        if (!selecting) return;
        selecting = false;
        if (swipeHost != null) swipeHost.setSwipeEnabled(true);
        selected.clear();
        clearAll.setVisibility(GONE);
        cancelBtn.setVisibility(GONE);
        adapter.notifyDataSetChanged();
    }

    private void toggleAt(RecyclerView r, float x, float y) {
        View child = r.findChildViewUnder(x, y);
        if (child == null) return;
        int pos = r.getChildAdapterPosition(child);
        if (pos == RecyclerView.NO_POSITION || pos >= items.size()) return;
        if (pos == lastToggled) return;
        lastToggled = pos;
        if (!selected.remove(pos)) selected.add(pos);
        adapter.notifyItemChanged(pos);
    }    private void confirmClear() {
        if (items.isEmpty()) return;

        // 离线缓存：单部剧时给「取消 / 选集 / 全部删除」，可以只删某几集
        if (mode == MODE_CACHE) {
            Item target = null;
            if (selected.size() == 1) {
                Integer pos = selected.iterator().next();
                if (pos != null && pos >= 0 && pos < items.size()) target = items.get(pos);
            } else if (items.size() == 1) {
                target = items.get(0);
            }
            if (target != null && target.kind == 40) {
                final Item it = target;
                CleanHelper.confirmCacheDelete(hostActivity(), it.id, it.title, () -> {
                    exitSelect();
                    load(mode);
                });
                return;
            }
        }

        final List<Integer> targets = new ArrayList<>();
        if (!selected.isEmpty()) targets.addAll(selected);
        else for (int i = 0; i < items.size(); i++) targets.add(i);
        final int n = targets.size();
        String what = mode == MODE_FAV ? "收藏" : mode == MODE_HIS ? "观看记录"
                : mode == MODE_LIKE ? "喜欢" : "离线缓存记录";
        GlassPanel.confirm(hostActivity(), "删除 " + n + " 条" + what,
                "删除后列表里不再显示。离线缓存只删记录，Download/Huangguo 里的视频文件不会被删。",
                "全部删除", () -> {
                    for (Integer idx : targets) {
                        if (idx < 0 || idx >= items.size()) continue;
                        delete(items.get(idx));
                    }
                    exitSelect();
                    load(mode);
                });
    }

    private void delete(Item it) {
        Store store = Store.get(getContext());
        switch (it.kind) {
            case 10:
                store.removeFavorite(Store.T_VIDEO, it.id);
                Sync.pushOneFav(getContext(), it.id, false);
                break;
            case 11:
                store.removeFavorite(Store.T_POST, it.id);
                break;
            case 12:
                store.removeFavorite(Store.T_TOPIC, it.id);
                break;
            case 20:
                store.deleteHistory(Store.T_VIDEO, it.id);
                Sync.deleteHistoryIfEnabled(getContext(), it.id);
                break;
            case 30:
                // 先删本地全部集记录；云端仅在开启云端喜欢且登录时按已知集号逐集取消
                List<Integer> epsToUnlike = knownLikedEps(it.id);
                removedLikeIds.add(it.id);
                store.removeVideoLike(it.id);
                cloudLikeEps.remove(it.id);
                Sync.pushUnlikeVideo(getContext(), it.id, epsToUnlike);
                break;
            case 40:
                // 连文件一起删（不只是删记录），和上面的「选集 / 全部删除」保持一致
                CleanHelper.deleteAllEpisodes(getContext(), it.id);
                break;
            default:
                break;
        }
        Sync.schedulePush(getContext());
    }

    private android.app.Activity hostActivity() {
        Context c = getContext();
        while (c instanceof android.content.ContextWrapper) {
            if (c instanceof android.app.Activity) return (android.app.Activity) c;
            c = ((android.content.ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    // ------------------------------------------------------------------ 列表

    private class Adapter extends RecyclerView.Adapter<Adapter.H> {

        class H extends RecyclerView.ViewHolder {
            final AspectImageView cover;
            final TextView title;
            final TextView meta;
            final TextView mark;
            final LinearLayout dlBox;
            final MiniBar bar;
            final TextView dlLine;

            H(LinearLayout row) {
                super(row);
                LinearLayout left = (LinearLayout) row.getChildAt(0);
                FrameLayout thumb = (FrameLayout) left.getChildAt(0);
                cover = (AspectImageView) thumb.getChildAt(0);
                LinearLayout texts = (LinearLayout) left.getChildAt(1);
                title = (TextView) texts.getChildAt(0);
                meta = (TextView) texts.getChildAt(1);
                dlBox = (LinearLayout) texts.getChildAt(2);
                bar = (MiniBar) dlBox.getChildAt(0);
                dlLine = (TextView) dlBox.getChildAt(1);
                mark = (TextView) row.getChildAt(1);
            }
        }

        @NonNull
        @Override
        public H onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context c = parent.getContext();
            final LinearLayout row = Ui.row(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(new GlassDrawable(Ui.dp(c, 18)));
            row.setPadding(Ui.dp(c, 10), Ui.dp(c, 10), Ui.dp(c, 12), Ui.dp(c, 10));
            RecyclerView.LayoutParams rlp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            row.setMinimumHeight(Ui.dp(c, 94));
            rlp.leftMargin = Ui.dp(c, 16);
            rlp.rightMargin = Ui.dp(c, 16);
            rlp.topMargin = Ui.dp(c, 8);
            row.setLayoutParams(rlp);

            LinearLayout left = Ui.row(c);
            LinearLayout.LayoutParams lp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.weight = 1f;
            row.addView(left, lp);

            FrameLayout thumb = new FrameLayout(c);
            thumb.setClipToOutline(true);
            thumb.setBackground(new GlassDrawable(Ui.dp(c, 12)));
            left.addView(thumb, Ui.lp(Ui.dp(c, 60), Ui.dp(c, 78)));

            AspectImageView cover = new AspectImageView(c);
            cover.setRatio(1.32f);
            thumb.addView(cover, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout texts = Ui.col(c);
            LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.weight = 1f;
            tp.leftMargin = Ui.dp(c, 12);
            left.addView(texts, tp);

            TextView title = Ui.bold(c, "", 13f, Ui.C_TEXT);
            title.setMaxLines(1);
            title.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(title);

            TextView meta = Ui.text(c, "", 10.5f, Ui.C_SUB);
            meta.setMaxLines(2);
            LinearLayout.LayoutParams mp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            mp.topMargin = Ui.dp(c, 5);
            texts.addView(meta, mp);

            // 下载中：进度条 + 「12.4 MB / 56.8 MB · 1.8 MB/s」
            LinearLayout dlBox = Ui.col(c);
            dlBox.setVisibility(View.GONE);
            LinearLayout.LayoutParams dlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = Ui.dp(c, 6);
            texts.addView(dlBox, dlp);

            MiniBar bar = new MiniBar(c);
            dlBox.addView(bar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 4)));

            TextView dlLine = Ui.text(c, "", 9.5f, Ui.C_AMBER);
            dlLine.setSingleLine(true);
            dlLine.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams dl2 = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            dl2.topMargin = Ui.dp(c, 3);
            dlBox.addView(dlLine, dl2);

            // 右侧勾选圈（多选时显示）
            TextView mark = Ui.text(c, "○", 18f, Ui.C_DIM);
            mark.setGravity(Gravity.CENTER);
            mark.setVisibility(View.GONE);
            row.addView(mark, Ui.lp(Ui.dp(c, 32), Ui.dp(c, 32)));

            row.setClickable(true);
            row.setOnClickListener(v -> {
                int pos = rv.getChildAdapterPosition(row);
                if (pos == RecyclerView.NO_POSITION || pos >= items.size()) return;
                if (selecting) {
                    if (!selected.remove(pos)) selected.add(pos);
                    notifyItemChanged(pos);
                    return;
                }
                Item it = items.get(pos);
                if (it.kind == 11) {
                    PostActivity.open(c, it.id, it.title);
                } else if (it.kind == 12) {
                    TopicActivity.open(c, "", it.title);
                } else if (it.kind == 20) {
                    // 观看历史：点一下直接接着上次的位置播，不用再进详情点一次
                    PlayerActivity.open(c, it.id, it.title, Math.max(1, it.ep),
                            Math.max(0L, it.posMs));
                } else {
                    DetailActivity.open(c, it.id);
                }
            });
            row.setOnLongClickListener(v -> {
                int pos = rv.getChildAdapterPosition(row);
                if (pos == RecyclerView.NO_POSITION) return false;
                if (!selecting) enterSelect(pos);
                return true;
            });
            return new H(row);
        }

        @Override
        public void onBindViewHolder(@NonNull H h, int position) {
            Item it = items.get(position);
            h.title.setText(it.title);
            if (it.hasNew) {
                SpannableString sp = new SpannableString(it.meta);
                int idx = it.meta.indexOf("有更新");
                if (idx >= 0) {
                    sp.setSpan(new ForegroundColorSpan(Ui.C_AMBER), idx, it.meta.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                h.meta.setText(sp);
            } else {
                h.meta.setText(it.meta);
            }
            ImageLoader.load(h.cover, it.cover);

            if (it.downloading) {
                h.dlBox.setVisibility(View.VISIBLE);
                h.bar.setProgress(it.percent);
                h.dlLine.setText(it.dlLine);
            } else {
                h.dlBox.setVisibility(View.GONE);
            }

            if (selecting) {
                h.mark.setVisibility(View.VISIBLE);
                boolean on = selected.contains(position);
                h.mark.setText(on ? "●" : "○");
                h.mark.setTextColor(on ? Ui.C_AMBER : Ui.C_DIM);
            } else {
                h.mark.setVisibility(View.GONE);
            }
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    /** 细进度条：4dp 高，圆角背景 + 琥珀填充 */
    static class MiniBar extends View {
        private final android.graphics.Paint bgPaint = new android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint fgPaint = new android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG);
        private float ratio = 0f;

        MiniBar(Context c) {
            super(c);
            bgPaint.setColor(0x1FFFFFFF);
            fgPaint.setColor(Ui.C_AMBER);
        }

        void setProgress(int pct) {
            float r = Math.max(0f, Math.min(100, pct)) / 100f;
            if (Math.abs(r - ratio) < 0.001f) return;
            ratio = r;
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas cv) {
            float h = getHeight();
            float w = getWidth();
            float rad = h / 2f;
            cv.drawRoundRect(0, 0, w, h, rad, rad, bgPaint);
            if (ratio > 0f) {
                float fw = Math.max(h, w * ratio);
                cv.drawRoundRect(0, 0, Math.min(w, fw), h, rad, rad, fgPaint);
            }
        }
    }
}
