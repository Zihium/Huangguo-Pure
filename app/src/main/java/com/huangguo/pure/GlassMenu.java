package com.huangguo.pure;

import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import java.util.List;

/**
 * 液态玻璃下拉菜单（锚定式）：博客/专题顶栏的「更多」、设置项下拉共用。
 * 弹层 = GlassSurface 卡片 + 行；glyph 为空时不画占位圆徽，避免空灰圈；
 * 宽度按最长文案自适应，超出屏幕底部时自动向上弹出。
 */
public final class GlassMenu {

    public static class Item {
        public final String glyph;
        public final String text;
        public final Runnable action;

        public Item(String glyph, String text, Runnable action) {
            this.glyph = glyph;
            this.text = text;
            this.action = action;
        }
    }

    public static void show(View anchor, List<Item> items) {
        if (anchor == null || items == null || items.isEmpty()) return;
        android.content.Context c = anchor.getContext();

        final PopupWindow[] pwRef = new PopupWindow[1];

        // 背景遮罩不透明度提高，避免底层文字透过菜单导致选项糊在一起看不清
        GlassSurface surface = new GlassSurface(c, 16f,
                Ui.darkGlass ? 0xFA141622 : 0xF6FFFFFF, 8f);
        View root = anchor.getRootView();
        if (root != null) surface.bind(root);

        LinearLayout col = Ui.col(c);
        col.setPadding(Ui.dp(c, 6), Ui.dp(c, 8), Ui.dp(c, 6), Ui.dp(c, 8));
        surface.addView(col, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Paint measurePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        measurePaint.setTextSize(13f * c.getResources().getDisplayMetrics().scaledDensity);
        float maxTextW = 0f;
        boolean hasAnyGlyph = false;
        for (Item it : items) {
            if (it == null) continue;
            if (!TextUtils.isEmpty(it.glyph)) hasAnyGlyph = true;
            maxTextW = Math.max(maxTextW, measurePaint.measureText(it.text == null ? "" : it.text));
        }

        for (final Item it : items) {
            if (it == null) continue;
            LinearLayout row = Ui.row(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(c, 12), Ui.dp(c, 10), Ui.dp(c, 12), Ui.dp(c, 10));

            boolean itemHasGlyph = !TextUtils.isEmpty(it.glyph);
            if (itemHasGlyph) {
                if ("✓".equals(it.glyph)) {
                    TextView g = Ui.bold(c, "✓", 14f, Ui.C_AMBER);
                    g.setGravity(Gravity.CENTER);
                    row.addView(g, Ui.lp(Ui.dp(c, 28), Ui.dp(c, 28)));
                } else {
                    TextView g = Ui.bold(c, it.glyph, 13f, Ui.C_AMBER);
                    g.setGravity(Gravity.CENTER);
                    g.setBackground(Ui.subtle(c, Ui.dp(c, 15)));
                    row.addView(g, Ui.lp(Ui.dp(c, 28), Ui.dp(c, 28)));
                }
            } else if (hasAnyGlyph) {
                // 同组其它行有 ✓ 时留出等宽空白位，保证所有选项文字左对齐
                View space = new View(c);
                row.addView(space, Ui.lp(Ui.dp(c, 28), Ui.dp(c, 28)));
            }

            TextView t = Ui.text(c, it.text, 13f, Ui.C_TEXT);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.weight = 1f;
            if (itemHasGlyph || hasAnyGlyph) tp.leftMargin = Ui.dp(c, 10);
            row.addView(t, tp);

            row.setClickable(true);
            row.setOnClickListener(v -> {
                pwRef[0].dismiss();
                if (it.action != null) it.action.run();
            });
            col.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        int rowH = Ui.dp(c, 47);
        int menuH = items.size() * rowH + Ui.dp(c, 16);
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        int screenW = dm.widthPixels;
        int screenH = dm.heightPixels;

        int width = Math.round(maxTextW)
                + Ui.dp(c, hasAnyGlyph ? 84 : 60); // 左右 padding + glyph 槽 + 文字 margin + 余量
        width = Math.max(Ui.dp(c, 140), Math.min(width, Ui.dp(c, 280)));
        width = Math.min(width, screenW - Ui.dp(c, 24));

        final PopupWindow pw = new PopupWindow(surface, width,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        pwRef[0] = pw;
        pw.setBackgroundDrawable(new ColorDrawable(0));
        pw.setOutsideTouchable(true);
        pw.setClippingEnabled(true);
        pw.setElevation(Ui.dp(c, 12));

        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        int anchorRight = loc[0] + anchor.getWidth();
        int anchorBottom = loc[1] + anchor.getHeight();
        int gap = Ui.dp(c, 6);
        int margin = Ui.dp(c, 12);

        // Gravity.END：弹层右边缘 = anchor 右边缘 + xoff，先对齐右边缘再夹进屏幕左右边距内
        int xoff = 0;
        if (anchorRight + xoff > screenW - margin) {
            xoff = screenW - margin - anchorRight;
        }
        int menuLeft = anchorRight + xoff - width;
        if (menuLeft < margin) {
            xoff += (margin - menuLeft);
        }

        int belowSpace = screenH - anchorBottom - gap - margin;
        int aboveSpace = loc[1] - gap - margin;
        int yoff;
        if (belowSpace < menuH && aboveSpace > belowSpace) {
            // 下方放不下且上方更宽敞：向上弹，yoff 相对 anchor 顶部计算
            int h = Math.min(menuH, aboveSpace);
            yoff = -(h + anchor.getHeight() + gap);
        } else {
            yoff = gap;
        }
        pw.showAsDropDown(anchor, xoff, yoff, Gravity.END);
    }

    public static List<Item> items(Item... arr) {
        List<Item> out = new java.util.ArrayList<>();
        for (Item i : arr) out.add(i);
        return out;
    }
}
