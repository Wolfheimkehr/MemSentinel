package xyz.p20081021.memsentinel;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 持久化保底唤醒。
 *
 * 为什么需要它：AlarmManager 的闹钟不跨重启保留，而之前的排布时机写在
 * AutoService.onCreate 里 —— 一旦开机广播被 ROM 拦掉，service 起不来，
 * 闹钟也就不会排，形成永久死锁。
 *
 * JobScheduler 的 setPersisted(true) 由系统框架登记，重启后系统自动重新调度，
 * 不依赖本应用任何代码先跑起来。本 Job 只做一件事：判断用户开启过内存守护，
 * 是则把 AutoService 拉起来，service 自己会接上原来的闹钟。
 */
public class PersistJobService extends JobService {

    static final int JOB_ID = 4127;

    @Override
    public boolean onStartJob(JobParameters params) {
        try {
            if (AutoService.loadEnabled(this) && !AutoService.running) {
                Intent s = new Intent(this, AutoService.class);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(s);
                else startService(s);
            }
        } catch (Throwable t) {
            // 后台启动被拒属正常情况，等下次调度
        }
        // 周期 Job 由系统重新投递，这里不需要 reschedule
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }

    /** 由 AutoService 在启动时调用，幂等。 */
    static void schedule(Context c) {
        try {
            if (Build.VERSION.SDK_INT < 21) return;
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            for (JobInfo j : js.getAllPendingJobs()) {
                if (j.getId() == JOB_ID) return;
            }
            JobInfo.Builder b = new JobInfo.Builder(JOB_ID,
                    new ComponentName(c, PersistJobService.class))
                    .setPersisted(true)
                    .setPeriodic(15 * 60 * 1000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                    .setRequiresBatteryNotLow(false)
                    .setRequiresCharging(false);
            js.schedule(b.build());
        } catch (Throwable t) { }
    }

    static void cancel(Context c) {
        try {
            if (Build.VERSION.SDK_INT < 21) return;
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) js.cancel(JOB_ID);
        } catch (Throwable t) { }
    }

    /** 供界面体检使用：是否已登记持久化 Job。 */
    public static boolean isScheduled(Context c) {
        try {
            if (Build.VERSION.SDK_INT < 21) return false;
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return false;
            for (JobInfo j : js.getAllPendingJobs()) if (j.getId() == JOB_ID) return true;
        } catch (Throwable t) { }
        return false;
    }
}