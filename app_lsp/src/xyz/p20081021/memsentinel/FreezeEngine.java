package xyz.p20081021.memsentinel.lspatch;

import android.content.Context;
import android.os.Process;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XposedBridge;

/**
 * 冻结执行引擎（Android 适配层）。
 *
 * 职责只有三件事：探测平台能力、按策略冻结、可靠解冻。
 * 决策逻辑全部在 {@link FreezeCore}，本类不重复做判断。
 *
 * ===== 与旧实现的区别（也是本次修复的重点）=====
 * 1. 旧实现把所有希望压在 Process.setProcessFrozen 上，失败时异常被吞掉，
 *    界面只能看到「调用了但 cgroup.freeze 仍为 0」，无法定位。
 *    现在每一步都有明确返回值与错误原因，并写进运行日志。
 * 2. 旧实现在系统冻结器关闭（vivo 常见）时，系统入口空转、setProcessFrozen
 *    又依赖厂商 task_profiles.json 的 Frozen 配置，两条路都可能走不通。
 *    现在补上「直写 cgroup.freeze」这一层 —— 它和 libprocessgroup 最终
 *    落点是同一个内核文件，但绕开了厂商配置缺失的问题。
 * 3. 旧实现冻结前不冻结 binder，其它进程同步调用被冻进程时会一直阻塞，
 *    最坏情况拖死 system_server。现在直写/信号路径一律先冻结 binder，
 *    冻结失败立刻回滚，绝不留下「binder 冻住、进程没冻」的半吊子状态。
 * 4. 旧实现把「应用回到前台」直接当成系统已解冻，只删账不动手。直写路径下
 *    系统根本不知道这件事，结果是应用被冻着却再也没人解冻。现在回到前台
 *    一律先真正解冻，再删账。
 */
final class FreezeEngine {

    private FreezeEngine() {
    }

    // ---------- 平台能力（init 时探测一次）----------
    static volatile boolean inited = false;
    static String kernel = "";
    /** cgroup v2 冻结可用：controllers 列出 freezer，或 cgroup.freeze 文件存在 */
    static boolean v2RootFreezer = false;
    /** 是否挂了 cgroup v1 freezer */
    static boolean v1Mounted = false;
    /** 系统自己的冻结器是否可用（useFreezer / isFreezerSupported） */
    static boolean sysFreezerOn = false;
    static boolean freezerSupported = false;
    /** 能否冻结 binder（Android 16 的 Freezer 门面） */
    static boolean binderApi = false;
    static int cap = FreezeCore.CAP_UNKNOWN;
    static String capText = "未探测";
    static volatile String lastError = "";
    static volatile boolean warnedNoBinder = false;
    /** 本次冻结成功的主进程 pid，供调用方记账 */
    static volatile int lastFrozenPid = -1;

    static volatile Object freezerObj;
    static volatile Method mFreezeBinder;
    static volatile Method mUnfreezeSystem;
    static volatile Method mFreezeSystem;      // forceFreezeAppAsyncLSP / freezeAppSyncLSP
    static volatile Method mFreezeSystemAsync;  // freezeAppAsyncLSP（带防抖）
    static volatile Object procLock;
    /** pid -> 实际生效的冻结策略，解冻时按它选接口 */
    static final Map<Integer, Integer> pidStrategy = new ConcurrentHashMap<Integer, Integer>();

