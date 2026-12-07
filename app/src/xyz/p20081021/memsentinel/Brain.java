package xyz.p20081021.memsentinel;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 使用习惯学习与策略分配。
 *
 * 只做三件事：
 *   1. 收事件（前台切换 / 退回后台 / 进程消失）
 *   2. 打分（本地统计，不联网）
 *   3. 给出策略：2=常驻保活  1=系统管理  0=放任不管
 *
 * 关键设计：每次「进程消失」只记时间戳，不立刻判分。
 * 等这个包下一次回到前台时，用「被杀 → 恢复」的时间差来判断你到底在不在乎它：
 *   30 秒内重新打开 → 你当时正在用它，属于被打断，权重最高
 *   隔了很久才打开  → 只是偶尔想用，不代表需要保活
 *
 * 所有数据存在本机 SharedPreferences，不上传、不联网。
 */
public class Brain {

    public static final int POLICY_FREE = 0;     // 放任
    public static final int POLICY_TOMB = 1;     // 系统管理（不主动保活）
    public static final int POLICY_LIVE = 2;     // 常驻保活

    /** 30 秒内恢复算「被打断」，这是最强的正向信号。 */
    static final long FAST_MS = 30000L;

    /** 策略阈值 */
    static final int liveTh = 55;
    static final int tombTh = 28;

    static final String SP = "brain";
    static final Object LOCK = new Object();

    static class Rec {
        String pkg;
        int kills;        // 进程消失次数
        int fast;         // 被杀后 30 秒内恢复
        int slow;         // 被杀后隔很久才恢复
        long fgMs;        // 累计前台时长
        int fgCnt;        // 进入前台次数
        int reject;       // 用户拒绝推荐次数
        int verdict = -1; // 用户手动指定策略，-1 表示未指定
        long bgAt;        // 上次退到后台的时间
        long dieAt;       // 上次进程消失的时间
        long decayAt;     // 上次衰减时间，用于让旧数据自然退场

        long avgSession() {
            return fgCnt <= 0 ? 0 : fgMs / fgCnt;
        }
    }

    static final Map<String, Rec> R = new HashMap<String, Rec>();
    /** 最近事件流水，供调试面板实时查看。只在内存里，进程结束即清空。 */
    static final java.util.List<String> EVENTS =
            new java.util.concurrent.CopyOnWriteArrayList<String>();
    static final int EVENTS_MAX = 60;
    static volatile long lastEventAt = 0;
    static boolean loaded = false;

    // ==================== 存取 ====================
    static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static void load(Context c) {
        synchronized (LOCK) {
            if (loaded) return;
            loaded = true;
            try {
                SharedPreferences p = sp(c);
                Map<String, ?> all = p.getAll();
                for (Map.Entry<String, ?> e : all.entrySet()) {
                    Rec r = parse(e.getKey(), String.valueOf(e.getValue()));
                    if (r != null) R.put(r.pkg, r);
                }
                decayAll(c, System.currentTimeMillis());
            } catch (Throwable t) { }
        }
    }

    static Rec parse(String pkg, String v) {
        try {
            String[] a = v.split(",", -1);
            if (a.length < 10) return null;
            Rec r = new Rec();
            r.pkg = pkg;
            r.kills = Integer.parseInt(a[0]);
            r.fast = Integer.parseInt(a[1]);
            r.slow = Integer.parseInt(a[2]);
            r.fgMs = Long.parseLong(a[3]);
            r.fgCnt = Integer.parseInt(a[4]);
            r.reject = Integer.parseInt(a[5]);
            r.verdict = Integer.parseInt(a[6]);
            r.bgAt = Long.parseLong(a[7]);
            r.dieAt = Long.parseLong(a[8]);
            try { r.decayAt = Long.parseLong(a[9]); } catch (Throwable t) { r.decayAt = 0; }
            return r;
        } catch (Throwable t) {
            return null;
        }
    }

    static void saveOne(Context c, Rec r) {
        try {
            String v = r.kills + "," + r.fast + "," + r.slow + "," + r.fgMs + ","
                    + r.fgCnt + "," + r.reject + "," + r.verdict + ","
                    + r.bgAt + "," + r.dieAt + "," + r.decayAt;
            sp(c).edit().putString(r.pkg, v).apply();
        } catch (Throwable t) { }
    }

