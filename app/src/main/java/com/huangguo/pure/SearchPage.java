package com.huangguo.pure;

import android.content.Context;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 搜索页：本地搜索历史（单删 / 清空）+ 热搜 + 分区/评分筛选 + 热播榜。
 */
public class SearchPage extends FrameLayout {

    private final PagedGrid grid;
    private final LinearLayout hotBar;
    private final EditText input;
    private final TextView hint;
    private final LinearLayout rankBox;
    private final ScrollView rankScroll;
    private final LinearLayout historyBox;
    private final LinearLayout filterBar;
    private final TextView cateBtn;
    private final TextView scoreBtn;
    private String keyword = "";
    private Runnable onClose;
    private Runnable onOpenRank;

    private List<Models.Category> categories = new ArrayList<>();
    private long filterCateId = 0L;
    private String filterCateName = "";
    private double filterMinScore = 0.0;
    private final Map<Integer, Integer> nextRawCursor = new HashMap<>();

    public SearchPage(Context c, View backdrop) {
        super(c);
        LinearLayout root = Ui.col(c);
        addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(c);
        head.setPadding(Ui.dp(c, 18), Ui.dp(c, 10), Ui.dp(c, 14), Ui.dp(c, 2));
        root.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 52)));
        head.addView(Ui.bold(c, "搜索", 20f, Ui.C_TEXT));

        TextView chip = Ui.text(c, "全站检索", 9.5f, Ui.C_AMBER);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(Ui.dp(c, 7), Ui.dp(c, 3), Ui.dp(c, 7), Ui.dp(c, 3));
        chip.setBackground(Ui.stroke(Ui.accentFill(), Ui.accentStroke(), Ui.dp(c, 8), 1));
        LinearLayout.LayoutParams clp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dp(c, 9);
        head.addView(chip, clp);

        View gap = new View(c);
        LinearLayout.LayoutParams glp = Ui.lp(0, 1);
        glp.weight = 1f;
        head.addView(gap, glp);

        GlassSurface close = new GlassSurface(c, 18, Ui.darkGlass ? 0x4A0A0E15 : 0x1A1A2332, 8);
        if (backdrop != null) close.bind(backdrop);
        ImageView ci = new ImageView(c);
        ci.setImageResource(R.drawable.ic_close);
        ci.setColorFilter(Ui.C_TEXT);
        close.addView(ci, new FrameLayout.LayoutParams(
                Ui.dp(c, 16), Ui.dp(c, 16), Gravity.CENTER));
        close.setClickable(true);
        close.setOnClickListener(v -> {
            if (onClose != null) onClose.run();
        });
        head.addView(close, Ui.lp(Ui.dp(c, 36), Ui.dp(c, 36)));

        LinearLayout box = Ui.row(c);
        box.setBackground(Ui.panelGlass(c, Ui.dp(c, 22)));
        box.setPadding(Ui.dp(c, 14), 0, Ui.dp(c, 6), 0);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 44));
        boxLp.leftMargin = Ui.dp(c, 16);
        boxLp.rightMargin = Ui.dp(c, 16);
        boxLp.topMargin = Ui.dp(c, 6);
        root.addView(box, boxLp);

        ImageView icon = new ImageView(c);
        icon.setImageResource(R.drawable.ic_search);
        icon.setColorFilter(Ui.C_SUB);
        box.addView(icon, Ui.lp(Ui.dp(c, 17), Ui.dp(c, 17)));

        input = new EditText(c);
        input.setHint("搜剧名 / 标签 / 作者");
        input.setHintTextColor(Ui.darkGlass ? 0xFF7F8896 : 0xFF7A879B);
        input.setTextColor(Ui.titleText());
        input.setTextSize(13.5f);
        input.setSingleLine(true);
        input.setBackground(null);
        input.setPadding(Ui.dp(c, 10), 0, Ui.dp(c, 10), 0);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        LinearLayout.LayoutParams ip = Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT);
        ip.weight = 1f;
        box.addView(input, ip);

        TextView go = Ui.bold(c, "搜索", 12f, Ui.onAmber());
        go.setGravity(Gravity.CENTER);
        go.setBackground(Ui.round(Ui.C_AMBER, Ui.dp(c, 16)));
        go.setPadding(Ui.dp(c, 16), Ui.dp(c, 7), Ui.dp(c, 16), Ui.dp(c, 7));
        box.addView(go, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(c, 30)));

        HorizontalScrollView hs = new HorizontalScrollView(c);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setPadding(Ui.dp(c, 14), Ui.dp(c, 10), Ui.dp(c, 14), Ui.dp(c, 2));
        hotBar = Ui.row(c);
        hs.addView(hotBar);
        root.addView(hs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        historyBox = Ui.col(c);
        historyBox.setPadding(Ui.dp(c, 16), Ui.dp(c, 4), Ui.dp(c, 16), Ui.dp(c, 4));
        root.addView(historyBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        filterBar = Ui.row(c);
        filterBar.setGravity(Gravity.CENTER_VERTICAL);
        filterBar.setPadding(Ui.dp(c, 16), Ui.dp(c, 6), Ui.dp(c, 16), Ui.dp(c, 4));
        filterBar.setVisibility(GONE);
        root.addView(filterBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        cateBtn = filterPill(c, "分区：全部 ▾");
        cateBtn.setOnClickListener(v -> showCateMenu());
        filterBar.addView(cateBtn);

        scoreBtn = filterPill(c, "评分：不限 ▾");
        scoreBtn.setOnClickListener(v -> showScoreMenu());
        LinearLayout.LayoutParams slp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = Ui.dp(c, 10);
        filterBar.addView(scoreBtn, slp);

        FrameLayout box2 = new FrameLayout(c);
        root.addView(box2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        grid = new PagedGrid(c, 2, v -> DetailActivity.open(c, v.id));
        grid.setSource(this::loadFiltered);
        grid.setVisibility(View.GONE);
        box2.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        rankScroll = new ScrollView(c);
        rankScroll.setClipToPadding(false);
        rankScroll.setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 96));
        box2.addView(rankScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        rankBox = Ui.col(c);
        rankScroll.addView(rankBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        hint = Ui.text(c, "输入关键词开始搜索", 13f, Ui.C_DIM);
        hint.setGravity(Gravity.CENTER);
        hint.setVisibility(GONE);
        box2.addView(hint, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        go.setOnClickListener(v -> doSearch());
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                if (s.toString().trim().isEmpty() && (!keyword.isEmpty()
                        || filterBar.getVisibility() == View.VISIBLE)) {
                    keyword = "";
                    buildHistory();
                    filterBar.setVisibility(View.GONE);
                    hint.setVisibility(View.GONE);
                    grid.setVisibility(View.GONE);
                    rankScroll.setVisibility(View.VISIBLE);
                }
            }
            @Override public void afterTextChanged(android.text.Editable e) { }
        });
        input.setOnEditorActionListener((v, actionId, ev) -> {
            doSearch();
            return true;
        });

        buildHistory();
        loadCategories();
        loadHot();
        loadRank();
    }

    private static TextView filterPill(Context c, String text) {
        TextView t = Ui.bold(c, text, 11.5f, Ui.C_AMBER);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(c, 12), Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 6));
        t.setBackground(Ui.stroke(Ui.chipFill(), Ui.chipStroke(), Ui.dp(c, 14), 1));
        t.setClickable(true);
        return t;
    }

    private void loadCategories() {
        Api.categories(new Api.Cb<List<Models.Category>>() {
            @Override
            public void ok(List<Models.Category> list) {
                categories = list == null ? new ArrayList<>() : list;
            }

            @Override
            public void err(String msg) {
            }
        });
    }

    private void showCateMenu() {
        if (categories.isEmpty()) {
            loadCategories();
            android.widget.Toast.makeText(getContext(), "分区列表加载中，稍后再试",
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        List<GlassMenu.Item> items = new ArrayList<>();
        items.add(new GlassMenu.Item("◎", "全部分区", () -> {
            filterCateId = 0L;
            filterCateName = "";
            refreshFilterLabels();
            doSearch();
        }));
        for (final Models.Category cat : categories) {
            items.add(new GlassMenu.Item("▣", cat.name, () -> {
                filterCateId = cat.id;
                filterCateName = cat.name;
                refreshFilterLabels();
                doSearch();
            }));
        }
        GlassMenu.show(cateBtn, GlassMenu.items(items.toArray(new GlassMenu.Item[0])));
    }

    private void showScoreMenu() {
        final double[] vals = {0.0, 8.0, 8.5, 9.0};
        final String[] labels = {"不限评分", "8.0 分以上", "8.5 分以上", "9.0 分以上"};
        List<GlassMenu.Item> items = new ArrayList<>();
        for (int i = 0; i < vals.length; i++) {
            final double v = vals[i];
            items.add(new GlassMenu.Item("★", labels[i], () -> {
                filterMinScore = v;
                refreshFilterLabels();
                doSearch();
            }));
        }
        GlassMenu.show(scoreBtn, GlassMenu.items(items.toArray(new GlassMenu.Item[0])));
    }

    private void refreshFilterLabels() {
        cateBtn.setText("分区：" + (filterCateId > 0 ? filterCateName : "全部") + " ▾");
        scoreBtn.setText(filterMinScore > 0
                ? "评分：" + String.valueOf(filterMinScore) + "分+ ▾"
                : "评分：不限 ▾");
    }

    // ---------------------------------------------------------------- 本地搜索历史

    private void buildHistory() {
        historyBox.removeAllViews();
        Context c = getContext();
        List<String> words = Store.get(c).searchHistory(12);
        if (words.isEmpty() || !keyword.isEmpty()) {
            historyBox.setVisibility(GONE);
            return;
        }
        historyBox.setVisibility(VISIBLE);
        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        historyBox.addView(head, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        head.addView(Ui.bold(c, "搜索历史", 13f, Ui.C_TEXT));
        View sp = new View(c);
        LinearLayout.LayoutParams spLp = Ui.lp(0, 1);
        spLp.weight = 1f;
        head.addView(sp, spLp);
        TextView clear = Ui.text(c, "清空", 11.5f, Ui.C_SUB);
        clear.setPadding(Ui.dp(c, 8), Ui.dp(c, 6), Ui.dp(c, 2), Ui.dp(c, 6));
        clear.setClickable(true);
        clear.setOnClickListener(v -> {
            Store.get(c).clearSearchHistory();
            buildHistory();
        });
        head.addView(clear);

        GridLayout gridWords = new GridLayout(c);
        gridWords.setColumnCount(2);
        LinearLayout.LayoutParams glp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = Ui.dp(c, 4);
        historyBox.addView(gridWords, glp);

        for (final String w : words) {
            LinearLayout row = Ui.row(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(Ui.subtle(c, Ui.dp(c, 12)));

            TextView word = Ui.text(c, w, 12f, Ui.C_TEXT);
            word.setSingleLine(true);
            word.setEllipsize(TextUtils.TruncateAt.END);
            word.setGravity(Gravity.CENTER_VERTICAL);
            word.setPadding(Ui.dp(c, 10), 0, Ui.dp(c, 2), 0);
            word.setOnClickListener(v -> {
                input.setText(w);
                input.setSelection(w.length());
                doSearch();
            });
            row.addView(word, Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            TextView del = Ui.text(c, "×", 15f, Ui.C_SUB);
            del.setGravity(Gravity.CENTER);
            del.setClickable(true);
            del.setOnClickListener(v -> {
                Store.get(c).deleteSearchHistory(w);
                buildHistory();
            });
            row.addView(del, Ui.lp(Ui.dp(c, 32), ViewGroup.LayoutParams.MATCH_PARENT));

            // 外层再套一层负责整格宽度的 LinearLayout（GridLayout 对直接子项 margin 支持最稳）
            FrameLayout cell = new FrameLayout(c);
            GridLayout.LayoutParams clp = new GridLayout.LayoutParams();
            clp.width = 0;
            clp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            clp.height = GridLayout.LayoutParams.WRAP_CONTENT;
            cell.addView(row, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 36)));
            cell.setPadding(Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3));
            gridWords.addView(cell, clp);
        }
    }

    // ---------------------------------------------------------------- 筛选分页

    private void loadFiltered(int reqPage, Api.Cb<Models.Page> cb) {
        // 拼音式查询（纯字母/数字）：优先查本地索引（见过的剧 + 收藏/历史/缓存），
        // 命中就直接展示，不再让服务端拿拼音干搜；没命中再回退原来的全站检索
        if (reqPage == 1 && Pinyin.isLatinQuery(keyword)) {
            List<Models.Video> hits = Store.get(getContext()).searchLocalByPinyin(keyword);
            if (!hits.isEmpty()) {
                List<Models.Video> keep = new ArrayList<>();
                for (Models.Video v : hits) {
                    if (v == null || v.id <= 0) continue;
                    if (!SearchFilter.matchesScore(v, filterMinScore)) continue;
                    if (filterCateId > 0) {
                        String real = v.cateName;
                        v.cateName = filterCateName;
                        boolean okCate = SearchFilter.matchesCate(v, filterCateName);
                        v.cateName = real == null ? "" : real;
                        if (!okCate) continue;
                    }
                    keep.add(v);
                }
                Models.Page out = new Models.Page();
                out.items.addAll(keep);
                out.page = 1;
                out.pages = 1;
                out.total = keep.size();
                cb.ok(out);
                return;
            }
        }
        int startRaw = nextRawCursor.containsKey(reqPage) ? nextRawCursor.get(reqPage) : reqPage;
        List<Models.Video> acc = new ArrayList<>();
        List<Long> ids = new ArrayList<>();
        fetchFilterStep(reqPage, startRaw, startRaw, acc, ids, cb);
    }

    private void fetchFilterStep(final int reqPage, final int rawCursor, final int startRaw,
                                 final List<Models.Video> acc, final List<Long> ids,
                                 final Api.Cb<Models.Page> cb) {
        Api.Cb<Models.Page> handler = new Api.Cb<Models.Page>() {
            @Override
            public void ok(Models.Page p) {
                if (p == null) {
                    cb.err("搜索返回为空");
                    return;
                }
                int totalRawPages = Math.max(1, p.pages);
                for (Models.Video v : p.items) {
                    if (ids.contains(v.id)) continue;
                    boolean keep;
                    if (filterCateId > 0) {
                        v.cateName = filterCateName;
                        keep = SearchFilter.matchesKeywordInCategory(v, keyword)
                                && SearchFilter.matchesScore(v, filterMinScore);
                    } else {
                        keep = SearchFilter.matchesScore(v, filterMinScore);
                    }
                    if (keep) {
                        ids.add(v.id);
                        acc.add(v);
                    }
                }
                int nextCursor = rawCursor + 1;
                if (acc.size() < 15 && rawCursor < totalRawPages && nextCursor < startRaw + 5) {
                    fetchFilterStep(reqPage, nextCursor, startRaw, acc, ids, cb);
                    return;
                }
                Models.Page out = new Models.Page();
                out.items.addAll(acc);
                out.page = reqPage;
                boolean hasMore = rawCursor < totalRawPages;
                out.pages = hasMore ? reqPage + 1 : reqPage;
                nextRawCursor.put(reqPage + 1, nextCursor);
                cb.ok(out);
            }

            @Override
            public void err(String msg) {
                cb.err(msg);
            }
        };
        if (filterCateId > 0) Api.listByCate(filterCateId, rawCursor, handler);
        else Api.search(keyword, rawCursor, handler);
    }

    // ---------------------------------------------------------------- 榜单与热搜

    private void loadRank() {
        Context c = getContext();
        Api.rank(Api.RANK_HOT, new Api.Cb<List<Models.Video>>() {
            @Override
            public void ok(List<Models.Video> list) {
                rankBox.removeAllViews();
                if (list.isEmpty()) return;
                int n = Math.min(10, list.size());

                LinearLayout head = Ui.row(c);
                head.setPadding(Ui.dp(c, 18), Ui.dp(c, 14), Ui.dp(c, 18), Ui.dp(c, 2));
                rankBox.addView(head);

                head.addView(accentBar(c));
                head.addView(Ui.bold(c, "热播榜 · TOP" + n, 14.5f, Ui.C_TEXT));
                View gap = new View(c);
                LinearLayout.LayoutParams glp = Ui.lp(0, 1);
                glp.weight = 1f;
                head.addView(gap, glp);
                TextView all = Ui.text(c, "去排行页 ›", 11f, Ui.C_DIM);
                all.setPadding(Ui.dp(c, 6), Ui.dp(c, 4), 0, Ui.dp(c, 4));
                all.setClickable(true);
                all.setOnClickListener(v -> {
                    if (onOpenRank != null) {
                        onOpenRank.run();
                    } else if (c instanceof MainActivity) {
                        ((MainActivity) c).selectPrimary(2);
                    }
                });
                head.addView(all);

                for (int i = 0; i < n; i++) {
                    final Models.Video v = list.get(i);
                    final int rank = i + 1;
                    LinearLayout row = Ui.row(c);
                    row.setPadding(Ui.dp(c, 18), Ui.dp(c, 7), Ui.dp(c, 18), Ui.dp(c, 7));
                    row.setClickable(true);
                    row.setOnClickListener(x -> DetailActivity.open(c, v.id));
                    rankBox.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));

                    TextView no = Ui.bold(c, String.valueOf(rank), 12.5f,
                            rank <= 3 ? Ui.onAmber() : Ui.C_SUB);
                    no.setGravity(Gravity.CENTER);
                    no.setBackground(rank <= 3
                            ? Ui.round(Ui.C_GOLD, Ui.dp(c, 11))
                            : Ui.subtle(c, Ui.dp(c, 11)));
                    row.addView(no, Ui.lp(Ui.dp(c, 22), Ui.dp(c, 22)));

                    FrameLayout thumb = new FrameLayout(c);
                    thumb.setClipToOutline(true);
                    thumb.setBackground(new GlassDrawable(Ui.dp(c, 8)));
                    AspectImageView cover = new AspectImageView(c);
                    cover.setRatio(1.32f);
                    thumb.addView(cover, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    ImageLoader.load(cover, v.cover);
                    LinearLayout.LayoutParams tlp = Ui.lp(Ui.dp(c, 40), Ui.dp(c, 53));
                    tlp.leftMargin = Ui.dp(c, 10);
                    row.addView(thumb, tlp);

                    LinearLayout texts = Ui.col(c);
                    LinearLayout.LayoutParams xtp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
                    xtp.weight = 1f;
                    xtp.leftMargin = Ui.dp(c, 10);
                    row.addView(texts, xtp);
                    TextView title = Ui.bold(c, v.title, 12.5f, Ui.C_TEXT);
                    title.setMaxLines(1);
                    title.setEllipsize(TextUtils.TruncateAt.END);
                    texts.addView(title);
                    StringBuilder sb = new StringBuilder();
                    if (v.score > 0) sb.append(v.scoreText()).append(" 分");
                    if (v.epCount > 0) {
                        if (sb.length() > 0) sb.append("  ·  ");
                        sb.append(v.epText());
                    }
                    if (!v.tags.isEmpty()) {
                        if (sb.length() > 0) sb.append("  ·  ");
                        sb.append(v.tags);
                    }
                    TextView meta = Ui.text(c, sb.toString(), 10f, Ui.C_DIM);
                    meta.setMaxLines(1);
                    meta.setEllipsize(TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams mp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    mp.topMargin = Ui.dp(c, 3);
                    texts.addView(meta, mp);
                }
            }

            @Override
            public void err(String msg) {
            }
        });
    }

    private View accentBar(Context c) {
        View v = new View(c);
        v.setBackground(Ui.round(Ui.C_GOLD, Ui.dp(c, 2)));
        LinearLayout.LayoutParams lp = Ui.lp(Ui.dp(c, 3), Ui.dp(c, 14));
        lp.rightMargin = Ui.dp(c, 8);
        v.setLayoutParams(lp);
        return v;
    }

    public void setOnClose(Runnable r) {
        onClose = r;
    }

    public void applyInsets(int top, int bottom) {
        setPadding(0, Math.max(0, top), 0, Math.max(0, bottom));
        requestLayout();
    }

    public void setOnOpenRank(Runnable r) {
        onOpenRank = r;
    }

    public void refresh() {
        buildHistory();
        loadCategories();
        loadHot();
        loadRank();
    }

    private void loadHot() {
        Api.hotWords(new Api.Cb<List<String>>() {
            @Override
            public void ok(List<String> words) {
                buildHot(words);
            }

            @Override
            public void err(String msg) {
                List<String> fallback = new ArrayList<>();
                fallback.add("短剧");
                fallback.add("漫剧");
                buildHot(fallback);
            }
        });
    }

    private void buildHot(List<String> words) {
        hotBar.removeAllViews();
        Context c = getContext();
        for (String w : words) {
            TextView t = Chrome.chip(c, w, false);
            LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(c, 8);
            t.setOnClickListener(v -> {
                input.setText(w);
                input.setSelection(w.length());
                doSearch();
            });
            hotBar.addView(t, lp);
        }
    }

    private void doSearch() {
        String kw = input.getText().toString().trim();
        nextRawCursor.clear();
        if (kw.isEmpty()) {
            keyword = "";
            buildHistory();
            filterBar.setVisibility(View.GONE);
            hint.setVisibility(View.GONE);
            rankScroll.setVisibility(View.VISIBLE);
            grid.setVisibility(View.GONE);
            InputMethodManager imm0 = (InputMethodManager) getContext()
                    .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm0 != null) imm0.hideSoftInputFromWindow(input.getWindowToken(), 0);
            return;
        }
        boolean isNewWord = !kw.equals(keyword);
        keyword = kw;
        if (isNewWord) {
            // 换新关键词时默认不强行保留上一词的分区筛选？保留筛选更连贯，用户可手动切回全部
        }
        Store.get(getContext()).addSearchHistory(kw);
        buildHistory();
        filterBar.setVisibility(View.VISIBLE);
        hint.setVisibility(View.GONE);
        rankScroll.setVisibility(View.GONE);
        grid.setVisibility(View.VISIBLE);
        InputMethodManager imm = (InputMethodManager) getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        grid.clear();
        grid.reload();
    }
}
