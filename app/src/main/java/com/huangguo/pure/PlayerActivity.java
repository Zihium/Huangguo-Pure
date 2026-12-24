package com.huangguo.pure;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.text.TextUtils;
import android.util.Rational;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 播放页，按红果播放器复刻。
 *
 * 竖屏不是沉浸式：状态栏可见，顶部一条工具行（‹ 第 N 集 · 1.0x · ⋮），
 * 视频按宽铺在页面上部，下面是黑色信息区 —— 左侧「弹 / 从第 1 集开始看 / 剧名 / 作者声明」，
 * 右侧竖排「收藏 / 评论 / 点赞 / 分享」，底部细进度条 + 选集胶囊 + 小窗。
 *
 * 横屏是沉浸式：顶栏带剧名、分享与更多；中间播放键、左右亮度与音量/锁；
 * 左下「观看完整 AI 剧」；底部时间行 + 进度条 + 一排「点赞 / 评论 / 收藏 / 弹 / 弹幕输入框 / 倍速 / 选集」。
 *
 * 更多弹窗：竖屏从下往上（顶部露出画面，可下滑滚动），横屏从右往左（顶部 ✕ + 标题）。
 * 播放器本体固定深色，弹窗与滑出面板跟随深浅色。
 */
public class PlayerActivity extends Activity {

    private static final String E_ID = "id";
    private static final String E_TITLE = "title";
    private static final String E_EP = "ep";
    private static final String E_POS = "pos";
    private static final String E_STREAM = "stream";
    private static final String E_COVER = "cover";

    public static void open(Context c, long id, String title, int ep) {
        open(c, id, title, ep, 0L);
    }

    /** 通知栏点击 / 外部跳转用：包一份可直接启动本页的 Intent */
    public static Intent buildIntent(Context c, long id, String title, int ep) {
        Intent i = new Intent(c, PlayerActivity.class);
        i.putExtra(E_ID, id);
        i.putExtra(E_TITLE, title);
        i.putExtra(E_EP, ep);
        return i;
    }

    public static void open(Context c, long id, String title, int ep, long startMs) {
        Intent i = new Intent(c, PlayerActivity.class);
        i.putExtra(E_ID, id);
        i.putExtra(E_TITLE, title);
        i.putExtra(E_EP, ep);
        i.putExtra(E_POS, startMs);
        c.startActivity(i);
    }

    /** 正文类视频（博客内嵌播放器）：没有剧集表，只有一条直链 */
    public static void openStream(Context c, String url, String title, String cover) {
        Intent i = new Intent(c, PlayerActivity.class);
        i.putExtra(E_STREAM, url);
        i.putExtra(E_TITLE, title);
        i.putExtra(E_COVER, cover);
        c.startActivity(i);
    }

    // ---------------------------------------------------------------- 播放状态

    private String streamUrl = "";
    private String streamCover = "";
    private String currentUrl = "";
    private boolean downloading = false;
    private boolean playingLocal = false;

    private ExoPlayer player;
    private static SimpleCache sMediaCache;
    private SimpleCache mediaCache;
    private CacheDataSource.Factory cacheFactory;

    private ExoPlayer nextLoader;
    private String nextPreppedUrl = "";

    private android.view.TextureView videoView;
    private FrameLayout videoHost;
    private float videoAspect = 0f;

    private long videoId;
    private String dramaTitle = "";
    private boolean dramaFinished;
    private int ep = 1;
    private long startMs = 0;
    private String cover = "";
    private int epCount = 0;

    private final List<Models.Episode> episodes = new ArrayList<>();

    // ---------------------------------------------------------------- 界面字段

    private FrameLayout root;
    private FrameLayout page;          // 竖屏整页（视频铺满，界面叠在上面）
    private FrameLayout stage;         // 除顶栏外的所有内容：上下滑切集时整体移动
    private FrameLayout lockBtn;       // 横屏右侧中间的锁定按钮
    private ImageView lockIcon;
    private boolean locked = false;
    private FrameLayout cardNext;      // 上滑时从下方进入的下一集（画面 + UI）
    private FrameLayout cardPrev;      // 下滑时从上方进入的上一集（画面 + UI）
    private ImageView frameNext;
    private ImageView framePrev;
    private boolean awaitingFrame = false;
    private int cardNextEp = 0;
    private int cardPrevEp = 0;
    private final java.util.HashMap<Integer, android.graphics.Bitmap> frameCache =
            new java.util.HashMap<>();
    private LinearLayout topBar;
    private LinearLayout sideCol;
    /** 展开态宽屏 + 横屏画面：右侧竖排操作挪到下方信息区，不再压画面 */
    private boolean wideLand;
    /** 展开态宽屏 + 竖屏画面：画面按整屏高度铺满、水平居中，左右留黑边，上下不再留黑 */
    private boolean widePort;
    private LinearLayout infoCol;
    private LinearLayout bottomBar;
    private FrameLayout centerWrap;
    private ImageView centerBtn;
    private LinearLayout fullRow;       // 「全屏观看」行：只有横屏视频才显示
    private TextView hotLine;           // 热评 / 简介轮播行

    /** 轮播：true 显示热评，false 显示简介 */
    private boolean rotHot = true;
    private String hotCommentText = "";
    private String synopsisText = "";

    private int insetTop = 0;
    private int insetTopStable = 0;   // 横屏隐藏状态栏后 inset 会变 0，用这个锁住布局高度
    private int insetBottom = 0;
    private int insetLeft = 0;
    private int insetRight = 0;

    private SeekBar seek;
    private TextView timeNow;
    private TextView timeTotal;
    private TextView epLabel;
    private TextView titleLine;
    private TextView epPill;
    private TextView speedTop;
    private TextView statusTip;
    private TextView boostTip;

    private ImageView favIcon;
    private TextView favText;
    private ImageView likeIcon;
    private TextView likeText;
    private TextView commentText;
    private ImageView commentIcon;

    private LinearLayout speedPop;
    private FrameLayout moreLayer;
    private ScrollView moreHolder;      // 更多弹窗的卡片容器（跟随方向决定尺寸）
    private LinearLayout moreCard;      // 卡片内容
    private FrameLayout panelLayer;
    private FrameLayout panelCard;
    private GridLayout epGrid;
    private CommentBox commentBox;
    private View panelEpBox;
    private View panelCommentBox;
    private View panelDetailBox;
    private LinearLayout detailBody;
    private static final int P_NONE = 0, P_EP = 1, P_COMMENT = 2, P_DETAIL = 3;
    private int panelWhich = P_NONE;

    private FrameLayout choiceLayer;
    private FrameLayout choiceCard;
    private LinearLayout choiceList;
    private TextView choiceTitle;

    private FrameLayout downloadLayer;
    private FrameLayout downloadCard;
    private LinearLayout downloadGrid;
    private LinearLayout downloadTabs;
    private TextView downloadAll;
    private final java.util.LinkedHashSet<Integer> downloadSelected =
            new java.util.LinkedHashSet<>();
    private int downloadRange = 0;
    private boolean downloadOpen = false;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private GestureDetector gesture;

    private float downRawX = 0f;
    private long lastTapAt = 0L;
    private int lastTapSide = 0;
    /**
     * 单击动作延迟到双击判定窗口之后再执行：
     * 双击时直接取消，不会出现「先隐藏 UI 再弹回来」的抖动。
     */
    private final Runnable singleTapTask = new Runnable() {
        @Override
        public void run() {
            toggleControls();
        }
    };
    private boolean swipeBlocked = false;
    private boolean favAlignHooked = false;
    private final java.util.Set<Integer> cloudLikedEps = new java.util.HashSet<>();
    private int localRetries = 0;
    private boolean unlockHinted = false;
    private FrameLayout shareLayer;

    // 投屏：状态条 + 遥控器面板
    private LinearLayout castBar;
    private TextView castBarText;
    private FrameLayout castRemote;
    private boolean castRemoteOpen = false;
    private TextView castRemoteTitle;
    private TextView castRemoteState;
    private ImageView castPlayBtn;
    private SeekBar castSeek;
    private TextView castSeekNow;
    private TextView castSeekTotal;
    private TextView castVolText;
    private boolean castSeeking = false;
    private boolean castLost = false;
    /** 投屏来源：0 = 在线流，>0 = 本地已缓存的第 N 集 */
    private int localCastEp = 0;
    private String lastCastUrl = "";
    private String lastCastMime = "application/vnd.apple.mpegurl";
    private int lastCastLocalEp = 0;

    private TextureView nextPreview;
    private TextureView prevPreview;
    private boolean favAligned = false;
    private long lockGuardUntil = 0L;       // 解/上锁瞬间吞掉穿透的单击
    private boolean downInCenter = false;

    private boolean controlsVisible = true;
    private boolean panelOpen = false;
    private boolean moreOpen = false;
    private boolean cleanMode = false;
    private boolean dragging = false;
    private boolean boosting = false;
    private boolean boostLocked = false;
    private float downY = -1f;
    private long downTime = 0L;
    private boolean fingerMoved = false;
    private float speed = 1f;
    private float boostSpeed = 2f;
    private int appliedDecodeMode = 0;

    // 半折笔记本模式（上画面、下选集/评论）
    private final FoldPosture foldPosture = new FoldPosture();
    private boolean foldLaptop = false;
    private int foldSplitY = 0;
    private int foldPanelTopY = 0;
    private FrameLayout foldPanel;
    private LinearLayout foldTabRow;
    private int foldTab = 0;
    private android.animation.ValueAnimator speedAnim;

    private static final int LONG_PRESS_MS = 360;
    private static final int LOCK_DP = 40;
    private int durationMs = 0;
    private int tick = 0;
    private boolean restoredPosition = false;

    private int gestureMode = 0;
    private static final int G_NONE = 0, G_SEEK = 1, G_SWIPE = 2, G_BRIGHT = 3, G_VOL = 4;
    /** 横屏按下时的边缘区域：-1 左边缘（亮度）/ 1 右边缘（音量）/ 0 中间 */
    private int gestureEdge = 0;
    private float startBrightness = -1f;
    private float lastEdgeBrightness = -1f;
    private int startVolume = 0;
    private int edgeLastPct = -1;
    /** 在线播放出错自动切线路重试的次数（同一集最多 2 次，成功起播后归零） */
    private int autoLineRetry = 0;
    private float downX = 0f;
    private long startPos = 0L;
    /** 记下 onPause 前是否在播，onResume 恢复 */
    private boolean resumePlayOnResume = false;
    /** 本地文件这一轮播不了：下一次 prepare 强制走在线 */
    private boolean forceOnline = false;
    /** 本地播放失败后只重找一次文件，避免死循环 */
    private boolean localRetried = false;

    private void logPlay(String msg) {
        android.util.Log.i("HgPlayer", msg);
    }

    /** 画幅：0 自适应 / 1 铺满 / 2 16:9 / 3 4:3 */
    private int displayMode = 0;
    private static final String[] DISPLAY_MODES = {"自适应", "铺满全屏", "16:9", "4:3"};

    private static final float[] SPEEDS = {0.75f, 1f, 1.25f, 1.5f, 2f, 3f};

    /** 定时关闭：到点的时间戳（0 = 未开启） */
    private long sleepAt = 0L;
    private static final int[] SLEEP_MINUTES = {0, 15, 30, 60, 90};
    private int sleepPick = 0;

    private boolean favorite;
    private boolean liked;
    private int commentTotal = 0;

    // ================================================================ 生命周期

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        videoId = getIntent().getLongExtra(E_ID, 0);
        dramaTitle = getIntent().getStringExtra(E_TITLE);
        ep = getIntent().getIntExtra(E_EP, 0);
        startMs = getIntent().getLongExtra(E_POS, 0L);
        // 续播：调用方没指定集数就跟上次看的那一集走；同一集才带进度
        if (videoId > 0) {
            Store.History last = Store.get(this).historyOf(videoId);
            if (last != null) {
                if (ep <= 0) ep = Math.max(1, last.ep);
                if (startMs <= 0 && last.ep == ep && last.positionMs > 3000) {
                    startMs = last.positionMs;
                }
                // 剧名缺失时补上：本地文件是按「剧名目录」找的，没有名字就找不到文件
                if (dramaTitle.isEmpty() && !last.title.isEmpty()) dramaTitle = last.title;
            }
        }
        if (ep <= 0) ep = 1;
        speed = AppPrefs.defSpeed(this);
        boostSpeed = AppPrefs.longSpeed(this);
        displayMode = AppPrefs.defAspect(this);
        if (b != null) {
            PlayerState st = new PlayerState();
            st.ep = b.getInt("ps_ep", ep);
            st.posMs = b.getLong("ps_pos", startMs);
            st.speed = b.getFloat("ps_speed", speed);
            st.boostSpeed = b.getFloat("ps_boost", boostSpeed);
            st.displayMode = b.getInt("ps_mode", displayMode);
            st.locked = b.getBoolean("ps_locked", false);
            st.boostLocked = b.getBoolean("ps_boostlock", false);
            st.sleepAt = b.getLong("ps_sleep", 0L);
            st.sanitize();
            ep = st.ep;
            startMs = st.posMs;
            speed = st.speed;
            boostSpeed = st.boostSpeed;
            displayMode = st.displayMode;
            locked = st.locked;
            boostLocked = st.boostLocked;
            sleepAt = st.sleepAt;
            restoredPosition = false;
        }
        streamUrl = getIntent().getStringExtra(E_STREAM);
        if (streamUrl == null) streamUrl = "";
        streamCover = getIntent().getStringExtra(E_COVER);
        if (streamCover == null) streamCover = "";
        if (dramaTitle == null) dramaTitle = "";

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        setContentView(root);