    /** 半衰期 7 天：长期不用的应用分数自然退场，避免分数只会涨不会跌。 */
    static final long HALF_LIFE_MS = 7L * 24 * 3600 * 1000;
    static final long DECAY_STEP_MS = 6L * 3600 * 1000;   // 至少隔 6 小时才衰减一次

    static void decayAll(Context c, long now) {
        for (Rec r : R.values()) {
            if (applyDecay(r, now)) saveOne(c, r);
        }
    }

    /** 返回是否真的改了数值。 */
    static boolean applyDecay(Rec r, long now) {
        if (r.decayAt <= 0) {
            // 老版本没有衰减机制，累计值普遍偏高，升级时统一折半收敛
            r.fast = r.fast / 2;
            r.slow = r.slow / 2;
            r.kills = r.kills / 2;
            r.fgCnt = r.fgCnt / 2;
            r.fgMs = r.fgMs / 2;
            r.decayAt = now;
            return true;
        }
        long d = now - r.decayAt;
        if (d < DECAY_STEP_MS) return false;
        double f = Math.pow(0.5, (double) d / HALF_LIFE_MS);
        r.fast = (int) Math.round(r.fast * f);
        r.slow = (int) Math.round(r.slow * f);
        r.kills = (int) Math.round(r.kills * f);
        r.fgCnt = (int) Math.round(r.fgCnt * f);
        r.fgMs = Math.round(r.fgMs * f);
        r.decayAt = now;
        return true;
    }

    static Rec get(String pkg) {
        Rec r = R.get(pkg);
        if (r == null) {
            r = new Rec();
            r.pkg = pkg;
            R.put(pkg, r);
        }
        return r;
    }

    // ==================== 事件入口 ====================
    /**
     * @param evt "fg|pkg" / "bg|pkg" / "died|pkg"
     */
    public static void onEvent(Context c, String evt) {
        if (evt == null) return;
        try {
            int i = evt.indexOf('|');
            if (i <= 0) return;
            String type = evt.substring(0, i);
            String pkg = evt.substring(i + 1).trim();
            if (pkg.length() == 0 || pkg.indexOf(':') >= 0) return;
            if (isSystem(pkg)) return;

            load(c);
            long now = System.currentTimeMillis();
            lastEventAt = now;
            String label = "fg".equals(type) ? "进前台" : "bg".equals(type) ? "退后台" : "消失";
            EVENTS.add(new java.text.SimpleDateFormat("HH:mm:ss").format(new java.util.Date(now))
                    + "  " + label + "  " + pkg);
            while (EVENTS.size() > EVENTS_MAX) EVENTS.remove(0);
            synchronized (LOCK) {
                Rec r = get(pkg);
                if (applyDecay(r, now)) saveOne(c, r);
                if ("fg".equals(type)) {
                    if (r.bgAt > 0) r.fgMs += Math.max(0, now - r.bgAt);
                    r.bgAt = 0;
                    // 上一次被杀之后多久才回来，决定这次算不算「被打断」
                    if (r.dieAt > 0) {
                        long gap = now - r.dieAt;
                        if (gap >= 0 && gap <= FAST_MS) r.fast++;
                        else r.slow++;
                        r.dieAt = 0;
                    }
                    r.fgCnt++;
                    saveOne(c, r);
                } else if ("bg".equals(type)) {
                    r.bgAt = now;
                    saveOne(c, r);
                } else if ("died".equals(type)) {
                    r.kills++;
                    r.dieAt = now;
                    if (r.bgAt > 0) r.fgMs += Math.max(0, now - r.bgAt);
                    r.bgAt = 0;
                    saveOne(c, r);
                }
            }
        } catch (Throwable t) { }
    }

    static boolean isSystem(String pkg) {
        if (pkg == null) return true;
        if (pkg.startsWith("com.android.")) return true;
        if (pkg.startsWith("com.vivo.")) return true;
        if (pkg.startsWith("com.bbk.")) return true;
        if (pkg.equals("android")) return true;
        if (pkg.startsWith("com.google.")) return true;
        if (pkg.equals("xyz.p20081021.memsentinel")) return true;
        return false;
    }

