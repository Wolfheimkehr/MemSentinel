package xyz.p20081021.memsentinel.lspatch;

/**
 * 冻结决策的纯逻辑层。
 *
 * 这个类不引用任何 android.* / Xposed 类型，可以在桌面 JVM 里直接跑单测。
 * 把「策略怎么选、路径怎么解析、冻没冻住怎么判」这些容易出错、又必须可验证的
 * 判断集中在这里，Android 适配层（FreezeEngine）只负责执行。
 *
 * ===== 为什么要有策略选择 =====
 * 不同 ROM 的冻结能力差别极大，必须按「内核事实」逐级降级：
 *   1. 系统入口（AMS 记账，系统自己会在回到前台时解冻，最安全）
 *   2. cgroup v2 直写（内核接口，绕开厂商 task_profiles 缺失/改写）
 *   3. cgroup v1 freezer（老设备）
 *   4. SIGSTOP（最后手段，需用户显式同意，因为它不冻结 binder）
 *
 * ===== 一条硬性安全线 =====
 * 直写 cgroup.freeze 之前必须校验路径形如 /uid_10086/pid_1234。
 * 进程若落在 cgroup 根（路径为 "/"），写下去会冻结整机 —— 这一点在
 * isAppCgroupPath() 里被强制拦住，任何调用点都不允许绕过。
 */
public final class FreezeCore {

    private FreezeCore() {
    }

    // ---------- 冻结策略 ----------
    public static final int STRATEGY_NONE = 0;
    /** 走系统入口：AMS 会记账，系统自己在生命周期事件里解冻 */
    public static final int STRATEGY_SYSTEM = 1;
    /** cgroup v2：直写 cgroup.freeze，与 libprocessgroup 最终落点相同 */
    public static final int STRATEGY_CGROUP_V2 = 2;
    /** cgroup v1：写 freezer.state = FROZEN */
    public static final int STRATEGY_CGROUP_V1 = 3;
    /** SIGSTOP：只停线程，不冻结 binder，仅用户显式开启时使用 */
    public static final int STRATEGY_SIGSTOP = 4;

    // ---------- 平台能力 ----------
    public static final int CAP_UNKNOWN = -1;
    /** 内核提供了 v2 freezer（cgroup.freeze 可用） */
    public static final int CAP_V2 = 2;
    /** 只有 v1 freezer */
    public static final int CAP_V1 = 1;
    /** 内核没开放任何 freezer，只剩 SIGSTOP */
    public static final int CAP_SIGSTOP_ONLY = 0;

    /** 冻结值读不到（文件不存在/无权限） */
    public static final int FREEZE_UNKNOWN = -1;

    /** 同一个包反复被厂商解冻时，最多重冻几次 */
    public static final int MAX_REFREEZE = 3;
    /** 两次重冻之间的最小间隔 */
    public static final long REFREEZE_MIN_GAP_MS = 10000L;

    /**
     * 解析 /proc/pid/cgroup，取 cgroup v2 的路径。
     * 典型输入："0::/uid_10123/pid_4567"，返回 "/uid_10123/pid_4567"。
     * 多行（v1 与 v2 共存）时以 "0::" 那一行为准。
     *
     * @return v2 路径；没有 v2 行时返回 null
     */
    public static String cgroupV2Path(String cgroupContent) {
        if (cgroupContent == null) return null;
        for (String seg : splitLines(cgroupContent)) {
            int i = seg.lastIndexOf("::/");
            if (i >= 0 && i + 2 < seg.length()) {
                String p = seg.substring(i + 2);
                return p.length() == 0 ? "/" : p;
            }
            // 兼容只有一行且没有 "0::" 前缀的畸形输出
            if (seg.startsWith("/uid_")) return seg;
        }
        return null;
    }

    /**
     * 解析 cgroup v1 freezer 的路径。
     * 典型输入："5:freezer:/apps/uid_10123/pid_4567"，返回 "/apps/uid_10123/pid_4567"。
     *
     * @return v1 freezer 路径；没有则返回 null
     */
    public static String cgroupV1FreezerPath(String cgroupContent) {
        if (cgroupContent == null) return null;
        for (String seg : splitLines(cgroupContent)) {
            int a = seg.indexOf(':');
            if (a <= 0) continue;
            int b = seg.indexOf(':', a + 1);
            if (b < 0) continue;
            String ctrl = seg.substring(a + 1, b);
            if (!ctrl.contains("freezer")) continue;
            String p = seg.substring(b + 1);
            return p.length() == 0 ? "/" : p;
        }
        return null;
    }

    /** 换行与空格都当作分隔符：有的实现把多行拼成一行 */
    static Iterable<String> splitLines(String s) {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        java.util.StringTokenizer t = new java.util.StringTokenizer(s, " \t\r\n");
        while (t.hasMoreTokens()) {
            String x = t.nextToken();
            if (x.length() > 0) out.add(x);
        }
        return out;
    }

    /**
     * 只允许冻结「单个应用进程」的 cgroup。
     * 必须形如 /uid_10086/pid_1234，允许在其下再嵌套，但绝不允许是根或 uid 层。
     * 写错路径会冻结整机，这是本模块最危险的一个动作，所以单独做成纯函数反复测。
     */
    public static boolean isAppCgroupPath(String path) {
        if (path == null) return false;
        if (path.indexOf("..") >= 0) return false;
        java.util.regex.Matcher m = APP_CGROUP.matcher(path);
        return m.matches();
    }

    private static final java.util.regex.Pattern APP_CGROUP =
            java.util.regex.Pattern.compile("^/uid_\\d+/pid_\\d+(/[^/]*)*$");

