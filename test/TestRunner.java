import xyz.p20081021.memsentinel.TombLogic;
import xyz.p20081021.memsentinel.RootTomb;
import xyz.p20081021.memsentinel.lspatch.FreezeCore;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 逻辑单测。
 *
 * 与旧版本的区别：旧版把被测逻辑在测试里重抄一遍，测的是抄本不是产品代码。
 * 现在直接引用真正的 FreezeCore / TombLogic / RootTomb，
 * 这三个类刻意不依赖 android.*，就是为了让它们能在桌面 JVM 里被验证。
 *
 * 运行：
 *   javac -d out test/TestRunner.java \
 *         app/src/xyz/p20081021/memsentinel/TombLogic.java \
 *         app/src/xyz/p20081021/memsentinel/RootTomb.java \
 *         app_lsp/src/xyz/p20081021/memsentinel/lspatch/FreezeCore.java
 *   java -cp out TestRunner
 */
public class TestRunner {
    static int pass = 0, fail = 0;

    static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("PASS  " + name + (detail.isEmpty() ? "" : "   [" + detail + "]"));
        } else {
            fail++;
            System.out.println("FAIL  " + name + "   [" + detail + "]");
        }
    }

    /** 假 shell：把预设输出按调用顺序吐回去 */
    static class FakeShell implements RootTomb.Shell {
        List<String> outs = new ArrayList<String>();
        int i = 0;
        List<String> cmds = new ArrayList<String>();

        FakeShell(String... o) {
            outs.addAll(Arrays.asList(o));
        }

        public String run(String cmd, int timeoutMs) {
            cmds.add(cmd);
            if (i >= outs.size()) return "";
            return outs.get(i++);
        }
    }

    public static void main(String[] a) {
        testCgroupParse();
        testAppCgroupGuard();
        testFreezeFact();
        testStrategy();
        testRefreezePolicy();
        testProcState();
        testTombLogic();
        testRootTombScan();
        testEmergencyThaw();
        testProbe();
        System.out.println("\n结果：" + pass + " 通过 / " + fail + " 失败");
        if (fail > 0) System.exit(1);
    }

    // ---------- cgroup 路径解析 ----------
    static void testCgroupParse() {
        String p1 = FreezeCore.cgroupV2Path("0::/uid_10123/pid_1234");
        check("cgroup v2 路径", "/uid_10123/pid_1234".equals(p1), String.valueOf(p1));

        String p2 = FreezeCore.cgroupV2Path("2:memory:/uid_1/x\n1:cpu:/uid_1/x\n0::/uid_1/pid_9");
        check("多行取 unified 行", "/uid_1/pid_9".equals(p2), String.valueOf(p2));

        String p3 = FreezeCore.cgroupV2Path("2:memory:/uid_1/x 1:cpu:/uid_1/x 0::/uid_1/pid_9");
        check("空格拼接的畸形输入也能取到", "/uid_1/pid_9".equals(p3), String.valueOf(p3));

        String p4 = FreezeCore.cgroupV2Path("5:freezer:/apps/uid_10123/pid_1234");
        check("只有 v1 时 v2 路径为 null", p4 == null, String.valueOf(p4));

        String v1 = FreezeCore.cgroupV1FreezerPath("5:freezer:/apps/uid_10123/pid_1234");
        check("cgroup v1 freezer 路径", "/apps/uid_10123/pid_1234".equals(v1), String.valueOf(v1));

        String root = FreezeCore.cgroupV2Path("0::/");
        check("根 cgroup 解析为 /", "/".equals(root), String.valueOf(root));

        check("空输入不崩", FreezeCore.cgroupV2Path("") == null, "");
        check("null 不崩", FreezeCore.cgroupV2Path(null) == null, "");
    }

    // ---------- 直写 cgroup 的安全闸 ----------
    static void testAppCgroupGuard() {
        check("合法应用 cgroup", FreezeCore.isAppCgroupPath("/uid_10123/pid_1234"), "");
        check("允许嵌套子目录", FreezeCore.isAppCgroupPath("/uid_10123/pid_1234/child"), "");
        check("拒绝根 cgroup（会冻结整机）", !FreezeCore.isAppCgroupPath("/"), "");
        check("拒绝 uid 层（会冻结同 uid 全部应用）",
                !FreezeCore.isAppCgroupPath("/uid_10123"), "");
        check("拒绝空路径", !FreezeCore.isAppCgroupPath(""), "");
        check("拒绝 null", !FreezeCore.isAppCgroupPath(null), "");
        check("拒绝相对路径", !FreezeCore.isAppCgroupPath("uid_1/pid_2"), "");
    }

    // ---------- 冻结事实 ----------
    static void testFreezeFact() {
        check("cgroup.freeze=1 → 冻住", FreezeCore.frozenFact(1, 'S'), "");
        check("cgroup.freeze=0 → 没冻", !FreezeCore.frozenFact(0, 'D'), "");
        check("读不到值但状态 T → 冻住", FreezeCore.frozenFact(FreezeCore.FREEZE_UNKNOWN, 'T'), "");
        check("读不到值且状态 S → 不算冻住",
                !FreezeCore.frozenFact(FreezeCore.FREEZE_UNKNOWN, 'S'), "");
        check("解析 1", FreezeCore.parseFreezeValue("1") == 1, "");
        check("解析 0", FreezeCore.parseFreezeValue("0") == 0, "");
        check("解析空值", FreezeCore.parseFreezeValue("") == FreezeCore.FREEZE_UNKNOWN, "");
        check("解析 null", FreezeCore.parseFreezeValue(null) == FreezeCore.FREEZE_UNKNOWN, "");
    }

    // ---------- 策略级联 ----------
    static void testStrategy() {
        int[] all = FreezeCore.cascade(true, true, true, true);
        check("四层全开时顺序为 系统→v2→v1→信号",
                Arrays.equals(all, new int[]{FreezeCore.STRATEGY_SYSTEM,
                        FreezeCore.STRATEGY_CGROUP_V2, FreezeCore.STRATEGY_CGROUP_V1,
                        FreezeCore.STRATEGY_SIGSTOP}), Arrays.toString(all));

        int[] vivo = FreezeCore.cascade(false, true, false, false);
        check("系统冻结器关闭但有 v2 → 直接走 v2",
                Arrays.equals(vivo, new int[]{FreezeCore.STRATEGY_CGROUP_V2}),
                Arrays.toString(vivo));

        int[] none = FreezeCore.cascade(false, false, false, false);
        check("什么都没有时无策略", none.length == 0, Arrays.toString(none));

        int[] sig = FreezeCore.cascade(false, false, false, true);
        check("只有用户同意时才用信号",
                Arrays.equals(sig, new int[]{FreezeCore.STRATEGY_SIGSTOP}), Arrays.toString(sig));

        check("首选策略 = 级联第一项",
                FreezeCore.pickStrategy(true, true, false, false) == FreezeCore.STRATEGY_SYSTEM, "");
        check("能力分级 v2", FreezeCore.capability(true, false) == FreezeCore.CAP_V2, "");
        check("能力分级 v1", FreezeCore.capability(false, true) == FreezeCore.CAP_V1, "");
        check("能力分级 无", FreezeCore.capability(false, false) == FreezeCore.CAP_SIGSTOP_ONLY, "");
    }

    // ---------- 重冻退避 ----------
    static void testRefreezePolicy() {
        check("首次可以重冻", FreezeCore.shouldRefreeze(0, 1000, 20000), "");
        check("间隔太短不重冻", !FreezeCore.shouldRefreeze(1, 20000, 25000), "");
        check("次数用完不重冻", !FreezeCore.shouldRefreeze(3, 1000, 99999), "");
        check("失败后 60 秒内不重试", !FreezeCore.shouldRetryAfterFail(1000, 30000), "");
        check("失败 60 秒后可重试", FreezeCore.shouldRetryAfterFail(1000, 61000), "");
        check("从未失败可直接尝试", FreezeCore.shouldRetryAfterFail(0, 0), "");
    }

    // ---------- 进程状态位 ----------
    static void testProcState() {
        check("普通进程名", FreezeCore.procState("1234 (com.foo) S 1 2 3") == 'S', "");
        check("进程名带空格", FreezeCore.procState("1 (a b c) R 1") == 'R', "");
        check("进程名带括号", FreezeCore.procState("1 (a(b)c) D 1") == 'D', "");
        check("畸形输入返回 ?", FreezeCore.procState("garbage") == '?', "");
        check("null 返回 ?", FreezeCore.procState(null) == '?', "");
    }

    // ---------- 主程序状态判定 ----------
    static void testTombLogic() {
        check("fz=1 → 冻结中",
                TombLogic.classify("1", "S", 5) == TombLogic.ST_FROZEN, "");
        check("SIGSTOP → 已暂停",
                TombLogic.classify("", "T", -1) == TombLogic.ST_STOPPED, "");
        check("R 状态 → 在跑",
                TombLogic.classify("0", "R", 0) == TombLogic.ST_RUNNING, "");
        check("S + CPU 0% → 闲置",
                TombLogic.classify("0", "S", 0.0) == TombLogic.ST_IDLE, "");
        check("S + CPU 3% → 在跑",
                TombLogic.classify("0", "S", 3.0) == TombLogic.ST_RUNNING, "");
        check("无数据 → 未知（不是冻结中）",
                TombLogic.classify("", "S", -1) == TombLogic.ST_UNKNOWN, "");
        check("fz 带空白也能识别",
                TombLogic.classify(" 1 ", "S", 9) == TombLogic.ST_FROZEN, "");

        String unknownText = TombLogic.text(TombLogic.ST_UNKNOWN, "12", "900", -1, 0, 0);
        check("未知状态文案不写「冻结中」", !unknownText.contains("冻结中"), unknownText);
        String frozenText = TombLogic.text(TombLogic.ST_FROZEN, "12", "900", -1, 65, 2);
        check("冻结文案含稳定时长与撤销次数",
                frozenText.contains("稳定 65s") && frozenText.contains("撤销 2 次"), frozenText);

        check("CPU 100%", Math.abs(TombLogic.cpuPct(2000, 1000, 1000) - 100.0) < 0.01, "");
        check("CPU 1%", Math.abs(TombLogic.cpuPct(1010, 1000, 1000) - 1.0) < 0.01, "");
        check("时间差 0 → -1", TombLogic.cpuPct(10, 0, 0) == -1, "");
        check("累计值回绕 → -1", TombLogic.cpuPct(5, 100, 1000) == -1, "");
        check("tick 换算毫秒", TombLogic.cpuMs(100, 100) == 1000, "");
        check("hz 非法 → -1", TombLogic.cpuMs(100, 0) == -1, "");
    }

    // ---------- root 扫描解析 ----------
    static void testRootTombScan() {
        FakeShell sh = new FakeShell(
                "R|com.a|1234|S|900|/uid_1/pid_1234|1|500|100\n"
                        + "R|com.b|0|-|-|-|-|100\n");
        List<String> pkgs = new ArrayList<String>();
        pkgs.add("com.a");
        pkgs.add("com.b");
        Map<String, String[]> raw = RootTomb.scan(sh, pkgs);
        String[] ra = raw.get("com.a");
        check("扫描到进程行", ra != null && "1234".equals(ra[0]), ra == null ? "null" : ra[0]);
        check("解析出 cgroup.freeze=1", ra != null && "1".equals(ra[4]),
                ra == null ? "null" : ra[4]);
        check("解析出 cgroup 路径", ra != null && "/uid_1/pid_1234".equals(ra[3]),
                ra == null ? "null" : ra[3]);
        check("无进程时 pid 为 0", raw.get("com.b") != null && "0".equals(raw.get("com.b")[0]), "");

        // 空清单不应下发命令
        FakeShell empty = new FakeShell("R|com.a|1|S|0|c|0|0|100");
        RootTomb.scan(empty, new ArrayList<String>());
        check("清单为空不发命令", empty.cmds.isEmpty(), String.valueOf(empty.cmds.size()));
        // null shell 不崩
        check("shell 为 null 时返回空表", RootTomb.scan(null, pkgs).isEmpty(), "");
    }

    // ---------- 紧急解冻 ----------
    static void testEmergencyThaw() {
        FakeShell sh = new FakeShell("THAWED=3\n", "OK\n");
        List<String> pkgs = new ArrayList<String>();
        pkgs.add("com.a");
        String r = RootTomb.emergencyThaw(sh, pkgs);
        check("紧急解冻统计数量", r.contains("3"), r);
        check("解冻命令只写 0", !sh.cmds.get(0).contains("echo 1 >"), sh.cmds.get(0));
        check("补发 SIGCONT", sh.cmds.get(1).contains("kill -CONT"), sh.cmds.get(1));

        FakeShell bad = new FakeShell("device busy\n");
        check("解析不到数量时也不崩", RootTomb.emergencyThaw(bad, pkgs).length() > 0,
                RootTomb.emergencyThaw(bad, pkgs));
    }

    // ---------- 能力探测 ----------
    static void testProbe() {
        FakeShell sh = new FakeShell(
                "K=5.15.42-android\nC=cpuset cpu io memory pids freezer\nS=cpuset cpu io memory\n"
                        + "V1=\nN=/sys/fs/cgroup/uid_100/pid_1\nF=/sys/fs/cgroup/uid_100/pid_1/cgroup.freeze\n");
        String s = RootTomb.probe(sh);
        check("探测出 v2 冻结可用", s.contains("cgroup v2 冻结可用"), s);
        check("探测出内核版本", s.contains("5.15.42"), s);

        FakeShell nofreeze = new FakeShell(
                "K=6.1.0\nC=cpuset cpu io memory\nS=cpuset cpu io memory\nV1=\nN=\nF=\n");
        String s2 = RootTomb.probe(nofreeze);
        check("无 freezer 时给出明确结论", s2.contains("未开放冻结器"), s2);

        check("root 不可用时的结论", RootTomb.probe(null).equals("未探测"), "");
        check("pick 解析", "abc".equals(RootTomb.pick("X=abc\nY=1", "X=")), "");
    }
}