    // ==================== 打分与策略 ====================
    /**
     * 打分构成（全部本地）：
     *   被杀后 30 秒内恢复 × 30 —— 最强信号，说明你当时正在用它
     *   打开次数（封顶 20）× 4 —— 使用频率
     *   累计前台分钟数（封顶 25）—— 实际使用深度
     *   隔很久才恢复 × 3 —— 弱正向，偶尔会用
     *   被拒绝推荐 × -8 —— 明确表态不要
     */
    public static int score(Rec r) {
        int fgMin = (int) (r.fgMs / 60000L);
        int s = r.fast * 30
                + Math.min(r.fgCnt, 20) * 4
                + Math.min(fgMin, 25)
                + r.slow * 3
                - r.reject * 8;
        // 封顶 100：阈值 28/55 才有区分意义，否则高频应用会把所有档位打穿
        return Math.max(0, Math.min(100, s));
    }

    /**
     * 策略判定：
     *   用户手动指定优先
     *   高分 + 单次停留短 + 频繁被打断 → 常驻（典型的「一直在盯着」）
     *   中高分 → 系统管理（常回来，但不需要一直跑，交给系统调度）
     *   其余 → 放任
     */
    /**
     * 工具型应用：每次只开十几秒、但一天开很多次（扫码、付款码、查快递、天气）。
     *
     * 这类应用的「短停留 + 高频」和「真被打断」在数值上几乎一样，
     * 只能靠停留深度区分：真正的使用不会每次都不到 20 秒。
     * 工具型永不判常驻，最高只到系统管理。
     */
    static final long TOOL_AVG_MS = 20000L;
    static final int TOOL_MIN_CNT = 6;

    public static boolean isTool(Rec r) {
        if (r.fgCnt < TOOL_MIN_CNT) return false;
        long avg = r.avgSession();
        return avg > 0 && avg < TOOL_AVG_MS;
    }

    public static int policyOf(Rec r) {
        if (r.verdict >= 0) return r.verdict;
        int s = score(r);
        int cat = Priori.category(r.pkg);
        // 行为数据够了就以实际行为为准，先验让位
        boolean learned = r.fgCnt >= Priori.LEARN_CNT;

        // 工具类：内置先验和实际行为都指向「不需要保活」
        if (!learned && cat == Priori.TOOL) return s >= tombTh ? POLICY_TOMB : POLICY_FREE;
        if (isTool(r)) return s >= tombTh ? POLICY_TOMB : POLICY_FREE;

        int need = liveTh;
        boolean needFast = true;
        if (!learned) {
            if (cat == Priori.OFFICE) {
                need = 38;        // 办公：不停切出切回，保活收益最高
                needFast = false;
            } else if (cat == Priori.SOCIAL) {
                need = 40;        // 通讯类保活收益高
                needFast = false;
            } else if (cat == Priori.NAVI) {
                need = 40;        // 导航后台要一直定位
                needFast = false;
            } else if (cat == Priori.MEDIA) {
                need = 60;        // 音视频多为短时看一眼，但打游戏/看片时又该留
            } else if (cat == Priori.ENT) {
                need = 70;        // 电商生活类频繁打开也只是查一下
            }
        }

        if (s >= need && (!needFast || r.fast >= 2)) return POLICY_LIVE;
        if (s >= tombTh) return POLICY_TOMB;
        return POLICY_FREE;
    }

