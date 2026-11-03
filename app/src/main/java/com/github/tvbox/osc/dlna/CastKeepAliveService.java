package com.github.tvbox.osc.dlna;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.text.TextUtils;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.util.ErrorLogger;
import com.github.tvbox.osc.util.LOG;

/**
 * 投屏保活前台服务。
 *
 * <p>投屏时电视是来"手机上的本机流服务"（{@code /cast/...}，见 {@link CastStreamServer}）
 * 取流的，手机端只是遥控器。一旦 App 退到后台：
 *
 * <ul>
 *     <li>进程很快被系统当作"缓存进程"冻结（Android 12+ 的 cached app freezer）或被回收，
 *     本机 HTTP 服务的处理线程随之挂起，电视取不到流就会停止播放；</li>
 *     <li>WiFi 进入省电/休眠后，同一局域网内的电视也连不上手机上的这个端口。</li>
 * </ul>
 *
 * <p>所以投屏成功时启动本前台服务：常驻一条"正在投屏"通知，并持有 WiFi 高性能锁
 * ({@link WifiManager#WIFI_MODE_FULL_HIGH_PERF}) 与 CPU 局部唤醒锁
 * ({@link PowerManager#PARTIAL_WAKE_LOCK})，让 App 在后台也能持续给电视供流。
 * 停止投屏（或投屏校验失败）时由 {@link DLNACastManager#clearCasting()} 调 {@link #stop()} 释放。
 *
 * <p>通知栏带一个"停止投屏"动作，不用再回到 App 里操作。
 */
public class CastKeepAliveService extends Service {

    private static final String TAG = "echo-cast-keepalive";
    private static final String CHANNEL_ID = "cast_keep_alive";
    private static final int NOTIFICATION_ID = 1002;
    private static final String EXTRA_TITLE = "cast_title";
    private static final String ACTION_STOP = "com.github.tvbox.osc.cast.STOP";

    /** 是否处于"投屏保活"状态 */
    private static volatile boolean running;
    private static CastKeepAliveService instance;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private String castTitle = "";

    public static boolean isRunning() {
        return running;
    }

    /**
     * 投屏成功时调用（此刻 App 在前台，不受"后台启动前台服务"限制）：
     * 常驻通知 + 持有 WiFi/CPU 锁，保证 App 退到后台后仍能给电视供流。
     */
    public static void start(String title) {
        CastKeepAliveService service = instance;
        if (service != null) {
            running = true;
            service.castTitle = title == null ? "" : title;
            service.acquireLocks();
            service.updateNotification();
            return;
        }
        Context context = App.getInstance();
        if (context == null) return;
        Intent intent = new Intent(context, CastKeepAliveService.class);
        if (!TextUtils.isEmpty(title)) intent.putExtra(EXTRA_TITLE, title);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Throwable th) {
            //Android 12+ 会拒绝"后台启动前台服务"，部分 ROM 也会拦：
            //服务起不来就等于后台没人给电视供流，必须让用户能查到
            running = false;
            LOG.e(TAG + " start failed: " + th.getMessage());
            ErrorLogger.record(ErrorLogger.TYPE_PLAY, "投屏保活服务启动失败：" + th.getMessage());
        }
    }

    /** 停止投屏时调用：释放锁并退出前台状态 */
    public static void stop() {
        running = false;
        CastKeepAliveService service = instance;
        if (service != null) {
            service.shutdown();
            return;
        }
        Context context = App.getInstance();
        if (context == null) return;
        try {
            context.stopService(new Intent(context, CastKeepAliveService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            //通知里的"停止投屏"：退出投屏状态(会再回调一次 stop())，同时立刻收掉通知
            running = false;
            DLNACastManager.get().stopCast(null);
            shutdown();
            return START_NOT_STICKY;
        }
        if (intent != null) {
            String title = intent.getStringExtra(EXTRA_TITLE);
            if (!TextUtils.isEmpty(title)) castTitle = title;
        }
        acquireLocks();
        try {
            startForeground(NOTIFICATION_ID, buildNotification());
            running = true;
        } catch (Throwable th) {
            running = false;
            LOG.e(TAG + " startForeground failed: " + th.getMessage());
            ErrorLogger.record(ErrorLogger.TYPE_PLAY, "投屏保活通知启动失败：" + th.getMessage());
        }
        LOG.i(TAG + " started: " + castTitle);
        return START_NOT_STICKY;
    }

    private void shutdown() {
        releaseLocks();
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        releaseLocks();
        instance = null;
        running = false;
        LOG.i(TAG + " destroyed");
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void acquireLocks() {
        try {
            if (wakeLock == null) {
                PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
                if (powerManager != null) {
                    wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TVBox:CastKeepAlive");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire();
                LOG.i(TAG + " wake lock acquired");
            }
        } catch (Throwable th) {
            LOG.i(TAG + " wake lock acquire failed: " + th.getMessage());
        }
        try {
            if (wifiLock == null) {
                WifiManager wifiManager = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wifiManager != null) {
                    wifiLock = wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "TVBox:CastKeepAlive");
                    wifiLock.setReferenceCounted(false);
                }
            }
            if (wifiLock != null && !wifiLock.isHeld()) {
                wifiLock.acquire();
                LOG.i(TAG + " wifi lock acquired");
            }
        } catch (Throwable th) {
            LOG.i(TAG + " wifi lock acquire failed: " + th.getMessage());
        }
    }

    private void releaseLocks() {
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
                LOG.i(TAG + " wifi lock released");
            }
        } catch (Throwable th) {
            LOG.i(TAG + " wifi lock release failed: " + th.getMessage());
        } finally {
            wifiLock = null;
        }
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
                LOG.i(TAG + " wake lock released");
            }
        } catch (Throwable th) {
            LOG.i(TAG + " wake lock release failed: " + th.getMessage());
        } finally {
            wakeLock = null;
        }
    }

    private void updateNotification() {
        try {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification());
        } catch (Throwable ignored) {
        }
    }

    private Notification buildNotification() {
        NotificationCompat.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new NotificationCompat.Builder(this, CHANNEL_ID)
                : new NotificationCompat.Builder(this);
        builder.setSmallIcon(R.drawable.app_icon)
                .setContentTitle("正在投屏")
                .setContentText(TextUtils.isEmpty(castTitle) ? "手机端正在为电视提供播放流" : castTitle)
                //把"别清理后台"写进通知：清掉后台就没有人给电视供流了，电视必定卡/停
                .setSubText("请勿清理后台，否则投屏会卡顿")
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(true);
        PendingIntent content = contentIntent();
        if (content != null) builder.setContentIntent(content);
        builder.addAction(0, "停止投屏", stopIntent());
        return builder.build();
    }

    private PendingIntent contentIntent() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
            if (launch == null) return null;
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
            return PendingIntent.getActivity(this, 0, launch, flags);
        } catch (Throwable th) {
            return null;
        }
    }

    private PendingIntent stopIntent() {
        Intent intent = new Intent(this, CastKeepAliveService.class).setAction(ACTION_STOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, ACTION_STOP.hashCode(), intent, flags);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager == null || manager.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "投屏", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("投屏期间保持网络与进程活跃");
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }
}
