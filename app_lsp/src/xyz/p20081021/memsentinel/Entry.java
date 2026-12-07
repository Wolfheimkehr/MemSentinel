package xyz.p20081021.memsentinel.lspatch;

import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 内存哨兵 LSPatch  v1.21
 *
 * 冻结的执行细节全部在 FreezeEngine，判断逻辑在 FreezeCore（可单测）。
 * 本类只负责：挂钩子、同步配置、维护冻结账目、把状态回传给主程序。
 *
 * ===== 能力边界（务必理解）=====
 * LSPosed 只能钩 Java 层。lmkd 是独立原生进程，不受 Zygote 注入影响，
 * Java 钩子碰不到它的选杀逻辑。所以本模块不做「拦截 lmkd 查杀」，
 * 而是从 system_server 内部干预上层 adj 计算与上层回收调用：
 *
 *   1. Hook OomAdjuster.applyOomAdjLocked —— 系统每次重算 adj 后，
 *      若目标是白名单进程且 adj 被拉高，立即改回目标值。
 *      相比旧的 4 秒轮询，这里能做到「系统刚改完就改回来」。
 *   2. Hook AMS.killBackgroundProcesses / forceStopPackage —— 可选，
 *      默认关闭。开启后拦截对白名单包的上层强杀。
 *   3. 保留轮询兜底：钩子全部失效时（ROM 魔改类名）仍按 4 秒校正一次。
 *
 * ===== 安全设计 =====
 * 1. 所有钩子方法按名字批量挂，找不到就跳过，不抛异常
 * 2. 钩子体内全部 try/catch，异常只写 Xposed 日志，绝不影响 system_server
 * 3. 拿不到 Context / 配置读取失败 → 退回上次缓存；缓存也没有 → 不动作
 * 4. 所有写入只涉及 oom_score_adj 与「取消上层强杀」，不碰任何内核节点
 */
public class Entry implements IXposedHookLoadPackage {

    static final String TAG = "MemSentinel-LSP";
    static final String AUTH = "xyz.p20081021.memsentinel.white";

    static volatile int targetAdj = 200;   // 可被模块设置界面覆盖
    static final String MOD_AUTH = "xyz.p20081021.memsentinel.lspatch.cfg";
    static final long CFG_TTL = 15000L;   // 配置缓存 15 秒，避免频繁拉起主程序
    static final long WHITE_TTL = 15000L;

    static volatile boolean started = false;
    static volatile Context appCtx;

    // 模块开关（从主程序读）
    static volatile boolean cfgActive = false;
    static volatile boolean cfgOverride = true;
    static volatile boolean cfgBlockKill = false;
    static volatile long cfgAt = 0;

    static volatile Set<String> white = new HashSet<String>();
    /** 学习结果：pkg -> 2 常驻 / 1 墓碑 */
    static volatile Map<String, Integer> policy = new java.util.concurrent.ConcurrentHashMap<String, Integer>();
    /** 上一轮各包的最重要等级，用来识别前台切换与进程消失 */
    static final Map<String, Integer> lastImp = new java.util.concurrent.ConcurrentHashMap<String, Integer>();
    /** pkg -> pid，冻结时需要 */
    static final Map<String, Integer> pids = new java.util.concurrent.ConcurrentHashMap<String, Integer>();
    static volatile long whiteAt = 0;

    static volatile Method mSetOomAdj;

    // ---------- 主动墓碑 v1.9（冻结执行见 FreezeEngine）----------
    static volatile Object amsObj;
    static volatile Object cachedOpt;        // CachedAppOptimizer 实例
    static volatile Method mFreezeProcess;   // 系统冻结入口（仅用于状态页展示）
    static volatile String tombDbg = "未初始化";
    static volatile Method mUnfreezeProcess; // 系统解冻入口（仅用于状态页展示）
    /** 系统在 applyOomAdjLocked 里递给我们 ProcessRecord，直接留用，无需反射摸结构 */
    static final Map<String, Object> recMap = new java.util.concurrent.ConcurrentHashMap<String, Object>();
    static volatile boolean cfgTombActive = false;
    static volatile Set<String> tombPkgs = new HashSet<String>();
    /** 每个墓碑目标的卡点原因，用于界面排查 */
    /** 运行日志环形缓冲，供主程序导出 */
    static final java.util.ArrayDeque<String> ring = new java.util.ArrayDeque<String>();
    static final java.util.Map<String, String> lastDiagLog = new java.util.HashMap<String, String>();

    static void mlog(String msg) {
        try {
            String ts = new java.text.SimpleDateFormat("MM-dd HH:mm:ss",
                    java.util.Locale.US).format(new java.util.Date());
            synchronized (ring) {
                ring.addLast(ts + "  " + msg.replace("\n", " / "));
                while (ring.size() > 400) ring.removeFirst();
            }
        } catch (Throwable t) { }
    }

    static String logsText() {
        StringBuilder b = new StringBuilder();
        synchronized (ring) {
            for (String l : ring) {
                if (b.length() > 0) b.append('\n');
                b.append(l);
            }
        }
        return b.toString();
    }

    static final Map<String, String> tombDiag = new java.util.concurrent.ConcurrentHashMap<String, String>();
    static volatile int cfgThawSeq = 0;
    static volatile Set<String> thawList = new HashSet<String>();
    static volatile int lastThawSeq = -1;
    /** 手动解冻后的冷却：pkg -> 时间戳，冷却期内不再自动冻回去 */
    static final Map<String, Long> thawAt = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    /** 冻结期间采样的 CPU tick，用来验证是不是真的停住了 */
    static final Map<String, Long> frozenCpu = new java.util.concurrent.ConcurrentHashMap<String, Long>();

    static long procCpu(int pid) {
        if (pid <= 0) return -1;
        java.io.BufferedReader r = null;
        try {
            r = new java.io.BufferedReader(new java.io.FileReader("/proc/" + pid + "/stat"));
            String l = r.readLine();
            if (l == null) return -1;
            int k = l.lastIndexOf(')');
            if (k < 0) return -1;
            String[] f = l.substring(k + 2).trim().split(" ");
            return Long.parseLong(f[11]) + Long.parseLong(f[12])
                    + Long.parseLong(f[13]) + Long.parseLong(f[14]);
        } catch (Throwable t) {
            return -1;
        } finally {
            if (r != null) try { r.close(); } catch (Throwable t) { }
        }
    }
    /** 上次冻结失败的时刻：失败后 60 秒内不再重试，避免每 4 秒刷一条报错 */
    static final Map<String, Long> freezeFailAt = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    static volatile int statFrozen = 0;
    /** 冻结超时（默认 30 分钟），到点自动解冻；纯定时器，不影响功能开关 */
    static volatile long tombTimeoutMs = 1800000L;

