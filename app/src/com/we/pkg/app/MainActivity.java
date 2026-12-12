package com.we.pkg.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.we.pkg.app.ui.EfButton;
import com.we.pkg.app.ui.EfNavBar;
import com.we.pkg.app.ui.EfRow;
import com.we.pkg.app.ui.EfShape;
import com.we.pkg.app.ui.ProgressBarX;
import com.we.pkg.app.ui.ProgressLine;
import com.we.pkg.app.ui.Segmented;
import com.we.pkg.app.ui.SwipeDeleteRow;
import com.we.pkg.app.ui.ThemeX;
import com.we.pkg.core.Pkg;
import com.we.pkg.draw.BitmapCache;
import com.we.pkg.meta.Mp4Meta;
import com.we.pkg.draw.PlanDrawer;
import com.we.pkg.scene.FramePlan;
import com.we.pkg.scene.Renderer;

/**
 * WEPkgStudio UI, Endfield industrial look (dark: paper #191919 / panel #222222 / ink #EDEDED /
 * rule #353535, one signal yellow #FFFA00 used only as a fill).
 * All export / pick / history logic is unchanged; only the visuals and layout were rebuilt.
 */
public class MainActivity extends Activity implements ExportJob.Callback, ExtractTasks.Callback {
    private static final int REQ_PICK = 41;
    private static final int REQ_TREE = 43;
    private static final int BATCH_UNPACK = 0;
    private static final int BATCH_ORIGINALS = 1;
    private static final int BATCH_COMPOSITE = 2;
    private static final android.net.Uri DOWNLOAD_URI = android.net.Uri.parse("content://media/external/downloads");

    private final Handler h = new Handler(Looper.getMainLooper());

    private Pkg pkg;
    private String projectJson;
    private String pkgName = "wallpaper";
    private String fileType = "";
    private String musicName;
    private int designW, designH;
    private int actionCount = 1;
    private java.util.List<String[]> actionOpts = new java.util.ArrayList<>();
    private int actionSel = -1;   // -1 = all actions, else index into actionOpts
    private java.util.List<WeProps.Prop> props = new java.util.ArrayList<>();
    private final java.util.LinkedHashMap<String, String> propValues = new java.util.LinkedHashMap<>();
    private LinearLayout propsCard, propsBody;
    private boolean hideText;
    private android.widget.EditText metaTitle, metaAuthor, metaComment;
    private TextView osValueTv;
    private int osMode = 0;           // 0=clear, 1=keep, 2..=preset, -1=custom
    private String osCustom = "";
    private String projectTitle = "";
    private static final String[] OS_PRESETS = {"Android 17", "Android 16", "Windows 11", "Windows 10", "macOS 15", "iOS 18", "Linux"};

    private int fps = 30;
    private int resMode = 0;   // 0 native, 1 2160p, 2 1440p, 3 1080p, 4 720p
    private int loops = 2;
    private boolean audio = true;

    private volatile boolean busy;
    private volatile boolean stopFlag;
    /** 批量任务进行中：进度按“包序号 + 当前包内部进度”合成，而不是单包 0-100。 */
    private volatile boolean batchRunning;
    private volatile int batchIndex;
    private volatile int batchTotal;

    private TextView fileTitle, fileMeta, musicTv, outTv, pctTv, statusTv, logView, logToggle, logCount, footerTv;
    private TextView fileTypeTv, propsCountTv, hintTv;
    private LinearLayout actionRow;
    private TextView actionValueTv;
    private LinearLayout chipRow, logBody;
    /** 按识别结果显示/隐藏的面板与分组。 */
    private LinearLayout fileCard, settingsCard, metaCard, primaryRow, actionsCard, groupExportBox, groupExtractBox, groupFileBox;
    private ProgressBarX bar;
    private EfButton pickBtn, jsonBtn, mediaBtn, previewBtn, unpackBtn, playBtn, exportBtn, stopBtn;
    private EfButton imgBtn, compBtn;
    private ScrollView logScroll;
    private ScrollView exportScroll;
    private View exportPage, historyPage;
    private android.widget.FrameLayout pageHost;
    private EfNavBar nav;
    private LinearLayout historyList;
    private TextView histCount, histEmpty;
    private int navInsetBottom;
    private final StringBuilder log = new StringBuilder();
    private Uri lastVideoUri;
    private boolean logOpen = false;
    private long logTouchAt;

    // soft-keyboard state: when the IME is up the bottom tab bar is hidden and the page
    // drops its bottom padding, so the bar is never lifted above the keyboard.
    private View rootView;
    private boolean keyboardUp;
    private int lastInsetBottom;
    private int realScreenH;
    private final android.view.ViewTreeObserver.OnGlobalLayoutListener layoutListener = this::onRootLayout;

    // edge-to-edge: status-bar inset, IME inset, and the fixed 1px rule under the status band
    private boolean edgeToEdgeTop;
    private int statusInset;
    private int lastImeInset;
    private int normalRootHeight;
    private int appliedTopPad = -1;
    private int appliedBottomPad = -1;
    private int appliedOverlay = -1;
    /** Scroll saved when a pick starts; restored after the load finishes. */
    private int importScrollY = -1;
    private boolean importPending;
    private long importStartedAt;
    private long lastTouchAt;

    // A) 自定义导出目录
    private TextView outDirTv;
    private EfButton dirPickBtn, dirDefaultBtn;

    // B) 批量：一次载入多个包
    private final java.util.List<Pkg> batchPkgs = new java.util.ArrayList<>();
    private final java.util.List<String> batchNames = new java.util.ArrayList<>();
    private LinearLayout batchCard;
    private TextView batchFieldTv;
    private EfButton batchUnpackBtn, batchImgBtn, batchCompBtn;

    // C) 可导出内容清单
    private LinearLayout contentCard, contentBody;
    private TextView contentCountTv, contentSelTv;
    private EfButton contentAllBtn, contentNoneBtn, contentExportBtn;
    private java.util.List<ExtractTasks.Item> contentItems = new java.util.ArrayList<>();
    private final java.util.List<Boolean> contentChecked = new java.util.ArrayList<>();
    private final java.util.List<TextView> contentChecks = new java.util.ArrayList<>();
    private final java.util.List<EfRow> contentRows = new java.util.ArrayList<>();

    // D) 历史页
    private EfButton histClearBtn;

    // 左滑删除 + 底部撤销条（多条堆叠，各自 5 秒倒计时，一个 tick 统一驱动）
    private LinearLayout undoBar;
    private android.widget.FrameLayout.LayoutParams undoLp;
    private final java.util.List<Pending> pendings = new java.util.ArrayList<>();
    private final Runnable undoTick = new Runnable() {
        @Override public void run() { onUndoTick(); }
    };

    // E) 设置页
    private View settingsPage;
    private ScrollView settingsScroll;
    private TextView updateStateTv, updateVersionTv, repoLinkTv, aboutVersionTv;
    private EfButton updateBtn;
    private volatile boolean updateChecking;

    // F) 导出类型
    private static final int TYPE_SCENE_MP4 = 0;
    private static final int TYPE_COMPOSITE = 1;
    private static final int TYPE_ORIGINAL = 2;
    private static final int TYPE_MEDIA = 3;
    private static final int TYPE_UNPACK = 4;
    private static final int TYPE_VIDEO_MP4 = 5;
    private int exportType = -1;
    private LinearLayout typeCard;
    private View typeBar;
    private TextView typeChip;
    private String[] typeLabels = new String[0];
    private int[] typeCodes = new int[0];
    /** 导出设置里的分段行（按导出类型分别显示）。 */
    private LinearLayout rowFps, rowRes, rowLoop, rowAudio, rowText;

