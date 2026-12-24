package com.huangguo.pure;

import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

/**
 * 设置页：外观 / 缓存清理 / 检测更新 / 自动检测更新 / 版本。
 *
 * 外观与缓存清理从「我的」迁到这儿，我的页只留一个入口。
 * 外观改动只写 Theme 偏好，回主界面时由 MainActivity.onResume 检测到配色不一致再 recreate。
 */
public class SettingsActivity extends AppCompatActivity {

    public static void open(Context c) {
        c.startActivity(new Intent(c, SettingsActivity.class));
    }

    private TextView themeValue;
    private LinearLayout settingsContent;
    private LinearLayout settingsSearchBox;
    private static final int REQ_EXPORT = 41;
    private static final int REQ_IMPORT = 42;
    private static final int REQ_NOTIFY = 43;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.applyPalette(Theme.isDark(this));

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.C_BG);
        setContentView(root);
        root.addView(new Aurora(this), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 展开态 / 平板：顶栏与设置列表一起收进 640dp 居中栏（与「我的」页同宽），
        // 折回外屏或分屏变窄时自动铺满整宽
        int screenW = getResources().getDisplayMetrics().widthPixels;
        FrameLayout column = new FrameLayout(this);
        FrameLayout.LayoutParams colLp = new FrameLayout.LayoutParams(
                Math.min(screenW, Ui.dp(this, Ui.W_PAGE)), ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        root.addView(column, colLp);

        int barH = GlassHeader.statusBarHeight(this) + Ui.dp(this, 54);

        // 滚动区从顶栏下沿开始：滚到底时内容不会跑到透明顶栏后面和标题叠字
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        FrameLayout.LayoutParams svLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        svLp.topMargin = barH;
        column.addView(sv, svLp);

        LinearLayout content = Ui.col(this);
        content.setPadding(0, 0, 0, Ui.dp(this, 30));
        sv.addView(content);

        buildTopBar(column, barH);

        settingsContent = content;
        settingsSearchBox = buildSettingsSearchBox();
        content.addView(settingsSearchBox, 0);

        LinearLayout card = Ui.col(this);
        card.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        card.setBackground(new GlassDrawable(Ui.dp(this, 20)));
        LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.leftMargin = Ui.dp(this, 16);
        cp.rightMargin = Ui.dp(this, 16);
        cp.topMargin = Ui.dp(this, 12);
        content.addView(card, cp);

        card.addView(themeRow());
        card.addView(divider());
        card.addView(cleanRow());
        card.addView(divider());
        card.addView(lineRow());
        card.addView(divider());
        card.addView(updateRow());
        card.addView(divider());
        card.addView(autoRow());

        buildExtraSettings(content);

        LinearLayout card3 = Ui.col(this);
        card3.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        card3.setBackground(new GlassDrawable(Ui.dp(this, 20)));
        LinearLayout.LayoutParams c3 = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        c3.leftMargin = Ui.dp(this, 16);
        c3.rightMargin = Ui.dp(this, 16);
        c3.topMargin = Ui.dp(this, 12);
        content.addView(card3, c3);
        card3.addView(aboutVersionRow());
        card3.addView(divider());
        card3.addView(aboutInfoRow("GH", "GitHub", "源码仓库", "",
                v -> openUrl(AboutActivity.GITHUB_URL)));
        card3.addView(divider());
        card3.addView(aboutInfoRow("TG", "Telegram 群组", "更新通知 · 交流反馈", "",
                v -> openUrl(AboutActivity.TG_URL)));
        card3.addView(divider());
        card3.addView(aboutInfoRow("§", "开源许可", "本项目使用的开源组件", "",
                v -> AboutActivity.showLicense(this)));
        card3.addView(divider());
        card3.addView(aboutInfoRow("≡", "更新日志", "从 GitHub 仓库实时获取", "",
                v -> Update.showChangelog(this)));
        card3.addView(divider());
        card3.addView(aboutInfoRow("⇗", "分享给好友", "微信 · QQ · 复制链接", "",
                v -> AboutActivity.shareMenu(this, v)));

        TextView foot = Ui.text(this,
                "Huangguo Pure · 非官方第三方客户端", 10.5f, Ui.C_DIM);
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 24));
        content.addView(foot);

        // 内屏挖孔在侧边时让开 cutout；底部给手势导航条留安全距离，最后一行不压条；
        // 折叠 / 展开 / 分屏改变宽度时按可用宽度重算居中栏（本页 configChanges 不重建）
        final int[] insetLR = new int[2];
        final Runnable fitColumn = () -> {
            int w = root.getWidth() - insetLR[0] - insetLR[1];
            if (w <= 0) return;
            int want = Math.min(w, Ui.dp(this, Ui.W_PAGE));
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) column.getLayoutParams();
            if (lp.width != want) {
                lp.width = want;
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                column.setLayoutParams(lp);
                // 同 applyReadableWidth：布局回调里改 LayoutParams 可能被吞掉这一帧的重排
                column.post(column::requestLayout);
            }
        };
        root.addOnLayoutChangeListener((v, l, t, r, bb, ol, ot, or, ob) -> fitColumn.run());

        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            androidx.core.graphics.Insets sys = insets.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars()
                            | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            insetLR[0] = sys.left;
            insetLR[1] = sys.right;
            int bottom = Math.max(Ui.dp(this, 30), sys.bottom + Ui.dp(this, 18));
            if (content.getPaddingBottom() != bottom) {
                content.setPadding(content.getPaddingLeft(), 0,
                        content.getPaddingRight(), bottom);
            }
            fitColumn.run();
            return insets;
        });
    }

    // ------------------------------------------------------------------ 顶栏

    private void buildTopBar(FrameLayout root, int barH) {
        LinearLayout bar = Ui.row(this);
        // 透明顶栏：与页面背景同色、无边框；状态栏高度由 wrap 的高度承担，
        // bar 只负责 54dp 的标题行，再 padding 一层状态栏高度就会错位下坠
        bar.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);

        FrameLayout back = new FrameLayout(this);
        back.setBackground(new GlassDrawable(Ui.dp(this, 20)));
        back.setClickable(true);
        ImageView ic = new ImageView(this);
        ic.setImageResource(R.drawable.ic_back);
        ic.setColorFilter(Ui.C_TEXT);
        back.addView(ic, new FrameLayout.LayoutParams(
                Ui.dp(this, 18), Ui.dp(this, 18), Gravity.CENTER));
        back.setOnClickListener(v -> finish());
        bar.addView(back, Ui.lp(Ui.dp(this, 38), Ui.dp(this, 38)));

        TextView title = Ui.bold(this, "设置", 17f, Ui.C_TEXT);
        LinearLayout.LayoutParams tp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.leftMargin = Ui.dp(this, 12);
        bar.addView(title, tp);

        // wrap 高 = 状态栏 + 54dp，bar 用 Gravity.BOTTOM 落在底部：
        // 状态栏区域留白但属于背景的一部分，标题行在状态栏正下方居中
        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 54), Gravity.BOTTOM));
        root.addView(wrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, barH, Gravity.TOP));
    }

    // ------------------------------------------------------------------ 关于（从独立页面并入）

    private LinearLayout aboutVersionRow() {
        String ver = "未知";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        LinearLayout wrap = baseRow();
        addGlyph(wrap, "i");
        texts(wrap, "版本", "Huangguo Pure 纯净客户端");
        wrap.addView(pill("v" + ver));
        return wrap;
    }

    private LinearLayout aboutInfoRow(String glyph, String title, String sub, String right,
                                      View.OnClickListener click) {
        LinearLayout wrap = baseRow();
        addGlyph(wrap, glyph);
        texts(wrap, title, sub);
        if (right != null && !right.isEmpty()) wrap.addView(pill(right));
        TextView arrow = Ui.text(this, "›", 15f, Ui.C_DIM);
        LinearLayout.LayoutParams ap = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ap.leftMargin = Ui.dp(this, 8);
        wrap.addView(arrow, ap);
        if (click != null) {
            wrap.setClickable(true);
            wrap.setOnClickListener(click);
        }
        return wrap;
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(this, "没有可用的浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------------ 新增分组设置

    private void buildExtraSettings(LinearLayout content) {
        // 1. 播放偏好
        content.addView(sectionLabel("播放偏好"));
        LinearLayout play = newCard(content);
        play.addView(speedChoiceRow("▶", "默认倍速", "进入播放页默认使用的倍速",
                AppPrefs.defSpeed(this) + "x",
                new float[]{0.75f, 1f, 1.25f, 1.5f, 2f, 3f},
                new String[]{"0.75x", "1x", "1.25x", "1.5x", "2x", "3x"}, true));
        play.addView(divider());
        play.addView(longSpeedRow());
        play.addView(divider());
        play.addView(intChoiceRow("»", "双击快进秒数", "双击画面左右两侧快进 / 快退的秒数",
                AppPrefs.dblSeekSec(this) + " 秒",
                new String[]{"3 秒", "5 秒", "10 秒", "15 秒", "30 秒"},
                new int[]{3, 5, 10, 15, 30}, AppPrefs.dblSeekSec(this),
                v -> AppPrefs.setDblSeekSec(this, v)));
        play.addView(divider());
        play.addView(intChoiceRow("▭", "默认画幅", "进入播放页默认画面比例",
                aspectLabel(AppPrefs.defAspect(this)),
                new String[]{"自适应", "铺满全屏", "16:9", "4:3"},
                new int[]{0, 1, 2, 3}, AppPrefs.defAspect(this),
                v -> AppPrefs.setDefAspect(this, v)));
        play.addView(divider());
        play.addView(switchRow("◱", "小窗自动进入", "播放中按 Home 或切后台自动进入画中画",
                AppPrefs.autoPip(this), v -> AppPrefs.setAutoPip(this, v)));
        if (FoldPosture.isFoldableDevice(this)) {
            play.addView(divider());
            play.addView(intChoiceRow("▤", "半折笔记本模式", "半折悬停时上屏画面、下屏选集与评论（仅折叠屏生效）",
                    foldLabel(AppPrefs.foldMode(this)),
                    new String[]{"自动（随铰链）", "强制开启", "已关闭"},
                    new int[]{0, 1, 2}, AppPrefs.foldMode(this),
                    new String[]{"自动", "强制开启", "已关闭"},
                    v -> AppPrefs.setFoldMode(this, v)));
        }

        // 2. 解码模式
        content.addView(sectionLabel("解码模式"));
        LinearLayout dec = newCard(content);
        dec.addView(intChoiceRow("▣", "解码模式", "推荐：硬解优先（省电清晰）；花屏/绿屏可试软件解码",
                decodeLabel(AppPrefs.decodeMode(this)),
                new String[]{"硬解优先（推荐）", "仅硬件解码", "软件解码（兼容模式）"},
                new int[]{0, 1, 2}, AppPrefs.decodeMode(this),
                new String[]{"硬解优先", "仅硬件解码", "软件解码"},
                v -> AppPrefs.setDecodeMode(this, v)));
        TextView decNote = Ui.text(this,
                "硬解优先为推荐模式：优先走 GPU 硬解，失败时自动兜底软解。修改后重新进入播放页完全生效。",
                10.5f, Ui.C_DIM);
        decNote.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 12));
        dec.addView(decNote);

        // 3. 下载
        content.addView(sectionLabel("离线下载"));
        LinearLayout dl = newCard(content);
        dl.addView(switchRow("⇩", "仅 Wi-Fi 下载", "移动数据网络下暂停 HLS 离线下载，切回 Wi-Fi 自动继续",
                AppPrefs.wifiOnlyDl(this), v -> AppPrefs.setWifiOnlyDl(this, v)));

        // 4. 云同步（默认关闭，关闭时严格本地）
        content.addView(sectionLabel("云同步（默认关闭，关闭时纯本地）"));
        LinearLayout cloud = newCard(content);
        final Switch favSw = switchView(AppPrefs.cloudFav(this));
        cloud.addView(switchRowWith(favSw, "★", "云端收藏同步", "开启后自动推送与合并账号收藏（取消收藏同步删除）"));
        favSw.setOnCheckedChangeListener((btn, on) -> {
            if (on && !Auth.loggedIn()) {
                favSw.setChecked(false);
                Toast.makeText(this, "云端同步需先登录账号", Toast.LENGTH_SHORT).show();
                AuthDialog.show(this, false, () -> {
                    AppPrefs.setCloudFav(this, true);
                    favSw.setChecked(true);
                    Sync.schedulePush(this);
                });
                return;
            }
            AppPrefs.setCloudFav(this, on);
            if (on) Sync.schedulePush(this);
        });
        cloud.addView(divider());
        final Switch hisSw = switchView(AppPrefs.cloudHistory(this));
        cloud.addView(switchRowWith(hisSw, "◷", "云端观看历史", "开启后播放进度自动上云；不开启则只存本地"));
        hisSw.setOnCheckedChangeListener((btn, on) -> {
            if (on && !Auth.loggedIn()) {
                hisSw.setChecked(false);
                Toast.makeText(this, "云端同步需先登录账号", Toast.LENGTH_SHORT).show();
                AuthDialog.show(this, false, () -> {
                    AppPrefs.setCloudHistory(this, true);
                    hisSw.setChecked(true);
                });
                return;
            }
            AppPrefs.setCloudHistory(this, on);
        });
        cloud.addView(divider());
        final Switch likeSw = switchView(AppPrefs.cloudLike(this));
        cloud.addView(switchRowWith(likeSw, "♥", "云端喜欢同步", "开启后播放页点赞与账号喜欢同步；关闭时只保存在本地"));
        likeSw.setOnCheckedChangeListener((btn, on) -> {
            if (on && !Auth.loggedIn()) {
                likeSw.setChecked(false);
                Toast.makeText(this, "云端喜欢同步需先登录账号", Toast.LENGTH_SHORT).show();
                AuthDialog.show(this, false, () -> {
                    AppPrefs.setCloudLike(this, true);
                    likeSw.setChecked(true);
                    Sync.pushLocalLikes(this);
                });
                return;
            }
            AppPrefs.setCloudLike(this, on);
            if (on) {
                Sync.pushLocalLikes(this);
                Toast.makeText(this, "已开启云端喜欢同步", Toast.LENGTH_SHORT).show();
            }
        });
        cloud.addView(divider());
        cloud.addView(aboutInfoRow("云", "从云端找回历史", "拉取云端观看记录合并到本地（进度只前进不回退）", "",
                v -> restoreCloudHistory()));

        // 5. 追更通知
        content.addView(sectionLabel("追更提醒"));
        LinearLayout fol = newCard(content);
        final Switch folSw = switchView(AppPrefs.notifyFollow(this));
        fol.addView(switchRowWith(folSw, "铃", "追更 / 完结主动通知", "每天 20 点左右自动检查收藏剧的更新与完结状态"));
        folSw.setOnCheckedChangeListener((btn, on) -> {
            AppPrefs.setNotifyFollow(this, on);
            if (on) {
                requestNotifyPermissionIfNeeded();
                FollowNotifier.ensureChannel(this);
                FollowNotifier.scheduleDaily(this);
                Toast.makeText(this, "正在检查收藏更新…", Toast.LENGTH_SHORT).show();
                FollowNotifier.checkNow(this, true,
                        () -> runOnUiThread(() -> Toast.makeText(this, "追更检查完成", Toast.LENGTH_SHORT).show()));
            } else {
                FollowNotifier.cancelDaily(this);
            }
        });
        fol.addView(divider());
        fol.addView(aboutInfoRow("↻", "立即检查更新", "马上检查全部收藏剧是否有新集或完结", "",
                v -> {
                    Toast.makeText(this, "正在检查收藏更新…", Toast.LENGTH_SHORT).show();
                    FollowNotifier.checkNow(this, true,
                            () -> runOnUiThread(() -> Toast.makeText(this, "追更检查完成", Toast.LENGTH_SHORT).show()));
                }));

        // 6. 本地备份
        content.addView(sectionLabel("本地备份与恢复"));
        LinearLayout bak = newCard(content);
        bak.addView(aboutInfoRow("⇪", "导出本地备份", "收藏、观看历史、我的喜欢、评分、搜索记录与偏好导出为 JSON", "",
                v -> {
                    try {
                        Intent it = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                        it.addCategory(Intent.CATEGORY_OPENABLE);
                        it.setType("application/json");
                        it.putExtra(Intent.EXTRA_TITLE, Backup.suggestedFileName());
                        startActivityForResult(it, REQ_EXPORT);
                    } catch (Exception e) {
                        Toast.makeText(this, "无法打开系统文件选择器", Toast.LENGTH_SHORT).show();
                    }
                }));
        bak.addView(divider());
        bak.addView(aboutInfoRow("⇩", "从备份恢复", "合并 JSON 备份到本地，不会删除现有数据或回退进度", "",
                v -> {
                    try {
                        Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        it.addCategory(Intent.CATEGORY_OPENABLE);
                        it.setType("*/*");
                        startActivityForResult(it, REQ_IMPORT);
                    } catch (Exception e) {
                        Toast.makeText(this, "无法打开系统文件选择器", Toast.LENGTH_SHORT).show();
                    }
                }));
        bak.addView(divider());
        bak.addView(aboutInfoRow("↩", "回滚到导入前", "每次导入前自动留一份本地备份，导坏了可一键回滚", "",
                v -> {
                    if (!Backup.hasRollback(this)) {
                        Toast.makeText(this, "还没有导入前的自动备份", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    new Thread(() -> {
                        try {
                            String msg = Backup.restoreRollback(this);
                            runOnUiThread(() -> Toast.makeText(this, "已回滚：" + msg,
                                    Toast.LENGTH_LONG).show());
                        } catch (Exception e) {
                            runOnUiThread(() -> Toast.makeText(this, "回滚失败：" + e.getMessage(),
                                    Toast.LENGTH_LONG).show());
                        }
                    }).start();
                }));
    }

    private void requestNotifyPermissionIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFY);
            } catch (Throwable ignored) {
            }
        }
    }

    private void restoreCloudHistory() {
        if (!Auth.loggedIn()) {
            AuthDialog.show(this, false, this::restoreCloudHistory);
            return;
        }
        Toast.makeText(this, "正在从云端拉取历史…", Toast.LENGTH_SHORT).show();
        Sync.restoreHistory(this, new Sync.CountCb() {
            @Override
            public void ok(int mergedCount) {
                runOnUiThread(() -> Toast.makeText(SettingsActivity.this,
                        "找回完成，合并了 " + mergedCount + " 条记录", Toast.LENGTH_LONG).show());
            }

            @Override
            public void err(String msg) {
                runOnUiThread(() -> Toast.makeText(SettingsActivity.this,
                        "找回失败：" + msg, Toast.LENGTH_LONG).show());
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final android.net.Uri uri = data.getData();
        if (requestCode == REQ_EXPORT) {
            Toast.makeText(this, "正在导出…", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    String json = Backup.exportJson(this);
                    java.io.OutputStream out = getContentResolver().openOutputStream(uri, "wt");
                    if (out == null) throw new Exception("无法写入所选位置");
                    out.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    out.close();
                    runOnUiThread(() -> Toast.makeText(this, "备份已导出", Toast.LENGTH_SHORT).show());
                } catch (Exception e) {
                    runOnUiThread(() -> Toast.makeText(this, "导出失败：" + e.getMessage(),
                            Toast.LENGTH_LONG).show());
                }
            }).start();
        } else if (requestCode == REQ_IMPORT) {
            Toast.makeText(this, "正在恢复…", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    java.io.InputStream in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new Exception("无法读取所选文件");
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    in.close();
                    String json = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                    String msg = Backup.importJson(this, json);
                    runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show());
                } catch (Exception e) {
                    runOnUiThread(() -> Toast.makeText(this, "恢复失败：" + e.getMessage(),
                            Toast.LENGTH_LONG).show());
                }
            }).start();
        }
    }

    // ------------------------------------------------------------------ 设置搜索

    private LinearLayout buildSettingsSearchBox() {
        final LinearLayout box = Ui.row(this);
        box.setBackground(Ui.panelGlass(this, Ui.dp(this, 20)));
        box.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 8), 0);

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_search);
        icon.setColorFilter(Ui.C_SUB);
        box.addView(icon, Ui.lp(Ui.dp(this, 17), Ui.dp(this, 17)));

        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("搜索设置项");
        et.setHintTextColor(Ui.darkGlass ? 0xFF7F8896 : 0xFF7A879B);
        et.setTextColor(Ui.titleText());
        et.setTextSize(13f);
        et.setSingleLine(true);
        et.setBackground(null);
        et.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        LinearLayout.LayoutParams ip = Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT);
        ip.weight = 1f;
        ip.leftMargin = Ui.dp(this, 6);
        box.addView(et, ip);

        final TextView clear = Ui.text(this, "×", 16f, Ui.C_SUB);
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 10), 0);
        clear.setVisibility(View.GONE);
        clear.setClickable(true);
        box.addView(clear, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        clear.setOnClickListener(v -> et.setText(""));

        et.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                String q = s == null ? "" : s.toString().trim().toLowerCase();
                clear.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                applySettingsFilter(q);
            }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });

        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 44));
        lp.leftMargin = Ui.dp(this, 16);
        lp.rightMargin = Ui.dp(this, 16);
        lp.topMargin = Ui.dp(this, 10);
        box.setLayoutParams(lp);
        return box;
    }

    /** 按关键词过滤设置项：命中行显示、整卡无命中隐藏，分隔线在搜索时收起 */
    private void applySettingsFilter(String q) {
        LinearLayout content = settingsContent;
        if (content == null) return;
        boolean filtering = q != null && !q.isEmpty();
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            if (child == settingsSearchBox) continue;
            if (child instanceof LinearLayout) {
                LinearLayout card = (LinearLayout) child;
                int visibleRows = 0;
                for (int j = 0; j < card.getChildCount(); j++) {
                    View row = card.getChildAt(j);
                    if (row.getClass() == View.class) {
                        row.setVisibility(filtering ? View.GONE : View.VISIBLE);
                        continue;
                    }
                    boolean hit = !filtering || rowText(row).contains(q);
                    row.setVisibility(hit ? View.VISIBLE : View.GONE);
                    if (hit) visibleRows++;
                }
                card.setVisibility((!filtering || visibleRows > 0) ? View.VISIBLE : View.GONE);
            } else if (child instanceof TextView) {
                boolean hit = !filtering
                        || ((TextView) child).getText().toString().toLowerCase().contains(q);
                child.setVisibility(hit ? View.VISIBLE : View.GONE);
            } else {
                child.setVisibility(filtering ? View.GONE : View.VISIBLE);
            }
        }
    }

    private static String rowText(View v) {
        if (v instanceof TextView) {
            CharSequence cs = ((TextView) v).getText();
            return cs == null ? "" : cs.toString().toLowerCase();
        }
        if (v instanceof ViewGroup) {
            StringBuilder sb = new StringBuilder();
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                sb.append(rowText(g.getChildAt(i))).append(' ');
            }
            return sb.toString();
        }
        return "";
    }

    private TextView sectionLabel(String text) {
        TextView t = Ui.bold(this, text, 12f, Ui.C_AMBER);
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(this, 22);
        lp.topMargin = Ui.dp(this, 20);
        lp.bottomMargin = Ui.dp(this, 4);
        t.setLayoutParams(lp);
        return t;
    }

    private LinearLayout newCard(LinearLayout content) {
        LinearLayout card = Ui.col(this);
        card.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        card.setBackground(new GlassDrawable(Ui.dp(this, 20)));
        LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.leftMargin = Ui.dp(this, 16);
        cp.rightMargin = Ui.dp(this, 16);
        cp.topMargin = Ui.dp(this, 4);
        content.addView(card, cp);
        return card;
    }

    private String aspectLabel(int m) {
        return m == 1 ? "铺满全屏" : m == 2 ? "16:9" : m == 3 ? "4:3" : "自适应";
    }

    private String foldLabel(int m) {
        return m == 1 ? "强制开启" : m == 2 ? "已关闭" : "自动";
    }

    private String decodeLabel(int m) {
        return m == 1 ? "仅硬件解码" : m == 2 ? "软件解码" : "硬解优先";
    }

    private LinearLayout speedChoiceRow(String glyph, String title, String sub,
                                        String pillText, float[] vals, String[] labels,
                                        boolean isDefSpeed) {
        LinearLayout wrap = baseRow();
        addGlyph(wrap, glyph);
        texts(wrap, title, sub);
        float curVal = isDefSpeed ? AppPrefs.defSpeed(this) : AppPrefs.longSpeed(this);
        String initLabel = pillText;
        for (int i = 0; i < vals.length; i++) {
            if (Math.abs(vals[i] - curVal) < 0.001f) {
                initLabel = labels[i];
                break;
            }
        }
        TextView pill = pill(initLabel);
        wrap.addView(pill);
        TextView arrow = Ui.text(this, "›", 15f, Ui.C_DIM);
        LinearLayout.LayoutParams ap = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ap.leftMargin = Ui.dp(this, 8);
        wrap.addView(arrow, ap);
        final float[] curHolder = {curVal};
        wrap.setClickable(true);
        wrap.setOnClickListener(v -> {
            GlassMenu.Item[] items = new GlassMenu.Item[vals.length];
            for (int i = 0; i < vals.length; i++) {
                final int idx = i;
                String g = Math.abs(vals[i] - curHolder[0]) < 0.001f ? "✓" : "";
                items[i] = new GlassMenu.Item(g, labels[idx], () -> {
                    if (isDefSpeed) AppPrefs.setDefSpeed(this, vals[idx]);
                    else AppPrefs.setLongSpeed(this, vals[idx]);
                    curHolder[0] = vals[idx];
                    pill.setText(labels[idx]);
                });
            }
            GlassMenu.show(pill, GlassMenu.items(items));
        });
        return wrap;
    }

    private LinearLayout longSpeedRow() {
        return speedChoiceRow("»", "长按倍速", "长按画面加速播放时的倍速（原固定 2.0x）",
                AppPrefs.longSpeed(this) + "x",
                new float[]{1.5f, 2f, 2.5f, 3f},
                new String[]{"1.5x", "2x", "2.5x", "3x"}, false);
    }

    private interface IntValPick {
        void pick(int v);
    }

    private LinearLayout intChoiceRow(String glyph, String title, String sub, String pillText,
                                      String[] labels, int[] vals, int cur, IntValPick pick) {
        return intChoiceRow(glyph, title, sub, pillText, labels, vals, cur, null, pick);
    }

    private LinearLayout intChoiceRow(String glyph, String title, String sub, String pillText,
                                      String[] labels, int[] vals, int cur,
                                      String[] shortLabels, IntValPick pick) {
        LinearLayout wrap = baseRow();
        addGlyph(wrap, glyph);
        texts(wrap, title, sub);
        final String[] pillLabels = shortLabels != null ? shortLabels : labels;
        TextView pill = pill(pillText);
        wrap.addView(pill);
        TextView arrow = Ui.text(this, "›", 15f, Ui.C_DIM);
        LinearLayout.LayoutParams ap = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ap.leftMargin = Ui.dp(this, 8);
        wrap.addView(arrow, ap);
        final int[] curHolder = {cur};
        wrap.setClickable(true);
        wrap.setOnClickListener(v -> {
            GlassMenu.Item[] items = new GlassMenu.Item[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                // 用「✓」标出当前选中项，未选中行不画任何圆徽
                items[i] = new GlassMenu.Item(vals[i] == curHolder[0] ? "✓" : "", labels[idx], () -> {
                    pick.pick(vals[idx]);
                    curHolder[0] = vals[idx];
                    pill.setText(pillLabels[idx]);
                });
            }
            GlassMenu.show(pill, GlassMenu.items(items));
        });
        return wrap;
    }

    private Switch switchView(boolean on) {
        final Switch sw = new Switch(this);
        sw.setChecked(on);
        sw.setButtonTintList(null);
        int[][] states = new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}};
        sw.setThumbTintList(new android.content.res.ColorStateList(
                states, new int[]{Ui.C_AMBER, 0xFF9AA0AA}));
        sw.setTrackTintList(new android.content.res.ColorStateList(
                states, new int[]{0x88F5B942, 0x33FFFFFF}));
        return sw;
    }

    private interface BoolPick {
        void set(boolean on);
    }

    private LinearLayout switchRow(String glyph, String title, String sub, boolean on, BoolPick pick) {
        LinearLayout wrap = baseRow();
        addGlyph(wrap, glyph);
        texts(wrap, title, sub);
        Switch sw = switchView(on);
        sw.setOnCheckedChangeListener((btn, checked) -> pick.set(checked));
        wrap.addView(sw, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private LinearLayout switchRowWith(Switch sw, String glyph, String title, String sub) {
        LinearLayout wrap = baseRow();
        addGlyph(wrap, glyph);
        texts(wrap, title, sub);
        wrap.addView(sw, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    // ------------------------------------------------------------------ 行

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(Ui.darkGlass ? 0x14FFFFFF : 0x0F1A2332);
        v.setLayoutParams(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return v;
    }

    private LinearLayout baseRow() {
        LinearLayout wrap = Ui.row(this);
        wrap.setMinimumHeight(Ui.dp(this, 62));
        wrap.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        wrap.setGravity(Gravity.CENTER_VERTICAL);
        return wrap;
    }

    private void addGlyph(LinearLayout wrap, String glyph) {
        TextView g = Ui.bold(this, glyph, 13f, Ui.C_AMBER);
        g.setGravity(Gravity.CENTER);
        g.setBackground(Ui.stroke(0x26F5B942, 0x59F5B942, Ui.dp(this, 20), 1));
        wrap.addView(g, Ui.lp(Ui.dp(this, 38), Ui.dp(this, 38)));
    }

    private LinearLayout texts(LinearLayout wrap, String title, String sub) {
        LinearLayout col = Ui.col(this);
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1f;
        tp.leftMargin = Ui.dp(this, 12);
        wrap.addView(col, tp);
        col.addView(Ui.bold(this, title, 13.5f, Ui.C_TEXT));
        if (sub != null) {
            TextView s = Ui.text(this, sub, 10.5f, Ui.C_DIM);
            LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.topMargin = Ui.dp(this, 3);
            col.addView(s, sp);
        }
        return col;
    }

    private TextView pill(String text) {
        TextView v = Ui.bold(this, text, 11.5f, Ui.C_AMBER);
        v.setSingleLine(true);
        v.setGravity(Gravity.CENTER);
        v.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        v.setBackground(Ui.stroke(0x26F5B942, 0x4DF5B942, Ui.dp(this, 14), 1));
        return v;
    }

    private LinearLayout themeRow() {
        final LinearLayout wrap = baseRow();
        addGlyph(wrap, "◐");
        texts(wrap, "外观", "深浅色 · 液态玻璃观感");
        themeValue = pill(Theme.label(Theme.mode()));
        wrap.addView(themeValue);
        TextView arrow = Ui.text(this, "›", 15f, Ui.C_DIM);
        LinearLayout.LayoutParams ap = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ap.leftMargin = Ui.dp(this, 8);
        wrap.addView(arrow, ap);
        wrap.setClickable(true);
        wrap.setOnClickListener(v -> GlassMenu.show(wrap, GlassMenu.items(
                new GlassMenu.Item("◐", "跟随系统", () -> applyTheme(Theme.AUTO)),
                new GlassMenu.Item("☀", "浅色", () -> applyTheme(Theme.LIGHT)),
                new GlassMenu.Item("☾", "深色", () -> applyTheme(Theme.DARK)))));
        return wrap;
    }

    private void applyTheme(int mode) {
        if (mode == Theme.mode()) return;
        Theme.setMode(this, mode);
        // 只写偏好；回主界面时 MainActivity 发现配色不一致会自己 recreate
        finish();
    }

    private LinearLayout cleanRow() {
        final LinearLayout wrap = baseRow();
        addGlyph(wrap, "⌫");
        // 副标题直接给出缓存总账（后台算），不必逐个点开才知道占了多少
        LinearLayout txtCol = texts(wrap, "缓存清理", "正在统计缓存占用…");
        final TextView sub = (TextView) txtCol.getChildAt(1);
        new Thread(() -> {
            final String sum;
            try {
                sum = CleanHelper.usageSummary(this);
            } catch (Exception e) {
                return;
            }
            runOnUiThread(() -> {
                if (!isFinishing() && sub != null && sum != null && !sum.isEmpty()) {
                    sub.setText(sum);
                }
            });
        }).start();
        TextView arrow = Ui.text(this, "›", 15f, Ui.C_DIM);
        wrap.addView(arrow);
        wrap.setClickable(true);
        wrap.setOnClickListener(v -> GlassMenu.show(wrap, GlassMenu.items(
                new GlassMenu.Item("↺", "清理应用缓存", () -> CleanHelper.showClearCache(this)),
                new GlassMenu.Item("⤓", "删除已缓存视频", () -> CleanHelper.showDownloads(this)))));
        return wrap;
    }

    private LinearLayout lineRow() {
        final LinearLayout wrap = baseRow();
        addGlyph(wrap, "⇄");
        texts(wrap, "线路切换", "多线路测速 · 自动挑最快");
        TextView arrow = Ui.text(this, "›", 15f, Ui.C_DIM);
        wrap.addView(arrow);
        wrap.setClickable(true);
        wrap.setOnClickListener(v -> showLines());
        return wrap;
    }

    /** 线路面板：列出发布页给出的所有线路与延迟，点一条立即切换 */
    private void showLines() {
        LinearLayout col = Ui.col(this);
        col.addView(Ui.bold(this, "线路切换", 16f, Ui.C_TEXT));

        TextView sub = Ui.text(this, "从发布页实时测速，数字越小越快", 11f, Ui.C_SUB);
        LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 6);
        col.addView(sub, sp);

        final LinearLayout list = Ui.col(this);
        ScrollView sc = new ScrollView(this);
        sc.addView(list);
        LinearLayout.LayoutParams slp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 250));
        slp.topMargin = Ui.dp(this, 12);
        col.addView(sc, slp);

        final FrameLayout[] ref = new FrameLayout[1];

        LinearLayout btns = Ui.row(this);
        LinearLayout.LayoutParams bp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.dp(this, 16);
        btns.setLayoutParams(bp);

        View spacer = new View(this);
        LinearLayout.LayoutParams vp = Ui.lp(0, 1);
        vp.weight = 1f;
        btns.addView(spacer, vp);

        final TextView rescan = Ui.bold(this, "重新测速", 12.5f, Ui.C_SUB);
        rescan.setGravity(Gravity.CENTER);
        rescan.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        rescan.setBackground(Ui.stroke(Ui.chipFill(), Ui.chipStroke(), Ui.dp(this, 16), 1));
        rescan.setClickable(true);
        btns.addView(rescan, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 34)));

        TextView close = Ui.bold(this, "关闭", 12.5f, Ui.accentBright());
        close.setGravity(Gravity.CENTER);
        close.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        close.setBackground(Ui.stroke(Ui.chipFill(), Ui.chipStroke(), Ui.dp(this, 16), 1));
        close.setClickable(true);
        close.setOnClickListener(v -> GlassPanel.close(ref[0]));
        LinearLayout.LayoutParams clp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.dp(this, 34));
        clp.leftMargin = Ui.dp(this, 10);
        btns.addView(close, clp);

        col.addView(btns);
        ref[0] = GlassPanel.show(this, col, true);

        final Runnable[] scan = new Runnable[1];
        scan[0] = () -> {
            rescan.setEnabled(false);
            rescan.setText("测速中…");
            fillLines(list, ref);
            new Thread(() -> {
                java.util.List<Mirror.Line> got = Mirror.fetchRanked();
                runOnUiThread(() -> {
                    if (got.isEmpty()) {
                        rescan.setText("重新测速");
                        rescan.setEnabled(true);
                        fillLines(list, ref);
                        return;
                    }
                    Api.saveLines(got);
                    rescan.setText("重新测速");
                    rescan.setEnabled(true);
                    fillLines(list, ref);
                });
            }).start();
        };
        rescan.setOnClickListener(v -> scan[0].run());
        fillLines(list, ref);

        // 一行数据都没有就自动测一次
        if (Api.lines().isEmpty()) scan[0].run();
    }

    /** 线路列表：主机名 + 延迟徽标，点一条切过去 */
    private void fillLines(LinearLayout list, FrameLayout[] ref) {
        list.removeAllViews();
        java.util.List<Mirror.Line> ls = Api.lines();
        if (ls.isEmpty()) {
            TextView t = Ui.text(this, "正在从发布页获取线路…", 11.5f, Ui.C_DIM);
            t.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 16));
            list.addView(t);
            return;
        }
        String cur = Api.baseUrl();
        for (final Mirror.Line l : ls) {
            LinearLayout row = Ui.row(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 10), Ui.dp(this, 10),
                    Ui.dp(this, 10), Ui.dp(this, 10));
            row.setBackground(Ui.stroke(
                    l.url.equals(cur) ? 0x26F5B942 : Ui.chipFill(),
                    l.url.equals(cur) ? 0x4DF5B942 : Ui.chipStroke(),
                    Ui.dp(this, 12), 1));
            LinearLayout.LayoutParams rp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.bottomMargin = Ui.dp(this, 8);

            TextView host = Ui.text(this, l.host(), 11.5f,
                    l.url.equals(cur) ? Ui.C_TEXT : Ui.C_SUB);
            LinearLayout.LayoutParams hp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            hp.weight = 1f;
            row.addView(host, hp);

            boolean fast = l.ms >= 0 && l.ms < 300;
            boolean mid = l.ms >= 300 && l.ms < 900;
            int color = l.ms < 0 ? Ui.C_DIM : (fast ? Ui.C_AMBER : (mid ? Ui.C_SUB : Ui.C_DIM));
            TextView ms = Ui.bold(this, l.ms < 0 ? "超时" : (l.ms + " ms"), 11f, color);
            ms.setGravity(Gravity.CENTER);
            ms.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4));
            row.addView(ms, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            if (l.url.equals(cur)) {
                TextView now = Ui.bold(this, "当前", 10f, Ui.C_AMBER);
                LinearLayout.LayoutParams np = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                np.leftMargin = Ui.dp(this, 8);
                row.addView(now, np);
            }

            row.setClickable(true);
            row.setOnClickListener(v -> {
                Api.useHost(l.url);
                android.widget.Toast.makeText(this, "已切换到 " + l.host(),
                        android.widget.Toast.LENGTH_SHORT).show();
                fillLines(list, ref);
            });
            list.addView(row, rp);
        }
    }

    private LinearLayout updateRow() {
        final LinearLayout wrap = baseRow();
        addGlyph(wrap, "↑");
        texts(wrap, "检测更新", "从 GitHub 发布页检查新版本");
        TextView arrow = Ui.text(this, "›", 15f, Ui.C_DIM);
        wrap.addView(arrow);
        wrap.setClickable(true);
        wrap.setOnClickListener(v -> Update.checkManual(this));
        return wrap;
    }

    private LinearLayout autoRow() {
        LinearLayout wrap = baseRow();
        addGlyph(wrap, "⏱");
        texts(wrap, "自动更新", "每天首次启动时检查，发现新版弹窗直接下载安装");
        final Switch sw = new Switch(this);
        sw.setChecked(Update.autoEnabled(this));
        sw.setButtonTintList(null);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
            sw.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.C_AMBER));
        }
        sw.setOnCheckedChangeListener((btn, checked) -> Update.setAuto(this, checked));
        wrap.addView(sw, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private LinearLayout versionRow() {
        LinearLayout wrap = baseRow();
        addGlyph(wrap, "i");
        texts(wrap, "版本", "Huangguo Pure 纯净客户端");
        wrap.addView(pill("v" + Update.versionName(this)));
        return wrap;
    }

    /** 跟随系统模式下系统切深浅色：原地重建本页，不回主界面 */
    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 实际明暗与当前调色板不一致就整页重载（手动切主题 / 跟随系统都走这里）；
        // 单纯旋屏时两者相同，什么都不做。播放器不参与，正在播的视频不重建
        if (Theme.isDark(this) != Ui.darkGlass) {
            Ui.retheme(this);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 兜底：配置变化发生在后台时，回到前台再补一次
        if (Ui.darkGlass != Theme.isDark(this)) {
            Ui.retheme(this);
        }
    }
}