    // ---------- 墓碑 ----------
    static volatile boolean cfgTomb = false;
    static volatile boolean cfgExempt = true;
    /** 兼容冻结：SIGSTOP 停进程，不依赖系统冻结接口 */
    static volatile boolean cfgSigStop = false;
    static volatile long tombDelayMs = 30000L;
    /** 退到后台的时刻 */
    static final Map<String, Long> bgAt = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    /** 变成纯缓存态（importance>=400）的时刻，墓碑按这个计时 */
    static final Map<String, Long> cachedAt = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    /**
     * 已冻结：pkg -> {pid, uid, 冻结时刻, 生效策略, 被厂商解冻后重冻次数}
     * 钩子线程读、keeper 线程写，必须并发安全。
     */
    static final java.util.concurrent.ConcurrentHashMap<String, long[]> frozen =
            new java.util.concurrent.ConcurrentHashMap<String, long[]>();
    /** 解冻钩子是否挂载成功。没挂上就绝不冻结，否则点开会卡死。 */
    static volatile boolean thawHookReady = false;
    /** 模块启动后是否清理过上一轮残留的冻结 */
    static volatile boolean startupCleanDone = false;

    static volatile int statOverride = 0;   // 被强制改回 adj 的次数
    static volatile int statBlocked = 0;    // 被拦截的强杀次数
    static volatile int statExempt = 0;     // 阻止系统冻结的次数
    static final Map<String, Long> exemptLogAt = new java.util.concurrent.ConcurrentHashMap<String, Long>();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (lp == null || !"android".equals(lp.packageName)) return;
        try {
            hookAmsConstructor(lp);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": AMS 钩子失败 " + t);
        }
    }

    // ==================== 第一阶段：拿 Context ====================
    static void hookAmsConstructor(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        Class<?> ams = Class.forName("com.android.server.am.ActivityManagerService", false, lp.classLoader);
        XposedBridge.hookAllConstructors(ams, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (started) return;
                    Context c = findContext(param.thisObject);
                    if (c == null) {
                        XposedBridge.log(TAG + ": 未取到 Context，模块静默");
                        return;
                    }
                    appCtx = c;
                    amsObj = param.thisObject;
                    started = true;
                    XposedBridge.log(TAG + ": Context 已取得，开始挂载增强钩子");
                    hookOomAdjuster(param.thisObject.getClass().getClassLoader());
                    hookKillPaths(param.thisObject.getClass().getClassLoader());
                    thawHookReady = hookThawPaths(param.thisObject.getClass().getClassLoader());
                    hookFreezeExempt(param.thisObject.getClass().getClassLoader());
                    hookUnfreezeLog(param.thisObject.getClass().getClassLoader());
                    initTombEngine(param.thisObject);
                    startKeeper(c);
                    XposedBridge.log(TAG + ": 初始化完成，目标 adj=" + targetAdj);
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": 初始化异常 " + t);
                }
            }
        });
    }

    static Context findContext(Object ams) {
        try {
            Field f = ams.getClass().getDeclaredField("mContext");
            f.setAccessible(true);
            Object v = f.get(ams);
            if (v instanceof Context) return (Context) v;
        } catch (Throwable t) { }
        Class<?> c = ams.getClass();
        while (c != null) {
            try {
                for (Field f : c.getDeclaredFields()) {
                    if (Context.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        Object v = f.get(ams);
                        if (v instanceof Context) return (Context) v;
                    }
                }
            } catch (Throwable t) { }
            c = c.getSuperclass();
        }
        return null;
    }

    // ==================== 第二阶段：OomAdjuster 实时覆盖 ====================
    static void hookOomAdjuster(ClassLoader cl) {
        try {
            Class<?> oa = Class.forName("com.android.server.am.OomAdjuster", false, cl);
            final int[] n = {0};
            XposedBridge.hookAllMethods(oa, "applyOomAdjLocked", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    n[0]++;
                    try {
                        Object rec = param.args.length > 0 ? param.args[0] : null;
                        if (rec == null) return;
                        String name = extractProcessName(rec);
                        if (name == null) return;
                        String base = basePkg(name);
                        recMap.put(base, rec);   // 系统白送的 ProcessRecord，墓碑直接复用

                        if (!cfgOverride || !cfgActive) return;
                        if (!isProtected(base)) return;

                        int pid = extractPid(rec);
                        if (pid <= 0) return;
                        Method m = mSetOomAdj;
                        if (m == null) {
                            m = Class.forName("android.os.Process").getMethod("setOomAdj", int.class, int.class);
                            mSetOomAdj = m;
                        }
                        m.invoke(null, pid, targetAdj);
                        if (++statOverride == 1 || statOverride % 50 == 0) {
                            XposedBridge.log(TAG + ": 已拉回 " + base + " adj=" + targetAdj
                                    + "（累计 " + statOverride + " 次）");
                        }
                    } catch (Throwable t) { }
                }
            });
            XposedBridge.log(TAG + ": OomAdjuster 钩子已挂，applyOomAdjLocked 重载数待运行时统计");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": OomAdjuster 不可用，降级为轮询模式 " + t);
        }
    }

    // ==================== 第三阶段：拦截上层强杀（可选） ====================
    static void hookKillPaths(ClassLoader cl) {
        hookPackageCall("com.android.server.am.ActivityManagerService",
                "killBackgroundProcesses", "AMSKill", cl);
        hookPackageCall("com.android.server.am.ActivityManagerService",
                "forceStopPackage", "AMSForceStop", cl);
    }

    static void hookPackageCall(String cls, String method, final String tag, ClassLoader cl) {
        try {
            Class<?> c = Class.forName(cls, false, cl);
            XposedBridge.hookAllMethods(c, method, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!cfgBlockKill || !cfgActive) return;
                        if (param.args.length == 0) return;
                        Object a0 = param.args[0];
                        if (!(a0 instanceof String)) return;
                        String pkg = (String) a0;
                        if (pkg == null) return;
                        if (!isProtected(basePkg(pkg))) return;
                        // 关键：我方主动冻结的进程不拦杀。万一解冻出问题，
                        // 放行 AMS kill 让系统杀掉重建，而不是锁死黑屏。
                        if (frozen.containsKey(basePkg(pkg))) {
                            XposedBridge.log(TAG + ": 放行 AMS 杀指令（冻结中）" + tag + " → " + pkg);
                            report("放行杀指令（冻结中）：" + pkg);
                            return;
                        }
                        param.setResult(null);
                        statBlocked++;
                        XposedBridge.log(TAG + ": 已拦截 " + tag + " → " + pkg);
                        report("拦截 " + tag + "：" + pkg);
                    } catch (Throwable t) { }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": " + method + " 钩子跳过 " + t);
        }
    }

    // ==================== 反射取值 ====================
    static String extractProcessName(Object rec) {
        // 直连字段
        String v = readString(rec, "processName");
        if (v != null) return v;
        // 新版本可能藏在 info 里
        try {
            Field f = findField(rec.getClass(), "info");
            if (f != null) {
                f.setAccessible(true);
                Object info = f.get(rec);
                if (info != null) {
                    String s = readString(info, "processName");
                    if (s != null) return s;
                }
            }
        } catch (Throwable t) { }
        return null;
    }

    static int extractPid(Object rec) {
        for (String n : new String[]{"pid", "mPid"}) {
            try {
                Field f = findField(rec.getClass(), n);
                if (f != null) {
                    f.setAccessible(true);
                    Object o = f.get(rec);
                    if (o instanceof Integer) return (Integer) o;
                }
            } catch (Throwable t) { }
        }
        for (String n : new String[]{"getPid"}) {
            try {
                Method m = rec.getClass().getMethod(n);
                Object o = m.invoke(rec);
                if (o instanceof Integer) return (Integer) o;
            } catch (Throwable t) { }
        }
        return -1;
    }

    static String readString(Object o, String field) {
        try {
            Field f = findField(o.getClass(), field);
            if (f == null) return null;
            f.setAccessible(true);
            Object v = f.get(o);
            return v instanceof String ? (String) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static Field findField(Class<?> c, String name) {
        while (c != null) {
            try {
                return c.getDeclaredField(name);
            } catch (Throwable t) { }
            c = c.getSuperclass();
        }
        return null;
    }

    // ==================== 白名单与配置 ====================
    static String basePkg(String n) {
        int i = n.indexOf(':');
        return i >= 0 ? n.substring(0, i) : n;
    }

    /**
     * 只读内存缓存，绝不在这里做 IPC。
     * 钩子运行在 system_server 的 AMS 锁内，跨进程 query 会拖住整个系统。
     * 刷新一律交给后台 keeper 线程。
     */
    static boolean isProtected(String pkg) {
        if (pkg == null || pkg.length() == 0) return false;
        // 墓碑名单优先：若同时对它拉回 adj，内核值被钉在 targetAdj(200)，
        // adj>=900 判据永远不成立，系统也会把它当成"可感知"进程而不肯冻结
        if (tombPkgs.contains(pkg)) return false;
        if (white.contains(pkg)) return true;
        Integer p = policy.get(pkg);
        return p != null && p.intValue() == 2;   // 学习判定为「常驻」的也纳入保护
    }

    static synchronized void refreshIfStale() {
        long now = System.currentTimeMillis();
        if (now - cfgAt > CFG_TTL || now - whiteAt > WHITE_TTL) {
            Context c = appCtx;
            if (c == null) return;
            readConfig(c);
            if (cfgAt == 0) readModCfg(c);   // 主程序没装/未起时的兜底
            readWhite(c);
            readPolicy(c);
            readTomb(c);
        }
    }

    static void readConfig(Context ctx) {
        Cursor c = null;
        try {
            Map<String, String> m = new HashMap<String, String>();
            c = ctx.getContentResolver()
                    .query(Uri.parse("content://" + AUTH + "/config"), null, null, null, null);
            if (c != null) {
                while (c.moveToNext()) {
                    m.put(c.getString(0), c.getString(1));
                }
            }
            if (m.isEmpty()) return;   // 读不到就保留上次值
            cfgActive = "1".equals(m.get("active"));
            cfgOverride = "1".equals(m.get("override"));
            cfgBlockKill = "1".equals(m.get("blockKill"));
            cfgTombActive = "1".equals(m.get("tomb"));
            try { cfgThawSeq = Integer.parseInt(m.get("thawSeq")); } catch (Throwable t) { }
            try {
                int ts = Integer.parseInt(m.get("tombTimeoutSec"));
                if (ts >= 60 && ts <= 86400) tombTimeoutMs = ts * 1000L;
            } catch (Throwable t) { }
            String tp = m.get("thawPkgs");
            Set<String> ts = new HashSet<String>();
            if (tp != null) {
                for (String x : tp.split(",")) {
                    String v = x == null ? "" : x.trim();
                    if (v.length() > 0) ts.add(v);
                }
            }
            thawList = ts;
            cfgExempt = !"0".equals(m.get("exempt"));
            cfgSigStop = "1".equals(m.get("sigstop"));
            try {
                int d = Integer.parseInt(m.get("tombDelaySec"));
                if (d >= 10 && d <= 3600) tombDelayMs = d * 1000L;
            } catch (Throwable t) { }
            try {
                int a = Integer.parseInt(m.get("adj"));
                if (a >= 50 && a <= 900) targetAdj = a;
            } catch (Throwable t) { }
            mlog("配置 墓碑=" + (cfgTombActive ? "开" : "关") + " 信号冻结="
                    + (cfgSigStop ? "开" : "关") + " 名单=" + tombPkgs.size()
                    + " 延迟=" + (tombDelayMs / 1000L) + "s");
            cfgAt = System.currentTimeMillis();
        } catch (Throwable t) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable t) { }
        }
    }

    static void readPolicy(Context ctx) {
        Cursor c = null;
        Map<String, Integer> out = new HashMap<String, Integer>();
        try {
            c = ctx.getContentResolver()
                    .query(Uri.parse("content://" + AUTH + "/policy"), null, null, null, null);
            if (c != null) {
                while (c.moveToNext()) {
                    String pkg = c.getString(0);
                    int p;
                    try { p = Integer.parseInt(c.getString(1)); } catch (Throwable t) { continue; }
                    if (pkg != null && pkg.length() > 0) out.put(pkg, p);
                }
            }
            policy = out;
        } catch (Throwable t) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable t) { }
        }
    }

    /** 模块设置界面写的配置，优先级高于主程序。读不到就保持原值。 */
    static void readModCfg(Context ctx) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver()
                    .query(Uri.parse("content://" + MOD_AUTH + "/mcfg"), null, null, null, null);
            if (c == null) return;
            Map<String, String> m = new HashMap<String, String>();
            while (c.moveToNext()) {
                try { m.put(c.getString(0), c.getString(1)); } catch (Throwable t) { }
            }
            if (m.isEmpty()) return;
            if (m.containsKey("exempt")) cfgExempt = "true".equals(m.get("exempt"));
            if (m.containsKey("blockKill")) cfgBlockKill = "true".equals(m.get("blockKill"));
            if (m.containsKey("tomb")) cfgTombActive = "true".equals(m.get("tomb"));
            try {
                int a = Integer.parseInt(m.get("adj"));
                if (a >= 50 && a <= 900) targetAdj = a;
            } catch (Throwable t) { }
            try {
                int ts = Integer.parseInt(m.get("tombTimeoutMin")) * 60;
                if (ts >= 60) tombTimeoutMs = ts * 1000L;
            } catch (Throwable t) { }

        } catch (Throwable t) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable t) { }
        }
    }

    static void readTomb(Context ctx) {
        Cursor c = null;
        Set<String> out = new HashSet<String>();
        try {
            c = ctx.getContentResolver()
                    .query(Uri.parse("content://" + AUTH + "/tomb"), null, null, null, null);
            if (c != null) {
                while (c.moveToNext()) {
                    String s = c.getString(0);
                    if (s != null && s.trim().length() > 0) out.add(s.trim());
                }
            }
            tombPkgs = out;
        } catch (Throwable t) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable t) { }
        }
    }

    static void readWhite(Context ctx) {
        Cursor c = null;
        Set<String> out = new HashSet<String>();
        try {
            c = ctx.getContentResolver()
                    .query(Uri.parse("content://" + AUTH + "/white"), null, null, null, null);
            if (c != null) {
                while (c.moveToNext()) {
                    String s = c.getString(0);
                    if (s != null && s.trim().length() > 0) out.add(s.trim());
                }
            }
            white = out;
            whiteAt = System.currentTimeMillis();
        } catch (Throwable t) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable t) { }
        }
    }

    // ==================== 墓碑 ====================
    /**
     * 解冻钩子。返回 false 时绝不执行冻结 —— 这是唯一的安全阀：
     * 冻结后若无法在用户点开时解冻，应用会卡死到重启。
     */
    static boolean hookThawPaths(ClassLoader cl) {
        boolean any = false;
        String[][] targets = {
                {"com.android.server.wm.ActivityTaskManagerService", "startActivityAsUser"},
                {"com.android.server.wm.ActivityTaskManagerService", "startActivity"},
                {"com.android.server.wm.ActivityTaskManagerService", "startActivityFromRecents"},
                {"com.android.server.wm.ActivityTaskManagerService", "moveTaskToFront"},
                {"com.android.server.am.ActivityManagerService", "startProcessLocked"},
        };
        for (String[] t : targets) {
            try {
                Class<?> c = Class.forName(t[0], false, cl);
                XposedBridge.hookAllMethods(c, t[1], new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            String pkg = pkgFromArgs(param.args);
                            if (pkg == null) return;
                            final String base = basePkg(pkg);
                            if (!frozen.containsKey(base)) return;
                            // 同步解冻：系统下一步就要往这个进程投递事务，
                            // 异步解冻会有一段「进程还冻着、事务已经发出去」的窗口
                            long t0 = System.currentTimeMillis();
                            thawNow(base);
                            long cost = System.currentTimeMillis() - t0;
                            if (cost > 50) mlog("解冻耗时 " + cost + "ms " + base);
                        } catch (Throwable e) {
                            XposedBridge.log(TAG + ": 解冻钩子异常 " + e);
                        }
                    }
                });
                any = true;
            } catch (Throwable e) { }
        }
        if (any) XposedBridge.log(TAG + ": 解冻钩子已就绪，墓碑功能可用");
        else XposedBridge.log(TAG + ": 解冻钩子全部失败，墓碑功能自动禁用");
        return any;
    }

    /**
     * 冻结豁免：系统自带的 Cached Apps Freezer 会冻结缓存应用。
     * 对常驻白名单的包直接返回 false，让系统跳过冻结
     * —— 这是安全的方向：只是不冻，不会造成任何卡死。
     */
    /** 记录每一次系统解冻的原因：是我们回前台、收到广播、还是被换了进程 */
    static void hookUnfreezeLog(ClassLoader cl) {
        try {
            Class<?> opt = Class.forName("com.android.server.am.CachedAppOptimizer", false, cl);
            String[] ms = {"unfreezeAppLSP", "unfreezeAppInternalLSP", "unfreezeProcess",
                    "unfreezeTemporarily", "unfreezeApp"};
            for (String mn : ms) {
                try {
                    XposedBridge.hookAllMethods(opt, mn, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (param.args.length == 0) return;
                                Object rec = param.args[0];
                                if (rec == null) return;
                                String name = extractProcessName(rec);
                                if (name == null) name = recPkg(rec);
                                if (name == null) return;
                                String bn = basePkg(name);
                                if (!tombPkgs.contains(bn) && !frozen.containsKey(bn)) return;
                                String reason = "";
                                for (int k = param.args.length - 1; k >= 1; k--) {
                                    Object a = param.args[k];
                                    if (a instanceof String) { reason = (String) a; break; }
                                    if (a instanceof Integer) { reason = "#" + a; break; }
                                }
                                mlog("解冻请求 " + (name == null ? "?" : basePkg(name))
                                        + " via " + param.method.getName()
                                        + (reason.length() > 0 ? " reason=" + reason : ""));
                            } catch (Throwable t) { }
                        }
                    });
                } catch (Throwable t) { }
            }
        } catch (Throwable t) { }
    }

    static void hookFreezeExempt(ClassLoader cl) {
        try {
            Class<?> opt = Class.forName("com.android.server.am.CachedAppOptimizer", false, cl);
            final String[] methods = {"freezeProcess", "freezeProcessSync", "freezeAppAsync"};
            int ok = 0;
            for (String m : methods) {
                try {
                    XposedBridge.hookAllMethods(opt, m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object rec = param.args.length > 0 ? param.args[0] : null;
                                if (rec == null) return;
                                String name = extractProcessName(rec);
                                if (name == null) return;
                                if (!cfgExempt) return;
                                String base = basePkg(name);
                                if (!isProtected(base)) return;
                                param.setResult(mBooleanFalse());
                                statExempt++;
                                long now = System.currentTimeMillis();
                                Long last = exemptLogAt.get(base);
                                if (last == null || now - last > 60000L) {
                                    exemptLogAt.put(base, now);
                                    XposedBridge.log(TAG + ": 阻止系统冻结 " + base
                                            + "（累计 " + statExempt + " 次）");
                                    report("阻止系统冻结：" + base);
                                }
                            } catch (Throwable t) { }
                        }
                    });
                    ok++;
                } catch (Throwable t) { }
            }
            XposedBridge.log(TAG + ": 冻结豁免已挂载（" + ok + " 个方法）");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": CachedAppOptimizer 不可用，无法豁免系统冻结 " + t);
        }
    }

    static Object mBooleanFalse() {
        return Boolean.FALSE;
    }

    static String pkgFromArgs(Object[] args) {
        if (args == null) return null;
        for (Object a : args) {
            if (a instanceof android.content.Intent) {
                android.content.Intent i = (android.content.Intent) a;
                try {
                    if (i.getComponent() != null) return i.getComponent().getPackageName();
                    if (i.getPackage() != null) return i.getPackage();
                } catch (Throwable t) { }
            }
        }
        // startProcessLocked 这类方法的包名是直接以 String 传参的。
        // 只认「确实在冻结表里」的包名，避免把任意字符串当成包名去解冻。
        for (Object a : args) {
            if (a instanceof String) {
                String s = (String) a;
                if (s != null && s.length() > 3 && s.indexOf('.') > 0
                        && frozen.containsKey(basePkg(s))) {
                    return s;
                }
            }
        }
        return null;
    }

    /**
     * 解冻一个包：按冻结时记录的策略走对应接口，并把内核侧的冻结点全部清掉。
     * 无论账目在不在，都做一次真正的解冻 —— 这是「应用能被打开」的最后一道保险。
     */
    static void thawNow(String pkg) {
        if (pkg == null) return;
        long[] f = frozen.remove(pkg);
        int pid = f == null ? -1 : (int) f[0];
        int strategy = f == null ? FreezeCore.STRATEGY_NONE : (int) f[3];
        try {
            FreezeEngine.thawPackage(pkg, strategy, pid);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": 解冻异常 " + pkg + " " + t);
        }
        frozenCpu.remove(pkg);
        FreezeEngine.pidStrategy.remove(Integer.valueOf(pid));
        thawAt.put(pkg, System.currentTimeMillis());
    }

    /** 冻结表里所有包全部解冻（总闸关闭、模块退出前调用） */
    static void thawAll() {
        for (String pkg : new ArrayList<String>(frozen.keySet())) {
            thawNow(pkg);
            XposedBridge.log(TAG + ": 已解冻 " + pkg);
            report("墓碑解冻：" + pkg);
        }
    }

    /**
     * 模块刚起来时清一遍残留：临时 root 环境里模块可能死过一次再被拉起，
     * 上一轮直写 cgroup 冻上的进程没人认领，不清掉会一直冻着。
     * 只对名单里的包动手，且只做「解冻」这个安全方向的动作。
     */
    static void startupThaw() {
        try {
            for (String pkg : tombPkgs) {
                if (pkg == null) continue;
                for (Integer p : allPidsOf(pkg)) {
                    int pid = p.intValue();
                    if (FreezeEngine.isFrozen(pid)) {
                        FreezeEngine.thawPid(pid, FreezeCore.STRATEGY_SYSTEM);
                        mlog("启动清理：发现残留冻结并已解冻 " + pkg + " pid=" + pid);
                    }
                }
            }
        } catch (Throwable t) { }
    }

    /**
     * 初始化墓碑引擎：从 AMS 里捞出 CachedAppOptimizer，探测内核冻结能力，
     * 然后交给 FreezeEngine。
     */
    static volatile Object amsRef = null;

    static void initTombEngine(Object ams) {
        try {
            amsRef = ams;
            if (appCtx == null) { try { Context c = findContext(ams); if (c != null) appCtx = c; } catch (Throwable t) { } }
            Object opt = pickOpt(ams);
            if (opt == null) {
                // 一层嵌套：OomAdjuster / ProcessList 里可能持有它
                for (Field f : allFields(ams.getClass())) {
                    String tn = f.getType().getName();
                    if (tn.contains("OomAdjuster") || tn.contains("ProcessList")
                            || tn.endsWith("ActivityManagerService")) {
                        Object inner = readField(f, ams);
                        if (inner != null) {
                            opt = pickOpt(inner);
                            if (opt != null) break;
                        }
                    }
                }
            }
            cachedOpt = opt;
            FreezeEngine.init(ams, opt, appCtx);
            mFreezeProcess = FreezeEngine.mFreezeSystem;
            mUnfreezeProcess = FreezeEngine.mUnfreezeSystem;
            tombDbg = FreezeEngine.capText + "｜内核 " + FreezeEngine.kernel
                    + (opt == null ? "｜未取到 CachedAppOptimizer（只能直写 cgroup）" : "");
            mlog("引擎就绪 " + FreezeEngine.capText
                    + " 系统冻结入口=" + (mFreezeProcess != null)
                    + " 解冻入口=" + (mUnfreezeProcess != null));
            XposedBridge.log(TAG + ": 墓碑引擎就绪 " + tombDbg);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": 墓碑引擎初始化失败 " + t);
            cachedOpt = null;
        }
    }

    /** 在对象自身与其父类的所有字段里找类型名含 CachedAppOptimizer 的字段 */
    static Object pickOpt(Object o) {
        for (Field f : allFields(o.getClass())) {
            if (f.getType().getName().contains("CachedAppOptimizer")) {
                Object v = readField(f, o);
                if (v != null) return v;
            }
        }
        return null;
    }

    static java.util.List<Field> allFields(Class<?> c) {
        java.util.List<Field> out = new java.util.ArrayList<Field>();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) out.add(f);
            c = c.getSuperclass();
        }
        return out;
    }

    static Object readField(Field f, Object o) {
        try {
            f.setAccessible(true);
            return f.get(o);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 走系统原生入口冻结。返回 false 表示拿不到 ProcessRecord 或调用失败，绝不退化成 setProcessFrozen。 */
    static String recPkg(Object rec) {
        if (rec == null) return "";
        try {
            Method m = rec.getClass().getMethod("getProcessName");
            Object v = m.invoke(rec);
            if (v != null) return String.valueOf(v);
        } catch (Throwable t) { }
        try {
            Field f = rec.getClass().getDeclaredField("processName");
            f.setAccessible(true);
            Object v = f.get(rec);
            if (v != null) return String.valueOf(v);
        } catch (Throwable t) { }
        try {
            Field f = rec.getClass().getDeclaredField("info");
            f.setAccessible(true);
            Object v = f.get(rec);
            if (v != null) {
                try {
                    Field pkgf = v.getClass().getDeclaredField("packageName");
                    pkgf.setAccessible(true);
                    return String.valueOf(pkgf.get(v));
                } catch (Throwable t2) { }
            }
        } catch (Throwable t) { }
        return "";
    }

    /** recMap 没有时，去 AMS 的活动进程列表里捞 ProcessRecord */
    static Object findRec(String pkg) {
        return findRecFor(pkg, -1);
    }

    /**
     * 找 ProcessRecord。wantPid>0 时只认 pid 相符的那条（多进程应用的
     * :push/:remote 子进程和主进程共用一个包名，不按 pid 区分就会一直"已过期"）
     */
    static Object findRecFor(String pkg, int wantPid) {
        Object cached = recMap.get(pkg);
        if (cached != null && (wantPid <= 0 || extractPid(cached) == wantPid)) return cached;
        Object exact = null, byPid = null, sub = null;
        java.util.List<Object> holders = new java.util.ArrayList<Object>();
        if (amsRef != null) {
            holders.add(amsRef);
            for (Field f : allFields(amsRef.getClass())) {
                String tn = f.getType().getName();
                if (tn.contains("ProcessList") || tn.contains("OomAdjuster")) {
                    Object v = readField(f, amsRef);
                    if (v != null) holders.add(v);
                }
            }
        }
        for (Object h : holders) {
            for (Field f : allFields(h.getClass())) {
                if (!java.util.List.class.isAssignableFrom(f.getType())) continue;
                Object v = readField(f, h);
                if (!(v instanceof java.util.List)) continue;
                java.util.List<?> lst = (java.util.List<?>) v;
                if (lst.isEmpty()) continue;
                Object e0 = lst.get(0);
                if (e0 == null || !e0.getClass().getName().endsWith("ProcessRecord")) continue;
                int guard = 0;
                for (Object o : new java.util.ArrayList<Object>(lst)) {
                    if (++guard > 3000) break;
                    try {
                        String pn = recPkg(o);
                        if (wantPid > 0 && extractPid(o) == wantPid) byPid = o;
                        if (pkg.equals(pn)) { if (exact == null) exact = o; }
                        else if (pn != null && pn.startsWith(pkg + ":")) { if (sub == null) sub = o; }
                    } catch (Throwable t2) { }
                }
            }
        }
        Object r = byPid != null ? byPid : (exact != null ? exact : (cached != null ? cached : sub));
        if (r != null) recMap.put(pkg, r);
        return r;
    }

    /** 读内核 OOM 分值，读不到返回 -1 */
    static int adjOf(int pid) {
        if (pid <= 0) return -1;
        java.io.BufferedReader r = null;
        try {
            r = new java.io.BufferedReader(new java.io.FileReader("/proc/" + pid + "/oom_score_adj"));
            String l = r.readLine();
            return l == null ? -1 : Integer.parseInt(l.trim());
        } catch (Throwable t) {
            return -1;
        } finally {
            if (r != null) try { r.close(); } catch (Throwable t) { }
        }
    }

    /** 该包下所有进程的 pid（主进程 + :game/:service 等子进程），冻结必须逐个来 */
    static java.util.List<Integer> allPidsOf(String pkg) {
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        if (amsRef == null) return out;
        java.util.List<Object> holders = new java.util.ArrayList<Object>();
        holders.add(amsRef);
        for (Field f : allFields(amsRef.getClass())) {
            String tn = f.getType().getName();
            if (tn.contains("ProcessList")) {
                Object v = readField(f, amsRef);
                if (v != null) holders.add(v);
            }
        }
        for (Object h : holders) {
            for (Field f : allFields(h.getClass())) {
                if (!java.util.List.class.isAssignableFrom(f.getType())) continue;
                Object v = readField(f, h);
                if (!(v instanceof java.util.List)) continue;
                java.util.List<?> lst = (java.util.List<?>) v;
                if (lst.isEmpty()) continue;
                Object e0 = lst.get(0);
                if (e0 == null || !e0.getClass().getName().endsWith("ProcessRecord")) continue;
                int guard = 0;
                for (Object o : new java.util.ArrayList<Object>(lst)) {
                    if (++guard > 3000) break;
                    try {
                        String pn = recPkg(o);
                        if (pn != null && (pn.equals(pkg) || pn.startsWith(pkg + ":"))) {
                            int p = extractPid(o);
                            if (p > 0 && !out.contains(Integer.valueOf(p))) out.add(Integer.valueOf(p));
                        }
                    } catch (Throwable t2) { }
                }
            }
        }
        return out;
    }

    /** 音视频类后台可能在放声音，绝不冻结。模块侧自带一份，避免依赖主程序。 */
    static final String[] NO_FREEZE = {
            "tv.danmaku.bili", "com.ss.android.ugc.aweme", "com.smile.gifmaker",
            "com.netease.cloudmusic", "com.tencent.qqmusic", "com.kugou.android",
            "com.ximalaya.ting.android", "com.luna.music", "com.spotify.music",
            "com.google.android.youtube", "com.tencent.qqlive", "com.qiyi.video",
            "com.youku.phone", "com.hunantv.imgo.activity",
            "com.autonavi.minimap", "com.baidu.BaiduMap", "com.tencent.map",
            "com.google.android.apps.maps", "com.baidu.carlife"
    };

    static boolean noFreeze(String pkg) {
        if (pkg == null) return true;
        for (String p : NO_FREEZE) {
            if (pkg.equals(p) || pkg.startsWith(p + ".")) return true;
        }
        return false;
    }

    static void tombLoop(Context ctx) {
        try {
            tombLoopInner(ctx);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": tombLoop 异常 " + t);
        }
    }

    static void tombLoopInner(Context ctx) {
        long now = System.currentTimeMillis();

        // 手动解冻请求：主程序写列表并递增序号，模块只处理新序号
        int seq = cfgThawSeq;
        if (seq != lastThawSeq) {
            lastThawSeq = seq;
            boolean all = thawList.contains("*");
            for (String pkg : new ArrayList<String>(frozen.keySet())) {
                if (!all && !thawList.contains(pkg)) continue;
                thawNow(pkg);
                XposedBridge.log(TAG + ": 已解冻（" + (all ? "全部" : "手动") + "）" + pkg);
                report("墓碑解冻（" + (all ? "全部" : "手动") + "）：" + pkg);
            }
        }

        // 首轮清理：上一轮模块死掉时留下的冻结没人认领（临时 root 常见）
        if (!startupCleanDone) {
            startupCleanDone = true;
            startupThaw();
        }

        // 开关关掉：全部解冻，不留后患（总闸，非定时器）
        if (!cfgTombActive) {
            if (!frozen.isEmpty()) {
                thawAll();
                XposedBridge.log(TAG + ": 主动墓碑已关闭，全部解冻");
                report("主动墓碑已关闭，全部解冻");
            }
            return;
        }

        // 已冻结清单的日常维护
        for (String pkg : new ArrayList<String>(frozen.keySet())) {
            long[] f = frozen.get(pkg);
            if (f == null) continue;
            int pid = (int) f[0];

            // 1) 进程没了：清账，顺便把 binder 状态清干净
            if (pid <= 0 || !FreezeEngine.alive(pid)) {
                frozen.remove(pkg);
                frozenCpu.remove(pkg);
                FreezeEngine.releaseBinder(pid);
                continue;
            }

            // 2) 回到前台/可见：必须真的解冻再清账。
            //    直写 cgroup 的冻结系统并不知情，只删账会让应用永久冻着。
            Integer imp = lastImp.get(pkg);
            if (imp != null && imp.intValue() < 400) {
                long held = (now - f[2]) / 1000L;
                thawNow(pkg);
                mlog("回到前台 imp=" + imp + "，已解冻 " + pkg + "（冻结 " + held + "s）");
                report("墓碑解冻（回前台）：" + pkg);
                continue;
            }

            // 3) 内核事实复核：只有「明确读到未冻结」才认为被厂商解开、需要重冻。
            //    模块在 system_server 的独立 cgroup namespace 里读不到 cgroup.freeze，
            //    -1（未知）不能当成解冻，否则会无限重冻成功又被判失败的死循环。
            if (FreezeEngine.frozenTri(pid) == 0) {
                int refrozen = (int) f[4];
                if (FreezeCore.shouldRefreeze(refrozen, f[2], now)) {
                    f[4] = refrozen + 1;
                    f[2] = now;
                    if (FreezeEngine.freezePackage(pkg, pid, cfgSigStop)) {
                        mlog("被系统/厂商解冻，已重冻 " + pkg + "（第 " + (refrozen + 1) + " 次）");
                    } else {
                        frozen.remove(pkg);
                        FreezeEngine.releaseBinder(pid);
                        mlog("重冻失败，放弃 " + pkg + "：" + FreezeEngine.lastError);
                        tombDiag.put(pkg, "重冻失败：" + FreezeEngine.lastError);
                    }
                } else {
                    thawNow(pkg);
                    mlog("反复被解冻，不再拉扯 " + pkg);
                    tombDiag.put(pkg, "被厂商反复解冻，已放弃");
                }
                continue;
            }

            // 4) 假冻结复核：cgroup 说冻住了，CPU 却还在涨 = 厂商返回假值
            long cpu = procCpu(pid);
            Long prev = frozenCpu.get(pkg);
            if (cpu >= 0 && prev != null && cpu - prev.longValue() > 50) {
                mlog("冻结无效 " + pkg + " pid=" + pid + "，cpu tick +"
                        + (cpu - prev.longValue()));
                report("墓碑失效：" + pkg + " 冻结后仍在执行");
                thawNow(pkg);
                tombDiag.put(pkg, "假冻结：冻结后仍在执行");
                continue;
            }
            if (cpu >= 0) frozenCpu.put(pkg, cpu);
        }

        // 超时解冻：到点自动放开。只解冻这一个包，绝不影响功能开关本身
        for (String pkg : new ArrayList<String>(frozen.keySet())) {
            long[] f = frozen.get(pkg);
            if (f == null) continue;
            if (now - f[2] < tombTimeoutMs) continue;
            long min = (now - f[2]) / 60000L;
            thawNow(pkg);
            XposedBridge.log(TAG + ": 超时解冻 " + pkg + "（冻结 " + min + " 分钟）");
            report("墓碑超时解冻：" + pkg + "（" + min + " 分钟）");
        }

        Set<String> targets = tombPkgs;
        if (targets.isEmpty()) return;

        // 探测说不具备冻结能力时，不做「一票否决」式的放弃——探测可能误判
        // （freezer 不一定出现在 cgroup.controllers 里），真正的裁决在
        // freezePackage 内部：每一级都回读内核事实，失败会自动退避。

        for (String pkg : targets) {
            if (pkg == null || pkg.length() == 0) continue;
            if (frozen.containsKey(pkg)) { tombDiag.put(pkg, "已冻结"); continue; }
            Long fa = freezeFailAt.get(pkg);
            if (fa != null && !FreezeCore.shouldRetryAfterFail(fa.longValue(), now)) continue;
            if (isProtected(pkg)) {
                boolean w = white.contains(pkg);
                tombDiag.put(pkg, w ? "被白名单挡住" : "系统进程或 adj 过低");
                continue;
            }
            if (noFreeze(pkg)) { tombDiag.put(pkg, "音视频/导航类，禁止冻结"); continue; }
            Long ta = thawAt.get(pkg);
            if (ta != null) {
                if (now - ta < 120000L) {
                    tombDiag.put(pkg, "刚解冻，" + ((120000L - (now - ta)) / 1000L) + " 秒后重试");
                    continue;
                }
                thawAt.remove(pkg);
            }

            Long ca = cachedAt.get(pkg);
            if (ca == null) { tombDiag.put(pkg, "没记录到进入后台"); continue; }
            if (now - ca < tombDelayMs) {
                tombDiag.put(pkg, "后台 " + ((now - ca) / 1000L) + " 秒 / 需 " + (tombDelayMs / 1000L) + " 秒");
                continue;
            }

            Integer pidI = pids.get(pkg);
            int pidv = pidI == null ? -1 : pidI.intValue();
            Integer imp = lastImp.get(pkg);
            int impv = imp == null ? -1 : imp.intValue();
            int adjv = adjOf(pidv);
            Integer polv = policy.get(pkg);
            boolean pulledBack = polv != null && polv.intValue() == 2 && !tombPkgs.contains(pkg);
            boolean cached;
            if (impv >= 400) cached = true;
            else if (impv < 0 && !pulledBack && adjv >= 900) cached = true;
            else cached = false;
            if (!cached) {
                if (pulledBack && impv < 400) {
                    tombDiag.put(pkg, "imp=" + impv + " adj=" + adjv + "，被常驻策略拉回 adj，进不了缓存态");
                } else {
                    tombDiag.put(pkg, "imp=" + impv + " adj=" + adjv + "，未进缓存态");
                }
                continue;
            }

            if (!FreezeEngine.thawHookReadyGuard()) {
                tombDiag.put(pkg, "解冻钩子未就绪，禁止冻结");
                continue;
            }

            boolean okFrz = FreezeEngine.freezePackage(pkg, pidv, cfgSigStop);
            if (okFrz) {
                int realPid0 = FreezeEngine.lastFrozenPid > 0 ? FreezeEngine.lastFrozenPid : pidv;
                int strategy = FreezeCore.STRATEGY_NONE;
                Integer st = FreezeEngine.pidStrategy.get(Integer.valueOf(realPid0));
                if (st != null) strategy = st.intValue();
                tombDiag.put(pkg, "已冻结（" + FreezeCore.strategyName(strategy) + "）");
                mlog("冻结成功 " + pkg + " 策略=" + FreezeCore.strategyName(strategy));
                int uid = -1;
                try { uid = ctx.getPackageManager().getPackageUid(pkg, 0); } catch (Throwable t) { }
                // pids 表可能还没有这个包，用引擎实际冻住的 pid 记账，
                // 否则记成 -1 会在下一轮被当成「进程已退出」而立刻丢弃
                frozen.put(pkg, new long[]{realPid0, uid, now, strategy, 0});
                frozenCpu.put(pkg, procCpu(realPid0));
                statFrozen++;
                XposedBridge.log(TAG + ": 墓碑冻结 " + pkg + "（累计 " + statFrozen + " 次）");
                report("墓碑冻结：" + pkg);
            } else {
                tombDiag.put(pkg, "冻结失败：" + FreezeEngine.lastError);
                freezeFailAt.put(pkg, now);
                mlog("冻结失败 " + pkg + "：" + FreezeEngine.lastError);
            }
        }

        // 名单里每个包的卡点，变化了才记一条，避免刷屏
        for (String p : targets) {
            String d = tombDiag.get(p);
            if (d == null) continue;
            String prev = lastDiagLog.get(p);
            if (prev == null || !prev.equals(d)) {
                lastDiagLog.put(p, d);
                mlog("名单 " + p + " → " + d);
            }
        }
    }

    static volatile long lastStatusAt = 0;

    /** 把运行状态推给模块设置界面，每 8 秒最多一次。 */
    static String diagStr() {
        StringBuilder b = new StringBuilder();
        for (String p : tombPkgs) {
            String v = tombDiag.get(p);
            if (v == null) continue;
            if (b.length() > 0) b.append('|');
            b.append(p).append(':').append(v);
        }
        return b.toString();
    }

    /** 每个包实际生效的冻结策略，形如 pkg=策略,pkg=策略 */
    static String strategyStr() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, long[]> e : frozen.entrySet()) {
            long[] f = e.getValue();
            if (b.length() > 0) b.append(',');
            b.append(e.getKey()).append('=').append(FreezeCore.strategyName((int) f[3]));
        }
        return b.toString();
    }

    static void pushStatus(Context ctx) {
        long now = System.currentTimeMillis();
        if (now - lastStatusAt < 8000L) return;
        lastStatusAt = now;
        final Context c = ctx;
        StringBuilder f = new StringBuilder();
        for (String p : frozen.keySet()) {
            if (f.length() > 0) f.append(',');
            f.append(p);
        }
        final String payload = "frozen=" + f
                + ";adj=" + targetAdj
                + ";hooks=" + (cachedOpt != null && mFreezeProcess != null ? "ok" : "partial")
                + ";opt=" + (cachedOpt != null ? "1" : "0")
                + ";frz=" + (mFreezeProcess != null ? "1" : "0")
                + ";dbg=" + tombDbg
                + ";tomb=" + (cfgTombActive ? "1" : "0")
                + ";tp=" + diagStr()
                + ";cap=" + FreezeEngine.capText
                + ";kr=" + FreezeEngine.kernel
                + ";v2=" + (FreezeEngine.v2RootFreezer ? "1" : "0")
                + ";sysfz=" + (FreezeEngine.sysFreezerOn ? "1" : "0")
                + ";kfz=" + (FreezeEngine.freezerSupported ? "1" : "0")
                + ";binder=" + (FreezeEngine.binderApi ? "1" : "0")
                + ";strategy=" + strategyStr()
                + ";stat=豁免 " + statExempt + " 次|ADJ 拉回 " + statOverride
                + " 次|拦截强杀 " + statBlocked + " 次|墓碑冻结 " + statFrozen + " 次";
        final String lg = logsText();
        new Thread(new Runnable() {
            public void run() {
                try {
                    c.getContentResolver().call(Uri.parse("content://" + MOD_AUTH), "mlog", lg, null);
                    c.getContentResolver().call(Uri.parse("content://" + MOD_AUTH), "status", payload, null);
                } catch (Throwable t) { }
            }
        }, "MemSentinelStatus").start();
    }

    static void sendEvent(String evt) {
        try {
            Context c = appCtx;
            if (c == null) return;
            c.getContentResolver().call(Uri.parse("content://" + AUTH), "evt", evt, null);
        } catch (Throwable t) { }
    }

    /**
     * 识别前台切换与进程消失。
     *
     * importance 越小越重要：100 前台、200 可见、300 服务、400+ 缓存。
     * 只在状态翻转时上报，避免刷屏和频繁跨进程调用。
     */
    static void trackApps(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            List<ActivityManager.RunningAppProcessInfo> list = am.getRunningAppProcesses();
            if (list == null) return;

            Map<String, Integer> cur = new HashMap<String, Integer>();
            for (ActivityManager.RunningAppProcessInfo p : list) {
                if (p == null || p.processName == null) continue;
                String base = basePkg(p.processName);
                if (base.indexOf('.') < 0) continue;
                if (base.startsWith("android") || base.startsWith("com.android.")) continue;
                if (base.startsWith("com.vivo.") || base.startsWith("com.bbk.")) continue;
                Integer old = cur.get(base);
                if (old == null || p.importance < old) {
                    cur.put(base, p.importance);
                    pids.put(base, p.pid);
                }
            }

            // 前台 / 退后台
            for (Map.Entry<String, Integer> e : cur.entrySet()) {
                String pkg = e.getKey();
                int now = e.getValue();
                Integer before = lastImp.get(pkg);
                if (before == null) {
                    if (now <= 100) sendEvent("fg|" + pkg);
                    continue;
                }
                long ts = System.currentTimeMillis();
                if (before > 100 && now <= 100) {
                    sendEvent("fg|" + pkg);
                    bgAt.remove(pkg);
                    cachedAt.remove(pkg);
                } else if (before <= 100 && now > 100) {
                    sendEvent("bg|" + pkg);
                    bgAt.put(pkg, ts);
                }
                // 进入纯缓存态才开始计墓碑倒计时
                if (now >= 400 && before < 400) cachedAt.put(pkg, ts);
                else if (now < 400) cachedAt.remove(pkg);
            }

            // 进程消失：只认上一轮还在「服务或缓存」的包，前台的一般不会凭空消失
            for (Map.Entry<String, Integer> e : lastImp.entrySet()) {
                String pkg = e.getKey();
                if (cur.containsKey(pkg)) continue;
                if (e.getValue() >= 300) sendEvent("died|" + pkg);
            }

            lastImp.clear();
            lastImp.putAll(cur);
        } catch (Throwable t) { }
    }

    /** 事件回传主程序日志，失败静默（主程序没装/进程未起都不影响）。 */
    static void report(final String msg) {
        // 必须异步：调用点可能在 AMS 锁内，同步 IPC 会阻塞 system_server
        new Thread(new Runnable() {
            public void run() {
                try {
                    Context c = appCtx;
                    if (c == null) return;
                    ContentResolver cr = c.getContentResolver();
                    cr.call(Uri.parse("content://" + AUTH), "event", msg, null);
                } catch (Throwable t) { }
            }
        }, "MemSentinelReport").start();
    }

    // ==================== 轮询兜底 ====================
    static volatile long lastPingAt = 0;

    /**
     * 心跳：模块真正跑起来才会对外报到。
     * 主程序靠它的时间戳判断「钩子是否活着」，比只看 APK 装没装准确得多
     * —— 整机重启后 LKM 掉了、Zygisk 没注入，心跳自然断，主程序就能如实显示。
     */
    static void ping() {
        long now = System.currentTimeMillis();
        if (now - lastPingAt < 25000L) return;
        lastPingAt = now;
        try {
            Context c = appCtx;
            if (c == null) return;
            c.getContentResolver().call(Uri.parse("content://" + AUTH), "ping",
                    now + ":" + statExempt + ":" + statOverride + ":" + statBlocked, null);
        } catch (Throwable t) { }
    }

    static void startKeeper(final Context ctx) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                // 首次立即同步配置与白名单，之后每 4 秒一轮
                try { refreshIfStale(); } catch (Throwable t) { }
                ping();
                while (true) {
                    try {
                        Thread.sleep(4000);
                        tick(ctx);
                    } catch (Throwable e) { }
                }
            }
        });
        t.setName("MemSentinelKeeper");
        t.setDaemon(true);
        t.start();
    }

    /** 钩子失效时的兜底：定期把白名单进程 adj 拉回。 */
    static void tick(Context ctx) {
        try {
            ping();
            refreshIfStale();
            trackApps(ctx);
            tombLoop(ctx);
            pushStatus(ctx);
            if (!cfgActive) return;
            Set<String> w = white;
            Map<String, Integer> pol = policy;
            if (w.isEmpty() && pol.isEmpty()) return;

            Method setOomAdj;
            try {
                setOomAdj = Class.forName("android.os.Process").getMethod("setOomAdj", int.class, int.class);
            } catch (Throwable e) {
                return;
            }

            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            List<ActivityManager.RunningAppProcessInfo> list = am.getRunningAppProcesses();
            if (list == null) return;

            for (ActivityManager.RunningAppProcessInfo p : list) {
                if (p == null || p.processName == null) continue;
                String base = basePkg(p.processName);
                Integer pp = pol.get(base);
                boolean live = w.contains(base) || (pp != null && pp.intValue() == 2);
                if (!live) continue;
                if (p.importance <= 100) continue;  // 前台/可见不动
                if (p.pid == android.os.Process.myPid()) continue;
                try {
                    setOomAdj.invoke(null, p.pid, targetAdj);
                } catch (Throwable e) { }
            }
        } catch (Throwable e) { }
    }
}