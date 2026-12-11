package io.homelab.wristdidi;

import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.List;

/** 在前台并行请求可用的系统位置来源；永远不把旧位置当作当前位置。 */
final class WatchLocation {
    private static final long CACHE_MS = 120000, WAIT_MS = 30000;
    private static final long AUTO_CACHE_MS = 15000, GPS_WAIT_MS = 5000;
    private static final float PREFERRED_ACCURACY = 150f, MAX_ACCURACY = 500f;
    interface Result { void complete(Location fix, String message); }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final LocationManager manager;
    private final Result callback;
    private final boolean preferFreshGps;
    private Location best;
    private long startedNanos;
    private boolean waitingForGps;
    private boolean finished;
    private final LocationListener listener = this::receive;
    private final Runnable timeout = () -> finish(best, "暂未获得位置。可到开阔处重试，或手动选择上车点。");
    private final Runnable settle = () -> {
        if (best != null) finish(best, "");
    };
    private final Runnable gpsWait = () -> {
        waitingForGps = false;
        if (best != null) finish(best, "");
    };

    WatchLocation(Context c, boolean preferFreshGps, Result callback) {
        this.manager = c.getSystemService(LocationManager.class);
        this.preferFreshGps = preferFreshGps;
        this.callback = callback;
    }

    /** LocationManager.isLocationEnabled() 从 Android 9（API 28）才有，8.x 用系统设置判断。 */
    @SuppressWarnings("deprecation")
    private boolean locationEnabled(Context c) {
        if (android.os.Build.VERSION.SDK_INT >= 28) return manager.isLocationEnabled();
        return android.provider.Settings.Secure.getInt(c.getContentResolver(),
                android.provider.Settings.Secure.LOCATION_MODE,
                android.provider.Settings.Secure.LOCATION_MODE_OFF) != android.provider.Settings.Secure.LOCATION_MODE_OFF;
    }

    void start(Context c) {
        if (!locationEnabled(c)) {
            finish(null, "请先打开手表的位置信息");
            return;
        }
        boolean fine = c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED;
        List<String> available = manager.getProviders(true);
        List<String> providers = new ArrayList<>();
        for (String p : new String[]{"fused", LocationManager.NETWORK_PROVIDER,
                LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER}) {
            if (available.contains(p) && (fine || !LocationManager.GPS_PROVIDER.equals(p))) providers.add(p);
        }
        boolean requested = false;
        startedNanos = SystemClock.elapsedRealtimeNanos();
        for (String p : providers) {
            try {
                consider(manager.getLastKnownLocation(p));
                if (!LocationManager.PASSIVE_PROVIDER.equals(p)) {
                    manager.requestLocationUpdates(p, 1000L, 0f, listener, Looper.getMainLooper());
                    requested = true;
                    if (preferFreshGps && LocationManager.GPS_PROVIDER.equals(p)) waitingForGps = true;
                }
            } catch (SecurityException | IllegalArgumentException ignored) { }
        }
        if (best != null && !waitingForGps && (best.getAccuracy() <= PREFERRED_ACCURACY || !requested)) {
            finish(best, "");
        } else if (requested) {
            if (waitingForGps) main.postDelayed(gpsWait, GPS_WAIT_MS);
            else if (best != null) main.postDelayed(settle, 6000);
            main.postDelayed(timeout, WAIT_MS);
        } else {
            finish(null, "手表没有可用的定位来源");
        }
    }

    private void consider(Location fix) {
        if (!usable(fix)) return;
        if (best == null || fix.getAccuracy() < best.getAccuracy() ||
                fix.getAccuracy() == best.getAccuracy() &&
                        fix.getElapsedRealtimeNanos() > best.getElapsedRealtimeNanos()) best = fix;
    }

    private boolean usable(Location fix) {
        float maxAccuracy = preferFreshGps ? PREFERRED_ACCURACY : MAX_ACCURACY;
        if (fix == null || !fix.hasAccuracy() || fix.getAccuracy() <= 0 ||
                fix.getAccuracy() > maxAccuracy) return false;
        long age = SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos();
        long cacheMs = preferFreshGps ? AUTO_CACHE_MS : CACHE_MS;
        return age >= 0 && age <= cacheMs * 1000000L;
    }

    private void receive(Location fix) {
        if (finished) return;
        if (waitingForGps && LocationManager.GPS_PROVIDER.equals(fix.getProvider())
                && fix.getElapsedRealtimeNanos() >= startedNanos && usable(fix)) {
            finish(fix, "");
            return;
        }
        Location old = best;
        consider(fix);
        if (best == null || waitingForGps) return;
        if (best.getAccuracy() <= PREFERRED_ACCURACY) finish(best, "");
        else if (old == null) main.postDelayed(settle, 6000);
    }

    void cancel() {
        if (finished) return;
        finished = true;
        main.removeCallbacksAndMessages(null);
        try { manager.removeUpdates(listener); }
        catch (SecurityException ignored) { }
    }

    private void finish(Location fix, String message) {
        if (finished) return;
        cancel();
        callback.complete(fix, fix == null ? message : "");
    }
}
