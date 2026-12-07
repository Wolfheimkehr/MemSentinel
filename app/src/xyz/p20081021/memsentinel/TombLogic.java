package xyz.p20081021.memsentinel;

/**
 * 墓碑状态判定的纯逻辑，不依赖 Android，可在桌面 JVM 里单测。
 *
 * 判定原则只有一条：只认内核事实。
 *   - cgroup.freeze = 1        → 冻结中
 *   - 进程状态 T/t（SIGSTOP）  → 已暂停
 *   - 都不满足，但 CPU 增量≈0   → 闲置（没冻，但也没在干活）
 *   - 都不满足，CPU 有增量      → 在跑
 *   - 读不到内核状态            → 未知（绝不显示成「冻结中」）
 *
 * 旧实现在读不到 cgroup.freeze 时，会用「cgroup 路径里含 /frozen」当兜底，
 * 这会把「目录名叫 frozen」误判成「进程被冻住」，界面显示冻结中、实际没冻 ——
 * 这类假阳性比不显示更危险，所以这里明确取消该兜底。
 */
public final class TombLogic {

    private TombLogic() {
    }

    public static final int ST_FROZEN = 1;
    public static final int ST_STOPPED = 2;
    public static final int ST_RUNNING = 3;
    public static final int ST_IDLE = 4;
    public static final int ST_UNKNOWN = 5;

    /**
     * @param freezeRaw   cgroup.freeze 的原始内容（"1"/"0"/空）
     * @param procState   /proc/pid/stat 的状态位
     * @param cpuPct      采样得到的 CPU 百分比，负数表示没有采样
     */
    public static int classify(String freezeRaw, String procState, double cpuPct) {
        if (freezeRaw != null && freezeRaw.trim().startsWith("1")) return ST_FROZEN;
        if (procState != null) {
            String s = procState.trim();
            if ("T".equals(s) || "t".equals(s)) return ST_STOPPED;
            if ("R".equals(s)) return ST_RUNNING;
        }
        if (cpuPct >= 0) return cpuPct < 0.1 ? ST_IDLE : ST_RUNNING;
        return ST_UNKNOWN;
    }

    /** 界面文案。idle 与 unknown 都用中性词，不暗示「冻住了」 */
    public static String text(int st, String pid, String adj, double cpuPct,
                              long holdSec, int revoked) {
        StringBuilder sb = new StringBuilder();
        if (st == ST_FROZEN) sb.append("冻结中");
        else if (st == ST_STOPPED) sb.append("已暂停");
        else if (st == ST_RUNNING) sb.append("在跑");
        else if (st == ST_IDLE) sb.append("闲置");
        else sb.append("状态未知");
        if (pid != null && pid.length() > 0) sb.append(" pid=").append(pid);
        if (adj != null && adj.length() > 0) sb.append(" adj=").append(adj);
        if (st == ST_FROZEN || st == ST_STOPPED) {
            if (holdSec >= 0) sb.append(holdSec >= 30 ? " · 稳定 " : " · 确认中 ").append(holdSec).append("s");
        }
        if (cpuPct >= 0 && (st == ST_RUNNING || st == ST_IDLE)) {
            sb.append(" · CPU ");
            if (cpuPct < 0.1) sb.append("0%");
            else sb.append(String.format(java.util.Locale.US, "%.1f%%", cpuPct));
        }
        if (revoked > 0) sb.append(" · 曾被撤销 ").append(revoked).append(" 次");
        return sb.toString();
    }

    /**
     * 采样 CPU 百分比。
     *
     * @param cpuMs   进程累计 CPU 毫秒（utime+stime+cutime+cstime）
     * @param prevMs  上次采样的累计值
     * @param dtMs    两次采样的时间差
     * @return 百分比；数据无效返回 -1
     */
    public static double cpuPct(long cpuMs, long prevMs, long dtMs) {
        if (cpuMs < 0 || prevMs < 0 || dtMs <= 0) return -1;
        if (cpuMs < prevMs) return -1;          // 进程重启过，累计值回绕
        return (cpuMs - prevMs) * 100.0 / dtMs;
    }

    /** 从 /proc/pid/stat 换算累计 CPU 毫秒；字段不够返回 -1 */
    public static long cpuMs(long ticks, long hz) {
        if (ticks < 0 || hz <= 0) return -1;
        return ticks * 1000L / hz;
    }
}
