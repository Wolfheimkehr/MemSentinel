package xyz.p20081021.memsentinel.lspatch;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * 模块自己的配置出口 + 状态收集口。
 *
 *   content://xyz.p20081021.memsentinel.lspatch.cfg/mcfg   → 两列 k / v，配置
 *   content://xyz.p20081021.memsentinel.lspatch.cfg/status → 两列 k / v，运行状态
 *
 * system_server 里的钩子读 mcfg 覆盖主程序配置，并通过 call("status") 回传实时状态。
 * 只读权限限定 DUMP，普通应用读不到。
 */
public class CfgProvider extends ContentProvider {

    public static final String AUTH = "xyz.p20081021.memsentinel.lspatch.cfg";
    public static final String SP = "mcfg";

    @Override
    public boolean onCreate() {
        return true;
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        String path = uri == null ? "" : uri.getLastPathSegment();
        MatrixCursor c = new MatrixCursor(new String[]{"k", "v"});
        try {
            SharedPreferences sp = prefs(getContext());
            if ("status".equals(path)) {
                String s = sp.getString("status", "");
                if (s != null && s.length() > 0) {
                    for (String seg : s.split(";")) {
                        int i = seg.indexOf('=');
                        if (i > 0) c.addRow(new Object[]{seg.substring(0, i), seg.substring(i + 1)});
                    }
                }
                c.addRow(new Object[]{"statusAt", String.valueOf(sp.getLong("statusAt", 0))});
            } else {
                for (java.util.Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                    String k = e.getKey();
                    if ("status".equals(k) || "statusAt".equals(k)) continue;
                    c.addRow(new Object[]{k, String.valueOf(e.getValue())});
                }
            }
        } catch (Throwable t) { }
        return c;
    }

    /** 只接收钩子上报的状态，不接收写入配置。 */
    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        try {
            if ("status".equals(method) && arg != null) {
                prefs(getContext()).edit()
                        .putString("status", arg)
                        .putLong("statusAt", System.currentTimeMillis())
                        .apply();
            } else if ("mlog".equals(method) && arg != null) {
                SharedPreferences sp = prefs(getContext());
                String last = sp.getString("mlogLast", "");
                String add = arg;
                int idx = last.length() > 0 ? arg.lastIndexOf(last) : -1;
                if (idx >= 0) add = arg.substring(idx + last.length());
                String all = sp.getString("mlogAll", "");
                String merged = all + add;
                if (merged.length() > 400000) {
                    merged = merged.substring(merged.length() - 400000);
                }
                String lastLine = "";
                int nl = arg.lastIndexOf('\n');
                lastLine = nl >= 0 ? arg.substring(nl + 1) : arg;
                sp.edit().putString("mlogAll", merged).putString("mlogLast", lastLine).apply();
                return null;
            } else if ("pullLog".equals(method)) {
                Bundle b = new Bundle();
                b.putString("log", prefs(getContext()).getString("mlogAll", ""));
                return b;
            } else if ("clearLog".equals(method)) {
                prefs(getContext()).edit().putString("mlogAll", "").putString("mlogLast", "").apply();
            }
        } catch (Throwable t) { }
        return null;
    }

    @Override
    public String getType(Uri uri) { return null; }

    @Override
    public Uri insert(Uri uri, ContentValues values) { return null; }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}