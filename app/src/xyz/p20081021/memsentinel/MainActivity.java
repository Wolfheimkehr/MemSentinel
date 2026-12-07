package xyz.p20081021.memsentinel;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {

    // ---------- 主题 ----------
    static final int BG      = 0xFF0E1116;
    static final int CARD    = 0xFF171C24;
    static final int CARD2   = 0xFF1F2733;
    static final int TXT     = 0xFFE9EEF6;
    static final int SUB     = 0xFF8B95A7;

    // 液态玻璃
    static final int GLASS_TOP = 0x1CFFFFFF;
    static final int GLASS_BOT = 0x0AFFFFFF;
    static final int GLASS_EDGE = 0x22FFFFFF;
    static final int BG_TOP = 0xFF07090D;
    static final int BG_BOT = 0xFF121821;
    static final int GREEN   = 0xFF3DD68C;
    static final int ORANGE  = 0xFFFFA63D;
    static final int RED     = 0xFFFF5C5C;
    static final int BLUE    = 0xFF4C9AFF;
    static final int PURPLE  = 0xFF9C6BFF;

    // root 级别
    static final int ROOT_NONE = 0;
    static final int ROOT_TEMP = 1;
    static final int ROOT_PERM = 2;

    int mode = ROOT_NONE;
    int interval = 2000;
    boolean alive = true;

    Handler ui = new Handler(Looper.getMainLooper());
    RootShell shell;
    Thread loop;

    TextView tvBanner, tvBannerSub;
    Gauge gaugeRam;
    Spark sparkRam, sparkZram;
    LinearLayout cardZram, cardSwap, cardAct;
    TextView zRow1, zRow2, zRow3, zRow4;
    LinearLayout swapList;
    TextView tvFoot;
    TextView tvLearnModule, tvLearnStat;
    LinearLayout boxLearnEvents, boxLearnScores;
    CheckBox cbLearnDebug;
    long lastLearnRefresh = 0L;

    // 滑动切页 + 导航指示器
    GlassNav navBar;
    View navIndicator;
    float swipeStartX = 0, swipeDx = 0;
    int swipeFrom = 0, swipeTo = 0;
    boolean swipeAnimating = false;
    Button btnPause;
    Button btnForceRO;
    Switch swAuto;
    SeekBar sbLight, sbHeavy;
    TextView tvLightV, tvHeavyV, tvAutoLog, tvCand, tvAutoState, tvChain;
    LinearLayout tombListBox;
    final java.util.Map<String, String> tombState = new java.util.HashMap<String, String>();
    boolean tombChecking = false;
    TextView tvTombCap;
    TextView tvTombMod;
    String tombCapText = "";
    long tombCapAt = 0;
    TextView tvHomeSummary;
    TextView tvLmkProps, tvLmkKills, tvModule;
    CheckBox cbPause, cbThrottle, cbTrim, cbDrop, cbEvict, cbProtect;

    List<Float> histRam = new ArrayList<Float>();
    List<Float> histZram = new ArrayList<Float>();
    boolean paused = false;
    long lastDump = 0;

    /** 通过 VMRuntime 解除 hidden API 限制，让 RuntimeShader 这类被封锁的公开 API 能正常调用 */
    static void bypassHiddenApi() {
        try {
            java.lang.reflect.Method mForName = Class.class.getDeclaredMethod("forName", String.class);
            java.lang.reflect.Method mGetDeclared =
                    Class.class.getDeclaredMethod("getDeclaredMethod", String.class, Class[].class);
            Class<?> vmRuntime = (Class<?>) mForName.invoke(null, "dalvik.system.VMRuntime");
            java.lang.reflect.Method mGetRuntime =
                    (java.lang.reflect.Method) mGetDeclared.invoke(vmRuntime,
                            new Object[]{"getRuntime", new Class[0]});
            Object rt = mGetRuntime.invoke(null);
            java.lang.reflect.Method mSetExempt =
                    (java.lang.reflect.Method) mGetDeclared.invoke(vmRuntime,
                            new Object[]{"setHiddenApiExemptions", new Class[]{String[].class}});
            mSetExempt.invoke(rt, (Object) new String[]{"L"});
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        bypassHiddenApi();
        getWindow().setStatusBarColor(BG_TOP);
        getWindow().setNavigationBarColor(0xFF07090D);
        super.onCreate(b);
        getWindow().setBackgroundDrawable(colorDrawable(BG));
        try { AutoService.loadPrefs(this); } catch (Throwable t) { }
        setContentView(buildUi());
        try { refreshTombList(); } catch (Throwable t) { }

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 10);
            } catch (Exception e) { }
        }

        new Thread(new Runnable() {
            public void run() { detectRoot(); }
        }).start();
    }

    // ================= UI =================
    // ================= 底部导航 =================
    FrameLayout pageHost;
    ScrollView[] pages = new ScrollView[4];
    TextView[] navItems = new TextView[4];   // 文字
    TextView[] navIcons = new TextView[4];   // 图标
    View[] navSlots = new View[4];           // 选中态胶囊
    int curPage = 0;
    TextView tvSvcState;
    static final String[] NAV_TITLES = {"首页", "监控", "策略", "学习"};

    /** 平板按屏幕宽判定，600dp 以上 */
    boolean isTablet() {
        return getResources().getConfiguration().screenWidthDp >= 600;
    }

    int screenW() {
        return getResources().getDisplayMetrics().widthPixels;
    }

    /** 内容最大宽度：平板限宽居中，手机铺满 */
    int contentW() {
        int sw = screenW();
        int max = isTablet() ? dp(720) : sw;
        return Math.min(sw - dp(28), max);
    }

    View buildUi() {
        LinearLayout whole = new LinearLayout(this);
        whole.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bgg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{BG_TOP, BG_BOT});
        whole.setBackground(bgg);

        pageHost = new SwipeHost(this);
        whole.addView(pageHost, new LinearLayout.LayoutParams(-1, -1));

        buildHomePage(page(pageHost, 0));
        buildMonitorPage(page(pageHost, 1));
        buildPolicyPage(page(pageHost, 2));
        buildLearnPage(page(pageHost, 3));

        // 导航浮在内容之上，玻璃质感才成立
        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        pageHost.addView(buildNav(), nlp);

        switchPage(0);
        return whole;
    }

    LinearLayout page(FrameLayout host, int idx) {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0x00000000);
        sv.setFillViewport(true);

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.HORIZONTAL);
        center.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(14), dp(14), dp(96));

        center.addView(root, new LinearLayout.LayoutParams(contentW(), -2));
        sv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            public void onScrollChange(View v, int sx, int sy, int osx, int osy) {
                if (navBar != null) navBar.refreshGlass();   // 滚动后玻璃要重新采样
            }
        });
        sv.addView(center, new ViewGroup.LayoutParams(-1, -2));
        host.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        pages[idx] = sv;
        if (idx > 0) sv.setVisibility(View.GONE);
        return root;
    }

    View buildNav() {
        boolean pad = isTablet();
        final int navH = dp(64);

        navBar = new GlassNav(this);
        navBar.setElevation(dp(8));
        navBar.setClipChildren(false);

        // 柔光指示器待在槽位下层，随拖动拉伸
        navIndicator = new View(this);
        navIndicator.setBackground(glowPill());
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(24), navH - dp(12), Gravity.TOP);
        ilp.topMargin = dp(6);
        navBar.addView(navIndicator, ilp);

        LinearLayout slots = new LinearLayout(this);
        slots.setOrientation(LinearLayout.HORIZONTAL);
        slots.setGravity(Gravity.CENTER_VERTICAL);

        String[] icons = {"\u2302", "\u25A4", "\u2699", "\u25CE"};

        for (int i = 0; i < NAV_TITLES.length; i++) {
            final int idx = i;

            LinearLayout slot = new LinearLayout(this);
            slot.setOrientation(LinearLayout.VERTICAL);
            slot.setGravity(Gravity.CENTER);

            TextView ic = new TextView(this);
            ic.setText(icons[i]);
            ic.setTextSize(17);
            ic.setGravity(Gravity.CENTER);
            ic.setTextColor(SUB);
            slot.addView(ic);

            TextView tx = new TextView(this);
            tx.setText(NAV_TITLES[idx]);
            tx.setTextSize(10);
            tx.setGravity(Gravity.CENTER);
            tx.setPadding(0, dp(2), 0, 0);
            tx.setTextColor(SUB);
            slot.addView(tx);

            slot.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { switchPage(idx, true); }
            });

            slots.addView(slot, new LinearLayout.LayoutParams(0, dp(52), 1f));

            navItems[idx] = tx;
            navIcons[idx] = ic;
            navSlots[idx] = slot;
        }

        navBar.addView(slots, new FrameLayout.LayoutParams(-1, navH));

        // 宽度要等 navBar 真正布局出来才知道，这里同步一次指示器尺寸与位置
        navBar.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int orr, int ob) {
                int target = v.getWidth() / 4 - dp(9);
                if (target > 0 && navIndicator.getLayoutParams().width != target) {
                    ViewGroup.LayoutParams lp = navIndicator.getLayoutParams();
                    lp.width = target;
                    navIndicator.setLayoutParams(lp);
                }
                placeIndicator(curPage);
            }
        });

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setClipChildren(false);
        if (pad) {
            // 平板：限宽居中，两侧留白
            wrap.setPadding(dp(28), 0, dp(28), dp(14));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    Math.min(dp(520), screenW() - dp(56)), navH);
            blp.gravity = Gravity.CENTER_HORIZONTAL;
            wrap.addView(navBar, blp);
        } else {
            // 手机：同样悬浮胶囊，只是贴近屏幕两侧
            wrap.setPadding(dp(12), 0, dp(12), dp(10));
            wrap.addView(navBar, new LinearLayout.LayoutParams(-1, navH));
        }
        return wrap;
    }

    /** 选中态：上亮下暗的微渐变胶囊，无描边 */
    Drawable glowPill() {
        GradientDrawable core = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x16FFFFFF, 0x0AFFFFFF});
        core.setCornerRadius(dp(26));
        core.setStroke(Math.max(2, dp(1)), 0x3AFFFFFF);
        return core;
    }

    void switchPage(int idx) {
        switchPage(idx, false);
    }

    void switchPage(int idx, boolean animate) {
        curPage = idx;
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] != null) {
                pages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
                pages[i].setTranslationX(0);
            }
            boolean on = i == idx;
            if (navItems[i] != null) navItems[i].setTextColor(on ? GREEN : SUB);
            if (navIcons[i] != null) navIcons[i].setTextColor(on ? GREEN : SUB);
        }
        if (animate) animateIndicatorTo(idx);
        else placeIndicator(idx);
        if (navBar != null) navBar.refreshGlass();
        if (idx == 3) refreshLearn();
    }

    /** 点菜单时让选中块"游"过去：位移 + 中途横向鼓起，落位收回 */
    void animateIndicatorTo(int idx) {
        if (navBar == null || navIndicator == null || navBar.getWidth() <= 0) {
            placeIndicator(idx);
            return;
        }
        final float slotW = navBar.getWidth() / 4f;
        final float endCx = (idx + 0.5f) * slotW;
        final float startCx = navIndicator.getTranslationX() + navIndicator.getWidth() / 2f;
        if (Math.abs(endCx - startCx) < 1f) {
            placeIndicator(idx);
            return;
        }
        ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(340);
        va.setInterpolator(new android.view.animation.OvershootInterpolator(1.05f));
        va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator a) {
                float p = (Float) a.getAnimatedValue();
                float cx = startCx + (endCx - startCx) * p;
                float bump = (float) Math.sin(Math.PI * Math.min(1f, Math.max(0f, p)));
                navIndicator.setScaleX(1f + 0.22f * bump);
                navIndicator.setTranslationX(cx - navIndicator.getWidth() / 2f);
            }
        });
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                placeIndicator(curPage);
            }
        });
        va.start();
    }

    void placeIndicator(int idx) {
        if (navBar == null || navIndicator == null) return;
        float slotW = navBar.getWidth() / 4f;
        if (slotW <= 0) return;
        navIndicator.setScaleX(1f);
        navIndicator.setTranslationX((idx + 0.5f) * slotW - navIndicator.getWidth() / 2f);
    }

    int lerpColor(int a, int b, float t) {
        if (t < 0) t = 0;
        if (t > 1) t = 1;
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return 0xFF000000
                | ((int) (ar + (br - ar) * t) << 16)
                | ((int) (ag + (bg - ag) * t) << 8)
                | (int) (ab + (bb - ab) * t);
    }

    // ================= 横向滑动切页 =================

    /**
     * 液态玻璃导航栏。
     *
     * 采样：把自己下方可见的页面画进 1/4 分辨率位图，box blur 后按 82% 不透明度盖回来。
     * 关键是这个不透明度——盖满就成了磨砂塑料板，留一点原始背景透出来才有玻璃的"透视"。
     * 再叠自适应明暗、跟随手指的高光、边缘色散。
     */
    class GlassNav extends FrameLayout {
        Bitmap shot;        // 最终用于 shader 的模糊图
        Bitmap shotSrc;     // 原始采样图
        Bitmap shotQuarter; // 1/5 低通中间图
        Canvas shotCanvas;
        Canvas quarterCanvas;
        final Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint ep = new Paint(Paint.ANTI_ALIAS_FLAG);
        long lastBuild = 0L;
        int bgLum = 40;
        float touchGlowX = -1f;
        float touchGlowA = 0f;
        final int[] la = new int[2];
        final int[] lb = new int[2];

        // 长按拖动选择
        final Handler h = new Handler(Looper.getMainLooper());
        Runnable longTask;
        boolean longActive = false;
        float downX = 0, dragX = 0, lastMoveX = 0, dragVx = 0;
        long lastMoveT = 0;

        GlassNav(Context c) {
            super(c);
            setWillNotDraw(false);
        }

        // ---------- 绘制 ----------
        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float rad = h / 2f;

            boolean gpuOk = ensureGpu(w, h, rad);
            if (!gpuToastShown) {
                gpuToastShown = true;
                final String msg = gpuOk
                        ? ("玻璃 v2.17.0：" + (gpuMode == 2 ? "GPU 模糊+折射" : "GPU 模糊（无 AGSL，正常）"))
                        : ("玻璃 v2.17.0：CPU 兜底 — " + (gpuErr == null ? "未知" : gpuErr));
                postDelayed(new Runnable() {
                    public void run() {
                        try {
                            android.widget.Toast.makeText(getContext(), msg,
                                    android.widget.Toast.LENGTH_SHORT).show();
                        } catch (Throwable ignored) {
                        }
                    }
                }, 700);
            }

            if (!gpuOk) {
                buildShot(w, h, rad);
                if (shotFinal != null) {
                    Path clip = new Path();
                    clip.addRoundRect(0, 0, w, h, rad, rad, Path.Direction.CW);
                    c.save();
                    c.clipPath(clip);
                    bp.setShader(null);
                    bp.setFilterBitmap(true);
                    c.drawBitmap(shotFinal, null, new Rect(0, 0, w, h), bp);
                    c.restore();
                }
            }
        }

        @Override
        protected void dispatchDraw(Canvas c) {
            super.dispatchDraw(c);
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float rad = h / 2f;

            // 顶部高光带
            c.save();
            Path clip2 = new Path();
            clip2.addRoundRect(0, 0, w, h, rad, rad, Path.Direction.CW);
            c.clipPath(clip2);
            bp.setShader(new android.graphics.LinearGradient(0, 0, 0, h * 0.45f,
                    0x06FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, bp);
            bp.setShader(null);

            // 跟手高光斑
            if (touchGlowA > 0.01f && touchGlowX >= 0) {
                bp.setShader(new android.graphics.RadialGradient(touchGlowX, h * 0.35f, dp(70),
                        new int[]{(((int) (0x3A * touchGlowA)) << 24) | 0xFFFFFF, 0x00FFFFFF},
                        null, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, bp);
                bp.setShader(null);
            }
            c.restore();

            // 底部反光：玻璃下缘的厚度感
            c.save();
            Path clip3 = new Path();
            clip3.addRoundRect(0, 0, w, h, rad, rad, Path.Direction.CW);
            c.clipPath(clip3);
            bp.setShader(new android.graphics.LinearGradient(0, h * 0.72f, 0, h,
                    0x00FFFFFF, 0x08FFFFFF, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, bp);
            bp.setShader(null);
            c.restore();

            // 描边
            ep.setStyle(Paint.Style.STROKE);
            ep.setStrokeWidth(dp(1));
            ep.setShader(new android.graphics.LinearGradient(0, 0, 0, h,
                    0x62FFFFFF, 0x24FFFFFF, Shader.TileMode.CLAMP));
            float hw = dp(1) / 2f;
            c.drawRoundRect(hw, hw, w - hw, h - hw, rad, rad, ep);
            ep.setShader(null);
            ep.setStyle(Paint.Style.FILL);
        }

        void refreshGlass() {
            invalidate();
            if (backdrop != null) backdrop.invalidate();
        }

        RuntimeShader refract;
        final Paint glassPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean agslBroken = false;

        /**
         * 折射：用 SDF 判断到圆角边缘的距离，越靠近边缘，采样点越往内推，
         * 于是边缘的内容被"放大拉伸"，就是透镜。顺带做 RGB 通道微分离（色散）
         * 与边缘压暗（玻璃厚度）。
         * 编译/运行失败就返回 false，由调用方退回普通模糊层。
         */
        boolean drawGlass(Canvas c, int w, int h, float rad) {
            if (Build.VERSION.SDK_INT < 33 || agslBroken) return false;
            try {
                if (refract == null) {
                    refract = new RuntimeShader(
                        "uniform shader content;" +
                        "uniform float2 size;" +
                        "uniform float radius;" +
                        "float sdRoundRect(float2 p, float2 b, float r) {" +
                        "  float2 q = abs(p) - b + float2(r);" +
                        "  return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;" +
                        "}" +
                        "half4 main(float2 coord) {" +
                        "  float2 hp = size * 0.5;" +
                        "  float2 p = coord - hp;" +
                        "  float inside = -sdRoundRect(p, hp, radius);" +
                        "  float t = clamp(1.0 - inside / 24.0, 0.0, 1.0);" +
                        "  float2 dir = normalize(p + float2(0.0001, 0.0001));" +
                        "  float2 off = dir * t * t * 16.0;" +
                        "  half4 a = content.eval(coord + off * 1.03);" +
                        "  half4 b = content.eval(coord + off * 0.97);" +
                        "  half4 m = content.eval(coord + off);" +
                        "  half4 col;" +
                        "  col.r = a.r; col.g = m.g; col.b = b.b; col.a = m.a;" +
                        "  col.rgb = col.rgb * 1.45 + float3(0.035, 0.040, 0.052);" +
                        "  float edge = smoothstep(0.0, 20.0, inside);" +
                        "  col.rgb *= mix(0.95, 1.0, edge);" +
                        "  col.a = clamp(inside, 0.0, 1.0);" +
                        "  return col;" +
                        "}");
                }
                BitmapShader bs = new BitmapShader(shot, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix m = new Matrix();
                m.setScale(w / (float) shot.getWidth(), h / (float) shot.getHeight());
                bs.setLocalMatrix(m);
                refract.setInputShader("content", bs);
                refract.setFloatUniform("size", (float) w, (float) h);
                refract.setFloatUniform("radius", rad);
                glassPaint.setShader(refract);
                c.drawRoundRect(0, 0, w, h, rad, rad, glassPaint);
                glassPaint.setShader(null);
                return true;
            } catch (Throwable t) {
                agslBroken = true;
                return false;
            }
        }

        // ---------- RenderNode 路径 ----------
        View backdrop;
        RuntimeShader lensShader;
        android.graphics.RenderEffect gpuEffect;
        boolean gpuInit = false;
        boolean gpuBroken = false;
        int gpuMode = 0;
        String gpuErr = null;
        boolean gpuToastShown = false;

        static final String LENS_AGSL =
            "uniform shader content;" +
            "uniform float2 size;" +
            "uniform float radius;" +
            "float sdRoundRect(float2 p, float2 b, float r) {" +
            "  float2 q = abs(p) - b + float2(r);" +
            "  return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;" +
            "}" +
            "half4 main(float2 coord) {" +
            "  float2 hp = size * 0.5;" +
            "  float2 p = coord - hp;" +
            "  float inside = -sdRoundRect(p, hp, radius);" +
            "  if (inside < 0.0) return half4(0.0);" +
            "  float t = clamp(1.0 - inside / 26.0, 0.0, 1.0);" +
            "  float2 dir = normalize(p + float2(0.0001, 0.0001));" +
            "  float2 off = dir * t * t * 26.0;" +
            "  half4 a = content.eval(coord + off * 1.10);" +
            "  half4 b = content.eval(coord + off * 0.90);" +
            "  half4 m = content.eval(coord + off);" +
            "  half4 col;" +
            "  col.r = a.r; col.g = m.g; col.b = b.b; col.a = m.a;" +
            "  col.rgb = col.rgb * 1.30 + float3(0.020, 0.030, 0.045);" +
            "  float edge = smoothstep(0.0, 18.0, inside);" +
            "  col.rgb *= mix(0.94, 1.0, edge);" +
            "  col.a = 1.0;" +
            "  return col;" +
            "}";

        /** 列出设备上 RuntimeShader 的真实构造器签名，便于定位是不是 API 版本对不上 */
        String sig() {
            try {
                Class<?> cls = Class.forName("android.graphics.RuntimeShader");
                StringBuilder sb = new StringBuilder(" [");
                for (java.lang.reflect.Constructor<?> c : cls.getDeclaredConstructors()) {
                    sb.append("(");
                    Class<?>[] ps = c.getParameterTypes();
                    for (int i = 0; i < ps.length; i++) {
                        if (i > 0) sb.append(",");
                        sb.append(ps[i].getSimpleName());
                    }
                    sb.append(")");
                }
                sb.append("]");
                return sb.toString();
            } catch (Throwable t) {
                return " [sig查询失败]";
            }
        }

        /**
         * 按设备上实际存在的签名构造 RuntimeShader。
         * 用 platform-33 的 stub 编译时，写死的 (String) 构造器在更高版本系统上可能已经对不上，
         * 这里改成遍历真实构造器，兼容 (String) 与 (String,int) 之类的变体。
         */
        RuntimeShader makeShader(String code) throws Exception {
            Class<?> cls = Class.forName("android.graphics.RuntimeShader");
            for (java.lang.reflect.Constructor<?> c : cls.getDeclaredConstructors()) {
                Class<?>[] ps = c.getParameterTypes();
                if (ps.length == 0 || ps[0] != String.class) continue;
                Object[] args = new Object[ps.length];
                args[0] = code;
                for (int i = 1; i < ps.length; i++) {
                    if (ps[i] == int.class) args[i] = 0;
                    else if (ps[i] == boolean.class) args[i] = false;
                    else if (ps[i] == float.class) args[i] = 0f;
                    else args[i] = null;
                }
                c.setAccessible(true);
                Object o = c.newInstance(args);
                if (o instanceof RuntimeShader) return (RuntimeShader) o;
            }
            return new RuntimeShader(code);
        }

        boolean ensureGpu(int w, int h, float rad) {
            if (gpuBroken || Build.VERSION.SDK_INT < 31) return false;
            if (!gpuInit) {
                android.graphics.RenderEffect blur;
                try {
                    blur = android.graphics.RenderEffect.createBlurEffect(10f, 10f, Shader.TileMode.CLAMP);
                } catch (Throwable t) {
                    gpuBroken = true;
                    gpuErr = "blur " + t.getClass().getSimpleName();
                    return false;
                }
                android.graphics.RenderEffect effect = blur;
                try {
                    lensShader = makeShader(LENS_AGSL);
                    android.graphics.RenderEffect lens =
                            android.graphics.RenderEffect.createRuntimeShaderEffect(lensShader, "content");
                    effect = android.graphics.RenderEffect.createChainEffect(lens, blur);
                    gpuMode = 2;
                } catch (Throwable t) {
                    // RuntimeShader 被 hidden API 挡住时降级：只保留模糊，不要折射
                    gpuMode = 1;
                    gpuErr = "lens " + t.getClass().getSimpleName() + sig();
                }
                try {
                    backdrop = new Backdrop(getContext());
                    addView(backdrop, 0, new FrameLayout.LayoutParams(-1, -1));
                    backdrop.setRenderEffect(effect);
                    gpuInit = true;
                } catch (Throwable t) {
                    gpuBroken = true;
                    gpuErr = "apply " + t.getClass().getSimpleName();
                    return false;
                }
            }
            if (gpuMode == 2 && lensShader != null) {
                lensShader.setFloatUniform("size", (float) w, (float) h);
                lensShader.setFloatUniform("radius", rad);
            }
            return true;
        }

        /**
         * 背景层。只负责把当前页面画进自己的画布，模糊与折射由 View.setRenderEffect 完成。
         * 这里走的是硬件显示列表，不产生软件光栅化。
         */
        class Backdrop extends View {
            Backdrop(Context c) {
                super(c);
            }

            @Override
            protected void onDraw(Canvas cc) {
                ScrollView pg = pages[curPage];
                if (pg == null) return;
                getLocationInWindow(la);
                pg.getLocationInWindow(lb);
                cc.save();
                cc.translate(lb[0] - la[0], lb[1] - la[1]);
                cc.translate(-pg.getScrollX(), -pg.getScrollY());
                View child = pg.getChildAt(0);
                if (child != null) child.draw(cc);
                cc.restore();
                // 玻璃自身不发光，只轻微吸收一点亮度，通透感来自背后内容
                cc.drawColor(0x14000000);
            }
        }

        long lastShotMs = 0;

        final Paint blurPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        final Rect srcR = new Rect();
        final Rect dstR = new Rect();

        Bitmap shotFinal;
        int[] pxBuf;

        void buildShot(int w, int h, float rad) {
            long now = android.os.SystemClock.uptimeMillis();
            if (shot != null && now - lastShotMs < 30) return;
            lastShotMs = now;

            int sw = Math.max(2, w / 3), sh = Math.max(2, h / 3);
            if (shotSrc == null || shotSrc.getWidth() != sw || shotSrc.getHeight() != sh) {
                shotSrc = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
                shotCanvas = new Canvas(shotSrc);
                shot = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
                shotQuarter = Bitmap.createBitmap(Math.max(2, sw / 5), Math.max(2, sh / 5),
                        Bitmap.Config.ARGB_8888);
                quarterCanvas = new Canvas(shotQuarter);
            }
            shotSrc.eraseColor(0);

            getLocationInWindow(la);
            float scale = sw / (float) w;
            shotCanvas.drawColor(0xFF0B1017);
            shotCanvas.save();
            shotCanvas.scale(scale, scale);

            for (int i = 0; i < pages.length; i++) {
                ScrollView pg = pages[i];
                if (pg == null || pg.getVisibility() != View.VISIBLE) continue;
                pg.getLocationInWindow(lb);
                int save = shotCanvas.save();
                shotCanvas.translate(lb[0] - la[0], lb[1] - la[1]);
                // 直接画内容并手动减滚动量：不依赖 ScrollView.draw 的内部滚动处理，
                // 保证滚动时采样图真的在动
                shotCanvas.translate(-pg.getScrollX(), -pg.getScrollY());
                View child = pg.getChildAt(0);
                if (child != null) child.draw(shotCanvas);
                shotCanvas.restoreToCount(save);
            }
            shotCanvas.restore();

            // 缩小再放大 = 模糊。两段都用 Skia 原生双线性，比 Java 逐像素快两个数量级，
            // 且 1/5 下采样本身就是低通滤波，等效于半径 ~8px 的高斯
            srcR.set(0, 0, sw, sh);
            dstR.set(0, 0, shotQuarter.getWidth(), shotQuarter.getHeight());
            quarterCanvas.drawBitmap(shotSrc, srcR, dstR, blurPaint);
            srcR.set(0, 0, shotQuarter.getWidth(), shotQuarter.getHeight());
            dstR.set(0, 0, sw, sh);
            // 关键：往已存在的 Bitmap 上重绘不会刷新 generationId，BitmapShader
            // 会一直复用第一次上传的纹理，画面就冻结了。每帧换一张新 Bitmap，
            // 保证 shader 拿到的是新纹理。
            shot = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
            new Canvas(shot).drawBitmap(shotQuarter, srcR, dstR, blurPaint);

            shotFinal = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
            refractInto(shot, shotFinal, sw, sh, rad * sw / (float) w);
        }

        /**
         * CPU 折射：按圆角矩形的距离场把采样点往内推，越靠边位移越大，
         * 同时 RGB 三通道各取不同偏移做色散。只在边缘 26px 内计算，中心直拷。
         */
        void refractInto(Bitmap src, Bitmap dst, int w, int h, float rad) {
            if (pxBuf == null || pxBuf.length != w * h) pxBuf = new int[w * h];
            int[] s = pxBuf;
            src.getPixels(s, 0, w, 0, 0, w, h);
            int[] d = new int[w * h];
            float hw = w / 2f, hh = h / 2f;
            for (int y = 0; y < h; y++) {
                float py = y - hh;
                for (int x = 0; x < w; x++) {
                    int i = y * w + x;
                    float px = x - hw;
                    float qx = Math.abs(px) - hw + rad;
                    float qy = Math.abs(py) - hh + rad;
                    float ox0 = qx > 0 ? qx : 0, oy0 = qy > 0 ? qy : 0;
                    float outside = (float) Math.sqrt(ox0 * ox0 + oy0 * oy0);
                    float inside = -(Math.min(Math.max(qx, qy), 0f) + outside - rad);
                    if (inside < 0f) { d[i] = 0; continue; }
                    float t = 1f - inside / 26f;
                    if (t <= 0f) { d[i] = s[i]; continue; }
                    if (t > 1f) t = 1f;
                    float len = (float) Math.sqrt(px * px + py * py) + 1e-4f;
                    float off = t * t * 16f;
                    float dx = px / len * off, dy = py / len * off;
                    int c1 = at(s, w, h, x + dx * 1.10f, y + dy * 1.10f);
                    int c2 = at(s, w, h, x + dx * 0.90f, y + dy * 0.90f);
                    int cm = at(s, w, h, x + dx, y + dy);
                    int r = (int) (((c1 >> 16) & 0xFF) * 1.28f) + 6;
                    int g = (int) (((cm >> 8) & 0xFF) * 1.28f) + 7;
                    int b = (int) ((c2 & 0xFF) * 1.28f) + 11;
                    if (r > 255) r = 255;
                    if (g > 255) g = 255;
                    if (b > 255) b = 255;
                    int a = (int) (Math.min(1f, inside) * 255);
                    d[i] = (a << 24) | (r << 16) | (g << 8) | b;
                }
            }
            dst.setPixels(d, 0, w, 0, 0, w, h);
        }

        int at(int[] p, int w, int h, float fx, float fy) {
            int x = (int) fx, y = (int) fy;
            if (x < 0) x = 0;
            if (x >= w) x = w - 1;
            if (y < 0) y = 0;
            if (y >= h) y = h - 1;
            return p[y * w + x];
        }

        // ---------- 长按拖动选择 ----------
        @Override
        public boolean dispatchTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    dragX = downX;
                    lastMoveX = downX;
                    dragVx = 0;
                    lastMoveT = System.currentTimeMillis();
                    longActive = false;
                    startLong();
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (longActive) {
                        long t = System.currentTimeMillis();
                        float dt = Math.max(1, t - lastMoveT);
                        dragVx = (e.getX() - lastMoveX) / dt * 1000f;
                        lastMoveX = e.getX();
                        lastMoveT = t;
                        dragX = e.getX();
                        navDragFree(e.getX(), dragVx);
                        return true;
                    }
                    if (Math.abs(e.getX() - downX) > dp(9)) cancelLong();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    cancelLong();
                    if (longActive) {
                        longActive = false;
                        settleLiquid(e.getX(), e.getActionMasked() == MotionEvent.ACTION_CANCEL);
                        return true;
                    }
                    break;
            }
            return super.dispatchTouchEvent(e);
        }

        /** 长按接管后子视图收不到 UP，补一个 CANCEL 免得按压态残留 */
        void cancelChildPress() {
            MotionEvent cn = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL,
                    downX, getHeight() / 2f, 0);
            GlassNav.super.dispatchTouchEvent(cn);
            cn.recycle();
        }

        void startLong() {
            cancelLong();
            longTask = new Runnable() {
                public void run() {
                    longActive = true;
                    touchGlowX = downX;
                    touchGlowA = 0f;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    cancelChildPress();
                    // 不再做鼓起，那是拟物的老路子
                    animateGlow();
                    navDragFree(dragX, 0f);
                }
            };
            h.postDelayed(longTask, 300);
        }

        void cancelLong() {
            if (longTask != null) {
                h.removeCallbacks(longTask);
                longTask = null;
            }
        }

        void animateGlow() {
            final long t0 = System.currentTimeMillis();
            post(new Runnable() {
                public void run() {
                    if (!longActive) {
                        touchGlowA = Math.max(0f, touchGlowA - 0.12f);
                        invalidate();
                        if (touchGlowA > 0) postDelayed(this, 16);
                        return;
                    }
                    float p = Math.min(1f, (System.currentTimeMillis() - t0) / 180f);
                    touchGlowA = p;
                    invalidate();
                    if (p < 1f) postDelayed(this, 16);
                }
            });
        }
    }

    /** 长按拖动时：指示器跟手，靠近某个槽位时被磁吸，快速滑动时拉长 */
    void navDragFree(float x, float vx) {
        if (navBar == null || navIndicator == null) return;
        float w = navBar.getWidth();
        if (w <= 0) return;
        float slotW = w / 4f;

        float cx = x;
        int nearest = (int) Math.floor(x / slotW);
        nearest = Math.max(0, Math.min(3, nearest));
        float target = (nearest + 0.5f) * slotW;
        float d = cx - target;
        float pull = Math.max(0f, 1f - Math.abs(d) / (slotW * 0.9f)) * 0.45f;
        cx -= d * pull;

        float stretch = 1f + 0.42f * Math.min(1f, Math.abs(vx) / 2000f);
        navIndicator.setScaleX(stretch);
        navIndicator.setTranslationX(cx - navIndicator.getWidth() / 2f);
        ((GlassNav) navBar).touchGlowX = cx;
        navBar.refreshGlass();
    }

    /** 松手：弹性吸附到最近的菜单，落位后再切页 */
    void settleLiquid(float x, boolean cancel) {
        if (navBar == null || navIndicator == null) return;
        float w = navBar.getWidth();
        if (w <= 0) return;
        final float slotW = w / 4f;
        int idx = Math.max(0, Math.min(3, (int) Math.floor(x / slotW)));
        final int page = cancel ? curPage : idx;

        final float startCx = navIndicator.getTranslationX() + navIndicator.getWidth() / 2f;
        final float endCx = (page + 0.5f) * slotW;
        final float startScale = navIndicator.getScaleX();



        ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(360);
        va.setInterpolator(new android.view.animation.OvershootInterpolator(1.2f));
        va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator a) {
                float p = (Float) a.getAnimatedValue();
                float cx = startCx + (endCx - startCx) * p;
                navIndicator.setTranslationX(cx - navIndicator.getWidth() / 2f);
                navIndicator.setScaleX(startScale + (1f - startScale) * Math.min(1f, p));
                ((GlassNav) navBar).touchGlowA = Math.max(0f, 1f - p);
                navBar.refreshGlass();
            }
        });
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                ((GlassNav) navBar).touchGlowA = 0f;
                ((GlassNav) navBar).touchGlowX = -1f;
                switchPage(page);
            }
        });
        va.start();
    }

    /** 原地 box blur，横竖各一遍，跑两轮就接近高斯 */
    static void boxBlur(int[] p, int w, int h, int r) {
        int[] t = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sa = 0, sr = 0, sg = 0, sb = 0, n = 0;
                for (int k = -r; k <= r; k++) {
                    int xx = x + k;
                    if (xx < 0) xx = 0;
                    if (xx >= w) xx = w - 1;
                    int c = p[y * w + xx];
                    sa += (c >>> 24);
                    sr += (c >> 16) & 0xFF;
                    sg += (c >> 8) & 0xFF;
                    sb += c & 0xFF;
                    n++;
                }
                t[y * w + x] = ((sa / n) << 24) | ((sr / n) << 16) | ((sg / n) << 8) | (sb / n);
            }
        }
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                int sa = 0, sr = 0, sg = 0, sb = 0, n = 0;
                for (int k = -r; k <= r; k++) {
                    int yy = y + k;
                    if (yy < 0) yy = 0;
                    if (yy >= h) yy = h - 1;
                    int c = t[yy * w + x];
                    sa += (c >>> 24);
                    sr += (c >> 16) & 0xFF;
                    sg += (c >> 8) & 0xFF;
                    sb += c & 0xFF;
                    n++;
                }
                p[y * w + x] = ((sa / n) << 24) | ((sr / n) << 16) | ((sg / n) << 8) | (sb / n);
            }
        }
    }

    /** 页面容器：只在明确横向拖动时接管，落在 SeekBar 上时不抢手势 */
    class SwipeHost extends FrameLayout {
        float downX, downY;
        boolean dragging, lock;
        int slop;
        VelocityTracker vt;

        SwipeHost(Context c) {
            super(c);
            slop = ViewConfiguration.get(c).getTouchSlop();
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    downY = e.getY();
                    dragging = false;
                    lock = overSeekBar(this, e.getRawX(), e.getRawY());
                    if (vt != null) vt.recycle();
                    vt = VelocityTracker.obtain();
                    vt.addMovement(e);
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (vt != null) vt.addMovement(e);
                    if (!lock && !dragging && !swipeAnimating) {
                        float dx = e.getX() - downX;
                        float dy = e.getY() - downY;
                        // 横向位移明显大于纵向才接管，避免抢走 ScrollView 的上下滚动
                        if (Math.abs(dx) > slop * 2 && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                            dragging = true;
                            onSwipeStart(e.getX());
                            return true;
                        }
                    }
                    break;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (vt != null) vt.addMovement(e);
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_MOVE && dragging) {
                onSwipeMove(e.getX());
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                if (dragging) {
                    float vx = 0f;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        vx = vt.getXVelocity();
                    }
                    dragging = false;
                    onSwipeEnd(act == MotionEvent.ACTION_CANCEL ? 0f : vx);
                    return true;
                }
            }
            return super.onTouchEvent(e);
        }
    }

    /** 判断按下点是否落在某个 SeekBar 上 */
    boolean overSeekBar(View v, float sx, float sy) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        if (v instanceof SeekBar) {
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            return sx >= loc[0] && sx <= loc[0] + v.getWidth()
                    && sy >= loc[1] && sy <= loc[1] + v.getHeight();
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (overSeekBar(g.getChildAt(i), sx, sy)) return true;
            }
        }
        return false;
    }

    void onSwipeStart(float x) {
        swipeFrom = curPage;
        swipeTo = curPage;
        swipeStartX = x;
        swipeDx = 0;
    }

    void onSwipeMove(float x) {
        if (pageHost.getWidth() <= 0) return;
        float dx = x - swipeStartX;
        boolean toNext = dx < 0;
        int to = toNext ? swipeFrom + 1 : swipeFrom - 1;
        boolean has = to >= 0 && to < pages.length;
        if (!has) dx *= 0.35f;   // 首尾页阻尼
        swipeTo = has ? to : swipeFrom;
        applySwipe(dx, swipeTo);
    }

    void applySwipe(float dx, int other) {
        float w = pageHost.getWidth();
        if (w <= 0) return;
        swipeDx = dx;
        if (navBar != null) navBar.refreshGlass();

        if (pages[swipeFrom] != null) pages[swipeFrom].setTranslationX(dx);

        boolean has = other >= 0 && other < pages.length && other != swipeFrom;
        if (has) {
            pages[other].setVisibility(View.VISIBLE);
            pages[other].setTranslationX(dx > 0 ? dx - w : dx + w);
        }
        float t = Math.min(1f, Math.abs(dx) / w);
        navDrag(swipeFrom, has ? other : swipeFrom, t);
    }

    /** 指示器跟随手势移动并拉伸：中途最宽，落位时收回原宽 */
    void navDrag(int from, int to, float t) {
        if (navBar == null || navIndicator == null) return;
        float w = navBar.getWidth();
        if (w <= 0) return;
        float slotW = w / 4f;
        float cx = (from + 0.5f) * slotW + (to - from) * slotW * t;
        float scale = 1f + 0.30f * (float) Math.sin(Math.PI * t);
        navIndicator.setScaleX(scale);
        navIndicator.setTranslationX(cx - navIndicator.getWidth() / 2f);

        if (to != from && navItems[to] != null && navItems[from] != null) {
            int out = lerpColor(GREEN, SUB, t);
            int in = lerpColor(SUB, GREEN, t);
            navItems[from].setTextColor(out);
            navIcons[from].setTextColor(out);
            navItems[to].setTextColor(in);
            navIcons[to].setTextColor(in);
        }
    }

    void onSwipeEnd(float vx) {
        float w = pageHost.getWidth();
        if (w <= 0) {
            switchPage(swipeFrom);
            return;
        }
        boolean toNext = swipeDx < 0;
        int to = toNext ? swipeFrom + 1 : swipeFrom - 1;
        boolean has = to >= 0 && to < pages.length;
        boolean commit = has && (Math.abs(swipeDx) > w * 0.26f || Math.abs(vx) > 900f);

        float target = commit ? (toNext ? -w : w) : 0f;
        animateSwipe(swipeDx, target, commit ? to : swipeTo, commit, to);
    }

    void animateSwipe(float fromDx, float toDx, int other, final boolean commit, final int targetPage) {
        swipeAnimating = true;
        ValueAnimator va = ValueAnimator.ofFloat(fromDx, toDx);
        va.setDuration(commit ? 220 : 180);
        va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator a) {
                applySwipe((Float) a.getAnimatedValue(), other);
            }
        });
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                swipeAnimating = false;
                if (commit) {
                    switchPage(targetPage);
                } else {
                    if (pages[swipeFrom] != null) pages[swipeFrom].setTranslationX(0);
                    if (other >= 0 && other < pages.length && other != swipeFrom) {
                        pages[other].setTranslationX(0);
                        if (other != curPage) pages[other].setVisibility(View.GONE);
                    }
                    swipeDx = 0;
                    placeIndicator(curPage);
                }
            }
        });
        va.start();
    }

    /** 首页：概览 + 快捷入口 */
    void buildHomePage(LinearLayout root) {
        TextView title = new TextView(this);
        title.setText("内存哨兵");
        title.setTextColor(TXT);
        title.setTextSize(20);
        title.setTypeface(null, 1);
        root.addView(title);

        // 权限横幅
        LinearLayout bn = card(0xFF2A2110, 14);
        bn.setOrientation(LinearLayout.VERTICAL);
        tvBanner = new TextView(this);
        tvBanner.setTextColor(ORANGE);
        tvBanner.setTextSize(14);
        tvBanner.setTypeface(null, 1);
        tvBanner.setText("正在检测 ROOT 权限…");
        tvBannerSub = new TextView(this);
        tvBannerSub.setTextColor(SUB);
        tvBannerSub.setTextSize(11);
        tvBannerSub.setText("检测中");
        bn.addView(tvBanner);
        bn.addView(tvBannerSub);
        bn.setClickable(true);
        bn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showDetectDetail(); }
        });
        root.addView(bn, lpTop(10));

        // RAM 卡
        LinearLayout ramCard = card(CARD, 16);
        ramCard.setOrientation(LinearLayout.VERTICAL);
        ramCard.setGravity(Gravity.CENTER_HORIZONTAL);
        gaugeRam = new Gauge(this);
        ramCard.addView(gaugeRam, new LinearLayout.LayoutParams(-1, dp(isTablet() ? 240 : 190)));
        sparkRam = new Spark(this);
        sparkRam.setLineColor(BLUE);
        ramCard.addView(sparkRam, new LinearLayout.LayoutParams(-1, dp(46)));
        root.addView(ramCard, lpTop(12));

        // 快捷操作
        LinearLayout quick = card(CARD, 16);
        quick.setOrientation(LinearLayout.VERTICAL);
        quick.addView(sectionTitle("快捷操作", GREEN));

        tvSvcState = new TextView(this);
        tvSvcState.setTextColor(SUB);
        tvSvcState.setTextSize(11);
        tvSvcState.setPadding(0, 0, 0, dp(8));
        tvSvcState.setText("内存守护未启动");
        quick.addView(tvSvcState);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        smallBtn(row1, "暂停刷新");
        smallBtn(row1, "立即刷新");
        smallBtn(row1, "1 秒");
        smallBtn(row1, "3 秒");
        quick.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(8), 0, 0);

        Button bLearn = navBtn("学习与分层 →");
        bLearn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { switchPage(3); }
        });
        row2.addView(bLearn, new LinearLayout.LayoutParams(-1, -2));
        quick.addView(row2);

        root.addView(quick, lpTop(12));

        // 状态摘要
        LinearLayout sum = card(CARD, 16);
        sum.setOrientation(LinearLayout.VERTICAL);
        sum.addView(sectionTitle("当前状态", BLUE));
        tvHomeSummary = new TextView(this);
        tvHomeSummary.setTextColor(SUB);
        tvHomeSummary.setTextSize(11);
        tvHomeSummary.setLineSpacing(dp(3), 1f);
        tvHomeSummary.setText("—");
        sum.addView(tvHomeSummary);
        root.addView(sum, lpTop(12));
    }

    /** 监控：ZRAM / SWAP / LMK / 刷新 */
    void buildMonitorPage(LinearLayout root) {
        TextView h = new TextView(this);
        h.setText("实时监控");
        h.setTextColor(TXT);
        h.setTextSize(18);
        h.setTypeface(null, 1);
        root.addView(h);

        cardZram = card(CARD, 16);
        cardZram.setOrientation(LinearLayout.VERTICAL);
        cardZram.addView(sectionTitle("ZRAM  压缩交换", BLUE));
        zRow1 = row(cardZram, "物理占用", "—");
        zRow2 = row(cardZram, "压缩前数据", "—");
        zRow3 = row(cardZram, "压缩比", "—");
        zRow4 = row(cardZram, "算法 / 总大小", "—");
        sparkZram = new Spark(this);
        sparkZram.setLineColor(PURPLE);
        cardZram.addView(sparkZram, new LinearLayout.LayoutParams(-1, dp(40)));
        root.addView(cardZram, lpTop(0));

        cardSwap = card(CARD, 16);
        cardSwap.setOrientation(LinearLayout.VERTICAL);
        cardSwap.addView(sectionTitle("SWAP  交换分区", ORANGE));
        swapList = new LinearLayout(this);
        swapList.setOrientation(LinearLayout.VERTICAL);
        cardSwap.addView(swapList);
        root.addView(cardSwap, lpTop(12));

        buildLmkCard(root);

        LinearLayout ctrl = new LinearLayout(this);
        ctrl.setOrientation(LinearLayout.HORIZONTAL);
        ctrl.setPadding(0, dp(16), 0, 0);
        btnPause = smallBtn(ctrl, "暂停刷新");
        smallBtn(ctrl, "立即刷新");
        smallBtn(ctrl, "1 秒");
        smallBtn(ctrl, "3 秒");
        root.addView(ctrl);

        tvFoot = new TextView(this);
        tvFoot.setTextColor(SUB);
        tvFoot.setTextSize(10);
        tvFoot.setPadding(0, dp(14), 0, 0);
        root.addView(tvFoot);
    }

    /** 策略：自动策略链 + 存活加固 + ZRAM 操作 */
    void buildPolicyPage(LinearLayout root) {
        TextView h = new TextView(this);
        h.setText("策略");
        h.setTextColor(TXT);
        h.setTextSize(18);
        h.setTypeface(null, 1);
        root.addView(h);

        buildAutoCard(root);
        buildGuardCard(root);

        cardAct = card(CARD, 16);
        cardAct.setOrientation(LinearLayout.VERTICAL);
        cardAct.addView(sectionTitle("ZRAM / SWAP 手动操作", GREEN));
        btnForceRO = new Button(this);
        btnForceRO.setAllCaps(false);
        btnForceRO.setTextSize(12);
        btnForceRO.setTextColor(TXT);
        GradientDrawable gg = new GradientDrawable();
        gg.setColor(0xFF2A2110);
        gg.setCornerRadius(dp(12));
        btnForceRO.setBackground(gg);
        btnForceRO.setPadding(dp(14), dp(10), dp(14), dp(10));
        btnForceRO.setText("强制只读");
        btnForceRO.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                forceRO = !forceRO;
                applyMode(mode == ROOT_PERM ? "持久 ROOT 已生效" : "当前权限级别受限");
            }
        });
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
        flp.bottomMargin = dp(6);
        cardAct.addView(btnForceRO, flp);

        actBtn(cardAct, "重置 ZRAM", 1);
        actBtn(cardAct, "关闭 ZRAM 交换", 2);
        actBtn(cardAct, "重新开启 ZRAM 交换", 3);
        actBtn(cardAct, "切换压缩算法", 4);
        actBtn(cardAct, "设置 ZRAM 大小", 5);
        actBtn(cardAct, "开关内存融合", 6);
        root.addView(cardAct, lpTop(12));
    }

    /** 学习页：模块状态 + 事件流 + 评分，全部内联，不再跳二级页面 */
    void buildLearnPage(LinearLayout root) {
        TextView h = new TextView(this);
        h.setText("学习");
        h.setTextColor(TXT);
        h.setTextSize(18);
        h.setTypeface(null, 1);
        root.addView(h);

        // 状态
        LinearLayout c1 = card(CARD, 16);
        c1.setOrientation(LinearLayout.VERTICAL);
        c1.addView(sectionTitle("运行状态", BLUE));
        tvLearnModule = new TextView(this);
        tvLearnModule.setTextSize(13);
        tvLearnModule.setTextColor(SUB);
        tvLearnModule.setText("模块：检测中…");
        c1.addView(tvLearnModule);

        tvLearnStat = new TextView(this);
        tvLearnStat.setTextSize(13);
        tvLearnStat.setTextColor(SUB);
        tvLearnStat.setLineSpacing(dp(3), 1f);
        tvLearnStat.setPadding(0, dp(6), 0, 0);
        tvLearnStat.setText("—");
        c1.addView(tvLearnStat);
        root.addView(c1, lpTop(10));

        // 事件流
        LinearLayout c2 = card(CARD, 16);
        c2.setOrientation(LinearLayout.VERTICAL);
        c2.addView(sectionTitle("事件流", PURPLE));

        cbLearnDebug = new CheckBox(this);
        cbLearnDebug.setText("显示");
        cbLearnDebug.setTextColor(TXT);
        cbLearnDebug.setTextSize(12);
        cbLearnDebug.setChecked(getSharedPreferences("memsentinel", MODE_PRIVATE)
                .getBoolean("debug", false));
        cbLearnDebug.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean on) {
                getSharedPreferences("memsentinel", MODE_PRIVATE)
                        .edit().putBoolean("debug", on).apply();
                refreshLearn();
            }
        });
        c2.addView(cbLearnDebug);

        boxLearnEvents = new LinearLayout(this);
        boxLearnEvents.setOrientation(LinearLayout.VERTICAL);
        c2.addView(boxLearnEvents);
        root.addView(c2, lpTop(12));

        // 评分
        LinearLayout c3 = card(CARD, 16);
        c3.setOrientation(LinearLayout.VERTICAL);
        c3.addView(sectionTitle("应用评分", GREEN));

        boxLearnScores = new LinearLayout(this);
        boxLearnScores.setOrientation(LinearLayout.VERTICAL);
        c3.addView(boxLearnScores);

        Button reset = navBtn("清空学习数据");
        reset.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("清空学习数据")
                        .setMessage("打分与策略记录会被删除，白名单不受影响。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                Brain.reset(MainActivity.this);
                                refreshLearn();
                            }
                        }).show();
            }
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = dp(10);
        c3.addView(reset, rlp);
        root.addView(c3, lpTop(12));
    }

    void refreshLearn() {
        if (tvLearnModule == null) return;

        long seen = getSharedPreferences("memsentinel", MODE_PRIVATE).getLong("modulePingSeen", 0L);
        long ago = System.currentTimeMillis() - seen;
        if (seen > 0 && ago < 90000L) {
            tvLearnModule.setText("模块 · 运行中（心跳 " + (ago / 1000) + " 秒前）");
            tvLearnModule.setTextColor(GREEN);
        } else if (seen > 0) {
            tvLearnModule.setText("模块 · 心跳中断 " + (ago / 60000) + " 分钟");
            tvLearnModule.setTextColor(ORANGE);
        } else {
            tvLearnModule.setText("模块 · 未连接");
            tvLearnModule.setTextColor(ORANGE);
        }

        android.content.SharedPreferences sp = getSharedPreferences("memsentinel", MODE_PRIVATE);
        int exempt = sp.getInt("moduleExempt", 0);
        int adjFix = sp.getInt("moduleAdjFix", 0);
        int blocked = sp.getInt("moduleBlocked", 0);
        tvLearnStat.setText("拉回 ADJ " + adjFix + " 次\n阻止冻结 " + exempt + " 次\n拦截强杀 " + blocked + " 次");

        // 事件
        boxLearnEvents.removeAllViews();
        boolean dbg = sp.getBoolean("debug", false);
        if (!dbg) {
            TextView t = new TextView(this);
            t.setText("已关闭");
            t.setTextSize(12);
            t.setTextColor(SUB);
            boxLearnEvents.addView(t);
        } else {
            TextView flow = new TextView(this);
            flow.setTextSize(11);
            flow.setTextColor(SUB);
            flow.setTypeface(android.graphics.Typeface.MONOSPACE);
            java.util.List<String> ev = Brain.EVENTS;
            if (ev.isEmpty()) {
                flow.setText("暂无事件");
            } else {
                StringBuilder sb = new StringBuilder();
                int from = Math.max(0, ev.size() - 12);
                for (int i = ev.size() - 1; i >= from; i--) sb.append(ev.get(i)).append('\n');
                flow.setText(sb.toString());
            }
            boxLearnEvents.addView(flow);
        }

        // 评分列表
        boxLearnScores.removeAllViews();
        java.util.List<Brain.Rec> list = Brain.ranked(this);
        if (list.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("暂无记录");
            t.setTextSize(12);
            t.setTextColor(SUB);
            boxLearnScores.addView(t);
            return;
        }
        int n = Math.min(list.size(), 20);
        for (int i = 0; i < n; i++) {
            final Brain.Rec r = list.get(i);
            int pol = Brain.policyOf(r);

            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(dp(12), dp(11), dp(12), dp(11));
            GradientDrawable g = new GradientDrawable();
            g.setColor(0x14FFFFFF);
            g.setCornerRadius(dp(12));
            line.setBackground(g);

            TextView name = new TextView(this);
            name.setText(learnLabel(r.pkg));
            name.setTextColor(TXT);
            name.setTextSize(13);
            line.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView sc = new TextView(this);
            sc.setText(String.valueOf(Brain.score(r)));
            sc.setTextColor(pol == Brain.POLICY_LIVE ? GREEN
                    : pol == Brain.POLICY_TOMB ? ORANGE : SUB);
            sc.setTextSize(13);
            sc.setTypeface(null, 1);
            line.addView(sc);

            TextView pn = new TextView(this);
            boolean inTomb = AutoService.tombPkgs.contains(r.pkg);
            pn.setText("  " + (inTomb ? "墓碑中" : Brain.policyName(pol)));
            pn.setTextColor(inTomb ? RED : SUB);
            pn.setTextSize(11);
            line.addView(pn);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(6);
            boxLearnScores.addView(line, lp);

            line.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { openLearnPolicy(r); }
            });
        }
    }

    void openLearnPolicy(final Brain.Rec r) {
        final boolean inTomb = AutoService.tombPkgs.contains(r.pkg);
        final String tombItem = inTomb ? "移出主动墓碑" : "加入主动墓碑";
        final String[] items = {"打分详情", "常驻保活", "系统管理", "放任", "恢复自动判定", "永不推荐", tombItem};
        new AlertDialog.Builder(this)
                .setTitle(learnLabel(r.pkg))
                .setItems(items, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (w == 0) {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle(learnLabel(r.pkg))
                                    .setMessage(Brain.explain(r))
                                    .setPositiveButton("知道了", null)
                                    .show();
                            return;
                        }
                        if (w == 1) Brain.setVerdict(MainActivity.this, r.pkg, Brain.POLICY_LIVE);
                        else if (w == 2) Brain.setVerdict(MainActivity.this, r.pkg, Brain.POLICY_TOMB);
                        else if (w == 3) Brain.setVerdict(MainActivity.this, r.pkg, Brain.POLICY_FREE);
                        else if (w == 4) Brain.setVerdict(MainActivity.this, r.pkg, -1);
                        else if (w == 5) Brain.rejectPkg(MainActivity.this, r.pkg);
                        else {
                            if (!inTomb && !AutoService.tombActive) {
                                toast("先在「策略」页开启主动墓碑");
                                return;
                            }
                            if (!inTomb && AutoService.white.contains(r.pkg)) {
                                // 白名单优先级更高，模块侧会直接跳过冻结，加了也不生效
                                new AlertDialog.Builder(MainActivity.this)
                                        .setTitle(learnLabel(r.pkg))
                                        .setMessage("该应用在常驻白名单里。白名单优先于墓碑，"
                                                + "模块会跳过冻结，加入名单也不会生效。")
                                        .setPositiveButton("移出白名单并加入", new DialogInterface.OnClickListener() {
                                            public void onClick(DialogInterface d2, int w2) {
                                                AutoService.white.remove(r.pkg);
                                                AutoService.tombPkgs.add(r.pkg);
                                                AutoService.savePrefs(MainActivity.this);
                                                toast("已移出白名单并加入墓碑名单");
                                                refreshLearn();
                                            }
                                        })
                                        .setNegativeButton("取消", null)
                                        .show();
                                return;
                            }
                            if (inTomb) AutoService.tombPkgs.remove(r.pkg);
                            else AutoService.tombPkgs.add(r.pkg);
                            AutoService.savePrefs(MainActivity.this);
                            toast(inTomb ? "已移出墓碑名单" : "已加入墓碑名单，超时后自动解冻");
                        }
                        refreshLearn();
                    }
                }).show();
    }

    String learnLabel(String pkg) {
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence l = pm.getApplicationLabel(ai);
            return l == null ? pkg : l.toString();
        } catch (Throwable t) {
            return pkg;
        }
    }

    Button navBtn(String text) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(11);
        b.setTextColor(TXT);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD2);
        g.setCornerRadius(dp(10));
        b.setBackground(g);
        return b;
    }

    // ================= 自动内存管理卡片（v1.5 策略链） =================
    void buildAutoCard(LinearLayout root) {
        LinearLayout c = card(CARD, 16);
        c.setOrientation(LinearLayout.VERTICAL);
        c.addView(sectionTitle("内存守护 · 优先保后台", GREEN));

        swAuto = new Switch(this);
        swAuto.setText("开启内存守护");
        swAuto.setTextColor(TXT);
        swAuto.setTextSize(12);
        swAuto.setChecked(AutoService.enabled);
        swAuto.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean on) {
                if (on && mode == ROOT_NONE) {
                    toast("无 ROOT 无法管理系统进程，请先取得 root");
                    b.setChecked(false);
                    return;
                }
                AutoService.enabled = on;
                AutoService.savePrefs(MainActivity.this);
                Intent it = new Intent(MainActivity.this, AutoService.class);
                if (on) {
                    if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(it);
                    else startService(it);
                    toast("内存守护已启动");
                } else {
                    stopService(it);
                    PersistJobService.cancel(MainActivity.this);
                    toast("内存守护已停止");
                }
            }
        });
        c.addView(swAuto);

        cbPause = toggle(c, "暂停全部自动动作", AutoService.paused, new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean on) {
                AutoService.paused = on;
                AutoService.savePrefs(MainActivity.this);
            }
        });

        TextView t1 = new TextView(this);
        t1.setText("① 后台节流");
        t1.setTextColor(BLUE);
        t1.setTextSize(12);
        t1.setTypeface(null, 1);
        t1.setPadding(0, dp(10), 0, 0);
        c.addView(t1);
        cbThrottle = toggle(c, "冻结后台唤醒", AutoService.stageThrottle,
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        AutoService.stageThrottle = on;
                        AutoService.savePrefs(MainActivity.this);
                    }
                });

        TextView t2 = new TextView(this);
        t2.setText("② Trim 瘦身");
        t2.setTextColor(PURPLE);
        t2.setTextSize(12);
        t2.setTypeface(null, 1);
        t2.setPadding(0, dp(8), 0, 0);
        c.addView(t2);
        cbTrim = toggle(c, "通知释放缓存", AutoService.stageTrim,
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        AutoService.stageTrim = on;
                        AutoService.savePrefs(MainActivity.this);
                    }
                });

        TextView t3 = new TextView(this);
        t3.setText("③ 文件缓存回收");
        t3.setTextColor(ORANGE);
        t3.setTextSize(12);
        t3.setTypeface(null, 1);
        t3.setPadding(0, dp(8), 0, 0);
        c.addView(t3);
        cbDrop = toggle(c, "释放内核文件缓存", AutoService.stageDropCache,
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        if (on && mode != ROOT_PERM) {
                            toast("仅永久 ROOT 支持自动执行，当前可用下方手动按钮");
                            b.setChecked(false);
                            return;
                        }
                        AutoService.stageDropCache = on;
                        AutoService.savePrefs(MainActivity.this);
                    }
                });

        TextView t5 = new TextView(this);
        t5.setText("④ 兜底逐出（最后防线）");
        t5.setTextColor(RED);
        t5.setTextSize(12);
        t5.setTypeface(null, 1);
        t5.setPadding(0, dp(8), 0, 0);
        c.addView(t5);
        cbEvict = toggle(c, "ZRAM 临近打满时清理后台", AutoService.stageEvict,
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        AutoService.stageEvict = on;
                        AutoService.savePrefs(MainActivity.this);
                    }
                });

        cbProtect = toggle(c, "白名单降低 OOM 优先级", AutoService.protectWhite,
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        AutoService.protectWhite = on;
                        AutoService.savePrefs(MainActivity.this);
                    }
                });

        toggle(c, "模块实时覆盖 adj", AutoService.overrideAdj,
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        AutoService.overrideAdj = on;
                        AutoService.savePrefs(MainActivity.this);
                        toast(on ? "系统改写 adj 后会被立即拉回" : "改为仅定时校正");
                    }
                });

        toggle(c, "阻止系统冻结常驻应用", AutoService.freezeExempt,
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        AutoService.freezeExempt = on;
                        AutoService.savePrefs(MainActivity.this);
                        toast(on ? "常驻应用不再被系统冻结" : "恢复系统默认冻结行为");
                    }
                });

        toggle(c, "拦截强杀白名单 App", AutoService.blockKill,
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        AutoService.blockKill = on;
                        AutoService.savePrefs(MainActivity.this);
                        if (on) toast("已开启：应用内「停止运行」也会被拦");
                    }
                });

        // ---------- 主动墓碑（试验） ----------
        TextView tbTitle = new TextView(this);
        tbTitle.setText("⑤ 主动墓碑");
        tbTitle.setTextColor(RED);
        tbTitle.setTextSize(12);
        tbTitle.setTypeface(null, 1);
        tbTitle.setPadding(0, dp(10), 0, 0);
        c.addView(tbTitle);

        // 平台能力 + 模块心跳：这两行决定「墓碑到底能不能用」
        tvTombCap = new TextView(this);
        tvTombCap.setTextSize(10);
        tvTombCap.setTextColor(SUB);
        tvTombCap.setPadding(0, dp(6), 0, dp(2));
        c.addView(tvTombCap);

        tvTombMod = new TextView(this);
        tvTombMod.setTextSize(10);
        tvTombMod.setTextColor(SUB);
        tvTombMod.setPadding(0, 0, 0, dp(4));
        c.addView(tvTombMod);

        Button bThawAll = new Button(this);
        bThawAll.setText("紧急解冻（root 直写，不依赖模块）");
        bThawAll.setAllCaps(false);
        bThawAll.setTextSize(11);
        bThawAll.setTextColor(ORANGE);
        GradientDrawable gta = new GradientDrawable();
        gta.setColor(CARD2);
        gta.setCornerRadius(dp(10));
        bThawAll.setBackground(gta);
        bThawAll.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (mode == ROOT_NONE) { toast("需要 root 才能直接解冻"); return; }
                toast("正在解冻…");
                new Thread(new Runnable() {
                    public void run() {
                        final String r = RootTomb.emergencyThaw(rootShell(),
                                new ArrayList<String>(AutoService.tombPkgs));
                        runOnUiThread(new Runnable() {
                            public void run() {
                                toast(r);
                                scanTombOnce(null);
                            }
                        });
                    }
                }, "thawAll").start();
            }
        });
        LinearLayout.LayoutParams tal = new LinearLayout.LayoutParams(-1, -2);
        tal.topMargin = dp(4);
        c.addView(bThawAll, tal);

        toggle(c, "启用主动墓碑", AutoService.tombActive,
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(final CompoundButton b, boolean on) {
                        // 程序化 setChecked 不再走确认流程，否则会递归弹窗
                        if (tombSwitchBusy) return;
                        if (!on) {
                            applyTombSwitch(b, false);
                            toast("已关闭：正在冻结的应用将被全部解冻");
                            return;
                        }
                        if (!moduleAlive()) {
                            applyTombSwitch(b, false);
                            toast("模块钩子未运行，墓碑不会生效。请先确认 LSPosed 已注入系统框架。");
                            return;
                        }
                        if (mode == ROOT_TEMP) {
                            // 临时 root：先把开关复原，弹窗确认后直接落地，
                            // 绝不再靠 setChecked(true) 触发回调（那会再次弹窗）
                            applyTombSwitch(b, false);
                            new android.app.AlertDialog.Builder(MainActivity.this)
                                    .setTitle("临时 ROOT 环境提示")
                                    .setMessage("当前是受限 ROOT（多为临时 LKM）。\n\n"
                                            + "· 模块在重启后会失效，已冻结的应用需要用 root 紧急解冻\n"
                                            + "· 冻结能力取决于内核是否开放 cgroup 冻结器，与 root 是否永久无关\n"
                                            + "· 建议先点「检查冻结状态」确认真的冻住，再离开页面\n\n"
                                            + "确认仍要开启吗？")
                                    .setNegativeButton("取消", null)
                                    .setPositiveButton("开启", new android.content.DialogInterface.OnClickListener() {
                                        public void onClick(android.content.DialogInterface d, int w) {
                                            applyTombSwitch(b, true);
                                            toast("已开启：缓存的指定应用会被冻结");
                                        }
                                    }).show();
                            return;
                        }
                        applyTombSwitch(b, true);
                        toast("已开启：缓存的指定应用会被冻结");
                    }
                });

        LinearLayout tbBtns = new LinearLayout(this);
        tbBtns.setOrientation(LinearLayout.HORIZONTAL);
        tbBtns.setPadding(0, dp(6), 0, dp(4));

        Button bTombAdd = new Button(this);
        bTombAdd.setText("添加冻结应用");
        bTombAdd.setAllCaps(false);
        bTombAdd.setTextSize(11);
        bTombAdd.setTextColor(TXT);
        GradientDrawable gtb = new GradientDrawable();
        gtb.setColor(CARD2);
        gtb.setCornerRadius(dp(10));
        bTombAdd.setBackground(gtb);
        bTombAdd.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { AppPicker.show(MainActivity.this, 1); }
        });

        Button bTombClear = new Button(this);
        bTombClear.setText("清空冻结清单");
        bTombClear.setAllCaps(false);
        bTombClear.setTextSize(11);
        bTombClear.setTextColor(TXT);
        GradientDrawable gcl2 = new GradientDrawable();
        gcl2.setColor(CARD2);
        gcl2.setCornerRadius(dp(10));
        bTombClear.setBackground(gcl2);
        bTombClear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                AutoService.tombPkgs.clear();
                AutoService.savePrefs(MainActivity.this);
                refreshTombList();
                toast("清单已清空，正在冻结的会在下一轮解冻");
            }
        });

        tbBtns.addView(bTombAdd, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1f);
        clp.leftMargin = dp(6);
        tbBtns.addView(bTombClear, clp);
        c.addView(tbBtns);

        Button bTimeout = new Button(this);
        bTimeout.setAllCaps(false);
        bTimeout.setTextSize(11);
        bTimeout.setTextColor(TXT);
        GradientDrawable gto = new GradientDrawable();
        gto.setColor(CARD2);
        gto.setCornerRadius(dp(10));
        bTimeout.setBackground(gto);
        bTimeout.setText("超时解冻 · " + AutoService.tombTimeoutMin + " 分钟");
        bTimeout.setTag(bTimeout);
        bTimeout.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String[] names = {"10 分钟", "20 分钟", "30 分钟", "60 分钟", "120 分钟", "240 分钟"};
                final int[] vals = {10, 20, 30, 60, 120, 240};
                int cur = 2;
                for (int i = 0; i < vals.length; i++) if (vals[i] == AutoService.tombTimeoutMin) cur = i;
                new android.app.AlertDialog.Builder(MainActivity.this)
                        .setTitle("冻结多久后自动解冻")
                        .setSingleChoiceItems(names, cur, new android.content.DialogInterface.OnClickListener() {
                            public void onClick(android.content.DialogInterface d, int which) {
                                AutoService.tombTimeoutMin = vals[which];
                                AutoService.savePrefs(MainActivity.this);
                                d.dismiss();
                                rebuildTomb();
                            }
                        })
                        .show();
            }
        });
        c.addView(bTimeout);

        Button bTombCheck = new Button(this);
        bTombCheck.setAllCaps(false);
        bTombCheck.setTextSize(11);
        bTombCheck.setTextColor(TXT);
        GradientDrawable gck = new GradientDrawable();
        gck.setColor(CARD2);
        gck.setCornerRadius(dp(10));
        bTombCheck.setBackground(gck);
        bTombCheck.setText("检查冻结状态（读 cgroup 内核事实）");
        bTombCheck.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (mode == ROOT_NONE) { toast("需要 root 才能读系统进程表"); return; }
                if (tombChecking) { toast("正在检查…"); return; }
                checkTombFrozen();
            }
        });
        LinearLayout.LayoutParams ckl = new LinearLayout.LayoutParams(-1, -2);
        ckl.topMargin = dp(6);
        c.addView(bTombCheck, ckl);

        CheckBox cbSig = new CheckBox(this);
        cbSig.setText("实验性：SIGSTOP 停进程（不推荐，不冻结 binder）");
        cbSig.setTextSize(11);
        cbSig.setTextColor(TXT);
        cbSig.setChecked(AutoService.tombSigStop);
        cbSig.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean v) {
                AutoService.tombSigStop = v;
                AutoService.savePrefs(MainActivity.this);
                toast(v ? "已切换为信号冻结：不依赖系统冻结接口"
                        : "已切回系统冻结接口");
            }
        });
        c.addView(cbSig);

        TextView tvSigTip = new TextView(this);
        tvSigTip.setText("默认走系统自己的冻结入口（与 adb 命令 am freeze 相同）："
                + "系统会一并冻结 binder，并登记冻结状态，应用回到前台时系统能自己解冻。"
                + "SIGSTOP 只停线程、不冻结 binder，别的应用调用它时会卡死，所以只作实验用。");
        tvSigTip.setTextSize(10);
        tvSigTip.setTextColor(SUB);
        tvSigTip.setPadding(0, dp(2), 0, dp(4));
        c.addView(tvSigTip);

        Button bTombDump = new Button(this);
        bTombDump.setText("导出进程表（诊断用）");
        bTombDump.setAllCaps(false);
        bTombDump.setTextSize(12);
        bTombDump.setTextColor(SUB);
        GradientDrawable gd0 = new GradientDrawable();
        gd0.setColor(CARD2);
        gd0.setCornerRadius(dp(10));
        bTombDump.setBackground(gd0);
        bTombDump.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { exportTombDump(); }
        });
        c.addView(bTombDump, new LinearLayout.LayoutParams(-1, -2));

        Button bModLog = new Button(this);
        bModLog.setText("导出模块日志");
        bModLog.setAllCaps(false);
        bModLog.setTextSize(12);
        bModLog.setTextColor(SUB);
        GradientDrawable gdl = new GradientDrawable();
        gdl.setColor(CARD2);
        gdl.setCornerRadius(dp(10));
        bModLog.setBackground(gdl);
        bModLog.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { exportModuleLog(); }
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
        mlp.topMargin = dp(6);
        c.addView(bModLog, mlp);

        CheckBox cbLive = new CheckBox(this);
        cbLive.setText("实时监控冻结状态（每 4 秒）");
        cbLive.setTextSize(11);
        cbLive.setTextColor(TXT);
        cbLive.setChecked(tombLive);
        cbLive.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean v) {
                if (v) startTombLive(); else stopTombLive();
            }
        });
        c.addView(cbLive);

        tombListBox = new LinearLayout(this);
        tombListBox.setOrientation(LinearLayout.VERTICAL);
        c.addView(tombListBox);

        // 首次进入墓碑页就探测一次平台能力，否则表头一直停在「探测中」
        if (!tombScanning && tombCapText.length() == 0) scanTombOnce(null);

        tvLightV = new TextView(this);
        tvLightV.setTextColor(TXT);
        tvLightV.setTextSize(12);
        tvLightV.setPadding(0, dp(12), 0, 0);
        c.addView(tvLightV);
        sbLight = new SeekBar(this);
        sbLight.setMax(29);
        sbLight.setProgress((AutoService.lightMB - 300) / 100);
        sbLight.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean u) {
                AutoService.lightMB = 300 + p * 100;
                updateThresholdText();
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { AutoService.savePrefs(MainActivity.this); }
        });
        c.addView(sbLight);

        tvHeavyV = new TextView(this);
        tvHeavyV.setTextColor(TXT);
        tvHeavyV.setTextSize(12);
        tvHeavyV.setPadding(0, dp(10), 0, 0);
        c.addView(tvHeavyV);
        sbHeavy = new SeekBar(this);
        sbHeavy.setMax(19);
        sbHeavy.setProgress((AutoService.heavyMB - 100) / 50);
        sbHeavy.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean u) {
                AutoService.heavyMB = 100 + p * 50;
                if (AutoService.heavyMB > AutoService.lightMB - 100) {
                    AutoService.heavyMB = AutoService.lightMB - 100;
                }
                updateThresholdText();
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { AutoService.savePrefs(MainActivity.this); }
        });
        c.addView(sbHeavy);
        updateThresholdText();

        tvAutoState = new TextView(this);
        tvAutoState.setTextColor(SUB);
        tvAutoState.setTextSize(11);
        tvAutoState.setPadding(0, dp(10), 0, 0);
        c.addView(tvAutoState);

        tvCand = new TextView(this);
        tvCand.setTextColor(SUB);
        tvCand.setTextSize(11);
        c.addView(tvCand);

        tvChain = new TextView(this);
        tvChain.setTextColor(SUB);
        tvChain.setTextSize(11);
        c.addView(tvChain);

        tvAutoLog = new TextView(this);
        tvAutoLog.setTextColor(0xFF9FB4CC);
        tvAutoLog.setTextSize(10);
        tvAutoLog.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvAutoLog.setPadding(dp(8), dp(8), dp(8), dp(8));
        GradientDrawable lg = new GradientDrawable();
        lg.setColor(0xFF0B0E13);
        lg.setCornerRadius(dp(10));
        tvAutoLog.setBackground(lg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        c.addView(tvAutoLog, lp);

        tvAutoLog.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showFullLog(); }
        });

        TextView more = new TextView(this);
        more.setText("查看完整日志 →");
        more.setTextColor(BLUE);
        more.setTextSize(10);
        more.setPadding(dp(4), dp(6), 0, 0);
        more.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showFullLog(); }
        });
        c.addView(more);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(8), 0, 0);
        Button bDrop = new Button(this);
        bDrop.setText("立即释放文件缓存");
        bDrop.setAllCaps(false);
        bDrop.setTextSize(11);
        bDrop.setTextColor(TXT);
        GradientDrawable g0 = new GradientDrawable();
        g0.setColor(CARD2);
        g0.setCornerRadius(dp(10));
        bDrop.setBackground(g0);
        bDrop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { manualDropCache(); }
        });
        Button bAdd = new Button(this);
        bAdd.setText("添加白名单");
        bAdd.setAllCaps(false);
        bAdd.setTextSize(11);
        bAdd.setTextColor(TXT);
        GradientDrawable g1 = new GradientDrawable();
        g1.setColor(CARD2);
        g1.setCornerRadius(dp(10));
        bAdd.setBackground(g1);
        bAdd.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { AppPicker.show(MainActivity.this); }
        });
        bAdd.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                askWhite();
                return true;
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, -2, 1f);
        blp.rightMargin = dp(6);
        btns.addView(bDrop, blp);
        btns.addView(bAdd, new LinearLayout.LayoutParams(0, -2, 1f));
        c.addView(btns);

        Button bView = new Button(this);
        bView.setText("查看白名单");
        bView.setAllCaps(false);
        bView.setTextSize(11);
        bView.setTextColor(TXT);
        GradientDrawable g2 = new GradientDrawable();
        g2.setColor(CARD2);
        g2.setCornerRadius(dp(10));
        bView.setBackground(g2);
        bView.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                StringBuilder sb = new StringBuilder();
                for (String w : AutoService.white) {
                    sb.append(appLabel(w)).append("\n    ").append(w).append("\n\n");
                }
                new AlertDialog.Builder(MainActivity.this).setTitle("白名单（不节流 / 不清理 / 优先保护）")
                        .setMessage(sb.length() == 0 ? "空\n\n点「添加白名单」从应用列表里选" : sb.toString())
                        .setPositiveButton("知道了", null)
                        .setNeutralButton("手动输入包名", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int i) { askWhite(); }
                        })
                        .show();
            }
        });
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2);
        vlp.topMargin = dp(6);
        c.addView(bView, vlp);

        root.addView(c, lpTop(12));
    }

    CheckBox toggle(LinearLayout parent, String text, boolean checked, CompoundButton.OnCheckedChangeListener l) {
        CheckBox cb = new CheckBox(this);
        cb.setText(text);
        cb.setTextColor(TXT);
        cb.setTextSize(12);
        cb.setChecked(checked);
        cb.setOnCheckedChangeListener(l);
        parent.addView(cb);
        return cb;
    }

    void manualDropCache() {
        final String tip = mode == ROOT_PERM
                ? "将执行 echo 3 > /proc/sys/vm/drop_caches，释放内核文件缓存。\n不会减少任何 App 的内存占用，只会让之后的文件读取稍慢一点。"
                : "当前为受限 ROOT：该操作属于内核写入，本软件不会自动执行。\n手动执行存在极小概率触发内核不稳定，建议内存压力不大时不要用。";
        new AlertDialog.Builder(this).setTitle("释放文件缓存")
                .setMessage(tip)
                .setNegativeButton("取消", null)
                .setPositiveButton("执行", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { doDropCache(); }
                }).show();
    }

    void doDropCache() {
        new Thread(new Runnable() {
            public void run() {
                String out = execOnce(new String[]{"su", "-c", "echo 3 > /proc/sys/vm/drop_caches && echo DONE"}, 6000);
                final String msg = out != null && out.contains("DONE") ? "文件缓存已释放" : "执行失败（权限或内核限制）";
                AutoService.log(msg + "（手动）");
                ui.post(new Runnable() {
                    public void run() {
                        toast(msg);
                        new Thread(new Runnable() { public void run() { tick(); } }).start();
                    }
                });
            }
        }).start();
    }

    // ================= LMK 观测 =================
    void buildLmkCard(LinearLayout root) {
        LinearLayout c = card(CARD, 16);
        c.setOrientation(LinearLayout.VERTICAL);
        c.addView(sectionTitle("LMK 观测", RED));

        tvLmkProps = new TextView(this);
        tvLmkProps.setTextColor(TXT);
        tvLmkProps.setTextSize(11);
        tvLmkProps.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvLmkProps.setPadding(0, dp(8), 0, 0);
        tvLmkProps.setText("未读取");
        c.addView(tvLmkProps);

        tvLmkKills = new TextView(this);
        tvLmkKills.setTextColor(0xFF9FB4CC);
        tvLmkKills.setTextSize(10);
        tvLmkKills.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvLmkKills.setPadding(dp(8), dp(8), dp(8), dp(8));
        GradientDrawable lg = new GradientDrawable();
        lg.setColor(0xFF0B0E13);
        lg.setCornerRadius(dp(10));
        tvLmkKills.setBackground(lg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        c.addView(tvLmkKills, lp);
        tvLmkKills.setText("暂无查杀记录");

        tvModule = new TextView(this);
        tvModule.setTextColor(SUB);
        tvModule.setTextSize(11);
        tvModule.setPadding(0, dp(8), 0, 0);
        c.addView(tvModule);
        refreshModuleState();

        Button b = guardBtn(c, "刷新观测数据");
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { loadLmk(); }
        });

        root.addView(c, lpTop(12));
    }

    /**
     * 三层判定：装没装 → 是不是合法 Xposed 模块 → 钩子到底跑没跑。
     * 第三层靠模块心跳，这是唯一能反映「Zygisk 是否注入成功」的功能信号：
     * 整机重启后临时 LKM 掉了、Zygisk 没加载，心跳会自然中断。
     */
    void refreshModuleState() {
        if (tvModule == null) return;
        int state = 0;
        String ver = "";
        try {
            android.content.pm.PackageInfo pi = getPackageManager()
                    .getPackageInfo("xyz.p20081021.memsentinel.lspatch",
                            android.content.pm.PackageManager.GET_META_DATA);
            state = 1;
            ver = pi.versionName == null ? "" : (" v" + pi.versionName);
            if (pi.applicationInfo != null && pi.applicationInfo.metaData != null) {
                Object m = pi.applicationInfo.metaData.get("xposedmodule");
                if (m != null && String.valueOf(m).contains("true")) state = 2;
            }
        } catch (Throwable e) {
            state = 0;
        }
        mModuleInstalled = state > 0;

        if (state == 0) {
            tvModule.setText("LSPatch 模块：未安装（可选增强包，不装不影响现有功能）");
            tvModule.setTextColor(SUB);
            return;
        }
        if (state == 1) {
            tvModule.setText("LSPatch 模块：已安装" + ver + "，但读不到 xposedmodule 声明"
                    + "\n可能被 LSPatch 重打包改过，请确认装的是原始 APK");
            tvModule.setTextColor(0xFFFFAA33);
            return;
        }

        long seen = 0;
        try {
            seen = getSharedPreferences("memsentinel", MODE_PRIVATE)
                    .getLong("modulePingSeen", 0L);
        } catch (Throwable t) { }

        long ago = System.currentTimeMillis() - seen;
        if (seen > 0 && ago >= 0 && ago < 90000L) {
            long sec = ago / 1000;
            tvModule.setText("LSPatch 模块：已注入并在运行" + ver
                    + "\n心跳 " + (sec < 2 ? "刚刚" : sec + " 秒前")
                    + "　·　实时 adj 覆盖已接管");
            tvModule.setTextColor(GREEN);
        } else {
            tvModule.setText("LSPatch 模块：APK 已安装" + ver + "，但钩子未在运行"
                    + "\n常见原因：整机重启后临时 Root / Zygisk 已失效，需重新加载 LKM"
                    + "\n并重启 Zygote；或 LSPosed 里作用域没勾「系统框架」");
            tvModule.setTextColor(0xFFFFAA33);
        }
    }

    boolean mModuleInstalled = false;

    void loadLmk() {
        toast("正在读取…");
        new Thread(new Runnable() {
            public void run() {
                String props = execOnce(new String[]{"sh", "-c",
                        "getprop 2>/dev/null | grep -iE 'lmk|lowmemory' | head -20"}, 5000);
                String kills = execOnce(new String[]{"su", "-c",
                        "logcat -d -b kernel -s lmkd -t 60 2>/dev/null | tail -20; "
                        + "echo '---'; dmesg 2>/dev/null | grep -i lmk | tail -12"}, 7000);

                final String p = (props == null || props.trim().length() == 0)
                        ? "未读到 lmk 相关属性（部分 ROM 不导出）" : props.trim();
                final String k = (kills == null || kills.trim().length() == 0)
                        ? "暂无查杀记录（或内核日志被限制）" : kills.trim();
                ui.post(new Runnable() {
                    public void run() {
                        tvLmkProps.setText(p);
                        tvLmkKills.setText(k.length() > 1200 ? k.substring(k.length() - 1200) : k);
                        refreshModuleState();
                    }
                });
            }
        }).start();
    }

    // ================= 后台存活加固 =================
    /** 学习相关功能已独立成页，主页只留入口。 */
    void buildSmartEntry(LinearLayout root) {
        LinearLayout c = card(CARD, 16);
        c.setOrientation(LinearLayout.VERTICAL);
        c.addView(sectionTitle("学习与分层", BLUE));

        final TextView brief = new TextView(this);
        brief.setTextColor(TXT);
        brief.setTextSize(11);
        brief.setPadding(0, dp(6), 0, 0);
        c.addView(brief);

        Button go = guardBtn(c, "查看学习与分层 →");
        go.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { switchPage(3); }
        });

        root.addView(c, lpTop(12));

        // 首页只展示一个概括，不堆细节
        ui.post(new Runnable() {
            public void run() {
                try {
                    java.util.List<Brain.Rec> list = Brain.ranked(MainActivity.this);
                    int live = 0, tomb = 0;
                    for (Brain.Rec r : list) {
                        int p = Brain.policyOf(r);
                        if (p == Brain.POLICY_LIVE) live++;
                        else if (p == Brain.POLICY_TOMB) tomb++;
                    }
                    brief.setText("已记录 " + list.size() + " 个应用　·　常驻 " + live
                            + "　·　系统管理 " + tomb);
                } catch (Throwable t) {
                    brief.setText("尚未开始统计");
                }
            }
        });
    }

    void buildGuardCard(LinearLayout root) {
        LinearLayout c = card(CARD, 16);
        c.setOrientation(LinearLayout.VERTICAL);
        c.addView(sectionTitle("后台存活加固", ORANGE));

        Button b1 = guardBtn(c, "忽略电池优化");
        b1.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { requestIgnoreBattery(); }
        });

        Button b2 = guardBtn(c, "vivo / OriginOS 后台设置指引");
        b2.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showRomGuide(); }
        });

        Button b3 = guardBtn(c, "优化状态检查");
        b3.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { checkBatteryState(); }
        });

        Button b4 = guardBtn(c, "自启动体检");
        b4.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { checkAutoStart(); }
        });

        Button b5 = guardBtn(c, "重启守护服务");
        b5.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { restartGuard(); }
        });

        Button b6 = guardBtn(c, "结束守护服务");
        b6.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { confirmStopGuard(); }
        });

        Button b7 = guardBtn(c, "重新检测模块状态");
        b7.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                refreshModuleState();
                toast("已重新检测");
            }
        });

        root.addView(c, lpTop(12));
    }

    Button guardBtn(LinearLayout parent, String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12);
        b.setTextColor(TXT);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD2);
        g.setCornerRadius(dp(12));
        b.setBackground(g);
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        parent.addView(b, lp);
        return b;
    }

    void requestIgnoreBattery() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(android.net.Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception e2) {
                toast("请手动进入 设置 → 电池 允许后台运行");
            }
        }
    }

    void checkBatteryState() {
        String msg;
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            boolean ok = pm.isIgnoringBatteryOptimizations(getPackageName());
            msg = ok ? "已加入电池优化白名单，系统不会随便冻结本应用。"
                     : "尚未加入电池优化白名单，后台可能被系统回收。请点上面第一条按钮申请。";
        } else {
            msg = "当前系统版本无需该设置。";
        }
        msg += "\n\n守护服务状态：" + (AutoService.running ? "运行中" : "未运行");
        new AlertDialog.Builder(this).setTitle("后台状态检查").setMessage(msg)
                .setPositiveButton("知道了", null).show();
    }

    void checkAutoStart() {
        boolean en = AutoService.loadEnabled(this);
        boolean job = PersistJobService.isScheduled(this);
        boolean run = AutoService.running;
        boolean batt = android.os.Build.VERSION.SDK_INT < 23
                || ((android.os.PowerManager) getSystemService(POWER_SERVICE))
                        .isIgnoringBatteryOptimizations(getPackageName());

        StringBuilder sb = new StringBuilder();
        sb.append("① 内存守护开关：").append(en ? "已开启" : "未开启").append('\n');
        sb.append("② 持久化唤醒任务：").append(job ? "已登记" : "未登记").append('\n');
        sb.append("③ 守护服务当前：").append(run ? "运行中" : "未运行").append('\n');
        sb.append("④ 电池优化白名单：").append(batt ? "已加入" : "未加入").append('\n');
        sb.append('\n');

        if (!en) {
            sb.append("根因：总开关没开。打开「开启内存守护」后，开机才会自启。");
        } else if (!job && !run) {
            sb.append("根因：唤醒任务和服务都没生效。手动打开一次本应用即可重新登记。");
        } else if (!run) {
            sb.append("根因：链路已登记但服务被拦住了。去 i管家 → 自启动 放行，"
                    + "并在 设置 → 电池 → 后台耗电管理 允许本应用。");
        } else if (!batt) {
            sb.append("服务正在跑，但没进电池白名单，深度休眠后可能被冻结。建议点上面第一条按钮。");
        } else {
            sb.append("链路完整。若重启后仍不自启，只剩 ROM 自启动管理这一层，去 i管家 手动放行。");
        }
        new AlertDialog.Builder(this).setTitle("自启动链路体检")
                .setMessage(sb.toString())
                .setPositiveButton("知道了", null).show();
    }

    void showRomGuide() {
        String msg = "1. 设置 → 电池 → 后台耗电管理 → 找到「内存哨兵」→ 允许后台高耗电\n\n"
                + "2. 设置 → 应用与权限 → 权限管理 → 自启动 → 打开「内存哨兵」\n\n"
                + "3. i管家 → 应用管理 → 权限 → 后台自启动 → 允许\n\n"
                + "说明：本应用已从最近任务隐藏，找不到卡片是正常的，主要靠上面三步生效。";
        new AlertDialog.Builder(this).setTitle("OriginOS 后台设置")
                .setMessage(msg).setPositiveButton("知道了", null).show();
    }

    void updateThresholdText() {
        if (tvLightV != null) tvLightV.setText("轻度 · 可用 < " + AutoService.lightMB + " MB");
        if (tvHeavyV != null) tvHeavyV.setText("重度 · 可用 < " + AutoService.heavyMB + " MB");
    }

    /** 只重启服务实例，不杀掉 App 进程，白名单与所有开关保持原样。 */
    void restartGuard() {
        try {
            AutoService.enabled = true;
            AutoService.savePrefs(this);
            stopService(new Intent(this, AutoService.class));
            toast("正在重启守护服务…");
            ui.postDelayed(new Runnable() {
                public void run() {
                    try {
                        Intent it = new Intent(MainActivity.this, AutoService.class);
                        if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(it);
                        else startService(it);
                        refreshModuleState();
                        toast("守护服务已重新拉起");
                    } catch (Throwable t) {
                        toast("拉起失败：" + t.getMessage());
                    }
                }
            }, 900);
        } catch (Throwable t) {
            toast("重启异常：" + t.getMessage());
        }
    }

    void confirmStopGuard() {
        new AlertDialog.Builder(this)
                .setTitle("结束守护服务")
                .setMessage("会停止后台监控、节流与 Trim，并取消开机自启与定时唤醒。\n\n所有配置和白名单都保留，随时可以再开启。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认结束", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        try {
                            AutoService.enabled = false;
                            AutoService.savePrefs(MainActivity.this);
                            stopService(new Intent(MainActivity.this, AutoService.class));
                            PersistJobService.cancel(MainActivity.this);
                            if (swAuto != null) swAuto.setChecked(false);
                            toast("守护服务已结束");
                        } catch (Throwable t) {
                            toast("停止异常：" + t.getMessage());
                        }
                    }
                }).show();
    }

    String appLabel(String pkg) {
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence l = pm.getApplicationLabel(ai);
            return l == null ? pkg : l.toString();
        } catch (Throwable t) {
            return pkg + "（未安装）";
        }
    }

    void askWhite() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("com.tencent.mm");
        et.setTextColor(TXT);
        new AlertDialog.Builder(this).setTitle("添加白名单包名")
                .setMessage("例如 com.miHoYo.Yuanshen、桌宠的包名")
                .setView(et)
                .setNegativeButton("取消", null)
                .setPositiveButton("添加", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String v = et.getText().toString().trim();
                        if (v.length() > 0) {
                            AutoService.white.add(v);
                            AutoService.savePrefs(MainActivity.this);
                            toast("已加入白名单：" + v);
                        }
                    }
                }).show();
    }

    /**
     * 扁平半透明底：单一色块 + 1px 细描边，不叠高光、不叠颗粒、不做渐变。
     * 之前那版有磨砂噪点 + 顶部反光，太接近拟物的亚克力板，这里全部去掉，
     * 只保留"背后内容能透出来"这一层意思。
     */
    static class Acrylic extends Drawable {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float radius;
        final float density;
        final RectF r = new RectF();
        int fill = 0xE6141A22;

        Acrylic(float radiusDp, float density) {
            this.density = density;
            this.radius = radiusDp * density;
        }

        Acrylic(float radiusDp, float density, int fill) {
            this(radiusDp, density);
            this.fill = fill;
        }

        @Override
        public void draw(Canvas c) {
            r.set(getBounds());
            float rad = Math.min(radius, Math.min(r.width(), r.height()) / 2f);

            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            c.drawRoundRect(r, rad, rad, p);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(density);
            p.setColor(0x14FFFFFF);
            c.drawRoundRect(r, rad, rad, p);
        }

        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    LinearLayout card(int color, int pad) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g;
        if (color == CARD) {
            // 玻璃：上亮下暗的半透明渐变 + 一圈细高光
            g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{GLASS_TOP, GLASS_BOT});
        } else {
            g = new GradientDrawable();
            g.setColor(color);
        }
        g.setCornerRadius(dp(18));
        g.setStroke(dp(1), GLASS_EDGE);
        l.setBackground(g);
        l.setPadding(dp(pad), dp(pad), dp(pad), dp(pad));
        return l;
    }

    TextView sectionTitle(String s, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(13);
        t.setTypeface(null, 1);
        t.setPadding(0, 0, 0, dp(6));
        return t;
    }

    TextView row(LinearLayout parent, String k, String v) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, dp(6), 0, dp(6));
        TextView tk = new TextView(this);
        tk.setText(k);
        tk.setTextColor(SUB);
        tk.setTextSize(12);
        TextView tv = new TextView(this);
        tv.setText(v);
        tv.setTextColor(TXT);
        tv.setTextSize(13);
        tv.setTypeface(null, 1);
        tv.setGravity(Gravity.END);
        r.addView(tk, new LinearLayout.LayoutParams(0, -2, 1f));
        r.addView(tv, new LinearLayout.LayoutParams(-2, -2));
        parent.addView(r);
        return tv;
    }

    void actBtn(LinearLayout parent, String text, final int id) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12);
        b.setTextColor(TXT);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD2);
        g.setCornerRadius(dp(12));
        b.setBackground(g);
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { onAction(id); }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        parent.addView(b, lp);
        actionButtons.put(id, b);
    }

    Map<Integer, Button> actionButtons = new HashMap<Integer, Button>();

    Button smallBtn(LinearLayout parent, final String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(11);
        b.setTextColor(TXT);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD2);
        g.setCornerRadius(dp(10));
        b.setBackground(g);
        b.setPadding(dp(8), dp(6), dp(8), dp(6));
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (text.equals("暂停刷新")) {
                    paused = !paused;
                    b.setText(paused ? "继续刷新" : "暂停刷新");
                } else if (text.equals("立即刷新")) {
                    new Thread(new Runnable() { public void run() { tick(); } }).start();
                } else if (text.equals("1 秒")) {
                    interval = 1000;
                } else if (text.equals("3 秒")) {
                    interval = 3000;
                }
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.rightMargin = dp(6);
        parent.addView(b, lp);
        return b;
    }

    LinearLayout.LayoutParams lpTop(int m) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(m);
        return lp;
    }

    int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    GradientDrawable colorDrawable(int c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(c);
        return g;
    }

    // ================= 权限检测 =================
    List<String> detLog = new ArrayList<String>();
    boolean forceRO = false;

    void detectRoot() {
        detLog = new ArrayList<String>();
        String idOut = execOnce(new String[]{"su", "-c", "id"}, 3000);
        boolean hasRoot = idOut != null && idOut.contains("uid=0");
        detLog.add("su -c id → " + (hasRoot ? "成功，uid=0" : "失败，无 root"));

        int m = ROOT_NONE;
        String detail = "未检测到可用 su，全部功能只读";

        if (hasRoot) {
            // 1) SELinux 域：常驻管理器给出的 su 会落在受信域
            String ctx = trimOf(execOnce(new String[]{"su", "-c", "cat /proc/self/attr/current"}, 3000));
            detLog.add("SELinux 域 → " + (ctx.length() == 0 ? "读取失败" : ctx));
            boolean trustedCtx = ctx.contains("magisk") || ctx.contains(":su:") || ctx.contains("ksu");

            // 2) 管理器是否真的活着（残留目录/二进制不算）
            String ver = trimOf(execOnce(new String[]{"su", "-c",
                    "magisk -v 2>/dev/null; ksud -v 2>/dev/null; apd -v 2>/dev/null"}, 4000));
            detLog.add("管理器探针 → " + (ver.length() == 0 ? "无响应" : ver.replace("\n", " | ")));
            boolean managerAlive = ver.length() > 0;

            // 3) 真写能力：能不能写 zram 节点（临时域通常在这里露馅）
            String wr = trimOf(execOnce(new String[]{"su", "-c",
                    "if [ -w /sys/block/zram0/reset ]; then echo Y; else echo N; fi"}, 3000));
            boolean writable = wr.contains("Y");
            detLog.add("zram 节点可写 → " + (writable ? "是" : "否（被 SELinux 或域限制）"));

            if (trustedCtx && managerAlive && writable) {
                m = ROOT_PERM;
                detail = "持久 ROOT 已生效，可调整 ZRAM / SWAP";
            } else {
                m = ROOT_TEMP;
                if (!writable) detail = "su 可用但写不了 zram 节点，已降级为只读";
                else if (!managerAlive) detail = "未发现运行中的 root 管理器，疑似临时提权，已降级";
                else detail = "root 域不完整，已降级为只读";
            }
        }

        final int fm = m;
        final String fd = detail;
        runOnUiThread(new Runnable() {
            public void run() {
                mode = fm;
                applyMode(fd);
                startLoop();
            }
        });
    }

    String trimOf(String s) {
        return s == null ? "" : s.trim();
    }

    void applyMode(String detail) {
        int m = mode;
        boolean open = (m == ROOT_PERM) && !forceRO;
        if (m == ROOT_PERM) {
            tvBanner.setText(forceRO ? "● 永久 ROOT（已手动锁定为只读）" : "● 永久 ROOT");
            tvBanner.setTextColor(forceRO ? ORANGE : GREEN);
            tvBannerSub.setText(detail + "　· 点击查看判定依据");
            tvBannerSub.setTextColor(forceRO ? 0xFFD0A670 : 0xFF7FD8AE);
        } else if (m == ROOT_TEMP) {
            tvBanner.setText("● 受限 ROOT（只读）");
            tvBanner.setTextColor(ORANGE);
            tvBannerSub.setText(detail + "　· 点击查看判定依据");
            tvBannerSub.setTextColor(0xFFD0A670);
        } else {
            tvBanner.setText("● 无 ROOT（只读）");
            tvBanner.setTextColor(RED);
            tvBannerSub.setText(detail + "　· 点击查看判定依据");
            tvBannerSub.setTextColor(0xFFC98A8A);
        }
        for (Map.Entry<Integer, Button> e : actionButtons.entrySet()) {
            Button b = e.getValue();
            b.setEnabled(open);
            b.setAlpha(open ? 1f : 0.4f);
        }
        AutoService.permanentRoot = (m == ROOT_PERM);
        if (cbDrop != null) {
            cbDrop.setEnabled(m == ROOT_PERM);
            cbDrop.setAlpha(m == ROOT_PERM ? 1f : 0.45f);
        }
        if (swAuto != null && m == ROOT_NONE) {
            swAuto.setChecked(false);
            AutoService.enabled = false;
            try { stopService(new Intent(this, AutoService.class)); } catch (Exception ex) { }
        }
        if (btnForceRO != null) {
            btnForceRO.setText(forceRO ? "🔒 安全模式：已强制只读（点此解除）" : "🔓 强制只读（安全模式）");
        }
    }

    void showDetectDetail() {
        StringBuilder sb = new StringBuilder();
        for (String s : detLog) sb.append("· ").append(s).append("\n");
        if (detLog.isEmpty()) sb.append("尚未完成检测");
        sb.append("\n判定规则：SELinux 域受信 + 管理器有响应 + zram 节点可写，三者同时满足才算永久 ROOT。");
        new AlertDialog.Builder(this).setTitle("权限判定依据")
                .setMessage(sb.toString())
                .setPositiveButton("知道了", null).show();
    }

    // ================= 采集循环 =================
    void startLoop() {
        if (loop != null) return;
        loop = new Thread(new Runnable() {
            public void run() {
                long lastMod = 0;
                while (alive) {
                    if (!paused) tick();
                    long now = System.currentTimeMillis();
                    if (now - lastMod > 5000L) {
                        lastMod = now;
                        ui.post(new Runnable() {
                            public void run() { try { refreshModuleState(); } catch (Throwable t) { } }
                        });
                    }
                    try { Thread.sleep(interval); } catch (Exception e) { }
                }
            }
        });
        loop.start();
    }

    String readCmd(boolean rootNeed) {
        String cmd = "cat /proc/meminfo; echo @@A; cat /proc/swaps; echo @@B; "
                + "cat /sys/block/zram0/mm_stat 2>/dev/null; echo @@C; "
                + "cat /sys/block/zram0/comp_algorithm 2>/dev/null; echo @@D; "
                + "cat /sys/block/zram0/disksize 2>/dev/null; echo @@E";
        if (rootNeed) {
            if (shell == null) shell = RootShell.start();
            if (shell != null && shell.alive) return shell.run(cmd);
        }
        return execOnce(new String[]{"sh", "-c", cmd}, 4000);
    }

    void tick() {
        final Snapshot s = new Snapshot();
        try {
            boolean needRoot = true;
            String out = readCmd(needRoot);
            if (out == null || out.trim().length() == 0) {
                shell = null;
                out = readCmd(false);
            }
            parse(out, s);

            // zram 读不到时，用 dumpsys 兜底
            if (!s.hasZram && System.currentTimeMillis() - lastDump > 15000) {
                lastDump = System.currentTimeMillis();
                String d = execOnce(new String[]{"sh", "-c", "dumpsys meminfo | grep ZRAM"}, 6000);
                if (d != null) parseDumpsys(d, s);
            }
        } catch (Throwable t) {
            s.err = t.toString();
        }

        ui.post(new Runnable() {
            public void run() { render(s); }
        });
    }

    void parse(String out, Snapshot s) {
        if (out == null) return;
        String[] seg = out.split("@@[ABCDE]");
        Map<String, Long> mi = new HashMap<String, Long>();
        if (seg.length > 0) {
            for (String line : seg[0].split("\n")) {
                int i = line.indexOf(':');
                if (i < 0) continue;
                String k = line.substring(0, i).trim();
                String v = line.substring(i + 1).replace("kB", "").trim();
                try { mi.put(k, Long.parseLong(v.split("\\s+")[0])); } catch (Exception e) { }
            }
        }
        s.memTotal = m(mi, "MemTotal");
        s.memAvail = m(mi, "MemAvailable");
        s.memFree = m(mi, "MemFree");
        s.cached = m(mi, "Cached");
        s.swapTotal = m(mi, "SwapTotal");
        s.swapFree = m(mi, "SwapFree");

        if (seg.length > 1) {
            String[] lines = seg[1].split("\n");
            for (int i = 1; i < lines.length; i++) {
                String l = lines[i].trim();
                if (l.length() == 0) continue;
                String[] p = l.split("\\s+");
                if (p.length >= 4) {
                    SwapDev d = new SwapDev();
                    d.name = p[0];
                    d.type = p[1];
                    d.size = parseLong(p[2]);
                    d.used = parseLong(p[3]);
                    d.isZram = d.name.contains("zram");
                    s.swaps.add(d);
                }
            }
        }
        if (seg.length > 2) {
            String l = seg[2].trim();
            if (l.length() > 0) {
                String[] p = l.split("\\s+");
                if (p.length >= 3) {
                    s.zramOrig = parseLong(p[0]);
                    s.zramCompr = parseLong(p[1]);
                    s.zramMemUsed = parseLong(p[2]);
                    s.hasZram = true;
                }
            }
        }
        if (seg.length > 3) {
            String l = seg[3].trim();
            if (l.length() > 0) {
                s.zramAlgo = l;
                int a = l.indexOf('[');
                int b2 = l.indexOf(']');
                if (a >= 0 && b2 > a) s.zramAlgoCur = l.substring(a + 1, b2);
            }
        }
        if (seg.length > 4) {
            String l = seg[4].trim();
            if (l.length() > 0) s.zramDisk = parseLong(l);
        }
    }

    void parseDumpsys(String d, Snapshot s) {
        for (String line : d.split("\n")) {
            if (line.contains("ZRAM:")) {
                String[] p = line.replace(":", " ").trim().split("\\s+");
                for (int i = 0; i < p.length; i++) {
                    if (p[i].endsWith("K") && i + 1 < p.length) {
                        if (p[i + 1].startsWith("physical")) {
                            s.zramMemUsed = parseLong(p[i].replace("K", "")) * 1024;
                            s.hasZram = true;
                        } else if (p[i + 1].startsWith("in")) {
                            s.zramCompr = parseLong(p[i].replace("K", "")) * 1024;
                        }
                    }
                }
                if (s.zramCompr == 0) s.zramCompr = s.zramMemUsed;
            }
        }
    }

    long m(Map<String, Long> mi, String k) {
        Long v = mi.get(k);
        return v == null ? 0 : v;
    }

    long parseLong(String s) {
        try { return Long.parseLong(s.replaceAll("[^0-9]", "")); } catch (Exception e) { return 0; }
    }

    // ================= 渲染 =================
    void render(Snapshot s) {
        // 学习页跟着主循环刷新，节流 3 秒
        if (curPage == 3) {
            long now2 = System.currentTimeMillis();
            if (now2 - lastLearnRefresh > 3000) { lastLearnRefresh = now2; refreshLearn(); }
        }
        if (navBar != null) navBar.refreshGlass();
        if (s.memTotal <= 0) {
            tvFoot.setText("读取失败：" + (s.err == null ? "无数据" : s.err));
            return;
        }
        long kb2 = 1024L;
        long memUsed = (s.memTotal - s.memAvail) * kb2;
        float pct = s.memTotal == 0 ? 0 : (float) (s.memTotal - s.memAvail) * 100f / s.memTotal;

        gaugeRam.set(pct, "内存占用", fmt(memUsed) + " / " + fmt(s.memTotal * kb2));

        // 首页摘要
        if (tvSvcState != null) {
            tvSvcState.setText(AutoService.enabled
                    ? "● 内存守护运行中 · 白名单 " + AutoService.white.size() + " 个"
                    : "○ 内存守护未启动，去「策略」页开启");
            tvSvcState.setTextColor(AutoService.enabled ? GREEN : SUB);
        }
        if (tvHomeSummary != null) {
            int live = 0, tomb = 0;
            try {
                Brain.load(this);
                for (String p : Brain.R.keySet()) {
                    int pol = Brain.policyOf(Brain.R.get(p));
                    if (pol == Brain.POLICY_LIVE) live++;
                    else if (pol == Brain.POLICY_TOMB) tomb++;
                }
            } catch (Throwable t) { }
            tvHomeSummary.setText(
                    "内存 " + String.format("%.0f", pct) + "%　"
                    + "可用 " + fmt(s.memAvail * kb2) + "\n"
                    + "常驻保活 " + live + " 个　系统管理 " + tomb + " 个\n"
                    + "最近事件 " + Brain.EVENTS.size() + " 条，去「学习」页看详情");
        }

        histRam.add(pct);
        if (histRam.size() > 60) histRam.remove(0);
        sparkRam.setData(histRam, 100f);

        // ZRAM
        if (s.hasZram) {
            zRow1.setText(fmt(s.zramMemUsed) + "  物理");
            zRow2.setText(fmt(s.zramOrig > 0 ? s.zramOrig : s.zramCompr) + "  压缩前");
            double ratio = s.zramCompr > 0 ? (double) s.zramOrig / s.zramCompr : 0;
            zRow3.setText(ratio > 0 ? String.format("%.2f : 1", ratio) : "—");
            String algo = s.zramAlgoCur == null ? "—" : s.zramAlgoCur;
            zRow4.setText(algo + "  ·  " + fmt(s.zramDisk));

            float zr = s.zramDisk > 0 ? (float) (s.zramOrig * 100.0 / s.zramDisk) : 0;
            if (zr > 100) zr = 100;
            histZram.add(zr);
            if (histZram.size() > 60) histZram.remove(0);
            sparkZram.setData(histZram, 100f);
        } else {
            zRow1.setText("读取受限（需 ROOT）");
            zRow2.setText("—");
            zRow3.setText("—");
            zRow4.setText(s.zramAlgoCur == null ? "—" : s.zramAlgoCur);
        }

        // SWAP
        swapList.removeAllViews();
        if (s.swaps.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("未启用交换分区");
            t.setTextColor(SUB);
            t.setTextSize(12);
            swapList.addView(t);
        } else {
            for (SwapDev d : s.swaps) {
                String tag = d.isZram ? "ZRAM 压缩交换" : "闪存 Swap（内存融合）";
                row(swapList, tag, fmt(d.used) + " / " + fmt(d.size));
            }
        }
        long swUsed = (s.swapTotal - s.swapFree) * kb2;
        row(swapList, "Swap 合计", fmt(swUsed) + " / " + fmt(s.swapTotal * kb2));

        long composite = (s.memTotal + s.swapTotal - s.memAvail - s.swapFree - (s.zramMemUsed / kb2));
        float cp = s.memTotal == 0 ? 0 : composite * 100f / s.memTotal;
        row(swapList, "综合占用（含扩展）", String.format("%.0f%%", cp));

        tvFoot.setText("最近刷新：" + new java.text.SimpleDateFormat("HH:mm:ss").format(new java.util.Date())
                + "   ·   间隔 " + (interval / 1000) + "s");
        refreshAutoPanel();
    }

    void showFullLog() {
        StringBuilder sb = new StringBuilder();
        java.util.List<String> all = AutoService.logs;
        if (all.isEmpty()) {
            sb.append("暂无记录。\n\n守护服务运行后，节流、Trim、缓存回收、模块事件都会记录在这里。");
        } else {
            for (String l : all) sb.append(l).append('\n');
        }
        final String text = sb.toString().trim();
        new AlertDialog.Builder(this)
                .setTitle("完整日志")
                .setMessage(text)
                .setPositiveButton("关闭", null)
                .setNeutralButton("复制", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        try {
                            ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                                    .setPrimaryClip(android.content.ClipData.newPlainText("log", text));
                            toast("已复制到剪贴板");
                        } catch (Throwable t) {
                            toast("复制失败");
                        }
                    }
                }).show();
    }

    void refreshAutoPanel() {
        if (tvAutoState == null) return;
        String st = AutoService.enabled ? (AutoService.paused ? "已暂停" : "运行中") : "已停止";
        tvAutoState.setText("守护：" + st + "   ·   水位：" + AutoService.tierText
                + "   ·   后台候选 " + AutoService.candCount + " 个");
        tvChain.setText("累计动作　节流 " + AutoService.cThrottle
                + "　Trim " + AutoService.cTrim
                + "　缓存回收 " + AutoService.cCache
                + "　兜底 " + AutoService.cEvict);
        if (AutoService.warnText.length() > 0) {
            tvCand.setText("⚠ " + AutoService.warnText);
            tvCand.setTextColor(ORANGE);
        } else {
            tvCand.setText("白名单 " + AutoService.white.size() + " 项   ·   "
                    + (AutoService.permanentRoot ? "永久 ROOT：可自动回收缓存" : "受限 ROOT：缓存回收仅手动"));
            tvCand.setTextColor(SUB);
        }
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, AutoService.logs.size() - 8);
        for (int i = from; i < AutoService.logs.size(); i++) {
            sb.append(AutoService.logs.get(i)).append("\n");
        }
        tvAutoLog.setText(sb.length() == 0 ? "暂无动作记录" : sb.toString().trim());
    }

    String fmt(long bytes) {
        if (bytes <= 0) return "0 MB";
        double gb = bytes / 1073741824.0;
        if (gb >= 1) return String.format("%.2f GB", gb);
        return String.format("%.0f MB", bytes / 1048576.0);
    }

    void rebuildTomb() {
        // 只重排墓碑区块太麻烦，直接重建整个界面，状态都在静态字段里
        setContentView(buildUi());
        refreshTombList();
    }

    /** 用 root 跑 dumpsys activity processes，按包名切段判断 frozen 标记 */
    // ===== 墓碑实时监控：真假冻结判定 =====
    android.os.Handler tombHandler = new android.os.Handler();
    boolean tombLive = false;
    volatile boolean tombScanning = false;
    // pkg -> {首次确认冻结时刻, 最近一次确认冻结时刻, 被撤销次数}
    final java.util.Map<String, long[]> tombTrack = new java.util.HashMap<String, long[]>();
    String sysFreezer = "未知";
    final java.util.Map<String, String> lastExitReason = new java.util.HashMap<String, String>();
    final java.util.Map<String, Long> exitCheckedAt = new java.util.HashMap<String, Long>();

    /** 一次性抓取名单内所有进程的内核状态，回调回主线程 */
    void scanTombOnce(final Runnable done) {
        if (tombScanning) {
            if (done != null) done.run();
            return;          // 上一轮还没跑完，跳过这一轮，避免 su 进程堆积
        }
        tombScanning = true;
        new Thread(new Runnable() {
            public void run() {
                try {
                    final java.util.List<String> pk =
                            new java.util.ArrayList<String>(AutoService.tombPkgs);
                    final java.util.Map<String, String> res = new java.util.HashMap<String, String>();
                    final java.util.Map<String, String[]> raw = RootTomb.scan(rootShell(), pk);
                    if (pk.isEmpty()) res.put("*", "清单为空");

                    // 平台能力探测很慢，10 分钟一次即可
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (tombCapText.length() == 0 || now - tombCapAt > 600000L) {
                        tombCapText = RootTomb.probe(rootShell());
                        tombCapAt = now;
                    }
                    sysFreezer = RootTomb.systemFreezer(rootShell());

                    // 最近一次退出原因：冻结期间收到同步 binder 调用会被系统杀掉（reason=14）
                    java.util.Map<String, String> exitReason = new java.util.HashMap<String, String>();
                    for (String pkg : pk) {
                        String[] r = raw.get(pkg);
                        if (r != null && !"0".equals(r[0])) continue;   // 还活着的不用看
                        long now2 = android.os.SystemClock.elapsedRealtime();
                        Long last = exitCheckedAt.get(pkg);
                        if (last != null && now2 - last < 60000L) {
                            String old = lastExitReason.get(pkg);
                            if (old != null) exitReason.put(pkg, old);
                            continue;
                        }
                        exitCheckedAt.put(pkg, now2);
                        String ex = rootCmd("dumpsys activity exit-info " + pkg, 6000);
                        if (ex == null) continue;
                        java.util.regex.Matcher em = java.util.regex.Pattern.compile(
                                "reason=([0-9]+)").matcher(ex);
                        if (em.find()) {
                            int rc = Integer.parseInt(em.group(1));
                            String name;
                            if (rc == 14) name = "FREEZER（冻结时被调用）";
                            else if (rc == 6) name = "ANR";
                            else if (rc == 3) name = "低内存";
                            else if (rc == 2) name = "被信号杀死";
                            else if (rc == 10) name = "用户强制停止";
                            else if (rc == 9) name = "资源过量";
                            else name = String.valueOf(rc);
                            exitReason.put(pkg, name);
                        }
                    }
                    lastExitReason.clear();
                    lastExitReason.putAll(exitReason);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            judgeTomb(raw, res);
                            tombState.clear();
                            tombState.putAll(res);
                            refreshTombList();
                            if (done != null) done.run();
                        }
                    });
                } catch (Throwable t) {
                    runOnUiThread(new Runnable() {
                        public void run() { toast("扫描异常：" + t); }
                    });
                } finally {
                    tombScanning = false;
                }
            }
        }, "tombScan").start();
    }

    /** 把内核事实翻译成人话，并维护稳定性与撤销计数 */
    // pkg -> {累计CPU毫秒, 上次采样时刻, 上次累计CPU毫秒}
    final java.util.Map<String, long[]> tombCpu = new java.util.HashMap<String, long[]>();

    void judgeTomb(java.util.Map<String, String[]> raw, java.util.Map<String, String> out) {
        long now = android.os.SystemClock.elapsedRealtime();
        for (String pkg : new java.util.ArrayList<String>(AutoService.tombPkgs)) {
            String[] r = raw.get(pkg);
            String ex = lastExitReason.get(pkg);
            String exTail = ex == null ? "" : " · 上次退出：" + ex;
            if (r == null || "0".equals(r[0]) || r[0].length() == 0) {
                out.put(pkg, "无进程" + exTail);
                continue;
            }
            String pid = r[0], st = r[1], adj = r[2];
            String fz = r.length > 4 ? r[4] : "";
            long hz = 100;
            try { hz = Long.parseLong(r.length > 6 ? r[6] : "100"); } catch (Throwable t) { }
            if (hz <= 0) hz = 100;
            long ticks = -1;
            try { ticks = Long.parseLong(r.length > 5 ? r[5] : ""); } catch (Throwable t) { }
            long ms = TombLogic.cpuMs(ticks, hz);

            long[] ck = tombCpu.get(pkg);
            if (ck == null) { ck = new long[]{0, 0, 0}; tombCpu.put(pkg, ck); }
            double pct = TombLogic.cpuPct(ms, ck[2], now - ck[1]);
            if (ms >= 0) { ck[0] = ms; ck[1] = now; ck[2] = ms; }

            // 只认内核事实；读不到就显示「状态未知」，绝不猜成冻结中
            int state = TombLogic.classify(fz, st, pct);
            long[] tk = tombTrack.get(pkg);
            if (tk == null) { tk = new long[]{0, 0, 0}; tombTrack.put(pkg, tk); }
            boolean frozenLike = state == TombLogic.ST_FROZEN || state == TombLogic.ST_STOPPED;
            if (frozenLike) {
                if (tk[0] == 0) tk[0] = now;
                tk[1] = now;
            } else if (tk[1] > 0) {
                tk[2]++;
                tk[1] = 0;
                tk[0] = 0;
            }
            long hold = tk[0] > 0 ? (now - tk[0]) / 1000L : 0;
            out.put(pkg, TombLogic.text(state, pid, adj, pct, hold, (int) tk[2]) + exTail);
        }
    }

    void startTombLive() {
        if (tombLive) return;
        tombLive = true;
        tombHandler.post(tombTick);
    }

    void stopTombLive() {
        tombLive = false;
        tombHandler.removeCallbacksAndMessages(null);
    }

    Runnable tombTick = new Runnable() {
        public void run() {
            if (!tombLive) return;
            scanTombOnce(null);
            tombHandler.postDelayed(this, 4000);
        }
    };

    void checkTombFrozen() {
        toast("正在读取内核状态…");
        scanTombOnce(new Runnable() {
            public void run() { toast("检查完成"); }
        });
    }

    /** 从模块的 prefs 里把运行日志抠出来，写成本地文件 */
    void exportModuleLog() {
        new Thread(new Runnable() {
            public void run() {
                String xml = null;
                String[] paths = {
                        "/data/user/0/xyz.p20081021.memsentinel.lspatch/shared_prefs/mcfg.xml",
                        "/data/user_de/0/xyz.p20081021.memsentinel.lspatch/shared_prefs/mcfg.xml",
                        "/data/data/xyz.p20081021.memsentinel.lspatch/shared_prefs/mcfg.xml",
                        "/data/misc/../data/user/0/xyz.p20081021.memsentinel.lspatch/shared_prefs/mcfg.xml"
                };
                String usedPath = null;
                for (String pp : paths) {
                    String x = rootCmd("cat " + pp, 6000);
                    if (x != null && x.contains("mlogAll")) { xml = x; usedPath = pp; break; }
                }
                if (xml == null) {
                    // 固定路径都没命中：让 root 自己去找真实位置
                    String found = rootCmd("find /data -name mcfg.xml -path '*memsentinel.lspatch*' 2>/dev/null", 12000);
                    if (found != null) {
                        for (String line : found.split("\n")) {
                            String l = line.trim();
                            if (l.endsWith("mcfg.xml")) {
                                String x = rootCmd("cat " + l, 6000);
                                if (x != null && x.contains("mlogAll")) { xml = x; usedPath = l; break; }
                            }
                        }
                    }
                }
                String extra = "";
                if (xml == null) {
                    // 兜底：直接问模块的 Provider 要运行状态（shell 有 DUMP 权限）
                    String st = rootCmd("content query --uri content://xyz.p20081021.memsentinel.lspatch.cfg/status", 8000);
                    if (st != null && st.length() > 0) {
                        extra = "\n\n[模块状态串]\n" + st;
                    }
                }
                String log = "";
                if (xml != null) {
                    int a = xml.indexOf("<string name=\"mlogAll\">");
                    if (a >= 0) {
                        int b = xml.indexOf("</string>", a);
                        if (b > a) {
                            int gt = xml.indexOf('>', a);
                            log = xml.substring(gt + 1, b);
                            log = log.replace("&#10;", "\n").replace("&lt;", "<")
                                    .replace("&gt;", ">").replace("&quot;", "\"")
                                    .replace("&amp;", "&");
                        }
                    }
                }
                log = log + extra;
                if (log.length() == 0 || (xml == null && extra.length() == 0)) {
                    final String em = "读不到模块数据：模块进程可能从未启动（注入失败），"
                            + "或 prefs 文件路径被系统改到了别处";
                    runOnUiThread(new Runnable() {
                        public void run() { toast(em); }
                    });
                    return;
                }
                String name = "MemSentinel_module.log";
                String out = null;
                try {
                    java.io.File dir = getExternalFilesDir(null);
                    java.io.File f = new java.io.File(dir, name);
                    java.io.FileWriter w = new java.io.FileWriter(f);
                    w.write(log);
                    w.flush();
                    w.close();
                    out = f.getAbsolutePath();
                } catch (Throwable t) { }
                if (out != null) {
                    rootCmd("cp \"" + out + "\" /sdcard/Download/" + name, 8000);
                }
                final String path = out == null ? null : "/sdcard/Download/" + name;
                runOnUiThread(new Runnable() {
                    public void run() {
                        toast(path == null ? "写文件失败" : "已导出：" + path);
                    }
                });
            }
        }, "modLog").start();
    }

    /** 把 dumpsys 全量导出到 Download，用来人工核对字段格式 */
    void exportTombDump() {
        new Thread(new Runnable() {
            public void run() {
                String f = "/sdcard/Download/memsentinel_diag.txt";
                rootCmd("dumpsys activity processes > " + f, 20000);
                final String msg = f;
                runOnUiThread(new Runnable() {
                    public void run() { toast("已导出：" + msg); }
                });
            }
        }, "tombDump").start();
    }

    /** 把 rootCmd 包成 RootTomb 需要的 Shell，便于复用与替换 */
    RootTomb.Shell rootShell() {
        return new RootTomb.Shell() {
            public String run(String cmd, int timeoutMs) {
                return rootCmd(cmd, timeoutMs);
            }
        };
    }

    /** su 执行并收集输出，超时返回已有内容 */
    String rootCmd(String cmd, int timeoutMs) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(new String[]{"su", "-c", cmd});
            pb.redirectErrorStream(true);
            p = pb.start();
            final BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            final StringBuilder sb = new StringBuilder();
            final BufferedReader fr = r;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    try {
                        String l;
                        while ((l = fr.readLine()) != null) sb.append(l).append('\n');
                    } catch (Exception e) { }
                }
            });
            t.setDaemon(true);
            t.start();
            try { p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (Exception e) { }
            t.join(500);
            return sb.toString();
        } catch (Throwable e) {
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Exception e) { }
        }
    }

    /** 渲染冻结清单：点一项就请求模块解冻该包。 */
    /**
     * 墓碑区块表头：平台能力 + 模块心跳。
     * 临时 root 的关键差异就体现在这里 —— 模块随时可能失效，
     * 所以每次刷新都重新读心跳，绝不让界面在模块已死的情况下还显示「已冻结」。
     */
    /** 墓碑开关程序化改状态时的屏蔽标志，避免 onCheckedChanged 递归 */
    boolean tombSwitchBusy = false;

    /** 统一落地点：改开关 UI + 持久化 + 刷新列表，不触发确认流程 */
    void applyTombSwitch(CompoundButton b, boolean on) {
        tombSwitchBusy = true;
        try {
            b.setChecked(on);
        } finally {
            tombSwitchBusy = false;
        }
        AutoService.tombActive = on;
        AutoService.savePrefs(this);
        refreshTombList();
    }

    /** 模块心跳是否新鲜。墓碑能否生效完全取决于它 */
    boolean moduleAlive() {
        long seen = 0;
        try {
            seen = getSharedPreferences("memsentinel", MODE_PRIVATE).getLong("modulePingSeen", 0L);
        } catch (Throwable t) { }
        long ago = System.currentTimeMillis() - seen;
        return seen > 0 && ago >= 0 && ago < 90000L;
    }

    void refreshTombHeader() {
        if (tvTombCap == null) return;
        tvTombCap.setText("平台能力：" + (tombCapText.length() > 0 ? tombCapText : "探测中…"));

        if (tvTombMod == null) return;
        long seen = 0;
        try {
            seen = getSharedPreferences("memsentinel", MODE_PRIVATE).getLong("modulePingSeen", 0L);
        } catch (Throwable t) { }
        long ago = System.currentTimeMillis() - seen;
        boolean alive = seen > 0 && ago >= 0 && ago < 90000L;
        String head = "模块钩子：" + (alive ? "运行中（心跳 " + (ago / 1000) + " 秒前）" : "未运行");
        if (alive) {
            tvTombMod.setText(head + (mode == ROOT_TEMP ? "　·　临时 ROOT 环境" : ""));
            tvTombMod.setTextColor(mode == ROOT_TEMP ? ORANGE : GREEN);
        } else {
            tvTombMod.setText(head + "\n模块未注入时墓碑不会生效；若此前有应用被冻住，"
                    + "点下面的「紧急解冻」用 root 直接放开。");
            tvTombMod.setTextColor(RED);
        }
    }

    void refreshTombList() {
        if (tombListBox == null) return;
        tombListBox.removeAllViews();
        refreshTombHeader();
        if (tombState.size() > 0) {
            TextView sf = new TextView(this);
            sf.setText("系统自带冻结器（use_freezer）：" + sysFreezer
                    + (tombLive ? "  ·  实时监控中" : ""));
            sf.setTextSize(10);
            sf.setTextColor(SUB);
            sf.setPadding(0, dp(2), 0, 0);
            tombListBox.addView(sf);
        }
        if (AutoService.tombPkgs.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("清单为空。添加后，只有退到纯缓存态并超过等待时间的应用才会被冻。");
            t.setTextSize(10);
            t.setTextColor(SUB);
            t.setPadding(0, dp(4), 0, 0);
            tombListBox.addView(t);
            return;
        }
        for (final String pkg : AutoService.tombPkgs) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(6), 0, dp(6));
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);

            TextView t = new TextView(this);
            String st = tombState.get(pkg);
            t.setText(st == null ? pkg : (pkg + "  ·  " + st));
            t.setTextSize(11);
            if (st == null) t.setTextColor(TXT);
            else if (st.startsWith("冻结中") || st.startsWith("已暂停")) t.setTextColor(GREEN);
            else if (st.startsWith("闲置") || st.startsWith("状态未知")) t.setTextColor(SUB);
            else if (st.startsWith("无进程")) t.setTextColor(SUB);
            else if (st.startsWith("在跑")) t.setTextColor(ORANGE);
            else t.setTextColor(ORANGE);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));

            Button bu = new Button(this);
            bu.setText("解冻");
            bu.setAllCaps(false);
            bu.setTextSize(10);
            bu.setTextColor(GREEN);
            GradientDrawable g = new GradientDrawable();
            g.setColor(CARD2);
            g.setCornerRadius(dp(8));
            bu.setBackground(g);
            bu.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    AutoService.requestThaw(MainActivity.this, pkg);
                    toast("已向模块发送解冻请求：" + pkg);
                }
            });
            row.addView(bu, new LinearLayout.LayoutParams(dp(64), -2));

            row.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    AutoService.tombPkgs.remove(pkg);
                    AutoService.savePrefs(MainActivity.this);
                    refreshTombList();
                    toast("已从清单移除：" + pkg);
                    return true;
                }
            });
            tombListBox.addView(row);
        }
    }

    // ================= 策略操作 =================
    void onAction(final int id) {
        if (mode != ROOT_PERM) {
            toast("当前为只读模式，需要永久 ROOT");
            return;
        }
        String title = "", msg = "";
        switch (id) {
            case 1: title = "重置 ZRAM"; msg = "会先关闭 zram 交换、清零、重建并重新挂载。\n内存高负载时执行可能触发内核 panic 或短暂卡死，建议先关闭大应用。"; break;
            case 2: title = "关闭 ZRAM 交换"; msg = "执行 swapoff /dev/zram0。若 zram 中仍存有进程内存页，可能引发短暂卡顿甚至应用被杀。"; break;
            case 3: title = "重新开启 ZRAM 交换"; msg = "执行 mkswap + swapon /dev/zram0。需先设置好 disksize。"; break;
            case 4: title = "切换压缩算法"; msg = "修改 comp_algorithm 需要 zram 处于空闲状态，一般要先执行一次重置。"; break;
            case 5: title = "设置 ZRAM 大小"; msg = "将写入 /sys/block/zram0/disksize（单位字节），并重建 swap。"; break;
            case 6: title = "闪存 Swap（内存融合）"; msg = "关闭或开启系统内存融合的 vendorswap 分区。异常情况下可能影响系统稳定性。"; break;
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setNegativeButton("取消", null)
                .setPositiveButton("继续", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { doAction(id); }
                }).show();
    }

    void doAction(final int id) {
        if (id == 5) { askNumber(); return; }
        if (id == 4) { askAlgo(); return; }
        runOnUiThread(new Runnable() {
            public void run() {
                final String cmd;
                switch (id) {
                    case 1: cmd = "swapoff /dev/zram0 2>/dev/null; echo 1 > /sys/block/zram0/reset; "
                            + "echo 2147483648 > /sys/block/zram0/disksize; mkswap /dev/zram0; swapon /dev/zram0; echo OK"; break;
                    case 2: cmd = "swapoff /dev/zram0; echo OK"; break;
                    case 3: cmd = "mkswap /dev/zram0 2>/dev/null; swapon /dev/zram0; echo OK"; break;
                    default: cmd = "echo OK";
                }
                execAction(cmd);
            }
        });
    }

    void askAlgo() {
        final String[] algos = {"lz4", "zstd", "lz4hc", "lzo"};
        new AlertDialog.Builder(this).setTitle("选择压缩算法")
                .setItems(algos, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        execAction("echo " + algos[which] + " > /sys/block/zram0/comp_algorithm; echo OK");
                    }
                }).show();
    }

    void askNumber() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText("2147483648");
        et.setTextColor(TXT);
        new AlertDialog.Builder(this).setTitle("ZRAM 大小（字节）")
                .setMessage("2147483648 = 2GB，1073741824 = 1GB")
                .setView(et)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String v = et.getText().toString().trim();
                        execAction("swapoff /dev/zram0 2>/dev/null; echo 1 > /sys/block/zram0/reset; "
                                + "echo " + v + " > /sys/block/zram0/disksize; mkswap /dev/zram0; swapon /dev/zram0; echo OK");
                    }
                }).show();
    }

    void execAction(final String cmd) {
        new Thread(new Runnable() {
            public void run() {
                if (shell == null || !shell.alive) shell = RootShell.start();
                String r = shell != null && shell.alive ? shell.run(cmd + " 2>&1") : execOnce(new String[]{"su", "-c", cmd}, 8000);
                final String out = r == null ? "执行失败：无法取得 ROOT" : r.trim();
                ui.post(new Runnable() {
                    public void run() {
                        String low = out.toLowerCase();
                        if (low.contains("read-only") || low.contains("denied") || low.contains("no such")) {
                            toast("执行失败：" + out);
                        } else {
                            toast("已执行：" + (out.length() > 0 ? out : "完成"));
                        }
                        new Thread(new Runnable() { public void run() { tick(); } }).start();
                    }
                });
            }
        }).start();
    }

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        stopTombLive();
        alive = false;
        if (shell != null) shell.close();
        super.onDestroy();
    }

    // ================= 工具 =================
    String execOnce(String[] cmd, int timeoutMs) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            final BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            final StringBuilder sb = new StringBuilder();
            final BufferedReader fr = r;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    try {
                        String l;
                        while ((l = fr.readLine()) != null) sb.append(l).append('\n');
                    } catch (Exception e) { }
                }
            });
            t.start();
            boolean done = false;
            try { done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS); } catch (Exception e) { }
            if (!done) { p.destroy(); }
            t.join(800);
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Exception e) { }
        }
    }

    // ================= 数据模型 =================
    static class Snapshot {
        long memTotal, memAvail, memFree, cached, swapTotal, swapFree;
        boolean hasZram;
        long zramOrig, zramCompr, zramMemUsed, zramDisk;
        String zramAlgo, zramAlgoCur;
        List<SwapDev> swaps = new ArrayList<SwapDev>();
        String err;
    }

    static class SwapDev {
        String name, type;
        long size, used;
        boolean isZram;
    }

    // ================= 持久 ROOT shell =================
    static class RootShell {
        Process p;
        BufferedWriter w;
        BufferedReader r;
        boolean alive;

        static RootShell start() {
            RootShell s = new RootShell();
            try {
                s.p = Runtime.getRuntime().exec("su");
                s.w = new BufferedWriter(new OutputStreamWriter(s.p.getOutputStream()));
                s.r = new BufferedReader(new InputStreamReader(s.p.getInputStream()));
                final BufferedReader er = new BufferedReader(new InputStreamReader(s.p.getErrorStream()));
                Thread et = new Thread(new Runnable() {
                    public void run() { try { while (er.readLine() != null) { } } catch (Exception e) { } }
                });
                et.setDaemon(true);
                et.start();

                s.w.write("id\n");
                s.w.flush();
                final StringBuilder first = new StringBuilder();
                final BufferedReader fr = s.r;
                Thread rt = new Thread(new Runnable() {
                    public void run() {
                        try { String l = fr.readLine(); if (l != null) first.append(l); } catch (Exception e) { }
                    }
                });
                rt.setDaemon(true);
                rt.start();
                rt.join(3000);
                s.alive = first.toString().contains("uid=0");
                if (s.alive) s.run("echo ready");
                return s;
            } catch (Exception e) {
                s.alive = false;
                return s;
            }
        }

        String run(String cmd) {
            if (!alive) return null;
            try {
                w.write(cmd);
                w.write("\n");
                w.write("echo __EOC__\n");
                w.flush();
                StringBuilder sb = new StringBuilder();
                String l;
                int guard = 0;
                while ((l = r.readLine()) != null) {
                    if (l.equals("__EOC__")) break;
                    sb.append(l).append('\n');
                    if (++guard > 20000) break;
                }
                return sb.toString();
            } catch (Exception e) {
                alive = false;
                return null;
            }
        }

        void close() {
            try { w.write("exit\n"); w.flush(); } catch (Exception e) { }
            try { p.destroy(); } catch (Exception e) { }
        }
    }

    // ================= 环形仪表盘 =================
    static class Gauge extends View {
        float pct = 0;
        String title = "", sub = "";
        Paint arcBg = new Paint(), arcFg = new Paint(), tPaint = new Paint(), sPaint = new Paint(), lPaint = new Paint();

        Gauge(Activity a) {
            super(a);
            arcBg.setAntiAlias(true);
            arcBg.setStyle(Paint.Style.STROKE);
            arcBg.setStrokeWidth(dp(a, 14));
            arcBg.setColor(0xFF232C39);
            arcBg.setStrokeCap(Paint.Cap.ROUND);
            arcFg.setAntiAlias(true);
            arcFg.setStyle(Paint.Style.STROKE);
            arcFg.setStrokeWidth(dp(a, 14));
            arcFg.setStrokeCap(Paint.Cap.ROUND);
            arcFg.setColor(MainActivity.BLUE);
            tPaint.setAntiAlias(true);
            tPaint.setColor(MainActivity.TXT);
            tPaint.setTextSize(dp(a, 34));
            tPaint.setTextAlign(Paint.Align.CENTER);
            tPaint.setFakeBoldText(true);
            sPaint.setAntiAlias(true);
            sPaint.setColor(MainActivity.SUB);
            sPaint.setTextSize(dp(a, 12));
            sPaint.setTextAlign(Paint.Align.CENTER);
            lPaint.setAntiAlias(true);
            lPaint.setColor(MainActivity.SUB);
            lPaint.setTextSize(dp(a, 12));
            lPaint.setTextAlign(Paint.Align.CENTER);
        }

        int dp(Activity a, int v) {
            return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics());
        }

        void set(float p, String t, String s) {
            pct = p; title = t; sub = s;
            invalidate();
        }

        int colorFor(float p) {
            if (p < 60) return MainActivity.GREEN;
            if (p < 80) return MainActivity.ORANGE;
            return MainActivity.RED;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float rad = Math.min(w, h) / 2f - dpX(22);
            RectF oval = new RectF(cx - rad, cy - rad, cx + rad, cy + rad);
            c.drawArc(oval, 150, 240, false, arcBg);
            arcFg.setColor(colorFor(pct));
            c.drawArc(oval, 150, 240f * Math.min(pct, 100f) / 100f, false, arcFg);
            c.drawText(String.format("%.0f%%", pct), cx, cy + dpX(4), tPaint);
            c.drawText(title, cx, cy + dpX(30), lPaint);
            c.drawText(sub, cx, cy + rad + dpX(10), sPaint);
        }

        int dpX(int v) {
            return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
        }

        int dp(android.content.Context a, int v) {
            return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
        }
    }

    // ================= 迷你折线图 =================
    static class Spark extends View {
        List<Float> data = new ArrayList<Float>();
        float max = 100f;
        int lineColor = MainActivity.BLUE;
        Paint p = new Paint(), fill = new Paint();

        Spark(Activity a) {
            super(a);
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(a, 2f));
            fill.setAntiAlias(true);
            fill.setStyle(Paint.Style.FILL);
        }

        int dp(Activity a, float v) {
            return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics());
        }

        void setLineColor(int c) {
            lineColor = c;
            p.setColor(c);
            fill.setColor((c & 0x00FFFFFF) | 0x22000000);
        }

        void setData(List<Float> d, float mx) {
            data = new ArrayList<Float>(d);
            max = mx;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            if (data.size() < 2) return;
            int w = getWidth(), h = getHeight();
            float step = (float) w / (data.size() - 1);
            android.graphics.Path path = new android.graphics.Path();
            for (int i = 0; i < data.size(); i++) {
                float x = i * step;
                float y = h - (Math.min(data.get(i), max) / max) * (h - 4) - 2;
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            c.drawPath(path, p);

            android.graphics.Path fp = new android.graphics.Path(path);
            fp.lineTo(w, h);
            fp.lineTo(0, h);
            fp.close();
            c.drawPath(fp, fill);
        }
    }
}