    /** 把 cgroup.freeze 的内容转成 1/0/-1 */
    public static int parseFreezeValue(String v) {
        if (v == null) return FREEZE_UNKNOWN;
        String s = v.trim();
        if (s.length() == 0) return FREEZE_UNKNOWN;
        char c = s.charAt(0);
        if (c == '1') return 1;
        if (c == '0') return 0;
        return FREEZE_UNKNOWN;
    }

    /**
     * 内核事实判定：只要 cgroup 冻结值为 1 就是冻住；
     * 读不到值时才看进程状态（SIGSTOP 会把状态置为 T/t）。
     */
    public static boolean frozenFact(int freezeValue, char procState) {
        if (freezeValue == 1) return true;
        if (freezeValue == 0) return false;
        return procState == 'T' || procState == 't';
    }

    /**
     * 策略选择。顺序就是安全顺序：能交给系统的绝不自己动手。
     *
     * @param systemOk    系统冻结器可用（useFreezer 或 isFreezerSupported）
     * @param v2Ok       目标进程的 cgroup.freeze 文件确实存在
     * @param v1Ok       目标进程有 v1 freezer 路径
     * @param allowSigstop 用户是否显式同意 SIGSTOP 兜底
     */
    public static int pickStrategy(boolean systemOk, boolean v2Ok, boolean v1Ok,
                                   boolean allowSigstop) {
        int[] plan = cascade(systemOk, v2Ok, v1Ok, allowSigstop);
        return plan.length == 0 ? STRATEGY_NONE : plan[0];
    }

    /**
     * 完整的尝试顺序。引擎按这个顺序逐级降级，前一级没真正冻住才走下一级。
     * 顺序本身就是安全设计：系统入口排第一，因为它保留系统记账；
     * SIGSTOP 永远排最后，因为它不冻结 binder。
     */
    public static int[] cascade(boolean systemOk, boolean v2Ok, boolean v1Ok,
                               boolean allowSigstop) {
        int[] tmp = new int[4];
        int n = 0;
        if (systemOk) tmp[n++] = STRATEGY_SYSTEM;
        if (v2Ok) tmp[n++] = STRATEGY_CGROUP_V2;
        if (v1Ok) tmp[n++] = STRATEGY_CGROUP_V1;
        if (allowSigstop) tmp[n++] = STRATEGY_SIGSTOP;
        int[] out = new int[n];
        System.arraycopy(tmp, 0, out, 0, n);
        return out;
    }

    /** 平台能力分级：v2 优先，其次 v1，最后只剩信号 */
    public static int capability(boolean v2RootHasFreezer, boolean v1Mounted) {
        if (v2RootHasFreezer) return CAP_V2;
        if (v1Mounted) return CAP_V1;
        return CAP_SIGSTOP_ONLY;
    }

    /**
     * cgroup v2 freezer 是否可用。
     *
     * 不能只看 /sys/fs/cgroup/cgroup.controllers 里有没有 "freezer" —— Android 上
     * freezer 经常不列在那个控制器清单里，而是以 cgroup.freeze 文件的形式暴露
     * 在 /sys/fs/cgroup/cgroup.freeze 或 uid_X/pid_Y/cgroup.freeze。
     * 另外 native 的 isFreezerSupported() 能读到 FreezerState，本身就是内核支持的铁证。
     *
     * 任何一个信号为真就算可用；四个都假才是真的不支持。
     */
    public static boolean hasV2Freezer(boolean controllersHasFreezer,
                                       boolean rootFreezeFileExists,
                                       boolean appFreezeFileExists,
                                       boolean nativeSupported) {
        return rootFreezeFileExists || appFreezeFileExists || nativeSupported
                || controllersHasFreezer;
    }

    /**
     * 被厂商解冻后要不要再冻回去。
     * 次数用完或间隔太短就放弃，避免「冻→解→冻」无限拉扯。
     */
    public static boolean shouldRefreeze(int refreezeCount, long lastFreezeAt, long now) {
        if (refreezeCount >= MAX_REFREEZE) return false;
        if (lastFreezeAt > 0 && now - lastFreezeAt < REFREEZE_MIN_GAP_MS) return false;
        return true;
    }

    /** 该不该再次尝试整个冻结（失败后的退避） */
    public static boolean shouldRetryAfterFail(long failAt, long now) {
        if (failAt <= 0) return true;
        return now - failAt >= 60000L;
    }

    public static String strategyName(int s) {
        if (s == STRATEGY_SYSTEM) return "系统接口";
        if (s == STRATEGY_CGROUP_V2) return "cgroup v2";
        if (s == STRATEGY_CGROUP_V1) return "cgroup v1";
        if (s == STRATEGY_SIGSTOP) return "SIGSTOP";
        return "无";
    }

    public static String capabilityName(int c) {
        if (c == CAP_V2) return "cgroup v2 冻结器";
        if (c == CAP_V1) return "cgroup v1 冻结器";
        if (c == CAP_SIGSTOP_ONLY) return "无冻结器（仅信号）";
        return "未知";
    }

    /**
     * 从 /proc/pid/stat 里取状态位（第 3 个字段），顺带防御进程名里带空格/括号的情况。
     * 正确做法是从最后一个 ')' 之后开始数，这也是 procCpu() 采用的写法。
     */
    public static char procState(String statLine) {
        if (statLine == null) return '?';
        int k = statLine.lastIndexOf(')');
        if (k < 0 || k + 2 >= statLine.length()) return '?';
        return statLine.charAt(k + 2);
    }
}
