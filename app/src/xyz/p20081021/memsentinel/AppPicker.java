package xyz.p20081021.memsentinel;

import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 应用选择器：从已安装应用里挑，自动带出包名。
 *
 * 过滤规则：隐藏系统应用、自身、配套模块。已加入白名单的置灰不可重复添加。
 * 列表在子线程组装完成后再交给 ListView，避免几百个图标拖慢主线程。
 */
class AppPicker {

    private static class Item {
        String pkg;
        String label;
        Drawable icon;
    }

    static void show(final MainActivity a) { show(a, 0); }

    /** mode 0 = 白名单；mode 1 = 主动墓碑的冻结清单 */
    static void show(final MainActivity a, final int mode) {
        final java.util.Set<String> target = mode == 1 ? AutoService.tombPkgs : AutoService.white;
        final Context ctx = a;

        final EditText search = new EditText(ctx);
        search.setHint("搜索应用名称");
        search.setTextColor(0xFFE6EAF2);
        search.setHintTextColor(0xFF6B7686);
        search.setTextSize(13);
        search.setSingleLine(true);
        int pad = dp(ctx, 16);
        search.setPadding(pad, pad, pad, pad);

        final ListView lv = new ListView(ctx);
        lv.setDividerHeight(0);

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(search, new LinearLayout.LayoutParams(-1, -2));
        box.addView(lv, new LinearLayout.LayoutParams(-1, 0, 1f));

        final AlertDialog dlg = new AlertDialog.Builder(ctx)
                .setTitle("选择要保护的应用")
                .setView(box)
                .setNegativeButton("关闭", null)
                .create();

        final List<Item> all = new ArrayList<Item>();
        final List<Item> shown = new ArrayList<Item>();

        final BaseAdapter adapter = new BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int i) { return shown.get(i); }
            public long getItemId(int i) { return i; }

            public View getView(int pos, View cv, ViewGroup parent) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8));

                Item it = shown.get(pos);

                ImageView iv = new ImageView(ctx);
                if (it.icon != null) iv.setImageDrawable(it.icon);
                row.addView(iv, new LinearLayout.LayoutParams(dp(ctx, 34), dp(ctx, 34)));

                LinearLayout col = new LinearLayout(ctx);
                col.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1f);
                clp.leftMargin = dp(ctx, 12);
                row.addView(col, clp);

                TextView name = new TextView(ctx);
                name.setText(it.label);
                name.setTextSize(13);
                name.setTextColor(0xFFE6EAF2);
                col.addView(name);

                TextView pkg = new TextView(ctx);
                pkg.setText(it.pkg);
                pkg.setTextSize(10);
                pkg.setTextColor(0xFF6B7686);
                col.addView(pkg);

                TextView tag = new TextView(ctx);
                boolean in = target.contains(it.pkg);
                tag.setText(in ? "已添加" : "添加");
                tag.setTextSize(11);
                tag.setTextColor(in ? 0xFF6B7686 : 0xFF4ADE80);
                row.addView(tag);

                return row;
            }
        };

        lv.setAdapter(adapter);
        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                Item it = shown.get(pos);
                if (target.contains(it.pkg)) {
                    Toast.makeText(ctx, mode == 1 ? "已在冻结清单中" : "已在白名单中", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (mode == 1 && AutoService.white.contains(it.pkg)) {
                    Toast.makeText(ctx, "该应用已在常驻白名单，两套逻辑会冲突", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (mode == 1 && Priori.noFreeze(it.pkg)) {
                    Toast.makeText(ctx, "这类应用后台在放声音或导航，冻结会直接断掉", Toast.LENGTH_LONG).show();
                    return;
                }
                target.add(it.pkg);
                AutoService.savePrefs(ctx);
                Toast.makeText(ctx, (mode == 1 ? "已加入冻结清单：" : "已加入：") + it.label, Toast.LENGTH_SHORT).show();
                adapter.notifyDataSetChanged();
            }
        });

        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a2, int b, int c) { }
            public void onTextChanged(CharSequence s, int a2, int b, int c) { }
            public void afterTextChanged(Editable e) {
                String q = e.toString().trim().toLowerCase(Locale.ROOT);
                shown.clear();
                for (Item it : all) {
                    if (q.length() == 0
                            || it.label.toLowerCase(Locale.ROOT).contains(q)
                            || it.pkg.toLowerCase(Locale.ROOT).contains(q)) {
                        shown.add(it);
                    }
                }
                adapter.notifyDataSetChanged();
            }
        });

        dlg.show();

        // 子线程组装列表
        new Thread(new Runnable() {
            public void run() {
                final List<Item> loaded = load(ctx);
                a.runOnUiThread(new Runnable() {
                    public void run() {
                        all.addAll(loaded);
                        shown.addAll(loaded);
                        adapter.notifyDataSetChanged();
                        if (loaded.isEmpty()) {
                            Toast.makeText(ctx, "没有可添加的应用", Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        }).start();
    }

    private static List<Item> load(Context ctx) {
        List<Item> out = new ArrayList<Item>();
        try {
            PackageManager pm = ctx.getPackageManager();
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            if (apps == null) return out;
            String self = ctx.getPackageName();
            for (ApplicationInfo ai : apps) {
                if (ai == null || ai.packageName == null) continue;
                if (ai.packageName.equals(self)) continue;
                if ("xyz.p20081021.memsentinel.lspatch".equals(ai.packageName)) continue;
                // 只保留用户可启动的应用，天然排除大部分系统组件
                boolean system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                if (system) continue;
                if (pm.getLaunchIntentForPackage(ai.packageName) == null) continue;

                Item it = new Item();
                it.pkg = ai.packageName;
                try {
                    CharSequence lb = pm.getApplicationLabel(ai);
                    it.label = lb == null ? ai.packageName : lb.toString();
                } catch (Throwable t) {
                    it.label = ai.packageName;
                }
                try {
                    it.icon = pm.getApplicationIcon(ai);
                } catch (Throwable t) { }
                out.add(it);
            }
            Collections.sort(out, new Comparator<Item>() {
                public int compare(Item x, Item y) {
                    return x.label.compareToIgnoreCase(y.label);
                }
            });
        } catch (Throwable t) { }
        return out;
    }

    private static int dp(Context c, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }
}