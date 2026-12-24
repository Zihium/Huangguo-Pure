package com.huangguo.pure;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 缓存清理：应用缓存 / 观看记录 / 已缓存视频（设置 → 缓存清理 下拉进入） */
public final class CleanHelper {

    private CleanHelper() {
    }

    /** 单个下载项 */
    private static class DlItem {
        final Uri uri;
        final String name;
        final long size;
        /** 所属剧名（MediaStore 的 RELATIVE_PATH 最后一段），一级菜单按它分组 */
        final String series;
        boolean checked;

        DlItem(Uri uri, String name, long size, String series) {
            this.uri = uri;
            this.name = name;
            this.size = size;
            this.series = series;
        }
    }

    /**
     * 缓存总账文字：离线缓存 X（N 部）· 临时缓存 Y。
     * 会查 MediaStore 并遍历缓存目录，请在后台线程调用。
     */
    public static String usageSummary(Context c) {
        if (c == null) return "";
        long dlBytes = 0L;
        java.util.Set<String> series = new java.util.HashSet<>();
        try {
            List<DlItem> items = queryDownloads(c);
            for (DlItem it : items) {
                if (it == null) continue;
                dlBytes += Math.max(0L, it.size);
                if (it.series != null && !it.series.isEmpty()) series.add(it.series);
            }
        } catch (Exception ignored) {
        }
        long temp = dirSize(c.getCacheDir()) + dirSize(c.getCodeCacheDir());
        return "离线缓存 " + Ui.fmtSize(dlBytes) + "（" + series.size() + " 部） · 临时缓存 " + Ui.fmtSize(temp);
    }

    private static long dirSize(File f) {
        if (f == null || !f.exists()) return 0L;
        if (f.isFile()) return f.length();
        long s = 0L;
        File[] ch = f.listFiles();
        if (ch != null) for (File k : ch) s += dirSize(k);
        return s;
    }

    /** 清理缓存：弹确认框（提醒会清观看记录、不影响收藏），确认后清 cacheDir + 观看历史 */
    public static void showClearCache(final Context c) {        LinearLayout box = dialogContent(c);
        TextView title = Ui.bold(c, "清理缓存", 17f, Ui.C_TEXT);
        box.addView(title);

        TextView msg = Ui.text(c,
                "将清理应用观看视频 / 图文产生的缓存，并清空观看历史。\n\n收藏内容不受影响。",
                13f, Ui.C_SUB);
        LinearLayout.LayoutParams mp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.topMargin = Ui.dp(c, 14);
        msg.setLineSpacing(Ui.dp(c, 4), 1f);
        box.addView(msg, mp);

        final FrameLayout[] overlayRef = new FrameLayout[1];
        LinearLayout btns = dialogButtons(c, overlayRef,
                new String[]{"取消", "确认清理"},
                new Runnable[]{null, () -> {
                    long freed = clearCacheDir(c);
                    Store.get(c).clearHistory();
                    Toast.makeText(c, "已清理缓存 · 释放 " + Ui.fmtSize(freed), Toast.LENGTH_SHORT).show();
                }});
        box.addView(btns);
        showGlassDialog(c, box, overlayRef);
    }

    /**
     * 递归删除 cacheDir 内容，返回释放字节数。
     *
     * 顺序很重要（对齐 Media3 / Glide 的清理做法）：
     *  1. 先 release 播放器的 SimpleCache —— 它握着 media_cache 的文件锁与索引文件，
     *     带着锁删目录会留下半删状态，下次播放读到坏索引就卡死；
     *  2. 再清图片缓存（内存 LRU + img 目录），这部分不走文件系统遍历，单独统计更准；
     *  3. 最后才删整个 cacheDir / codeCache，把剩下的边角料一起收掉。
     */
    private static long clearCacheDir(Context c) {
        PlayerActivity.releaseMediaCacheForClean();
        long freed = ImageLoader.clear();
        long[] rest = {0L};
        deleteDir(c.getCacheDir(), rest);
        deleteDir(c.getCodeCacheDir(), rest);
        return freed + rest[0];
    }

