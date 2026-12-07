package xyz.p20081021.memsentinel;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.TimeUnit;

/**
 * 自动内存守护 v1.5
 *
 * 策略链：节流 -> Trim 瘦身 -> 文件缓存回收(仅永久ROOT) -> 交给 zram 缓冲 -> 兜底逐出(默认关闭)
 *
 * 安全红线（本类内没有任何 zram / swap 写入）：
 * 1. 不 reset zram、不切算法、不改 disksize、不 swapoff/swapon
 * 2. 不写 /proc/sys/vm/* 的任何参数（含 swappiness）
 * 3. drop_caches 只在永久 ROOT 且用户显式开启时执行，带缓存量与冷却判断
 * 4. oom_score_adj 只对白名单应用、只降不升、并做上下限夹紧
 * 5. 所有 root 命令带超时，失败只记日志，不重试、不阻塞
 */
public class AutoService extends Service {

    // ---------- 总开关 ----------
    public static volatile boolean enabled = false;
    public static volatile boolean paused = false;

    // ---------- 策略链开关 ----------
    public static volatile boolean stageThrottle = true;
    public static volatile boolean stageTrim = true;
    public static volatile boolean stageDropCache = false;
    public static volatile boolean stageEvict = false;
    public static volatile boolean protectWhite = true;

    // ---------- 模块增强开关（供 LSPatch 模块读取） ----------
    /** 覆盖系统重算 adj：钩 OomAdjuster，白名单进程 adj 被系统改写时立即拉回 */
    public static volatile boolean overrideAdj = true;
    /** 拦截上层 killBackgroundProcesses / forceStopPackage（实验，默认关） */
    public static volatile boolean blockKill = false;
    /** 主动墓碑已停用：绕过 AMS 状态机会导致应用黑屏，仅保留字段兼容旧配置 */
    public static volatile boolean tombEnabled = false;
    /** 冻结豁免：阻止系统冻结常驻白名单应用（安全方向，默认开） */
    public static volatile boolean freezeExempt = true;

    // ---- 主动墓碑（试验，v1.8 模块）----
    public static volatile boolean tombActive = false;
    public static final Set<String> tombPkgs = new HashSet<String>();
    public static volatile int thawSeq = 0;
    public static volatile String thawPkgs = "";
    /** 冻结超时（分钟），到点自动解冻单个包 */
    public static volatile int tombTimeoutMin = 30;
    /** 目标 oom_score_adj，模块设置界面也能改 */
    public static volatile int adjTarget = 200;
    /** 进入纯缓存态多久后冻结，单位秒 */
    public static volatile int tombDelaySec = 30;
    /** 兼容冻结：用 SIGSTOP 停进程，绕过系统冻结接口 */
    public static volatile boolean tombSigStop = false;

    // ---------- 水位 ----------
    /** 主界面「一键优化」用：写时间戳，worker 看到变化就立刻跑一次策略 */
    public static volatile long forceAt = 0;

    public static volatile int lightMB = 900;
    public static volatile int heavyMB = 450;

    // ---------- 运行状态 ----------
    public static volatile boolean running = false;
    public static volatile boolean permanentRoot = false;
    public static volatile String tierText = "—";
    public static volatile int candCount = 0;
    public static volatile long lastAct = 0;
    public static volatile String warnText = "";
    public static volatile int cThrottle = 0, cTrim = 0, cCache = 0, cEvict = 0;

    public static final Set<String> white = new CopyOnWriteArraySet<String>();
    public static final List<String> logs = new CopyOnWriteArrayList<String>();

    static final String CHANNEL = "memsentinel";
    static final int NID = 2001;

    Thread worker;
    long lastEvict = 0, lastCache = 0, lastScan = 0, lastWarn = 0, lastRelax = 0, lastFlash = 0, lastForce = 0;
    final Map<String, Long> acted = new HashMap<String, Long>();
    final Set<String> suppressed = new HashSet<String>();

    static {
        white.add("xyz.p20081021.memsentinel");
    }

    public static void log(String s) {
        try {
            logs.add(new SimpleDateFormat("HH:mm:ss").format(new Date()) + "  " + s);
            while (logs.size() > 80) logs.remove(0);
        } catch (Exception e) { }
    }

