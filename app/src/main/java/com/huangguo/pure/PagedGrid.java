package com.huangguo.pure;

import android.content.Context;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/** 可翻页的海报网格容器（下拉刷新由页面顶部按钮触发，避免额外依赖） */
public class PagedGrid extends FrameLayout {

    public interface Source {
        void load(int page, Api.Cb<Models.Page> cb);
    }

    private final RecyclerView rv;
    private final TextView status;
    private final TextView loadingTip;
    private final FeedAdapter adapter;
    private final GridLayoutManager glm;
    /** 手机竖屏基准列数；宽屏按可用宽度自动增加列数 */
    private final int minSpan;
    private int span;

    private Source source;
    private int page = 0;
    private int pages = 1;
    private boolean busy = false;
    private boolean firstLoaded = false;

    /** 同 span 的页面共用回收池：进分类/排行/话题页不用重建 item view */
    private static final java.util.Map<Integer, RecyclerView.RecycledViewPool> POOLS =
            new java.util.concurrent.ConcurrentHashMap<>();

    static RecyclerView.RecycledViewPool pool(int span) {
        RecyclerView.RecycledViewPool p = POOLS.get(span);
        if (p != null) return p;
        RecyclerView.RecycledViewPool fresh = new RecyclerView.RecycledViewPool();
        fresh.setMaxRecycledViews(0, 8);
        RecyclerView.RecycledViewPool old = POOLS.putIfAbsent(span, fresh);
        return old != null ? old : fresh;
    }

    public PagedGrid(Context c, int span, FeedAdapter.OnOpen open) {
        super(c);
        minSpan = Math.max(1, span);
        this.span = minSpan;
        adapter = new FeedAdapter(span, open);
        rv = new RecyclerView(c);
        glm = new GridLayoutManager(c, span);
        glm.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                return adapter.spanOf(position);
            }
        });
        rv.setLayoutManager(glm);
        rv.setAdapter(adapter);
        // 自身尺寸由父布局定死，内容增删不会改变它 → 省掉每帧的 requestLayout 探测
        rv.setHasFixedSize(true);
        // 多留几屏离屏卡：滚动时少一次 bind 就少一次图片 tag 校验与文字重排
        rv.setItemViewCacheSize(8);
        // 同 span 的所有分页网格共用一个回收池：进入二级页时不用重新建 View
        rv.setRecycledViewPool(pool(span));
        rv.setClipToPadding(false);
        rv.setPadding(Ui.dp(c, 9), Ui.dp(c, 4), Ui.dp(c, 9), Ui.dp(c, 96));
        rv.setOverScrollMode(OVER_SCROLL_NEVER);
        addView(rv, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        status = Ui.text(c, "", 13f, Ui.C_SUB);
        status.setGravity(Gravity.CENTER);
        status.setPadding(Ui.dp(c, 24), Ui.dp(c, 24), Ui.dp(c, 24), Ui.dp(c, 24));
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT);
        sp.gravity = Gravity.CENTER;
        addView(status, sp);

        loadingTip = Ui.text(c, "加载中…", 11.5f, Ui.C_DIM);
        loadingTip.setGravity(Gravity.CENTER);
        loadingTip.setVisibility(GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                Ui.dp(c, 34));
        lp.gravity = Gravity.BOTTOM;
        lp.bottomMargin = Ui.dp(c, 84);
        addView(loadingTip, lp);

        rv.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (dy <= 0) return;
                int last = glm.findLastVisibleItemPosition();
                if (last >= adapter.getItemCount() - 4 && !busy && page < pages) {
                    load(page + 1);
                }
            }
        });
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateColumns(w);
    }

    /**
     * 按可用宽度实时决定列数：折叠外屏 / 普通手机保持传进来的基准列数；
     * 展开态大屏按每列约 168dp 自动加列（698dp 宽 → 4 列）。
     */
    private void updateColumns(int widthPx) {
        if (widthPx <= 0) return;
        float dpW = widthPx / getResources().getDisplayMetrics().density;
        int target = Math.max(minSpan, Math.round(dpW / 168f));
        target = Math.min(target, 6);
        // 每列至少留约 112dp，避免超宽屏排得过密
        target = Math.min(target, Math.max(minSpan, (int) (dpW / 112f)));
        if (target == span) return;
        span = target;
        adapter.setSpan(span);
        glm.setSpanCount(span);
        rv.setRecycledViewPool(pool(span));
        adapter.notifyDataSetChanged();
    }

    public FeedAdapter adapter() {
        return adapter;
    }

    public RecyclerView recycler() {
        return rv;
    }

    public void setSource(Source s) {
        this.source = s;
    }

    public void clear() {
        adapter.clearAll();
        page = 0;
        pages = 1;
        firstLoaded = false;
        status.setVisibility(GONE);
    }

    public void reload() {
        clear();
        loadingTip.setVisibility(GONE);
        status.setText("加载中…");
        status.setVisibility(VISIBLE);
        load(1);
    }

    private void load(final int p) {
        if (source == null || busy) return;
        busy = true;
        loadingTip.setVisibility(p > 1 ? VISIBLE : GONE);
        source.load(p, new Api.Cb<Models.Page>() {
            @Override
            public void ok(Models.Page data) {
                busy = false;
                loadingTip.setVisibility(GONE);
                page = p;
                pages = Math.max(1, data.pages);
                firstLoaded = true;
                adapter.addVideos(data.items);
                // 见过的剧名顺手进本地拼音索引：之后输入首字母或全拼也能搜到
                if (data.items != null && !data.items.isEmpty()) {
                    try {
                        Store.get(getContext()).rememberVideos(data.items);
                    } catch (Exception ignored) {
                    }
                }
                if (p == 1) status.setVisibility(adapter.getItemCount() == 0 ? VISIBLE : GONE);
                if (adapter.getItemCount() == 0) status.setText("暂无内容");
                if (p == 1 && data.items.isEmpty()) status.setText("暂无内容，稍后再试");
            }

            @Override
            public void err(String msg) {
                busy = false;
                loadingTip.setVisibility(GONE);
                if (!firstLoaded) {
                    status.setVisibility(VISIBLE);
                    status.setText("加载失败：" + msg + "\n点此重试");
                    status.setOnClickListener(v -> reload());
                }
            }
        });
    }

    /** 首页：先注入头部行，再拉第一页 */
    public void reloadWithHeader(java.util.List<FeedAdapter.Row> header) {
        adapter.clearAll();
        for (FeedAdapter.Row r : header) adapter.addHead(r);
        page = 0;
        pages = 1;
        load(1);
    }

    public void showEmpty(String text) {
        status.setVisibility(VISIBLE);
        status.setText(text);
    }

    /** 让网格左右两侧留白一致 */
    public void setColumnGap(int dp) {
        rv.setPadding(Ui.dp(getContext(), dp), Ui.dp(getContext(), 4),
                Ui.dp(getContext(), dp), Ui.dp(getContext(), 96));
        int span = glm.getSpanCount();
        glm.setSpanCount(span);
        adapter.notifyDataSetChanged();
    }

    public void scrollToTop() {
        rv.scrollToPosition(0);
    }

    public void setStatus(String text) {
        status.setText(text);
        status.setVisibility(VISIBLE);
        status.setOnClickListener(null);
    }

    public void hideStatus() {
        status.setVisibility(GONE);
    }
}
