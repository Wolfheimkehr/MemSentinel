package xyz.p20081021.memsentinel.lspatch;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 模块界面：只做两件事 —— 看状态、全部解冻。
 *
 * 刻意不做配置。所有策略开关都在主程序里，这里再放一份只会让两边不一致。
 * 唯一保留的写操作是「全部解冻」，因为它是冻结出错时的救命按钮，
 * 不能依赖主程序先启动。
 */
public class SettingsActivity extends Activity {

    static final int BG = 0xFF0F1115;
    static final int CARD = 0xFF161A21;
    static final int TXT = 0xFFE6E8EC;
    static final int SUB = 0xFF8A93A3;
    static final int GREEN = 0xFF4ADE80;
    static final int RED = 0xFFF87171;
    static final int YELLOW = 0xFFFBBF24;

    static final String MAIN_AUTH = "xyz.p20081021.memsentinel.white";

    SharedPreferences sp;
    TextView tvState, tvStats, tvFrozen;
    LinearLayout frozenBox;
    final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = getSharedPreferences(CfgProvider.SP, MODE_PRIVATE);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
        setContentView(build());
        refreshStatus();
        ui.postDelayed(ticker, 2000);
    }

    final Runnable ticker = new Runnable() {
        public void run() {
            refreshStatus();
            ui.postDelayed(this, 3000);
        }
    };

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(ticker);
        super.onDestroy();
    }

    int dp(int v) {
        return (int) (getResources().getDisplayMetrics().density * v + 0.5f);
    }

    View build() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(28));
        sv.addView(root);

        TextView title = new TextView(this);
        title.setText("内存哨兵 · 模块");
        title.setTextColor(TXT);
        title.setTextSize(20);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("这里只看状态和应急解冻，全部设置都在主程序里。");
        sub.setTextColor(SUB);
        sub.setTextSize(11);
        sub.setPadding(0, dp(4), 0, dp(10));
        root.addView(sub);

        LinearLayout st = card(root, "运行状态");
        tvState = new TextView(this);
        tvState.setTextColor(TXT);
        tvState.setTextSize(13);
        st.addView(tvState);

        tvStats = new TextView(this);
        tvStats.setTextColor(SUB);
        tvStats.setTextSize(11);
        tvStats.setPadding(0, dp(6), 0, 0);
        tvStats.setLineSpacing(dp(3), 1f);
        st.addView(tvStats);

        LinearLayout fz = card(root, "正在冻结的进程");
        tvFrozen = new TextView(this);
        tvFrozen.setTextColor(SUB);
        tvFrozen.setTextSize(11);
        fz.addView(tvFrozen);

        frozenBox = new LinearLayout(this);
        frozenBox.setOrientation(LinearLayout.VERTICAL);
        fz.addView(frozenBox);

        Button bThaw = new Button(this);
        bThaw.setAllCaps(false);
        bThaw.setText("全部解冻");
        bThaw.setTextSize(13);
        bThaw.setTextColor(TXT);
        GradientDrawable gb = new GradientDrawable();
        gb.setColor(0xFF7F1D1D);
        gb.setCornerRadius(dp(10));
        bThaw.setBackground(gb);
        bThaw.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                confirmThawAll();
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, dp(48));
        blp.topMargin = dp(12);
        fz.addView(bThaw, blp);

        LinearLayout tip = card(root, "说明");
        TextView t = new TextView(this);
        t.setTextColor(SUB);
        t.setTextSize(11);
        t.setLineSpacing(dp(3), 1f);
        t.setText("· 状态每 3 秒刷新一次\n"
                + "· 全部解冻会通知钩子放开所有被冻结的进程，最长 15 秒生效\n"
                + "· 整机重启后 LKM 会卸载，需要重新注入 root 再重启 Zygote\n"
                + "· 冻结清单、超时、开关都在主程序「策略调整」里管理");
        tip.addView(t);

        return sv;
    }

    LinearLayout card(LinearLayout parent, String name) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(12), dp(14), dp(14));
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(dp(14));
        box.setBackground(g);

        TextView h = new TextView(this);
        h.setText(name);
        h.setTextColor(GREEN);
        h.setTextSize(12);
        h.setTypeface(null, Typeface.BOLD);
        h.setPadding(0, 0, 0, dp(8));
        box.addView(h);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        parent.addView(box, lp);
        return box;
    }

    void confirmThawAll() {
        new AlertDialog.Builder(this)
                .setTitle("全部解冻")
                .setMessage("会放开当前所有被冻结的进程，活跃应用不受影响。")
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        doThawAll();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void doThawAll() {
        int seq = sp.getInt("thawSeq", 0) + 1;
        sp.edit().putInt("thawSeq", seq).putString("thawPkgs", "*").apply();
        // 首次 call 会拉起主程序进程，vivo 上可能慢于超时，重试三次
        Throwable last = null;
        boolean sent = false;
        for (int i = 0; i < 3 && !sent; i++) {
            try {
                android.content.ContentResolver cr = getContentResolver();
                cr.call(android.net.Uri.parse("content://" + MAIN_AUTH), "set", "thawPkgs=*", null);
                cr.call(android.net.Uri.parse("content://" + MAIN_AUTH), "set",
                        "thawSeq=" + seq, null);
                sent = true;
            } catch (Throwable t) {
                last = t;
                try { Thread.sleep(400); } catch (InterruptedException ignored) { }
            }
        }
        if (sent) {
            Toast.makeText(this, "已发送，最长 15 秒生效", Toast.LENGTH_SHORT).show();
        } else {
            String why = last == null ? "未知"
                    : last.getClass().getSimpleName()
                      + (last.getMessage() == null ? "" : "：" + last.getMessage());
            Toast.makeText(this, "主程序未响应（" + why + "）\n"
                    + "钩子当前没上报，解冻请求暂时没人执行", Toast.LENGTH_LONG).show();
        }
    }

    void refreshStatus() {
        try {
            SharedPreferences s = getSharedPreferences(CfgProvider.SP, MODE_PRIVATE);
            String status = s.getString("status", "");
            long at = s.getLong("statusAt", 0);
            long age = System.currentTimeMillis() - at;

            if (status == null || status.length() == 0 || age > 120000L) {
                tvState.setText("● 钩子未上报");
                tvState.setTextColor(RED);
                tvStats.setText("系统框架里没有心跳。检查三件事：\n"
                        + "1. LSPosed 已勾选「系统框架」\n"
                        + "2. 改完作用域后重启过设备\n"
                        + "3. 临时 root 的 LKM 已重新注入");
                tvFrozen.setText("—");
                frozenBox.removeAllViews();
                return;
            }

            String frozen = "";
            String adj = "";
            String hooks = "";
            String stat = "";
            String opt = "";
            String frz = "";
            String dbg = "";
            String tomb = "";
            String tp = "";
            String cap = "";
            String kr = "";
            String v2 = "";
            String sysfz = "";
            String kfz = "";
            String binder = "";
            String strategy = "";
            for (String seg : status.split(";")) {
                int i = seg.indexOf('=');
                if (i <= 0) continue;
                String k = seg.substring(0, i);
                String v = seg.substring(i + 1);
                if ("frozen".equals(k)) frozen = v;
                else if ("adj".equals(k)) adj = v;
                else if ("hooks".equals(k)) hooks = v;
                else if ("stat".equals(k)) stat = v;
                else if ("opt".equals(k)) opt = v;
                else if ("frz".equals(k)) frz = v;
                else if ("dbg".equals(k)) dbg = v;
                else if ("tomb".equals(k)) tomb = v;
                else if ("tp".equals(k)) tp = v;
                else if ("cap".equals(k)) cap = v;
                else if ("kr".equals(k)) kr = v;
                else if ("v2".equals(k)) v2 = v;
                else if ("sysfz".equals(k)) sysfz = v;
                else if ("kfz".equals(k)) kfz = v;
                else if ("binder".equals(k)) binder = v;
                else if ("strategy".equals(k)) strategy = v;
            }

            boolean full = "ok".equals(hooks);
            tvState.setText("● 钩子运行中　adj=" + adj + "　"
                    + (full ? "挂载完整" : "部分缺失"
                       + "（" + ("1".equals(opt) ? "opt✓" : "opt✗")
                       + " " + ("1".equals(frz) ? "freeze✓" : "freeze✗") + "）"));
            tvState.setTextColor("ok".equals(hooks) ? GREEN : YELLOW);
            StringBuilder sb2 = new StringBuilder();
            sb2.append("最后心跳 ").append(age / 1000).append(" 秒前");
            sb2.append("\n主动墓碑：").append("1".equals(tomb) ? "已开启" : "未开启");
            if (cap.length() > 0) sb2.append("\n平台能力：").append(cap);
            if (kr.length() > 0) sb2.append("\n内核：").append(kr);
            sb2.append("\nAMS冻结器开关：").append("1".equals(sysfz) ? "开" : "关")
               .append("　内核冻结能力：").append("1".equals(kfz) ? "支持" : "不支持")
               .append("　cgroup v2：").append("1".equals(v2) ? "有" : "无")
               .append("　binder：").append("1".equals(binder) ? "可冻结" : "不可冻结");
            if (strategy.length() > 0) sb2.append("\n生效策略：").append(strategy.replace(",", "，"));
            if (stat.length() > 0) sb2.append("\n").append(stat.replace("|", "\n"));
            if (tp.length() > 0) {
                sb2.append("\n— 名单排查 —");
                for (String one : tp.split("[|]")) {
                    int ci = one.indexOf(':');
                    if (ci <= 0) continue;
                    sb2.append("\n").append(one.substring(0, ci)).append(" → ")
                            .append(one.substring(ci + 1));
                }
            }
            if (!full && dbg.length() > 0) sb2.append("\n扫描：").append(dbg);
            tvStats.setText(sb2.toString());

            frozenBox.removeAllViews();
            if (frozen.length() == 0 || "-".equals(frozen)) {
                tvFrozen.setText("当前没有冻结的进程");
            } else {
                String[] arr = frozen.split(",");
                tvFrozen.setText("共 " + arr.length + " 个");
                for (String p : arr) {
                    if (p.length() == 0) continue;
                    TextView t = new TextView(this);
                    t.setText("· " + p);
                    t.setTextColor(TXT);
                    t.setTextSize(11);
                    t.setPadding(0, dp(4), 0, 0);
                    t.setGravity(Gravity.START);
                    frozenBox.addView(t);
                }
            }
        } catch (Throwable t) { }
    }
}