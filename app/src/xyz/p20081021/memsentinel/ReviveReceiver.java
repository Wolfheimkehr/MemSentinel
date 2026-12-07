package xyz.p20081021.memsentinel;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 开机 / 应用更新 / 定时唤醒时拉起守护服务。
 * 只在用户开启过内存守护的情况下工作。
 */
public class ReviveReceiver extends BroadcastReceiver {

    public static final String ACTION_REVIVE = "xyz.p20081021.memsentinel.REVIVE";

    @Override
    public void onReceive(Context c, Intent i) {
        try {
            if (!AutoService.loadEnabled(c)) return;
            if (AutoService.running) return;
            Intent s = new Intent(c, AutoService.class);
            if (android.os.Build.VERSION.SDK_INT >= 26) c.startForegroundService(s);
            else c.startService(s);
        } catch (Throwable t) {
            // 后台启动前台服务被系统拒绝时静默失败，下次定时唤醒再试
        }
    }
}