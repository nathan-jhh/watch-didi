package io.homelab.wristdidi;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.media.AudioAttributes;
import android.os.Vibrator;
import org.json.JSONObject;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class RideMonitor extends Service {
    static final String UPDATE = "io.homelab.wristdidi.RIDE_UPDATED";
    /** 界面回到前台时请求立即查单；距上次查单不足 MIN_FOREGROUND_GAP 时沿用原计划。 */
    private static final String POLL_NOW = "io.homelab.wristdidi.POLL_NOW";
    private static final String CHANNEL = "production_ride";
    private static final int NOTICE = 3108, FINISHED = 3109;
    private static final long MIN_FOREGROUND_GAP = 20000;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(android.os.Looper.getMainLooper());
    private int previous = -1;
    /** 最近一次收到的启动请求编号；停止时只在没有更新的请求时才真正停止。 */
    private int lastStartId;
    private Notification current;
    private boolean alive, polling;
    private long lastPollAt;

    /** 有进行中行程时启动或唤醒监控；now=true 用于界面回到前台。 */
    static void request(Context c, boolean now) {
        Intent intent = new Intent(c, RideMonitor.class);
        if (now) intent.setAction(POLL_NOW);
        c.startForegroundService(intent);
    }

    @Override public void onCreate() {
        super.onCreate();
        alive = true;
        NotificationChannel channel = new NotificationChannel(CHANNEL, "腕上行程提醒", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        current = notice("正在查询行程", true);
        startForeground(NOTICE, current);
        // 有进行中行程期间不让系统切到低功耗芯片表盘，抬腕即可看到行程（见 SmartModeHold）。
        SmartModeHold.request(true);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // 每次 startForegroundService() 都对应一次 startForeground()，避免与停止撞车时系统判定未进入前台。
        lastStartId = startId;
        startForeground(NOTICE, current);
        String action = intent == null ? null : intent.getAction();
        boolean recent = lastPollAt > 0 && SystemClock.elapsedRealtime() - lastPollAt < MIN_FOREGROUND_GAP;
        // 实测 OPPO 手表息屏后后台查单会暂停（可唤醒闹钟也被降级），
        // 为省电不持唤醒锁，由界面回到前台时发 POLL_NOW 立即补查。
        if (!polling && !(POLL_NOW.equals(action) && recent)) {
            main.removeCallbacks(tick);
            main.post(tick);
        }
        return START_STICKY;
    }

    private Notification notice(String message, boolean ongoing) {
        Intent open = new Intent(this, MainActivity.class).setAction(UPDATE)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pending = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("腕上滴滴打车").setContentText(message).setContentIntent(pending)
                .setOnlyAlertOnce(true).setOngoing(ongoing).setAutoCancel(!ongoing).build();
    }

    private final Runnable tick = this::poll;

    private void schedule(long delay) {
        main.removeCallbacks(tick);
        main.postDelayed(tick, delay);
    }

    private void poll() {
        if (polling || !alive) return;
        polling = true;
        lastPollAt = SystemClock.elapsedRealtime();
        io.execute(() -> {
            try {
                GatewayClient.post(this, "/status", new JSONObject());
                main.post(() -> {
                    polling = false;
                    update(GatewayClient.cachedRide(this));
                });
            } catch (Exception e) {
                main.post(() -> {
                    polling = false;
                    if (!alive) return;
                    broadcast();
                    schedule(Math.max(15000, GatewayClient.queryRetryDelay(this)));
                });
            }
        });
    }

    private void update(JSONObject order) {
        if (!alive) return;
        if (order == null) {
            broadcast();
            stopSelfResult(lastStartId);
            return;
        }
        int status = order.optInt("status", -1);
        int alerted = GatewayClient.prefs(this).getInt(GatewayClient.ALERTED, 0);
        boolean ended = GatewayClient.ended(order);
        if (status != previous && (status == 1 || status == 2) && status > alerted) {
            vibrate(status == 2 ? 420 : 220);
            GatewayClient.prefs(this).edit().putInt(GatewayClient.ALERTED, status).apply();
        } else if (ended && alerted < GatewayClient.ALERTED_END && !order.optBoolean("canceledHere")) {
            // 行程结束或被取消时提醒一次；在手表上主动取消的不再提醒。
            vibrate(160);
            GatewayClient.prefs(this).edit().putInt(GatewayClient.ALERTED, GatewayClient.ALERTED_END).apply();
            String to = order.optString("to");
            getSystemService(NotificationManager.class).notify(FINISHED,
                    notice(order.optString("label") + (to.isEmpty() ? "" : " · 去 " + to), false));
        }
        previous = status;
        String detail = order.optString("label");
        if (!order.optString("plate").isEmpty()) detail += " · " + order.optString("plate");
        if (!ended) {
            current = notice(detail, true);
            getSystemService(NotificationManager.class).notify(NOTICE, current);
        }
        broadcast();
        if (!GatewayClient.active(order)) stopSelfResult(lastStartId);
        else schedule(GatewayClient.confirmingEnd() ? 15000 : status == 2 || status == 4 ? 60000 : 30000);
    }

    private void vibrate(long ms) {
        Vibrator vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        if (vibrator != null && vibrator.hasVibrator())
            vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE),
                    new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).build());
    }

    private void broadcast() {
        sendBroadcast(new Intent(UPDATE).setPackage(getPackageName()), "io.homelab.wristdidi.INTERNAL");
    }

    @Override public void onDestroy() {
        alive = false;
        main.removeCallbacksAndMessages(null);
        io.shutdownNow();
        SmartModeHold.request(false);
        stopForeground(true);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