    // ---------- 初始化 ----------
    static synchronized void init(Object ams, Object opt, Context ctx) {
        if (inited) return;
        inited = true;
        try {
            kernel = trim(readOneLine("/proc/version"), 72);
            String ctrl = readOneLine("/sys/fs/cgroup/cgroup.controllers");
            v2RootFreezer = ctrl != null && ctrl.contains("freezer");
            v1Mounted = new File("/dev/freezer").exists()
                    || new File("/sys/fs/cgroup/freezer").exists();
            // Android 上 freezer 通常不以控制器名出现在 cgroup.controllers 里，
            // 而是以 cgroup.freeze 文件的形式挂在 cgroup 层级上。
            // 应用目录里能找到这个文件才是「能不能冻」的唯一可靠依据；
            // 探测不到也不能一票否决——冻结时每一级都会用内核事实验证。
            boolean freezeFile = new File("/sys/fs/cgroup/cgroup.freeze").exists();
            if (!freezeFile) {
                try {
                    File root = new File("/sys/fs/cgroup");
                    File[] uidDirs = root.listFiles();
                    if (uidDirs != null) {
                        for (File u : uidDirs) {
                            if (!u.getName().startsWith("uid_")) continue;
                            File[] pidDirs = u.listFiles();
                            if (pidDirs == null) continue;
                            boolean found = false;
                            for (File p : pidDirs) {
                                if (new File(p, "cgroup.freeze").exists()) { found = true; break; }
                            }
                            if (found) { freezeFile = true; break; }
                        }
                    }
                } catch (Throwable t) { }
            }
            if (freezeFile) v2RootFreezer = true;

            // 1) 系统冻结器开关
            try {
                if (opt != null) {
                    Method m = opt.getClass().getMethod("useFreezer");
                    sysFreezerOn = Boolean.TRUE.equals(m.invoke(opt));
                }
            } catch (Throwable t) { }
            // 2) 内核冻结能力（各版本入口不同，逐个试）
            freezerSupported = probeFreezerSupported(ams, opt);
            // 3) binder 冻结接口
            try {
                Method g = ams.getClass().getDeclaredMethod("getFreezer");
                g.setAccessible(true);
                freezerObj = g.invoke(ams);
                if (freezerObj != null) {
                    Method fb = freezerObj.getClass().getMethod("freezeBinder",
                            int.class, boolean.class, int.class);
                    fb.setAccessible(true);
                    mFreezeBinder = fb;
                    binderApi = true;
                }
            } catch (Throwable t) { }

            // 能力分级要把「系统 API 探测到的内核冻结能力」算进去：
            // system_server 的 SELinux 上下文可能遍历不了 /sys/fs/cgroup/uid_*，
            // 但系统自己的 isFreezerSupported() 说支持，且实际冻结是按 pid 直连路径
            // 实时探测的，所以不能只因遍历失败就显示「无冻结器」。
            cap = FreezeCore.capability(v2RootFreezer || freezerSupported, v1Mounted);
            capText = FreezeCore.capabilityName(cap)
                    + (sysFreezerOn ? "｜AMS开关开" : "｜AMS开关关")
                    + (binderApi ? "｜binder 可冻" : "｜binder 不可冻");

            collectFreezeMethods(opt);
            Field pl = Entry.findField(ams.getClass(), "mProcLock");
            procLock = pl == null ? null : Entry.readField(pl, ams);

            log("平台探测 内核=" + kernel
                    + " cgroupV2=" + v2RootFreezer + " v1=" + v1Mounted
                    + " 系统冻结器=" + sysFreezerOn + "/" + freezerSupported
                    + " binder=" + binderApi
                    + " 方法 force=" + (mFreezeSystem != null)
                    + " async=" + (mFreezeSystemAsync != null)
                    + " unfreeze=" + (mUnfreezeSystem != null));
        } catch (Throwable t) {
            log("平台探测异常 " + t);
        }
    }

    /** 各 Android 版本的「内核是否支持冻结」入口不一样，逐个试到为止 */
    static boolean probeFreezerSupported(Object ams, Object opt) {
        // Android 12~15：CachedAppOptimizer.isFreezerSupported() 是公开静态方法
        try {
            if (opt != null) {
                Method m = opt.getClass().getMethod("isFreezerSupported");
                Object v = m.invoke(null);
                if (Boolean.TRUE.equals(v)) return true;
            }
        } catch (Throwable t) { }
        // AMS 的公开接口
        try {
            Method m = ams.getClass().getMethod("isAppFreezerSupported");
            Object v = m.invoke(ams);
            if (Boolean.TRUE.equals(v)) return true;
        } catch (Throwable t) { }
        // Android 16：Freezer 门面
        try {
            Method g = ams.getClass().getDeclaredMethod("getFreezer");
            g.setAccessible(true);
            Object f = g.invoke(ams);
            if (f != null) {
                Method m = f.getClass().getMethod("isFreezerSupported");
                m.setAccessible(true);
                return Boolean.TRUE.equals(m.invoke(f));
            }
        } catch (Throwable t) { }
        return false;
    }