        // 起播门槛降到 0.8s（原来 1.5s）：缓存命中的集基本点开就出画面
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(30000, 120000, 800, 1500)
                .build();
        mediaCache = buildMediaCache();
        cacheFactory = new CacheDataSource.Factory()
                .setCache(mediaCache)
                .setUpstreamDataSourceFactory(new DefaultDataSource.Factory(this,
                        new DefaultHttpDataSource.Factory()
                                .setUserAgent(Api.UA)
                                .setAllowCrossProtocolRedirects(true)))
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
        appliedDecodeMode = AppPrefs.decodeMode(this);
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this)
                .setMediaCodecSelector(new DecodeSelector(appliedDecodeMode));
        player = new ExoPlayer.Builder(this, renderers)
                .setLoadControl(loadControl)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(cacheFactory))
                .build();
        player.setHandleAudioBecomingNoisy(true);

        videoView = new android.view.TextureView(this);
        player.setVideoTextureView(videoView);
        videoView.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or2, obt) -> {
            if (r - l != or2 - ol || bt - t != obt - ot) applyVideoAspect();
        });
        // 屏幕尺寸变化（折叠/展开）时重排竖屏画面；监听只挂一次，避免每次重建叠加
        root.addOnLayoutChangeListener((v, rl, rt, rr, rb, orl, ort, orr, orb) -> {
            if (!isLandscape() || isFoldLaptop()) layoutPortraitVideo();
        });

        buildUi();
        installGestures();

        player.addListener(new Player.Listener() {
            @Override
            public void onRenderedFirstFrame() {
                logPlay("onRenderedFirstFrame");
                revealAfterFirstFrame();
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                logPlay("onPlaybackStateChanged state=" + state + " pos="
                        + (player != null ? player.getCurrentPosition() : -1));
                if (state == Player.STATE_READY) {
                    preloadNext();
                    durationMs = (int) Math.max(0, player.getDuration());
                    if (timeTotal != null) timeTotal.setText(Ui.hhmmss(durationMs));
                    statusTip.setVisibility(View.GONE);
                    if (!restoredPosition && startMs > 0) {
                        long target = Math.min(startMs,
                                durationMs > 0 ? durationMs - 1000L : startMs);
                        if (target > 3000) {
                            player.seekTo(target);
                            flashTip("已续播到 " + Ui.hhmmss(target), 1500);
                        }
                        restoredPosition = true;
                    }
                } else if (state == Player.STATE_BUFFERING) {
                    // 切换/缓冲不再弹提示，靠滑动卡片和已有画面撑住，避免闪字
                    statusTip.setVisibility(View.GONE);
                } else if (state == Player.STATE_ENDED) {
                    saveHistory();
                    playNext();
                }
                syncCenter();
            }

            @Override
            public void onVideoSizeChanged(@NonNull VideoSize vs) {
                if (vs.width > 0 && vs.height > 0) {
                    float w = vs.width, h = vs.height;
                    if (vs.unappliedRotationDegrees == 90 || vs.unappliedRotationDegrees == 270) {
                        float t = w;
                        w = h;
                        h = t;
                    }
                    videoAspect = w / h;
                } else {
                    videoAspect = 0f;
                }
                syncWideLayout();
            }

            @Override
            public void onIsPlayingChanged(boolean playing) {
                logPlay("onIsPlayingChanged=" + playing);
                if (playing) autoLineRetry = 0;
                syncCenter();
                scheduleHide();
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                logPlay("onPlayerError playingLocal=" + playingLocal + " code="
                        + error.getErrorCodeName() + " msg=" + error.getMessage());
                if (playingLocal) {
                    playingLocal = false;
                    // 记录里的 uri 打不开时，按剧名+集数再找一次：很多老记录存的是
                    // 相对路径，文件其实还在 Download/Huangguo 里
                    if (!localRetried) {
                        localRetried = true;
                        String again = MediaSave.findByEpisode(PlayerActivity.this, dramaTitle, ep);
                        logPlay("retry local -> " + again);
                        if (again != null && !again.equals(currentUrl)
                                && Store.get(PlayerActivity.this).isFileAlive(again)) {
                            Store.get(PlayerActivity.this).saveLocalFile(videoId, ep, again);
                            startLocal(again);
                            watchLocalPlayback(ep);
                            return;
                        }
                    }
                    // 不删本地记录：文件可能只是刚写完还没被系统索引，
                    // 下一次进来还能用；这一轮强制走在线，避免反复用坏文件
                    forceOnline = true;
                    statusTip.setVisibility(View.VISIBLE);
                    statusTip.setText("本地缓存暂不可用，正在改为在线播放…");
                    statusTip.setOnClickListener(null);
                    prepare();
                    return;
                }
                // 在线播放出错：自动把当前线路降权并换下一条线路重试（同一集最多 2 次）
                if (streamUrl.isEmpty() && videoId > 0 && !isFinishing() && !isDestroyed()
                        && autoLineRetry < 2) {
                    autoLineRetry++;
                    String next = Api.rotateHost();
                    logPlay("auto line retry " + autoLineRetry + " -> " + next);
                    statusTip.setVisibility(View.VISIBLE);
                    statusTip.setText("播放出错，正在切换线路重试（" + autoLineRetry + "/2）…");
                    statusTip.setOnClickListener(null);
                    ui.postDelayed(() -> {
                        if (!isFinishing() && !isDestroyed()) prepare();
                    }, 450L);
                    return;
                }
                statusTip.setVisibility(View.VISIBLE);
                statusTip.setText("播放出错，点击重试\n" + error.getErrorCodeName());
                statusTip.setOnClickListener(v -> {
                    autoLineRetry = 0;
                    prepare();
                });
            }
        });

        if (streamUrl.isEmpty()) {
            loadEpisodes();
        } else {
            cover = streamCover;
            synopsisText = "";
            refreshHotLine();
        }
        // 进来先按本地库回填收藏 / 点赞状态（按当前集 ep 判定），云端喜欢开启时再拉账号明细
        if (videoId > 0) {
            favorite = Store.get(this).isFavorite(Store.T_VIDEO, videoId);
            refreshLikeState();
            loadCloudLikeState();
        }
        syncFavorite(false);
        syncLike();
        prepare();
        if (boostLocked) {
            player.setPlaybackSpeed(boostSpeed);
        } else {
            applySpeed(speed);
        }
        if (sleepAt > System.currentTimeMillis()) {
            ui.removeCallbacks(sleepCheck);
            ui.postDelayed(sleepCheck, 1000L);
        } else if (sleepAt > 0L) {
            sleepAt = 0L;
        }
        startTicker();
        // 进页面就先预取下一集，不等主视频 READY，滑动时缓存已经在了
        root.postDelayed(this::preloadNext, 1200L);
        ui.removeCallbacks(rotTask);
        ui.postDelayed(rotTask, 60_000L);

        // 进来时如果正在投屏，状态条和遥控器要能立刻接上
        CastSession.setListener(castListener);
        updateCastBar();
        if (castRemoteOpen) showCastRemote();
    }

    // ================================================================ 界面

    private boolean isLandscape() {
        return getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
    }

    /** 当前画幅设置下的实际画面宽高比（0 = 视频尺寸还没回来） */
    private float effectiveAspect() {
        if (displayMode == 2) return 16f / 9f;
        if (displayMode == 3) return 4f / 3f;
        return videoAspect;
    }

    /**
     * 宽屏（折叠屏展开 / 平板）竖持 + 横屏画面：走「宽屏横屏」版式。
     * 16:9 画面在近方形的展开内屏上铺满整宽后，上下还有大片黑区，
     * 把点赞/评论/收藏/分享收进下方信息区，不再叠在画面上挡人脸。
     */
    private boolean wantWideLandscape() {
        if (!Ui.isWide(this) || isLandscape()) return false;
        return effectiveAspect() > 1.02f;
    }

    /**
     * 宽屏（折叠屏展开 / 平板）竖持 + 竖屏画面：画面按整屏高度铺满、水平居中，
     * 只在左右留黑边；顶栏 / 右侧操作 / 底部信息照旧叠在画面上。
     */
    private boolean wantWidePort() {
        if (!Ui.isWide(this) || isLandscape()) return false;
        return effectiveAspect() <= 1.02f;
    }

    /** 视频尺寸 / 画幅变化后，版式需要切就整页重建，否则只重排画面 */
    private void syncWideLayout() {
        boolean wl = wantWideLandscape();
        boolean wp = wantWidePort();
        if (wl != wideLand || wp != widePort) {
            buildUi();
            restoreUiState();
        } else {
            applyVideoAspect();
        }
    }

    /** 展开态上底部弹层 / 弹窗限宽 520dp 居中，折叠外屏与普通手机保持全宽 */
    private int sheetWidthPx() {
        if (!Ui.isWide(this)) return ViewGroup.LayoutParams.MATCH_PARENT;
        int sw = getResources().getDisplayMetrics().widthPixels;
        return Math.min(sw - Ui.dp(this, 48), Ui.dp(this, Ui.W_SHEET));
    }

    /** 弹层内部网格（选集 / 下载）可用于算格子宽度的容器宽度 */
    private int sheetContentWidthPx() {
        if (Ui.isWide(this)) return sheetWidthPx();
        return getResources().getDisplayMetrics().widthPixels;
    }

    /**
     * 竖屏：状态栏可见，内容靠 insets 自己让位（targetSdk 35+ 强制 edge-to-edge，
     * decorFitsSystemWindows(true) 已经不起作用，这里统一改成手动加 padding）。
     * 横屏：沉浸，隐藏系统栏。
     */
    private void applyWindowMode() {
        boolean land = isLandscape();
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat ctl =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (land) {
            // 横屏保留状态栏（网络/时间/电量），只把导航栏藏起来
            ctl.show(WindowInsetsCompat.Type.statusBars());
            ctl.hide(WindowInsetsCompat.Type.navigationBars());
            ctl.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        } else {
            ctl.show(WindowInsetsCompat.Type.systemBars());
            ctl.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_DEFAULT);
        }
        // 播放器永远是黑底，系统栏图标固定白色，深浅色主题都不跟着变。
        ctl.setAppearanceLightStatusBars(false);
        ctl.setAppearanceLightNavigationBars(false);
    }

    /** 监听系统栏尺寸，竖屏给整页让位，横屏给顶栏/底栏让位 */
    private void installInsets() {
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (v, wi) -> {
            androidx.core.graphics.Insets sb = wi.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            insetTop = sb.top;
            if (sb.top > 0) insetTopStable = sb.top;
            insetBottom = sb.bottom;
            insetLeft = sb.left;
            insetRight = sb.right;
            applyInsetPadding();
            return WindowInsetsCompat.CONSUMED;
        });
        root.requestApplyInsets();
    }

    private void applyInsetPadding() {
        int barH = isLandscape() ? 48 : 46;
        // 横屏状态栏会跟着控件一起隐藏/出现，用它第一次给的稳定高度撑住顶栏，避免布局跳动
        int top = isLandscape() ? Math.max(insetTop, insetTopStable) : insetTop;
        if (topBar != null) {
            int left = Ui.dp(this, isLandscape() ? 10 : 8) + insetLeft;
            int right = Ui.dp(this, isLandscape() ? 10 : 8) + insetRight;
            topBar.setPadding(left, top, right, 0);
            if (topBar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) topBar.getLayoutParams();
                int h = Ui.dp(this, barH) + top;
                if (lp.height != h) {
                    lp.height = h;
                    topBar.setLayoutParams(lp);
                }
            }
        }
        if (boostTip != null
                && boostTip.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams bp =
                    (FrameLayout.LayoutParams) boostTip.getLayoutParams();
            int bpBottom = Ui.dp(this, isLandscape() ? 78 : 132) + insetBottom;
            if (bp.gravity != (Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL)
                    || bp.bottomMargin != bpBottom) {
                bp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                bp.bottomMargin = bpBottom;
                bp.topMargin = 0;
                boostTip.setLayoutParams(bp);
            }
        }
        // 侧滑面板（详情/选集/评论）整体让开状态栏与导航栏
        if (panelLayer != null) {
            panelLayer.setPadding(insetLeft, top + Ui.dp(this, 8), insetRight, insetBottom);
        }
        if (bottomBar != null) {
            if (isLandscape()) {
                bottomBar.setPadding(Ui.dp(this, 16) + insetLeft, Ui.dp(this, 6),
                        Ui.dp(this, 12) + insetRight, Ui.dp(this, 6) + insetBottom);
            } else {
                bottomBar.setPadding(Ui.dp(this, 16) + insetLeft, Ui.dp(this, 8),
                        Ui.dp(this, 10) + insetRight, Ui.dp(this, 10) + insetBottom);
            }
        }
        if (isFoldLaptop()) layoutPortraitVideo();
    }

    private void buildUi() {
        applyWindowMode();
        root.removeAllViews();
        sideCol = null;
        infoCol = null;
        bottomBar = null;
        topBar = null;
        fullRow = null;
        hotLine = null;
        stage = null;
        choiceLayer = null;
        choiceCard = null;
        choiceList = null;
        downloadLayer = null;
        downloadCard = null;
        downloadGrid = null;
        downloadTabs = null;
        downloadOpen = false;
        panelWhich = P_NONE;
        panelOpen = false;
        moreOpen = false;
        moreLayer = null;
        moreHolder = null;
        shareLayer = null;
        nextPreview = null;
        prevPreview = null;
        favAligned = false;
        favAlignHooked = false;
        panelLayer = null;
        speedPop = null;
        centerWrap = null;
        lockBtn = null;
        lockIcon = null;
        foldPanel = null;
        foldTabRow = null;
        foldPanelTopY = 0;

        if (videoView.getParent() != null) {
            ((ViewGroup) videoView.getParent()).removeView(videoView);
        }

        wideLand = wantWideLandscape();
        widePort = wantWidePort();
        if (isLandscape()) buildLandscape();
        else buildPortrait();

        buildStatusTip();
        buildMoreSheet();
        buildShareSheet();
        buildPanel();
        // 必须在 buildPanel() 之后创建，保证 reparent 的是当前这代 panelEpBox/panelCommentBox；
        // buildFoldPanel 内部会把 foldPanel 插到 moreLayer 之前，使所有底部弹层仍在面板之上
        if (isFoldLaptop()) buildFoldPanel();
        buildChoiceSheet();
        buildDownloadSheet();
        buildSpeedPop();
        buildCastBar();
        buildCastRemote();

        installInsets();
        videoView.post(this::applyVideoAspect);
        root.post(this::resetCards);
        syncCenter();
        updateCastBar();
        if (castRemoteOpen) showCastRemote();
        if (isFoldLaptop()) applyFoldUiVisibility();
        if (locked) applyLockUiNow();
    }

    private boolean isFoldLaptop() {
        if (!FoldPosture.isFoldableDevice(this)) return false;
        if (foldLaptop && foldSplitY <= 0) {
            foldSplitY = screenHNow() / 2;
        }
        return foldLaptop;
    }

    private void applyLockUiNow() {
        if (lockIcon != null) {
            lockIcon.setImageResource(locked ? R.drawable.ic_lock : R.drawable.ic_lock_open);
        }
        if (locked) {
            controlsVisible = false;
            setControlsAlpha(0f, 0);
            showLockOnly();
        }
    }

    private void applyFoldUiVisibility() {
        if (bottomBar != null) bottomBar.setVisibility(View.GONE);
        if (sideCol != null) sideCol.setVisibility(View.GONE);
        if (fullRow != null) fullRow.setVisibility(View.GONE);
    }

    private int screenHNow() {
        return root.getHeight() > 0 ? root.getHeight()
                : getResources().getDisplayMetrics().heightPixels;
    }

    private int screenWNow() {
        return root.getWidth() > 0 ? root.getWidth()
                : getResources().getDisplayMetrics().widthPixels;
    }

    private void buildFoldPanel() {
        if (panelEpBox == null || panelCommentBox == null) return;
        if (panelEpBox.getParent() instanceof ViewGroup) {
            ((ViewGroup) panelEpBox.getParent()).removeView(panelEpBox);
        }
        if (panelCommentBox.getParent() instanceof ViewGroup) {
            ((ViewGroup) panelCommentBox.getParent()).removeView(panelCommentBox);
        }

        foldPanel = new FrameLayout(this);
        foldPanel.setBackgroundColor(0xFF141417);
        foldPanel.setClickable(true);
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        // 插到 moreLayer 前面：moreLayer/shareLayer/panelLayer/choiceLayer 等弹层全部在 foldPanel 之上
        int zIdx = moreLayer != null ? root.indexOfChild(moreLayer) : -1;
        if (zIdx >= 0) root.addView(foldPanel, zIdx, flp);
        else root.addView(foldPanel, flp);
        updateFoldPanelBounds();

        LinearLayout col = Ui.col(this);
        foldPanel.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        foldTabRow = Ui.row(this);
        foldTabRow.setGravity(Gravity.CENTER_VERTICAL);
        foldTabRow.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 6));
        col.addView(foldTabRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 44)));

        TextView epT = foldTabLabel("选集", 0);
        foldTabRow.addView(epT);
        LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 30));
        cp.leftMargin = Ui.dp(this, 10);
        foldTabRow.addView(foldTabLabel("评论", 1), cp);

        View sp = new View(this);
        foldTabRow.addView(sp, Ui.lp(0, 1, 1f));

        TextView exit = Ui.text(this, "恢复标准版式", 11.5f, 0xFFB9BEC7);
        exit.setGravity(Gravity.CENTER);
        exit.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        exit.setBackground(Ui.round(0x26FFFFFF, Ui.dp(this, 13)));
        exit.setOnClickListener(v -> {
            AppPrefs.setFoldMode(this, 2);
            foldLaptop = false;
            buildUi();
            restoreUiState();
        });
        foldTabRow.addView(exit);

        FrameLayout body = new FrameLayout(this);
        col.addView(body, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        body.addView(panelEpBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        body.addView(panelCommentBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        refreshFoldTabs();
        layoutPortraitVideo();
    }

    private TextView foldTabLabel(String text, int tab) {
        TextView t = Ui.bold(this, text, 12.5f, foldTab == tab ? 0xFF1B1B1D : 0xFFE6E9EE);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), 0);
        t.setTag(tab);
        t.setOnClickListener(v -> switchFoldTab((Integer) t.getTag()));
        return t;
    }

    private void switchFoldTab(int tab) {
        foldTab = tab;
        refreshFoldTabs();
        if (tab == 0) buildEpisodeGrid();
        else if (commentBox != null) {
            try {
                commentBox.setTitle(commentTitle());
                commentBox.reload();
            } catch (Throwable ignored) {
            }
        }
    }

    private void refreshFoldTabs() {
        if (foldTabRow != null) {
            for (int i = 0; i < foldTabRow.getChildCount(); i++) {
                View v = foldTabRow.getChildAt(i);
                Object tag = v.getTag();
                if (tag instanceof Integer && v instanceof TextView) {
                    boolean on = foldTab == (Integer) tag;
                    ((TextView) v).setTextColor(on ? 0xFF1B1B1D : 0xFFE6E9EE);
                    v.setBackground(Ui.round(on ? Ui.C_AMBER : 0x1AFFFFFF, Ui.dp(this, 13)));
                }
            }
        }
        if (panelEpBox != null) {
            panelEpBox.setVisibility(foldTab == 0 ? View.VISIBLE : View.GONE);
            if (foldLaptop && panelEpBox instanceof ViewGroup
                    && ((ViewGroup) panelEpBox).getChildCount() > 0) {
                ((ViewGroup) panelEpBox).getChildAt(0).setVisibility(View.GONE);
            }
        }
        if (panelCommentBox != null) {
            panelCommentBox.setVisibility(foldTab == 1 ? View.VISIBLE : View.GONE);
            if (foldLaptop && panelCommentBox instanceof ViewGroup
                    && ((ViewGroup) panelCommentBox).getChildCount() > 0) {
                ((ViewGroup) panelCommentBox).getChildAt(0).setVisibility(View.GONE);
            }
        }
        if (foldTab == 0) buildEpisodeGrid();
    }

    private void applyFoldPanelBounds(int panelTop) {
        if (foldPanel == null || root == null) return;
        int fullH = screenHNow();
        int pTop = Math.max(0, Math.min(fullH - 1, panelTop));
        int h = Math.max(1, fullH - pTop);
        FrameLayout.LayoutParams lp = foldPanel.getLayoutParams() instanceof FrameLayout.LayoutParams
                ? (FrameLayout.LayoutParams) foldPanel.getLayoutParams()
                : new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h);
        if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT || lp.height != h
                || lp.gravity != Gravity.TOP || lp.topMargin != pTop) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = h;
            lp.gravity = Gravity.TOP;
            lp.topMargin = pTop;
            foldPanel.setLayoutParams(lp);
            foldPanel.post(foldPanel::requestLayout);
        }
        if (lockBtn != null) lockBtn.bringToFront();
    }

    private void updateFoldPanelBounds() {
        int fullH = screenHNow();
        int pTop = foldPanelTopY > 0 ? foldPanelTopY
                : (foldSplitY > 0 ? foldSplitY : fullH / 2);
        applyFoldPanelBounds(pTop);
    }

    private final Runnable foldCheckTask = new Runnable() {
        @Override
        public void run() {
            FoldPosture.State st = foldPosture.evaluate(PlayerActivity.this,
                    screenWNow(), screenHNow());
            boolean want = st.laptop;
            if (want != foldLaptop) {
                foldLaptop = want;
                foldSplitY = st.splitY;
                foldPanelTopY = 0;
                if (panelOpen) {
                    panelOpen = false;
                    panelWhich = P_NONE;
                    if (panelLayer != null) panelLayer.setVisibility(View.GONE);
                }
                buildUi();
                restoreUiState();
            }
            ui.postDelayed(this, 1200L);
        }
    };

    private String foldModeLabel() {
        int m = AppPrefs.foldMode(this);
        return m == 1 ? "强制开启" : (m == 2 ? "已关闭" : "自动");
    }

    private void showFoldSheet() {
        hideMore();
        showChoiceSheet("半折笔记本模式",
                new String[]{"自动（随铰链姿态）", "强制开启（上画面下选集/评论）", "关闭"},
                AppPrefs.foldMode(this), index -> {
                    AppPrefs.setFoldMode(this, index);
                    FoldPosture.State st = foldPosture.evaluate(this, screenWNow(), screenHNow());
                    foldLaptop = st.laptop;
                    foldSplitY = st.splitY > 0 ? st.splitY : screenHNow() / 2;
                    buildUi();
                    restoreUiState();
                    flashTip("半折模式：" + foldModeLabel(), 1200);
                });
    }

    /**
     * 竖屏画面：自适应（contain），不裁不铺满。
     * 画面区让出顶栏与底部信息区，横屏视频底边贴住信息区，竖屏视频在这个区域里居中。
     */
    private void layoutPortraitVideo() {
        if (videoView == null || videoHost == null) return;
        if (!(videoHost.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        if (!(videoView.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        int stackH = bottomBar != null ? bottomBar.getHeight() : 0;

        int pw = screenWNow();
        int fullH = screenHNow();
        boolean fillMode = displayMode == 1;
        boolean laptop = isFoldLaptop();
        int barTop = isLandscape() ? Math.max(insetTop, insetTopStable) : insetTop;

        if (laptop) {
            // 半折模式：横屏视频铺满上屏全宽、下方面板紧贴画面底边；竖屏视频在上半屏 contain
            int top = barTop + Ui.dp(this, isLandscape() ? 48 : 46);
            int splitHint = foldSplitY > 0 ? foldSplitY : fullH / 2;
            VideoLayout.LaptopResult lr = VideoLayout.laptop(pw, fullH, top, videoAspect,
                    displayMode, Ui.dp(this, 165), splitHint);
            foldPanelTopY = lr.panelTop;

            FrameLayout.LayoutParams lh = (FrameLayout.LayoutParams) videoHost.getLayoutParams();
            if (lh.topMargin != lr.videoTop || lh.bottomMargin != fullH - lr.panelTop) {
                lh.topMargin = lr.videoTop;
                lh.bottomMargin = fullH - lr.panelTop;
                videoHost.setLayoutParams(lh);
                videoHost.post(videoHost::requestLayout);
            }

            FrameLayout.LayoutParams vl = (FrameLayout.LayoutParams) videoView.getLayoutParams();
            if (vl.width != lr.w || vl.height != lr.h || vl.gravity != Gravity.CENTER
                    || vl.bottomMargin != 0) {
                vl.width = lr.w;
                vl.height = lr.h;
                vl.gravity = Gravity.CENTER;
                vl.bottomMargin = 0;
                videoView.setLayoutParams(vl);
                videoView.post(videoView::requestLayout);
            } else if (videoView.getWidth() != lr.w || videoView.getHeight() != lr.h) {
                videoView.post(videoView::requestLayout);
            }
            if (videoView.getScaleX() != 1f || videoView.getScaleY() != 1f) {
                videoView.setScaleX(1f);
                videoView.setScaleY(1f);
            }
            applyFoldPanelBounds(lr.panelTop);
            applyFoldUiVisibility();
            return;
        }

        int top = (fillMode || widePort) ? 0 : insetTop + Ui.dp(this, 46);
        int bottom = (fillMode || widePort) ? 0 : stackH;

        FrameLayout.LayoutParams hlp = (FrameLayout.LayoutParams) videoHost.getLayoutParams();
        if (hlp.topMargin != top || hlp.bottomMargin != bottom) {
            hlp.topMargin = top;
            hlp.bottomMargin = bottom;
            videoHost.setLayoutParams(hlp);
            videoHost.post(videoHost::requestLayout);
        }

        VideoLayout.Result r = VideoLayout.portrait(pw, fullH, top, bottom, fillMode,
                Ui.isWide(this), videoAspect, displayMode, Ui.dp(this, 120));

        FrameLayout.LayoutParams vlp = (FrameLayout.LayoutParams) videoView.getLayoutParams();
        if (vlp.width != r.w || vlp.height != r.h || vlp.gravity != Gravity.CENTER
                || vlp.bottomMargin != 0) {
            vlp.width = r.w;
            vlp.height = r.h;
            vlp.gravity = Gravity.CENTER;
            vlp.bottomMargin = 0;
            videoView.setLayoutParams(vlp);
            videoView.post(videoView::requestLayout);
        } else if (videoView.getWidth() != r.w || videoView.getHeight() != r.h) {
            videoView.post(videoView::requestLayout);
        }
        if (Math.abs(videoView.getScaleX() - r.scale) > 0.001f
                || Math.abs(videoView.getScaleY() - r.scale) > 0.001f) {
            videoView.setScaleX(r.scale);
            videoView.setScaleY(r.scale);
        }
        if (laptop) applyFoldUiVisibility();
        syncFullRow();
        positionSideCol();
    }

    private void applyVideoAspect() {
        if (videoView == null || videoView.getParent() == null) return;
        View host = (View) videoView.getParent();
        int pw = host.getWidth();
        int ph = host.getHeight();
        if (pw <= 0 || ph <= 0) return;

        if (isFoldLaptop()) {
            layoutPortraitVideo();
            return;
        }
        if (!isLandscape()) {
            layoutPortraitVideo();
            syncFullRow();
            return;
        }

        if (Math.abs(videoView.getScaleX() - 1f) > 0.001f) {
            videoView.setScaleX(1f);
            videoView.setScaleY(1f);
        }

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) videoView.getLayoutParams();
        int oldW = lp.width;
        int oldH = lp.height;
        if (displayMode == 0 && videoAspect <= 0f) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        } else {
            VideoLayout.Result r = VideoLayout.landscape(pw, ph, videoAspect, displayMode);
            lp.width = r.w;
            lp.height = r.h;
        }
        lp.gravity = Gravity.CENTER;
        if (lp.width != oldW || lp.height != oldH) {
            videoView.setLayoutParams(lp);
            videoView.post(videoView::requestLayout);
        } else if (videoView.getWidth() != lp.width || videoView.getHeight() != lp.height) {
            videoView.post(videoView::requestLayout);
        }
    }

    private void syncFullRow() {
        if (fullRow == null || isLandscape()) return;
        boolean wide;
        ViewGroup.LayoutParams vlp = videoView != null ? videoView.getLayoutParams() : null;
        if (vlp != null && vlp.width > 0 && vlp.height > 0) {
            wide = vlp.width > vlp.height;
        } else {
            wide = videoAspect > 1.02f;
        }
        int before = fullRow.getVisibility();
        if (!wide || isFoldLaptop()) {
            favAligned = false;
            fullRow.setVisibility(View.GONE);
        } else if (!favAligned) {
            // 位置还没算出来就先别显示，否则会先出现在底部再跳上去
            fullRow.setVisibility(View.INVISIBLE);
            fullRow.post(this::alignFullRowToFav);
        } else {
            fullRow.post(this::alignFullRowToFav);
            if (before != View.VISIBLE) fullRow.setVisibility(View.VISIBLE);
        }
    }

    private void downloadCurrent() {
        if (downloading) {
            flashTip("已经在下载了", 1200);
            return;
        }
        if (videoId <= 0) {
            flashTip("正文视频不支持下载", 1200);
            return;
        }
        final int targetEp = ep;
        String exist = Store.get(this).localFile(videoId, targetEp);
        if (exist != null && !exist.isEmpty() && Store.get(this).isFileAlive(exist)) {
            flashTip("第 " + targetEp + " 集已经下载过了", 1500);
            return;
        }
        hideMore();
        downloading = true;
        flashTip("正在获取第 " + targetEp + " 集地址…", 1500);
        Api.playback(videoId, targetEp, new Api.Cb<String>() {
            @Override
            public void ok(String url) {
                if (url == null || url.isEmpty()) {
                    downloading = false;
                    flashTip("这一集没有可下载的地址", 1500);
                    return;
                }
                String series = dramaTitle == null || dramaTitle.isEmpty() ? "未命名" : dramaTitle;
                Downloads.requestPermission(PlayerActivity.this);
                HlsDownloader.download(PlayerActivity.this, url, series,
                        "第" + targetEp + "集.mp4", videoId, targetEp, epCount,
                        dramaTitle, cover, new HlsDownloader.Cb() {
                            @Override
                            public void onProgress(int done, int total, String note) {
                            }

                            @Override
                            public void onBytes(long bytes, long total, int segDone,
                                                int segTotal, String note) {
                                int pct = total > 0
                                        ? (int) Math.min(100, bytes * 100 / total) : 0;
                                runOnUiThread(() -> {
                                    if (downloading) {
                                        flashTip("下载中 " + pct + "%  "
                                                + Downloads.fmtBytes(bytes), 1200);
                                    }
                                });
                            }

                            @Override
                            public void onDone(String uri, long size) {
                                downloading = false;
                                if (uri != null && !uri.isEmpty()) {
                                    Store.get(PlayerActivity.this).cacheEpisode(videoId,
                                            dramaTitle, cover, targetEp,
                                            epCount > 0 ? epCount : targetEp);
                                    Store.get(PlayerActivity.this)
                                            .saveLocalFile(videoId, targetEp, uri, size);
                                }
                                runOnUiThread(() -> flashTip(
                                        "第 " + targetEp + " 集已缓存 · "
                                                + Downloads.fmtBytes(size), 2000));
                            }

                            @Override
                            public void onErr(String msg) {
                                downloading = false;
                                runOnUiThread(() -> flashTip("下载失败：" + msg, 1800));
                            }
                        });
            }

            @Override
            public void err(String msg) {
                downloading = false;
                flashTip("地址获取失败：" + msg, 1600);
            }
        });
    }

    private void castToScreen() {
        hideMore();
        try {
            startActivity(new Intent("android.settings.CAST_SETTINGS")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            flashTip("已打开系统无线投屏", 1200);
            return;
        } catch (ActivityNotFoundException ignored) {
            // 老系统没有 CAST_SETTINGS
        }
        try {
            startActivity(new Intent("android.settings.WIFI_DISPLAY_SETTINGS")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) {
            flashTip("这台设备没有投屏入口", 1500);
        }
    }

    private String sleepLabel() {
        if (sleepAt <= 0L) return "未开启";
        long left = sleepAt - System.currentTimeMillis();
        if (left <= 0L) return "已结束";
        return "剩 " + Math.max(1, left / 60000L) + " 分钟";
    }

    private void pickSleep() {
        sleepPick = (sleepPick + 1) % SLEEP_MINUTES.length;
        int minutes = SLEEP_MINUTES[sleepPick];
        if (minutes <= 0) {
            sleepAt = 0L;
            flashTip("已取消定时关闭", 1200);
        } else {
            sleepAt = System.currentTimeMillis() + minutes * 60000L;
            flashTip(minutes + " 分钟后关闭播放", 1500);
            ui.postDelayed(sleepCheck, 1000L);
        }
        hideMore();
    }

    private final Runnable sleepCheck = new Runnable() {
        @Override
        public void run() {
            if (sleepAt <= 0L) return;
            if (System.currentTimeMillis() >= sleepAt) {
                sleepAt = 0L;
                if (player != null) player.pause();
                flashTip("定时关闭：已暂停播放", 1800);
                return;
            }
            ui.postDelayed(this, 1000L);
        }
    };

    private void enterPip() {
        hideMore();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            flashTip("小窗播放需要 Android 8.0 以上", 1600);
            return;
        }
        try {
            int w = videoView != null && videoView.getWidth() > 0 ? videoView.getWidth() : 16;
            int h = videoView != null && videoView.getHeight() > 0 ? videoView.getHeight() : 9;
            enterPictureInPictureMode(new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational(w, h)).build());
        } catch (Throwable t) {
            flashTip("小窗播放启动失败：" + t.getClass().getSimpleName(), 1600);
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip,
                                              @NonNull Configuration newConfig) {
        super.onPictureInPictureModeChanged(inPip, newConfig);
        if (inPip) {
            setControlsAlpha(0f, 0);
            if (moreLayer != null) moreLayer.setVisibility(View.GONE);
            if (panelLayer != null) panelLayer.setVisibility(View.GONE);
        } else {
            controlsVisible = true;
            setControlsAlpha(1f, 150);
            scheduleHide();
        }
    }

    // ================================================================ 提示

    private void flashTip(String text, long holdMs) {
        if (boostTip == null) return;
        ui.removeCallbacks(hideTipTask);
        boostTip.animate().cancel();
        boostTip.setText(text);
        boostTip.setAlpha(1f);
        boostTip.setVisibility(View.VISIBLE);
        ui.postDelayed(hideTipTask, holdMs);
    }

    private void hideTipNow() {
        if (boostTip == null) return;
        ui.removeCallbacks(hideTipTask);
        boostTip.animate().cancel();
        boostTip.setAlpha(0f);
        boostTip.setVisibility(View.GONE);
    }

    private final Runnable hideTipTask = new Runnable() {
        @Override
        public void run() {
            if (boostTip == null) return;
            boostTip.animate().alpha(0f).setDuration(170)
                    .withEndAction(() -> boostTip.setVisibility(View.GONE)).start();
        }
    };

    // ================================================================ 数据

    private void loadEpisodes() {
        Api.detail(videoId, new Api.Cb<Models.Detail>() {
            @Override
            public void ok(Models.Detail d) {
                episodes.clear();
                episodes.addAll(d.episodes);
                cover = d.info.cover;
                synopsisText = d.info.desc == null ? "" : d.info.desc;
                dramaFinished = d.info.finished;
                epCount = d.info.epCount > 0 ? d.info.epCount : d.episodes.size();
                if (dramaTitle.isEmpty()) dramaTitle = d.info.title;
                if (titleLine != null) titleLine.setText(dramaTitle);
                if (epPill != null) {
                    if (isLandscape()) epPill.setText("选集");
                    else epPill.setText(epPillText());
                }
                buildEpisodeGrid();
                syncFavorite(false);
                refreshHotLine();
                loadHeatComment();
            }

            @Override
            public void err(String msg) {
            }
        });
    }

    private String epPillText() {
        String state = dramaFinished ? "已完结" : "连载中";
        if (epCount > 0) return "选集 · " + state + " · 全 " + epCount + " 集";
        return "选集";
    }

    private void buildEpisodeGrid() {
        if (epGrid == null) return;
        epGrid.removeAllViews();
        int gap = Ui.dp(this, 8);
        int screen = isLandscape()
                ? (int) (getResources().getDisplayMetrics().widthPixels * 0.46f)
                : sheetContentWidthPx();
        // 展开态弹层限宽后按容器宽度增列（外屏/手机保持 5 列）
        int col = isLandscape() ? 5 : Math.max(5, Math.min(8,
                (int) Math.floor(screen / (float) Ui.dp(this, 64))));
        epGrid.setColumnCount(col);
        int cellW = Math.max(1, (screen - Ui.dp(this, 40) - gap * (col - 1)) / col);
        for (int i = 0; i < episodes.size(); i++) {
            final int num = episodes.get(i).ep;
            TextView chip = Ui.text(this, String.valueOf(num), 12f,
                    num == ep ? Ui.onAmber() : Ui.C_TEXT);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(0, Ui.dp(this, 9), 0, Ui.dp(this, 9));
            chip.setBackground(num == ep
                    ? Ui.round(Ui.C_AMBER, Ui.dp(this, 10))
                    : Ui.stroke(Ui.chipFill(), Ui.chipStroke(), Ui.dp(this, 10), 1));
            chip.setOnClickListener(v -> {
                closePanel();
                switchTo(num);
            });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = cellW;
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            lp.setMargins(0, i >= col ? gap : 0, 0, 0);
            lp.columnSpec = GridLayout.spec(i % col, 1f);
            chip.setLayoutParams(lp);
            epGrid.addView(chip);
        }
    }

    // ================================================================ 播放

    private void prepare() {
        statusTip.setVisibility(View.GONE);
        statusTip.setOnClickListener(null);
        final int targetEp = ep;
        restoredPosition = false;
        if (!streamUrl.isEmpty()) {
            currentUrl = streamUrl;
            startStream(streamUrl);
            return;
        }
        String stored = Store.get(this).localFile(videoId, targetEp);
        String localUri = null;
        if (!forceOnline) {
            localUri = MediaSave.resolvePlayable(this, stored);
            boolean alive = localUri != null && !localUri.isEmpty()
                    && Store.get(this).isFileAlive(localUri);
            logPlay("prepare ep=" + targetEp + " stored=" + stored + " resolved=" + localUri
                    + " alive=" + alive);
            if (!alive) {
                // 记录里的路径失效（老版本存的是相对路径、或重名副本被删）：按剧名+集数重找
                String found = MediaSave.findByEpisode(this, dramaTitle, targetEp);
                logPlay("prepare findByEpisode -> " + found);
                if (found != null && Store.get(this).isFileAlive(found)) {
                    localUri = found;
                    Store.get(this).saveLocalFile(videoId, targetEp, found);
                } else {
                    localUri = null;
                }
            }
            if (localUri == null && stored != null && !stored.isEmpty()) {
                // 记录彻底失效才清，避免每次进来都拿一条死路径
                Store.get(this).clearLocalFile(videoId, targetEp);
                flashTip("本地缓存不可用，改用在线播放", 1800);
            }
        }
        forceOnline = false;
        if (localUri != null && !localUri.isEmpty()) {
            statusTip.setVisibility(View.GONE);
            startLocal(localUri);
            setEpTitle(targetEp);
            watchLocalPlayback(targetEp);
            return;
        }
        Api.playback(videoId, targetEp, new Api.Cb<String>() {
            @Override
            public void ok(String url) {
                currentUrl = url;
                playingLocal = false;
                autoLineRetry = 0;
                durationMs = 0;
                player.setMediaItem(MediaItem.fromUri(url));
                player.setPlaybackSpeed(boostLocked ? boostSpeed : speed);
                player.prepare();
                player.setPlayWhenReady(true);
                setEpTitle(targetEp);
            }

            @Override
            public void err(String msg) {
                // 网络拿不到地址：能读本地就读本地（飞行模式 / 弱网下的主要出路）
                String fallback = MediaSave.resolvePlayable(PlayerActivity.this,
                        Store.get(PlayerActivity.this).localFile(videoId, targetEp));
                if (fallback == null || fallback.isEmpty()
                        || !Store.get(PlayerActivity.this).isFileAlive(fallback)) {
                    fallback = MediaSave.findByEpisode(PlayerActivity.this, dramaTitle, targetEp);
                    logPlay("playback err, findByEpisode -> " + fallback);
                }
                if (fallback != null && !fallback.isEmpty()
                        && Store.get(PlayerActivity.this).isFileAlive(fallback)) {
                    Store.get(PlayerActivity.this).saveLocalFile(videoId, targetEp, fallback);
                    statusTip.setVisibility(View.GONE);
                    startLocal(fallback);
                    setEpTitle(targetEp);
                    flashTip("离线播放：第 " + targetEp + " 集（本地缓存）", 1600);
                    return;
                }
                statusTip.setVisibility(View.VISIBLE);
                statusTip.setText("地址获取失败：" + msg + "\n点击重试");
                statusTip.setOnClickListener(v -> prepare());
            }
        });
    }

    private void setEpTitle(int targetEp) {
        if (epLabel == null) return;
        if (isLandscape()) {
            epLabel.setText((dramaTitle == null || dramaTitle.isEmpty() ? "" : dramaTitle + "  ")
                    + "第 " + targetEp + " 集");
        } else {
            epLabel.setText("第 " + targetEp + " 集");
        }
    }

    /** content:// 复制到私有 cache 目录，返回 file:// 绝对路径；失败返回 null */
    private String ensureFileUri(String uri) {
        try {
            android.net.Uri u = android.net.Uri.parse(uri);
            File dir = new File(getCacheDir(), "local_play");
            if (!dir.exists()) dir.mkdirs();
            // 文件名用媒体 id：id 唯一，重下后 id 变、名字跟着变，不会复用旧文件
            String name = "m" + (u.getLastPathSegment() == null ? "x" : u.getLastPathSegment());
            File out = new File(dir, name);
            if (out.exists() && out.length() > 0) {
                logPlay("ensureFileUri hit cache " + out.getAbsolutePath());
                return out.getAbsolutePath();
            }
            try (InputStream in = getContentResolver().openInputStream(u);
                 java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                if (in == null) return null;
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
            }
            if (out.length() > 0) {
                logPlay("ensureFileUri copied " + out.length() + " -> " + out.getAbsolutePath());
                return out.getAbsolutePath();
            }
            out.delete();
            return null;
        } catch (Throwable t) {
            logPlay("ensureFileUri failed: " + t);
            return null;
        }
    }

    /**
     * 本地文件起播看门狗：只做「超时提示」，不再自动切在线。
     * 大文件（几百 MB）读 moov 慢几秒是正常的，自动切在线在没网时等于直接播不了。
     */
    private void watchLocalPlayback(final int targetEp) {
        ui.postDelayed(() -> {
            if (!playingLocal || player == null) return;
            if (ep != targetEp) return;
            int st = player.getPlaybackState();
            if (st == Player.STATE_ENDED || st == Player.STATE_READY) return;
            if (player.getCurrentPosition() > 0 || player.isPlaying()) return;
            logPlay("local still not playing after 12s, state=" + st
                    + " isTs=" + MediaSave.isTs(PlayerActivity.this, currentUrl));
            statusTip.setVisibility(View.VISIBLE);
            if (!MediaSave.isTs(this, currentUrl)) {
                // 老版本下的是「先视频后音频」remux 出来的 mp4，音视频时间戳交错已坏，
                // 播到几十秒就卡死。只能删掉重新缓存（新版存 TS，不会有这个问题）
                statusTip.setText("这是旧格式缓存，无法正常播放。点此删除后重新缓存");
                statusTip.setOnClickListener(v -> {
                    statusTip.setVisibility(View.GONE);
                    Store.get(PlayerActivity.this).removeCachedEpisodes(videoId,
                            java.util.Collections.singletonList(targetEp));
                    String local = Store.get(PlayerActivity.this).localFile(videoId, targetEp);
                    MediaSave.delete(PlayerActivity.this, local);
                    clearLocalPlayCopy();
                    forceOnline = true;
                    prepare();
                });
            } else {
                statusTip.setText("本地文件加载较慢，点此重试");
                statusTip.setOnClickListener(v -> {
                    statusTip.setVisibility(View.GONE);
                    String again = MediaSave.findByEpisode(PlayerActivity.this, dramaTitle, targetEp);
                    startLocal(again != null ? again : currentUrl);
                    watchLocalPlayback(targetEp);
                });
            }
        }, 12000L);
    }

    /** 清掉 content:// 复制到私有目录的播放副本 */
    private void clearLocalPlayCopy() {
        try {
            File dir = new File(getCacheDir(), "local_play");
            File[] fs = dir.listFiles();
            if (fs == null) return;
            for (File f : fs) f.delete();
        } catch (Throwable ignored) {
        }
    }

    private void startLocal(String uri) {
        currentUrl = uri;
        playingLocal = true;
        durationMs = 0;
        localRetried = false;
        logPlay("startLocal " + uri);
        // 下载器给的是裸路径时 MediaItem.fromUri 会解析失败，统一转成 file://
        if (uri != null && !uri.contains("://")) {
            uri = android.net.Uri.fromFile(new java.io.File(uri)).toString();
            currentUrl = uri;
        }
        // content:// 的 seek 在部分机型上不可靠（mp4 的 moov 在末尾时会反复缓冲、
        // 卡在第一帧）。先复制到私有目录走 file://，FileDataSource 的 seek 是稳的。
        if (uri != null && uri.startsWith("content://")) {
            String fileUri = ensureFileUri(uri);
            if (fileUri != null) {
                uri = fileUri;
                currentUrl = uri;
            }
        }
        try {
            androidx.media3.exoplayer.source.MediaSource ms =
                    new androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
                            new DefaultDataSource.Factory(this))
                            .createMediaSource(MediaItem.fromUri(uri));
            player.setMediaSource(ms);
        } catch (Throwable t) {
            player.setMediaItem(MediaItem.fromUri(uri));
        }
        player.setPlaybackSpeed(boostLocked ? boostSpeed : speed);
        player.prepare();
        player.setPlayWhenReady(true);
        player.play();
    }

    private void startStream(String url) {
        currentUrl = url;
        playingLocal = false;
        durationMs = 0;
        player.setMediaItem(MediaItem.fromUri(url));
        player.setPlaybackSpeed(boostLocked ? boostSpeed : speed);
        player.prepare();
        player.setPlayWhenReady(true);
    }

    private void switchTo(int target) {
        if (!streamUrl.isEmpty()) return;
        saveHistory();
        if (cardNext != null) cardNext.setTag(null);
        if (cardPrev != null) cardPrev.setTag(null);
        final String prevUrl = currentUrl;
        if (nextLoader != null) {
            try {
                if (nextPreview != null) nextLoader.clearVideoTextureView(nextPreview);
            } catch (Throwable ignored) {
            }
            nextLoader.release();
            nextLoader = null;
            nextPreppedUrl = "";
        }
        ep = target;
        startMs = 0;
        autoLineRetry = 0;
        setEpTitle(ep);
        if (epPill != null) epPill.setText(isLandscape() ? "选集" : epPillText());
        buildEpisodeGrid();
        refreshLikeState();
        refreshHotLine();
        loadHeatComment();
        prepare();
        // 上一集缓存别急着删：刚切走就删，回看又要重新缓冲
        ui.postDelayed(() -> evictPrevious(prevUrl), 15000L);
    }

    private void playPrev() {
        if (!streamUrl.isEmpty()) return;
        if (episodes.isEmpty()) {
            if (ep > 1) switchTo(ep - 1);
            else Toast.makeText(this, "已是第一集", Toast.LENGTH_SHORT).show();
            return;
        }
        int idx = -1;
        for (int i = 0; i < episodes.size(); i++) {
            if (episodes.get(i).ep == ep) {
                idx = i;
                break;
            }
        }
        if (idx > 0) switchTo(episodes.get(idx - 1).ep);
        else Toast.makeText(this, "已是第一集", Toast.LENGTH_SHORT).show();
    }

    private void playNext() {
        if (!streamUrl.isEmpty()) {
            if (player != null) player.pause();
            return;
        }
        if (episodes.isEmpty()) {
            switchTo(ep + 1);
            return;
        }
        int idx = -1;
        for (int i = 0; i < episodes.size(); i++) {
            if (episodes.get(i).ep == ep) {
                idx = i;
                break;
            }
        }
        if (idx >= 0 && idx + 1 < episodes.size()) switchTo(episodes.get(idx + 1).ep);
        else Toast.makeText(this, "已是最后一集", Toast.LENGTH_SHORT).show();
    }

    private boolean isLocked() {
        return locked;
    }

    private void togglePlay() {
        if (locked) return;
        if (player.isPlaying()) player.pause();
        else player.play();
    }

    private void syncCenter() {
        if (centerBtn == null || player == null) return;
        // 只有「加载完成且被真正暂停」才显示播放按钮：
        // 刚进页面缓冲中 / 双击快进时 isPlaying 也是 false，别把播放键糊在画面上
        boolean ready = player.getPlaybackState() == Player.STATE_READY
                || player.getPlaybackState() == Player.STATE_ENDED;
        boolean paused = ready && !player.getPlayWhenReady();
        centerBtn.setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause);
        if (centerWrap != null) centerWrap.setVisibility(paused ? View.VISIBLE : View.GONE);
    }

    private void setCenter(float alpha, int ms) {
        if (centerWrap == null) return;
        centerWrap.animate().alpha(alpha).setDuration(ms)
                .withEndAction(() -> {
                    boolean ready = player != null
                            && (player.getPlaybackState() == Player.STATE_READY
                            || player.getPlaybackState() == Player.STATE_ENDED);
                    boolean paused = ready && !player.getPlayWhenReady();
                    centerWrap.setVisibility(alpha > 0f && paused ? View.VISIBLE : View.GONE);
                })
                .start();
    }

    // ================================================================ 预缓存

    private SimpleCache buildMediaCache() {
        synchronized (PlayerActivity.class) {
            if (sMediaCache != null) return sMediaCache;
            try {
                java.io.File dir = new java.io.File(getCacheDir(), "media_cache");
                if (!dir.exists()) dir.mkdirs();
                sMediaCache = new SimpleCache(dir,
                        new androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(
                                180L * 1024 * 1024),
                        new StandaloneDatabaseProvider(this));
            } catch (Throwable t) {
                sMediaCache = null;
            }
            return sMediaCache;
        }
    }

    public static void releaseMediaCacheForClean() {
        synchronized (PlayerActivity.class) {
            if (sMediaCache == null) return;
            try {
                sMediaCache.release();
            } catch (Throwable ignored) {
            }
            sMediaCache = null;
        }
    }

    private int nextEpNumber() {
        if (streamUrl.isEmpty() || videoId <= 0) return 0;
        if (episodes.isEmpty()) return ep + 1;
        for (int i = 0; i < episodes.size(); i++) {
            if (episodes.get(i).ep == ep) {
                return i + 1 < episodes.size() ? episodes.get(i + 1).ep : 0;
            }
        }
        return 0;
    }

    /** 已预载的集号：同一集不重复发地址请求 / 重复建播放器 */
    private int nextPreppedEp = -1;
    private long lastPreloadAt = 0L;

    private void preloadNext() {
        final int nextEp = nextEpNumber();
        if (nextEp <= 0 || cacheFactory == null) return;
        if (downloading) return;
        // ticker 每秒都会喊一次：已经预载过就直接返回，别再发网络请求、别再建播放器
        if (nextPreppedEp == nextEp && nextLoader != null) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastPreloadAt < 20_000L) return;
        lastPreloadAt = now;
        nextPreppedEp = nextEp;
        Api.playback(videoId, nextEp, new Api.Cb<String>() {
            @Override
            public void ok(String url) {
                if (url == null || url.isEmpty() || url.equals(nextPreppedUrl)) return;
                nextPreppedUrl = url;
                try {
                    if (nextLoader != null) {
                        nextLoader.release();
                        nextLoader = null;
                    }
                    DefaultLoadControl lc = new DefaultLoadControl.Builder()
                            .setBufferDurationsMs(60000, 120000, 2000, 4000)
                            .build();
                    nextLoader = new ExoPlayer.Builder(PlayerActivity.this)
                            .setLoadControl(lc)
                            .setMediaSourceFactory(new DefaultMediaSourceFactory(cacheFactory))
                            .build();
                    nextLoader.setMediaItem(MediaItem.fromUri(url));
                    // 提前解码：滑动时看到的是真画面，不是静帧
                    if (nextPreview != null) {
                        nextLoader.setVideoTextureView(nextPreview);
                    }
                    nextLoader.setVolume(0f);
                    nextLoader.prepare();
                    nextLoader.setPlayWhenReady(true);
                    nextLoader.addListener(new Player.Listener() {
                        @Override
                        public void onVideoSizeChanged(@NonNull VideoSize vs) {
                            fitPreview(nextPreview, vs.width, vs.height);
                        }

                        @Override
                        public void onRenderedFirstFrame() {
                            // 首帧已经解码到预览层了，暂停下来：画面留着，不再吃解码器与电量
                            if (nextLoader != null) nextLoader.pause();
                        }
                    });
                } catch (Throwable ignored) {
                }
            }

            @Override
            public void err(String msg) {
                // 这一集没拿到地址：允许 20 秒后再试
                nextPreppedEp = -1;
            }
        });
    }

    /** 预览画面的 TextureView 按视频比例铺满（CENTER_CROP），避免拉伸 */
    private void fitPreview(TextureView tv, int vw, int vh) {
        if (tv == null || vw <= 0 || vh <= 0) return;
        int w = tv.getWidth();
        int h = tv.getHeight();
        if (w <= 0 || h <= 0) return;
        float scale = Math.max(w / (float) vw, h / (float) vh);
        float dx = (w - vw * scale) / 2f;
        float dy = (h - vh * scale) / 2f;
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(scale, scale);
        m.postTranslate(dx, dy);
        tv.setTransform(m);
    }

    private void evictPrevious(String prevUrl) {
        if (prevUrl == null || prevUrl.isEmpty() || mediaCache == null) return;
        try {
            java.util.Set<androidx.media3.datasource.cache.CacheSpan> spans =
                    mediaCache.getCachedSpans(prevUrl);
            for (androidx.media3.datasource.cache.CacheSpan sp : spans) {
                mediaCache.removeSpan(sp);
            }
        } catch (Throwable ignored) {
        }
    }

    // ================================================================ 进度 / 历史

    private void startTicker() {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (player != null) {
                    if (tick % 3 == 0) {
                        logPlay("tick pos=" + player.getCurrentPosition()
                                + " state=" + player.getPlaybackState()
                                + " playing=" + player.isPlaying()
                                + " pwr=" + player.getPlayWhenReady()
                                + " speed=" + player.getPlaybackParameters().speed
                                + " buffered=" + player.getBufferedPercentage());
                    }
                    long pos = player.getCurrentPosition();
                    if (durationMs <= 0) durationMs = (int) Math.max(0, player.getDuration());
                    if (!dragging && durationMs > 0 && seek != null) {
                        // 值没变就不 set：SeekBar 每次 setProgress 都会 invalidate + 重绘
                        int prog = (int) (pos * 1000 / durationMs);
                        if (seek.getProgress() != prog) seek.setProgress(prog);
                        if (timeNow != null) {
                            String t = Ui.hhmmss(pos);
                            if (!t.contentEquals(timeNow.getText())) timeNow.setText(t);
                        }
                        if (timeTotal != null) {
                            String t = Ui.hhmmss(durationMs);
                            if (!t.contentEquals(timeTotal.getText())) timeTotal.setText(t);
                        }
                    }
                    if (seek != null) {
                        int sec = (int) (player.getBufferedPercentage() * 10);
                        if (seek.getSecondaryProgress() != sec) seek.setSecondaryProgress(sec);
                    }
                    if (durationMs > 0 && durationMs - pos < 90_000L && player.isPlaying()) {
                        preloadNext();
                    }
                    // 每 10 秒落一次播放进度：3 秒一写 SharedPreferences 纯属白耗电
                    if (++tick % 10 == 0 && player.isPlaying()) saveHistory();
                }
                // 统一 1 秒一刷：进度条步进 1 秒在视觉上无差，唤醒次数直接砍半
                ui.postDelayed(this, 1000L);
            }
        });
    }

    private void saveHistory() {
        if (!streamUrl.isEmpty()) return;
        if (player == null || videoId <= 0) return;
        long pos = player.getCurrentPosition();
        long dur = player.getDuration();
        if (pos < 0) pos = 0;
        if (dur <= 0 && pos <= 0) return;
        Store st = Store.get(this);
        // 刚点开 / 秒退（不到 3 秒）也要留下「看过第 N 集」：
        // 同一集已有更靠后的进度时保留旧进度，避免退出瞬间把看到的位置抹成 0
        if (pos < 3000) {
            Store.History last = st.historyOf(videoId);
            if (last != null && last.ep == ep && last.positionMs > pos) return;
        }
        st.recordHistory(videoId, dramaTitle, cover, ep, pos,
                dur > 0 ? dur : 0L, epCount);
        // 云端历史开关开启且已登录时才推，默认纯本地
        Sync.pushHistory(this, videoId, ep, epCount, pos, dur > 0 ? dur : 0L, false);
    }

    // ================================================================ 配置变化

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 横竖屏切换后 root 还没重排，用新的 displayMetrics 尺寸重算半折分界线
        int dw = getResources().getDisplayMetrics().widthPixels;
        int dh = getResources().getDisplayMetrics().heightPixels;
        FoldPosture.State st = foldPosture.evaluate(this, dw, dh);
        foldLaptop = st.laptop;
        foldSplitY = st.splitY;
        buildUi();
        restoreUiState();
    }

    private void restoreUiState() {
        setEpTitle(ep);
        if (!isLandscape() && epPill != null) epPill.setText(epPillText());
        if (speedTop != null) {
            speedTop.setText(isLandscape() ? fmtSpeed(speed) : " " + fmtSpeed(speed));
        }
        syncFavorite(true);
        syncLike();
        if (commentText != null && commentTotal > 0) commentText.setText(Ui.shortNum(commentTotal));
        loadHeatComment();
        applyLockUiNow();
        if (isFoldLaptop()) refreshFoldTabs();
        videoView.post(this::applyVideoAspect);
        scheduleHide();
    }

    // ================================================================ 生命周期

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        long nid = intent.getLongExtra(E_ID, videoId);
        String nstream = intent.getStringExtra(E_STREAM);
        int nep = intent.getIntExtra(E_EP, ep);
        String ntitle = intent.getStringExtra(E_TITLE);
        if (nid == videoId && nep == ep && nstream == null) return;
        videoId = nid;
        ep = nep;
        if (ntitle != null) dramaTitle = ntitle;
        if (nstream != null) streamUrl = nstream;
        setEpTitle(ep);
        if (epPill != null) epPill.setText(isLandscape() ? "选集" : epPillText());
        refreshHotLine();
        prepare();
    }

    @Override
    public void onBackPressed() {
        boolean choiceVisible = choiceLayer != null
                && choiceLayer.getVisibility() == View.VISIBLE;
        int action = PlayerNav.backAction(locked, moreOpen, panelOpen, downloadOpen,
                choiceVisible, castRemoteOpen, cleanMode,
                speedPop != null && speedPop.getVisibility() == View.VISIBLE);
        switch (action) {
            case PlayerNav.UNLOCK:
                toggleLock();
                return;
            case PlayerNav.HIDE_MORE:
                hideMore();
                return;
            case PlayerNav.CLOSE_PANEL:
                closePanel();
                return;
            case PlayerNav.HIDE_DOWNLOAD:
                hideDownload();
                return;
            case PlayerNav.HIDE_CHOICE:
                hideChoice();
                return;
            case PlayerNav.HIDE_CAST_REMOTE:
                hideCastRemote();
                return;
            case PlayerNav.EXIT_CLEAN:
                exitCleanMode();
                return;
            case PlayerNav.HIDE_SPEED_POP:
                hideSpeedPop();
                return;
            default:
                // 直接退出：不再因 display rotation 仍是横屏而反复 setRequestedOrientation 卡死
                exitPlayer();
        }
    }

    /** 顶栏返回键：任何方向都直接退出播放页回到详情 */
    private void backOneStep() {
        exitPlayer();
    }

    private void exitPlayer() {
        saveHistory();
        if (player != null && videoId > 0 && streamUrl.isEmpty()) {
            Sync.pushHistory(this, videoId, ep, epCount, player.getCurrentPosition(),
                    Math.max(0, player.getDuration()), true);
        }
        finish();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("ps_ep", ep);
        out.putLong("ps_pos", player != null ? Math.max(0, player.getCurrentPosition()) : startMs);
        out.putFloat("ps_speed", speed);
        out.putFloat("ps_boost", boostSpeed);
        out.putInt("ps_mode", displayMode);
        out.putBoolean("ps_locked", locked);
        out.putBoolean("ps_boostlock", boostLocked);
        out.putLong("ps_sleep", sleepAt);
    }

    @Override
    public void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (AppPrefs.autoPip(this) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !isInPictureInPictureMode() && player != null && player.isPlaying()
                && !locked && !panelOpen && !moreOpen) {
            enterPip();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(foldCheckTask);
        foldPosture.stop();
        saveHistory();
        resumePlayOnResume = player != null && player.isPlaying();
        if (player != null && !isInPictureInPictureMode()) player.pause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        boostSpeed = AppPrefs.longSpeed(this);
        if (AppPrefs.decodeMode(this) != appliedDecodeMode) {
            flashTip("解码模式已更改，重新进入播放页后完全生效", 1800);
        }
        foldPosture.start(this);
        ui.removeCallbacks(foldCheckTask);
        ui.post(foldCheckTask);
        // 从详情页 / 后台回来继续播：onPause 会暂停，回来不恢复就一直是「暂停」状态
        if (resumePlayOnResume && player != null) {
            resumePlayOnResume = false;
            player.play();
        }
        syncCenter();
        refreshLikeState();
        if (AppPrefs.cloudLike(this) && Auth.loggedIn() && cloudLikedEps.isEmpty()) {
            loadCloudLikeState();
        }
    }

    @Override
    protected void onDestroy() {
        saveHistory();
        foldPosture.stop();
        ui.removeCallbacksAndMessages(null);
        if (speedAnim != null) speedAnim.cancel();
        // 只摘监听，不停止投屏：用户可能只是退出播放页，电视那边继续放
        CastSession.setListener(null);
        if (player != null) {
            player.release();
            player = null;
        }
        if (nextLoader != null) {
            nextLoader.release();
            nextLoader = null;
        }
        super.onDestroy();
    }

    // ================================================================ 公共部件

    private GradientDrawable topVeil() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xCC000000, 0x66000000, 0x00000000});
    }

    private GradientDrawable bottomVeil() {
        return new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xF2000000, 0xCC000000, 0x33000000, 0x00000000});
    }

    private FrameLayout iconHit(int res, int sizeDp, Runnable click) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setClickable(true);
        wrap.setOnClickListener(v -> click.run());
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setColorFilter(0xFFFFFFFF);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Ui.dp(this, sizeDp), Ui.dp(this, sizeDp));
        lp.gravity = Gravity.CENTER;
        wrap.addView(iv, lp);
        return wrap;
    }

    private FrameLayout iconHitDark(int res, int sizeDp, Runnable click) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setClickable(true);
        wrap.setOnClickListener(v -> click.run());
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setColorFilter(Ui.darkGlass ? 0xFFFFFFFF : 0xFF23262B);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Ui.dp(this, sizeDp), Ui.dp(this, sizeDp));
        lp.gravity = Gravity.CENTER;
        wrap.addView(iv, lp);
        return wrap;
    }

    private LinearLayout barButton(int res, String label, Runnable click) {
        LinearLayout box = Ui.row(this);
        box.setGravity(Gravity.CENTER);
        box.setClickable(true);
        box.setOnClickListener(v -> click.run());
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setColorFilter(0xFFFFFFFF);
        box.addView(iv, Ui.lp(Ui.dp(this, 20), Ui.dp(this, 20)));
        if (label != null && !label.isEmpty()) {
            box.addView(Ui.text(this, " " + label, 11.5f, 0xFFFFFFFF));
        }
        return box;
    }

    private FrameLayout buildCenter() {
        FrameLayout wrap = new FrameLayout(this);
        // 中心三角只作视觉提示，不消费触摸：单击/双击统一由 root 手势处理
        wrap.setClickable(false);
        centerBtn = new ImageView(this);
        boolean playing = player != null && player.isPlaying();
        centerBtn.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        centerBtn.setColorFilter(0xFFFFFFFF);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Ui.dp(this, 54), Ui.dp(this, 54));
        lp.gravity = Gravity.CENTER;
        wrap.addView(centerBtn, lp);
        // 刚进页面还没起播：先不显示三角，等真正被暂停（或用户点暂停）再出现
        boolean ready = player != null
                && (player.getPlaybackState() == Player.STATE_READY
                || player.getPlaybackState() == Player.STATE_ENDED);
        boolean paused = ready && !player.getPlayWhenReady();
        wrap.setVisibility(paused ? View.VISIBLE : View.GONE);
        return wrap;
    }

    private SeekBar buildSeek() {
        SeekBar sb = new SeekBar(this);
        sb.setMax(1000);
        sb.setSplitTrack(false);
        int th = Math.max(2, Ui.dp(this, 1));
        GradientDrawable track = Ui.round(0x40FFFFFF, Ui.dp(this, 1.5f));
        GradientDrawable played = Ui.round(Ui.C_AMBER, Ui.dp(this, 1.5f));
        android.graphics.drawable.ClipDrawable clip =
                new android.graphics.drawable.ClipDrawable(played, Gravity.LEFT,
                        android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.LayerDrawable layers =
                new android.graphics.drawable.LayerDrawable(
                        new android.graphics.drawable.Drawable[]{track, clip});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        for (int i = 0; i < 2; i++) {
            layers.setLayerHeight(i, th);
            layers.setLayerGravity(i, Gravity.FILL_HORIZONTAL | Gravity.CENTER_VERTICAL);
        }
        sb.setProgressDrawable(layers);
        GradientDrawable thumb = Ui.round(0xFFFFFFFF, Ui.dp(this, 5));
        thumb.setSize(Ui.dp(this, 10), Ui.dp(this, 10));
        sb.setThumb(thumb);
        sb.setThumbOffset(0);
        sb.setPadding(Ui.dp(this, 5), 0, Ui.dp(this, 5), 0);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser || durationMs <= 0) return;
                if (timeNow != null) timeNow.setText(Ui.hhmmss((long) durationMs * progress / 1000));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
                ui.removeCallbacks(hideTask);
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                if (durationMs > 0) player.seekTo((long) durationMs * bar.getProgress() / 1000);
                scheduleHide();
            }
        });
        return sb;
    }

    private void buildStatusTip() {
        statusTip = Ui.text(this, "加载中…", 13f, 0xFFFFFFFF);
        statusTip.setGravity(Gravity.CENTER);
        statusTip.setBackgroundColor(0x66000000);
        statusTip.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        if (videoHost != null) videoHost.addView(statusTip, lp);
        else root.addView(statusTip, lp);
        boostTip = Ui.text(this, "", 13f, 0xFFFFFFFF);
        boostTip.setGravity(Gravity.CENTER);
        boostTip.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
        boostTip.setBackground(Ui.round(0x99000000, Ui.dp(this, 16)));
        boostTip.setVisibility(View.GONE);
        FrameLayout.LayoutParams btp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // 两种朝向都贴在进度条上方一点点：横屏底栏矮，竖屏底栏高
        btp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        btp.bottomMargin = Ui.dp(this, isLandscape() ? 78 : 132) + insetBottom;
        root.addView(boostTip, btp);
        boostTip.bringToFront();
    }

    // ---------------------------------------------------------------- 竖屏

    private void buildPortrait() {
        page = new FrameLayout(this);
        root.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        stage = new FrameLayout(this);
        page.addView(stage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        videoHost = new FrameLayout(this);
        videoHost.setBackgroundColor(0xFF000000);
        stage.addView(videoHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        videoHost.addView(videoView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER));

        centerWrap = buildCenter();
        FrameLayout.LayoutParams cwp = new FrameLayout.LayoutParams(
                Ui.dp(this, 56), Ui.dp(this, 56));
        cwp.gravity = Gravity.CENTER;
        videoHost.addView(centerWrap, cwp);

        // 上下滑切集用的预览层：拖到一半就能看到下一集/上一集的画面
        page.setClipChildren(false);
        stage.setClipChildren(false);
        cardNext = buildSwipeCard(true);
        cardNext.setVisibility(View.INVISIBLE);
        cardPrev = buildSwipeCard(false);
        cardPrev.setVisibility(View.INVISIBLE);
        page.addView(cardNext, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        page.addView(cardPrev, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ① 顶栏
        topBar = Ui.row(this);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackground(topVeil());
        topBar.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46));
        tlp.gravity = Gravity.TOP;
        page.addView(topBar, tlp);

        topBar.addView(iconHit(R.drawable.ic_back, 22, this::backOneStep),
                Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));

        epLabel = Ui.bold(this, "第 " + ep + " 集", 15f, 0xFFFFFFFF);
        epLabel.setSingleLine(true);
        LinearLayout.LayoutParams elp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.weight = 1f;
        elp.leftMargin = Ui.dp(this, 2);
        topBar.addView(epLabel, elp);

        speedTop = Ui.text(this, " " + fmtSpeed(speed), 13f, 0xFFFFFFFF);
        speedTop.setGravity(Gravity.CENTER_VERTICAL);
        speedTop.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_clock, 0, 0, 0);
        speedTop.setCompoundDrawablePadding(Ui.dp(this, 5));
        speedTop.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        speedTop.setOnClickListener(v -> toggleSpeedPop());
        topBar.addView(speedTop, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 40)));

        LinearLayout.LayoutParams mlp = Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40));
        mlp.leftMargin = Ui.dp(this, 2);
        topBar.addView(iconHit(R.drawable.ic_more, 22, this::toggleMore), mlp);

        // ② 右侧竖排（宽屏横屏画面时收进下方信息区，不压画面）
        if (!wideLand) {
            sideCol = Ui.col(this);
            sideCol.setGravity(Gravity.CENTER_HORIZONTAL);
            FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                    Ui.dp(this, sideColWidthDp()), ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.gravity = Gravity.END | Gravity.BOTTOM;
            slp.rightMargin = 0;
            stage.addView(sideCol, slp);

            favIcon = new ImageView(this);
            favText = new TextView(this);
            sideCol.addView(sideAction(favIcon, favText, R.drawable.ic_star, "收藏",
                    this::toggleFavorite));

            commentIcon = new ImageView(this);
            commentText = new TextView(this);
            sideCol.addView(sideAction(commentIcon, commentText, R.drawable.ic_comment_filled,
                    "评论", this::openComments));

            likeIcon = new ImageView(this);
            likeText = new TextView(this);
            sideCol.addView(sideAction(likeIcon, likeText, R.drawable.ic_heart, "点赞",
                    this::toggleLike));

            ImageView shareIcon = new ImageView(this);
            TextView shareText = new TextView(this);
            sideCol.addView(sideAction(shareIcon, shareText, R.drawable.ic_share_arrow, "分享",
                    this::showShareSheet));
        }

        // ③ 底部信息 + 控制
        bottomBar = Ui.col(this);
        bottomBar.setBackground(bottomVeil());
        bottomBar.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 10));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.BOTTOM;
        stage.addView(bottomBar, blp);
        bottomBar.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or2, obt) -> {
            if (bt - t != obt - ot) {
                positionSideCol();
                layoutPortraitVideo();
            }
        });

        if (!wideLand) {
            fullRow = Ui.row(this);
            fullRow.setGravity(Gravity.CENTER);
            fullRow.setVisibility(View.GONE);
            LinearLayout.LayoutParams flp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.bottomMargin = Ui.dp(this, 8);
            FrameLayout.LayoutParams frp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            frp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            // 挂到 stage 上：上下滑切集时跟着整页一起走
            stage.addView(fullRow, frp);
            fullRow.addOnLayoutChangeListener(
                    (v, l, t, r, b, ol, ot, or2, ob) -> alignFullRowToFav());

            TextView fullBtn = Ui.text(this, "⛶  全屏观看", 12f, 0xFFFFFFFF);
            fullBtn.setGravity(Gravity.CENTER);
            fullBtn.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
            fullBtn.setBackground(Ui.round(0x66000000, Ui.dp(this, 14)));
            fullBtn.setOnClickListener(v -> setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE));
            fullRow.addView(fullBtn);
        }

        LinearLayout titleRow = Ui.row(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setClickable(true);
        titleRow.setOnClickListener(v -> openDramaDetail());
        // 固定行高：标题文字晚到时底栏高度不会变，整条底栏就不会往上跳
        bottomBar.addView(titleRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 24)));

        titleLine = Ui.bold(this, dramaTitle == null || dramaTitle.isEmpty()
                ? "未命名" : dramaTitle, 17f, 0xFFFFFFFF);
        titleLine.setSingleLine(true);
        titleLine.setEllipsize(TextUtils.TruncateAt.END);
        titleLine.setMaxWidth(Math.max(Ui.dp(this, 120),
                getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 108)));
        LinearLayout.LayoutParams ttlp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        titleRow.addView(titleLine, ttlp);
        TextView titleArrow = Ui.text(this, "›", 17f, 0xB3FFFFFF);
        LinearLayout.LayoutParams apl = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        apl.leftMargin = Ui.dp(this, 5);
        titleRow.addView(titleArrow, apl);


        LinearLayout hotRow = Ui.row(this);
        hotRow.setGravity(Gravity.CENTER_VERTICAL);
        // 同样固定高度：简介/热评是异步回来的，空行也要占位，否则底栏会「长高」上移
        LinearLayout.LayoutParams hrp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 18));
        hrp.topMargin = Ui.dp(this, 6);
        bottomBar.addView(hotRow, hrp);

        hotLine = Ui.text(this, "", 12.5f, 0xE6FFFFFF);
        hotLine.setSingleLine(true);
        hotLine.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams hlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hotRow.addView(hotLine, hlp);

        // 宽屏横屏画面：点赞 / 评论 / 收藏 / 分享 横排收进信息区（原本是右侧竖排，会压住画面）
        if (wideLand) {
            LinearLayout tools = Ui.row(this);
            tools.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams trp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.dp(this, 34));
            trp.topMargin = Ui.dp(this, 6);
            bottomBar.addView(tools, trp);

            likeIcon = new ImageView(this);
            likeText = new TextView(this);
            tools.addView(landTool(likeIcon, likeText, R.drawable.ic_heart, "点赞",
                    this::toggleLike), landLp(0));

            commentIcon = new ImageView(this);
            commentText = new TextView(this);
            tools.addView(landTool(commentIcon, commentText, R.drawable.ic_comment_filled,
                    "评论", this::openComments), landLp(22));

            favIcon = new ImageView(this);
            favText = new TextView(this);
            tools.addView(landTool(favIcon, favText, R.drawable.ic_star, "收藏",
                    this::toggleFavorite), landLp(22));

            ImageView shareIcon = new ImageView(this);
            TextView shareText = new TextView(this);
            tools.addView(landTool(shareIcon, shareText, R.drawable.ic_share_arrow, "分享",
                    this::showShareSheet), landLp(22));

            View toolsFill = new View(this);
            LinearLayout.LayoutParams tflp = Ui.lp(0, 1);
            tflp.weight = 1f;
            tools.addView(toolsFill, tflp);

            TextView fullBtn = Ui.text(this, "⛶ 全屏", 11.5f, 0xFFFFFFFF);
            fullBtn.setGravity(Gravity.CENTER);
            fullBtn.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
            fullBtn.setBackground(Ui.round(0x33FFFFFF, Ui.dp(this, 14)));
            fullBtn.setOnClickListener(v -> setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE));
            tools.addView(fullBtn);
        }

        seek = buildSeek();
        LinearLayout.LayoutParams skp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 20));
        skp.topMargin = Ui.dp(this, 6);
        bottomBar.addView(seek, skp);

        LinearLayout barRow = Ui.row(this);
        barRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 42));
        brp.topMargin = Ui.dp(this, 6);
        bottomBar.addView(barRow, brp);

        LinearLayout pillBox = Ui.row(this);
        pillBox.setGravity(Gravity.CENTER_VERTICAL);
        pillBox.setBackground(Ui.round(0xE62A2A2A, Ui.dp(this, 10)));
        pillBox.setClickable(true);
        pillBox.setOnClickListener(v -> openEpisodes());
        LinearLayout.LayoutParams plp = Ui.lp(0, Ui.dp(this, 42));
        plp.weight = 1f;
        plp.rightMargin = Ui.dp(this, 10);
        barRow.addView(pillBox, plp);

        epPill = Ui.text(this, epPillText(), 12.5f, 0xFFFFFFFF);
        epPill.setSingleLine(true);
        epPill.setEllipsize(TextUtils.TruncateAt.END);
        epPill.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        epPill.setPadding(Ui.dp(this, 14), 0, 0, 0);
        LinearLayout.LayoutParams epp = Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT);
        epp.weight = 1f;
        pillBox.addView(epPill, epp);
        ImageView caret = new ImageView(this);
        caret.setImageResource(R.drawable.ic_chevron_up);
        caret.setColorFilter(0xE6FFFFFF);
        pillBox.addView(caret, Ui.lp(Ui.dp(this, 34), Ui.dp(this, 18)));

        barRow.addView(barButton(R.drawable.ic_clean, "", this::toggleClean),
                Ui.lp(Ui.dp(this, 42), Ui.dp(this, 42)));

        timeNow = Ui.text(this, "00:00", 10f, 0x99FFFFFF);
        timeTotal = Ui.text(this, "00:00", 10f, 0x99FFFFFF);
        timeNow.setVisibility(View.GONE);
        timeTotal.setVisibility(View.GONE);
        barRow.addView(timeNow);
        barRow.addView(timeTotal);

        // 建完就先按当前数据填一遍简介行：文字到位不该改变底栏高度
        refreshHotLine();
    }

    private LinearLayout sideAction(ImageView icon, TextView label, int res, String text,
                                    Runnable click) {
        LinearLayout box = Ui.col(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setClickable(true);
        box.setOnClickListener(v -> click.run());
        if (icon != null) {
            icon.setImageResource(res);
            icon.setColorFilter(0xFFFFFFFF);
            box.addView(icon, Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));
        }
        label.setText(text);
        label.setTextSize(12f);
        label.setTextColor(0xFFFFFFFF);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 4);
        box.addView(label, lp);
        LinearLayout.LayoutParams boxLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        boxLp.topMargin = Ui.dp(this, 14);
        box.setLayoutParams(boxLp);
        return box;
    }

    /** 外屏/手机非宽屏把右侧栏收窄到 64dp，按钮中心与图标右缘整体右移（右缘留约 12dp 安全区） */
    private int sideColWidthDp() {
        return Ui.isWide(this) ? 78 : 64;
    }

    private void positionSideCol() {
        if (sideCol == null || bottomBar == null) return;
        if (!(sideCol.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) sideCol.getLayoutParams();
        // 参考红果：分享图标底边就压在进度条上沿
        int target = Ui.dp(this, 88) + insetBottom;
        int w = Ui.dp(this, sideColWidthDp());
        if (lp.bottomMargin != target || lp.width != w || lp.rightMargin != 0) {
            lp.bottomMargin = target;
            lp.width = w;
            lp.rightMargin = 0;
            sideCol.setLayoutParams(lp);
        }
        // 「全屏观看」按评论按钮（气泡图标）中心对齐，并且永远跟着 stage 一起滑
        if (fullRow != null) {
            if (!favAlignHooked) {
                favAlignHooked = true;
                sideCol.addOnLayoutChangeListener(
                        (v, l, t, r, b, ol, ot, or2, ob) -> alignFullRowToFav());
            }
            root.post(this::alignFullRowToFav);
        }
    }

    /**
     * 「全屏观看」胶囊中心 Y 精确对齐右侧「评论」按钮（气泡图标 commentIcon）的中心 Y，
     * 而不是其下方的数字/文字：
     * 用纯布局坐标（逐级累加 getTop）算出在 stage 内的目标中心，幂等写 bottomMargin，
     * translationY 恒为 0 —— 不再受窗口位移/父容器 translation 干扰，也不会循环回调。
     */
    private void alignFullRowToFav() {
        if (fullRow == null || sideCol == null || stage == null) return;
        if (isFoldLaptop() || fullRow.getVisibility() == View.GONE) return;
        View anchor = commentIcon != null && commentIcon.getHeight() > 0 ? commentIcon : commentText;
        if (anchor == null || anchor.getHeight() <= 0 || fullRow.getHeight() <= 0) return;
        int anchorTop = topInStage(anchor);
        if (anchorTop < 0) return;
        int targetCenterY = anchorTop + anchor.getHeight() / 2;
        int bottomLimit = stage.getHeight() - stage.getPaddingBottom();
        int margin = VideoLayout.bottomMarginForCenter(bottomLimit, fullRow.getHeight(), targetCenterY);
        fullRow.setTranslationY(0f);
        if (fullRow.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) fullRow.getLayoutParams();
            int grav = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            if (lp.bottomMargin != margin || lp.gravity != grav) {
                lp.gravity = grav;
                lp.bottomMargin = margin;
                fullRow.setLayoutParams(lp);
            }
        }
        favAligned = true;
        // 只把占位用的 INVISIBLE 切回 VISIBLE；GONE（半折/竖屏视频隐藏）不擅自打开
        if (fullRow.getVisibility() == View.INVISIBLE) fullRow.setVisibility(View.VISIBLE);
    }

    private int topInStage(View v) {
        if (v == null || stage == null) return -1;
        int y = 0;
        View cur = v;
        while (cur != null && cur != stage) {
            y += cur.getTop();
            android.view.ViewParent p = cur.getParent();
            if (!(p instanceof View)) return -1;
            cur = (View) p;
        }
        return cur == stage ? y : -1;
    }

    // ---------------------------------------------------------------- 横屏

    private void buildLandscape() {
        root.setClipChildren(false);
        stage = new FrameLayout(this);
        root.addView(stage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        stage.setClipChildren(false);

        cardNext = buildSwipeCard(true);
        cardNext.setVisibility(View.INVISIBLE);
        cardPrev = buildSwipeCard(false);
        cardPrev.setVisibility(View.INVISIBLE);
        root.addView(cardNext, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(cardPrev, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        videoHost = new FrameLayout(this);
        videoHost.setBackgroundColor(0xFF000000);
        stage.addView(videoHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        videoHost.addView(videoView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 中央播放键：白色实心三角，无底
        centerWrap = buildCenter();
        FrameLayout.LayoutParams cwp = new FrameLayout.LayoutParams(
                Ui.dp(this, 76), Ui.dp(this, 76));
        cwp.gravity = Gravity.CENTER;
        videoHost.addView(centerWrap, cwp);

        // 顶栏：‹ 剧名 第 N 集 … 分享 ⋮
        topBar = Ui.row(this);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        topBar.setBackground(topVeil());
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48));
        tlp.gravity = Gravity.TOP;
        root.addView(topBar, tlp);

        topBar.addView(iconHit(R.drawable.ic_back, 22, this::backOneStep),
                Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));

        epLabel = Ui.bold(this, landscapeTitle(), 14f, 0xFFFFFFFF);
        epLabel.setSingleLine(true);
        epLabel.setEllipsize(TextUtils.TruncateAt.END);
        epLabel.setClickable(true);
        epLabel.setOnClickListener(v -> openDramaDetail());
        // 顶栏空白处也算「标题区」，点哪都能弹详情
        topBar.setClickable(true);
        topBar.setOnClickListener(v -> openDramaDetail());
        LinearLayout.LayoutParams elp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.weight = 1f;
        elp.leftMargin = Ui.dp(this, 4);
        topBar.addView(epLabel, elp);

        topBar.addView(iconHit(R.drawable.ic_share_arrow, 20, this::systemShare),
                Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));
        LinearLayout.LayoutParams mlp = Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40));
        mlp.leftMargin = Ui.dp(this, 2);
        topBar.addView(iconHit(R.drawable.ic_more, 22, this::toggleMore), mlp);

        // 底部：操作行 + 细进度条
        bottomBar = Ui.col(this);
        bottomBar.setBackground(bottomVeil());
        bottomBar.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.BOTTOM;
        stage.addView(bottomBar, blp);

        LinearLayout tools = Ui.row(this);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams trp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 34));
        bottomBar.addView(tools, trp);

        likeIcon = new ImageView(this);
        likeText = new TextView(this);
        tools.addView(landTool(likeIcon, likeText, R.drawable.ic_heart, "点赞",
                this::toggleLike), landLp(0));
        commentIcon = new ImageView(this);
        commentText = new TextView(this);
        tools.addView(landTool(commentIcon, commentText, R.drawable.ic_comment_filled, "评论",
                this::openComments), landLp(18));
        favIcon = new ImageView(this);
        favText = new TextView(this);
        tools.addView(landTool(favIcon, favText, R.drawable.ic_star, "收藏",
                this::toggleFavorite), landLp(18));

        View fillView = new View(this);
        LinearLayout.LayoutParams fillLp = Ui.lp(0, 1);
        fillLp.weight = 1f;
        tools.addView(fillView, fillLp);

        speedTop = Ui.text(this, fmtSpeed(speed), 12.5f, 0xFFFFFFFF);
        speedTop.setGravity(Gravity.CENTER);
        speedTop.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        speedTop.setOnClickListener(v -> toggleSpeedPop());
        tools.addView(speedTop, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 32)));

        epPill = Ui.text(this, "选集", 12.5f, 0xFFFFFFFF);
        epPill.setGravity(Gravity.CENTER);
        epPill.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 2), 0);
        epPill.setOnClickListener(v -> openEpisodes());
        LinearLayout.LayoutParams elp2 = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.dp(this, 32));
        elp2.leftMargin = Ui.dp(this, 10);
        tools.addView(epPill, elp2);

        seek = buildSeek();
        LinearLayout.LayoutParams skp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 18));
        bottomBar.addView(seek, skp);

        timeNow = Ui.text(this, "00:00", 1f, 0x00000000);
        timeTotal = Ui.text(this, "00:00", 1f, 0x00000000);
        bottomBar.addView(timeNow);
        bottomBar.addView(timeTotal);

        // 右侧中间的锁定按钮
        lockBtn = new FrameLayout(this);
        lockBtn.setClickable(true);
        lockBtn.setOnClickListener(v -> toggleLock());
        lockIcon = new ImageView(this);
        lockIcon.setImageResource(R.drawable.ic_lock_open);
        lockIcon.setColorFilter(0xCCFFFFFF);
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(
                Ui.dp(this, 24), Ui.dp(this, 24));
        llp.gravity = Gravity.CENTER;
        lockBtn.addView(lockIcon, llp);
        FrameLayout.LayoutParams klp = new FrameLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44));
        klp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        klp.rightMargin = Ui.dp(this, 8) + insetRight;
        root.addView(lockBtn, klp);
    }

    /** 锁定态点屏幕：只把锁按钮亮出来，几秒后自动收回 */
    private void showLockOnly() {
        if (lockBtn == null) return;
        lockBtn.setVisibility(View.VISIBLE);
        lockBtn.animate().alpha(0.9f).setDuration(120).start();
        ui.removeCallbacks(hideTask);
        ui.postDelayed(hideTask, 2600L);
    }

    /** 锁定：只留锁按钮，其它 UI 全隐，滑动手势与进度拖动全部失效 */
    private void toggleLock() {
        locked = !locked;
        if (lockIcon != null) {
            lockIcon.setImageResource(locked ? R.drawable.ic_lock : R.drawable.ic_lock_open);
        }
        if (locked) {
            controlsVisible = false;
            ui.removeCallbacks(hideTask);
            hideSpeedPop();
            setControlsAlpha(0f, 180);
            showLockOnly();
            lockGuardUntil = SystemClock.uptimeMillis() + 400L;
        } else {
            controlsVisible = true;
            ui.removeCallbacks(hideTask);
            setControlsAlpha(1f, 160);
            scheduleHide();
            lockGuardUntil = SystemClock.uptimeMillis() + 400L;
        }
        vibrate();
    }


    private String landscapeTitle() {
        if (dramaTitle == null || dramaTitle.isEmpty()) return "第 " + ep + " 集";
        return dramaTitle + "  第 " + ep + " 集";
    }

    private LinearLayout landTool(ImageView icon, TextView label, int res, String text,
                                  Runnable click) {
        LinearLayout box = Ui.row(this);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setClickable(true);
        box.setOnClickListener(v -> click.run());
        icon.setImageResource(res);
        icon.setColorFilter(0xFFFFFFFF);
        box.addView(icon, Ui.lp(Ui.dp(this, 20), Ui.dp(this, 20)));
        label.setText(text);
        label.setTextSize(11.5f);
        label.setTextColor(0xFFFFFFFF);
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(this, 5);
        box.addView(label, lp);
        return box;
    }

    private LinearLayout.LayoutParams landLp(int leftDp) {
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.dp(this, 32));
        lp.leftMargin = Ui.dp(this, leftDp);
        return lp;
    }

    // ================================================================ 倍速

    private String fmtSpeed(float v) {
        if (Math.abs(v - 1f) < 0.01f) return "1.0x";
        if (Math.abs(v - Math.round(v)) < 0.01f) return ((int) Math.round(v)) + "x";
        return v + "x";
    }

    private void applySpeed(float v) {
        speed = v;
        if (player != null && !boosting) player.setPlaybackSpeed(v);
        if (speedTop != null) speedTop.setText(isLandscape() ? fmtSpeed(v) : " " + fmtSpeed(v));
    }

    private void buildSpeedPop() {
        speedPop = Ui.col(this);
        speedPop.setBackground(Ui.round(0xE61C1C1E, Ui.dp(this, 10)));
        speedPop.setPadding(Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));
        speedPop.setVisibility(View.GONE);
        for (final float v : SPEEDS) {
            TextView row = Ui.text(this, fmtSpeed(v), 13f, 0xFFFFFFFF);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
            row.setOnClickListener(t -> {
                hideSpeedPop();
                applySpeed(v);
                refreshSpeedPop();
            });
            speedPop.addView(row, Ui.lp(Ui.dp(this, 84), Ui.dp(this, 40)));
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Ui.dp(this, 92), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.topMargin = Ui.dp(this, 96);
        lp.rightMargin = Ui.dp(this, 10);
        root.addView(speedPop, lp);
        speedPop.bringToFront();
    }

    /** 打开前/切换后按当前倍速重刷高亮 */
    private void refreshSpeedPop() {
        if (speedPop == null) return;
        for (int i = 0; i < speedPop.getChildCount() && i < SPEEDS.length; i++) {
            View v = speedPop.getChildAt(i);
            if (!(v instanceof TextView)) continue;
            boolean on = Math.abs(SPEEDS[i] - speed) < 0.01f;
            ((TextView) v).setTextColor(on ? Ui.C_AMBER : 0xFFFFFFFF);
        }
        if (speedTop != null) {
            speedTop.setText(isLandscape() ? fmtSpeed(speed) : " " + fmtSpeed(speed));
        }
    }

    private void toggleSpeedPop() {
        if (speedPop == null) return;
        boolean show = speedPop.getVisibility() != View.VISIBLE;
        if (show) {
            refreshSpeedPop();
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) speedPop.getLayoutParams();
            // 贴在顶栏下方，不再压住倍速按钮
            lp.topMargin = insetTop + Ui.dp(this, 48);
            speedPop.setLayoutParams(lp);
            speedPop.setVisibility(View.VISIBLE);
            speedPop.bringToFront();
        } else {
            speedPop.setVisibility(View.GONE);
        }
    }

    private void hideSpeedPop() {
        if (speedPop != null) speedPop.setVisibility(View.GONE);
    }

    // ================================================================ 长按倍速加速

    private int lockThresholdPx(MotionEvent e) {
        return Ui.dp(this, LOCK_DP);
    }

    private final Runnable longPressTask = new Runnable() {
        @Override
        public void run() {
            if (fingerMoved || player == null) return;
            startBoost();
        }
    };

    /** 已经锁定了倍速时再长按：只提示「已锁定」，不再重新起播加速 */
    private final Runnable lockedHintTask = new Runnable() {
        @Override
        public void run() {
            if (fingerMoved || player == null || !boostLocked) return;
            haptic(HapticFeedbackConstants.LONG_PRESS);
            flashTip("已锁定 " + fmtSpeed(boostSpeed) + " · 下滑恢复原速", 1800);
        }
    };

    private void startBoost() {
        if (player == null) return;
        boosting = true;
        player.setPlaybackSpeed(boostSpeed);
        showSpeedTop(boostSpeed);
        vibrate();
        flashTip(fmtSpeed(boostSpeed) + " 播放中 · 上滑锁定", 10_000L);
    }

    private void stopBoost() {
        boosting = false;
        if (player != null) player.setPlaybackSpeed(speed);
        showSpeedTop(speed);
        hideTipNow();
    }

    private void lockBoost() {
        boostLocked = true;
        unlockHinted = false;
        if (player != null) player.setPlaybackSpeed(boostSpeed);
        showSpeedTop(boostSpeed);
        haptic(HapticFeedbackConstants.LONG_PRESS);
        flashTip("已锁定 " + fmtSpeed(boostSpeed) + " · 下滑恢复", 1200);
    }

    private void unlockBoost() {
        boostLocked = false;
        boosting = false;
        swipeBlocked = true;   // 恢复倍速的这一下不要顺带滑到上一集
        unlockHinted = false;
        if (player != null) player.setPlaybackSpeed(speed);
        showSpeedTop(speed);
        haptic(HapticFeedbackConstants.LONG_PRESS);   // 解锁给一次明显的反馈
        flashTip("已恢复 " + fmtSpeed(speed) + " 倍速", 1200);
    }

    /** 右上角倍速角标实时跟随实际播放速度（锁定 / 长按加速也同步） */
    private void showSpeedTop(float v) {
        if (speedTop != null) {
            speedTop.setText(isLandscape() ? fmtSpeed(v) : " " + fmtSpeed(v));
        }
    }

    private void jumpBy(long deltaMs, String tip) {
        if (player == null) return;
        long dur = Math.max(durationMs, player.getDuration());
        long target = Math.max(0, Math.min(dur > 0 ? dur : Long.MAX_VALUE,
                player.getCurrentPosition() + deltaMs));
        player.seekTo(target);
        flashTip(tip + "  " + Ui.hhmmss(target), 1100);
    }

    /**
     * 触感反馈：performHapticFeedback 依赖系统「触摸振动」开关，很多 ROM 关掉后完全无感。
     * 这里两条都走：先给 View 的 haptic（有就用），再直接驱动振动器保证一定有反馈。
     */
    private void haptic(int kind) {
        try {
            if (root != null) root.performHapticFeedback(kind);
        } catch (Throwable ignored) {
        }
        boolean strong = kind == HapticFeedbackConstants.LONG_PRESS;
        try {
            Vibrator v = null;
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = (VibratorManager)
                        getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                if (vm != null) v = vm.getDefaultVibrator();
            }
            if (v == null) {
                v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (v == null || !v.hasVibrator()) return;
            long ms = strong ? 32L : 12L;
            int amp = strong ? 220 : 120;
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(ms, amp));
            } else {
                v.vibrate(ms);
            }
        } catch (Throwable ignored) {
        }
    }

    private void vibrate() {
        haptic(HapticFeedbackConstants.CLOCK_TICK);
    }

    // ================================================================ 显隐 / 清屏

    private final Runnable hideTask = new Runnable() {
        @Override
        public void run() {
            if (panelOpen || moreOpen || downloadOpen) return;
            if (locked) {
                // 锁定态：几秒后把锁按钮也收掉，点画面再出来
                if (lockBtn != null) {
                    lockBtn.animate().alpha(0f).setDuration(200)
                            .withEndAction(() -> {
                                if (lockBtn != null) lockBtn.setVisibility(View.INVISIBLE);
                            }).start();
                }
                return;
            }
            if (!controlsVisible) return;
            controlsVisible = false;
            setControlsAlpha(0f, 200);
        }
    };

    private void scheduleHide() {
        ui.removeCallbacks(hideTask);
        if (isLandscape()) ui.postDelayed(hideTask, 4000);
    }

    /** 横屏：状态栏（网络/时间/电量）只在播放器控件可见时出现 */
    private void setLandscapeStatusBar(boolean visible) {
        if (!isLandscape()) return;
        WindowInsetsControllerCompat ctl =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        ctl.setSystemBarsBehavior(
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        if (visible) {
            ctl.show(WindowInsetsCompat.Type.statusBars());
        } else {
            ctl.hide(WindowInsetsCompat.Type.statusBars());
        }
    }

    private void setControlsAlpha(float alpha, int ms) {
        setLandscapeStatusBar(alpha > 0f);
        if (centerWrap != null && player != null) {
            boolean show = alpha > 0f && !player.isPlaying();
            centerWrap.setVisibility(show ? View.VISIBLE : View.GONE);
        }
        if (locked && centerWrap != null) centerWrap.setVisibility(View.GONE);
        if (lockBtn != null) {
            final float lockTarget = alpha > 0f ? (locked ? 0.9f : 1f) : 0f;
            if (lockTarget > 0f) lockBtn.setVisibility(View.VISIBLE);
            lockBtn.animate().alpha(lockTarget).setDuration(ms)
                    .withEndAction(() -> {
                        if (lockBtn != null && lockTarget <= 0f) {
                            lockBtn.setVisibility(View.INVISIBLE);
                        }
                    }).start();
        }
        List<View> targets = new ArrayList<>();
        if (topBar != null) targets.add(topBar);
        if (bottomBar != null) targets.add(bottomBar);
        if (sideCol != null) targets.add(sideCol);
        for (View v : targets) {
            v.animate().alpha(alpha).setDuration(ms).withEndAction(() -> {
                // 隐藏必须 INVISIBLE：透明的 View 仍然吃点击，单击就再也唤不回控件
                // 半折模式下底部栏与右侧栏收进下半屏面板，不随控件唤出而复活遮挡面板
                boolean keepHidden = isFoldLaptop() && v != topBar;
                v.setVisibility(alpha > 0f && !keepHidden ? View.VISIBLE : View.INVISIBLE);
            }).start();
        }
    }

    private void toggleControls() {
        controlsVisible = !controlsVisible;
        setControlsAlpha(controlsVisible ? 1f : 0f, 180);
        if (controlsVisible) scheduleHide();
    }

    private void enterCleanMode() {
        cleanMode = true;
        flashTip("清屏模式 · 点画面恢复", 1600);
        ui.removeCallbacks(hideTask);
        setControlsAlpha(0f, 200);
    }

    private void exitCleanMode() {
        cleanMode = false;
        controlsVisible = true;
        setControlsAlpha(1f, 200);
        scheduleHide();
    }

    private void toggleClean() {
        if (cleanMode) exitCleanMode();
        else enterCleanMode();
    }

    private void openDetail() {
        if (videoId <= 0) {
            openComments();
            return;
        }
        saveHistory();
        DetailActivity.open(this, videoId, ep);
    }

    // ================================================================ 收藏 / 点赞 / 热评

    private void syncFavorite(boolean animate) {
        boolean on = favorite;
        if (favIcon != null) {
            favIcon.setImageResource(R.drawable.ic_star);
            favIcon.setColorFilter(on ? Ui.C_AMBER : 0xFFFFFFFF);
        }
        if (favText != null) favText.setText(on ? "已收藏" : "收藏");
    }

    private void syncLike() {
        if (likeIcon != null) {
            likeIcon.setImageResource(R.drawable.ic_heart);
            likeIcon.setColorFilter(liked ? 0xFFFF4D6A : 0xFFFFFFFF);
        }
        if (likeText != null) likeText.setText(liked ? "已赞" : "点赞");
    }

    private void toggleFavorite() {
        if (videoId <= 0) {
            flashTip("正文视频不能收藏", 1200);
            return;
        }
        Models.Video v = new Models.Video();
        v.id = videoId;
        v.title = dramaTitle == null ? "" : dramaTitle;
        v.cover = cover == null ? "" : cover;
        v.epCount = epCount;
        v.finished = dramaFinished;
        favorite = Store.get(this).toggleFavorite(v);
        Taste.noteVideo(this, videoId, v.tags, favorite ? 1.2f : -0.5f);
        Sync.pushOneFav(this, videoId, favorite);
        syncFavorite(true);
        flashTip(favorite ? "已加入收藏" : "已取消收藏", 1200);
    }

    private void toggleLike() {
        if (videoId <= 0) {
            flashTip("正文视频不能点赞", 1200);
            return;
        }
        final int curEp = Math.max(1, ep);
        final boolean target = !liked;
        Store.get(this).setVideoLiked(videoId, curEp, target);
        if (target) cloudLikedEps.add(curEp);
        else cloudLikedEps.remove(curEp);
        liked = target;
        syncLike();
        vibrate();
        boolean cloudOn = AppPrefs.cloudLike(this) && Auth.loggedIn();
        flashTip(target ? (cloudOn ? "已点赞并同步到账号" : "已点赞（本地）")
                        : (cloudOn ? "已取消点赞" : "已取消点赞（本地）"), 1200);
        Sync.pushOneLike(this, videoId, curEp, target);
    }

    private void refreshLikeState() {
        if (videoId > 0) {
            int e = Math.max(1, ep);
            liked = Store.get(this).isVideoLiked(videoId, e)
                    || (AppPrefs.cloudLike(this) && cloudLikedEps.contains(e));
        }
        syncLike();
    }

    private void loadCloudLikeState() {
        cloudLikedEps.clear();
        if (videoId <= 0 || !AppPrefs.cloudLike(this) || !Auth.loggedIn()) return;
        final long vid = videoId;
        Api.me(new Api.Cb<org.json.JSONObject>() {
            @Override
            public void ok(org.json.JSONObject data) {
                if (videoId != vid || !AppPrefs.cloudLike(PlayerActivity.this) || !Auth.loggedIn()) return;
                Models.Me me = Models.me(data);
                cloudLikedEps.clear();
                java.util.Set<Integer> eps = me.likeEpisodeMap.get(vid);
                if (eps != null) cloudLikedEps.addAll(eps);
                refreshLikeState();
            }

            @Override
            public void err(String msg) {
            }
        });
    }

    private void loadHeatComment() {
        if (videoId <= 0 || !streamUrl.isEmpty()) {
            refreshHotLine();
            return;
        }
        Api.comments(videoId, ep, 1, new Api.Cb<List<Models.Comment>>() {
            @Override
            public void ok(List<Models.Comment> list) {
                commentTotal = list == null ? 0 : list.size();
                if (commentText != null) {
                    commentText.setText(commentTotal > 0 ? Ui.shortNum(commentTotal) : "评论");
                }
                String best = "";
                int bestLike = -1;
                if (list != null) {
                    for (Models.Comment c : list) {
                        if (c.content == null) continue;
                        String t = c.content.trim();
                        if (t.isEmpty() || Models.isBotNickname(c.nickname)) continue;
                        if (c.likeCount > bestLike) {
                            bestLike = c.likeCount;
                            best = t;
                        }
                    }
                }
                hotCommentText = best;
                refreshHotLine();
            }

            @Override
            public void err(String msg) {
                refreshHotLine();
            }
        });
    }

    private void refreshHotLine() {
        if (hotLine == null) return;
        boolean useHot = rotHot && hotCommentText != null && !hotCommentText.isEmpty();
        if (!useHot && (synopsisText == null || synopsisText.isEmpty())
                && hotCommentText != null && !hotCommentText.isEmpty()) {
            useHot = true;
        }
        String head;
        String body;
        if (useHot) {
            head = "热评：";
            body = hotCommentText;
        } else {
            head = "第 " + ep + " 集 | ";
            body = synopsisText == null ? "" : synopsisText;
        }
        body = body.replace('\n', ' ').trim();
        String cut = body.length() > 10 ? body.substring(0, 10) + "…" : body;
        String text = cut.isEmpty() ? "暂无简介" : head + cut;
        hotLine.setText(text + "  展开");
        hotLine.setTextColor(0xE6FFFFFF);
        hotLine.setOnClickListener(v -> openComments());
    }

    private final Runnable rotTask = new Runnable() {
        @Override
        public void run() {
            rotHot = !rotHot;
            refreshHotLine();
            ui.postDelayed(this, 60_000L);
        }
    };

    // ================================================================ 分享

    private void systemShare() {
        String url = videoId > 0
                ? Api.videoUrl(videoId)
                : (streamUrl.isEmpty() ? "" : streamUrl);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT,
                (dramaTitle == null || dramaTitle.isEmpty() ? "黄果短剧" : dramaTitle)
                        + (url.isEmpty() ? "" : "\n" + url));
        startActivity(Intent.createChooser(send, "分享到"));
    }

    private void shareTo(String pkg, String label) {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.setPackage(pkg);
            send.putExtra(Intent.EXTRA_TEXT, Api.videoUrl(videoId));
            startActivity(send);
        } catch (Throwable t) {
            flashTip("没有安装 " + label, 1200);
        }
    }

    private void copyLink() {
        String url = videoId > 0 ? Api.videoUrl(videoId) : streamUrl;
        if (url == null || url.isEmpty()) {
            flashTip("没有可复制的链接", 1000);
            return;
        }
        Ui.copy(this, url, "链接已复制");
    }

    // ================================================================ 分享弹窗

    /** 右侧分享按钮：只弹分享这一块，不再打开整个「更多」 */
    private void buildShareSheet() {
        shareLayer = new FrameLayout(this);
        shareLayer.setBackgroundColor(0x99000000);
        shareLayer.setVisibility(View.GONE);
        shareLayer.setOnClickListener(v -> hideShareSheet());
        root.addView(shareLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout box = Ui.col(this);
        box.setBackground(Ui.round(Ui.darkGlass ? 0xFF1B1B1D : 0xFFFFFFFF, Ui.dp(this, 18)));
        box.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16),
                Ui.dp(this, 20) + insetBottom);
        box.setClickable(true);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                sheetWidthPx(), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        shareLayer.addView(box, lp);

        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 40));
        box.addView(head, hp);
        TextView title = Ui.bold(this, "分享", 15f,
                Ui.darkGlass ? 0xFFFFFFFF : 0xFF23262B);
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1f;
        head.addView(title, tp);
        head.addView(iconHitDark(R.drawable.ic_close, 18, this::hideShareSheet),
                Ui.lp(Ui.dp(this, 34), Ui.dp(this, 34)));

        LinearLayout row = Ui.row(this);
        LinearLayout.LayoutParams rp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = Ui.dp(this, 6);
        box.addView(row, rp);
        row.addView(shareEntry("微", "微信", 0xFF3EB575, () -> {
            hideShareSheet();
            shareTo("com.tencent.mm", "微信");
        }), shareLp(0));
        row.addView(shareEntry("Q", "QQ", 0xFF2D8CF0, () -> {
            hideShareSheet();
            shareTo("com.tencent.mobileqq", "QQ");
        }), shareLp(10));
        row.addView(shareEntry("链", "复制链接", 0xFF8C9099, () -> {
            hideShareSheet();
            copyLink();
        }), shareLp(10));
        row.addView(shareEntry("更", "更多", 0xFF8C9099, () -> {
            hideShareSheet();
            systemShare();
        }), shareLp(10));
    }

    private void showShareSheet() {
        if (shareLayer == null) buildShareSheet();
        ui.removeCallbacks(hideTask);
        View card = shareLayer.getChildAt(0);
        if (card != null) {
            card.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16),
                    Ui.dp(this, 20) + insetBottom);
        }
        if (card != null) {
            card.setTranslationY(Ui.dp(this, 240));
            card.animate().translationY(0f).setDuration(200).start();
        }
        shareLayer.setVisibility(View.VISIBLE);
        shareLayer.setAlpha(0f);
        shareLayer.animate().alpha(1f).setDuration(160).start();
    }

    private void hideShareSheet() {
        if (shareLayer == null || shareLayer.getVisibility() != View.VISIBLE) return;
        View card = shareLayer.getChildAt(0);
        if (card != null) {
            card.animate().translationY(Ui.dp(this, 260)).setDuration(170)
                    .withEndAction(() -> shareLayer.setVisibility(View.GONE)).start();
        } else {
            shareLayer.setVisibility(View.GONE);
        }
        shareLayer.animate().alpha(0f).setDuration(140).start();
    }

    // ================================================================ 更多面板

    private void buildMoreSheet() {
        moreLayer = new FrameLayout(this);
        moreLayer.setBackgroundColor(0x99000000);
        moreLayer.setVisibility(View.GONE);
        moreLayer.setOnClickListener(v -> hideMore());
        root.addView(moreLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout holder = new FrameLayout(this);
        holder.setBackground(Ui.round(Ui.darkGlass ? 0xFF1B1B1D : 0xFFFFFFFF, Ui.dp(this, 18)));
        holder.setClickable(true);
        int h = (int) (getResources().getDisplayMetrics().heightPixels * 0.62f);
        if (Ui.isWide(this)) h = Math.min(h, Ui.dp(this, 560));
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                sheetWidthPx(), h, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        moreLayer.addView(holder, hlp);

        LinearLayout box = Ui.col(this);
        box.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 14));
        holder.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(head, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 40)));
        TextView title = Ui.bold(this, "更多", 15f,
                Ui.darkGlass ? 0xFFFFFFFF : 0xFF23262B);
        LinearLayout.LayoutParams tlp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.weight = 1f;
        head.addView(title, tlp);
        head.addView(iconHitDark(R.drawable.ic_close, 18, this::hideMore),
                Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams slp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0);
        slp.weight = 1f;
        box.addView(scroll, slp);

        LinearLayout inner = Ui.col(this);
        scroll.addView(inner, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        buildMoreContent(inner);
    }

    /** 每次打开都重建，选项变化能立刻反映出来 */
    private void buildMoreContent(LinearLayout box) {
        box.removeAllViews();

        LinearLayout shareRow = Ui.row(this);
        shareRow.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 10));
        shareRow.addView(shareEntry("微", "微信", 0xFF3EB575,
                () -> shareTo("com.tencent.mm", "微信")), shareLp(0));
        shareRow.addView(shareEntry("Q", "QQ", 0xFF2D8CF0,
                () -> shareTo("com.tencent.mobileqq", "QQ")), shareLp(10));
        shareRow.addView(shareEntry("链", "复制链接", 0xFF8C9099,
                this::copyLink), shareLp(10));
        shareRow.addView(shareEntry("更", "更多", 0xFF8C9099,
                this::systemShare), shareLp(10));
        box.addView(shareRow);

        LinearLayout card1 = groupCard();
        addSpeedGroup(card1);
        addRow(card1, R.drawable.ic_clean, "清屏播放", "", () -> {
            hideMore();
            enterCleanMode();
        }, false);
        addRow(card1, R.drawable.ic_download, "下载到本地", "", this::showDownload, true);
        addRow(card1, R.drawable.ic_aspect, "画幅设置", DISPLAY_MODES[displayMode],
                this::showAspectSheet, true);
        box.addView(card1);

        LinearLayout card2 = groupCard();
        boolean hasFold = FoldPosture.isFoldableDevice(this);
        addRow(card2, R.drawable.ic_clock, "定时关闭", sleepLabel(), this::showSleepSheet, true);
        addRow(card2, R.drawable.ic_pip, "小窗播放", "", this::enterPip, false);
        addRow(card2, R.drawable.ic_cast, "投屏", "", this::showCastSheet, hasFold);
        if (hasFold) {
            addRow(card2, R.drawable.ic_fullscreen, "半折笔记本模式", foldModeLabel(),
                    this::showFoldSheet, true);
        }
        box.addView(card2);
    }

    private LinearLayout.LayoutParams shareLp(int leftDp) {
        LinearLayout.LayoutParams lp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.weight = 1f;
        lp.leftMargin = Ui.dp(this, leftDp);
        return lp;
    }

    private LinearLayout groupCard() {
        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.round(Ui.darkGlass ? 0xFF262628 : 0xFFF4F5F7, Ui.dp(this, 12)));
        card.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 10);
        card.setLayoutParams(lp);
        return card;
    }

    private void addSpeedGroup(LinearLayout card) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 10));
        card.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(Ui.text(this, "倍速", 12.5f,
                Ui.darkGlass ? 0xFF9AA0A8 : 0xFF8C9099));
        for (final float v : SPEEDS) {
            TextView c = chip(fmtSpeed(v), Math.abs(v - speed) < 0.01f);
            c.setOnClickListener(t -> {
                applySpeed(v);
                buildMoreContentRefresh();
            });
            LinearLayout.LayoutParams lp = Ui.lp(0, Ui.dp(this, 30));
            lp.weight = 1f;
            lp.leftMargin = Ui.dp(this, 4);
            row.addView(c, lp);
        }
    }

    /** 选项变了重建面板内容 */
    private void buildMoreContentRefresh() {
        if (moreLayer == null) return;
        View v = moreLayer.getChildAt(0);
        if (!(v instanceof FrameLayout)) return;
        FrameLayout holder = (FrameLayout) v;
        if (holder.getChildCount() == 0) return;
        View boxView = holder.getChildAt(0);
        if (!(boxView instanceof LinearLayout)) return;
        LinearLayout box = (LinearLayout) boxView;
        for (int i = box.getChildCount() - 1; i >= 0; i--) {
            View child = box.getChildAt(i);
            if (child instanceof ScrollView) {
                View inner = ((ScrollView) child).getChildAt(0);
                if (inner instanceof LinearLayout) buildMoreContent((LinearLayout) inner);
                return;
            }
        }
    }

    private TextView chip(String text, boolean on) {
        TextView chip = Ui.text(this, text, 11.5f, chipTextColor(on));
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(0, 0, 0, 0);
        chip.setBackground(chipBg(on));
        return chip;
    }

    private GradientDrawable chipBg(boolean on) {
        if (on) return Ui.round(Ui.darkGlass ? 0xFF3A3A3C : 0xFFE4E6EA, Ui.dp(this, 9));
        return Ui.round(0x00000000, Ui.dp(this, 9));
    }

    private int chipTextColor(boolean on) {
        if (Ui.darkGlass) return on ? 0xFFFFFFFF : 0xFF8A8F98;
        return on ? 0xFF23262B : 0xFF8C9099;
    }

    private void addRow(LinearLayout card, int icon, String title, String value,
                        Runnable click, boolean arrow) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        row.setOnClickListener(v -> click.run());
        card.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48)));

        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(Ui.darkGlass ? 0xFFE6E9EE : 0xFF23262B);
        row.addView(iv, Ui.lp(Ui.dp(this, 20), Ui.dp(this, 20)));

        TextView name = Ui.text(this, " " + title, 13f,
                Ui.darkGlass ? 0xFFE6E9EE : 0xFF23262B);
        LinearLayout.LayoutParams nlp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.weight = 1f;
        nlp.leftMargin = Ui.dp(this, 6);
        row.addView(name, nlp);

        String tail = value == null ? "" : value;
        if (arrow && !tail.isEmpty()) tail = tail + " ›";
        if (arrow && tail.isEmpty()) tail = "›";
        row.addView(Ui.text(this, tail, 12f,
                Ui.darkGlass ? 0xFF8A8F98 : 0xFF8C9099));
    }

    private LinearLayout shareEntry(String glyph, String label, int color, Runnable click) {
        LinearLayout box = Ui.col(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setClickable(true);
        box.setOnClickListener(v -> {
            hideMore();
            click.run();
        });
        TextView circle = Ui.text(this, glyph, 15f, 0xFFFFFFFF);
        circle.setGravity(Gravity.CENTER);
        circle.setBackground(Ui.round(color, Ui.dp(this, 24)));
        box.addView(circle, Ui.lp(Ui.dp(this, 48), Ui.dp(this, 48)));
        TextView name = Ui.text(this, label, 10.5f,
                Ui.darkGlass ? 0xFFB9BEC7 : 0xFF5C6169);
        name.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nlp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = Ui.dp(this, 6);
        box.addView(name, nlp);
        return box;
    }

    private void toggleMore() {
        if (moreOpen) hideMore();
        else showMore();
    }

    private void showMore() {
        if (moreLayer == null) return;
        moreOpen = true;
        ui.removeCallbacks(hideTask);
        buildMoreContentRefresh();
        View holder = moreLayer.getChildAt(0);
        if (holder != null) {
            holder.setTranslationY(holder.getHeight() > 0 ? holder.getHeight() : 400);
            holder.animate().translationY(0f).setDuration(220).start();
        }
        moreLayer.setVisibility(View.VISIBLE);
        moreLayer.setAlpha(0f);
        moreLayer.animate().alpha(1f).setDuration(160).start();
    }

    private void hideMore() {
        if (moreLayer == null || !moreOpen) return;
        moreOpen = false;
        View holder = moreLayer.getChildAt(0);
        if (holder != null) {
            holder.animate().translationY(holder.getHeight()).setDuration(180)
                    .withEndAction(() -> moreLayer.setVisibility(View.GONE)).start();
        } else {
            moreLayer.setVisibility(View.GONE);
        }
        moreLayer.animate().alpha(0f).setDuration(140).start();
    }

    // ================================================================ 选集 / 评论 / 详情面板

    private void buildPanel() {
        panelLayer = new FrameLayout(this);
        panelLayer.setBackgroundColor(0x99000000);
        panelLayer.setVisibility(View.GONE);
        panelLayer.setOnClickListener(v -> closePanel());
        root.addView(panelLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        panelCard = new FrameLayout(this);
        panelCard.setBackground(Ui.round(Ui.darkGlass ? 0xFF1B1B1D : 0xFFF7F7F9,
                Ui.dp(this, 18)));
        panelCard.setClickable(true);
        panelLayer.addView(panelCard);

        panelEpBox = buildEpPanelContent();
        panelCommentBox = buildCommentPanelContent();
        panelDetailBox = buildDetailPanelContent();
        panelCard.addView(panelEpBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        panelCard.addView(panelCommentBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        panelCard.addView(panelDetailBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        panelEpBox.setVisibility(View.GONE);
        panelCommentBox.setVisibility(View.GONE);
        panelDetailBox.setVisibility(View.GONE);

        panelCard.setOnTouchListener(new View.OnTouchListener() {
            private float sx = 0f;
            private float sy = 0f;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (panelWhich != P_DETAIL) return false;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX();
                        sy = e.getRawY();
                        break;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = e.getRawX() - sx;
                        float dy = Math.abs(e.getRawY() - sy);
                        if (dx < -Ui.dp(PlayerActivity.this, 10) && Math.abs(dx) > dy * 1.5f) {
                            panelCard.setTranslationX(dx);
                        }
                        break;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        float dx = e.getRawX() - sx;
                        if (dx < -Ui.dp(PlayerActivity.this, 70)) closePanel();
                        else panelCard.animate().translationX(0f).setDuration(140).start();
                        break;
                    }
                    default:
                        break;
                }
                return false;
            }
        });
    }

    private View buildEpPanelContent() {
        LinearLayout box = Ui.col(this);
        box.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 16));

        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.bold(this, "选集", 15f, Ui.titleText()));
        View sp = new View(this);
        LinearLayout.LayoutParams slp = Ui.lp(0, 1);
        slp.weight = 1f;
        head.addView(sp, slp);
        if (!foldLaptop) head.addView(iconHitDark(R.drawable.ic_close, 18, this::closePanel),
                Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        box.addView(head);

        epGrid = new GridLayout(this);
        epGrid.setColumnCount(5);
        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams sc = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0);
        sc.weight = 1f;
        sc.topMargin = Ui.dp(this, 8);
        scroll.addView(epGrid);
        box.addView(scroll, sc);
        return box;
    }

    private View buildCommentPanelContent() {
        LinearLayout box = Ui.col(this);
        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 10), 0);
        head.addView(Ui.bold(this, "评论", 15f, Ui.titleText()));
        View sp = new View(this);
        LinearLayout.LayoutParams slp = Ui.lp(0, 1);
        slp.weight = 1f;
        head.addView(sp, slp);
        if (!foldLaptop) head.addView(iconHitDark(R.drawable.ic_close, 18, this::closePanel),
                Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        box.addView(head);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout.LayoutParams sc = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0);
        sc.weight = 1f;
        box.addView(scroll, sc);

        LinearLayout inner = Ui.col(this);
        inner.setPadding(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 90));
        scroll.addView(inner, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        commentBox = new CommentBox(this, commentTitle(), new CommentBox.Source() {
            @Override
            public void load(int page, Api.Cb<List<Models.Comment>> cb) {
                Api.comments(videoId, ep, page, cb);
            }

            @Override
            public void send(String text, Api.Cb<String> cb) {
                Api.postVideoComment(videoId, ep, text, cb);
            }

            @Override
            public void replies(long commentId, int page, Api.Cb<List<Models.Comment>> cb) {
                Api.commentReplies(videoId, commentId, page, cb);
            }

            @Override
            public void reply(long parentId, String text, Api.Cb<String> cb) {
                Api.replyVideoComment(videoId, parentId, text, cb);
            }
        }, () -> AuthDialog.show(this, false, this::reloadComments), Store.LIKE_VCOMMENT);
        inner.addView(commentBox, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private View buildDetailPanelContent() {
        LinearLayout box = Ui.col(this);
        box.setBackground(Ui.round(Ui.darkGlass ? 0xFF151517 : 0xFFFFFFFF, Ui.dp(this, 18)));

        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), 0);
        head.addView(iconHitDark(R.drawable.ic_back, 20, this::closePanel),
                Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));
        TextView title = Ui.bold(this, "剧集详情", 15f, Ui.titleText());
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = Ui.lp(0, Ui.dp(this, 40));
        tlp.weight = 1f;
        head.addView(title, tlp);
        head.addView(iconHitDark(R.drawable.ic_share, 19, this::systemShare),
                Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));
        box.addView(head, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56)));

        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams sc = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0);
        sc.weight = 1f;
        box.addView(scroll, sc);

        detailBody = Ui.col(this);
        detailBody.setPadding(Ui.dp(this, 18), Ui.dp(this, 4), Ui.dp(this, 18), Ui.dp(this, 24));
        scroll.addView(detailBody, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private void fillDetailPanel() {
        if (detailBody == null) return;
        detailBody.removeAllViews();
        int dark = Ui.darkGlass ? 0xFFFFFFFF : 0xFF23262B;
        int sub = Ui.darkGlass ? 0xFF9AA0A8 : 0xFF8C9099;

        TextView t = Ui.bold(this,
                dramaTitle == null || dramaTitle.isEmpty() ? "未命名" : dramaTitle, 20f, dark);
        detailBody.addView(t);

        LinearLayout meta = Ui.row(this);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = Ui.dp(this, 8);
        TextView info = Ui.text(this,
                (dramaFinished ? "已完结" : "连载中")
                        + (epCount > 0 ? " · 全 " + epCount + " 集" : "")
                        + " · 第 " + ep + " 集", 12f, sub);
        LinearLayout.LayoutParams ilp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.weight = 1f;
        meta.addView(info, ilp);
        detailBody.addView(meta, mlp);

        TextView syn = Ui.text(this, synopsisText == null || synopsisText.isEmpty()
                ? "暂无简介" : synopsisText, 13f, dark);
        syn.setLineSpacing(Ui.dp(this, 3), 1f);
        LinearLayout.LayoutParams slp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(this, 14);
        detailBody.addView(syn, slp);

        TextView eps = Ui.text(this, "选集 · 第 " + ep + " 集 ›", 13f, Ui.C_AMBER);
        eps.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        eps.setOnClickListener(v -> {
            closePanel();
            openEpisodes();
        });
        detailBody.addView(eps);

        TextView go = Ui.text(this, "打开完整详情页 ›", 13f, sub);
        go.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        go.setOnClickListener(v -> {
            closePanel();
            openDetail();
        });
        detailBody.addView(go);
    }

    private String commentTitle() {
        return "评论 · 第 " + ep + " 集";
    }

    private void reloadComments() {
        if (commentBox != null) {
            commentBox.setTitle(commentTitle());
            commentBox.reload();
        }
    }

    private void openEpisodes() {
        if (!streamUrl.isEmpty()) {
            flashTip("正文视频没有选集", 1200);
            return;
        }
        showPanel(P_EP);
    }

    private void openComments() {
        if (videoId <= 0) {
            flashTip("正文视频没有评论区", 1200);
            return;
        }
        showPanel(P_COMMENT);
    }

    private void openDramaDetail() {
        if (videoId <= 0) {
            flashTip("正文视频没有剧集详情", 1200);
            return;
        }
        showPanel(P_DETAIL);
    }

    private void showPanel(int which) {
        if (isFoldLaptop() && (which == P_EP || which == P_COMMENT)) {
            switchFoldTab(which == P_EP ? 0 : 1);
            return;
        }
        if (panelOpen) {
            boolean same = panelWhich == which;
            closePanel();
            if (same) return;
        }
        panelOpen = true;
        panelWhich = which;
        ui.removeCallbacks(hideTask);
        panelEpBox.setVisibility(which == P_EP ? View.VISIBLE : View.GONE);
        panelCommentBox.setVisibility(which == P_COMMENT ? View.VISIBLE : View.GONE);
        panelDetailBox.setVisibility(which == P_DETAIL ? View.VISIBLE : View.GONE);
        if (which == P_EP) buildEpisodeGrid();
        if (which == P_DETAIL) fillDetailPanel();

        boolean land = isLandscape();
        boolean fromRight = land || which == P_DETAIL;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) panelCard.getLayoutParams();
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        if (fromRight) {
            if (land) {
                lp.width = (int) (screenW * 0.46f);
                lp.gravity = Gravity.END;
            } else if (Ui.isWide(this)) {
                lp.width = Math.min(screenW - Ui.dp(this, 48), Ui.dp(this, Ui.W_PANEL));
                lp.gravity = Gravity.END | Gravity.TOP;
            } else {
                lp.width = (int) (screenW * 0.92f);
                lp.gravity = Gravity.END | Gravity.TOP;
            }
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            panelCard.setTranslationX(lp.width);
            panelCard.setTranslationY(0f);
        } else {
            lp.width = Ui.isWide(this) ? sheetWidthPx() : ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = (int) (screenH * 0.72f);
            lp.gravity = Ui.isWide(this) ? (Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL)
                    : Gravity.BOTTOM;
            panelCard.setTranslationX(0f);
            panelCard.setTranslationY(lp.height);
        }
        panelCard.setLayoutParams(lp);

        panelLayer.setVisibility(View.VISIBLE);
        panelLayer.setAlpha(0f);
        panelLayer.animate().alpha(1f).setDuration(180).start();
        panelCard.animate().translationX(0f).translationY(0f).setDuration(240).start();
        if (which != P_DETAIL) setControlsAlpha(0f, 160);

        if (which == P_COMMENT && commentBox != null) {
            try {
                commentBox.setTitle(commentTitle());
                commentBox.reload();
            } catch (Throwable t) {
                flashTip("评论加载失败：" + t.getClass().getSimpleName(), 2000);
            }
        }
    }

    private void closePanel() {
        if (!panelOpen) return;
        panelOpen = false;
        boolean land = isLandscape();
        boolean fromRight = land || panelWhich == P_DETAIL;
        panelWhich = P_NONE;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) panelCard.getLayoutParams();
        panelCard.animate()
                .translationX(fromRight ? lp.width : 0f)
                .translationY(fromRight ? 0f : lp.height)
                .setDuration(200)
                .withEndAction(() -> panelLayer.setVisibility(View.GONE))
                .start();
        panelLayer.animate().alpha(0f).setDuration(160).start();
        controlsVisible = true;
        setControlsAlpha(1f, 160);
        scheduleHide();
    }

    // ================================================================ 下载选集弹窗

    private void buildDownloadSheet() {
        downloadLayer = new FrameLayout(this);
        downloadLayer.setBackgroundColor(0x99000000);
        downloadLayer.setVisibility(View.GONE);
        downloadLayer.setOnClickListener(v -> hideDownload());
        root.addView(downloadLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        downloadCard = new FrameLayout(this);
        downloadCard.setBackground(Ui.round(Ui.darkGlass ? 0xFF1B1B1D : 0xFFFFFFFF,
                Ui.dp(this, 16)));
        downloadCard.setClickable(true);
        int dlH = (int) (getResources().getDisplayMetrics().heightPixels * 0.82f);
        if (Ui.isWide(this)) dlH = Math.min(dlH, Ui.dp(this, 580));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                sheetWidthPx(), dlH, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        downloadLayer.addView(downloadCard, clp);

        LinearLayout box = Ui.col(this);
        downloadCard.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 14), 0);
        box.addView(head, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46)));

        head.addView(iconHitDark(R.drawable.ic_close, 18, this::hideDownload),
                Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));
        TextView title = Ui.bold(this, "下载到本地", 16f,
                Ui.darkGlass ? 0xFFFFFFFF : 0xFF23262B);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.weight = 1f;
        head.addView(title, tlp);
        downloadAll = Ui.text(this, "全选", 13f, Ui.darkGlass ? 0xFFB9BEC7 : 0xFF5C6169);
        downloadAll.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));
        downloadAll.setOnClickListener(v -> toggleSelectAll());
        head.addView(downloadAll);

        downloadTabs = Ui.row(this);
        downloadTabs.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), 0);
        box.addView(downloadTabs, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 44)));

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams slp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0);
        slp.weight = 1f;
        box.addView(scroll, slp);

        downloadGrid = new LinearLayout(this);
        downloadGrid.setOrientation(LinearLayout.VERTICAL);
        downloadGrid.setPadding(Ui.dp(this, 14), Ui.dp(this, 6), Ui.dp(this, 14), 0);
        scroll.addView(downloadGrid, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout foot = Ui.row(this);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 14));
        box.addView(foot, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView mine = Ui.text(this, "我的下载", 13.5f,
                Ui.darkGlass ? 0xFFE6E9EE : 0xFF23262B);
        mine.setGravity(Gravity.CENTER);
        mine.setBackground(Ui.stroke(0x00000000,
                Ui.darkGlass ? 0xFF3A3A3C : 0xFFE0E2E6, Ui.dp(this, 10), 1));
        mine.setOnClickListener(v -> showMineDownloads());
        LinearLayout.LayoutParams mlp = Ui.lp(0, Ui.dp(this, 44));
        mlp.weight = 1f;
        mlp.rightMargin = Ui.dp(this, 12);
        foot.addView(mine, mlp);

        TextView start = Ui.text(this, "开始下载", 13.5f, Ui.onAmber());
        start.setGravity(Gravity.CENTER);
        start.setBackground(Ui.round(Ui.C_AMBER, Ui.dp(this, 10)));
        start.setOnClickListener(v -> startDownloadSelected());
        LinearLayout.LayoutParams stp = Ui.lp(0, Ui.dp(this, 44));
        stp.weight = 1f;
        foot.addView(start, stp);

        buildDownloadRanges();
    }

    private int totalEps() {
        if (epCount > 0) return epCount;
        if (!episodes.isEmpty()) {
            int max = 0;
            for (Models.Episode e : episodes) max = Math.max(max, e.ep);
            return max;
        }
        return Math.max(1, ep);
    }

    private int[] rangeBound() {
        int total = totalEps();
        int start = downloadRange * 30 + 1;
        int end = Math.min(total, start + 29);
        return new int[]{start, Math.max(start, end)};
    }

    private void buildDownloadRanges() {
        if (downloadTabs == null) return;
        downloadTabs.removeAllViews();
        int total = totalEps();
        int pages = Math.max(1, (total + 29) / 30);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = Ui.row(this);
        hs.addView(row);
        downloadTabs.addView(hs, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        for (int i = 0; i < pages; i++) {
            final int idx = i;
            int st = i * 30 + 1;
            int en = Math.min(total, st + 29);
            TextView tab = Ui.text(this, st + "-" + en, 13f,
                    i == downloadRange ? Ui.C_AMBER
                            : (Ui.darkGlass ? 0xFF9AA0A8 : 0xFF8C9099));
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
            if (i == downloadRange) tab.setBackground(Ui.round(0x33F5A623, Ui.dp(this, 8)));
            tab.setOnClickListener(v -> {
                downloadRange = idx;
                buildDownloadRanges();
            });
            row.addView(tab, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 34)));
        }
        buildDownloadGrid();
    }

    private void buildDownloadGrid() {
        if (downloadGrid == null) return;
        downloadGrid.removeAllViews();
        int[] b = rangeBound();
        int start = b[0], end = b[1];
        int gap = Ui.dp(this, 8);
        int pad = Ui.dp(this, 28);
        int avail = sheetContentWidthPx();
        // 手机 / 外屏 6 列；展开态限宽弹层按 ~58dp 一格自动增列
        int col = Math.max(6, Math.min(9,
                (int) Math.floor(avail / (float) Ui.dp(this, 58))));
        int cellW = Math.max(1, (avail - pad - gap * (col - 1)) / col);
        LinearLayout row = null;
        for (int n = start; n <= end; n++) {
            if ((n - start) % col == 0) {
                row = Ui.row(this);
                LinearLayout.LayoutParams rlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                if (n > start) rlp.topMargin = gap;
                downloadGrid.addView(row, rlp);
            }
            final int num = n;
            FrameLayout cell = new FrameLayout(this);
            cell.setClickable(true);
            cell.setOnClickListener(v -> {
                if (downloadSelected.contains(num)) downloadSelected.remove(num);
                else downloadSelected.add(num);
                buildDownloadGrid();
            });
            LinearLayout.LayoutParams clp = Ui.lp(cellW, cellW);
            if ((n - start) % col > 0) clp.leftMargin = gap;
            row.addView(cell, clp);
            drawDownloadCell(cell, num);
        }
        if (downloadAll != null) {
            int[] rb = rangeBound();
            boolean all = true;
            for (int n = rb[0]; n <= rb[1]; n++) {
                if (!downloadSelected.contains(n)) {
                    all = false;
                    break;
                }
            }
            downloadAll.setText(all ? "取消全选" : "全选");
        }
    }

    private void drawDownloadCell(FrameLayout cell, int num) {
        cell.removeAllViews();
        boolean on = downloadSelected.contains(num);
        String localPath = videoId > 0 ? Store.get(this).localFile(videoId, num) : null;
        boolean cached = localPath != null && !localPath.isEmpty();

        cell.setBackground(on
                ? Ui.stroke(0x33F5A623, Ui.C_AMBER, Ui.dp(this, 10), Math.max(1, Ui.dp(this, 1)))
                : Ui.round(Ui.darkGlass ? 0xFF262628 : 0xFFF4F5F7, Ui.dp(this, 10)));

        TextView numTv = Ui.text(this, String.valueOf(num), 13f,
                on ? Ui.C_AMBER : (Ui.darkGlass ? 0xFFE6E9EE : 0xFF23262B));
        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.gravity = Gravity.START | Gravity.TOP;
        nlp.leftMargin = Ui.dp(this, 9);
        nlp.topMargin = Ui.dp(this, 7);
        cell.addView(numTv, nlp);

        View dot = new View(this);
        dot.setBackground(on
                ? Ui.round(Ui.C_AMBER, Ui.dp(this, 6))
                : Ui.stroke(0x00000000, Ui.darkGlass ? 0x66FFFFFF : 0xFFC9CCD2,
                Ui.dp(this, 6), Math.max(1, Ui.dp(this, 1))));
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                Ui.dp(this, 12), Ui.dp(this, 12));
        dlp.gravity = Gravity.END | Gravity.BOTTOM;
        dlp.rightMargin = Ui.dp(this, 8);
        dlp.bottomMargin = Ui.dp(this, 8);
        cell.addView(dot, dlp);

        if (cached) {
            TextView tag = Ui.text(this, "已缓存", 8.5f, Ui.C_AMBER);
            FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.gravity = Gravity.START | Gravity.BOTTOM;
            tlp.leftMargin = Ui.dp(this, 9);
            tlp.bottomMargin = Ui.dp(this, 6);
            cell.addView(tag, tlp);
        }
    }

    private void toggleSelectAll() {
        int[] b = rangeBound();
        boolean all = true;
        for (int n = b[0]; n <= b[1]; n++) {
            if (!downloadSelected.contains(n)) {
                all = false;
                break;
            }
        }
        for (int n = b[0]; n <= b[1]; n++) {
            if (all) downloadSelected.remove(n);
            else downloadSelected.add(n);
        }
        buildDownloadGrid();
    }

    private void showDownload() {
        hideMore();
        if (downloadLayer == null) buildDownloadSheet();
        if (videoId <= 0) {
            flashTip("正文视频不支持下载", 1200);
            return;
        }
        downloadOpen = true;
        ui.removeCallbacks(hideTask);
        downloadRange = 0;
        buildDownloadRanges();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) downloadCard.getLayoutParams();
        downloadCard.setTranslationY(lp.height);
        downloadLayer.setVisibility(View.VISIBLE);
        downloadLayer.setAlpha(0f);
        downloadLayer.animate().alpha(1f).setDuration(160).start();
        downloadCard.animate().translationY(0f).setDuration(240).start();
    }

    private void hideDownload() {
        if (!downloadOpen || downloadCard == null) return;
        downloadOpen = false;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) downloadCard.getLayoutParams();
        downloadCard.animate().translationY(lp.height).setDuration(200)
                .withEndAction(() -> downloadLayer.setVisibility(View.GONE)).start();
        downloadLayer.animate().alpha(0f).setDuration(160).start();
    }

    private void showMineDownloads() {
        if (videoId <= 0) {
            flashTip("正文视频没有离线缓存", 1200);
            return;
        }
        int n = 0;
        for (int i = 1; i <= totalEps(); i++) {
            String p = Store.get(this).localFile(videoId, i);
            if (p != null && !p.isEmpty() && Store.get(this).isFileAlive(p)) n++;
        }
        flashTip(n > 0 ? "已缓存 " + n + " 集，可在「我的 · 离线缓存」管理" : "还没有下载过本剧", 1800);
    }

    private void startDownloadSelected() {
        if (downloadSelected.isEmpty()) {
            flashTip("先选几集再下载", 1200);
            return;
        }
        final List<Integer> queue = new ArrayList<>(downloadSelected);
        downloadSelected.clear();
        buildDownloadGrid();
        hideDownload();
        flashTip("开始下载 " + queue.size() + " 集", 1200);
        downloadQueue(queue, 0);
    }

    private void downloadQueue(final List<Integer> queue, final int index) {
        if (index >= queue.size()) {
            flashTip("全部下载完成", 1500);
            return;
        }
        final int targetEp = queue.get(index);
        String existing = Store.get(this).localFile(videoId, targetEp);
        if (existing != null && !existing.isEmpty() && Store.get(this).isFileAlive(existing)) {
            downloadQueue(queue, index + 1);
            return;
        }
        Api.playback(videoId, targetEp, new Api.Cb<String>() {
            @Override
            public void ok(String url) {
                if (url == null || url.isEmpty()) {
                    downloadQueue(queue, index + 1);
                    return;
                }
                String series = dramaTitle == null || dramaTitle.isEmpty() ? "未命名" : dramaTitle;
                Downloads.requestPermission(PlayerActivity.this);
                HlsDownloader.download(PlayerActivity.this, url, series,
                        "第" + targetEp + "集.mp4", videoId, targetEp, epCount,
                        dramaTitle, cover, new HlsDownloader.Cb() {
                            @Override
                            public void onProgress(int done, int total, String note) {
                            }

                            @Override
                            public void onBytes(long bytes, long total, int segDone,
                                                int segTotal, String note) {
                                int pct = total > 0
                                        ? (int) Math.min(100, bytes * 100 / total) : 0;
                                runOnUiThread(() -> flashTip("下载第 " + targetEp + " 集 "
                                        + pct + "%", 900));
                            }

                            @Override
                            public void onDone(String uri, long size) {
                                if (uri != null && !uri.isEmpty()) {
                                    Store st = Store.get(PlayerActivity.this);
                                    st.saveLocalFile(videoId, targetEp, uri, size);
                                    // 同时写进「缓存剧集」表：详情页、我的-离线缓存都读这张表，
                                    // 只写 cached_file 会让这两处看不到播放器里下载的集
                                    st.cacheEpisode(videoId,
                                            dramaTitle == null ? "" : dramaTitle,
                                            cover == null ? "" : cover,
                                            targetEp, epCount);
                                }
                                runOnUiThread(() -> downloadQueue(queue, index + 1));
                            }

                            @Override
                            public void onErr(String msg) {
                                runOnUiThread(() -> downloadQueue(queue, index + 1));
                            }
                        });
            }

            @Override
            public void err(String msg) {
                downloadQueue(queue, index + 1);
            }
        });
    }

    // ================================================================ 画幅 / 定时关闭

    private void buildChoiceSheet() {
        choiceLayer = new FrameLayout(this);
        choiceLayer.setBackgroundColor(0x99000000);
        choiceLayer.setVisibility(View.GONE);
        choiceLayer.setOnClickListener(v -> hideChoice());
        root.addView(choiceLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        choiceCard = new FrameLayout(this);
        choiceCard.setBackground(Ui.round(Ui.darkGlass ? 0xFF1B1B1D : 0xFFFFFFFF, Ui.dp(this, 16)));
        choiceCard.setClickable(true);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                sheetWidthPx(), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        choiceLayer.addView(choiceCard, clp);

        LinearLayout box = Ui.col(this);
        box.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 18));
        choiceCard.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(head, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 44)));
        choiceTitle = Ui.bold(this, "", 15.5f, Ui.darkGlass ? 0xFFFFFFFF : 0xFF23262B);
        choiceTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.weight = 1f;
        head.addView(choiceTitle, tlp);
        head.addView(iconHitDark(R.drawable.ic_close, 18, this::hideChoice),
                Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));

        choiceList = Ui.col(this);
        box.addView(choiceList, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void showChoiceSheet(String title, String[] items, int checked, IntPick pick) {
        if (choiceLayer == null) buildChoiceSheet();
        choiceTitle.setText(title);
        choiceList.removeAllViews();
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            LinearLayout row = Ui.row(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClickable(true);
            row.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
            row.setOnClickListener(v -> {
                hideChoice();
                pick.onPick(idx);
            });
            row.setBackground(Ui.round(Ui.darkGlass ? 0xFF262628 : 0xFFF4F5F7, Ui.dp(this, 10)));
            TextView name = Ui.text(this, items[i], 13.5f,
                    i == checked ? Ui.C_AMBER : (Ui.darkGlass ? 0xFFE6E9EE : 0xFF23262B));
            LinearLayout.LayoutParams nlp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.weight = 1f;
            row.addView(name, nlp);
            if (i == checked) row.addView(Ui.text(this, "✓", 14f, Ui.C_AMBER));
            LinearLayout.LayoutParams rlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.dp(this, 50));
            rlp.topMargin = Ui.dp(this, 4);
            choiceList.addView(row, rlp);
        }
        choiceCard.setTranslationY(Ui.dp(this, 240));
        choiceLayer.setVisibility(View.VISIBLE);
        choiceLayer.setAlpha(0f);
        choiceLayer.animate().alpha(1f).setDuration(160).start();
        choiceCard.animate().translationY(0f).setDuration(220).start();
    }

    private void hideChoice() {
        if (choiceCard == null || choiceLayer == null) return;
        if (choiceLayer.getVisibility() != View.VISIBLE) return;
        choiceCard.animate().translationY(Ui.dp(this, 400)).setDuration(180)
                .withEndAction(() -> choiceLayer.setVisibility(View.GONE)).start();
        choiceLayer.animate().alpha(0f).setDuration(140).start();
    }

    /**
     * 把选择弹层复位并弹出来。
     * hideChoice 会把 alpha 淡到 0、卡片下移 400dp，然后 GONE；
     * 直接 setVisibility(VISIBLE) 会得到一个全透明、卡片在屏幕外的「幽灵」弹窗
     * —— 第二次点投屏时看不到任何内容就是这么来的。
     */
    private void revealChoice() {
        if (choiceLayer == null || choiceCard == null) return;
        choiceLayer.animate().cancel();
        choiceCard.animate().cancel();
        choiceCard.setTranslationY(Ui.dp(this, 240));
        choiceLayer.setAlpha(0f);
        choiceLayer.setVisibility(View.VISIBLE);
        choiceLayer.bringToFront();
        choiceLayer.animate().alpha(1f).setDuration(140).start();
        choiceCard.animate().translationY(0f).setDuration(200).start();
    }

    private interface IntPick {
        void onPick(int index);
    }

    private final java.util.List<Dlna.Device> castDevices = new java.util.ArrayList<>();
    /** 上一次搜到的设备：再点投屏时先把它铺出来，用户不用干等新一轮搜索 */
    private static final java.util.List<Dlna.Device> castLastDevices =
            new java.util.ArrayList<>();

    private void showCastSheet() {
        hideMore();
        if (choiceLayer == null || choiceList == null) return;
        revealChoice();
        choiceTitle.setText("投屏到");
        castDevices.clear();
        castDevices.addAll(castLastDevices);
        renderCastSheet(castDevices.isEmpty() ? null : castDevices, true);
        searchCastDevices();
    }

    private int castSearchGen = 0;

    /** 搜索设备；刷新按钮也走这里。列表先留着，搜到新的再整表替换 */
    private void searchCastDevices() {
        final int gen = ++castSearchGen;
        renderCastSheet(castDevices.isEmpty() ? null : castDevices, true);
        Dlna.discover(this, (list, done) -> runOnUiThread(() -> {
            if (gen != castSearchGen) return;
            if (choiceLayer == null || choiceLayer.getVisibility() != View.VISIBLE) return;
            if (list != null && !list.isEmpty()) {
                castDevices.clear();
                castDevices.addAll(list);
                castLastDevices.clear();
                castLastDevices.addAll(list);
            }
            // 搜索结束仍为空、但手上有上一次的结果：留着旧的，别把列表清空
            if (done && castDevices.isEmpty() && !castLastDevices.isEmpty()) {
                castDevices.addAll(castLastDevices);
            }
            renderCastSheet(done ? castDevices : (list == null ? null : list), !done);
        }));
    }

    private void renderCastSheet(List<Dlna.Device> devices, boolean searching) {
        if (choiceList == null) return;
        choiceList.removeAllViews();
        boolean empty = devices == null || devices.isEmpty();

        // 投屏来源：在线流 vs 已下载到本地的剧集（本地走局域网 HTTP 直连）
        if (videoId > 0) {
            LinearLayout srcRow = Ui.row(this);
            srcRow.setGravity(Gravity.CENTER_VERTICAL);
            srcRow.addView(Ui.text(this, "来源", 12f, Ui.C_SUB),
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 32)));
            LinearLayout chips = Ui.row(this);
            HorizontalScrollView hsv = new HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            hsv.addView(chips);

            TextView onlineChip = castSourceChip("在线 第" + ep + "集", localCastEp == 0);
            onlineChip.setOnClickListener(v -> {
                localCastEp = 0;
                renderCastSheet(devices, searching);
            });
            chips.addView(onlineChip);

            java.util.List<Integer> eps = new java.util.ArrayList<>();
            eps.addAll(Store.get(this).cachedEps(videoId));
            java.util.Collections.sort(eps);
            for (final int e : eps) {
                String f = Store.get(this).localFile(videoId, e);
                if (f == null || f.isEmpty() || !Store.get(this).isFileAlive(f)) continue;
                TextView c = castSourceChip("本地 第" + e + "集", localCastEp == e);
                LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                        Ui.dp(this, 30));
                lp.leftMargin = Ui.dp(this, 8);
                c.setOnClickListener(v -> {
                    localCastEp = e;
                    try {
                        LanCastServer.get(getApplicationContext());
                    } catch (Throwable ignored) {
                    }
                    renderCastSheet(devices, searching);
                });
                chips.addView(c, lp);
            }
            LinearLayout.LayoutParams slp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.weight = 1f;
            slp.leftMargin = Ui.dp(this, 10);
            srcRow.addView(hsv, slp);
            LinearLayout.LayoutParams rlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = Ui.dp(this, 10);
            choiceList.addView(srcRow, rlp);

            if (localCastEp > 0) {
                TextView lh = Ui.text(this,
                        "局域网投屏：电视直接从手机拉取本地文件，无需外网；手机请保持屏幕常亮并与电视同一 Wi-Fi",
                        10.5f, Ui.C_DIM);
                LinearLayout.LayoutParams lhp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                lhp.topMargin = Ui.dp(this, 6);
                choiceList.addView(lh, lhp);

                TextView copyLan = Ui.bold(this, "复制第 " + localCastEp + " 集局域网播放地址", 11.5f, Ui.C_AMBER);
                copyLan.setGravity(Gravity.CENTER);
                copyLan.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
                copyLan.setBackground(Ui.stroke(0x26F5B942, 0x66F5B942, Ui.dp(this, 14), 1));
                LinearLayout.LayoutParams clp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.topMargin = Ui.dp(this, 8);
                clp.bottomMargin = Ui.dp(this, 4);
                choiceList.addView(copyLan, clp);

                final TextView lanUrlText = Ui.text(this, "", 10.5f, Ui.C_SUB);
                lanUrlText.setTextIsSelectable(true);
                LinearLayout.LayoutParams lulp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                lulp.bottomMargin = Ui.dp(this, 6);
                choiceList.addView(lanUrlText, lulp);

                copyLan.setOnClickListener(v -> {
                    String f = Store.get(this).localFile(videoId, localCastEp);
                    if (f == null || f.isEmpty() || !Store.get(this).isFileAlive(f)) {
                        flashTip("本地文件不存在", 1400);
                        return;
                    }
                    String lan = LanCastServer.get(getApplicationContext()).register(this, f,
                            (dramaTitle == null || dramaTitle.isEmpty() ? "video" : dramaTitle)
                                    + "_EP" + localCastEp);
                    if (lan.isEmpty()) {
                        flashTip("获取局域网地址失败，请确认手机已连接 Wi-Fi", 1800);
                        return;
                    }
                    lanUrlText.setText(lan);
                    try {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("lan_cast", lan));
                    } catch (Throwable ignored) {
                    }
                    Toast.makeText(this, "已复制局域网地址", Toast.LENGTH_SHORT).show();
                });
            }
        }

        TextView status = Ui.text(this,
                searching
                        ? (empty ? "正在搜索同一 Wi-Fi 下的设备…" : "正在刷新，下面是上次搜到的")
                        : (empty ? "没搜到设备，点「刷新」再试" : "点一台设备开始投屏"),
                12f, Ui.C_SUB);
        status.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 8);
        sp.bottomMargin = Ui.dp(this, 6);
        choiceList.addView(status, sp);

        if (!empty) {
            for (final Dlna.Device d : devices) {
                LinearLayout row = Ui.row(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(Ui.dp(this, 14), Ui.dp(this, 12),
                        Ui.dp(this, 14), Ui.dp(this, 12));
                row.setBackground(Ui.subtle(this, Ui.dp(this, 12)));
                row.setClickable(true);
                ImageView ic = new ImageView(this);
                ic.setImageResource(R.drawable.ic_cast);
                ic.setColorFilter(Ui.C_AMBER);
                row.addView(ic, Ui.lp(Ui.dp(this, 20), Ui.dp(this, 20)));
                TextView name = Ui.bold(this, d.label(), 13.5f, Ui.C_TEXT);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams np = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
                np.weight = 1f;
                np.leftMargin = Ui.dp(this, 10);
                row.addView(name, np);
                TextView go = Ui.text(this, "投这里", 11.5f, Ui.C_AMBER);
                row.addView(go);
                row.setOnClickListener(v -> startCastTo(d));
                LinearLayout.LayoutParams rp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                rp.topMargin = Ui.dp(this, 8);
                choiceList.addView(row, rp);
            }
        }

        LinearLayout ops = Ui.row(this);
        ops.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams op = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        op.topMargin = Ui.dp(this, 14);
        TextView refresh = castPill("刷新", Ui.C_AMBER, true);
        refresh.setOnClickListener(v -> {
            // 弹窗内文字变化不明显，补一个 Toast 让「点了确实在搜」看得见
            Toast.makeText(this, "正在重新搜索投屏设备…", Toast.LENGTH_SHORT).show();
            searchCastDevices();
        });
        ops.addView(refresh);
        TextView help = castPill("查不到设备？", Ui.C_SUB, false);
        LinearLayout.LayoutParams hp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.dp(this, 34));
        hp.leftMargin = Ui.dp(this, 10);
        // 弹窗是全屏遮罩，flashTip 会被压在下面看不见，这里用 Toast 顶到最上层
        help.setOnClickListener(v -> Toast.makeText(this,
                "1. 手机和电视要连同一个 Wi-Fi\n"
                        + "2. 电视要开着投屏 / DLNA（小米电视在 设置 → 网络 → 投屏 里打开）\n"
                        + "3. 电脑防火墙要放行 1900/UDP 和上面的 HTTP 端口\n"
                        + "4. 点「刷新」再搜一次",
                Toast.LENGTH_LONG).show());
        ops.addView(help, hp);
        choiceList.addView(ops, op);
    }

    private TextView castPill(String text, int color, boolean primary) {
        TextView b = Ui.bold(this, text, 12f, color);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        b.setBackground(primary
                ? Ui.stroke(0x33F5B942, 0x80F5B942, Ui.dp(this, 16), 1)
                : Ui.stroke(Ui.chipFill(), Ui.chipStroke(), Ui.dp(this, 16), 1));
        b.setClickable(true);
        b.setLayoutParams(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 34)));
        return b;
    }

    private TextView castSourceChip(String label, boolean on) {
        TextView c = Ui.bold(this, label, 11.5f, on ? 0xFF1B1B1D : Ui.C_TEXT);
        c.setGravity(Gravity.CENTER);
        c.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        c.setBackground(Ui.round(on ? Ui.C_AMBER : 0x22FFFFFF, Ui.dp(this, 15)));
        c.setClickable(true);
        c.setLayoutParams(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 30)));
        return c;
    }

    private boolean pushLocalEpisode(Dlna.Device d, int targetEp) {
        String f = Store.get(this).localFile(videoId, targetEp);
        if (f == null || f.isEmpty() || !Store.get(this).isFileAlive(f)) {
            flashTip("第 " + targetEp + " 集还没有本地缓存", 1600);
            return false;
        }
        String lan = LanCastServer.get(this).register(this, f,
                (dramaTitle == null || dramaTitle.isEmpty() ? "video" : dramaTitle)
                        + "_EP" + targetEp);
        if (lan == null || lan.isEmpty()) {
            Toast.makeText(this, "局域网服务启动失败：请确认手机已连接 Wi-Fi", Toast.LENGTH_LONG).show();
            return false;
        }
        String mime = lan.toLowerCase(java.util.Locale.ROOT).endsWith(".ts")
                ? "video/mp2t" : "video/mp4";
        lastCastUrl = lan;
        lastCastMime = mime;
        lastCastLocalEp = targetEp;
        ep = targetEp;
        setEpTitle(targetEp);
        CastSession.start(d, lan, dramaTitle == null ? "" : dramaTitle, mime);
        return true;
    }

    private void startCastTo(Dlna.Device d) {
        hideChoice();
        castLost = false;
        CastSession.setListener(castListener);
        if (localCastEp > 0) {
            if (!pushLocalEpisode(d, localCastEp)) return;
            if (player != null) player.pause();
            updateCastBar();
            flashTip("正在局域网投屏第 " + localCastEp + " 集到 " + d.label(), 2000);
            showCastRemote();
            return;
        }
        String url = currentUrl;
        if (url == null || url.isEmpty()) {
            flashTip("还没有可投的播放地址", 1400);
            return;
        }
        LanCastServer.stopGlobal();
        lastCastUrl = url;
        lastCastMime = "application/vnd.apple.mpegurl";
        lastCastLocalEp = 0;
        CastSession.start(d, url, dramaTitle);
        // 手机上先停住，免得两边同时出声
        if (player != null) player.pause();
        updateCastBar();
        flashTip("正在投到 " + d.label(), 1800);
        showCastRemote();
    }

    // ================================================================ 投屏状态条 / 遥控器

    private final CastSession.Listener castListener = new CastSession.Listener() {
        @Override
        public void onCastState(boolean connected, String state, long posSec,
                                long durSec, int volume) {
            castLost = false;
            updateCastBar();
            updateCastRemote(posSec, durSec, volume);
        }

        @Override
        public void onCastLost(String deviceName) {
            castLost = true;
            updateCastBar();
            flashTip("和 " + deviceName + " 的连接断了，点状态条可重连", 2600);
        }
    };

    private void buildCastBar() {
        castBar = Ui.row(this);
        castBar.setGravity(Gravity.CENTER_VERTICAL);
        castBar.setBackground(Ui.round(0xCC000000, Ui.dp(this, 14)));
        castBar.setPadding(Ui.dp(this, 12), Ui.dp(this, 6),
                Ui.dp(this, 12), Ui.dp(this, 6));
        castBar.setVisibility(View.GONE);
        castBar.setClickable(true);
        castBar.setOnClickListener(v -> {
            if (CastSession.isCasting()) showCastRemote();
            else showCastSheet();
        });

        ImageView dot = new ImageView(this);
        dot.setImageResource(R.drawable.ic_cast);
        dot.setColorFilter(Ui.C_AMBER);
        castBar.addView(dot, Ui.lp(Ui.dp(this, 16), Ui.dp(this, 16)));

        castBarText = Ui.text(this, "", 11.5f, 0xFFFFFFFF);
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1f;
        tp.leftMargin = Ui.dp(this, 8);
        castBar.addView(castBarText, tp);

        FrameLayout.LayoutParams cbp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 30));
        cbp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        cbp.topMargin = (isLandscape() ? Math.max(insetTop, insetTopStable) : insetTop)
                + Ui.dp(this, isLandscape() ? 56 : 52);
        root.addView(castBar, cbp);
    }

    private void updateCastBar() {
        if (castBar == null) return;
        if (!CastSession.isCasting()) {
            castBar.setVisibility(View.GONE);
            return;
        }
        castBar.setVisibility(View.VISIBLE);
        if (castLost) {
            castBarText.setText("投屏已断开 · 点这里重连");
        } else {
            castBarText.setText("投屏中 · " + CastSession.deviceName()
                    + " · " + CastSession.stateText());
        }
    }

    private void buildCastRemote() {
        castRemote = new FrameLayout(this);
        castRemote.setBackgroundColor(0xB3000000);
        castRemote.setVisibility(View.GONE);
        castRemote.setClickable(true);
        castRemote.setOnClickListener(v -> hideCastRemote());
        root.addView(castRemote, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.round(Ui.darkGlass ? 0xFF1B1B1D : 0xFFFFFFFF,
                Ui.dp(this, 20)));
        card.setPadding(Ui.dp(this, 20), Ui.dp(this, 14),
                Ui.dp(this, 20), Ui.dp(this, 18));
        card.setClickable(true);
        boolean wideCard = Ui.isWide(this);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                wideCard ? Math.min(getResources().getDisplayMetrics().widthPixels
                        - Ui.dp(this, 44), Ui.dp(this, Ui.W_PANEL))
                        : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        int castSide = wideCard ? 0 : Ui.dp(this, 22);
        clp.leftMargin = castSide;
        clp.rightMargin = castSide;
        castRemote.addView(card, clp);

        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(head, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 40)));
        castRemoteTitle = Ui.bold(this, "遥控", 15f, Ui.C_TEXT);
        castRemoteTitle.setSingleLine(true);
        castRemoteTitle.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1f;
        head.addView(castRemoteTitle, tp);
        head.addView(iconHitDark(R.drawable.ic_close, 18, this::hideCastRemote),
                Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));

        castRemoteState = Ui.text(this, "连接中…", 11.5f, Ui.C_SUB);
        castRemoteState.setGravity(Gravity.CENTER);
        card.addView(castRemoteState, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // 大播放 / 暂停键，左右各一个切集键
        FrameLayout playWrap = new FrameLayout(this);
        playWrap.setBackground(Ui.round(Ui.C_AMBER, Ui.dp(this, 34)));
        playWrap.setClickable(true);
        castPlayBtn = new ImageView(this);
        castPlayBtn.setImageResource(R.drawable.ic_pause);
        castPlayBtn.setColorFilter(Ui.onAmber());
        playWrap.addView(castPlayBtn, new FrameLayout.LayoutParams(
                Ui.dp(this, 30), Ui.dp(this, 30), Gravity.CENTER));
        playWrap.setOnClickListener(v -> CastSession.toggle());

        LinearLayout transport = Ui.row(this);
        transport.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams trp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        trp.topMargin = Ui.dp(this, 10);
        trp.bottomMargin = Ui.dp(this, 6);
        card.addView(transport, trp);

        TextView prevEp = castPill("上一集", Ui.C_TEXT, false);
        prevEp.setOnClickListener(v -> castSwitchEpisode(-1));
        LinearLayout.LayoutParams prevLp = Ui.lp(0, Ui.dp(this, 36));
        prevLp.weight = 1f;
        prevLp.rightMargin = Ui.dp(this, 12);
        transport.addView(prevEp, prevLp);

        transport.addView(playWrap, Ui.lp(Ui.dp(this, 68), Ui.dp(this, 68)));

        TextView nextEp = castPill("下一集", Ui.C_TEXT, false);
        nextEp.setOnClickListener(v -> castSwitchEpisode(1));
        LinearLayout.LayoutParams nextLp = Ui.lp(0, Ui.dp(this, 36));
        nextLp.weight = 1f;
        nextLp.leftMargin = Ui.dp(this, 12);
        transport.addView(nextEp, nextLp);

        // 进度
        castSeek = new SeekBar(this);
        castSeek.setMax(1000);
        castSeek.setSplitTrack(false);
        GradientDrawable track = Ui.round(0x40FFFFFF, Ui.dp(this, 1.5f));
        GradientDrawable played = Ui.round(Ui.C_AMBER, Ui.dp(this, 1.5f));
        android.graphics.drawable.ClipDrawable clip =
                new android.graphics.drawable.ClipDrawable(played, Gravity.LEFT,
                        android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.LayerDrawable layers =
                new android.graphics.drawable.LayerDrawable(
                        new android.graphics.drawable.Drawable[]{track, clip});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        for (int i = 0; i < 2; i++) {
            layers.setLayerHeight(i, Math.max(2, Ui.dp(this, 2)));
            layers.setLayerGravity(i, Gravity.FILL_HORIZONTAL | Gravity.CENTER_VERTICAL);
        }
        castSeek.setProgressDrawable(layers);
        GradientDrawable thumb = Ui.round(0xFFFFFFFF, Ui.dp(this, 6));
        thumb.setSize(Ui.dp(this, 12), Ui.dp(this, 12));
        castSeek.setThumb(thumb);
        castSeek.setThumbOffset(0);
        castSeek.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        castSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser || castSeeking) return;
                long dur = castDur();
                if (castSeekNow != null && dur > 0) {
                    castSeekNow.setText(Ui.hhmmss(dur * progress / 1000L));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                castSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                castSeeking = false;
                long dur = castDur();
                if (dur > 0) CastSession.seekTo(dur * bar.getProgress() / 1000L);
            }
        });
        card.addView(castSeek, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 28)));

        LinearLayout timeRow = Ui.row(this);
        timeRow.setGravity(Gravity.CENTER_VERTICAL);
        castSeekNow = Ui.text(this, "00:00", 10.5f, Ui.C_SUB);
        castSeekTotal = Ui.text(this, "00:00", 10.5f, Ui.C_DIM);
        castSeekTotal.setGravity(Gravity.END);
        LinearLayout.LayoutParams tp2 = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp2.weight = 1f;
        timeRow.addView(castSeekNow, tp2);
        timeRow.addView(castSeekTotal);
        card.addView(timeRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // 音量
        LinearLayout volRow = Ui.row(this);
        volRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams vp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 46));
        vp.topMargin = Ui.dp(this, 12);
        card.addView(volRow, vp);

        TextView minus = castPill("−", Ui.C_TEXT, false);
        minus.setTextSize(16f);
        minus.setGravity(Gravity.CENTER);
        minus.setOnClickListener(v -> CastSession.volumeDown());
        volRow.addView(minus, Ui.lp(Ui.dp(this, 46), Ui.dp(this, 36)));

        castVolText = Ui.text(this, "音量 —", 12f, Ui.C_TEXT);
        castVolText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vtp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        vtp.weight = 1f;
        volRow.addView(castVolText, vtp);

        TextView plus = castPill("+", Ui.C_TEXT, false);
        plus.setTextSize(15f);
        plus.setGravity(Gravity.CENTER);
        plus.setOnClickListener(v -> CastSession.volumeUp());
        volRow.addView(plus, Ui.lp(Ui.dp(this, 46), Ui.dp(this, 36)));

        // 底部：重连 / 停止投屏
        LinearLayout bottom = Ui.row(this);
        bottom.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams bp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.dp(this, 14);
        TextView reconnect = castPill("重连", Ui.C_AMBER, false);
        reconnect.setOnClickListener(v -> {
            Dlna.Device d = CastSession.device();
            if (d == null) {
                showCastSheet();
                return;
            }
            castLost = false;
            CastSession.setListener(castListener);
            if (lastCastLocalEp > 0) {
                pushLocalEpisode(d, ep);
            } else {
                CastSession.start(d, currentUrl == null ? "" : currentUrl, dramaTitle);
            }
            flashTip("正在重连…", 1500);
        });
        bottom.addView(reconnect);
        TextView stopCast = castPill("停止投屏", 0xFFFF6B6B, true);
        LinearLayout.LayoutParams sp2 = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.dp(this, 34));
        sp2.leftMargin = Ui.dp(this, 10);
        stopCast.setOnClickListener(v -> {
            CastSession.stop();
            castLost = false;
            updateCastBar();
            hideCastRemote();
            flashTip("已停止投屏", 1400);
        });
        bottom.addView(stopCast, sp2);
        card.addView(bottom, bp);
    }

    /**
     * 遥控器里的上一集 / 下一集：拿新地址重新推给电视。
     * 手机上本地播放器是暂停的，所以这里不碰 player，只更新集号与推流。
     */
    private void castSwitchEpisode(final int delta) {
        if (!CastSession.isCasting()) return;
        final int target = ep + delta;
        if (target < 1) {
            flashTip("已是第一集", 1400);
            return;
        }
        if (epCount > 0 && target > epCount) {
            flashTip("已是最后一集", 1400);
            return;
        }
        Dlna.Device curDev = CastSession.device();
        if (lastCastLocalEp > 0 && curDev != null) {
            String f = Store.get(this).localFile(videoId, target);
            if (f != null && !f.isEmpty() && Store.get(this).isFileAlive(f)) {
                if (pushLocalEpisode(curDev, target)) {
                    flashTip("已局域网切到第 " + target + " 集", 1400);
                    updateCastRemote(0L, 0L, CastSession.volume());
                }
                return;
            }
            flashTip("第 " + target + " 集未缓存，切到在线投屏…", 1600);
            lastCastLocalEp = 0;
        }
        flashTip("正在切到第 " + target + " 集…", 1600);
        Api.playback(videoId, target, new Api.Cb<String>() {
            @Override
            public void ok(String url) {
                if (url == null || url.isEmpty()) {
                    runOnUiThread(() -> flashTip("这一集拿不到播放地址", 1800));
                    return;
                }
                runOnUiThread(() -> {
                    ep = target;
                    currentUrl = url;
                    setEpTitle(target);
                    updateCastRemote(0L, 0L, CastSession.volume());
                    Dlna.Device d = CastSession.device();
                    if (d != null) {
                        LanCastServer.stopGlobal();
                        lastCastUrl = url;
                        lastCastMime = "application/vnd.apple.mpegurl";
                        lastCastLocalEp = 0;
                        CastSession.start(d, url,
                                dramaTitle == null ? "" : dramaTitle);
                    }
                    flashTip("已切到第 " + target + " 集", 1600);
                });
            }

            @Override
            public void err(String msg) {
                runOnUiThread(() -> flashTip("切集失败：" + msg, 1800));
            }
        });
    }

    private void showCastRemote() {
        if (castRemote == null) return;
        castRemoteOpen = true;
        castRemote.setVisibility(View.VISIBLE);
        castRemote.bringToFront();
        if (castRemoteTitle != null) {
            castRemoteTitle.setText("遥控 · " + CastSession.deviceName());
        }
        updateCastRemote(CastSession.positionSec(), CastSession.durationSec(),
                CastSession.volume());
    }

    private void hideCastRemote() {
        castRemoteOpen = false;
        if (castRemote != null) castRemote.setVisibility(View.GONE);
    }

    /** 电视报的总时长；报 0 就用本地解析到的时长兜底，保证进度条可拖 */
    private long castDur() {
        long d = CastSession.durationSec();
        if (d <= 0 && durationMs > 0) d = durationMs / 1000L;
        return d;
    }

    private void updateCastRemote(long posSec, long durSec, int volume) {
        // 有些电视不给总时长（TrackDuration 返回 00:00:00），进度条就废了。
        // 投屏前本地播放器已经解析过这条视频，用它的时长兜底
        long dur = durSec;
        if (dur <= 0 && durationMs > 0) dur = durationMs / 1000L;
        if (castRemoteState != null) {
            castRemoteState.setText(castLost ? "连接已断开"
                    : (CastSession.stateText() + " · " + CastSession.deviceName()));
        }
        // 标题带上当前集号，切集后一眼能看到推的是哪一集
        if (castRemoteTitle != null && CastSession.isCasting()) {
            castRemoteTitle.setText("遥控 · 第 " + ep + " 集 · "
                    + CastSession.deviceName());
        }
        if (castPlayBtn != null) {
            castPlayBtn.setImageResource(CastSession.playing()
                    ? R.drawable.ic_pause : R.drawable.ic_play);
        }
        if (castSeek != null && !castSeeking && dur > 0) {
            int prog = (int) Math.min(1000, posSec * 1000 / dur);
            castSeek.setProgress(prog);
        }
        if (castSeekNow != null) castSeekNow.setText(Ui.hhmmss(posSec));
        if (castSeekTotal != null && dur > 0) castSeekTotal.setText(Ui.hhmmss(dur));
        if (castVolText != null) {
            castVolText.setText(volume < 0 ? "这台设备不支持音量" : "音量 " + volume + "%");
        }
    }

    private void showAspectSheet() {
        hideMore();
        showChoiceSheet("画幅设置", DISPLAY_MODES, displayMode, index -> {
            displayMode = index;
            syncWideLayout();
            flashTip("画幅 " + DISPLAY_MODES[displayMode], 900);
        });
    }

    private void showSleepSheet() {
        hideMore();
        String[] labels = new String[SLEEP_MINUTES.length];
        for (int i = 0; i < SLEEP_MINUTES.length; i++) {
            labels[i] = SLEEP_MINUTES[i] <= 0 ? "不开启" : SLEEP_MINUTES[i] + " 分钟";
        }
        int checked = 0;
        for (int i = 0; i < SLEEP_MINUTES.length; i++) {
            if (SLEEP_MINUTES[i] == sleepPick) checked = i;
        }
        showChoiceSheet("定时关闭", labels, checked, index -> {
            sleepPick = index;
            int minutes = SLEEP_MINUTES[index];
            if (minutes <= 0) {
                sleepAt = 0L;
                flashTip("已取消定时关闭", 1200);
            } else {
                sleepAt = System.currentTimeMillis() + minutes * 60000L;
                flashTip(minutes + " 分钟后关闭播放", 1500);
                ui.postDelayed(sleepCheck, 1000L);
            }
        });
    }

    // ================================================================ 手势

    /** 画面中心 40% 区域：长按这里打开「更多」 */
    private boolean inCenterArea(float rawX, float rawY) {
        if (root.getWidth() <= 0 || root.getHeight() <= 0) return false;
        int[] loc = new int[2];
        root.getLocationOnScreen(loc);
        float x = rawX - loc[0];
        float y = rawY - loc[1];
        return x > root.getWidth() * 0.3f && x < root.getWidth() * 0.7f
                && y > root.getHeight() * 0.28f && y < root.getHeight() * 0.72f;
    }

    /**
     * 横屏边缘竖滑：左边缘调亮度（只改当前窗口，不写系统设置免权限），右边缘调音量。
     * dy = 手指向上位移（向上为正），整屏高度 65% 对应走满量程。
     */
    private void applyEdgeGesture(float dy) {
        int h = root.getHeight();
        if (h <= 0) return;
        float ratio = dy / (h * 0.65f);
        if (gestureMode == G_BRIGHT) {
            float base = startBrightness < 0f ? 0.5f : startBrightness;
            float val = Math.max(0.01f, Math.min(1f, base + ratio));
            if (lastEdgeBrightness >= 0f && Math.abs(val - lastEdgeBrightness) < 0.004f) return;
            lastEdgeBrightness = val;
            try {
                android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = val;
                getWindow().setAttributes(lp);
            } catch (Exception ignored) {
            }
            int pct = Math.round(val * 100f);
            if (pct != edgeLastPct) {
                edgeLastPct = pct;
                flashTip("☀ 亮度 " + pct + "%", 900);
            }
        } else if (gestureMode == G_VOL) {
            android.media.AudioManager am = (android.media.AudioManager)
                    getSystemService(AUDIO_SERVICE);
            if (am == null) return;
            int max = Math.max(1, am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC));
            int vol = Math.max(0, Math.min(max, Math.round(startVolume + ratio * max)));
            int cur = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
            if (vol != cur) {
                try {
                    am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, vol, 0);
                } catch (Exception ignored) {
                }
            }
            int pct = Math.round(vol * 100f / max);
            if (pct != edgeLastPct) {
                edgeLastPct = pct;
                flashTip("♪ 音量 " + pct + "%", 900);
            }
        }
    }

    /** 当前窗口亮度（0.01~1）：窗口没设过就按系统亮度换算 */
    private float currentBrightness() {
        try {
            android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
            if (lp.screenBrightness >= 0f) {
                return Math.max(0.01f, Math.min(1f, lp.screenBrightness));
            }
            int sys = android.provider.Settings.System.getInt(
                    getContentResolver(),
                    android.provider.Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.max(0.01f, Math.min(1f, sys / 255f));
        } catch (Exception e) {
            return 0.5f;
        }
    }

    private int currentVolume() {
        android.media.AudioManager am = (android.media.AudioManager)
                getSystemService(AUDIO_SERVICE);
        return am == null ? 0
                : am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
    }

    private void installGestures() {
        root.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (locked) {
                        downX = e.getX();
                        downY = e.getRawY();
                        downTime = SystemClock.uptimeMillis();
                        fingerMoved = false;
                        gestureMode = G_NONE;
                        return true;
                    }
                    if (SystemClock.uptimeMillis() < lockGuardUntil) {
                        downY = -1f;
                        return true;
                    }
                    ui.removeCallbacks(singleTapTask);
                    downX = e.getX();
                    downY = e.getRawY();
                    downRawX = e.getRawX();
                    downTime = SystemClock.uptimeMillis();
                    fingerMoved = false;
                    swipeBlocked = false;
                    gestureMode = G_NONE;
                    if (moreOpen) {
                        hideMore();
                        downY = -1f;
                        return true;
                    }
                    if (shareLayer != null && shareLayer.getVisibility() == View.VISIBLE) {
                        hideShareSheet();
                        downY = -1f;
                        return true;
                    }
                    if (downloadOpen) {
                        hideDownload();
                        downY = -1f;
                        return true;
                    }
                    if (speedPop != null && speedPop.getVisibility() == View.VISIBLE) {
                        hideSpeedPop();
                        downY = -1f;
                        return true;
                    }
                    startPos = player != null ? player.getCurrentPosition() : 0L;
                    downInCenter = inCenterArea(downRawX, downY);
                    // 横屏左右边缘竖滑：左亮度 / 右音量（按下时定区，中途不换区）
                    gestureEdge = 0;
                    if (isLandscape() && root.getWidth() > 0) {
                        float fx = e.getX() / root.getWidth();
                        if (fx < 0.18f) gestureEdge = -1;
                        else if (fx > 0.82f) gestureEdge = 1;
                    }
                    if (player != null) {
                        if (boostLocked) {
                            // 已锁定倍速：按下直接进倍速手势，只有下滑才解锁；
                            // 再长按 360ms 给一次「已锁定」提示 + 震动
                            boosting = true;
                            unlockHinted = false;
                            ui.removeCallbacks(lockedHintTask);
                            ui.postDelayed(lockedHintTask, LONG_PRESS_MS);
                        } else {
                            ui.postDelayed(longPressTask, LONG_PRESS_MS);
                        }
                    }
                    return true;

                case MotionEvent.ACTION_MOVE: {
                    if (locked) {
                        if (Math.abs(e.getX() - downX) > Ui.dp(this, 8)
                                || Math.abs(downY - e.getRawY()) > Ui.dp(this, 8)) {
                            fingerMoved = true;
                        }
                        return true;
                    }
                    if (downY < 0f) return true;
                    float dx = e.getX() - downX;
                    float dy = downY - e.getRawY();
                    float adx = Math.abs(dx), ady = Math.abs(dy);
                    int slop = Ui.dp(this, 12);

                    if (boosting) {
                        // 手指一旦动了，就不再算「长按」：撤掉还没触发的锁定提示
                        if (Math.abs(dy) > slop || adx > slop) {
                            ui.removeCallbacks(lockedHintTask);
                            ui.removeCallbacks(longPressTask);
                        }
                        int lock = lockThresholdPx(e);
                        if (!boostLocked && dy >= lock) {
                            lockBoost();
                        } else if (boostLocked && dy <= -lock) {
                            unlockBoost();
                        } else if (boostLocked && dy < -Ui.dp(this, 18)) {
                            // 往下拉的过程中给方向提示，别让人以为卡住了
                            if (!unlockHinted) {
                                unlockHinted = true;
                                flashTip("继续下滑恢复原速", 1200);
                            }
                        } else if (boostLocked && dy >= -Ui.dp(this, 6)) {
                            unlockHinted = false;
                        }
                        return true;
                    }

                    if (gestureMode == G_NONE && (adx > slop || ady > slop)) {
                        // 一旦位移超过 slop 就取消长按并标记移动过：避免小幅拖动被误判为长按打开更多
                        ui.removeCallbacks(longPressTask);
                        ui.removeCallbacks(lockedHintTask);
                        fingerMoved = true;
                        if (!swipeBlocked) {
                            if (adx > ady * 1.8f && durationMs > 0) {
                                gestureMode = G_SEEK;
                            } else if (gestureEdge != 0 && ady > adx * 1.2f) {
                                // 横屏边缘竖滑：左边亮度、右边音量
                                gestureMode = gestureEdge < 0 ? G_BRIGHT : G_VOL;
                                edgeLastPct = -1;
                                lastEdgeBrightness = -1f;
                                if (gestureMode == G_BRIGHT) {
                                    startBrightness = currentBrightness();
                                } else {
                                    startVolume = currentVolume();
                                }
                            } else if (!isFoldLaptop() && ady > adx * 2.0f
                                    && ady > Ui.dp(this, 28)) {
                                gestureMode = G_SWIPE;
                            }
                        }
                    }

                    if (gestureMode == G_SEEK) {
                        long delta = (long) (dx / Math.max(1, root.getWidth()) * durationMs * 0.5f);
                        long target = Math.max(0, Math.min(durationMs, startPos + delta));
                        if (seek != null) seek.setProgress((int) (target * 1000L / durationMs));
                        flashTip("⏱ " + Ui.hhmmss(target)
                                + "  (" + (delta >= 0 ? "+" : "") + (delta / 1000) + "s)", 1200);
                    } else if (gestureMode == G_SWIPE && stage != null) {
                        float dead = Ui.dp(this, 20);
                        float eff = Math.abs(dy) > dead ? dy - Math.signum(dy) * dead : 0f;
                        dragStage(eff * 0.9f);
                    } else if (gestureMode == G_BRIGHT || gestureMode == G_VOL) {
                        applyEdgeGesture(dy);
                    }
                    return true;
                }

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (locked) {
                        long heldLocked = SystemClock.uptimeMillis() - downTime;
                        boolean isUpLocked = e.getActionMasked() == MotionEvent.ACTION_UP;
                        if (isUpLocked && !fingerMoved && heldLocked < 320L) showLockOnly();
                        downY = -1f;
                        return true;
                    }
                    long held = SystemClock.uptimeMillis() - downTime;
                    boolean isUp = e.getActionMasked() == MotionEvent.ACTION_UP;
                    float dy = downY >= 0f ? downY - e.getRawY() : 0f;
                    float adx = Math.abs(e.getX() - downX);
                    ui.removeCallbacks(longPressTask);
                    ui.removeCallbacks(lockedHintTask);
                    if (gestureMode == G_SEEK && durationMs > 0 && seek != null) {
                        player.seekTo((long) durationMs * seek.getProgress() / 1000L);
                        vibrate();
                    }
                    if (boosting && !boostLocked) stopBoost();
                    if (boostLocked) boosting = false;
                    // 中心区域长按后不动 → 打开「更多」；长按后上下滑仍然锁定/恢复倍速
                    if (isUp && !fingerMoved && downInCenter && !boostLocked
                            && held >= LONG_PRESS_MS) {
                        stopBoost();
                        toggleMore();
                    }
                    if (isUp && downY >= 0f) {
                        if (!fingerMoved && !boosting && gestureMode == G_NONE && held < 320) {
                            float tapX = e.getX();
                            int tapW = root.getWidth();
                            int side = 0;   // -1 左（快退） 1 右（快进） 0 中间
                            if (tapW > 0) {
                                if (tapX < tapW / 3f) side = -1;
                                else if (tapX > tapW * 2f / 3f) side = 1;
                            }
                            long now = SystemClock.uptimeMillis();
                            // 双击：同一区域 300ms 内两下
                            boolean dbl = now - lastTapAt < 300L && side == lastTapSide;
                            lastTapAt = now;
                            lastTapSide = side;

                            if (cleanMode) {
                                exitCleanMode();
                            } else if (dbl) {
                                lastTapAt = 0L;
                                ui.removeCallbacks(singleTapTask);
                                if (side != 0) {
                                    // 左右双击：快退 / 快进（设置页可配秒数）
                                    if (!isLocked()) {
                                        int sec = AppPrefs.dblSeekSec(this);
                                        jumpBy(side < 0 ? -sec * 1000L : sec * 1000L,
                                                side < 0 ? "«  " + sec + " 秒" : sec + " 秒  »");
                                    }
                                } else {
                                    // 中间双击：暂停/播放（竖屏横屏一致），并把控件显示出来
                                    controlsVisible = true;
                                    setControlsAlpha(1f, 140);
                                    scheduleHide();
                                    togglePlay();
                                }
                            } else {
                                // 单击：显隐画面 UI（清屏）。延迟 260ms 执行，
                                // 期间若来了第二下就按双击处理，不再先隐藏再显示
                                ui.removeCallbacks(singleTapTask);
                                ui.postDelayed(singleTapTask, 260L);
                            }
                        } else if (gestureMode == G_SWIPE) {
                            finishSwipe(dy);
                        }
                    }
                    gestureMode = G_NONE;
                    downY = -1f;
                    return true;
                }

                default:
                    return true;
            }
        });
    }

    /**
     * 拖动中：整页 1:1 跟手。
     * fingerUp &gt; 0 表示手指往上推 → 舞台向上（translationY 为负），下一集从下方顶上来。
     */
    private void dragStage(float fingerUp) {
        if (stage == null) return;
        int h = swipeHeight();
        float offset = fingerUp;
        stage.setTranslationY(-offset);
        if (offset > 0) {
            // 手指往上推：下一集（画面 + UI）从下方跟着上来
            if (cardNext != null) {
                if (cardNextEp != ep + 1) {
                    cardNextEp = ep + 1;
                    fillSwipeCard(cardNext, cardNextEp);
                    ImageView f = frameOf(cardNext);
                    if (f != null) f.setImageDrawable(null);
                }
                cardNext.setTranslationY(h - offset);
                cardNext.setVisibility(View.VISIBLE);
                showLivePreview(cardNext, nextPreview);
            }
            if (cardPrev != null) cardPrev.setVisibility(View.INVISIBLE);
            ensureFrame(ep + 1, frameOf(cardNext));
        } else if (offset < 0) {
            if (cardPrev != null) {
                if (cardPrevEp != ep - 1) {
                    cardPrevEp = ep - 1;
                    fillSwipeCard(cardPrev, cardPrevEp);
                    ImageView f = frameOf(cardPrev);
                    if (f != null) f.setImageDrawable(null);
                }
                cardPrev.setTranslationY(-h - offset);
                cardPrev.setVisibility(View.VISIBLE);
                showLivePreview(cardPrev, prevPreview);
            }
            if (cardNext != null) cardNext.setVisibility(View.INVISIBLE);
            ensureFrame(ep - 1, frameOf(cardPrev));
        } else {
            if (cardNext != null) cardNext.setVisibility(View.INVISIBLE);
            if (cardPrev != null) cardPrev.setVisibility(View.INVISIBLE);
        }
    }

    private FrameLayout buildSwipeCard(boolean next) {
        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(0xFF000000);
        ImageView frame = new ImageView(this);
        frame.setScaleType(ImageView.ScaleType.CENTER_CROP);
        box.addView(frame, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER));

        // 真实画面层：下一个视频提前解码到这里，滑动时看到的是在动的画面而不是静帧
        TextureView tv = new TextureView(this);
        tv.setVisibility(View.INVISIBLE);
        box.addView(tv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER));
        if (next) nextPreview = tv;
        else prevPreview = tv;

        // 右侧竖排：与真实布局一致，滑过来时按钮已经在那
        LinearLayout side = Ui.col(this);
        side.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                Ui.dp(this, sideColWidthDp()), ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.gravity = Gravity.END | Gravity.BOTTOM;
        slp.bottomMargin = Ui.dp(this, 88) + insetBottom;
        slp.rightMargin = 0;
        box.addView(side, slp);
        int[] icons = {R.drawable.ic_star, R.drawable.ic_comment_filled,
                R.drawable.ic_heart, R.drawable.ic_share_arrow};
        String[] labels = {"收藏", "评论", "点赞", "分享"};
        for (int i = 0; i < icons.length; i++) {
            LinearLayout item = Ui.col(this);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView iv = new ImageView(this);
            iv.setImageResource(icons[i]);
            iv.setColorFilter(0xFFFFFFFF);
            item.addView(iv, Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));
            TextView lb = Ui.text(this, labels[i], 12f, 0xFFFFFFFF);
            lb.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.dp(this, 4);
            item.addView(lb, lp);
            LinearLayout.LayoutParams ilp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.topMargin = Ui.dp(this, 14);
            side.addView(item, ilp);
        }

        // 底部：剧名 / 副标题 / 进度 / 选集条 —— 每一行高度与真实底栏完全一致，
        // 滑动落定后真实底栏出现在同一位置，视觉上不会「跳一下」
        LinearLayout info = Ui.col(this);
        info.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 10),
                Ui.dp(this, 10) + insetBottom);
        info.setBackground(bottomVeil());
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.gravity = Gravity.BOTTOM;
        box.addView(info, ilp);

        TextView title = Ui.bold(this, dramaTitle == null || dramaTitle.isEmpty()
                ? "未命名" : dramaTitle, 17f, 0xFFFFFFFF);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setGravity(Gravity.CENTER_VERTICAL);
        info.addView(title, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 24)));

        TextView sub = Ui.text(this, "第 1 集", 12.5f, 0xE6FFFFFF);
        sub.setSingleLine(true);
        sub.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams slp2 = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 18));
        slp2.topMargin = Ui.dp(this, 6);
        info.addView(sub, slp2);

        // 与正式底栏的 seek 行同高（20dp + 6dp），线画在中间
        FrameLayout seekRow = new FrameLayout(this);
        LinearLayout.LayoutParams srp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 20));
        srp.topMargin = Ui.dp(this, 6);
        info.addView(seekRow, srp);

        View bar = new View(this);
        bar.setBackground(Ui.round(0x3DFFFFFF, Ui.dp(this, 1.5f)));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(2, Ui.dp(this, 1)));
        blp.gravity = Gravity.CENTER_VERTICAL;
        blp.leftMargin = Ui.dp(this, 5);
        blp.rightMargin = Ui.dp(this, 5);
        seekRow.addView(bar, blp);

        TextView pill = Ui.text(this, epPillText(), 12.5f, 0xFFFFFFFF);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
        pill.setBackground(Ui.round(0xE62A2A2A, Ui.dp(this, 10)));
        LinearLayout.LayoutParams plp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 42));
        plp.topMargin = Ui.dp(this, 6);
        info.addView(pill, plp);
        return box;
    }

    /** 换集时更新卡片上的文案（标题固定，副标题显示目标集） */
    private void fillSwipeCard(FrameLayout card, int targetEp) {
        if (card == null) return;
        View last = card.getChildAt(card.getChildCount() - 1);
        if (!(last instanceof LinearLayout)) return;
        LinearLayout info = (LinearLayout) last;
        if (info.getChildCount() < 2) return;
        View v = info.getChildAt(1);
        if (v instanceof TextView) {
            ((TextView) v).setText("第 " + targetEp + " 集"
                    + (epCount > 0 ? " / 全 " + epCount + " 集" : ""));
        }
        if (info.getChildCount() > 3) {
            View pv = info.getChildAt(3);
            if (pv instanceof TextView) ((TextView) pv).setText(epPillText());
        }
    }

    private ImageView frameOf(FrameLayout card) {
        if (card == null || card.getChildCount() == 0) return null;
        View v = card.getChildAt(0);
        return v instanceof ImageView ? (ImageView) v : null;
    }

    /** 预加载的这一集已经解码出画面就直接用它，否则退回首帧静图 */
    private void showLivePreview(FrameLayout card, TextureView tv) {
        if (card == null) return;
        ImageView frame = frameOf(card);
        boolean live = tv != null
                && nextLoader != null
                && nextLoader.getPlaybackState() == Player.STATE_READY
                && nextLoader.getVideoSize().width > 0;
        if (tv != null) tv.setVisibility(live ? View.VISIBLE : View.INVISIBLE);
        if (frame != null) frame.setVisibility(live ? View.INVISIBLE : View.VISIBLE);
        if (live) fitPreview(tv, nextLoader.getVideoSize().width,
                nextLoader.getVideoSize().height);
    }

    private int swipeHeight() {
        return Math.max(Ui.dp(this, 200), root.getHeight());
    }

    private void resetCards() {
        if (stage != null) stage.setTranslationY(0f);
        if (nextPreview != null) nextPreview.setVisibility(View.INVISIBLE);
        if (prevPreview != null) prevPreview.setVisibility(View.INVISIBLE);
        if (cardNext != null) {
            cardNext.setTranslationY(swipeHeight());
            cardNext.setVisibility(View.INVISIBLE);
        }
        if (cardPrev != null) {
            cardPrev.setTranslationY(-swipeHeight());
            cardPrev.setVisibility(View.INVISIBLE);
        }
    }

    /** 预取某一集的首帧，拖动时就有画面，不是黑屏 */
    private void ensureFrame(final int targetEp, final ImageView card) {
        if (card == null || targetEp <= 0) return;
        android.graphics.Bitmap cached = frameCache.get(targetEp);
        if (cached != null) {
            card.setImageBitmap(cached);
            return;
        }
        if (videoId <= 0 || card.getTag() != null) return;
        card.setTag(String.valueOf(targetEp));
        Api.playback(videoId, targetEp, new Api.Cb<String>() {
            @Override
            public void ok(final String url) {
                if (url == null || url.isEmpty()) return;
                new Thread(() -> {
                    android.graphics.Bitmap bmp = null;
                    try {
                        android.media.MediaMetadataRetriever r =
                                new android.media.MediaMetadataRetriever();
                        java.util.HashMap<String, String> headers = new java.util.HashMap<>();
                        headers.put("User-Agent", Api.UA);
                        r.setDataSource(url, headers);
                        bmp = r.getFrameAtTime(0,
                                android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                        r.release();
                    } catch (Throwable ignored) {
                    }
                    final android.graphics.Bitmap b = bmp;
                    if (b != null) {
                        runOnUiThread(() -> {
                            frameCache.put(targetEp, b);
                            if (card.getVisibility() == View.VISIBLE
                                    && String.valueOf(targetEp).equals(card.getTag())) {
                                card.setImageBitmap(b);
                            }
                        });
                    }
                }).start();
            }

            @Override
            public void err(String msg) {
            }
        });
    }

    /** 松手：上滑 = 下一集，下滑 = 上一集；整页跟手一起走 */
    private void finishSwipe(float dy) {
        if (stage == null) return;
        if (!streamUrl.isEmpty()) {
            flashTip("正文视频只有一条", 1200);
            resetCards();
            return;
        }
        final int h = swipeHeight();
        int threshold = Math.max(Ui.dp(this, 120),
                Math.min(Ui.dp(this, 150), Math.round(h * 0.2f)));
        long elapsed = Math.max(1L, SystemClock.uptimeMillis() - downTime);
        float velPxPerMs = Math.abs(dy) / (float) elapsed;
        boolean fastFling = velPxPerMs > 1.2f && Math.abs(dy) >= Ui.dp(this, 84);
        boolean goNext = dy > threshold || (fastFling && dy > 0);
        boolean goPrev = dy < -threshold || (fastFling && dy < 0);
        boolean canNext = epCount <= 0 || ep < epCount;
        if (goNext) {
            if (canNext) {
                animateSwipe(-h, () -> playNext());
                vibrate();
            } else {
                // 最后一集再上滑：给一句提示，卡片弹回原位
                resetCards();
                flashTip("已是最后一集", 1300);
                vibrate();
            }
        } else if (goPrev) {
            if (ep > 1) {
                animateSwipe(h, () -> playPrev());
                vibrate();
            } else {
                resetCards();
                flashTip("已是第一集", 1300);
                vibrate();
            }
        } else {
            if (nextLoader != null) nextLoader.pause();
            resetCards();
        }
    }

    private void animateSwipe(final int delta, final Runnable then) {
        if (stage == null) return;
        stage.animate().translationY(delta).setDuration(160)
                .withEndAction(() -> {
                    then.run();
                    awaitingFrame = true;
                    // 卡片留在原位盖住整块画面，等新视频首帧出来再揭开（无缝）
                    stage.setTranslationY(0f);
                    if (delta < 0 && cardNext != null) {
                        cardNext.setTranslationY(0f);
                        cardNext.setVisibility(View.VISIBLE);
                    } else if (delta > 0 && cardPrev != null) {
                        cardPrev.setTranslationY(0f);
                        cardPrev.setVisibility(View.VISIBLE);
                    }
                }).start();
    }

    /** 新视频出画后揭开遮罩 */
    private void revealAfterFirstFrame() {
        if (!awaitingFrame) return;
        awaitingFrame = false;
        if (cardNext != null) cardNext.setVisibility(View.INVISIBLE);
        if (cardPrev != null) cardPrev.setVisibility(View.INVISIBLE);
        resetCards();
    }

    private void swipeNextEpisode() {
        if (stage == null) return;
        finishSwipe(-Ui.dp(this, 300));
    }
}