    private static void deleteDir(File dir, long[] freed) {
        if (dir == null || !dir.exists()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f.isDirectory()) {
                deleteDir(f, freed);
            } else {
                long len = f.length();
                if (f.delete()) freed[0] += len;
            }
        }
    }

    /** 清理下载文件：列出 Download/Huangguo 下的视频，勾选后删除 */
    /** 从相对路径 / 绝对路径里取「剧名」这一级目录 */
    private static String seriesOf(String path) {
        if (path == null || path.trim().isEmpty()) return "未分类";
        String p = path.trim();
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        int idx = p.lastIndexOf('/');
        String last = idx >= 0 ? p.substring(idx + 1) : p;
        // RELATIVE_PATH 结尾是目录名；DATA 结尾是文件名，取上一级
        if (last.contains(".")) {
            p = idx >= 0 ? p.substring(0, idx) : p;
            idx = p.lastIndexOf('/');
            last = idx >= 0 ? p.substring(idx + 1) : p;
        }
        return last.isEmpty() ? "未分类" : last;
    }

    /**
     * 删除已缓存视频：两级菜单。
     * 一级是剧名（带总集数 / 总大小，点一下展开），二级是这一部的每一集。
     * 删文件的同时把「离线缓存」表里的记录一起清掉，列表不会留下空壳。
     */
    public static void showDownloads(final Context c) {
        final List<DlItem> items = queryDownloads(c);

        LinearLayout box = dialogContent(c);
        TextView title = Ui.bold(c, items.isEmpty() ? "暂无已缓存视频" : "删除已缓存视频",
                16f, Ui.C_TEXT);
        box.addView(title);

        if (items.isEmpty()) {
            TextView hint = Ui.text(c, "你还没有下载过视频。", 12.5f, Ui.C_DIM);
            LinearLayout.LayoutParams hp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            hp.topMargin = Ui.dp(c, 12);
            box.addView(hint, hp);
            final FrameLayout[] ref0 = new FrameLayout[1];
            box.addView(dialogButtons(c, ref0, new String[]{"知道了"}, new Runnable[]{null}));
            showGlassDialog(c, box, ref0);
            return;
        }

        // 按剧名分组，保持查询顺序
        final List<String> groups = new ArrayList<>();
        final List<List<DlItem>> grouped = new ArrayList<>();
        for (DlItem it : items) {
            int g = groups.indexOf(it.series);
            if (g < 0) {
                groups.add(it.series);
                List<DlItem> list = new ArrayList<>();
                list.add(it);
                grouped.add(list);
            } else {
                grouped.get(g).add(it);
            }
        }

        final List<CheckBox> checks = new ArrayList<>();
        ScrollView sv = new ScrollView(c);
        LinearLayout list = Ui.col(c);
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(c, 10);

        for (int g = 0; g < groups.size(); g++) {
            final List<DlItem> eps = grouped.get(g);
            long total = 0;
            for (DlItem it : eps) total += it.size;

            // 一级：剧名 + 集数 + 体积 + 箭头
            LinearLayout head = Ui.row(c);
            head.setPadding(Ui.dp(c, 10), Ui.dp(c, 11), Ui.dp(c, 10), Ui.dp(c, 11));
            head.setBackground(Ui.subtle(c, Ui.dp(c, 12)));
            head.setClickable(true);

            LinearLayout texts = Ui.col(c);
            LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.weight = 1f;
            head.addView(texts, tp);

            TextView name = Ui.bold(c, groups.get(g), 13f, Ui.C_TEXT);
            name.setMaxLines(1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            texts.addView(name);

            TextView sub = Ui.text(c, eps.size() + " 集 · " + Ui.fmtSize(total), 10.5f, Ui.C_DIM);
            LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.topMargin = Ui.dp(c, 3);
            texts.addView(sub, sp);

            final TextView arrow = Ui.text(c, "›", 15f, Ui.C_DIM);
            arrow.setPadding(Ui.dp(c, 8), 0, 0, 0);
            head.addView(arrow);
            list.addView(head, lp);

            // 二级：每集（默认收起）
            final LinearLayout body = Ui.col(c);
            body.setVisibility(View.GONE);
            for (final DlItem it : eps) {
                CheckBox cb = new CheckBox(c);
                cb.setText(it.name + "  (" + Ui.fmtSize(it.size) + ")");
                cb.setTextColor(Ui.C_TEXT);
                cb.setTextSize(12f);
                cb.setPadding(Ui.dp(c, 20), Ui.dp(c, 7), Ui.dp(c, 4), Ui.dp(c, 7));
                cb.setChecked(false);
                cb.setOnCheckedChangeListener((b, checked) -> it.checked = checked);
                checks.add(cb);
                body.addView(cb, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            list.addView(body, lp);

            head.setOnClickListener(v -> {
                boolean open = body.getVisibility() != View.VISIBLE;
                body.setVisibility(open ? View.VISIBLE : View.GONE);
                arrow.setText(open ? "⌄" : "›");
            });
        }

        sv.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int listH = Ui.dp(c, Math.min(360, (items.size() + groups.size()) * 44 + 16));
        box.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, listH));

        final FrameLayout[] overlayRef = new FrameLayout[1];
        LinearLayout btns = dialogButtons(c, overlayRef,
                new String[]{"取消", "删除所选"},
                new Runnable[]{null, () -> {
                    int n = 0;
                    long freed = 0L;
                    for (DlItem it : items) {
                        if (!it.checked) continue;
                        if (deleteUri(c, it.uri)) {
                            n++;
                            freed += it.size;
                            // 文件删了，缓存记录也要跟着删，否则列表里还是「已缓存 N 集」
                            long vid = videoIdOfSeries(c, it.series);
                            int ep = episodeOfName(it.name);
                            if (vid > 0 && ep > 0) {
                                Store.get(c).removeCachedEpisodes(vid,
                                        java.util.Collections.singletonList(ep));
                            }
                        }
                    }
                    Toast.makeText(c, n == 0 ? "没有选择要删除的集"
                                    : "已删除 " + n + " 个文件 · 释放 " + Ui.fmtSize(freed),
                            Toast.LENGTH_SHORT).show();
                }});
        box.addView(btns);
        showGlassDialog(c, box, overlayRef);
    }

    /** 剧名（MediaStore 目录名）→ cached 表里的 videoId */
    private static long videoIdOfSeries(Context c, String series) {
        if (series == null || series.isEmpty()) return 0L;
        for (Store.Cached k : Store.get(c).cachedList()) {
            if (MediaSave.sanitize(k.title).equals(series)) return k.id;
        }
        return 0L;
    }

    /** 从「第3集.ts」「第3集.mp4」里取出 3 */
    private static int episodeOfName(String name) {
        if (name == null) return 0;
        try {
            int a = name.indexOf('第');
            int b = name.indexOf('集');
            if (a >= 0 && b > a + 1) {
                return Integer.parseInt(name.substring(a + 1, b).trim());
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    // -------------------------------------------------- 离线缓存按集删除

    /**
     * 离线缓存的删除入口：三个按钮 —— 取消 / 选集 / 全部删除。
     * 「选集」只删勾中的那几集；「全部删除」把这部剧所有缓存文件一起删掉。
     */
    public static void confirmCacheDelete(final Activity act, final long videoId,
                                          final String title, final Runnable onDone) {
        if (act == null || act.isFinishing()) return;
        LinearLayout box = dialogContent(act);
        box.addView(Ui.bold(act, "删除离线缓存", 16f, Ui.C_TEXT));

        TextView msg = Ui.text(act,
                "「选集」可以只删某几集；「全部删除」会删掉「"
                        + (title == null ? "" : title) + "」的所有缓存视频文件。",
                12.5f, Ui.C_SUB);
        msg.setLineSpacing(Ui.dp(act, 3), 1f);
        LinearLayout.LayoutParams mp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.topMargin = Ui.dp(act, 10);
        box.addView(msg, mp);

        final FrameLayout[] ref = new FrameLayout[1];
        box.addView(dialogButtons(act, ref, new String[]{"取消", "选集", "全部删除"},
                new Runnable[]{null,
                        () -> showDeleteEpisodes(act, videoId, title, onDone),
                        () -> {
                            deleteAllEpisodes(act, videoId);
                            if (onDone != null) onDone.run();
                        }}));
        showGlassDialog(act, box, ref);
    }

    /** 选集删除：列出这部剧已缓存的集，勾选后删除对应文件与记录 */
    public static void showDeleteEpisodes(final Context c, final long videoId,
                                          final String title, final Runnable onDone) {
        final Store store = Store.get(c);
        final List<Integer> eps = new ArrayList<>(store.cachedEps(videoId));

        LinearLayout box = dialogContent(c);
        TextView head = Ui.bold(c, "选择要删除的集", 16f, Ui.C_TEXT);
        box.addView(head);

        TextView sub = Ui.text(c, title == null || title.isEmpty() ? "离线缓存" : title,
                11.5f, Ui.C_DIM);
        LinearLayout.LayoutParams sp0 = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp0.topMargin = Ui.dp(c, 4);
        box.addView(sub, sp0);

        final FrameLayout[] overlayRef = new FrameLayout[1];
        if (eps.isEmpty()) {
            TextView hint = Ui.text(c, "这部剧没有已缓存的集。", 12.5f, Ui.C_DIM);
            LinearLayout.LayoutParams hp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            hp.topMargin = Ui.dp(c, 12);
            box.addView(hint, hp);
            box.addView(dialogButtons(c, overlayRef, new String[]{"知道了"},
                    new Runnable[]{null}));
            showGlassDialog(c, box, overlayRef);
            return;
        }

        ScrollView sv = new ScrollView(c);
        LinearLayout list = Ui.col(c);
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(c, 10);

        final List<CheckBox> boxes = new ArrayList<>();
        for (Integer ep : eps) {
            long size = store.localSize(videoId, ep);
            CheckBox cb = new CheckBox(c);
            cb.setText(size > 0
                    ? "第 " + ep + " 集  (" + Ui.fmtSize(size) + ")"
                    : "第 " + ep + " 集");
            cb.setTextColor(Ui.C_TEXT);
            cb.setTextSize(12f);
            cb.setPadding(Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6));
            cb.setChecked(false);
            boxes.add(cb);
            list.addView(cb, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        sv.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(c, Math.min(320, eps.size() * 46 + 8))));

        box.addView(dialogButtons(c, overlayRef, new String[]{"取消", "删除所选"},
                new Runnable[]{null, () -> {
                    int n = 0;
                    long freed = 0L;
                    for (int i = 0; i < boxes.size() && i < eps.size(); i++) {
                        if (!boxes.get(i).isChecked()) continue;
                        int ep = eps.get(i);
                        long size = store.localSize(videoId, ep);
                        String uri = store.localFile(videoId, ep);
                        if (uri != null && MediaSave.delete(c, uri)) {
                            n++;
                            freed += size;
                        }
                        Store.get(c).removeCachedEpisodes(videoId,
                                java.util.Collections.singletonList(ep));
                    }
                    Toast.makeText(c, n == 0 ? "没有选择要删除的集"
                                    : "已删除 " + n + " 集 · 释放 " + Ui.fmtSize(freed),
                            Toast.LENGTH_SHORT).show();
                    if (onDone != null) onDone.run();
                }}));
        showGlassDialog(c, box, overlayRef);
    }

    /** 删掉一部剧的全部缓存文件与记录 */
    public static void deleteAllEpisodes(Context c, long videoId) {
        Store store = Store.get(c);
        int n = 0;
        long freed = 0L;
        for (Integer ep : new ArrayList<>(store.cachedEps(videoId))) {
            String uri = store.localFile(videoId, ep);
            long size = store.localSize(videoId, ep);
            if (uri != null && MediaSave.delete(c, uri)) {
                n++;
                freed += size;
            }
        }
        store.removeCached(videoId);
        Toast.makeText(c, n == 0 ? "已删除缓存记录"
                        : "已删除 " + n + " 集 · 释放 " + Ui.fmtSize(freed),
                Toast.LENGTH_SHORT).show();
    }

    // -------------------------------------------------- 液态玻璃弹层

    /** 弹层内容容器：去 padding 由卡片统一 */
    private static LinearLayout dialogContent(Context c) {
        LinearLayout box = Ui.col(c);
        box.setPadding(Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 2));
        return box;
    }

    /** 底部按钮行：玻璃 chip，主按钮用强调色文字 */
    private static LinearLayout dialogButtons(Context c, final FrameLayout[] overlayRef,
                                              String[] labels, Runnable[] actions) {
        LinearLayout row = Ui.row(c);
        LinearLayout.LayoutParams rp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = Ui.dp(c, 18);
        row.setLayoutParams(rp);
        View spacer = new View(c);
        LinearLayout.LayoutParams sp = Ui.lp(0, 1);
        sp.weight = 1f;
        row.addView(spacer, sp);
        for (int i = 0; i < labels.length; i++) {
            final String label = labels[i];
            final Runnable action = actions[i];
            boolean primary = i == labels.length - 1;
            TextView btn = Ui.bold(c, label, 12.5f,
                    primary ? Ui.accentBright() : Ui.C_SUB);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(Ui.dp(c, 18), Ui.dp(c, 8), Ui.dp(c, 18), Ui.dp(c, 8));
            btn.setBackground(Ui.stroke(Ui.chipFill(), Ui.chipStroke(), Ui.dp(c, 16), 1));
            btn.setClickable(true);
            btn.setOnClickListener(v -> {
                // 先用 post 排到下一帧再关弹窗：直接在这里 remove，本次 ACTION_UP
                // 会落到下面被遮住的列表行上，看起来像「点一下同时点了两个东西」
                v.post(() -> {
                    if (overlayRef[0] != null && overlayRef[0].getParent() instanceof ViewGroup) {
                        ((ViewGroup) overlayRef[0].getParent()).removeView(overlayRef[0]);
                    }
                    if (action != null) action.run();
                });
            });
            LinearLayout.LayoutParams bp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    Ui.dp(c, 34));
            if (i > 0) bp.leftMargin = Ui.dp(c, 10);
            row.addView(btn, bp);
        }
        return row;
    }

    /** 居中液态玻璃弹层：暗化 scrim + liquidPanel 卡片，点外部不关闭（显式按钮关闭） */
    private static void showGlassDialog(final Context c, View content,
                                        final FrameLayout[] overlayRef) {
        if (!(c instanceof Activity)) return;
        final Activity act = (Activity) c;
        FrameLayout overlay = new FrameLayout(c);
        overlay.setBackgroundColor(Ui.darkGlass ? 0x8C000000 : 0x66DCE4EF);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> { /* 点外部不关闭，与原 AlertDialog 一致 */ });

        FrameLayout cardWrap = new FrameLayout(c);
        cardWrap.setBackground(Ui.liquidPanel(c, Ui.dp(c, 20)));
        int pad = Ui.dp(c, 22);
        cardWrap.setPadding(pad, pad, pad, pad);
        cardWrap.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                Ui.dialogWidthPx(c, Ui.W_DIALOG_MIN, Ui.W_DIALOG), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        overlay.addView(cardWrap, clp);
        overlayRef[0] = overlay;
        act.getWindow().getDecorView().post(() -> {
            try {
                act.getWindow().addContentView(overlay,
                        new ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT));
            } catch (Throwable ignore) {
            }
        });
    }

    /** 查询 MediaStore.Downloads 中本应用下载目录（Download/Huangguo%）的视频 */
    private static List<DlItem> queryDownloads(Context c) {
        List<DlItem> out = new ArrayList<>();
        ContentResolver cr = c.getContentResolver();
        Uri uri;
        String[] proj;
        String sel;
        String[] args;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            proj = new String[]{MediaStore.Downloads._ID,
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.SIZE,
                    MediaStore.Downloads.RELATIVE_PATH};
            sel = MediaStore.Downloads.RELATIVE_PATH + " LIKE ?";
            args = new String[]{"Download/Huangguo%"};
        } else {
            uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            proj = new String[]{MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.SIZE,
                    MediaStore.Video.Media.DATA};
            sel = MediaStore.Video.Media.DATA + " LIKE ?";
            args = new String[]{"%Huangguo%"};
        }
        Cursor cur = null;
        try {
            cur = cr.query(uri, proj, sel, args, MediaStore.MediaColumns.DATE_ADDED + " DESC");
            if (cur == null) return out;
            int iId = cur.getColumnIndex(proj[0]);
            int iName = cur.getColumnIndex(proj[1]);
            int iSize = cur.getColumnIndex(proj[2]);
            int iPath = cur.getColumnIndex(proj[3]);
            while (cur.moveToNext()) {
                long id = iId >= 0 ? cur.getLong(iId) : -1;
                String name = iName >= 0 ? cur.getString(iName) : "下载视频";
                long size = iSize >= 0 ? cur.getLong(iSize) : 0;
                if (id < 0) continue;
                String path = iPath >= 0 ? cur.getString(iPath) : "";
                out.add(new DlItem(
                        Uri.withAppendedPath(uri, String.valueOf(id)),
                        name == null ? "下载视频" : name, size, seriesOf(path)));
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) cur.close();
        }
        return out;
    }

    private static boolean deleteUri(Context c, Uri uri) {
        try {
            return c.getContentResolver().delete(uri, null, null) > 0;
        } catch (Throwable t) {
            return false;
        }
    }
}