    static void collectFreezeMethods(Object opt) {
        if (opt == null) return;
        try {
            for (Method m : opt.getClass().getDeclaredMethods()) {
                String n = m.getName();
                Class<?>[] ps = m.getParameterTypes();
                boolean recFirst = ps.length >= 1 && ps[0].getName().endsWith("ProcessRecord");
                if (!recFirst) continue;
                if (("forceFreezeAppAsyncLSP".equals(n) || "freezeAppSyncLSP".equals(n))
                        && ps.length == 1) {
                    // forceFreezeAppAsyncLSP 是 Android 16 新增，立即冻结、无防抖
                    if (mFreezeSystem == null || "forceFreezeAppAsyncLSP".equals(n)) {
                        m.setAccessible(true);
                        mFreezeSystem = m;
                    }
                } else if ("freezeAppAsyncLSP".equals(n) && ps.length == 1) {
                    m.setAccessible(true);
                    mFreezeSystemAsync = m;
                } else if ("unfreezeAppLSP".equals(n) && ps.length <= 3) {
                    m.setAccessible(true);
                    mUnfreezeSystem = m;
                }
            }
        } catch (Throwable t) { }
    }

    // ---------- 文件与进程读取 ----------
    static String readOneLine(String path) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader(path), 128);
            String l = r.readLine();
            return l == null ? null : l.trim();
        } catch (Throwable t) {
            return null;
        } finally {
            if (r != null) try { r.close(); } catch (Throwable t) { }
        }
    }

    static String readSmall(String path) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader(path), 256);
            StringBuilder b = new StringBuilder();
            String l;
            while ((l = r.readLine()) != null) {
                b.append(l).append('\n');
                if (b.length() > 512) break;
            }
            return b.toString().trim();
        } catch (Throwable t) {
            return null;
        } finally {
            if (r != null) try { r.close(); } catch (Throwable t) { }
        }
    }

    static String trim(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) : s;
    }

    static boolean alive(int pid) {
        if (pid <= 0) return false;
        return new File("/proc/" + pid).exists();
    }

    /** /proc/pid/stat 的状态位，进程名里可以有空格和括号，所以从最后一个 ) 之后取 */
    static char stateOf(int pid) {
        String l = readOneLine("/proc/" + pid + "/stat");
        return FreezeCore.procState(l);
    }

    static String cgroupOf(int pid) {
        return readSmall("/proc/" + pid + "/cgroup");
    }

    /** 目标进程的 cgroup v2 目录（已做合法性校验），不合格返回 null */
    static String v2DirFor(int pid) {
        String p = FreezeCore.cgroupV2Path(cgroupOf(pid));
        return FreezeCore.isAppCgroupPath(p) ? p : null;
    }

    static String v2FreezeFile(int pid) {
        String d = v2DirFor(pid);
        if (d == null) return null;
        String f = "/sys/fs/cgroup" + d + "/cgroup.freeze";
        return new File(f).exists() ? f : null;
    }

    static String v1StateFile(int pid) {
        String p = FreezeCore.cgroupV1FreezerPath(cgroupOf(pid));
        if (p == null) return null;
        String[] roots = {"/dev/freezer", "/sys/fs/cgroup/freezer"};
        for (String root : roots) {
            String f = root + p + "/freezer.state";
            if (new File(f).exists()) return f;
        }
        return null;
    }

    /** 内核事实：1=冻住，0=没冻，-1=读不到 */
    static int freezeValue(int pid) {
        String v2 = v2FreezeFile(pid);
        if (v2 != null) return FreezeCore.parseFreezeValue(readOneLine(v2));
        String v1 = v1StateFile(pid);
        if (v1 != null) {
            String s = readOneLine(v1);
            if (s != null) return s.contains("FROZEN") ? 1 : 0;
        }
        return FreezeCore.FREEZE_UNKNOWN;
    }

    /**
     * 模块侧「是否仍冻结」三态判定：1=确认冻结 / 0=确认未冻结 / -1=未知。
     *
     * system_server 跑在独立的 cgroup namespace 里，读不到应用目录的
     * /sys/fs/cgroup/uid_X/pid_Y/cgroup.freeze；而 cgroup 冻结的进程状态是 S，
     * 不是 SIGSTOP 的 T。所以「读不到 + 非 T」只能算未知，绝不能当成「没冻住」，
     * 否则会把成功的系统入口冻结误判成「系统空转」，还会触发无谓的重冻。
     * 未知时交给调用方用 CPU tick 复核（主循环已有假冻结检测）。
     */
    static int frozenTri(int pid) {
        if (!alive(pid)) return 0;
        int fv = freezeValue(pid);
        if (fv == 1) return 1;
        if (fv == 0) return 0;
        char st = stateOf(pid);
        if (st == 'T' || st == 't') return 1;
        return -1;
    }

    static boolean isFrozen(int pid) {
        return frozenTri(pid) == 1;
    }

    static boolean writeText(String path, String value) {
        FileOutputStream os = null;
        try {
            os = new FileOutputStream(path);
            os.write(value.getBytes());
            os.flush();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (os != null) try { os.close(); } catch (Throwable t) { }
        }
    }

    // ---------- binder ----------
    /** @return 0=成功，负数=失败（-1 接口不可用，-2 调用异常，-11 有未完成事务） */
    static int freezeBinder(int pid, boolean freeze) {
        Method m = mFreezeBinder;
        if (m == null) return -1;
        try {
            Object r = m.invoke(freezerObj, pid, freeze, 1000);
            return r instanceof Integer ? ((Integer) r).intValue() : 0;
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            lastError = "binder 冻结失败 " + c;
            return -2;
        }
    }

    /** 解除 binder 冻结：失败也只记日志，不影响后续解冻动作 */
    static void releaseBinder(int pid) {
        if (pid <= 0) return;
        try {
            int r = freezeBinder(pid, false);
            if (r != 0) log("binder 解冻返回 " + r + " pid=" + pid);
        } catch (Throwable t) { }
    }

    // ---------- 系统入口 ----------
    /** 按 AOSP 的顺序持锁：mAm -> mProcLock */
    static void withAmsLocks(Runnable r) {
        Object ams = Entry.amsRef;
        if (ams == null) {
            r.run();
            return;
        }
        synchronized (ams) {
            Object lock = procLock;
            if (lock != null) {
                synchronized (lock) {
                    r.run();
                }
            } else {
                r.run();
            }
        }
    }

    /** 走系统入口冻结。返回是否成功调用，不代表真的冻住 */
    static boolean freezeViaSystem(final String pkg, final int pid) {
        final Object rec = Entry.findRecFor(pkg, pid);
        if (rec == null) {
            lastError = "取不到 ProcessRecord";
            return false;
        }
        final boolean[] ok = {false};
        try {
            withAmsLocks(new Runnable() {
                public void run() {
                    try {
                        Method m = mFreezeSystem != null ? mFreezeSystem : mFreezeSystemAsync;
                        if (m == null) {
                            lastError = "系统冻结方法不存在";
                            return;
                        }
                        m.invoke(Entry.cachedOpt, rec);
                        ok[0] = true;
                    } catch (Throwable t) {
                        Throwable c = t.getCause() != null ? t.getCause() : t;
                        lastError = "系统冻结接口 " + c;
                    }
                }
            });
        } catch (Throwable t) {
            lastError = "系统冻结加锁失败 " + t;
        }
        return ok[0];
    }

    /** 系统入口解冻：同时把 AMS 的 isFrozen 账目改回来 */
    static void unfreezeViaSystem(final String pkg, final int pid) {
        final Object rec = Entry.findRecFor(pkg, pid);
        if (rec == null || mUnfreezeSystem == null || Entry.cachedOpt == null) return;
        try {
            withAmsLocks(new Runnable() {
                public void run() {
                    try {
                        Class<?>[] ps = mUnfreezeSystem.getParameterTypes();
                        if (ps.length == 1) {
                            mUnfreezeSystem.invoke(Entry.cachedOpt, rec);
                        } else if (ps.length == 2) {
                            mUnfreezeSystem.invoke(Entry.cachedOpt, rec, 0);
                        } else {
                            mUnfreezeSystem.invoke(Entry.cachedOpt, rec, 0, true);
                        }
                    } catch (Throwable t) {
                        log("系统解冻接口 " + (t.getCause() != null ? t.getCause() : t));
                    }
                }
            });
        } catch (Throwable t) { }
    }

    // ---------- 冻结前置条件 ----------
    /**
     * 解冻钩子没挂上时绝不冻结 —— 这是唯一的安全阀：
     * 冻住之后没人负责在用户点开时解冻，应用会卡死到重启。
     */
    static boolean thawHookReadyGuard() {
        return Entry.thawHookReady;
    }

    // ---------- 冻结 ----------
    /**
     * 冻结一个包（含其全部子进程）。
     *
     * @param hintPid    主进程 pid，AMS 进程列表扫不到时用它兜底
     * @param allowSigstop 是否允许退化到 SIGSTOP（用户显式开启才为 true）
     * @return 至少一个进程被内核确认冻住
     */
    static boolean freezePackage(String pkg, int hintPid, boolean allowSigstop) {
        lastError = "";
        lastFrozenPid = -1;
        List<Integer> pids = Entry.allPidsOf(pkg);
        if (pids.isEmpty() && hintPid > 0 && alive(hintPid)) {
            pids = new ArrayList<Integer>();
            pids.add(Integer.valueOf(hintPid));
        }
        if (pids.isEmpty()) {
            lastError = "进程不存在";
            return false;
        }
        int uid = -1;
        try {
            Context c = Entry.appCtx;
            if (c != null) uid = c.getPackageManager().getPackageUid(pkg, 0);
        } catch (Throwable t) { }

        boolean any = false;
        StringBuilder sb = new StringBuilder();
        for (Integer p : pids) {
            int pid = p.intValue();
            if (!alive(pid)) {
                sb.append(" pid=").append(pid).append("已退出");
                continue;
            }
            int[] plan = planFor(pid, allowSigstop);
            if (plan.length == 0) {
                lastError = "内核未开放冻结接口";
                sb.append(" pid=").append(pid).append("无可用策略");
                continue;
            }
            int used = freezePid(pid, uid, plan, sb);
            if (used != FreezeCore.STRATEGY_NONE) {
                if (lastFrozenPid < 0) lastFrozenPid = pid;
                any = true;
                pidStrategy.put(Integer.valueOf(pid), Integer.valueOf(used));
            }
        }
        log("冻结 " + pkg + " 进程数=" + pids.size() + " |" + sb
                + (any ? "" : " 失败原因：" + lastError));
        return any;
    }

    static int[] planFor(int pid, boolean allowSigstop) {
        boolean sysOk = sysFreezerOn || freezerSupported;
        boolean v2 = v2FreezeFile(pid) != null;
        boolean v1 = v1StateFile(pid) != null;
        return FreezeCore.cascade(sysOk, v2, v1, allowSigstop);
    }

    /** 单个进程按策略级联尝试，返回生效的策略 */
    static int freezePid(int pid, int uid, int[] plan, StringBuilder sb) {
        boolean binderFrozen = false;
        sb.append(" pid=").append(pid);
        for (int s : plan) {
            boolean applied = false;
            if (s == FreezeCore.STRATEGY_SYSTEM) {
                applied = freezeViaSystem(pkgOf(pid), pid);
                if (applied) {
                    // 系统入口由 AMS 自己记账、回前台自己解冻，调用成功即生效。
                    // 不能再 waitFrozen() 用 cgroup.freeze 复核：module 在
                    // system_server 的独立 cgroup namespace 里读不到那个文件，
                    // 复核必然超时，把成功误判成「系统空转」。
                    sb.append("系统✓");
                    return s;
                }
                sb.append("系统✗");
                continue;
            }
            if (s == FreezeCore.STRATEGY_SIGSTOP && !binderFrozen && binderApi) {
                // SIGSTOP 不冻结 binder 时，同步调用会卡死调用方，能补就补
                int r = freezeBinder(pid, true);
                if (r == 0) binderFrozen = true;
            } else if (!binderFrozen && binderApi) {
                int r = freezeBinder(pid, true);
                if (r != 0) {
                    lastError = "binder 有未完成事务(" + r + ")，跳过冻结";
                    sb.append("binder✗");
                    return FreezeCore.STRATEGY_NONE;
                }
                binderFrozen = true;
            } else if (!binderFrozen && !warnedNoBinder) {
                // Android 12/13 没有独立的 binder 冻结接口，系统自己的冻结器
                // 也只冻 cgroup。行为与系统一致，但要把风险写进日志。
                warnedNoBinder = true;
                log("本机无 binder 冻结接口，直写冻结只停进程不冻 binder"
                        + "（与 Android 12/13 系统冻结器行为一致）；若出现调用方卡死请关闭墓碑");
            }
            applied = applyStrategy(pid, uid, s);
            if (applied && waitFrozen(pid, s, 400)) {
                sb.append(FreezeCore.strategyName(s)).append("✓");
                return s;
            }
            sb.append(FreezeCore.strategyName(s)).append(applied ? "未生效" : "✗");
        }
        if (binderFrozen) {
            freezeBinder(pid, false);   // 没冻住就别把 binder 留在冻住状态
        }
        return FreezeCore.STRATEGY_NONE;
    }

    static String pkgOf(int pid) {
        String n = readSmall("/proc/" + pid + "/cmdline");
        if (n == null) return "";
        int i = n.indexOf('\n');
        String s = i >= 0 ? n.substring(0, i) : n;
        int z = s.indexOf('\0');
        return z >= 0 ? s.substring(0, z) : s;
    }

    static boolean applyStrategy(int pid, int uid, int strategy) {
        switch (strategy) {
            case FreezeCore.STRATEGY_CGROUP_V2: {
                String f = v2FreezeFile(pid);
                if (f == null) {
                    lastError = "cgroup.freeze 不存在";
                    return false;
                }
                if (!writeText(f, "1")) {
                    lastError = "写 cgroup.freeze 失败（SELinux 或只读）";
                    return false;
                }
                return true;
            }
            case FreezeCore.STRATEGY_CGROUP_V1: {
                String f = v1StateFile(pid);
                if (f == null) {
                    lastError = "freezer.state 不存在";
                    return false;
                }
                if (!writeText(f, "FROZEN")) {
                    lastError = "写 freezer.state 失败";
                    return false;
                }
                return true;
            }
            case FreezeCore.STRATEGY_SIGSTOP:
                try {
                    Process.sendSignal(pid, 19);
                    return true;
                } catch (Throwable t) {
                    lastError = "SIGSTOP 失败 " + t;
                    return false;
                }
            default:
                return false;
        }
    }

    /** 冻结是异步生效的（系统入口有防抖、cgroup 写入也有延迟），轮询确认 */
    static boolean waitFrozen(int pid, int strategy, int timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            if (isFrozen(pid)) return true;
            if (System.currentTimeMillis() >= deadline) return false;
            try {
                Thread.sleep(60);
            } catch (InterruptedException e) {
                return isFrozen(pid);
            }
        }
    }

    // ---------- 解冻 ----------
    /** 解冻一个包，把能想到的接口都过一遍（重复解冻是幂等的） */
    static void thawPackage(String pkg, int strategy, int recordedPid) {
        List<Integer> pids = Entry.allPidsOf(pkg);
        if (pids.isEmpty() && recordedPid > 0) {
            pids = new ArrayList<Integer>();
            pids.add(Integer.valueOf(recordedPid));
        }
        for (Integer p : pids) {
            int pid = p.intValue();
            thawPid(pid, strategy);
        }
    }

    static void thawPid(int pid, int strategy) {
        if (pid <= 0) return;
        // 1) 系统记账的冻结必须走系统解冻，否则 AMS 里 isFrozen 一直是 true
        if (strategy == FreezeCore.STRATEGY_SYSTEM) {
            unfreezeViaSystem(pkgOf(pid), pid);
        }
        // 2) 内核接口逐个放开
        String f2 = v2FreezeFile(pid);
        if (f2 != null) writeText(f2, "0");
        String f1 = v1StateFile(pid);
        if (f1 != null) writeText(f1, "THAWED");
        if (stateOf(pid) == 'T' || stateOf(pid) == 't') {
            try {
                Process.sendSignal(pid, 18);
            } catch (Throwable t) { }
        }
        // 3) binder 一定要放开，否则进程活着也收不到调用
        releaseBinder(pid);
        pidStrategy.remove(Integer.valueOf(pid));
    }

    /** 无论账目记的是什么策略，都把所有可能的冻结点清一遍（安全兜底） */
    static void thawAllWays(String pkg, int recordedPid) {
        thawPackage(pkg, FreezeCore.STRATEGY_SYSTEM, recordedPid);
    }

    static void log(String s) {
        Entry.mlog(s);
        XposedBridge.log(Entry.TAG + ": " + s);
    }
}