    /** 分数拆解，调试用。 */
    public static String explain(Rec r) {
        int fgMin = (int) (r.fgMs / 60000L);
        int p1 = r.fast * 30;
        int p2 = Math.min(r.fgCnt, 20) * 4;
        int p3 = Math.min(fgMin, 25);
        int p4 = r.slow * 3;
        int n1 = r.reject * 8;
        StringBuilder sb = new StringBuilder();
        int raw = p1 + p2 + p3 + p4 - n1;
        sb.append("总分 ").append(score(r));
        if (raw > 100) sb.append("（原始 ").append(raw).append("，已封顶 100）");
        sb.append('\n');
        sb.append("  快速恢复 ").append(r.fast).append(" 次 ×30 = +").append(p1).append('\n');
        sb.append("  打开次数 ").append(r.fgCnt).append(" 次 ×4 = +").append(p2)
          .append(r.fgCnt > 20 ? "（封顶）" : "").append('\n');
        sb.append("  前台累计 ").append(fgMin).append(" 分钟 = +").append(p3)
          .append(fgMin > 25 ? "（封顶）" : "").append('\n');
        sb.append("  慢恢复 ").append(r.slow).append(" 次 ×3 = +").append(p4).append('\n');
        sb.append("  被拒绝 ").append(r.reject).append(" 次 ×8 = -").append(n1).append('\n');
        sb.append('\n');
        sb.append("进程消失 ").append(r.kills).append(" 次\n");
        long avg = r.avgSession();
        sb.append("平均单次停留 ").append(avg / 1000).append(" 秒\n");
        sb.append("\n数据按 7 天半衰期衰减：长期不用的应用分数会自己降下来\n");
        int cat = Priori.category(r.pkg);
        boolean learned = r.fgCnt >= Priori.LEARN_CNT;
        sb.append("\n内置分类：").append(Priori.name(cat))
          .append(learned ? "（行为数据已足够，先验不再生效）" : "（先验仍在生效）");
        if (isTool(r)) {
            sb.append("\n判定为工具型：平均单次只停留 ").append(r.avgSession() / 1000)
              .append(" 秒、共打开 ").append(r.fgCnt).append(" 次")
              .append("\n  这类应用用完就走，保活没有收益，永不判常驻");
        }
        sb.append("\n策略：").append(policyName(policyOf(r)));
        if (r.verdict >= 0) sb.append("（手动指定）");
        else if (policyOf(r) == POLICY_LIVE)
            sb.append("\n  条件：分数≥").append(liveTh).append("、快速恢复≥2、单次停留<90秒");
        else if (policyOf(r) == POLICY_TOMB)
            sb.append("\n  条件：分数≥").append(tombTh).append("，但不满足常驻的额外条件，交系统调度");
        else
            sb.append("\n  条件：分数<").append(tombTh).append("，暂不干预");
        return sb.toString();
    }

    public static String policyName(int p) {
        if (p == POLICY_LIVE) return "常驻保活";
        if (p == POLICY_TOMB) return "系统管理";
        return "放任";
    }

    /** 给模块用的策略表：只输出非放任的包。 */
    public static String policyTable(Context c) {
        load(c);
        StringBuilder sb = new StringBuilder();
        synchronized (LOCK) {
            for (Rec r : R.values()) {
                int p = policyOf(r);
                if (p == POLICY_FREE) continue;
                sb.append(r.pkg).append(':').append(p).append(',');
            }
        }
        return sb.toString();
    }

    /** 常驻集合，用于同步给主程序的节流白名单。 */
    public static List<String> liveSet(Context c) {
        load(c);
        List<String> out = new ArrayList<String>();
        synchronized (LOCK) {
            for (Rec r : R.values()) {
                if (policyOf(r) == POLICY_LIVE) out.add(r.pkg);
            }
        }
        return out;
    }

    public static void setVerdict(Context c, String pkg, int v) {
        load(c);
        synchronized (LOCK) {
            Rec r = get(pkg);
            r.verdict = v;
            saveOne(c, r);
        }
    }

    public static void rejectPkg(Context c, String pkg) {
        load(c);
        synchronized (LOCK) {
            Rec r = get(pkg);
            r.reject++;
            saveOne(c, r);
        }
    }

    public static void reset(Context c) {
        synchronized (LOCK) {
            R.clear();
            try { sp(c).edit().clear().apply(); } catch (Throwable t) { }
        }
    }

    /** 按分数降序，供界面列表使用。 */
    public static List<Rec> ranked(Context c) {
        load(c);
        List<Rec> out = new ArrayList<Rec>();
        synchronized (LOCK) {
            out.addAll(R.values());
        }
        Collections.sort(out, new Comparator<Rec>() {
            public int compare(Rec a, Rec b) {
                return score(b) - score(a);
            }
        });
        return out;
    }
}