    // ================= 生命周期 =================
    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        loadPrefs(this);
        startForeground(NID, notif("自动内存管理运行中"));
        scheduleRevive();
        PersistJobService.schedule(this);
        worker = new Thread(new Runnable() {
            public void run() {
                while (running) {
                    try {
                        long f = forceAt;
                        if (f != 0 && f != lastForce) { lastForce = f; step(); }
                        if (enabled && !paused) step();
                    } catch (Throwable t) {
                        log("策略异常已跳过：" + t.getClass().getSimpleName());
                    }
                    try { Thread.sleep(5000); } catch (Exception e) { }
                }
            }
        });
        worker.start();
    }

    Notification notif(String text) {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "内存守护", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        try {
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
            b.setContentIntent(PendingIntent.getActivity(this, 1, open, fl));
        } catch (Exception e) { }
        return b.setContentTitle("内存哨兵")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setOngoing(true)
                .build();
    }

    void updateNotif(String t) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(NID, notif(t));
        } catch (Exception e) { }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        cancelRevive();
        // 注意：这里不能取消持久化 Job。
        // 系统回收服务时也会走 onDestroy，若在此取消，等于自断后路，
        // 之后再也没有任何机制把它拉回来。Job 只由用户主动停止时取消。
        if (worker != null) worker.interrupt();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ================= 策略链 =================
    void step() {
        long availMB = kbOf("MemAvailable") / 1024;
        long totalMB = kbOf("MemTotal") / 1024;
        if (totalMB <= 0) return;

        int tier = availMB < heavyMB ? 3 : (availMB < lightMB ? 2 : 1);
        tierText = tier == 3 ? "重度压力" : (tier == 2 ? "轻度压力" : "正常");

        checkFlashSwap();

        if (tier == 1) {
            if (System.currentTimeMillis() - lastRelax > 30000) {
                lastRelax = System.currentTimeMillis();
                relax();
            }
            candCount = 0;
            updateNotif("正常 · 可用 " + availMB + "MB");
            return;
        }

        // 扫描节流：至少间隔 12 秒，避免高频遍历 /proc
        if (System.currentTimeMillis() - lastScan < 12000) return;
        lastScan = System.currentTimeMillis();

        List<Proc> all = scan();
        List<Proc> cand = new ArrayList<Proc>();
        for (Proc p : all) if (!isProtected(p)) cand.add(p);
        candCount = cand.size();
        updateNotif((tier == 3 ? "重度" : "轻度") + "压力 · 可用 " + availMB + "MB · 候选 " + cand.size());

        if (protectWhite) protectOom(all);

        if (stageThrottle) throttle(cand, tier == 3 ? 8 : 4);

        if (stageTrim) trim(cand, tier == 3 ? 6 : 3);

        if (stageDropCache && permanentRoot) maybeDropCache();

        if (stageEvict && tier == 3 && System.currentTimeMillis() - lastEvict > 120000) {
            if (zramNearlyFull()) {
                lastEvict = System.currentTimeMillis();
                evict(cand, 3);
            }
        }
    }

    // ---------- 节流 ----------
    void throttle(List<Proc> cand, int max) {
        int n = 0;
        for (Proc p : cand) {
            if (n >= max) break;
            if (p.adj < 900) continue;
            if (p.pkg.length() == 0 || p.pkg.indexOf(':') >= 0) continue;
            if (suppressed.contains(p.pkg)) continue;
            Long t = acted.get("s:" + p.pkg);
            if (t != null && System.currentTimeMillis() - t < 120000) continue;

            root("am set-inactive " + p.pkg + " true; renice 19 " + p.pid + " 2>/dev/null");
            suppressed.add(p.pkg);
            acted.put("s:" + p.pkg, System.currentTimeMillis());
            lastAct = System.currentTimeMillis();
            cThrottle++;
            log("节流 " + p.pkg + "（" + (p.rss / 1024) + "MB）");
            n++;
        }
    }

    // ---------- Trim ----------
    void trim(List<Proc> cand, int max) {
        int n = 0;
        for (Proc p : cand) {
            if (n >= max) break;
            if (p.adj < 900) continue;
            if (p.pkg.length() == 0 || p.pkg.indexOf(':') >= 0) continue;
            Long t = acted.get("t:" + p.pkg);
            if (t != null && System.currentTimeMillis() - t < 180000) continue;

            root("am send-trim-memory " + p.pid + " MODERATE");
            acted.put("t:" + p.pkg, System.currentTimeMillis());
            lastAct = System.currentTimeMillis();
            cTrim++;
            log("Trim 瘦身 " + p.pkg);
            n++;
        }
    }

    void relax() {
        if (suppressed.isEmpty()) return;
        List<String> done = new ArrayList<String>();
        for (String pkg : suppressed) {
            root("am set-inactive " + pkg + " false");
            done.add(pkg);
        }
        for (String p : done) suppressed.remove(p);
        if (!done.isEmpty()) log("压力解除，恢复 " + done.size() + " 个后台");
    }

    // ---------- 文件缓存 ----------
    void maybeDropCache() {
        if (System.currentTimeMillis() - lastCache < 180000) return;
        long cached = kbOf("Cached") / 1024;
        if (cached < 300) return;
        lastCache = System.currentTimeMillis();
        String r = root("echo 3 > /proc/sys/vm/drop_caches && echo DONE");
        cCache++;
        if (r != null && r.contains("DONE")) {
            log("释放文件缓存（回收前 Cached ≈ " + cached + "MB）");
        } else {
            log("文件缓存回收失败（内核或权限限制）");
        }
    }

    // ---------- 兜底逐出 ----------
    void evict(List<Proc> cand, int max) {
        List<Proc> sorted = new ArrayList<Proc>(cand);
        Collections.sort(sorted, new Comparator<Proc>() {
            public int compare(Proc a, Proc b) {
                if (b.adj != a.adj) return b.adj - a.adj;
                return Long.compare(b.rss, a.rss);
            }
        });
        int n = 0;
        for (Proc p : sorted) {
            if (n >= max) break;
            if (p.adj < 900) continue;
            if (p.pkg.length() == 0 || p.pkg.indexOf('.') < 0 || p.pkg.indexOf(':') >= 0) continue;
            if (suppressed.contains(p.pkg)) continue;
            Long t = acted.get("e:" + p.pkg);
            if (t != null && System.currentTimeMillis() - t < 300000) continue;

            root("am force-stop " + p.pkg);
            acted.put("e:" + p.pkg, System.currentTimeMillis());
            lastAct = System.currentTimeMillis();
            cEvict++;
            log("兜底逐出 " + p.pkg + "（" + (p.rss / 1024) + "MB）");
            n++;
        }
    }

    // ---------- 白名单 OOM 保护 ----------
    void protectOom(List<Proc> all) {
        for (Proc p : all) {
            if (!white.contains(p.pkg)) continue;
            if (p.pid <= 1) continue;
            if (p.adj <= 200) continue;
            if (p.adj >= 1000) continue;
            root("echo 200 > /proc/" + p.pid + "/oom_score_adj");
        }
    }

    // ---------- 闪存 swap 溢出监控（只读） ----------
    boolean flashInited = false;

    void checkFlashSwap() {
        long used = 0;
        String out = plain("cat /proc/swaps");
        if (out != null) {
            String[] lines = out.split("\n");
            for (int i = 1; i < lines.length; i++) {
                String l = lines[i].trim();
                if (l.length() == 0) continue;
                String[] f = l.split("\\s+");
                if (f.length >= 4 && !f[0].contains("zram")) {
                    try { used += Long.parseLong(f[3]) * 1024; } catch (Exception e) { }
                }
            }
        }
        if (!flashInited) {
            flashInited = true;
            lastFlash = used;
            return;
        }
        if (used > lastFlash + 50L * 1024 * 1024 && System.currentTimeMillis() - lastWarn > 300000) {
            lastWarn = System.currentTimeMillis();
            warnText = "压力已溢出到闪存 Swap（" + (used / 1048576) + "MB）";
            log("⚠ " + warnText);
        }
        lastFlash = used;
    }

    boolean zramNearlyFull() {
        long orig = 0, disk = 0;
        String ms = root("cat /sys/block/zram0/mm_stat 2>/dev/null");
        if (ms != null && ms.trim().length() > 0) {
            String[] f = ms.trim().split("\\s+");
            if (f.length > 0) try { orig = Long.parseLong(f[0]); } catch (Exception e) { }
        }
        String ds = root("cat /sys/block/zram0/disksize 2>/dev/null");
        if (ds != null && ds.trim().length() > 0) {
            try { disk = Long.parseLong(ds.trim()); } catch (Exception e) { }
        }
        if (disk <= 0) return false;
        return orig * 100 / disk >= 85;
    }

    // ================= 进程扫描 =================
    static class Proc {
        int pid;
        int adj;
        long rss;
        String cmd = "";
        String pkg = "";
    }

    List<Proc> scan() {
        List<Proc> out = new ArrayList<Proc>();
        String cmd = "for p in /proc/[0-9]*; do "
                + "a=$(cat $p/oom_score_adj 2>/dev/null); [ -z \"$a\" ] && continue; "
                + "c=$(tr '\\0' '\\n' < $p/cmdline 2>/dev/null | head -1); "
                + "r=$(cut -d' ' -f2 $p/statm 2>/dev/null); "
                + "echo \"${p#/proc/}|$a|$r|$c\"; done";
        String res = root(cmd);
        if (res == null) return out;
        for (String line : res.split("\n")) {
            String[] f = line.trim().split("\\|");
            if (f.length < 3) continue;
            try {
                Proc p = new Proc();
                p.pid = Integer.parseInt(f[0].trim());
                p.adj = Integer.parseInt(f[1].trim());
                p.rss = f[2].trim().length() == 0 ? 0 : Long.parseLong(f[2].trim()) * 4;
                p.cmd = f.length > 3 ? f[3].trim() : "";
                p.pkg = p.cmd;
                out.add(p);
            } catch (Exception e) { }
        }
        return out;
    }

    boolean isProtected(Proc p) {
        if (p.pid <= 1) return true;
        if (p.pid == android.os.Process.myPid()) return true;
        if (p.adj <= 100) return true;
        if (white.contains(p.pkg)) return true;
        // 墓碑名单里的进程交给冻结链路自己管：主程序的 trim / 逐出不要碰它，
        // 否则一条 am force-stop 就把刚冻上的进程杀掉，冻结等于白做
        if (tombActive && tombPkgs.contains(p.pkg)) return true;
        String n = p.cmd;
        String[] sys = {"system_server", "zygote", "surfaceflinger", "media", "audioserver",
                "cameraserver", "netd", "logd", "servicemanager", "vold", "keystore",
                "installd", "storaged", "lmkd", "init", "ueventd", "android.hardware",
                "com.android.systemui", "com.android.phone", "com.android.launcher",
                "com.bbk.launcher", "com.vivo.", "com.android.settings"};
        for (String s : sys) if (n.contains(s)) return true;
        if (p.pkg.startsWith("com.android.")) return true;
        return false;
    }

    // ================= 持久化 & 自救 =================
    public static void loadPrefs(Context c) {
        try {
            SharedPreferences sp = c.getSharedPreferences("memsentinel", Context.MODE_PRIVATE);
            enabled = sp.getBoolean("enabled", false);
            lightMB = sp.getInt("light", 900);
            heavyMB = sp.getInt("heavy", 450);
            stageThrottle = sp.getBoolean("throttle", true);
            stageTrim = sp.getBoolean("trim", true);
            stageDropCache = sp.getBoolean("dropcache", false);
            stageEvict = sp.getBoolean("evict", false);
            protectWhite = sp.getBoolean("protect", true);
            overrideAdj = sp.getBoolean("overrideAdj", true);
            blockKill = sp.getBoolean("blockKill", false);
            tombEnabled = sp.getBoolean("tomb", false);
            freezeExempt = sp.getBoolean("freezeExempt", true);
            tombActive = sp.getBoolean("tombActive", false);
            tombTimeoutMin = sp.getInt("tombTimeoutMin", 30);
            adjTarget = sp.getInt("adjTarget", 200);
            if (tombTimeoutMin < 1) tombTimeoutMin = 30;
            thawSeq = sp.getInt("thawSeq", 0);
            thawPkgs = sp.getString("thawPkgs", "");
            tombPkgs.clear();
            String tk = sp.getString("tombPkgs", "");
            if (tk != null) {
                for (String x : tk.split(",")) {
                    String v = x == null ? "" : x.trim();
                    if (v.length() > 0) tombPkgs.add(v);
                }
            }
            tombDelaySec = sp.getInt("tombDelaySec", 30);
            tombSigStop = sp.getBoolean("tombSigStop", false);
            String w = sp.getString("white", "");
            if (w.length() > 0) {
                for (String p : w.split(",")) if (p.trim().length() > 0) white.add(p.trim());
            }
        } catch (Exception e) { }
    }

    public static void savePrefs(Context c) {
        try {
            SharedPreferences sp = c.getSharedPreferences("memsentinel", Context.MODE_PRIVATE);
            StringBuilder sb = new StringBuilder();
            for (String p : white) sb.append(p).append(',');
            sp.edit()
                    .putBoolean("enabled", enabled)
                    .putInt("light", lightMB)
                    .putInt("heavy", heavyMB)
                    .putBoolean("throttle", stageThrottle)
                    .putBoolean("trim", stageTrim)
                    .putBoolean("dropcache", stageDropCache)
                    .putBoolean("evict", stageEvict)
                    .putBoolean("protect", protectWhite)
                    .putBoolean("overrideAdj", overrideAdj)
                    .putBoolean("blockKill", blockKill)
                    .putBoolean("tomb", tombEnabled)
                    .putBoolean("freezeExempt", freezeExempt)
                    .putBoolean("tombActive", tombActive)
                    .putInt("tombTimeoutMin", tombTimeoutMin)
                    .putInt("adjTarget", adjTarget)
                    .putInt("thawSeq", thawSeq)
                    .putString("thawPkgs", thawPkgs)
                    .putString("tombPkgs", joinSet(tombPkgs))
                    .putInt("tombDelaySec", tombDelaySec)
                    .putBoolean("tombSigStop", tombSigStop)
                    .putString("white", sb.toString())
                    .apply();
        } catch (Exception e) { }
    }

    public static String joinSet(Set<String> s) {
        StringBuilder sb = new StringBuilder();
        for (String p : s) sb.append(p).append(',');
        return sb.toString();
    }

    /** 请求模块解冻一个包：写列表 + 递增序号。 */
    public static void requestThaw(Context c, String pkg) {
        // 连续点多个应用时不要把前一个请求冲掉，最多保留最近 5 个
        String old = thawPkgs == null ? "" : thawPkgs;
        StringBuilder sb = new StringBuilder(pkg);
        int n = 1;
        for (String x : old.split(",")) {
            String v = x.trim();
            if (v.length() == 0 || v.equals(pkg)) continue;
            if (n++ >= 5) break;
            sb.append(',').append(v);
        }
        thawPkgs = sb.toString();
        thawSeq = thawSeq + 1;
        savePrefs(c);
    }

    public static boolean loadEnabled(Context c) {
        try {
            return c.getSharedPreferences("memsentinel", Context.MODE_PRIVATE).getBoolean("enabled", false);
        } catch (Exception e) {
            return false;
        }
    }

    void scheduleRevive() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            Intent i = new Intent(this, ReviveReceiver.class).setAction(ReviveReceiver.ACTION_REVIVE);
            int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
            PendingIntent pi = PendingIntent.getBroadcast(this, 7, i, fl);
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + 10 * 60 * 1000L,
                    15 * 60 * 1000L, pi);
        } catch (Exception e) { }
    }

    void cancelRevive() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            Intent i = new Intent(this, ReviveReceiver.class).setAction(ReviveReceiver.ACTION_REVIVE);
            int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
            am.cancel(PendingIntent.getBroadcast(this, 7, i, fl));
        } catch (Exception e) { }
    }

    // ================= 工具 =================
    long kbOf(String key) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream("/proc/meminfo")));
            String l;
            while ((l = r.readLine()) != null) {
                if (l.startsWith(key + ":")) {
                    return Long.parseLong(l.replaceAll("[^0-9]", ""));
                }
            }
        } catch (Exception e) {
        } finally {
            if (r != null) try { r.close(); } catch (Exception e) { }
        }
        return 0;
    }

    String root(String cmd) {
        return exec(new String[]{"su", "-c", cmd}, 8000);
    }

    String plain(String cmd) {
        return exec(new String[]{"sh", "-c", cmd}, 4000);
    }

    String exec(String[] cmd, int timeoutMs) {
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
            t.setDaemon(true);
            t.start();
            try { p.waitFor(timeoutMs, TimeUnit.MILLISECONDS); } catch (Exception e) { }
            t.join(600);
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Exception e) { }
        }
    }
}