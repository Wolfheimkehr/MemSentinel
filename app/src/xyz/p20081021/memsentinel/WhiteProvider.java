package xyz.p20081021.memsentinel;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

/**
 * 只读配置出口，供 MemSentinel-LSPatch 模块读取。
 *
 * 两条路径：
 *   content://xyz.p20081021.memsentinel.white/white   → 单列 pkg，白名单包名
 *   content://xyz.p20081021.memsentinel.white/config  → 两列 k / v，模块所需开关
 *
 * 不开放写入：避免其它应用篡改保护名单。readPermission 限定 DUMP，
 * system_server 天然持有该权限，普通应用读不到。
 */
public class WhiteProvider extends ContentProvider {

    public static final String AUTH = "xyz.p20081021.memsentinel.white";

    static final String[] WHITE_COL = {"pkg"};
    static final String[] CFG_COL = {"k", "v"};

    @Override
    public boolean onCreate() {
        try {
            AutoService.loadPrefs(getContext());
        } catch (Throwable t) { }
        return true;
    }

    /** 调用者必须是 system_server（DUMP 权限）或同签名应用（模块设置界面）。 */
    boolean allowed() {
        try {
            int uid = android.os.Binder.getCallingUid();
            int my = android.os.Process.myUid();
            if (uid == my) return true;
            if (getContext().checkCallingPermission("android.permission.DUMP")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) return true;
            int r = getContext().getPackageManager().checkSignatures(uid, my);
            return r == android.content.pm.PackageManager.SIGNATURE_MATCH;
        } catch (Throwable t) {
            return false;
        }
    }