    @Override protected void onCreate(Bundle b) {
        setTheme(com.we.pkg.R.style.EfTheme);
        super.onCreate(b);
        ThemeX.init(this);
        installCrashHandler();
        try {
            if (android.os.Build.VERSION.SDK_INT < 30
                    && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 77);
            }
        } catch (Throwable ignored) { }
        try {
            setupEdgeToEdge();
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            setContentView(build());
            if (rootView != null) {
                rootView.postDelayed(() -> {
                    if (!keyboardUp) rootView.requestFocus();
                }, 60);
            }
        } catch (Throwable t) {
            writeCrash("build", t);
            TextView fallback = new TextView(this);
            fallback.setText("启动失败，已写日志：\n" + t);
            fallback.setTextColor(ThemeX.DANGER);
            fallback.setBackgroundColor(ThemeX.PAPER);
            fallback.setPadding(40, 160, 40, 40);
            fallback.setTextIsSelectable(true);
            setContentView(fallback);
        }
    }

    /**
     * Top edge-to-edge only: transparent status bar, content drawn underneath, light status icons.
     * The navigation bar keeps its current opaque paper color and the existing inset logic.
     */
    private void setupEdgeToEdge() {
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(ThemeX.PAPER);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                Window.class.getMethod("setDecorFitsSystemWindows", Boolean.TYPE)
                        .invoke(w, Boolean.FALSE);
                edgeToEdgeTop = true;
            } catch (Throwable ignored) { }
            try {
                Object controller = Window.class.getMethod("getInsetsController").invoke(w);
                if (controller != null) {
                    Class<?> cls = Class.forName("android.view.WindowInsetsController");
                    // APPEARANCE_LIGHT_STATUS_BARS = 8; passing (0, mask) clears it -> icons stay light.
                    cls.getMethod("setSystemBarsAppearance", Integer.TYPE, Integer.TYPE)
                            .invoke(controller, Integer.valueOf(0), Integer.valueOf(8));
                }
            } catch (Throwable ignored) { }
        } else {
            w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
            edgeToEdgeTop = true;
        }
    }

    // ---------------- tokens & layout helpers ----------------

    private float density() { return getResources().getDisplayMetrics().density; }

    private int dp(float v) { return Math.round(v * density()); }

    /** Chinese reading face (system CJK sans). */
    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(bold ? ThemeX.uiBold() : ThemeX.ui());
        t.setIncludeFontPadding(false);
        return t;
    }

    /** Saira: wide Latin labels, fields and figures; Chinese falls back to the system CJK sans. */
    private TextView latin(String s, float sp, int color, int weight, float width) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(ThemeX.latin(weight, width));
        t.setIncludeFontPadding(false);
        return t;
    }

    /** // EYEBROW : wide upper-case Latin above a bold Chinese title. */
    private TextView eyebrow(String en) {
        TextView t = latin("// " + en.toUpperCase(java.util.Locale.ROOT), 10f, ThemeX.INK2, 600, 125f);
        t.setLetterSpacing(0.14f);
        t.setSingleLine(true);
        return t;
    }

    /** Ink tag with a bottom-right cut corner: No.01, 0.0.1, 类型. */
    private TextView tagView(String s, boolean current) {
        TextView t = latin(s, 10f, current ? ThemeX.ON_SIGNAL : ThemeX.TAG_FG, 600, 112f);
        t.setBackground(new EfShape().fill(current ? ThemeX.SIGNAL : ThemeX.TAG_BG).cut(EfShape.CUT_BR, dp(5)));
        t.setPadding(dp(6), dp(2), dp(9), dp(2));
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private String twoDigits(int i) { return String.format(java.util.Locale.ROOT, "%02d", Integer.valueOf(i)); }

    /** 3px three-colour strip: only at the start of a screen. */
    private View triStrip() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int[] colors = {ThemeX.TRI_A, ThemeX.SIGNAL, ThemeX.TRI_C};
        for (int i = 0; i < colors.length; i++) {
            View v = new View(this);
            v.setBackgroundColor(colors[i]);
            row.addView(v, new LinearLayout.LayoutParams(0, -1, 1f));
        }
        return row;
    }

    private View ruleLine() {
        View v = new View(this);
        v.setBackgroundColor(ThemeX.RULE);
        return v;
    }

    private LinearLayout.LayoutParams lp(int w, int h, float weight, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.weight = weight;
        if (topDp != 0) p.topMargin = dp(topDp);
        return p;
    }

    private LinearLayout.LayoutParams lpm(int w, int h, float weight, int topDp, int leftDp) {
        LinearLayout.LayoutParams p = lp(w, h, weight, topDp);
        if (leftDp != 0) p.leftMargin = dp(leftDp);
        return p;
    }

    /** Panel = panel fill + 1px rule border, right angles (not pressable). */
    private LinearLayout panel() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(new EfShape().fill(ThemeX.PANEL).stroke(ThemeX.RULE, Math.max(1f, dp(1))));
        l.setPadding(dp(14), dp(13), dp(14), dp(14));
        return l;
    }

    /** Thick ink tab on the top edge of a panel (the "看板" detail). */
    private void panelTab(LinearLayout p, int widthDp) {
        View v = new View(this);
        v.setBackgroundColor(ThemeX.INK);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(dp(widthDp), dp(4));
        vp.bottomMargin = dp(12);
        p.addView(v, vp);
    }

    /** // SECTION + 中文标题 + one field on the right; returns that field's TextView. */
    private TextView panelHead(LinearLayout parent, String en, String zh) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        col.addView(eyebrow(en));
        TextView t = text(zh, 16, ThemeX.INK, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = dp(2);
        col.addView(t, tlp);
        TextView right = latin("", 10f, ThemeX.INK2, 500, 112f);
        row.addView(right);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return right;
    }

    /** Screen header: // EYEBROW / big bold Chinese title / one Latin sub-field (+ optional tag). */
    private LinearLayout pageHead(String en, String zh, String sub, String tag) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        col.addView(eyebrow(en));
        TextView t = text(zh, 24, ThemeX.INK, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = dp(2);
        col.addView(t, tlp);
        if (sub != null) {
            TextView s = latin(sub, 10.5f, ThemeX.INK2, 400, 112f);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.topMargin = dp(4);
            col.addView(s, slp);
        }
        if (tag != null) {
            LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(-2, -2);
            tagLp.leftMargin = dp(8);
            row.addView(tagView(tag, false), tagLp);
        }
        return row;
    }

    private void addDivider(LinearLayout parent) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        p.topMargin = dp(12);
        parent.addView(ruleLine(), p);
    }

    private void addRule(LinearLayout parent, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        if (topDp != 0) p.topMargin = dp(topDp);
        parent.addView(ruleLine(), p);
    }

    private LinearLayout addSegRow(LinearLayout parent, String label, String[] options, int selected, Segmented.OnChange cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.topMargin = dp(12);
        parent.addView(row, rowLp);
        row.addView(text(label, 13, ThemeX.INK2, false), new LinearLayout.LayoutParams(dp(54), -2));
        Segmented seg = new Segmented(this, options, selected);
        seg.setListener(cb);
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        row.addView(seg, segLp);
        return row;
    }

    private TextView chipView(String s) {
        TextView t = text(s, 11, ThemeX.INK, true);
        t.setBackground(new EfShape().fill(ThemeX.CHIP).cut(EfShape.CUT_BR, dp(5)));
        t.setPadding(dp(7), dp(3), dp(11), dp(3));
        t.setSingleLine(true);
        t.setMaxWidth(dp(200));
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    // ---------------- export page ----------------

    private View buildExportPage() {
        ScrollView scroll = new ScrollView(this);
        exportScroll = scroll;
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setBackgroundColor(ThemeX.PAPER);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), 0, dp(16), dp(28));
        scroll.addView(root, new ViewGroup.LayoutParams(-1, -2));

        // header + page-start strip
        root.addView(pageHead("WALLPAPER ENGINE", "W.E.壁纸工具", "scene.pkg + project.json → MP4", "0.0.1"),
                new LinearLayout.LayoutParams(-1, -2));
        root.addView(triStrip(), lp(-1, Math.max(3, dp(3)), 0, 14));

        // file panel
        fileCard = panel();
        root.addView(fileCard, new LinearLayout.LayoutParams(-1, -2));
        panelTab(fileCard, 44);
        fileTypeTv = panelHead(fileCard, "SOURCE", "当前文件");
        fileTitle = text("还没有选择壁纸包", 17, ThemeX.INK, true);
        fileTitle.setSingleLine(true);
        fileTitle.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        fileCard.addView(fileTitle, lp(-1, -2, 0, 10));
        fileMeta = latin("—", 10.5f, ThemeX.INK2, 400, 112f);
        fileMeta.setSingleLine(true);
        fileMeta.setEllipsize(TextUtils.TruncateAt.END);
        fileCard.addView(fileMeta, lp(-1, -2, 0, 5));
        chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        fileCard.addView(chipRow, lp(-1, -2, 0, 4));
        musicTv = text("", 11, ThemeX.INK2, false);
        musicTv.setSingleLine(true);
        musicTv.setEllipsize(TextUtils.TruncateAt.END);
        musicTv.setVisibility(View.GONE);
        fileCard.addView(musicTv, lp(-1, -2, 0, 7));

        // 导出类型选择看板：64dp、左上切角、细线边框；未选择时黄色提示条 + 黄色选择控件
        typeCard = new LinearLayout(this);
        typeCard.setOrientation(LinearLayout.HORIZONTAL);
        typeCard.setGravity(Gravity.CENTER_VERTICAL);
        typeCard.setBackground(new EfShape().fill(ThemeX.PANEL)
                .stroke(ThemeX.RULE, Math.max(1f, dp(1))).cut(EfShape.CUT_TL, dp(10)));
        typeCard.setPadding(dp(10), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams typeLp = new LinearLayout.LayoutParams(-1, dp(64));
        typeLp.topMargin = dp(10);
        root.addView(typeCard, typeLp);
        typeBar = new View(this);
        typeBar.setBackgroundColor(ThemeX.SIGNAL);
        typeCard.addView(typeBar, lpm(dp(4), -1, 0, 0, 0));
        LinearLayout typeLeft = new LinearLayout(this);
        typeLeft.setOrientation(LinearLayout.VERTICAL);
        typeCard.addView(typeLeft, lpm(0, -2, 1f, 0, 10));
        typeLeft.addView(eyebrow("TYPE"));
        typeLeft.addView(text("导出类型", 16, ThemeX.INK, true), lp(-1, -2, 0, 2));
        typeChip = new TextView(this);
        typeChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        typeChip.setTypeface(ThemeX.uiBold());
        typeChip.setSingleLine(true);
        typeChip.setEllipsize(TextUtils.TruncateAt.END);
        typeChip.setGravity(Gravity.CENTER);
        typeChip.setPadding(dp(12), 0, dp(20), 0);
        typeChip.setMinHeight(dp(40));
        typeCard.addView(typeChip, new LinearLayout.LayoutParams(-2, dp(40)));
        typeCard.setOnClickListener(v -> showTypeDialog());

        // pick + secondary pick row
        pickBtn = new EfButton(this, "选择 .pkg / .mpkg（可多选 project.json）", EfButton.PRIMARY, 14f, 54);
        root.addView(pickBtn, lpm(-1, dp(54), 0, 14, 0));
        pickBtn.setOnClickListener(v -> { try { pickFile(); } catch (Throwable t) { say("选择失败: " + t); } });

        LinearLayout pickRow = new LinearLayout(this);
        pickRow.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(pickRow, lp(-1, -2, 0, 8));
        jsonBtn = new EfButton(this, "选 project.json", EfButton.SECONDARY, 13f, 48);
        pickRow.addView(jsonBtn, new LinearLayout.LayoutParams(0, dp(48), 1f));
        jsonBtn.setOnClickListener(v -> { try { pickJson(); } catch (Throwable t) { say("选择失败: " + t); } });
        hintTv = text("选择 .pkg / .mpkg 后按识别结果显示可用操作", 11, ThemeX.INK2, false);
        hintTv.setSingleLine(true);
        hintTv.setEllipsize(TextUtils.TruncateAt.END);
        root.addView(hintTv, lp(-1, -2, 0, 8));

        // settings panel
        settingsCard = panel();
        root.addView(settingsCard, lp(-1, -2, 0, 12));
        TextView settingsField = panelHead(settingsCard, "EXPORT", "导出设置");
        settingsField.setText("MP4");
        rowFps = addSegRow(settingsCard, "帧率", new String[]{"30 fps", "60 fps"}, 0, i -> {
            fps = i == 0 ? 30 : 60;
            updateOut();
        });
        rowRes = addSegRow(settingsCard, "分辨率", new String[]{"原生", "2160p", "1440p", "1080p", "720p"}, resMode, i -> {
            resMode = i;
            updateOut();
        });
        rowLoop = addSegRow(settingsCard, "循环", new String[]{"1x", "2x", "3x"}, loops - 1, i -> {
            loops = i + 1;
            updateOut();
        });
        rowAudio = addSegRow(settingsCard, "音轨", new String[]{"开", "关"}, audio ? 0 : 1, i -> {
            audio = i == 0;
            updateOut();
        });
        rowText = addSegRow(settingsCard, "文字", new String[]{"显示", "隐藏"}, 0, i -> {
            hideText = i == 1;
            updateOut();
        });
        actionRow = new EfRow(this);
        actionRow.setPadding(dp(8), dp(8), dp(4), 0);
        actionRow.setMinimumHeight(dp(48));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.topMargin = dp(6);
        settingsCard.addView(actionRow, alp);
        actionRow.addView(text("动作", 13, ThemeX.INK2, false), new LinearLayout.LayoutParams(dp(54), -2));
        actionValueTv = text("全部动作", 13, ThemeX.INK, false);
        actionValueTv.setSingleLine(true);
        actionValueTv.setEllipsize(TextUtils.TruncateAt.END);
        actionRow.addView(actionValueTv, new LinearLayout.LayoutParams(0, -2, 1f));
        actionRow.addView(text("›", 17, ThemeX.INK2, false));
        actionRow.setOnClickListener(v -> showActionDialog());

        addDivider(settingsCard);
        LinearLayout outBox = new LinearLayout(this);
        outBox.setOrientation(LinearLayout.VERTICAL);
        settingsCard.addView(outBox, lp(-1, -2, 0, 12));
        outBox.addView(eyebrow("OUTPUT"));
        outTv = latin("—", 11f, ThemeX.INK2, 400, 112f);
        outBox.addView(outTv, lp(-1, -2, 0, 5));

        // 功能键 (project.json general.properties)
        propsCard = panel();
        root.addView(propsCard, lp(-1, -2, 0, 12));
        propsCard.setVisibility(View.GONE);
        propsCountTv = panelHead(propsCard, "FUNCTION KEYS", "功能键");
        propsBody = new LinearLayout(this);
        propsBody.setOrientation(LinearLayout.VERTICAL);
        propsCard.addView(propsBody, lp(-1, -2, 0, 2));

        // 元数据
        metaCard = panel();
        root.addView(metaCard, lp(-1, -2, 0, 12));
        TextView metaField = panelHead(metaCard, "METADATA", "元数据");
        metaField.setText("MP4");
        metaTitle = addMetaField(metaCard, "标题", "未命名（用包名）");
        metaAuthor = addMetaField(metaCard, "作者", "");
        metaComment = addMetaField(metaCard, "备注", "");
        EfRow osRow = new EfRow(this);
        osRow.setPadding(dp(8), dp(8), dp(4), 0);
        osRow.setMinimumHeight(dp(48));
        LinearLayout.LayoutParams orlp = new LinearLayout.LayoutParams(-1, -2);
        orlp.topMargin = dp(10);
        metaCard.addView(osRow, orlp);
        osRow.addView(text("系统名", 13, ThemeX.INK2, false), new LinearLayout.LayoutParams(dp(54), -2));
        osValueTv = text(osDisplay(), 13, ThemeX.INK, false);
        osValueTv.setMaxLines(2);
        osValueTv.setEllipsize(TextUtils.TruncateAt.END);
        osRow.addView(osValueTv, new LinearLayout.LayoutParams(0, -2, 1f));
        osRow.addView(text("›", 17, ThemeX.INK2, false));
        osRow.setOnClickListener(v -> showOsDialog());

        // export + stop（主操作整行，停止 88dp 在右侧）
        primaryRow = new LinearLayout(this);
        primaryRow.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(primaryRow, lp(-1, -2, 0, 14));
        exportBtn = new EfButton(this, "导出 MP4", EfButton.PRIMARY, 16f, 56);
        primaryRow.addView(exportBtn, new LinearLayout.LayoutParams(0, dp(56), 1f));
        stopBtn = new EfButton(this, "停止", EfButton.SECONDARY, 14f, 56);
        primaryRow.addView(stopBtn, lpm(dp(88), dp(56), 0, 0, 8));
        stopBtn.setEnabled(false);
        exportBtn.setOnClickListener(v -> {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            final int type = exportType;
            new Thread(() -> {
                try {
                    switch (type) {
                        case TYPE_SCENE_MP4: doExport(); break;
                        case TYPE_VIDEO_MP4: doExportBundledVideo(); break;
                        case TYPE_COMPOSITE: doExportComposite(); break;
                        case TYPE_ORIGINAL: doExportOriginals(); break;
                        case TYPE_MEDIA: doExtractMedia(); break;
                        case TYPE_UNPACK: doUnpack(); break;
                        default: break;
                    }
                } catch (Throwable t) {
                    say("导出异常: " + t);
                } finally {
                    h.post(() -> getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
                }
            }).start();
        });
        stopBtn.setOnClickListener(v -> { stopFlag = true; say("停止中…"); });

        // 更多操作：两列等宽网格，按 导出 / 提取 / 文件 分组，组间 1px 细线 + // 小组眉标
        actionsCard = panel();
        root.addView(actionsCard, lp(-1, -2, 0, 12));
        panelHead(actionsCard, "ACTIONS", "更多操作");

        previewBtn = new EfButton(this, "导出预览帧", EfButton.SECONDARY, 12.5f, 48);
        mediaBtn = new EfButton(this, "导出包内媒体", EfButton.SECONDARY, 12.5f, 48);
        playBtn = new EfButton(this, "播放成片", EfButton.SECONDARY, 12.5f, 48);
        imgBtn = new EfButton(this, "导出原图 PNG", EfButton.SECONDARY, 12.5f, 48);
        compBtn = new EfButton(this, "合成整图 4K", EfButton.SECONDARY, 12.5f, 48);
        unpackBtn = new EfButton(this, "解包文件", EfButton.SECONDARY, 12.5f, 48);
        previewBtn.setOnClickListener(v -> new Thread(this::doPreview).start());
        mediaBtn.setOnClickListener(v -> new Thread(this::doExtractMedia).start());
        imgBtn.setOnClickListener(v -> new Thread(this::doExportOriginals).start());
        compBtn.setOnClickListener(v -> new Thread(this::doExportComposite).start());
        unpackBtn.setOnClickListener(v -> new Thread(this::doUnpack).start());
        previewBtn.allowTwoLines();
        mediaBtn.allowTwoLines();
        playBtn.allowTwoLines();
        imgBtn.allowTwoLines();
        compBtn.allowTwoLines();
        unpackBtn.allowTwoLines();
        playBtn.setEnabled(false);
        playBtn.setOnClickListener(v -> {
            if (lastVideoUri == null) return;
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(lastVideoUri, "video/mp4");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try { startActivity(i); } catch (Throwable t) { say("没有可播放视频的应用"); }
        });
        groupExportBox = actionGroup(actionsCard, "EXPORT", "导出");
        addRule(actionsCard, 14);
        groupExtractBox = actionGroup(actionsCard, "EXTRACT", "提取");
        addRule(actionsCard, 14);
        groupFileBox = actionGroup(actionsCard, "FILES", "文件");

        // 批量处理（仅一次载入多个包时显示）
        batchCard = panel();
        root.addView(batchCard, lp(-1, -2, 0, 12));
        batchCard.setVisibility(View.GONE);
        batchFieldTv = panelHead(batchCard, "BATCH", "批量处理");
        LinearLayout batchGrid = new LinearLayout(this);
        batchGrid.setOrientation(LinearLayout.VERTICAL);
        batchCard.addView(batchGrid, lp(-1, -2, 0, 6));
        batchUnpackBtn = new EfButton(this, "批量解包", EfButton.SECONDARY, 12.5f, 48);
        batchImgBtn = new EfButton(this, "批量原图", EfButton.SECONDARY, 12.5f, 48);
        batchCompBtn = new EfButton(this, "批量合成", EfButton.SECONDARY, 12.5f, 48);
        batchUnpackBtn.allowTwoLines();
        batchImgBtn.allowTwoLines();
        batchCompBtn.allowTwoLines();
        batchUnpackBtn.setOnClickListener(v -> new Thread(() -> doBatch(BATCH_UNPACK)).start());
        batchImgBtn.setOnClickListener(v -> new Thread(() -> doBatch(BATCH_ORIGINALS)).start());
        batchCompBtn.setOnClickListener(v -> new Thread(() -> doBatch(BATCH_COMPOSITE)).start());
        java.util.List<android.view.View> batchItems = new java.util.ArrayList<>();
        batchItems.add(batchUnpackBtn);
        batchItems.add(batchImgBtn);
        batchItems.add(batchCompBtn);
        addGridRows(batchGrid, batchItems);

        // 可导出内容清单（扫描到 tex 才显示）
        contentCard = panel();
        root.addView(contentCard, lp(-1, -2, 0, 12));
        contentCard.setVisibility(View.GONE);
        contentCountTv = panelHead(contentCard, "CONTENT", "可导出内容");
        LinearLayout contentTools = new LinearLayout(this);
        contentTools.setOrientation(LinearLayout.HORIZONTAL);
        contentTools.setGravity(Gravity.CENTER_VERTICAL);
        contentCard.addView(contentTools, lp(-1, -2, 0, 10));
        contentAllBtn = new EfButton(this, "全选", EfButton.SECONDARY, 12f, 48);
        contentTools.addView(contentAllBtn, new LinearLayout.LayoutParams(dp(64), dp(48)));
        contentNoneBtn = new EfButton(this, "全不选", EfButton.SECONDARY, 12f, 48);
        contentTools.addView(contentNoneBtn, lpm(dp(72), dp(48), 0, 0, 8));
        contentSelTv = latin("已选 0/0", 10f, ThemeX.INK2, 500, 112f);
        contentSelTv.setGravity(Gravity.END);
        contentTools.addView(contentSelTv, new LinearLayout.LayoutParams(0, -2, 1f));
        contentBody = new LinearLayout(this);
        contentBody.setOrientation(LinearLayout.VERTICAL);
        contentCard.addView(contentBody, new LinearLayout.LayoutParams(-1, -2));
        contentExportBtn = new EfButton(this, "导出选中", EfButton.PRIMARY, 14f, 48);
        contentCard.addView(contentExportBtn, lpm(-1, dp(48), 0, 14, 0));
        contentAllBtn.setOnClickListener(v -> selectAllContent(true));
        contentNoneBtn.setOnClickListener(v -> selectAllContent(false));
        contentExportBtn.setOnClickListener(v -> new Thread(this::doExportSelected).start());

        // progress panel
        LinearLayout progressCard = panel();
        root.addView(progressCard, lp(-1, -2, 0, 12));
        LinearLayout prow = new LinearLayout(this);
        prow.setOrientation(LinearLayout.HORIZONTAL);
        prow.setGravity(Gravity.CENTER_VERTICAL);
        progressCard.addView(prow, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout pcol = new LinearLayout(this);
        pcol.setOrientation(LinearLayout.VERTICAL);
        prow.addView(pcol, new LinearLayout.LayoutParams(0, -2, 1f));
        pcol.addView(eyebrow("PROGRESS"));
        TextView ptitle = text("进度", 16, ThemeX.INK, true);
        pcol.addView(ptitle, lp(-1, -2, 0, 2));
        pctTv = latin("0%", 24f, ThemeX.INK, 700, 112f);
        prow.addView(pctTv);
        bar = new ProgressBarX(this);
        progressCard.addView(bar, lp(-1, dp(10), 0, 14));
        statusTv = text("待命", 11, ThemeX.INK2, false);
        statusTv.setSingleLine(true);
        statusTv.setEllipsize(TextUtils.TruncateAt.END);
        progressCard.addView(statusTv, lp(-1, -2, 0, 8));

        // log panel
        LinearLayout logCard = panel();
        root.addView(logCard, lp(-1, -2, 0, 12));
        LinearLayout logHead = new LinearLayout(this);
        logHead.setOrientation(LinearLayout.HORIZONTAL);
        logHead.setGravity(Gravity.CENTER_VERTICAL);
        logHead.setClickable(true);
        logCard.addView(logHead, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout lcol = new LinearLayout(this);
        lcol.setOrientation(LinearLayout.VERTICAL);
        logHead.addView(lcol, new LinearLayout.LayoutParams(0, -2, 1f));
        lcol.addView(eyebrow("LOG"));
        TextView ltitle = text("运行日志", 16, ThemeX.INK, true);
        lcol.addView(ltitle, lp(-1, -2, 0, 2));
        logCount = latin("0 行", 10f, ThemeX.INK2, 500, 112f);
        logHead.addView(logCount);
        logToggle = text("展开", 11, ThemeX.INK2, false);
        logHead.addView(logToggle, lpm(-2, -2, 0, 0, 12));
        logHead.setOnClickListener(v -> {
            logOpen = !logOpen;
            logBody.setVisibility(logOpen ? View.VISIBLE : View.GONE);
            logToggle.setText(logOpen ? "收起" : "展开");
        });
        logBody = new LinearLayout(this);
        logBody.setOrientation(LinearLayout.VERTICAL);
        logBody.setVisibility(View.GONE);
        logCard.addView(logBody, new LinearLayout.LayoutParams(-1, -2));
        logScroll = new ScrollView(this);
        logScroll.setBackground(new EfShape().fill(ThemeX.PAPER).stroke(ThemeX.RULE, Math.max(1f, dp(1))));
        logScroll.setPadding(dp(10), dp(9), dp(10), dp(9));
        logScroll.setNestedScrollingEnabled(true);
        logScroll.setVerticalScrollBarEnabled(true);
        logScroll.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN: {
                    logTouchAt = android.os.SystemClock.uptimeMillis();
                    android.view.ViewParent parent = v.getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                    break;
                }
                case android.view.MotionEvent.ACTION_MOVE: {
                    android.view.ViewParent parent = v.getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                    break;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL: {
                    android.view.ViewParent parent = v.getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(false);
                    break;
                }
                default:
                    break;
            }
            return false;
        });
        logBody.addView(logScroll, lpm(-1, dp(170), 0, 12, 0));
        logView = text("", 10.5f, ThemeX.INK2, false);
        logView.setTypeface(Typeface.MONOSPACE);
        // 文本选择会吞掉纵向拖动：滚动优先，关闭可选择
        logView.setTextIsSelectable(false);
        logScroll.addView(logView, new ViewGroup.LayoutParams(-1, -2));

        footerTv = latin("Download/WE_pkg │ 未识别特效会跳过并记日志", 10f, ThemeX.INK2, 400, 112f);
        footerTv.setGravity(Gravity.CENTER);
        root.addView(footerTv, lp(-1, -2, 0, 18));

        return scroll;
    }

    /** Root: paper background + page host + bottom tab bar. */
    private View build() {
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.setBackgroundColor(ThemeX.PAPER);
        rootView = root;

        pageHost = new android.widget.FrameLayout(this);
        root.addView(pageHost, new android.widget.FrameLayout.LayoutParams(-1, -1));

        exportPage = buildExportPage();
        pageHost.addView(exportPage, new android.widget.FrameLayout.LayoutParams(-1, -1));
        historyPage = buildHistoryPage();
        historyPage.setVisibility(View.GONE);
        pageHost.addView(historyPage, new android.widget.FrameLayout.LayoutParams(-1, -1));
        settingsPage = buildSettingsPage();
        settingsPage.setVisibility(View.GONE);
        pageHost.addView(settingsPage, new android.widget.FrameLayout.LayoutParams(-1, -1));


        nav = new EfNavBar(this);
        nav.setOnTab(this::switchTab);
        android.widget.FrameLayout.LayoutParams nlp = new android.widget.FrameLayout.LayoutParams(-1, -2);
        nlp.gravity = Gravity.BOTTOM;
        root.addView(nav, nlp);

        undoBar = buildUndoBar();
        undoLp = new android.widget.FrameLayout.LayoutParams(-1, -2);
        undoLp.gravity = Gravity.BOTTOM;
        undoLp.leftMargin = dp(12);
        undoLp.rightMargin = dp(12);
        undoLp.bottomMargin = dp(70) + navInsetBottom;
        undoBar.setVisibility(View.GONE);
        root.addView(undoBar, undoLp);

        final View decor = getWindow().getDecorView();
        decor.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom = insets.getSystemWindowInsetBottom();
            lastInsetBottom = bottom;
            lastImeInset = imeInsetBottom(insets);
            statusInset = statusBarInsetTop(insets);
            // An IME reports a much taller bottom inset than the navigation bar (>= ~80dp),
            // or its own inset type on API 30+. Never feed either into the tab bar.
            boolean keyboard = bottom > dp(80) || lastImeInset > dp(80) || keyboardByLayout();
            if (!keyboard && bottom != navInsetBottom) {
                navInsetBottom = bottom;
                nav.setInsetBottom(bottom);
            }
            applyKeyboard(keyboard);
            applyContentPadding();
            return insets;
        });

        root.getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
        applyContentPadding();
        refreshOutDir();
        applyModeVisibility();
        syncBusy();
        switchTab(0, false);
        // 导入返回时不要让系统把焦点/滚动自动给元数据输入框
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        exportScroll.setDescendantFocusability(android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        return root;
    }

    private void switchTab(int index) { switchTab(index, true); }

    private void switchTab(int index, boolean animate) {
        // 切 tab 不 finalize pending：倒计时和撤销条在后台继续，用户可以随时切回来撤销
        if (index == 1 && historyPage != null) {
            refreshHistory();
            // 撤销条是 root overlay（nav 之上）：切回历史时按真实剩余时间刷新堆栈
            if (!pendings.isEmpty()) rebuildUndoBar();
        }
        View show = index == 0 ? exportPage : (index == 1 ? historyPage : settingsPage);
        if (show == null) return;
        View[] pages = {exportPage, historyPage, settingsPage};
        for (int i = 0; i < pages.length; i++) {
            View page = pages[i];
            if (page == null) continue;
            if (page == show) {
                page.setVisibility(View.VISIBLE);
                if (animate) {
                    page.setAlpha(0f);
                    page.animate().alpha(1f).setDuration(160).start();
                } else {
                    page.setAlpha(1f);
                }
            } else if (page.getVisibility() == View.VISIBLE) {
                if (animate) {
                    final View hide = page;
                    hide.animate().alpha(0f).setDuration(110).withEndAction(() -> hide.setVisibility(View.GONE)).start();
                } else {
                    page.setVisibility(View.GONE);
                    page.setAlpha(1f);
                }
            }
        }
        if (nav != null && nav.getSelected() != index) nav.setSelected(index, false);
    }

    // ---------------- soft keyboard ----------------

    private void onRootLayout() {
        if (rootView == null) return;
        boolean keyboard = lastInsetBottom > dp(80) || lastImeInset > dp(80) || keyboardByLayout();
        if (!keyboard && rootView.getHeight() > 0) normalRootHeight = rootView.getHeight();
        applyKeyboard(keyboard);
        // edge-to-edge: when the IME shows, the window may or may not be resized; once the
        // layout settles the page padding has to be recomputed from the real root height.
        if (keyboardUp) applyContentPadding();
    }

    /** True when the window is shortened by the IME (adjustResize) or the visible frame sits above it. */
    private boolean keyboardByLayout() {
        if (rootView == null || rootView.getHeight() <= 0) return false;
        int decorH = rootView.getRootView().getHeight();
        if (decorH > 0 && decorH - rootView.getHeight() > dp(200)) return true;
        try {
            android.graphics.Rect r = new android.graphics.Rect();
            rootView.getWindowVisibleDisplayFrame(r);
            if (realScreenHeight() - r.bottom > dp(200)) return true;
        } catch (Throwable ignored) { }
        return false;
    }

    private int realScreenHeight() {
        if (realScreenH <= 0) {
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            getWindowManager().getDefaultDisplay().getRealMetrics(dm);
            realScreenH = dm.heightPixels;
        }
        return realScreenH;
    }

    private void applyKeyboard(boolean keyboard) {
        if (keyboard == keyboardUp) return;
        keyboardUp = keyboard;
        if (nav != null) nav.setVisibility(keyboard ? View.GONE : View.VISIBLE);
        applyContentPadding();
        if (keyboard) {
            View f = getCurrentFocus();
            if (f instanceof android.widget.EditText) scheduleEnsureFocusedVisible(f);
        }
    }

    /**
     * Top padding always keeps the page under the notch; the bottom padding belongs to the tab bar,
     * and while the IME is up the bar is gone so the bottom padding goes to 0.
     */
    private void applyContentPadding() {
        if (exportScroll == null) return;
        int topPad = dp(18) + (edgeToEdgeTop ? statusInset : 0);
        int bottomPad = keyboardUp ? 0 : dp(88) + navInsetBottom;
        if (topPad != appliedTopPad || bottomPad != appliedBottomPad) {
            appliedTopPad = topPad;
            appliedBottomPad = bottomPad;
            exportScroll.setPadding(dp(16), topPad, dp(16), bottomPad);
            if (historyPage instanceof ScrollView) {
                ((ScrollView) historyPage).setPadding(0, topPad, 0, 0);
            }
            if (historyList != null) historyList.setPadding(0, 0, 0, bottomPad);
            if (settingsScroll != null) settingsScroll.setPadding(0, topPad, 0, bottomPad);
        }
        int overlay = keyboardOverlayPx();
        if (overlay != appliedOverlay) {
            appliedOverlay = overlay;
            if (pageHost != null) pageHost.setPadding(0, 0, 0, overlay);
        }
        updateUndoBarLayout();
    }

    /**
     * Part of the page covered by the IME when the window itself was not resized
     * (edge-to-edge on API 30+ reports the IME as an inset instead of shrinking the window).
     */
    private int keyboardOverlayPx() {
        if (!keyboardUp) return 0;
        if (keyboardResizedWindow()) return 0;
        int overlay = lastImeInset;
        if (overlay <= 0 && lastInsetBottom > dp(80)) overlay = lastInsetBottom;
        return Math.max(0, overlay);
    }

    private boolean keyboardResizedWindow() {
        return rootView != null && normalRootHeight > 0 && rootView.getHeight() > 0
                && normalRootHeight - rootView.getHeight() > dp(120);
    }

    /** Status-bar inset (top). API &lt; 30: deprecated getter; API 30+: WindowInsets.getInsets(Type.statusBars()). */
    private int statusBarInsetTop(android.view.WindowInsets insets) {
        if (insets == null) return 0;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                Class<?> typeCls = Class.forName("android.view.WindowInsets$Type");
                int statusBars = ((Integer) typeCls.getMethod("statusBars").invoke(null)).intValue();
                Object value = android.view.WindowInsets.class.getMethod("getInsets", Integer.TYPE)
                        .invoke(insets, Integer.valueOf(statusBars));
                if (value != null) {
                    java.lang.reflect.Field top = value.getClass().getField("top");
                    return top.getInt(value);
                }
            } catch (Throwable ignored) { }
        }
        try {
            return insets.getSystemWindowInsetTop();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** IME inset (bottom), API 30+ only; older releases report the IME in the system window inset. */
    private int imeInsetBottom(android.view.WindowInsets insets) {
        if (insets == null || android.os.Build.VERSION.SDK_INT < 30) return 0;
        try {
            Class<?> typeCls = Class.forName("android.view.WindowInsets$Type");
            int ime = ((Integer) typeCls.getMethod("ime").invoke(null)).intValue();
            Object value = android.view.WindowInsets.class.getMethod("getInsets", Integer.TYPE)
                    .invoke(insets, Integer.valueOf(ime));
            if (value != null) {
                java.lang.reflect.Field bottom = value.getClass().getField("bottom");
                return bottom.getInt(value);
            }
        } catch (Throwable ignored) { }
        return 0;
    }

    /**
     * Retry while the IME animates / the window resizes: the focused input is scrolled above
     * the keyboard at 100/350/800ms, and any attempt that runs before the keyboard is up is skipped.
     */
    private void scheduleEnsureFocusedVisible(final View field) {
        if (field == null || exportScroll == null) return;
        final int[] delays = {100, 350, 800};
        for (int i = 0; i < delays.length; i++) {
            exportScroll.postDelayed(() -> {
                if (!keyboardUp && !keyboardByLayout()) return;
                ensureFocusedVisible(field);
            }, delays[i]);
        }
    }

    /**
     * Put the focused input fully inside the part of the ScrollView that is above the keyboard.
     *
     * 研究结论（这是之前"一点输入框就滚到最底"的根因）：
     *   offsetDescendantRectToMyCoords() 的循环在 parent == this(ScrollView) 时停止，
     *   所以它返回的是 **ScrollView 内容坐标系**（已经包含滚动量），不是视口坐标。
     *   旧实现把内容坐标的 r.bottom 直接和视口高度 h 比较，永远判定"不可见"；
     *   兜底公式又写成 scrollY + r.bottom - (h - margin)，内容坐标再叠加一次 scrollY，
     *   目标被放大 → 被 clamp 到 maxScroll → 页面直接跳到底部。
     *   这里统一换成：内容坐标减去 scrollY 得到视口内位置，再求最小滚动量。
     */
    private void ensureFocusedVisible(View field) {
        if (field == null || exportScroll == null) return;
        if (!keyboardUp) return;
        if (getCurrentFocus() != field) return;
        int h = exportScroll.getHeight();
        if (h <= 0) return;
        View content = exportScroll.getChildAt(0);
        if (!(content instanceof android.view.ViewGroup)) return;
        android.view.ViewGroup cg = (android.view.ViewGroup) content;

        android.graphics.Rect c = new android.graphics.Rect();
        field.getDrawingRect(c);
        try {
            cg.offsetDescendantRectToMyCoords(field, c);
        } catch (Throwable ignored) {
            return;
        }
        int margin = dp(24);
        int padTop = exportScroll.getPaddingTop();
        int padBottom = exportScroll.getPaddingBottom();
        int scrollY = exportScroll.getScrollY();
        int topInView = c.top - scrollY;
        int bottomInView = c.bottom - scrollY;
        int visibleTop = padTop + margin;
        int visibleBottom = h - padBottom - margin;
        if (topInView >= visibleTop && bottomInView <= visibleBottom) return;

        int maxScroll = Math.max(0, cg.getHeight() - h);
        int target;
        if (topInView < visibleTop) {
            target = c.top - visibleTop;
        } else {
            target = c.bottom - visibleBottom;
        }
        target = Math.max(0, Math.min(maxScroll, target));
        exportScroll.smoothScrollTo(0, target);
    }

    // ---------------- history page ----------------

    private View buildHistoryPage() {
        ScrollView sc = new ScrollView(this);
        sc.setFillViewport(true);
        sc.setClipToPadding(false);
        sc.setBackgroundColor(ThemeX.PAPER);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), 0, dp(16), dp(20));
        sc.addView(col, new ViewGroup.LayoutParams(-1, -2));

        LinearLayout head = pageHead("HISTORY", "导出历史", "本地记录 · 文件与媒体", null);
        col.addView(head, new LinearLayout.LayoutParams(-1, -2));
        histCount = latin("", 10f, ThemeX.INK2, 500, 112f);
        histCount.setGravity(Gravity.TOP);
        head.addView(histCount);
        histClearBtn = new EfButton(this, "清空历史", EfButton.SECONDARY, 12f, 48);
        head.addView(histClearBtn, lpm(dp(92), dp(48), 0, 0, 8));
        histClearBtn.setOnClickListener(v -> clearHistory());

        col.addView(triStrip(), lp(-1, Math.max(3, dp(3)), 0, 14));

        histEmpty = text("还没有导出记录\n导出、解包、提取的文件会出现在这里", 12, ThemeX.INK2, false);
        histEmpty.setGravity(Gravity.CENTER);
        histEmpty.setLineSpacing(dp(6), 1f);
        histEmpty.setBackground(new EfShape().fill(ThemeX.PAPER).stroke(ThemeX.RULE, Math.max(1f, dp(1)))
                .hatch(true, ThemeX.HATCH_INK, dp(9.2f)));
        histEmpty.setPadding(dp(20), dp(38), dp(20), dp(38));
        col.addView(histEmpty, lp(-1, -2, 0, 18));

        historyList = new LinearLayout(this);
        historyList.setOrientation(LinearLayout.VERTICAL);
        col.addView(historyList, new LinearLayout.LayoutParams(-1, -2));
        return sc;
    }

    // ---------------- settings: update / repo ----------------

    private void openRepo() {
        String url = "https://github.com/AethenNet/W.E._PKG";
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            say("已打开仓库: " + url);
            toast("已打开仓库");
        } catch (Throwable t) {
            say("没有可打开链接的应用");
            toast("打开失败");
        }
    }

    private void toast(String text) {
        try {
            android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) { }
    }

    private void setUpdateState(String text) {
        if (updateStateTv != null) updateStateTv.setText(text);
    }

    private void checkForUpdates() {
        if (updateChecking) return;
        updateChecking = true;
        if (updateBtn != null) updateBtn.setEnabled(false);
        setUpdateState("正在检查…");
        say("检查更新：请求 GitHub Release…");
        new Thread(this::doCheckUpdate).start();
    }

    /** 后台请求 GitHub latest release（User-Agent 必须设置，8s/10s 超时）。 */
    private void doCheckUpdate() {
        final String api = "https://api.github.com/repos/AethenNet/W.E._PKG/releases/latest";
        java.net.HttpURLConnection conn = null;
        java.io.InputStream in = null;
        try {
            java.net.URL u = new java.net.URL(api);
            conn = (java.net.HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", "W.E.-Wallpaper-Tool/0.0.1");
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            int code = conn.getResponseCode();
            if (code == 404) { fail("仓库还没有 release"); return; }
            if (code != 200) { fail("HTTP " + code); return; }
            in = conn.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            String json = new String(bo.toByteArray(), "UTF-8");
            org.json.JSONObject obj = new org.json.JSONObject(json);
            final String tag = obj.optString("tag_name", "");
            if (tag.isEmpty()) { fail("release 缺少版本号"); return; }
            final String name = obj.optString("name", tag);
            final String note = obj.optString("body", "");
            final String html = obj.optString("html_url", "");
            final String published = obj.optString("published_at", "");
            String asset = "";
            org.json.JSONArray assets = obj.optJSONArray("assets");
            if (assets != null && assets.length() > 0) {
                org.json.JSONObject a0 = assets.optJSONObject(0);
                if (a0 != null) asset = a0.optString("browser_download_url", "");
            }
            final String assetUrl = asset;
            final boolean newer = isNewerVersion(tag, "0.0.1");
            h.post(() -> {
                if (newer) {
                    showUpdateSheet(tag, name, note, html, assetUrl, published);
                } else {
                    setUpdateState("已是最新（" + tag + "）");
                    say("检查更新：当前已是最新版本 " + tag);
                }
            });
        } catch (java.net.SocketTimeoutException te) {
            fail("网络超时");
        } catch (Throwable t) {
            fail("检查失败: " + t);
        } finally {
            if (in != null) { try { in.close(); } catch (Throwable ignored) { } }
            if (conn != null) conn.disconnect();
            h.post(() -> {
                updateChecking = false;
                if (updateBtn != null) updateBtn.setEnabled(true);
            });
        }
    }

    private void fail(final String reason) {
        h.post(() -> {
            setUpdateState(reason);
            say("检查更新失败：" + reason);
            toast(reason);
        });
    }

    private boolean isNewerVersion(String remote, String local) {
        int[] r = versionParts(remote);
        int[] l = versionParts(local);
        int n = Math.max(r.length, l.length);
        for (int i = 0; i < n; i++) {
            int a = i < r.length ? r[i] : 0;
            int b = i < l.length ? l[i] : 0;
            if (a != b) return a > b;
        }
        return false;
    }

    private int[] versionParts(String v) {
        java.util.ArrayList<Integer> parts = new java.util.ArrayList<>();
        if (v != null) {
            String s = v.trim();
            if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
            StringBuilder cur = new StringBuilder();
            for (int i = 0; i < s.length() && parts.size() < 3; i++) {
                char ch = s.charAt(i);
                if (ch >= '0' && ch <= '9') {
                    cur.append(ch);
                } else if (cur.length() > 0) {
                    parts.add(Integer.valueOf(Integer.parseInt(cur.toString())));
                    cur.setLength(0);
                }
            }
            if (cur.length() > 0 && parts.size() < 3) {
                parts.add(Integer.valueOf(Integer.parseInt(cur.toString())));
            }
        }
        int[] out = new int[parts.size()];
        for (int i = 0; i < out.length; i++) out[i] = parts.get(i).intValue();
        return out;
    }

    /** endfield 更新面板：// UPDATE + 版本/时间/说明（截断 600 字）+ 打开下载页/关闭。 */
    private void showUpdateSheet(final String tag, final String name, String note,
                                 final String html, final String asset, String published) {
        final LinearLayout outer = sheetBody("UPDATE", "发现新版本 " + tag);
        String time = published == null || published.isEmpty() ? "—" : published.replace('T', ' ');
        if (time.length() > 16) time = time.substring(0, 16);
        outer.addView(latin("版本 " + tag + " │ " + time, 10.5f, ThemeX.INK2, 400, 112f), lp(-1, -2, 0, 8));
        if (name != null && !name.isEmpty() && !name.equals(tag)) {
            outer.addView(text(name, 13, ThemeX.INK, true), lp(-1, -2, 0, 6));
        }
        String body = note == null ? "" : note.trim();
        if (body.length() > 600) body = body.substring(0, 600) + "…";
        if (!body.isEmpty()) {
            TextView noteTv = text(body, 12, ThemeX.INK2, false);
            noteTv.setLineSpacing(dp(4), 1f);
            ScrollView sv = new ScrollView(this);
            sv.addView(noteTv, new ViewGroup.LayoutParams(-1, -2));
            outer.addView(sv, lpm(-1, dp(160), 0, 10, 0));
        }
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        EfButton close = new EfButton(this, "关闭", EfButton.SECONDARY, 13.5f, 48);
        EfButton open = new EfButton(this, "打开下载页", EfButton.PRIMARY, 13.5f, 48);
        btns.addView(close, new LinearLayout.LayoutParams(0, dp(48), 1f));
        btns.addView(open, lpm(0, dp(48), 1f, 0, 8));
        outer.addView(btns, lpm(-1, dp(48), 0, 14, 0));
        final Dialog d = showSheet(outer);
        final String link = html != null && !html.isEmpty() ? html : asset;
        if (link == null || link.isEmpty()) open.setEnabled(false);
        close.setOnClickListener(v -> d.dismiss());
        open.setOnClickListener(v -> {
            d.dismiss();
            if (link == null || link.isEmpty()) {
                setUpdateState("没有可用的下载地址");
                return;
            }
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)));
                say("已打开下载页: " + link);
                toast("已打开下载页");
            } catch (Throwable t) {
                say("没有可打开链接的应用");
                toast("打开失败");
            }
        });
        setUpdateState("发现新版本 " + tag);
        say("检查更新：发现新版本 " + tag);
    }

    // ---------------- settings page ----------------

    private View buildSettingsPage() {
        ScrollView sc = new ScrollView(this);
        settingsScroll = sc;
        sc.setFillViewport(true);
        sc.setClipToPadding(false);
        sc.setBackgroundColor(ThemeX.PAPER);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), 0, dp(16), dp(20));
        sc.addView(col, new ViewGroup.LayoutParams(-1, -2));

        col.addView(pageHead("SETTINGS", "设置", "保存位置 · 更新 · 仓库 · 关于", null),
                new LinearLayout.LayoutParams(-1, -2));
        col.addView(triStrip(), lp(-1, Math.max(3, dp(3)), 0, 14));

        // // SAVE TO / UPDATE / REPO / ABOUT：一张看板，组间 1px 细线
        LinearLayout card = panel();
        col.addView(card, lp(-1, -2, 0, 12));
        panelHead(card, "SAVE TO", "导出目录");
        LinearLayout dirRow = new LinearLayout(this);
        dirRow.setOrientation(LinearLayout.HORIZONTAL);
        dirRow.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(dirRow, lp(-1, -2, 0, 10));
        dirRow.addView(text("目录", 13, ThemeX.INK2, false), new LinearLayout.LayoutParams(dp(40), -2));
        outDirTv = latin("—", 11f, ThemeX.INK, 400, 112f);
        outDirTv.setSingleLine(true);
        outDirTv.setEllipsize(TextUtils.TruncateAt.END);
        dirRow.addView(outDirTv, new LinearLayout.LayoutParams(0, -2, 1f));
        dirPickBtn = new EfButton(this, "更换", EfButton.SECONDARY, 12.5f, 48);
        dirRow.addView(dirPickBtn, lpm(dp(60), dp(48), 0, 0, 6));
        dirDefaultBtn = new EfButton(this, "默认", EfButton.SECONDARY, 12.5f, 48);
        dirRow.addView(dirDefaultBtn, lpm(dp(60), dp(48), 0, 0, 6));
        dirPickBtn.setOnClickListener(v -> { try { pickExportDir(); } catch (Throwable t) { say("选择目录失败: " + t); } });
        dirDefaultBtn.setOnClickListener(v -> resetExportDir());

        addDivider(card);
        updateVersionTv = panelHead(card, "UPDATE", "检查更新");
        updateVersionTv.setText("0.0.1");
        card.addView(text("当前版本 0.0.1", 12, ThemeX.INK2, false), lp(-1, -2, 0, 8));
        updateStateTv = text("未检查", 11, ThemeX.INK2, false);
        card.addView(updateStateTv, lp(-1, -2, 0, 6));
        updateBtn = new EfButton(this, "检查更新", EfButton.SECONDARY, 13f, 48);
        card.addView(updateBtn, lpm(-1, dp(48), 0, 12, 0));
        updateBtn.setOnClickListener(v -> checkForUpdates());

        addDivider(card);
        panelHead(card, "REPO", "仓库");
        EfRow repoRow = new EfRow(this);
        repoRow.setPadding(dp(8), dp(6), dp(4), dp(6));
        repoRow.setMinimumHeight(dp(48));
        repoLinkTv = text("https://github.com/AethenNet/W.E._PKG", 12, ThemeX.INK, false);
        repoRow.addView(repoLinkTv, new LinearLayout.LayoutParams(0, -2, 1f));
        repoRow.addView(text("↗", 16, ThemeX.INK2, false));
        LinearLayout.LayoutParams repoLp = new LinearLayout.LayoutParams(-1, -2);
        repoLp.topMargin = dp(6);
        card.addView(repoRow, repoLp);
        repoRow.setOnClickListener(v -> openRepo());

        addDivider(card);
        panelHead(card, "ABOUT", "关于");
        card.addView(text("W.E.壁纸工具 0.0.1", 14, ThemeX.INK, true), lp(-1, -2, 0, 8));
        TextView aboutDesc = text("本地解析 .pkg，渲染导出 MP4 / 原图 / 合成图；文件不上传。", 12, ThemeX.INK2, false);
        aboutDesc.setLineSpacing(dp(4), 1f);
        card.addView(aboutDesc, lp(-1, -2, 0, 6));
        aboutVersionTv = latin(getPackageName() + " │ 0.0.1", 10.5f, ThemeX.INK2, 400, 112f);
        card.addView(aboutVersionTv, lp(-1, -2, 0, 8));
        card.addView(text("仓库：AethenNet/W.E._PKG", 11, ThemeX.INK2, false), lp(-1, -2, 0, 4));

        return sc;
    }

    private void refreshHistory() {
        if (historyList == null) return;
        historyList.removeAllViews();
        java.util.List<HistoryStore.Rec> recs = null;
        try {
            recs = HistoryStore.list(this);
        } catch (Throwable t) {
            say("读取历史失败: " + t);
        }
        if (recs == null) recs = new java.util.ArrayList<>();
        final java.util.List<ImageView> thumbs = new java.util.ArrayList<>();
        final java.util.List<HistoryStore.Rec> thumbRecs = new java.util.ArrayList<>();
        int shown = 0;
        for (int i = 0; i < recs.size() && shown < 60; i++) {
            HistoryStore.Rec rec = recs.get(i);
            if (isPendingRec(rec)) continue;
            addHistoryRow(rec, shown, shown > 0, thumbs, thumbRecs);
            shown++;
        }
        if (recs.size() > 60) {
            TextView more = text("仅显示最近 60 条（共 " + recs.size() + " 条）", 10f, ThemeX.INK2, false);
            historyList.addView(more, lpm(-1, -2, 0, 10, 0));
        }
        updateHistoryEmptyAndCount();
        loadHistoryThumbs(thumbs, thumbRecs);
    }

    /** 一条历史记录：可选分隔线 + 行内容，外面套左滑删除容器。 */
    private void addHistoryRow(final HistoryStore.Rec rec, final int index, boolean withRule,
                               java.util.List<ImageView> thumbs, java.util.List<HistoryStore.Rec> thumbRecs) {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        // 实底：静止时完全遮住删除背景层
        content.setBackgroundColor(ThemeX.PAPER);
        if (withRule) content.addView(ruleLine(), new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
        content.addView(historyRecRow(rec, thumbs, thumbRecs), new LinearLayout.LayoutParams(-1, -2));
        SwipeDeleteRow swipe = new SwipeDeleteRow(this);
        swipe.setIndex(index);
        swipe.setTag(rec);
        swipe.setOnSwiped(this::onHistorySwiped);
        swipe.addView(content, new ViewGroup.LayoutParams(-1, -2));
        historyList.addView(swipe, new LinearLayout.LayoutParams(-1, -2));
    }

    private void updateHistoryEmptyAndCount() {
        if (historyList == null) return;
        int shown = 0;
        for (int i = 0; i < historyList.getChildCount(); i++) {
            if (historyList.getChildAt(i) instanceof SwipeDeleteRow) shown++;
        }
        histEmpty.setVisibility(shown == 0 ? View.VISIBLE : View.GONE);
        histCount.setText(shown == 0 ? "" : shown + " 条");
    }

    /** 历史记录行：48dp 缩略图 + 文件名 + kind · 大小 │ 时间 │ 目录。 */
    private View historyRecRow(final HistoryStore.Rec rec, java.util.List<ImageView> thumbs,
                               java.util.List<HistoryStore.Rec> thumbRecs) {
        EfRow card = new EfRow(this);
        card.setPadding(dp(8), dp(10), dp(4), dp(10));
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackground(new EfShape().fill(ThemeX.PAPER).stroke(ThemeX.RULE, Math.max(1f, dp(1)))
                .hatch(true, ThemeX.HATCH_INK, dp(9.2f)));
        card.addView(iv, new LinearLayout.LayoutParams(dp(48), dp(48)));
        thumbs.add(iv);
        thumbRecs.add(rec);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        card.addView(info, lpm(0, -2, 1f, 0, 10));
        TextView t = text(rec.name == null || rec.name.isEmpty() ? "未命名" : rec.name, 13, ThemeX.INK, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        info.addView(t);
        String dir = rec.dirLabel == null || rec.dirLabel.isEmpty() ? "—" : rec.dirLabel;
        String metaLine;
        if (isFolder(rec)) {
            metaLine = "文件夹 · " + Math.max(0, rec.itemCount) + " 项 · " + sizeText(rec.totalBytes)
                    + " │ " + timeText(rec.timeMs) + " │ " + dir;
        } else {
            metaLine = historyKind(rec) + " · " + sizeText(rec.sizeBytes) + " │ "
                    + timeText(rec.timeMs) + " │ " + dir;
        }
        TextView f = latin(metaLine, 10f, ThemeX.INK2, 400, 112f);
        f.setSingleLine(true);
        f.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(f, lp(-1, -2, 0, 3));
        card.addView(text("›", 18, ThemeX.INK2, false));
        card.setOnClickListener(v -> openHistoryRec(rec));
        return card;
    }

    /** 缩略图在后台线程逐张取，失败就保留斜线纹占位。 */
    private void loadHistoryThumbs(final java.util.List<ImageView> views,
                                   final java.util.List<HistoryStore.Rec> recs) {
        if (views.isEmpty()) return;
        final int px = dp(48);
        new Thread(() -> {
            for (int i = 0; i < views.size(); i++) {
                try {
                    android.graphics.Bitmap bmp = HistoryStore.thumb(MainActivity.this, recs.get(i), px);
                    if (bmp != null) {
                        final ImageView iv = views.get(i);
                        final android.graphics.Bitmap b = bmp;
                        h.post(() -> iv.setImageBitmap(b));
                    }
                } catch (Throwable ignored) { }
            }
        }).start();
    }

    private boolean isFolder(HistoryStore.Rec rec) {
        return rec != null && HistoryStore.KIND_FOLDER.equals(rec.kind);
    }

    private String historyKind(HistoryStore.Rec rec) {
        String k = rec.kind;
        if (HistoryStore.KIND_FOLDER.equals(k)) return "文件夹";
        if (HistoryStore.KIND_VIDEO.equals(k)) return "视频";
        if (HistoryStore.KIND_IMAGE.equals(k)) return "图片";
        if (k != null && !k.isEmpty() && !HistoryStore.KIND_FILE.equals(k)) return k;
        String mime = rec.mime == null ? "" : rec.mime.toLowerCase(java.util.Locale.ROOT);
        if (mime.startsWith("video/")) return "视频";
        if (mime.startsWith("image/")) return "图片";
        return "文件";
    }

    private String sizeText(long bytes) {
        if (bytes <= 0) return "—";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1048576) return String.format(java.util.Locale.ROOT, "%.0f KB", Double.valueOf(bytes / 1024.0));
        return String.format(java.util.Locale.ROOT, "%.1f MB", Double.valueOf(bytes / 1048576.0));
    }

    private String timeText(long ms) {
        if (ms <= 0) return "—";
        return new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                .format(new java.util.Date(ms));
    }

    private void openHistoryRec(HistoryStore.Rec rec) {
        if (rec == null) return;
        if (isFolder(rec)) {
            String first = rec.firstUri;
            if (first == null || first.isEmpty()) {
                String ref = rec.folderRef == null || rec.folderRef.isEmpty() ? rec.name : rec.folderRef;
                toast("文件夹：" + (ref == null ? "" : ref));
                return;
            }
            Uri firstUri = Uri.parse(first);
            String mime = null;
            try {
                mime = getContentResolver().getType(firstUri);
            } catch (Throwable ignored) { }
            if (mime == null || mime.isEmpty()) mime = mimeFromName(lastSegmentOf(first));
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(firstUri, mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivity(i);
            } catch (Throwable t) {
                toast("没有可打开此文件的应用");
            }
            return;
        }
        if (rec.uriString == null || rec.uriString.isEmpty()) return;
        String mime = rec.mime;
        if (mime == null || mime.isEmpty()) mime = mimeFromName(rec.name);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.parse(rec.uriString), mime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(i);
        } catch (Throwable t) {
            say("没有可打开此文件的应用");
        }
    }

    private String lastSegmentOf(String uriString) {
        try {
            String s = Uri.parse(uriString).getLastPathSegment();
            return s == null ? uriString : s;
        } catch (Throwable t) {
            return uriString;
        }
    }

    private String mimeFromName(String name) {
        String n = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".webp")) return "image/webp";
        return "*/*";
    }

    private void clearHistory() {
        if (!pendings.isEmpty()) finalizeAll(true);
        try {
            HistoryStore.clear(this);
            say("已清空历史记录（未删除文件）");
        } catch (Throwable t) {
            say("清空历史失败: " + t);
        }
        refreshHistory();
    }

    // ---------------- 左滑删除 / 撤销条（多条堆叠） ----------------

    private static final class Pending {
        HistoryStore.Rec rec;
        long deadline;
        ProgressLine line;
    }

    private LinearLayout buildUndoBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackground(new EfShape().fill(ThemeX.PANEL)
                .stroke(ThemeX.RULE, Math.max(1f, dp(1))).cut(EfShape.CUT_TL, dp(12)));
        bar.setPadding(dp(12), dp(8), dp(12), dp(10));
        return bar;
    }

    private void updateUndoBarLayout() {
        if (undoBar == null || undoLp == null) return;
        int bottom = keyboardUp ? dp(8) : dp(70) + navInsetBottom;
        if (undoLp.bottomMargin != bottom) {
            undoLp.bottomMargin = bottom;
            undoBar.setLayoutParams(undoLp);
        }
        undoBar.setVisibility(!pendings.isEmpty() && !keyboardUp ? View.VISIBLE : View.GONE);
    }

    private boolean isPendingRec(HistoryStore.Rec rec) {
        if (rec == null) return false;
        for (Pending p : pendings) {
            if (p.rec == rec) return true;
            if (p.rec != null && rec.uriString != null && rec.uriString.equals(p.rec.uriString)) return true;
        }
        return false;
    }

    private void onHistorySwiped(SwipeDeleteRow row, int index) {
        if (historyList == null || row == null) return;
        Object tag = row.getTag();
        if (!(tag instanceof HistoryStore.Rec)) {
            historyList.removeView(row);
            updateHistoryEmptyAndCount();
            return;
        }
        HistoryStore.Rec rec = (HistoryStore.Rec) tag;
        historyList.removeView(row);
        Pending p = new Pending();
        p.rec = rec;
        p.deadline = android.os.SystemClock.elapsedRealtime() + 5000L;
        pendings.add(p);
        rebuildUndoBar();
        updateHistoryEmptyAndCount();
        startUndoTick();
        say("已删除（可撤销）：" + (rec.name == null ? "" : rec.name));
    }

    /** 撤销条：纵向堆叠，每行 [文件名] [撤销] + 自己的连续进度线；最多展示 3 行。 */
    private void rebuildUndoBar() {
        if (undoBar == null) return;
        undoBar.removeAllViews();
        for (Pending pending : pendings) pending.line = null;
        int shown = Math.min(pendings.size(), 3);
        for (int i = 0; i < shown; i++) {
            final Pending p = pendings.get(i);
            if (i > 0) {
                undoBar.addView(ruleLine(), new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) rowLp.topMargin = dp(6);
            undoBar.addView(row, rowLp);
            TextView name = text("已删除「" + truncateHistoryName(p.rec.name) + "」", 11.5f, ThemeX.INK, false);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            EfButton undo = new EfButton(this, "撤销", EfButton.SECONDARY, 12f, 48);
            row.addView(undo, lpm(dp(76), dp(48), 0, 0, 8));
            undo.setOnClickListener(v -> undoPending(p));
            ProgressLine line = new ProgressLine(this);
            p.line = line;
            line.setFraction(remainingFraction(p));
            undoBar.addView(line, lpm(-1, dp(4), 0, 5, 0));
        }
        if (pendings.size() > 3) {
            TextView more = text("+" + (pendings.size() - 3) + " 项待撤销", 10f, ThemeX.INK2, false);
            undoBar.addView(more, lpm(-1, -2, 0, 6, 0));
        }
        updateUndoBarLayout();
    }

    private float remainingFraction(Pending p) {
        long remain = p.deadline - android.os.SystemClock.elapsedRealtime();
        return Math.max(0f, Math.min(1f, remain / 5000f));
    }

    private void startUndoTick() {
        h.removeCallbacks(undoTick);
        if (!pendings.isEmpty()) h.postDelayed(undoTick, 33L);
    }

    private void cancelUndoTick() {
        h.removeCallbacks(undoTick);
    }

    /** 一个 Handler tick 驱动全部 pending 的进度；到期的只 finalize 自己。 */
    private void onUndoTick() {
        if (pendings.isEmpty()) return;
        long now = android.os.SystemClock.elapsedRealtime();
        java.util.List<Pending> expired = null;
        for (Pending p : pendings) {
            long remain = p.deadline - now;
            if (remain <= 0L) {
                if (expired == null) expired = new java.util.ArrayList<>();
                expired.add(p);
            } else if (p.line != null) {
                p.line.setFraction(Math.min(1f, remain / 5000f));
            }
        }
        if (expired != null) {
            for (Pending p : expired) finalizeOne(p);
            rebuildUndoBar();
            refreshHistory();
        }
        if (pendings.isEmpty()) {
            cancelUndoTick();
            updateUndoBarLayout();
        } else {
            h.postDelayed(undoTick, 33L);
        }
    }

    /** 只 finalize 一条：移除记录 + 删除文件；UI 由调用方统一刷新。 */
    private void finalizeOne(Pending p) {
        if (p == null) return;
        pendings.remove(p);
        HistoryStore.Rec rec = p.rec;
        if (rec == null) return;
        if (isFolder(rec)) {
            boolean ok = false;
            try {
                ok = HistoryStore.deleteEntry(this, rec);
            } catch (Throwable t) {
                say("文件夹删除失败：" + t);
            }
            try {
                HistoryStore.remove(this, rec);
            } catch (Throwable ignored) { }
            say(ok ? "已删除文件夹：" + rec.name + "（" + HistoryStore.lastDeletedCount + " 项）"
                    : "文件夹删除失败（记录已移除）：" + rec.name + "，已删 " + HistoryStore.lastDeletedCount + " 项");
            return;
        }
        try {
            HistoryStore.remove(this, rec);
            boolean ok = HistoryStore.deleteFile(this, rec);
            say(ok ? "已删除文件：" + rec.name : "文件删除失败（记录已移除）：" + rec.name);
        } catch (Throwable t) {
            say("删除失败: " + t);
        }
    }

    /**
     * 撤销：左滑只移除了 UI 行，记录仍在 history.json 里，所以这里不能 addAt（会重复插入）。
     * 只要把该条从 pending 移除，refreshHistory 就会按 store 现有时间顺序把这一行重新画出来。
     */
    private void undoPending(Pending p) {
        if (p == null || !pendings.contains(p)) return;
        pendings.remove(p);
        HistoryStore.Rec rec = p.rec;
        rebuildUndoBar();
        refreshHistory();
        if (pendings.isEmpty()) cancelUndoTick();
        say("已撤销删除：" + (rec == null || rec.name == null ? "" : rec.name));
    }

    /** 立即确认全部 pending（切 tab / 返回 / 清空 / onDestroy）。 */
    private void finalizeAll(boolean refreshUi) {
        if (pendings.isEmpty()) {
            if (refreshUi) updateUndoBarLayout();
            return;
        }
        cancelUndoTick();
        for (Pending p : new java.util.ArrayList<>(pendings)) finalizeOne(p);
        pendings.clear();
        if (refreshUi) {
            rebuildUndoBar();
            refreshHistory();
        }
        updateUndoBarLayout();
    }

    private String truncateHistoryName(String s) {
        if (s == null || s.isEmpty()) return "未命名";
        return s.length() > 18 ? s.substring(0, 18) + "…" : s;
    }

    // ---------------- sheets (dialogs) ----------------

    private interface OnPick { void onPick(int index); }

    private interface OnText { void onText(String value); }

    /** Build the sheet body: cut top-left panel, eyebrow + bold title; caller adds the rows. */
    private LinearLayout sheetBody(String en, String title) {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackground(new EfShape().fill(ThemeX.PANEL).stroke(ThemeX.RULE, Math.max(1f, dp(1)))
                .cut(EfShape.CUT_TL, dp(26)));
        outer.setPadding(dp(18), dp(16), dp(18), dp(16));
        outer.addView(eyebrow(en));
        TextView t = text(title, 18, ThemeX.INK, true);
        outer.addView(t, lp(-1, -2, 0, 3));
        return outer;
    }

    private Dialog showSheet(LinearLayout outer) {
        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(outer);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.68f);
        }
        d.show();
        if (w != null) {
            w.setLayout(getResources().getDisplayMetrics().widthPixels - dp(32),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        return d;
    }

    private void showPickSheet(String en, String title, String[] items, int checked, final OnPick cb) {
        final LinearLayout outer = sheetBody(en, title);
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int rowH = dp(50);
        for (int i = 0; i < items.length; i++) {
            if (i > 0) list.addView(ruleLine(), new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
            EfRow row = new EfRow(this);
            row.setPadding(dp(8), 0, dp(4), 0);
            row.setMinimumHeight(rowH);
            row.addView(tagView(twoDigits(i + 1), i == checked));
            TextView lab = text(items[i], 13.5f, ThemeX.INK, false);
            lab.setMaxLines(3);
            list.addView(row, new LinearLayout.LayoutParams(-1, -2));
            row.addView(lab, lpm(0, -2, 1f, 0, 10));
            final int idx = i;
            row.setOnClickListener(v -> { d.dismiss(); cb.onPick(idx); });
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(list, new ViewGroup.LayoutParams(-1, -2));
        int listH = Math.min(items.length * (rowH + Math.max(1, dp(1))), dp(330));
        outer.addView(sv, lpm(-1, listH, 0, 14, 0));
        EfButton cancel = new EfButton(this, "取消", EfButton.SECONDARY, 14f, 48);
        cancel.setOnClickListener(v -> d.dismiss());
        outer.addView(cancel, lpm(-1, dp(48), 0, 14, 0));
        d.setContentView(outer);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.68f);
        }
        d.show();
        if (w != null) {
            w.setLayout(getResources().getDisplayMetrics().widthPixels - dp(32),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void showInputSheet(String en, String title, String initial, String hint, final OnText cb) {
        final LinearLayout outer = sheetBody(en, title);
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final EditText input = editField(hint);
        input.setText(initial == null ? "" : initial);
        input.setSelection(input.getText().length());
        outer.addView(input, lpm(-1, dp(48), 0, 14, 0));
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        final EfButton cancel = new EfButton(this, "取消", EfButton.SECONDARY, 14f, 48);
        final EfButton ok = new EfButton(this, "确定", EfButton.PRIMARY, 14f, 48);
        btns.addView(cancel, new LinearLayout.LayoutParams(0, dp(48), 1f));
        btns.addView(ok, lpm(0, dp(48), 1f, 0, 10));
        outer.addView(btns, lpm(-1, dp(48), 0, 14, 0));
        cancel.setOnClickListener(v -> d.dismiss());
        ok.setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            d.dismiss();
            cb.onText(value);
        });
        d.setContentView(outer);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.68f);
        }
        d.show();
        if (w != null) {
            w.setLayout(getResources().getDisplayMetrics().widthPixels - dp(32),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private EditText editField(String hint) {
        EditText e = new EditText(this);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        e.setTextColor(ThemeX.INK);
        e.setHintTextColor(ThemeX.INK2);
        e.setHint(hint == null ? "" : hint);
        e.setSingleLine(true);
        e.setBackground(new EfShape().fill(ThemeX.PAPER).stroke(ThemeX.RULE, Math.max(1f, dp(1))));
        e.setPadding(dp(10), dp(8), dp(10), dp(8));
        e.setIncludeFontPadding(false);
        return e;
    }

    private void showActionDialog() {
        if (actionOpts.size() <= 1) return;
        final String[] items = new String[actionOpts.size() + 1];
        items[0] = "全部动作（按顺序串接）";
        for (int i = 0; i < actionOpts.size(); i++) {
            String value = actionOpts.get(i)[0];
            String label = actionOpts.get(i)[1];
            items[i + 1] = label.equals(value) ? label : label + "（" + value + "）";
        }
        showPickSheet("ACTIONS", "选择要导出的动作", items, actionSel + 1, new OnPick() {
            @Override public void onPick(int which) {
                actionSel = which - 1;
                updateActionTv();
                updateOut();
            }
        });
    }

    private void updateActionTv() {
        if (actionValueTv == null) return;
        if (actionOpts.size() <= 1 || actionSel < 0) {
            actionValueTv.setText("全部动作" + (actionOpts.size() > 1 ? "（" + actionOpts.size() + " 个）" : ""));
        } else {
            String[] o = actionOpts.get(actionSel);
            actionValueTv.setText(o[1].equals(o[0]) ? o[1] : o[1] + "（" + o[0] + "）");
        }
        if (actionRow != null) actionRow.setVisibility(actionOpts.size() > 1 ? View.VISIBLE : View.GONE);
    }

    private String readProjectTitle(Pkg pkg, String projectJson) {
        try {
            String proj = projectJson != null ? projectJson : pkg.readText("project.json");
            if (proj == null) return "";
            org.json.JSONObject j = new org.json.JSONObject(proj);
            return j.optString("title", "");
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** project.json defaults: {title, author, description, general.properties.action.value}. */
    private String[] projectDefaults() {
        String[] out = {"", "", "", ""};
        try {
            String proj = projectJson != null ? projectJson : (pkg == null ? null : pkg.readText("project.json"));
            if (proj == null) return out;
            org.json.JSONObject j = new org.json.JSONObject(proj);
            out[0] = j.optString("title", "").trim();
            out[1] = j.optString("author", "").trim();
            out[2] = j.optString("description", "").replace('\n', ' ').replace('\r', ' ').trim();
            org.json.JSONObject g = j.optJSONObject("general");
            org.json.JSONObject props = g == null ? null : g.optJSONObject("properties");
            org.json.JSONObject action = props == null ? null : props.optJSONObject("action");
            if (action != null) out[3] = action.optString("value", "");
        } catch (Throwable ignored) { }
        return out;
    }

    /**
     * Apply project.json metadata defaults. force=true on a package load (reset everything,
     * falling back to the package name for a missing title); force=false only fills empty fields
     * so a project.json picked separately cannot wipe what the user typed.
     */
    private void applyMetaDefaults(String[] def, boolean force) {
        String title = def[0] == null || def[0].isEmpty() ? pkgName : def[0];
        String author = def[1] == null ? "" : def[1];
        String comment = def[2] == null ? "" : def[2];
        if (metaTitle != null && (force || metaTitle.getText().length() == 0)) setMetaText(metaTitle, title);
        if (metaAuthor != null && (force || metaAuthor.getText().length() == 0)) setMetaText(metaAuthor, author);
        if (metaComment != null && (force || metaComment.getText().length() == 0)) setMetaText(metaComment, comment);
    }

    private void setMetaText(EditText e, String value) {
        if (e == null) return;
        e.setText(value);
        e.clearFocus();
        e.setSelected(false);
    }

    /** 输出文件名前缀：元数据「标题」（trim）→ 包名；非法文件名字符换 _，截断 48 字符。 */
    private String outputBase() {
        String title = metaTitle == null ? "" : metaTitle.getText().toString().trim();
        if (title.isEmpty()) title = pkgName == null ? "" : pkgName.trim();
        if (title.isEmpty()) title = "wallpaper";
        StringBuilder b = new StringBuilder(title.length());
        for (int i = 0; i < title.length(); i++) {
            char ch = title.charAt(i);
            if (ch == '\\' || ch == '/' || ch == ':' || ch == '*' || ch == '?'
                    || ch == '"' || ch == '<' || ch == '>' || ch == '|') {
                b.append('_');
            } else {
                b.append(ch);
            }
        }
        String out = b.toString().trim();
        if (out.isEmpty()) out = "wallpaper";
        if (out.length() > 48) out = out.substring(0, 48);
        return out;
    }

    private String metaValueOrNil(EditText e) {
        if (e == null) return null;
        String s = e.getText().toString().trim();
        return s.isEmpty() ? null : s;
    }

    /** Select the action whose value matches project.json, falling back to the first action. */
    private void applyActionDefault(String value) {
        if (actionOpts.size() <= 1) {
            actionSel = -1;
            return;
        }
        int found = -1;
        if (value != null && !value.isEmpty()) {
            for (int i = 0; i < actionOpts.size(); i++) {
                if (value.equals(actionOpts.get(i)[0])) {
                    found = i;
                    break;
                }
            }
        }
        actionSel = found >= 0 ? found : 0;
    }

    private void rebuildProps() {
        if (propsBody == null) return;
        propsBody.removeAllViews();
        if (props.isEmpty() || !"场景壁纸".equals(fileType)) {
            propsCard.setVisibility(View.GONE);
            if (propsCountTv != null) propsCountTv.setText("");
            return;
        }
        propsCard.setVisibility(View.VISIBLE);
        if (propsCountTv != null) propsCountTv.setText(props.size() + " 项");
        for (int i = 0; i < props.size(); i++) {
            if (i > 0) propsBody.addView(ruleLine(), new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
            final WeProps.Prop p = props.get(i);
            EfRow row = new EfRow(this);
            row.setPadding(dp(8), 0, dp(4), 0);
            row.setMinimumHeight(dp(48));
            TextView lab = text(p.label == null || p.label.isEmpty() ? p.name : p.label, 13, ThemeX.INK, false);
            lab.setSingleLine(true);
            lab.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(lab, new LinearLayout.LayoutParams(0, -2, 1f));
            final TextView val = latin(propDisplay(p), 12f, ThemeX.INK2, 500, 112f);
            val.setSingleLine(true);
            val.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(val, lpm(-2, -2, 0, 0, 10));
            row.addView(text("›", 17, ThemeX.INK2, false));
            row.setOnClickListener(v -> showPropDialog(p, val));
            propsBody.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private String propDisplay(WeProps.Prop p) {
        String v = propValues.get(p.name);
        if (v == null) v = "";
        for (String[] o : p.options) {
            if (o[0].equals(v)) return o[1];
        }
        if ("bool".equalsIgnoreCase(p.type)) return "true".equalsIgnoreCase(v) ? "开" : "关";
        return v;
    }

    private void showPropDialog(final WeProps.Prop p, final TextView valView) {
        if (!p.options.isEmpty()) {
            final String[] items = new String[p.options.size()];
            int checked = -1;
            for (int i = 0; i < p.options.size(); i++) {
                String oValue = p.options.get(i)[0];
                String oLabel = p.options.get(i)[1];
                items[i] = oLabel.equals(oValue) ? oLabel : oLabel + "（" + oValue + "）";
                if (oValue.equals(propValues.get(p.name))) checked = i;
            }
            showPickSheet("PROPERTY", p.label, items, checked, new OnPick() {
                @Override public void onPick(int which) {
                    propValues.put(p.name, p.options.get(which)[0]);
                    valView.setText(propDisplay(p));
                    updateOut();
                }
            });
            return;
        }
        if ("bool".equalsIgnoreCase(p.type)) {
            int checked = "true".equalsIgnoreCase(propValues.get(p.name)) ? 0 : 1;
            showPickSheet("PROPERTY", p.label, new String[]{"开", "关"}, checked, new OnPick() {
                @Override public void onPick(int which) {
                    propValues.put(p.name, which == 0 ? "true" : "false");
                    valView.setText(propDisplay(p));
                    updateOut();
                }
            });
            return;
        }
        showInputSheet("PROPERTY", p.label, propValues.get(p.name), "输入值", new OnText() {
            @Override public void onText(String value) {
                propValues.put(p.name, value);
                valView.setText(propDisplay(p));
                updateOut();
            }
        });
    }

    private EditText addMetaField(LinearLayout card, String label, String hint) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = dp(11);
        card.addView(row, rlp);
        row.addView(text(label, 13, ThemeX.INK2, false), new LinearLayout.LayoutParams(dp(54), -2));
        EditText e = editField(hint);
        row.addView(e, new LinearLayout.LayoutParams(0, dp(42), 1f));
        e.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) scheduleEnsureFocusedVisible(e);
        });
        return e;
    }

    private String osDisplay() {
        if (osMode == 0) return "清除（去掉 Google Android 标记）";
        if (osMode == 1) return "保持默认";
        if (osMode == -1) return osCustom.isEmpty() ? "自定义…" : osCustom;
        int i = osMode - 2;
        return i >= 0 && i < OS_PRESETS.length ? OS_PRESETS[i] : "清除";
    }

    private void showOsDialog() {
        String[] items = new String[2 + OS_PRESETS.length + 1];
        items[0] = "清除（推荐：去掉 Google Android 标记）";
        items[1] = "保持默认（不改）";
        for (int i = 0; i < OS_PRESETS.length; i++) items[2 + i] = OS_PRESETS[i];
        items[2 + OS_PRESETS.length] = "自定义…";
        int checked = osMode == 0 ? 0 : osMode == 1 ? 1 : osMode >= 2 ? osMode : 2 + OS_PRESETS.length;
        showPickSheet("OS NAME", "系统名（Writing operating system）", items, checked, new OnPick() {
            @Override public void onPick(int which) {
                if (which == 0) {
                    osMode = 0;
                } else if (which == 1) {
                    osMode = 1;
                } else if (which < 2 + OS_PRESETS.length) {
                    osMode = which;
                } else {
                    showInputSheet("OS NAME", "自定义系统名", osCustom, "例如 Android 16", new OnText() {
                        @Override public void onText(String value) {
                            osCustom = value;
                            osMode = osCustom.isEmpty() ? 0 : -1;
                            osValueTv.setText(osDisplay());
                        }
                    });
                    return;
                }
                osValueTv.setText(osDisplay());
            }
        });
    }

    // ---------------- picking ----------------

    private void pickFile() {
        if (busy) { say("请等待当前任务结束"); return; }
        importScrollY = exportScroll == null ? -1 : exportScroll.getScrollY();
        importStartedAt = android.os.SystemClock.uptimeMillis();
        importPending = importScrollY >= 0;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, REQ_PICK);
    }

    private void pickJson() {
        importScrollY = exportScroll == null ? -1 : exportScroll.getScrollY();
        importStartedAt = android.os.SystemClock.uptimeMillis();
        importPending = importScrollY >= 0;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/json");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
        startActivityForResult(i, REQ_PICK + 1);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) {
            importPending = false;
            importScrollY = -1;
            return;
        }
        try {
            if (req == REQ_TREE) {
                Uri tree = data.getData();
                if (tree == null) return;
                try {
                    getContentResolver().takePersistableUriPermission(tree,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                } catch (Throwable t) {
                    say("目录授权失败: " + t);
                }
                Out.setCustomTree(this, tree);
                refreshOutDir();
                say("导出目录已切换: " + Out.targetLabel(this));
                return;
            }
            if (req == REQ_PICK + 1) {
                Uri u = data.getData();
                if (u != null) projectJson = readText(u);
                say("已载入 project.json");
                if (pkg != null) {
                    actionOpts = ExportJob.actionOptions(pkg, projectJson);
                    String[] def = projectDefaults();
                    applyActionDefault(def[3]);
                    applyMetaDefaults(def, false);
                }
                refreshInfo();
                return;
            }
            java.util.ArrayList<Uri> uris = new java.util.ArrayList<>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++)
                    uris.add(data.getClipData().getItemAt(i).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            // 多选现在全部保留：.json 进 projectJson，其余按顺序作为包处理（1 个 = 单包，多个 = 批量）
            java.util.ArrayList<Uri> pkgUris = new java.util.ArrayList<>();
            java.util.ArrayList<String> pkgNames = new java.util.ArrayList<>();
            for (Uri u : uris) {
                String name = displayName(u);
                if (name != null && name.toLowerCase().endsWith(".json")) {
                    projectJson = readText(u);
                    say("同时载入 project.json: " + name);
                } else {
                    pkgUris.add(u);
                    pkgNames.add(name == null ? "wallpaper.pkg" : name);
                }
            }
            if (pkgUris.isEmpty()) { say("没有找到 .pkg 封包"); return; }
            final java.util.ArrayList<java.io.File> files = new java.util.ArrayList<>();
            for (int i = 0; i < pkgUris.size(); i++) {
                java.io.File f = Out.cache(this, pkgUris.size() == 1 ? "input.pkg" : "input_" + i + ".pkg");
                copyUri(pkgUris.get(i), f);
                files.add(f);
            }
            if (pkgUris.size() == 1) {
                pkgName = baseName(pkgNames.get(0));
                final String fn = pkgNames.get(0);
                new Thread(() -> loadPkg(files.get(0), fn)).start();
            } else {
                say("准备批量载入 " + pkgUris.size() + " 个包…");
                new Thread(() -> loadBatch(files, pkgNames)).start();
            }
        } catch (Throwable t) {
            say("选择失败: " + t);
        }
    }

    private void copyUri(Uri src, java.io.File dst) throws java.io.IOException {
        java.io.InputStream is = getContentResolver().openInputStream(src);
        if (is == null) throw new java.io.IOException("无法读取所选文件");
        java.io.FileOutputStream os = new java.io.FileOutputStream(dst);
        try {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
        } finally {
            try { is.close(); } catch (Throwable ignored) { }
            try { os.close(); } catch (Throwable ignored) { }
        }
    }

    private String baseName(String fileName) {
        if (fileName == null || fileName.isEmpty()) return "wallpaper";
        return fileName.replaceAll("\\.[^.]+$", "");
    }

    private String readText(Uri u) throws java.io.IOException {
        java.io.InputStream is = getContentResolver().openInputStream(u);
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return new String(bo.toByteArray(), "UTF-8");
    }

    private String displayName(Uri u) {
        try {
            android.database.Cursor c = getContentResolver().query(u, new String[]{"_display_name"}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) return c.getString(0);
                } finally { c.close(); }
            }
        } catch (Throwable ignored) { }
        return u.getLastPathSegment();
    }

    private void loadPkg(java.io.File f, String fileName) {
        busy = true;
        h.post(this::syncBusy);
        try {
            closeAll();
            pkgName = baseName(fileName);
            applyOpenedPkg(Pkg.open(f), fileName);
        } catch (Throwable t) {
            say("解析失败: " + t);
            fileType = "无法识别";
        } finally {
            busy = false;
            h.post(this::refreshInfo);
        }
    }

    /** 一次载入多个包：batchPkgs 保存全部已打开的包，界面当前显示第一个。 */
    private void loadBatch(final java.util.List<java.io.File> files, final java.util.List<String> names) {
        busy = true;
        h.post(this::syncBusy);
        try {
            closeAll();
            for (int i = 0; i < files.size(); i++) {
                try {
                    batchPkgs.add(Pkg.open(files.get(i)));
                    batchNames.add(baseName(names.get(i)));
                } catch (Throwable t) {
                    say("打开失败 " + names.get(i) + ": " + t);
                }
            }
            if (batchPkgs.isEmpty()) {
                say("没有可用的包");
                return;
            }
            pkgName = batchNames.get(0);
            say("批量载入 " + batchPkgs.size() + " 个包");
            applyOpenedPkg(batchPkgs.get(0), names.get(0));
        } catch (Throwable t) {
            say("批量载入失败: " + t);
            fileType = "无法识别";
        } finally {
            busy = false;
            h.post(this::refreshInfo);
        }
    }

    /** 关闭当前包以及批量列表里的所有包（换包/退出时调用）。 */
    private void closeAll() {
        java.util.LinkedHashSet<Pkg> all = new java.util.LinkedHashSet<>();
        if (pkg != null) all.add(pkg);
        all.addAll(batchPkgs);
        for (Pkg p : all) {
            try { p.close(); } catch (Throwable ignored) { }
        }
        pkg = null;
        batchPkgs.clear();
        batchNames.clear();
        fileType = "";
        musicName = null;
        actionCount = 1;
        designW = 0;
        designH = 0;
        actionOpts = new java.util.ArrayList<>();
        actionSel = -1;
        props = new java.util.ArrayList<>();
        propValues.clear();
        contentItems = new java.util.ArrayList<>();
        if (contentBody != null) h.post(this::rebuildContent);
    }

    /** 把已打开的包解析成界面状态（单包与批量共用，调用线程必须在后台）。 */
    private void applyOpenedPkg(Pkg opened, String fileName) throws Throwable {
        pkg = opened;
        boolean hasScene = opened.find("scene.json") != null;
        boolean hasMp4 = opened.findSuffix(".mp4") != null;
        if (hasScene) {
            fileType = "场景壁纸";
            Renderer r = Renderer.load(opened, projectJson, null);
            designW = r.width();
            designH = r.height();
            actionCount = Math.max(1, r.actionCount());
        } else if (hasMp4) {
            fileType = "视频壁纸";
        } else {
            fileType = "图片/未知";
        }
        exportType = -1;
        musicName = ExportJob.musicName(opened, projectJson);
        actionOpts = ExportJob.actionOptions(opened, projectJson);
        // Defaults come from project.json and are refreshed on every package load;
        // edits the user makes afterwards stay until the next load.
        final String[] def = projectDefaults();
        projectTitle = def[0];
        h.post(() -> {
            applyActionDefault(def[3]);
            applyMetaDefaults(def, true);
        });
        props = WeProps.parse(opened, projectJson);
        propValues.clear();
        for (WeProps.Prop p : props) propValues.put(p.name, p.value == null ? "" : p.value);
        try {
            contentItems = ExtractTasks.scanItems(opened);
        } catch (Throwable t) {
            contentItems = new java.util.ArrayList<>();
        }
        if (contentItems == null) contentItems = new java.util.ArrayList<>();
        h.post(this::rebuildContent);
        say("已载入 " + fileName);
        say("封包 " + opened.magic() + " · 条目 " + opened.count() + " · 类型 " + fileType);
        if (designW > 0) say("画布 " + designW + "x" + designH + " · 动作 " + actionCount);
        if (musicName != null) say("默认音乐: " + musicName);
        if (!hasScene && hasMp4) say("提示：视频包可直接用包内 mp4，不必转换");
    }

    private void refreshInfo() {
        if (importPending) scheduleImportScrollRestore();
        if (pkg == null) {
            fileTitle.setText("还没有选择壁纸包");
            fileMeta.setText("—");
            if (fileTypeTv != null) fileTypeTv.setText("—");
            if (batchCard != null) batchCard.setVisibility(View.GONE);
            if (contentCard != null) contentCard.setVisibility(View.GONE);
            rebuildProps();
            applyModeVisibility();
            return;
        }
        if (batchPkgs.size() > 1) {
            fileTitle.setText("已载入 " + batchPkgs.size() + " 个包（当前：" + pkgName + "）");
        } else {
            fileTitle.setText(pkgName);
        }
        fileMeta.setText(pkg.magic() + " │ " + pkg.count() + " 条目 │ "
                + (projectJson != null ? "project.json 已载入" : "无 project.json"));
        if (fileTypeTv != null) fileTypeTv.setText(fileType);
        chipRow.removeAllViews();
        addChip("类型 " + fileType);
        if (actionCount > 1) addChip("动作 " + actionCount);
        if (musicName != null) addChip("音乐 " + musicName);
        if (batchPkgs.size() > 1) addChip("批量 " + batchPkgs.size());
        if (batchCard != null) batchCard.setVisibility(batchPkgs.size() > 1 ? View.VISIBLE : View.GONE);
        if (batchFieldTv != null) batchFieldTv.setText(batchPkgs.size() > 1 ? batchPkgs.size() + " 个包" : "");
        musicTv.setText(musicName == null ? "" : "默认音乐 " + musicName);
        musicTv.setVisibility(musicName == null ? View.GONE : View.VISIBLE);
        playBtn.setAlpha(playBtn.isEnabled() ? 1f : 0.45f);
        rebuildProps();
        updateActionTv();
        updateOut();
        syncBusy();
        applyModeVisibility();
        statusTv.setText("就绪");
        logView.setText(log.toString());
        updateLogCount();
    }

    private void addChip(String s) {
        TextView chip = chipView(s);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.rightMargin = dp(6);
        clp.topMargin = dp(4);
        chipRow.addView(chip, clp);
    }

    /** // OUTPUT 摘要：跟随导出类型，切换类型后立即刷新。 */
    private void updateOut() {
        if (outTv == null) return;
        int typeIndex = indexOfType(exportType);
        String typeName = typeIndex >= 0 && typeIndex < typeLabels.length ? typeLabels[typeIndex] : "";
        String body;
        switch (exportType) {
            case TYPE_SCENE_MP4: {
                int w = 0, h = 0;
                if (designW > 0) {
                    switch (resMode) {
                        case 1: w = 3840; h = 2160; break;
                        case 2: w = 2560; h = 1440; break;
                        case 3: w = 1920; h = 1080; break;
                        case 4: w = 1280; h = 720; break;
                        default: w = designW; h = designH;
                    }
                }
                String act = (actionSel >= 0 && actionSel < actionOpts.size())
                        ? "动作 " + actionOpts.get(actionSel)[1]
                        : ("全部动作" + (actionOpts.size() > 1 ? "×" + actionOpts.size() : ""));
                body = (w > 0 ? w + "x" + h : "—") + " │ " + fps + "fps │ "
                        + loops + "x 循环 │ " + act + " │ " + (audio ? "AAC" : "无音轨");
                break;
            }
            case TYPE_VIDEO_MP4:
                body = "包内视频 MP4 │ 原样导出｜可写入元数据";
                break;
            case TYPE_MEDIA:
                body = "包内媒体 │ 原样导出";
                break;
            case TYPE_COMPOSITE:
                body = "合成整图 │ 最长边 3840px │ 文字" + (hideText ? "隐藏" : "显示");
                break;
            case TYPE_ORIGINAL:
                body = "原图 PNG │ " + contentItems.size() + " 项";
                break;
            case TYPE_UNPACK:
                body = "解包 │ " + (pkg == null ? 0 : pkg.count()) + " 个条目";
                break;
            default:
                body = "未选择导出类型";
                break;
        }
        outTv.setText((typeName.isEmpty() ? "" : typeName + " │ ") + body);
    }

    // ---------------- tasks ----------------

    private ExportJob.Options options() {
        ExportJob.Options o = new ExportJob.Options();
        o.fps = fps;
        o.loops = loops;
        o.audio = audio;
        o.actionValue = (actionSel >= 0 && actionSel < actionOpts.size()) ? actionOpts.get(actionSel)[0] : null;
        o.userProps = new java.util.LinkedHashMap<>(propValues);
        o.hideText = hideText;
        o.metaTitle = metaTitle == null ? null : metaTitle.getText().toString().trim();
        o.metaAuthor = metaAuthor == null ? null : metaAuthor.getText().toString().trim();
        o.metaComment = metaComment == null ? null : metaComment.getText().toString().trim();
        if (osMode == 0) { o.metaClearAndroid = true; o.metaOsVersion = null; }
        else if (osMode == 1) { o.metaClearAndroid = false; o.metaOsVersion = null; }
        else if (osMode == -1) { o.metaClearAndroid = false; o.metaOsVersion = osCustom; }
        else { o.metaClearAndroid = false; o.metaOsVersion = OS_PRESETS[osMode - 2]; }
        switch (resMode) {
            case 1: o.outW = 3840; o.outH = 2160; break;
            case 2: o.outW = 2560; o.outH = 1440; break;
            case 3: o.outW = 1920; o.outH = 1080; break;
            case 4: o.outW = 1280; o.outH = 720; break;
            default: break;
        }
        return o;
    }

    private void doExport() {
        if (pkg == null) return;
        busy = true;
        stopFlag = false;
        h.post(() -> { syncBusy(); say("开始导出…"); setProgress(0, "准备中"); });
        try {
            java.io.File out = ExportJob.run(this, pkg, projectJson, options(), this);
            String name = outputBase() + "_" + Out.stamp() + ".mp4";
            Out.copyIn(this, out, null, name, "video/mp4");
            say("已保存 " + Out.targetLabel(this) + "/" + name);
            h.post(() -> { playBtn.setEnabled(true); playBtn.setAlpha(1f); setProgress(100, "完成"); });
            h.postDelayed(this::findLastVideo, 600);
        } catch (InterruptedException e) {
            say("已停止");
            h.post(() -> setProgress(0, "已停止"));
        } catch (Throwable t) {
            say("导出失败: " + t);
            h.post(() -> setProgress(0, "失败"));
        } finally {
            busy = false;
            h.post(this::syncBusy);
        }
    }

    private void findLastVideo() {
        // 自定义目录 / 统一历史：最新一条视频记录
        try {
            java.util.List<HistoryStore.Rec> recs = HistoryStore.list(this);
            if (recs != null) {
                for (HistoryStore.Rec rec : recs) {
                    if (HistoryStore.KIND_VIDEO.equals(rec.kind) && rec.uriString != null) {
                        lastVideoUri = Uri.parse(rec.uriString);
                        return;
                    }
                }
            }
        } catch (Throwable ignored) { }
        try {
            android.database.Cursor c = getContentResolver().query(DOWNLOAD_URI,
                    new String[]{"_id"}, "relative_path LIKE ? AND _display_name LIKE ?",
                    new String[]{"Download/WE_pkg%", outputBase() + "%"}, "date_added DESC");
            if (c != null) {
                try {
                    if (c.moveToNext()) {
                        lastVideoUri = android.content.ContentUris.withAppendedId(DOWNLOAD_URI, c.getLong(0));
                    }
                } finally { c.close(); }
            }
        } catch (Throwable ignored) { }
    }

    private void doUnpack() {
        if (pkg == null) return;
        busy = true;
        stopFlag = false;
        h.post(() -> { syncBusy(); say("开始解包…"); });
        final String dir = outputBase() + "_解包";
        final int[] count = {0};
        final long[] bytes = {0L};
        final Uri[] firstMedia = {null};
        boolean begun = false;
        try {
            Out.beginFolder(this, dir);
            begun = true;
            unpackIntoDir(pkg, dir, count, bytes, firstMedia);
            say("解包完成 " + count[0] + " 个 → " + Out.targetLabel(this) + "/" + dir);
            h.post(() -> setProgress(100, "完成"));
        } catch (InterruptedException e) {
            say("已停止（已写 " + count[0] + " 个）");
        } catch (Throwable t) {
            say("解包失败: " + t);
        } finally {
            if (begun) {
                // 停止/失败也记录已写部分；一个文件夹只记一条历史
                Out.finishFolder(this, dir, count[0], bytes[0], firstMedia[0]);
            }
            busy = false;
            h.post(this::syncBusy);
        }
    }

    private boolean isMediaFileName(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(java.util.Locale.ROOT);
        return n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg")
                || n.endsWith(".webp") || n.endsWith(".gif")
                || n.endsWith(".mp4") || n.endsWith(".webm")
                || n.endsWith(".mov") || n.endsWith(".mkv");
    }

    /** 把一个包的全部条目解到 &lt;base&gt;_解包/（单包与批量共用）。 */
    /**
     * 把一个包解到指定目录，累计成功数/总字节/首个图片或视频 Uri（调用方负责 beginFolder/finishFolder）。
     * 单个文件写入失败只记日志继续。
     */
    private void unpackIntoDir(Pkg p, String dir, int[] count, long[] bytes, Uri[] firstMedia) throws Throwable {
        for (Pkg.Entry e : p.entries()) {
            if (stopFlag) throw new InterruptedException("用户停止");
            byte[] data = p.read(e);
            if (data == null) continue;
            String path = e.path;
            int slash = path.lastIndexOf('/');
            String sub = slash < 0 ? dir : dir + "/" + path.substring(0, slash);
            String fileName = slash < 0 ? path : path.substring(slash + 1);
            Uri u = Out.insert(this, sub, fileName, "application/octet-stream");
            if (u == null) continue;
            try {
                java.io.OutputStream os = getContentResolver().openOutputStream(u);
                os.write(data);
                os.close();
                Out.finish(this, u);
                count[0]++;
                bytes[0] += data.length;
                if (firstMedia[0] == null && isMediaFileName(fileName)) firstMedia[0] = u;
            } catch (Throwable t) {
                say("写入失败: " + fileName + " · " + t);
            }
        }
    }

    private void doExtractMedia() {
        if (pkg == null) return;
        busy = true;
        stopFlag = false;
        h.post(() -> { syncBusy(); say("导出包内媒体…"); });
        try {
            // ExtractTasks.exportAllMedia：排除 preview，整批只记一条「<base>_媒体」folder 历史
            int n = ExtractTasks.exportAllMedia(this, pkg, outputBase(), this);
            say(n == 0 ? "包内没有可导出的 mp4/png/jpg" : "包内媒体导出完成 " + n + " 个文件");
            h.post(() -> setProgress(100, "完成"));
        } catch (Throwable t) {
            say("导出媒体失败: " + t);
        } finally {
            busy = false;
            h.post(this::syncBusy);
        }
    }

    /**
     * 视频壁纸主按钮：导出包内视频 MP4，文件名用 outputBase()；
     * 若填了标题/作者/备注或设置了系统名，先落 cache 临时文件、用 Mp4Meta 改写元数据再写入导出目录。
     */
    private void doExportBundledVideo() {
        if (pkg == null) return;
        busy = true;
        stopFlag = false;
        h.post(() -> { syncBusy(); say("导出包内视频 MP4…"); });
        try {
            Pkg.Entry video = null;
            for (Pkg.Entry e : pkg.entries()) {
                String path = e.path == null ? "" : e.path.toLowerCase();
                if (path.endsWith(".mp4") && !path.contains("preview")) {
                    video = e;
                    break;
                }
            }
            if (video == null) {
                say("包里没有可导出的视频");
                return;
            }
            byte[] data = pkg.read(video);
            if (data == null) {
                say("读取包内视频失败");
                return;
            }
            java.io.File tmp = Out.cache(this, "bundled_video.mp4");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp);
            try {
                fos.write(data);
            } finally {
                fos.close();
            }
            data = null;
            String title = metaValueOrNil(metaTitle);
            String author = metaValueOrNil(metaAuthor);
            String comment = metaValueOrNil(metaComment);
            boolean writeOs = osMode != 1;
            boolean needMeta = title != null || author != null || comment != null || writeOs;
            boolean wroteMeta = false;
            if (needMeta) {
                Mp4Meta.Options mo = new Mp4Meta.Options();
                mo.clearAndroid = osMode == 0;
                if (osMode >= 2) mo.osVersion = OS_PRESETS[osMode - 2];
                else if (osMode == -1) mo.osVersion = osCustom;
                else mo.osVersion = null;
                mo.title = title;
                mo.author = author;
                mo.comment = comment;
                wroteMeta = Mp4Meta.rewrite(tmp, mo);
                say(wroteMeta ? "已写入元数据" : "元数据写入失败，已保留原始视频");
            }
            String name = outputBase() + "_" + Out.stamp() + ".mp4";
            Out.copyIn(this, tmp, null, name, "video/mp4");
            say("已保存 " + Out.targetLabel(this) + "/" + name + (wroteMeta ? "（含元数据）" : ""));
            h.post(() -> setProgress(100, "完成"));
            h.post(() -> { playBtn.setEnabled(true); playBtn.setAlpha(1f); });
            h.postDelayed(this::findLastVideo, 600);
        } catch (Throwable t) {
            say("导出包内视频失败: " + t);
        } finally {
            busy = false;
            h.post(this::syncBusy);
        }
    }

    private ExtractTasks.Callback extractCb() { return this; }

    private void doExportOriginals() {
        if (pkg == null) return;
        busy = true;
        stopFlag = false;
        h.post(() -> { syncBusy(); say("导出原图（materials 贴图 → PNG）…"); });
        try {
            int n = ExtractTasks.exportOriginalImages(this, pkg, outputBase(), this);
            say("原图导出完成 " + n + " 张 → " + Out.targetLabel(this) + "/" + outputBase() + "_原图");
            h.post(() -> setProgress(100, "完成"));
        } catch (Throwable t) {
            say("原图导出失败: " + t);
        } finally {
            busy = false;
            h.post(this::syncBusy);
        }
    }

    private void doExportComposite() {
        if (pkg == null) return;
        busy = true;
        stopFlag = false;
        h.post(() -> { syncBusy(); say("合成场景整图…"); });
        try {
            int n = ExtractTasks.exportCompositeImage(this, pkg, projectJson,
                    new java.util.LinkedHashMap<String, String>(propValues), hideText, outputBase(), this);
            say("合成整图完成 " + n + " 张");
            h.post(() -> setProgress(100, "完成"));
        } catch (Throwable t) {
            say("合成整图失败: " + t);
        } finally {
            busy = false;
            h.post(this::syncBusy);
        }
    }

    private void doPreview() {
        if (pkg == null) return;
        busy = true;
        h.post(() -> { syncBusy(); say("渲染预览帧…"); });
        try {
            String previewAction = (actionSel >= 0 && actionSel < actionOpts.size()) ? actionOpts.get(actionSel)[0] : null;
            Renderer r = ExportJob.loadRenderer(pkg, projectJson, previewAction, propValues);
            int w = designW > 0 ? designW : r.width();
            int hh = designH > 0 ? designH : r.height();
            int outW = Math.min(1920, w);
            int outH = (int) ((long) hh * outW / w) & ~1;
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(outW, outH, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(bmp);
            BitmapCache cache = new BitmapCache(pkg, 256L * 1024 * 1024);
            PlanDrawer drawer = new PlanDrawer(pkg, cache);
            drawer.setHideText(hideText);
            FramePlan plan = new FramePlan();
            r.plan(0.5, plan);
            drawer.draw(canvas, plan, outW / (float) w);
            java.io.File f = Out.cache(this, "preview.png");
            java.io.FileOutputStream os = new java.io.FileOutputStream(f);
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, os);
            os.close();
            bmp.recycle();
            cache.clear();
            String name = outputBase() + "_预览_" + Out.stamp() + ".png";
            Out.copyIn(this, f, null, name, "image/png");
            say("预览帧已保存 " + Out.targetLabel(this) + "/" + name);
            h.post(() -> setProgress(100, "已完成"));
            say("警告 " + plan.warnings.size() + " 条");
            for (String m : plan.warnings) say("  " + m);
            if (!r.warnings().isEmpty()) for (String m : r.warnings()) say("  " + m);
        } catch (Throwable t) {
            say("预览失败: " + t);
        } finally {
            busy = false;
            h.post(this::syncBusy);
        }
    }

    // ---------------- 自定义导出目录 ----------------

    private void pickExportDir() {
        if (busy) { say("请等待当前任务结束"); return; }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        i.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, REQ_TREE);
    }

    private void resetExportDir() {
        try {
            Out.clearCustomTree(this);
            refreshOutDir();
            say("导出目录已恢复默认: " + Out.targetLabel(this));
        } catch (Throwable t) {
            say("恢复默认目录失败: " + t);
        }
    }

    private void refreshOutDir() {
        if (outDirTv == null) return;
        String label;
        try {
            label = Out.targetLabel(this);
        } catch (Throwable t) {
            label = "Download/WE_pkg";
        }
        outDirTv.setText(label);
        if (footerTv != null) footerTv.setText(label + " │ 未识别特效会跳过并记日志");
    }

    // ---------------- 批量处理 ----------------

    private void doBatch(final int mode) {
        if (batchPkgs.size() < 2) return;
        final int total = batchPkgs.size();
        final String what = mode == BATCH_UNPACK ? "解包" : (mode == BATCH_ORIGINALS ? "原图" : "合成");
        busy = true;
        stopFlag = false;
        batchRunning = true;
        batchTotal = total;
        batchIndex = 0;
        h.post(() -> {
            syncBusy();
            say("批量" + what + " 开始，共 " + total + " 个包");
            setProgress(0, "批量" + what);
        });
        int ok = 0;
        final String batchDir = outputBase() + "_解包";
        final int[] folderCount = {0};
        final long[] folderBytes = {0L};
        final Uri[] folderFirst = {null};
        boolean folderBegun = false;
        try {
            // 批量解包：多个包都写进同一个 <base>_解包，整批只记一条 folder 历史
            if (mode == BATCH_UNPACK) {
                Out.beginFolder(this, batchDir);
                folderBegun = true;
            }
            for (int i = 0; i < total; i++) {
                if (stopFlag) break;
                batchIndex = i;
                final int idx = i;
                final Pkg bp = batchPkgs.get(i);
                final String pkgLabel = batchNames.get(i);
                final String base = outputBase();
                h.post(() -> {
                    say("[" + (idx + 1) + "/" + total + "] " + pkgLabel);
                    setProgress((int) (idx * 100L / total), pkgLabel + "（" + (idx + 1) + "/" + total + "）");
                });
                try {
                    if (mode == BATCH_UNPACK) {
                        final int before = folderCount[0];
                        unpackIntoDir(bp, batchDir, folderCount, folderBytes, folderFirst);
                        final int n = folderCount[0] - before;
                        ok += n;
                        h.post(() -> say("  " + pkgLabel + " 解包 " + n + " 个"));
                    } else if (mode == BATCH_ORIGINALS) {
                        ok += ExtractTasks.exportOriginalImages(this, bp, base, this);
                    } else {
                        ok += ExtractTasks.exportCompositeImage(this, bp, projectJson,
                                new java.util.LinkedHashMap<String, String>(propValues), hideText, base, this);
                    }
                } catch (InterruptedException e) {
                    break;
                } catch (Throwable t) {
                    h.post(() -> say("  " + pkgLabel + " 失败: " + t));
                }
            }
            final int done = ok;
            h.post(() -> {
                setProgress(100, stopFlag ? "批量已停止" : "批量完成");
                say("批量" + what + (stopFlag ? "已停止" : "完成") + "，共处理 " + done + " 个文件");
            });
        } finally {
            if (folderBegun) {
                // 中途停止/异常也记录已写部分；只 finish 一次
                Out.finishFolder(this, batchDir, folderCount[0], folderBytes[0], folderFirst[0]);
            }
            batchRunning = false;
            batchIndex = 0;
            batchTotal = 0;
            busy = false;
            h.post(this::syncBusy);
        }
    }

    // ---------------- 可导出内容清单 ----------------

    private void rebuildContent() {
        if (contentBody == null) return;
        contentBody.removeAllViews();
        contentChecked.clear();
        contentChecks.clear();
        contentRows.clear();
        for (int i = 0; i < contentItems.size(); i++) {
            ExtractTasks.Item it = contentItems.get(i);
            contentChecked.add(Boolean.FALSE);
        }
        int max = Math.min(contentItems.size(), 40);
        for (int i = 0; i < max; i++) {
            if (i > 0) contentBody.addView(ruleLine(),
                    new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
            contentBody.addView(contentRow(i), new LinearLayout.LayoutParams(-1, -2));
        }
        if (contentItems.size() > max) {
            TextView more = text("仅列出前 " + max + " 项；全选会包含全部 " + contentItems.size() + " 项",
                    10f, ThemeX.INK2, false);
            contentBody.addView(more, lp(-1, -2, 0, 8));
        }
        contentCard.setVisibility(contentItems.isEmpty() || exportType != TYPE_ORIGINAL ? View.GONE : View.VISIBLE);
        updateContentSelection();
    }

    private View contentRow(final int index) {
        final ExtractTasks.Item item = contentItems.get(index);
        EfRow row = new EfRow(this);
        row.setPadding(dp(8), dp(6), dp(4), dp(6));
        row.setMinimumHeight(dp(52));

        final TextView box = new TextView(this);
        box.setGravity(Gravity.CENTER);
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        box.setIncludeFontPadding(false);
        box.setLayoutParams(new LinearLayout.LayoutParams(dp(16), dp(16)));
        row.addView(box);
        contentChecks.add(box);

        TextView badge = tagView(item.kind == 0 ? "TEX" : "MEDIA", false);
        row.addView(badge, lpm(-2, -2, 0, 0, 10));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        row.addView(info, lpm(0, -2, 1f, 0, 10));
        String label = item.label == null || item.label.isEmpty() ? shortPath(item.path) : item.label;
        TextView name = text(label, 12.5f, ThemeX.INK, false);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        info.addView(name);
        TextView meta = latin(contentMeta(item), 10f, ThemeX.INK2, 400, 112f);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(meta, lp(-1, -2, 0, 2));

        row.setOnClickListener(v -> {
            boolean next = index < contentChecked.size() && !contentChecked.get(index).booleanValue();
            if (index < contentChecked.size()) contentChecked.set(index, Boolean.valueOf(next));
            applyCheckStyle(box, next);
            updateContentSelection();
        });
        contentRows.add(row);
        applyCheckStyle(box, false);
        return row;
    }

    private void applyCheckStyle(TextView box, boolean checked) {
        if (checked) {
            box.setText("✓");
            box.setTextColor(ThemeX.ON_SIGNAL);
            box.setBackground(new EfShape().fill(ThemeX.SIGNAL).cut(EfShape.CUT_BR, dp(4)));
        } else {
            box.setText("");
            box.setBackground(new EfShape().fill(ThemeX.PAPER).stroke(ThemeX.RULE, Math.max(1f, dp(1))));
        }
    }

    private String contentMeta(ExtractTasks.Item item) {
        if (item.kind == 1) return sizeText(item.size);
        if (item.w > 0 && item.h > 0) return item.w + "x" + item.h;
        return sizeText(item.size);
    }

    private String shortPath(String path) {
        if (path == null) return "—";
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    private void selectAllContent(boolean on) {
        for (int i = 0; i < contentChecked.size(); i++) contentChecked.set(i, Boolean.valueOf(on));
        for (int i = 0; i < contentChecks.size(); i++) applyCheckStyle(contentChecks.get(i), on);
        updateContentSelection();
    }

    private int selectedContentCount() {
        int n = 0;
        for (int i = 0; i < contentChecked.size(); i++) {
            if (Boolean.TRUE.equals(contentChecked.get(i))) n++;
        }
        return n;
    }

    private void updateContentSelection() {
        if (contentCountTv != null) {
            int tex = 0;
            for (ExtractTasks.Item it : contentItems) {
                if (it != null && it.kind == 0) tex++;
            }
            contentCountTv.setText(tex + " TEX / " + (contentItems.size() - tex) + " MEDIA");
        }
        if (contentSelTv != null) {
            contentSelTv.setText("已选 " + selectedContentCount() + "/" + contentItems.size());
        }
        if (contentExportBtn != null) {
            boolean on = !busy && pkg != null && selectedContentCount() > 0;
            contentExportBtn.setEnabled(on);
            contentExportBtn.setAlpha(on ? 1f : 0.45f);
        }
        if (contentAllBtn != null) contentAllBtn.setEnabled(!busy && !contentItems.isEmpty());
        if (contentNoneBtn != null) contentNoneBtn.setEnabled(!busy && !contentItems.isEmpty());
    }

    private void doExportSelected() {
        if (pkg == null) return;
        final java.util.List<String> paths = new java.util.ArrayList<>();
        for (int i = 0; i < contentItems.size() && i < contentChecked.size(); i++) {
            if (Boolean.TRUE.equals(contentChecked.get(i))) {
                String path = contentItems.get(i).path;
                if (path != null) paths.add(path);
            }
        }
        if (paths.isEmpty()) { say("没有勾选可导出的内容"); return; }
        busy = true;
        stopFlag = false;
        h.post(() -> { syncBusy(); say("导出选中内容 " + paths.size() + " 项…"); });
        try {
            int n = ExtractTasks.exportSelected(this, pkg, outputBase(), paths, this);
            say("导出选中完成 " + n + " 个文件");
        } catch (Throwable t) {
            say("导出选中失败: " + t);
        } finally {
            busy = false;
            h.post(this::syncBusy);
        }
    }

    // ---------------- 操作分组网格 / 按识别结果显示 ----------------

    /** 两列等宽网格：每行最多 2 个，48dp 高；奇数个时补占位保持列宽。 */
    private void addGridRows(LinearLayout grid, java.util.List<android.view.View> items) {
        if (grid == null || items == null) return;
        for (int i = 0; i < items.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) rlp.topMargin = dp(8);
            grid.addView(row, rlp);
            row.addView(items.get(i), new LinearLayout.LayoutParams(0, dp(48), 1f));
            if (i + 1 < items.size()) {
                row.addView(items.get(i + 1), lpm(0, dp(48), 1f, 0, 8));
            } else {
                row.addView(new View(this), lpm(0, dp(48), 1f, 0, 8));
            }
        }
    }

    /** 小组：// EYEBROW + 中文小标题 + 两列网格容器（child[1] 是网格）。 */
    private LinearLayout actionGroup(LinearLayout parent, String en, String zh) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(12), 0, 0);
        parent.addView(box, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(eyebrow(en));
        head.addView(text(zh, 12, ThemeX.INK, true), lpm(-2, -2, 0, 0, 8));
        box.addView(head, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        box.addView(grid, lpm(-1, -2, 0, 8, 0));
        return box;
    }

    private void detach(android.view.View v) {
        if (v == null) return;
        android.view.ViewParent parent = v.getParent();
        if (parent instanceof android.view.ViewGroup) ((android.view.ViewGroup) parent).removeView(v);
    }

    private void fillActionGroup(LinearLayout box, java.util.List<android.view.View> items) {
        if (box == null) return;
        LinearLayout grid = box.getChildCount() > 1 && box.getChildAt(1) instanceof LinearLayout
                ? (LinearLayout) box.getChildAt(1) : null;
        if (grid != null) grid.removeAllViews();
        box.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        if (grid != null) addGridRows(grid, items);
    }

    /** 按识别结果显示可用操作（未选文件 / 场景 / 视频 / 图片未知 / 批量）。 */
    // ---------------- 导出类型 ----------------

    /** 按照识别结果生成导出类型选项（值来自 typeCodes）。 */
    private void computeTypeOptions() {
        if ("场景壁纸".equals(fileType)) {
            typeLabels = new String[]{"场景视频 MP4", "合成整图 PNG", "原图 PNG", "解包文件"};
            typeCodes = new int[]{TYPE_SCENE_MP4, TYPE_COMPOSITE, TYPE_ORIGINAL, TYPE_UNPACK};
        } else if ("视频壁纸".equals(fileType)) {
            typeLabels = new String[]{"包内视频 MP4", "包内媒体", "解包文件"};
            typeCodes = new int[]{TYPE_VIDEO_MP4, TYPE_MEDIA, TYPE_UNPACK};
        } else {
            typeLabels = new String[]{"原图 PNG", "包内媒体", "解包文件"};
            typeCodes = new int[]{TYPE_ORIGINAL, TYPE_MEDIA, TYPE_UNPACK};
        }
    }

    private int indexOfType(int code) {
        for (int i = 0; i < typeCodes.length; i++) {
            if (typeCodes[i] == code) return i;
        }
        return -1;
    }

    private void refreshTypeRow() {
        computeTypeOptions();
        if (typeChip == null) return;
        if (exportType >= 0 && indexOfType(exportType) < 0) exportType = -1;
        if (exportType < 0) {
            typeChip.setText("选择导出类型 ›");
            typeChip.setTextColor(ThemeX.ON_SIGNAL);
            typeChip.setBackground(new EfShape().fill(ThemeX.SIGNAL).cut(EfShape.CUT_BR, dp(8)));
            if (typeBar != null) typeBar.setVisibility(View.VISIBLE);
        } else {
            int idx = indexOfType(exportType);
            typeChip.setText((idx >= 0 ? typeLabels[idx] : "导出类型") + " ›");
            typeChip.setTextColor(ThemeX.INK);
            typeChip.setBackground(new EfShape().fill(ThemeX.PANEL)
                    .stroke(ThemeX.RULE, Math.max(1f, dp(1))).cut(EfShape.CUT_BR, dp(8)));
            if (typeBar != null) typeBar.setVisibility(View.INVISIBLE);
        }
    }

    private void showTypeDialog() {
        if (pkg == null) return;
        computeTypeOptions();
        int idx = exportType < 0 ? -1 : indexOfType(exportType);
        showPickSheet("TYPE", "导出类型", typeLabels, idx, new OnPick() {
            @Override public void onPick(int which) {
                if (which < 0 || which >= typeCodes.length) return;
                exportType = typeCodes[which];
                refreshTypeRow();
                applyModeVisibility();
                say("导出类型: " + typeLabels[which]);
            }
        });
    }

    private void applyModeVisibility() {
        if (settingsCard == null) return;
        boolean hasPkg = pkg != null;
        boolean batch = batchPkgs.size() > 1;

        hintTv.setVisibility(hasPkg ? View.GONE : View.VISIBLE);
        pickBtn.setVisibility(View.VISIBLE);
        jsonBtn.setVisibility(View.VISIBLE);
        fileCard.setVisibility(hasPkg ? View.VISIBLE : View.GONE);
        footerTv.setVisibility(hasPkg ? View.VISIBLE : View.GONE);
        batchCard.setVisibility(hasPkg && batch ? View.VISIBLE : View.GONE);
        if (batchFieldTv != null) batchFieldTv.setText(hasPkg && batch ? batchPkgs.size() + " 个包" : "");

        if (!hasPkg) {
            typeCard.setVisibility(View.GONE);
            settingsCard.setVisibility(View.GONE);
            metaCard.setVisibility(View.GONE);
            propsCard.setVisibility(View.GONE);
            primaryRow.setVisibility(View.GONE);
            actionsCard.setVisibility(View.GONE);
            contentCard.setVisibility(View.GONE);
            return;
        }
        typeCard.setVisibility(View.VISIBLE);
        refreshTypeRow();
        applyTypeVisibility();
    }

    /** 按选中的导出类型决定导出页的卡片/按钮，并刷新分组网格与 // OUTPUT 摘要。 */
    private void applyTypeVisibility() {
        // 元数据卡与导出类型无关：只要加载了包就一直显示
        metaCard.setVisibility(View.VISIBLE);
        typeCard.setVisibility(View.VISIBLE);

        if (exportType < 0) {
            settingsCard.setVisibility(View.GONE);
            propsCard.setVisibility(View.GONE);
            actionsCard.setVisibility(View.GONE);
            contentCard.setVisibility(View.GONE);
            primaryRow.setVisibility(View.VISIBLE);
            stopBtn.setVisibility(View.GONE);
            exportBtn.setText("请先选择导出类型");
            detach(previewBtn);
            detach(mediaBtn);
            detach(playBtn);
            detach(imgBtn);
            detach(compBtn);
            detach(unpackBtn);
            fillActionGroup(groupExportBox, new java.util.ArrayList<android.view.View>());
            fillActionGroup(groupExtractBox, new java.util.ArrayList<android.view.View>());
            fillActionGroup(groupFileBox, new java.util.ArrayList<android.view.View>());
            updateOut();
            syncBusy();
            return;
        }

        boolean showSettings = false, showPrimary = false, showActions = false, showContent = false;
        boolean showFps = false, showRes = false, showLoop = false, showAudio = false, showActionRow = false;
        String primaryLabel = "导出 MP4";
        java.util.List<android.view.View> exportItems = new java.util.ArrayList<>();
        java.util.List<android.view.View> extractItems = new java.util.ArrayList<>();
        java.util.List<android.view.View> fileItems = new java.util.ArrayList<>();

        switch (exportType) {
            case TYPE_SCENE_MP4:
                showSettings = true;
                showPrimary = true;
                showActions = true;
                showFps = true;
                showRes = true;
                showLoop = true;
                showAudio = true;
                showActionRow = true;
                primaryLabel = "导出 MP4";
                exportItems.add(previewBtn);
                exportItems.add(playBtn);
                break;
            case TYPE_VIDEO_MP4:
                showPrimary = true;
                primaryLabel = "导出包内 MP4";
                break;
            case TYPE_COMPOSITE:
                showSettings = true;
                showPrimary = true;
                primaryLabel = "导出合成图";
                break;
            case TYPE_ORIGINAL:
                showActions = true;
                showContent = true;
                extractItems.add(imgBtn);
                break;
            case TYPE_MEDIA:
                showActions = true;
                exportItems.add(mediaBtn);
                break;
            case TYPE_UNPACK:
                showActions = true;
                fileItems.add(unpackBtn);
                break;
            default:
                break;
        }

        settingsCard.setVisibility(showSettings ? View.VISIBLE : View.GONE);
        if (showSettings) {
            rowFps.setVisibility(showFps ? View.VISIBLE : View.GONE);
            rowRes.setVisibility(showRes ? View.VISIBLE : View.GONE);
            rowLoop.setVisibility(showLoop ? View.VISIBLE : View.GONE);
            rowAudio.setVisibility(showAudio ? View.VISIBLE : View.GONE);
            actionRow.setVisibility(showActionRow && actionOpts.size() > 1 ? View.VISIBLE : View.GONE);
            rowText.setVisibility(View.VISIBLE);
        }
        if (exportType != TYPE_SCENE_MP4) propsCard.setVisibility(View.GONE);
        else rebuildProps();

        primaryRow.setVisibility(showPrimary ? View.VISIBLE : View.GONE);
        stopBtn.setVisibility(showPrimary ? View.VISIBLE : View.GONE);
        if (showPrimary) exportBtn.setText(primaryLabel);

        detach(previewBtn);
        detach(mediaBtn);
        detach(playBtn);
        detach(imgBtn);
        detach(compBtn);
        detach(unpackBtn);
        fillActionGroup(groupExportBox, exportItems);
        fillActionGroup(groupExtractBox, extractItems);
        fillActionGroup(groupFileBox, fileItems);
        boolean anyAction = !exportItems.isEmpty() || !extractItems.isEmpty() || !fileItems.isEmpty();
        actionsCard.setVisibility(showActions && anyAction ? View.VISIBLE : View.GONE);

        contentCard.setVisibility(showContent && !contentItems.isEmpty() ? View.VISIBLE : View.GONE);
        updateOut();
        syncBusy();
    }

    private void syncBusy() {
        pickBtn.setEnabled(!busy);
        jsonBtn.setEnabled(!busy);
        mediaBtn.setEnabled(!busy && pkg != null);
        stopBtn.setEnabled(busy);
        stopBtn.setAlpha(busy ? 1f : 0.45f);
        boolean canExport = exportType == TYPE_SCENE_MP4
                || exportType == TYPE_VIDEO_MP4 || exportType == TYPE_COMPOSITE;
        exportBtn.setEnabled(!busy && canExport);
        exportBtn.setAlpha(exportBtn.isEnabled() ? 1f : 0.45f);
        unpackBtn.setEnabled(!busy && pkg != null);
        previewBtn.setEnabled(!busy && "场景壁纸".equals(fileType));
        previewBtn.setAlpha(previewBtn.isEnabled() ? 1f : 0.45f);
        if (imgBtn != null) {
            imgBtn.setEnabled(!busy && pkg != null);
            imgBtn.setAlpha(imgBtn.isEnabled() ? 1f : 0.45f);
        }
        if (compBtn != null) {
            compBtn.setEnabled(!busy && "场景壁纸".equals(fileType));
            compBtn.setAlpha(compBtn.isEnabled() ? 1f : 0.45f);
        }
        playBtn.setEnabled(lastVideoUri != null);
        playBtn.setAlpha(playBtn.isEnabled() ? 1f : 0.45f);
        boolean batchMode = batchPkgs.size() > 1;
        if (batchUnpackBtn != null) batchUnpackBtn.setEnabled(!busy && batchMode);
        if (batchImgBtn != null) batchImgBtn.setEnabled(!busy && batchMode);
        if (batchCompBtn != null) batchCompBtn.setEnabled(!busy && batchMode);
        if (dirPickBtn != null) dirPickBtn.setEnabled(!busy);
        if (dirDefaultBtn != null) dirDefaultBtn.setEnabled(!busy);
        if (histClearBtn != null) histClearBtn.setEnabled(!busy);
        if (contentAllBtn != null) contentAllBtn.setEnabled(!busy && !contentItems.isEmpty());
        if (contentNoneBtn != null) contentNoneBtn.setEnabled(!busy && !contentItems.isEmpty());
        if (contentExportBtn != null) {
            boolean on = !busy && pkg != null && selectedContentCount() > 0;
            contentExportBtn.setEnabled(on);
            contentExportBtn.setAlpha(on ? 1f : 0.45f);
        }
    }

    private void setProgress(int pct, String status) {
        if (bar != null) bar.setProgress(pct);
        if (pctTv != null) pctTv.setText(pct + "%");
        if (statusTv != null) statusTv.setText(status);
    }

    @Override public void log(String line) { say(line); }

    @Override public void detail(String line) {
        h.post(() -> { if (statusTv != null) statusTv.setText(line); });
    }

    @Override public void progress(int pct) {
        h.post(() -> {
            if (batchRunning && batchTotal > 0) {
                int inner = Math.max(0, Math.min(100, pct));
                int overall = (int) ((batchIndex * 100L + inner) / batchTotal);
                if (bar != null) bar.setProgress(overall);
                if (pctTv != null) pctTv.setText(overall + "%");
                return;
            }
            if (bar != null) bar.setProgress(pct);
            if (pctTv != null) pctTv.setText(pct + "%");
        });
    }

    @Override public boolean stopped() { return stopFlag; }

    private void updateLogCount() {
        if (logCount == null) return;
        int lines = 0;
        for (int i = 0; i < log.length(); i++) if (log.charAt(i) == '\n') lines++;
        logCount.setText(lines + " 行");
    }

    private void say(String s) {
        log.append(s).append('\n');
        if (log.length() > 60000) log.delete(0, log.length() - 40000);
        h.post(() -> {
            if (logView != null) {
                logView.setText(log.toString());
                updateLogCount();
                if (logScroll != null
                        && android.os.SystemClock.uptimeMillis() - logTouchAt > 2500L) {
                    logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                }
            }
            if (statusTv != null && busy) statusTv.setText(s.length() > 42 ? s.substring(0, 42) + "…" : s);
        });
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        if (ev != null && ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
            lastTouchAt = android.os.SystemClock.uptimeMillis();
        }
        return super.dispatchTouchEvent(ev);
    }

    /**
     * 导入结束后把滚动位置补回两次（布局/焦点在返回后可能还会动一次）。
     * 只在本次导入窗口内、且用户没有触摸过页面时执行，避免打断用户滑动。
     */
    private void scheduleImportScrollRestore() {
        if (exportScroll == null || importScrollY < 0) {
            importPending = false;
            return;
        }
        final int y = importScrollY;
        final long startedAt = importStartedAt;
        exportScroll.postDelayed(() -> {
            if (!importPending || lastTouchAt > startedAt || exportScroll == null) return;
            exportScroll.scrollTo(0, y);
        }, 80);
        exportScroll.postDelayed(() -> {
            if (importPending && lastTouchAt <= startedAt && exportScroll != null) {
                exportScroll.scrollTo(0, y);
            }
            importPending = false;
            importScrollY = -1;
        }, 400);
    }

    @Override public void onBackPressed() {
        if (!pendings.isEmpty()) finalizeAll(true);
        if (busy) { say("任务进行中，先停止"); return; }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        try {
            if (rootView != null) rootView.getViewTreeObserver().removeOnGlobalLayoutListener(layoutListener);
        } catch (Throwable ignored) { }
        try {
            finalizeAll(false);
        } catch (Throwable ignored) { }
        cancelUndoTick();
        try {
            closeAll();
        } catch (Throwable ignored) { }
        super.onDestroy();
    }

    private void installCrashHandler() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            writeCrash("uncaught:" + t.getName(), e);
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    private void writeCrash(String where, Throwable t) {
        java.io.StringWriter sw = new java.io.StringWriter();
        sw.write("=== " + where + " " + new java.util.Date() + " ===\n");
        sw.write("version=" + android.os.Build.VERSION.SDK_INT + " device=" + android.os.Build.MODEL + "\n");
        t.printStackTrace(new java.io.PrintWriter(sw));
        sw.write("\n--- last log ---\n");
        sw.write(log.toString());
        String text = sw.toString();
        try {
            Uri u = Out.insert(this, null, "crash_" + Out.stamp() + ".txt", "text/plain");
            if (u != null) {
                java.io.OutputStream os = getContentResolver().openOutputStream(u);
                os.write(text.getBytes("UTF-8"));
                os.close();
                Out.finish(this, u);
            }
        } catch (Throwable ignored) { }
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir == null) dir = getFilesDir();
            dir.mkdirs();
            java.io.PrintWriter wp = new java.io.PrintWriter(new java.io.FileWriter(new java.io.File(dir, "crash.txt"), true));
            wp.println(text);
            wp.close();
        } catch (Throwable ignored) { }
    }
}
