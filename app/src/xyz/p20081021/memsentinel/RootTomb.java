package xyz.p20081021.memsentinel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * root 侧的墓碑探测与兜底解冻。
 *
 * 为什么这部分要独立出来：
 *   1. 临时 root 环境里模块随时可能失效（重启即掉），主程序必须自己能判断
 *      「冻没冻住」，而不是只信模块的账。
 *   2. 模块一旦死掉，它冻上的进程没人认领。主程序用 root 直接写 cgroup
 *      才能把它们放出来 —— 这是临时 root 下唯一的自救手段。
 *
 * 所有命令都只做两类动作：读状态、写 0 解冻。没有任何写 1 的入口，
 * 避免主程序绕过模块的解冻钩子把应用冻死。
 */
public final class RootTomb {

    private RootTomb() {
    }

    /** shell 抽象，便于单测与替换（su / sh / 假实现） */
    public interface Shell {
        String run(String cmd, int timeoutMs);
    }

    /** 一次扫描的原始结果：pkg -> {pid, state, adj, cgroupPath, freezeRaw, cpuMs, hz} */
    public static Map<String, String[]> scan(Shell sh, List<String> pkgs) {
        Map<String, String[]> out = new HashMap<String, String[]>();
        if (sh == null || pkgs == null || pkgs.isEmpty()) return out;
        StringBuilder sb = new StringBuilder();
        for (String p : pkgs) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(p);
        }
        // cgp 取 cgroup v2 那一行（第 1 列为 "0"），不要用 head -n1，
        // 有的机型 v1 行排在前面，取错会读不到 cgroup.freeze
        String cmd = "HZ=$(getconf CLK_TCK); [ -z \"$HZ\" ] && HZ=100; "
                + "for p in " + sb.toString() + " ; do "
                + "pid=$(pidof $p 2>/dev/null); "
                + "if [ -z \"$pid\" ]; then echo \"R|$p|0|-|-|-|-|$HZ\"; continue; fi; "
                + "pid=${pid%% *}; "
                + "st=$(cut -d' ' -f3 /proc/$pid/stat); "
                + "adj=$(cat /proc/$pid/oom_score_adj 2>/dev/null); "
                + "cg=$(cat /proc/$pid/cgroup 2>/dev/null); "
                + "cgp=$(echo \"$cg\" | awk -F: '$1==\"0\"{print $3}'); "
                + "fz=$(cat /sys/fs/cgroup$cgp/cgroup.freeze 2>/dev/null); "
                + "tick=$(awk -F')' '{split($2,a,\" \"); print a[12]+a[13]+a[14]+a[15]}' /proc/$pid/stat); "
                + "echo \"R|$p|$pid|$st|$adj|$cgp|$fz|$tick|$HZ\"; done";
        String raw = sh.run(cmd, 10000);
        if (raw == null) return out;
        for (String line : raw.split("\n")) {
            String[] f = line.split("\\|", -1);
            if (f.length < 8 || !"R".equals(f[0])) continue;
            String pkg = f[1];
            if (out.containsKey(pkg)) continue;      // 多进程时取主进程（第一个）
            String[] row = new String[]{
                    f[2],                                   // pid
                    f.length > 3 ? f[3] : "-",             // state
                    f.length > 4 ? f[4] : "",              // adj
                    f.length > 5 ? f[5] : "",              // cgroup v2 路径
                    f.length > 6 ? f[6] : "",              // cgroup.freeze 原始值
                    f.length > 7 ? f[7] : "",              // cpu ticks
                    f.length > 8 ? f[8] : "100"            // CLK_TCK
            };
            out.put(pkg, row);
        }
        return out;
    }

    /** 系统自带冻结器开关（决定系统会不会自己解冻） */
    public static String systemFreezer(Shell sh) {
        String uf = sh == null ? null : sh.run(
                "device_config get activity_manager_native_boot use_freezer", 5000);
        if (uf == null) return "未知";
        String t = uf.trim();
        return "true".equals(t) ? "开" : ("false".equals(t) ? "关" : "未知");
    }

    /** 平台能力探测：内核有没有给应用 cgroup 开 freezer */
    public static String probe(Shell sh) {
        if (sh == null) return "未探测";
        String s = sh.run(
                "echo K=$(uname -r); "
                        + "echo C=$(cat /sys/fs/cgroup/cgroup.controllers 2>/dev/null); "
                        + "echo S=$(cat /sys/fs/cgroup/cgroup.subtree_control 2>/dev/null); "
                        + "echo V1=$(ls -d /dev/freezer 2>/dev/null); "
                        + "echo N=$(ls -d /sys/fs/cgroup/uid_*/pid_* 2>/dev/null | head -1); "
                        + "echo F=$(ls /sys/fs/cgroup/uid_*/pid_*/cgroup.freeze 2>/dev/null | head -1)",
                8000);
        if (s == null) return "探测失败（root 不可用）";
        StringBuilder b = new StringBuilder();
        String k = pick(s, "K=");
        String c = pick(s, "C=");
        String sub = pick(s, "S=");
        String v1 = pick(s, "V1=");
        String f = pick(s, "F=");
        if (k.length() > 0) b.append("内核 ").append(k).append("｜");
        boolean v2 = f.length() > 0;
        if (v2) {
            // 应用目录里确实有 cgroup.freeze，这就是能不能冻的唯一依据；
            // 根上的 subtree_control 不列出 freezer 并不代表应用侧不可用
            b.append("cgroup v2 冻结可用");
        } else if (c.contains("freezer")) {
            b.append("cgroup v2 有 freezer 控制器，但应用目录没有 cgroup.freeze");
        } else if (v1.length() > 0) {
            b.append("仅有 cgroup v1 冻结器");
        } else {
            b.append("内核未开放冻结器");
        }
        return b.toString();
    }

    public static String pick(String s, String key) {
        int i = s.indexOf(key);
        if (i < 0) return "";
        int e = s.indexOf('\n', i);
        String v = e >= 0 ? s.substring(i + key.length(), e) : s.substring(i + key.length());
        return v.trim();
    }

    /**
     * 紧急解冻：把所有应用 cgroup 的 cgroup.freeze 写 0，并给名单内进程补 SIGCONT。
     *
     * 只在「模块已经不在了 / 界面显示冻着但点不开」时使用。写 0 是安全方向，
     * 最坏结果只是缓存应用提前恢复运行，不会造成卡死或数据丢失。
     */
    public static String emergencyThaw(Shell sh, List<String> pkgs) {
        if (sh == null) return "root 不可用";
        StringBuilder cmd = new StringBuilder();
        cmd.append("n=0; for d in /sys/fs/cgroup/uid_*/pid_*; do ")
                .append("[ -f \"$d/cgroup.freeze\" ] || continue; ")
                .append("v=$(cat \"$d/cgroup.freeze\" 2>/dev/null); ")
                .append("[ \"$v\" = \"1\" ] || continue; ")
                .append("echo 0 > \"$d/cgroup.freeze\" 2>/dev/null && n=$((n+1)); done; ")
                .append("echo THAWED=$n");
        String out = sh.run(cmd.toString(), 10000);
        int n = -1;
        if (out != null) {
            String v = pick(out, "THAWED=");
            try { n = Integer.parseInt(v); } catch (Throwable t) { }
        }
        // 名单内进程再补一次 SIGCONT，处理模块用信号冻结的情况
        if (pkgs != null && !pkgs.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (String p : pkgs) sb.append(p).append(' ');
            sh.run("for p in " + sb.toString() + "; do for pid in $(pidof $p 2>/dev/null); do "
                    + "kill -CONT $pid 2>/dev/null; done; done; echo OK", 8000);
        }
        return n < 0 ? "已下发解冻命令（数量未知）" : ("已解冻 " + n + " 个应用进程组");
    }

    /** 主程序自己不要碰冻结，这里只用来确认名单里的包是否还有进程活着 */
    public static List<String> alive(Shell sh, List<String> pkgs) {
        List<String> out = new ArrayList<String>();
        if (sh == null || pkgs == null) return out;
        for (String p : pkgs) {
            String r = sh.run("pidof " + p + " 2>/dev/null", 4000);
            if (r != null && r.trim().length() > 0) out.add(p);
        }
        return out;
    }
}