    boolean sameSig() {
        try {
            int uid = android.os.Binder.getCallingUid();
            int my = android.os.Process.myUid();
            if (uid == my) return true;
            return getContext().getPackageManager().checkSignatures(uid, my)
                    == android.content.pm.PackageManager.SIGNATURE_MATCH;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        if (!allowed()) return new MatrixCursor(new String[]{"k", "v"});
        String path = uri == null ? "" : uri.getLastPathSegment();
        if ("config".equals(path)) return config();
        if ("policy".equals(path)) return policy();
        if ("tomb".equals(path)) return tomblist();
        return white();
    }

    /** 直接读 SharedPreferences，不依赖进程内静态字段，避免服务未起时读到旧值。 */
    MatrixCursor white() {
        MatrixCursor c = new MatrixCursor(WHITE_COL);
        try {
            String raw = prefs().getString("white", "");
            if (raw != null) {
                for (String p : raw.split(",")) {
                    String v = p == null ? "" : p.trim();
                    if (v.length() > 0) c.addRow(new Object[]{v});
                }
            }
        } catch (Throwable t) { }
        return c;
    }

    MatrixCursor config() {
        MatrixCursor c = new MatrixCursor(CFG_COL);
        try {
            SharedPreferences sp = prefs();
            boolean promote = sp.getBoolean("protect", true);
            boolean override = sp.getBoolean("overrideAdj", true);
            boolean blockKill = sp.getBoolean("blockKill", false);
            boolean enabled = sp.getBoolean("enabled", false);

            // 模块只在「内存守护开启 + 白名单保护开启」时工作
            boolean active = enabled && promote;

            c.addRow(new Object[]{"active", active ? "1" : "0"});
            c.addRow(new Object[]{"override", override ? "1" : "0"});
            c.addRow(new Object[]{"blockKill", blockKill ? "1" : "0"});
            c.addRow(new Object[]{"tomb", sp.getBoolean("tombActive", false) ? "1" : "0"});
            c.addRow(new Object[]{"thawSeq", String.valueOf(sp.getInt("thawSeq", 0))});
            c.addRow(new Object[]{"thawPkgs", nz(sp.getString("thawPkgs", ""))});
            c.addRow(new Object[]{"exempt", sp.getBoolean("freezeExempt", true) ? "1" : "0"});
            c.addRow(new Object[]{"tombDelaySec", String.valueOf(sp.getInt("tombDelaySec", 30))});
            c.addRow(new Object[]{"sigstop", sp.getBoolean("tombSigStop", false) ? "1" : "0"});
            c.addRow(new Object[]{"tombTimeoutSec", String.valueOf(sp.getInt("tombTimeoutMin", 30) * 60)});
            c.addRow(new Object[]{"adj", String.valueOf(sp.getInt("adjTarget", 200))});
            c.addRow(new Object[]{"ver", "1.9"});
        } catch (Throwable t) { }
        return c;
    }

    /** 主动墓碑试验：手动指定要冻结的包。 */
    MatrixCursor tomblist() {
        MatrixCursor c = new MatrixCursor(WHITE_COL);
        try {
            String raw = prefs().getString("tombPkgs", "");
            if (raw != null) {
                for (String p : raw.split(",")) {
                    String v = p == null ? "" : p.trim();
                    if (v.length() > 0) c.addRow(new Object[]{v});
                }
            }
        } catch (Throwable t) { }
        return c;
    }

    String nz(String s) { return s == null ? "" : s; }

    /** 学习结果：pkg + 策略（2 常驻 / 1 系统管理）。只输出非放任。 */
    MatrixCursor policy() {
        MatrixCursor c = new MatrixCursor(new String[]{"pkg", "policy"});
        try {
            android.content.Context ctx = getContext();
            String table = Brain.policyTable(ctx);
            if (table != null && table.length() > 0) {
                for (String seg : table.split(",")) {
                    int i = seg.indexOf(':');
                    if (i <= 0) continue;
                    c.addRow(new Object[]{seg.substring(0, i), seg.substring(i + 1)});
                }
            }
        } catch (Throwable t) { }
        return c;
    }

    SharedPreferences prefs() {
        Context ctx = getContext();
        return ctx.getSharedPreferences("memsentinel", Context.MODE_PRIVATE);
    }

    /** 模块事件回传入口，仅用于写主程序日志。 */
    @Override
    public android.os.Bundle call(String method, String arg, android.os.Bundle extras) {
        try {
            if ("event".equals(method) && arg != null) {
                AutoService.log("模块 · " + arg);
            } else if ("evt".equals(method) && arg != null) {
                Brain.onEvent(getContext(), arg);
            } else if ("set".equals(method) && arg != null) {
                if (sameSig()) applySet(arg);
            } else if ("ping".equals(method)) {
                long now = System.currentTimeMillis();
                long ts = now;
                int exempt = 0, adjFix = 0, blocked = 0;
                try {
                    String[] a = arg == null ? new String[0] : arg.split(":");
                    if (a.length > 0) ts = Long.parseLong(a[0]);
                    if (a.length > 1) exempt = Integer.parseInt(a[1]);
                    if (a.length > 2) adjFix = Integer.parseInt(a[2]);
                    if (a.length > 3) blocked = Integer.parseInt(a[3]);
                } catch (Throwable t) { }
                prefs().edit()
                        .putLong("modulePing", ts)
                        .putLong("modulePingSeen", now)
                        .putInt("moduleExempt", exempt)
                        .putInt("moduleAdjFix", adjFix)
                        .putInt("moduleBlocked", blocked)
                        .apply();
            }
        } catch (Throwable t) { }
        return new android.os.Bundle();
    }

    /** 模块设置界面写入：arg 形如 "key=value"。写完递增 cfgSeq，主程序界面据此重载。 */
    void applySet(String arg) {
        try {
            int i = arg.indexOf('=');
            if (i <= 0) return;
            String k = arg.substring(0, i).trim();
            String v = arg.substring(i + 1).trim();
            SharedPreferences.Editor e = prefs().edit();
            boolean b = "true".equals(v) || "1".equals(v);
            if ("exempt".equals(k)) {
                e.putBoolean("freezeExempt", b);
                AutoService.freezeExempt = b;
            } else if ("blockKill".equals(k)) {
                e.putBoolean("blockKill", b);
                AutoService.blockKill = b;
            } else if ("tomb".equals(k)) {
                e.putBoolean("tombActive", b);
                AutoService.tombActive = b;
            } else if ("override".equals(k)) {
                e.putBoolean("overrideAdj", b);
                AutoService.overrideAdj = b;
            } else if ("tombTimeoutMin".equals(k)) {
                int n;
                try { n = Integer.parseInt(v); } catch (Throwable t) { return; }
                if (n < 1 || n > 1440) return;
                e.putInt("tombTimeoutMin", n);
                AutoService.tombTimeoutMin = n;
            } else if ("adj".equals(k)) {
                int n;
                try { n = Integer.parseInt(v); } catch (Throwable t) { return; }
                if (n < 50 || n > 900) return;
                e.putInt("adjTarget", n);
                AutoService.adjTarget = n;
            } else if ("thawSeq".equals(k)) {
                int n;
                try { n = Integer.parseInt(v); } catch (Throwable t) { return; }
                e.putInt("thawSeq", n);
            } else if ("thawPkgs".equals(k)) {
                e.putString("thawPkgs", v);
            } else {
                return;
            }
            e.apply();
        } catch (Throwable t) { }
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.dir/vnd.memsentinel.pkg";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}