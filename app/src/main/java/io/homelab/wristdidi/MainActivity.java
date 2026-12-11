package io.homelab.wristdidi;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.text.InputType;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.WindowManager;
import android.view.Gravity;
import android.widget.Button;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class MainActivity extends Activity {
    private static final String INTERNAL = "io.homelab.wristdidi.INTERNAL";
    private static final int BG = 0xff121315, SURFACE = 0xff24262a, INK = 0xfff5f3ee;
    private static final int MUTED = 0xffc2bfb8, ORANGE = 0xffffab72;
    private static final int ROW_HEIGHT = 40, ROW_GAP = 4;
    private static final int TITLE_SIZE = 16;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService addressLookup = Executors.newSingleThreadExecutor();
    private final String[] keywords = {"", ""};
    private final JSONObject[] places = new JSONObject[2];
    private LinearLayout body;
    private Button backButton, homeRideCard, homeRideEntry;
    private TextView homePickupStatus;
    private boolean locateOnLaunch;
    private Future<?> pickupLookup;
    private boolean checkingPendingRide;
    private long lastPendingCheck;
    private TextView screenTitle;
    private ScrollView scroll;
    /** 全屏层：地图选点铺满整屏时用，盖住标题栏和滚动页。 */
    private android.widget.FrameLayout overlay;
    private EditText keywordField;
    private String localCity = "";
    private Location localFix;
    private Runnable backAction;
    private int generation;
    private JSONObject ride;
    private int screens;
    private boolean showingRide;
    private boolean showingRideAction;
    private boolean showingDriverPosition;
    private boolean checkingDriverPosition;
    private TextView driverPositionText;
    private TextView driverStatusText;
    /** 当前页面上的滴图地图（每页最多一个），换页时释放。 */
    private WatchMap.Frame mapFrame;
    private com.dmap.api.maps.DiMap driverMap;
    private com.dmap.api.maps.model.Marker driverMarker;
    private com.dmap.api.maps.model.LatLng driverPoint;
    /** 全屏接驾页。 */
    private com.dmap.api.maps.model.Marker driverLabel, pickupMarker;
    private TextView pickupLine1, pickupPlate, pickupLine3;
    private View pickupPhone, pickupZoom, pickupFrameButton;
    private boolean manualBrowse, driverStale;
    private int framedState = -1;
    private String driverRoad = "";
    private final android.os.Handler pickupHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable pickupIdle = this::reframePickup;
    /** 地图停下后重新摆放司机标签（上方或下方、是否内移）。 */
    private final Runnable pickupRelabel = this::showDriverOnMap;
    /** 行驶方向记忆：按订单保留上次位置和车头方向，重新进入接驾页时沿用。 */
    private String trackOrder = "";
    private com.dmap.api.maps.model.LatLng trackPoint;
    private float trackHeading = Float.NaN;
    /** 每个订单只在司机接单后自动进入一次接驾页，返回行程页后不再强制跳转。 */
    private String autoPickupShown = "";
    private boolean activityResumed;
    private boolean monitorRequested;
    private boolean mutationPending;
    private WatchLocation locationRequest;
    /** 地图选点「定位中」闪烁动画；离开页面或取消定位时必须停止，否则无限循环、拖住界面。 */
    private android.animation.ObjectAnimator locateBlink;
    private Runnable resumeLocationAfterPermission;
    private Runnable locationPermissionDenied;
    private Runnable locationInterrupted;
    private final BroadcastReceiver rideUpdates = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            refreshRideViews();
            if (showingDriverPosition) refreshDriverPosition();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(BG);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), dp(5), dp(12), dp(3));
        backButton = iconButton("返回", false, this::onBackPressed);
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(dp(30), dp(30));
        backParams.setMarginEnd(dp(6));
        header.addView(backButton, backParams);
        screenTitle = text("", TITLE_SIZE, INK);
        screenTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        screenTitle.setIncludeFontPadding(false);
        screenTitle.setSingleLine(true);
        screenTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(screenTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        page.addView(header, new LinearLayout.LayoutParams(-1, -2));

        scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(12), dp(2), dp(12), dp(5));
        body.setFocusableInTouchMode(true);
        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.addView(page, new android.widget.FrameLayout.LayoutParams(-1, -1));
        overlay = new android.widget.FrameLayout(this);
        overlay.setBackgroundColor(BG);
        overlay.setVisibility(View.GONE);
        root.addView(overlay, new android.widget.FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        registerReceiver(rideUpdates, new IntentFilter(RideMonitor.UPDATE), INTERNAL, null);
        if (RideMonitor.UPDATE.equals(getIntent().getAction())) status();
        else {
            locateOnLaunch = state == null && SecretStore.configured(this);
            home("");
        }
        handlePickupDemo(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (!mutationPending && RideMonitor.UPDATE.equals(intent.getAction())) status();
        handlePickupDemo(intent);
    }

    /**
     * 接驾页演示（仅调试版有效，正式版忽略）：用 adb 传入行程状态、车型、车牌和司机坐标，
     * 不发网络请求，用于在没有真实行程时验证接驾页和车头朝向。例如：
     * adb shell am start -n io.homelab.wristdidi/.MainActivity -a io.homelab.wristdidi.PICKUP_DEMO \
     *   --es status 1 --es dlat 39.9087 --es dlng 116.3975 --es plat 39.9090 --es plng 116.3980
     */
    private JSONObject demoRide;

    private void handlePickupDemo(Intent intent) {
        if (intent == null || !"io.homelab.wristdidi.PICKUP_DEMO".equals(intent.getAction())) return;
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return;
        try {
            JSONObject r = new JSONObject().put("id", "demo")
                    .put("status", Integer.parseInt(extra(intent, "status", "1")))
                    .put("label", "司机已接单").put("plate", extra(intent, "plate", "A·12345"))
                    .put("car", extra(intent, "car", "白色大众朗逸")).put("driver", extra(intent, "driver", "王师傅"))
                    .put("phone", "10000").put("eta", extra(intent, "eta", "3")).put("distance", extra(intent, "distance", "1.2"))
                    .put("from", "演示上车点").put("to", extra(intent, "to", "演示目的地"))
                    .put("fromLat", extra(intent, "plat", "")).put("fromLng", extra(intent, "plng", ""));
            demoRide = r;
            ride = r;
            com.dmap.api.maps.model.LatLng p = WatchMap.point(extra(intent, "dlat", ""), extra(intent, "dlng", ""));
            if (p != null) {
                trackDriver("demo", p, intent.getStringExtra("dir"));
                driverPoint = p;
                driverRoad = extra(intent, "road", "");
                driverStale = "1".equals(intent.getStringExtra("stale"));
            }
            autoPickupShown = "demo";
            if (pickupLine1 == null) driverLocation();
            else {
                updatePickupCard();
                showDriverOnMap();
                frameCamera();
            }
        } catch (Exception e) {
            android.util.Log.w("PickupDemo", e);
        }
    }

    private static String extra(Intent intent, String key, String fallback) {
        String v = intent.getStringExtra(key);
        return v == null ? fallback : v;
    }

    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private GradientDrawable tile(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(12));
        return d;
    }

    private TextView text(CharSequence value, float size, int color) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        return v;
    }

    private void add(View v, int space) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = dp(space);
        body.addView(v, p);
    }

    private void begin(String title) {
        begin(title, () -> home(""));
    }

    private void releaseMap() {
        stopLocateBlink();
        if (mapFrame == null) return;
        try {
            if (activityResumed) mapFrame.map.onPause();
            mapFrame.map.onStop();
            mapFrame.map.onDestroy();
        } catch (RuntimeException e) { android.util.Log.w("WatchMap", "release", e); }
        mapFrame = null;
        driverMap = null;
        driverMarker = null;
        driverPoint = null;
        driverLabel = pickupMarker = null;
        pickupLine1 = pickupPlate = pickupLine3 = null;
        pickupPhone = pickupZoom = pickupFrameButton = null;
        manualBrowse = false;
        framedState = -1;
        pickupHandler.removeCallbacks(pickupIdle);
        pickupHandler.removeCallbacks(pickupRelabel);
    }

    /** 初始化 SDK 并新建地图；失败时在页面上写原因并返回 null。加入布局后调用 startMap。 */
    private WatchMap.Frame createMap(boolean interactive) {
        try { WatchMap.init(this); }
        catch (Exception e) {
            add(text(e instanceof GatewayClient.Rejected ? e.getMessage() : "地图暂不可用", 13, ORANGE), 4);
            return null;
        }
        releaseMap();
        mapFrame = new WatchMap.Frame(this, interactive);
        return mapFrame;
    }

    private void startMap(WatchMap.Frame frame) {
        frame.map.onStart();
        if (activityResumed) frame.map.onResume();
    }

    private static void plainMap(com.dmap.api.maps.DiMap map) {
        com.dmap.api.maps.UiSettings ui = map.getUiSettings();
        ui.setZoomControlsEnabled(false);
        ui.setCompassEnabled(false);
        ui.setTiltEnabled(false);
        ui.setRotateGesturesEnabled(false);
        ui.setScaleAndLogoMode(com.dmap.api.maps.UiSettings.SHOW_LOGO_ONLY);
    }

    private void begin(String title, Runnable onBack) {
        releaseMap();
        overlay.removeAllViews();
        overlay.setVisibility(View.GONE);
        if (homePickupStatus != null) {
            stopHomePickup();
            homePickupStatus = null;
        }
        showingRide = showingRideAction = showingDriverPosition = false;
        driverPositionText = driverStatusText = null;
        homeRideCard = homeRideEntry = null;
        backAction = onBack;
        backButton.setVisibility(onBack == null ? View.GONE : View.VISIBLE);
        screenTitle.setText(title);
        final int screen = ++screens;
        body.removeAllViews();
        scroll.scrollTo(0, 0);
        scroll.post(() -> { if (screen == screens) scroll.scrollTo(0, 0); });
    }

    private Button iconButton(String label, boolean location, Runnable onClick) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setStrokeWidth(dp(2));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(location ? ORANGE : INK);
        Button button = new Button(this) {
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                float x = getWidth() / 2f;
                float y = getHeight() / 2f;
                if (location) {
                    paint.setStyle(Paint.Style.STROKE);
                    canvas.drawCircle(x, y, dp(7), paint);
                    canvas.drawLine(x - dp(10), y, x - dp(7), y, paint);
                    canvas.drawLine(x + dp(7), y, x + dp(10), y, paint);
                    canvas.drawLine(x, y - dp(10), x, y - dp(7), paint);
                    canvas.drawLine(x, y + dp(7), x, y + dp(10), paint);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(x, y, dp(2), paint);
                } else {
                    canvas.drawLine(x - dp(4), y, x + dp(5), y, paint);
                    canvas.drawLine(x - dp(4), y, x, y - dp(4), paint);
                    canvas.drawLine(x - dp(4), y, x, y + dp(4), paint);
                }
            }
        };
        button.setContentDescription(label);
        button.setPadding(0, 0, 0, 0);
        button.setStateListAnimator(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x55ffffff), tile(SURFACE), null));
        button.setOnClickListener(ignored -> onClick.run());
        return button;
    }

    private void action(CharSequence label, boolean primary, boolean enabled, Runnable onClick) {
        add(actionButton(label, primary, enabled, onClick), ROW_GAP);
    }

    private void largeAction(String label, boolean primary, boolean enabled, Runnable onClick) {
        Button button = actionButton(label, primary, enabled, onClick);
        button.setTextSize(16);
        add(button, ROW_GAP);
    }

    private Button actionButton(CharSequence label, boolean primary, boolean enabled, Runnable onClick) {
        Button v = new Button(this);
        v.setText(label);
        v.setAllCaps(false);
        v.setTextSize(14);
        v.setTextColor(primary && enabled ? Color.BLACK : enabled ? INK : MUTED);
        v.setPadding(dp(9), dp(5), dp(9), dp(5));
        v.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        v.setIncludeFontPadding(false);
        v.setMinimumHeight(dp(ROW_HEIGHT));
        v.setMinHeight(dp(ROW_HEIGHT));
        v.setMinimumWidth(0);
        v.setStateListAnimator(null);
        v.setBackground(tile(primary && enabled ? ORANGE : SURFACE));
        v.setEnabled(enabled);
        if (enabled) {
            v.setFocusable(true);
            v.setOnClickListener(ignored -> onClick.run());
        }
        return v;
    }

    private void home(String message) {
        begin("腕上滴滴打车", null);
        if (!message.isEmpty()) add(text(message, 14, ORANGE), 4);
        if (!SecretStore.configured(this)) {
            largeAction("设置滴滴连接", true, true, () -> network(""));
            add(text("手表直接连接滴滴，只需配置一次。", 14, MUTED), 5);
            largeAction("常用目的地", false, true, () -> favorites(() -> home("")));
            return;
        }
        homeRideCard = actionButton("", false, true, this::openCurrentRide);
        homeRideCard.setTextSize(16);
        homeRideCard.setTextColor(ORANGE);
        add(homeRideCard, ROW_GAP);
        LinearLayout pickup = new LinearLayout(this);
        pickup.setGravity(Gravity.TOP);
        pickup.setBaselineAligned(false);
        Button choose = actionButton("选择上车点", false, true, () -> pickupChoices(""));
        choose.setTextSize(16);
        if (places[0] != null) {
            String caption = "上车点";
            String title = caption + " · " + places[0].optString("name");
            choose.setText(highlightCaption(pickupLabel(title, places[0]), caption));
        }
        LinearLayout.LayoutParams chooseParams = new LinearLayout.LayoutParams(0, -2, 1f);
        chooseParams.setMarginEnd(dp(ROW_GAP));
        pickup.addView(choose, chooseParams);
        pickup.addView(iconButton("定位并填写上车点", true, this::fillHomePickup),
                new LinearLayout.LayoutParams(dp(ROW_HEIGHT), dp(ROW_HEIGHT)));
        LinearLayout.LayoutParams pickupParams = new LinearLayout.LayoutParams(-1, -2);
        pickupParams.bottomMargin = dp(ROW_GAP);
        body.addView(pickup, pickupParams);
        homePickupStatus = text("", 13, ORANGE);
        homePickupStatus.setVisibility(View.GONE);
        add(homePickupStatus, ROW_GAP);
        largeAction(places[1] == null ? "选择目的地" : "目的地 · " + places[1].optString("name"),
                true, true, () -> editDestination(""));
        if (places[0] != null && places[1] != null)
            largeAction("查看车型与价格", false, true, this::quote);
        homeRideEntry = actionButton("我的行程", false, true, this::status);
        homeRideEntry.setTextSize(16);
        add(homeRideEntry, ROW_GAP);
        addQuickPlaces();
        largeAction("设置", false, true, this::settings);
        refreshCachedRide();
        updateHomeRideCard();
        checkPendingRide();
    }

    /** 回家、去公司等快捷目的地横排显示，一行放两个。 */
    private void addQuickPlaces() {
        List<FavoritePlaces.Item> quick = new ArrayList<>();
        for (FavoritePlaces.Item item : FavoritePlaces.list(this))
            if (item.saved() && item.builtIn) quick.add(item);
        for (int i = 0; i < quick.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setBaselineAligned(false);
            for (int j = i; j < Math.min(i + 2, quick.size()); j++) {
                FavoritePlaces.Item item = quick.get(j);
                Button chip = actionButton(item.label, false, true, () -> useFavorite(item));
                chip.setTextSize(16);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1f);
                if (j == i && i + 1 < quick.size()) params.setMarginEnd(dp(ROW_GAP));
                row.addView(chip, params);
            }
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
            rowParams.bottomMargin = dp(ROW_GAP);
            body.addView(row, rowParams);
        }
    }

    private static CharSequence placeLabel(String label, JSONObject place) {
        String name = place.optString("name"), address = place.optString("address");
        String line = label + " · " + name + (address.isEmpty() || address.equals(name) ? "" : "\n" + address);
        return highlightCaption(line, label);
    }

    private static CharSequence highlightCaption(CharSequence text, String caption) {
        SpannableString label = new SpannableString(text);
        label.setSpan(new ForegroundColorSpan(ORANGE), 0, caption.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return label;
    }

    private CharSequence pickupLabel(String title, JSONObject place) {
        String address = place.optString("address");
        if (address.isEmpty() || address.equals(place.optString("name"))) return title;
        SpannableString label = new SpannableString(title + "\n" + address);
        label.setSpan(new android.text.style.RelativeSizeSpan(0.75f), title.length() + 1, label.length(), 0);
        label.setSpan(new ForegroundColorSpan(MUTED), title.length() + 1, label.length(), 0);
        return label;
    }

    /** 行程结束后首页继续显示 30 分钟，避免状态卡直接消失让人以为没刷新。 */
    private static final long ENDED_CARD_MS = 30 * 60000;

    private boolean recentlyEnded(JSONObject order) {
        long endedAt = order == null ? 0 : order.optLong("endedAt");
        return GatewayClient.ended(order) && endedAt > 0 && !order.optBoolean("canceledHere")
                && System.currentTimeMillis() - endedAt < ENDED_CARD_MS;
    }

    private static String syncTime(JSONObject order) {
        long at = order == null ? 0 : order.optLong("syncedAt");
        return at <= 0 ? "" : new java.text.SimpleDateFormat("HH:mm", Locale.ROOT).format(new java.util.Date(at));
    }

    private void updateHomeRideCard() {
        if (homeRideCard == null || homeRideEntry == null) return;
        boolean ended = recentlyEnded(ride);
        boolean visible = ride != null && (GatewayClient.active(ride) || ride.optInt("status") == -1 || ended);
        homeRideCard.setVisibility(visible ? View.VISIBLE : View.GONE);
        homeRideEntry.setVisibility(visible ? View.GONE : View.VISIBLE);
        if (!visible) return;
        homeRideCard.setTextColor(ended ? INK : ORANGE);
        if (ended) {
            String to = ride.optString("to");
            homeRideCard.setText(ride.optString("label") + "\n" + (to.isEmpty() ? "" : "去 " + to + " · ") + "点此查看");
            return;
        }
        String detail = ride.optString("plate");
        String eta = ride.optString("eta");
        if (!eta.isEmpty()) detail += (detail.isEmpty() ? "" : " · ") + "约 " + eta + " 分钟";
        if (detail.isEmpty() && !ride.optString("to").isEmpty()) detail = "去 " + ride.optString("to");
        String label = "当前行程 · " + ride.optString("label");
        if (GatewayClient.rideSyncFailed()) label += "\n状态暂未同步";
        homeRideCard.setText(label + (detail.isEmpty() ? "" : "\n" + detail));
    }

    private void openCurrentRide() {
        if (ride == null || ride.optInt("status") == -1) { status(); return; }
        renderRide("");
    }

    private void refreshRideViews() {
        JSONObject previous = ride;
        refreshCachedRide();
        updateHomeRideCard();
        if (maybeAutoPickup()) return;
        if (showingRide) {
            if (ride != null || previous != null) renderRide("");
        } else if (showingRideAction && (!GatewayClient.active(ride) ||
                previous == null || !previous.optString("id").equals(ride.optString("id")))) {
            renderRide("");
        } else if (showingDriverPosition && ride != null) {
            if (driverStatusText != null) driverStatusText.setText(driverStatus());
            if (pickupLine1 != null) {
                updatePickupCard();
                if (ride.optInt("status") != framedState) {
                    showDriverOnMap();
                    frameCamera();
                }
            }
        }
    }

    private void refreshCachedRide() {
        if (demoRide != null) { ride = demoRide; return; }
        ride = GatewayClient.cachedRide(this);
        if (GatewayClient.active(ride) && !monitorRequested) {
            RideMonitor.request(this, false);
            monitorRequested = true;
        } else if (!GatewayClient.active(ride) && monitorRequested) {
            stopService(new Intent(this, RideMonitor.class));
            monitorRequested = false;
        }
    }

    private void checkPendingRide() {
        if (ride == null || ride.optInt("status") != -1 || checkingPendingRide ||
                !SecretStore.configured(this) || GatewayClient.queryRetryDelay(this) > 0) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (lastPendingCheck > 0 && now-lastPendingCheck < 30000) return;
        checkingPendingRide = true;
        lastPendingCheck = now;
        io.execute(() -> {
            try { post("/status", new JSONObject().put("discover", true)); }
            catch (Exception ignored) { /* The manual status screen reports connection errors. */ }
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                checkingPendingRide = false;
                refreshRideViews();
            });
        });
    }

    @Override protected void onPause() {
        activityResumed = false;
        if (mapFrame != null) mapFrame.map.onPause();
        super.onPause();
    }

    @Override protected void onStart() {
        super.onStart();
        if (mapFrame != null) mapFrame.map.onStart();
    }

    @Override protected void onResume() {
        super.onResume();
        activityResumed = true;
        if (mapFrame != null) mapFrame.map.onResume();
        refreshRideViews();
        // 回到前台时让监控立即查单：息屏期间监控可能被系统推迟或回收，只读缓存会停在旧状态。
        if (GatewayClient.active(ride) && SecretStore.configured(this)) {
            RideMonitor.request(this, true);
            monitorRequested = true;
        }
        checkPendingRide();
        if (locateOnLaunch) {
            locateOnLaunch = false;
            fillHomePickup();
        }
    }

    private void settings() {
        begin("设置");
        action("滴图地图 Key" + (SecretStore.mapConfigured(this) ? " · 已设置" : " · 未设置"), false, true,
                () -> mapKey(""));
        action("常用目的地", false, true, () -> favorites(this::settings));
        action("滴滴连接", false, true, () -> network(""));
    }

    /** 滴图地图 Key：加密保存在手表上，用于接驾地图和地图选点。 */
    private void mapKey(String message) {
        begin("滴图地图", this::settings);
        if (!message.isEmpty()) add(text(message, 13, ORANGE), 4);
        boolean saved = SecretStore.mapConfigured(this);
        add(text(saved ? "已设置，可在下方更换" : "用于接驾地图和地图选点", 13, MUTED), 4);
        add(text("地图 Key 很长，建议在电脑上运行 scripts/set-keys.sh 写入", 11, MUTED), 4);
        mapPrivacy();
        EditText key = entry("", saved ? "新的地图 Key" : "滴图控制台的 Key", 2048);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD |
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        add(key, 4);
        action("保存", true, true, () -> {
            String value = key.getText().toString().trim();
            if (!SecretStore.validMapKey(value)) { key.setError("请输入完整的地图 Key"); return; }
            try {
                SecretStore.saveMap(this, value);
            } catch (Exception e) {
                mapKey("暂时无法保存，请重试");
                return;
            }
            settings();
            Toast.makeText(this, "地图 Key 已保存", Toast.LENGTH_SHORT).show();
        });
        body.requestFocus();
    }

    /** 滴图隐私说明与同意开关：同意前不初始化地图 SDK，其余打车功能不受影响。 */
    private void mapPrivacy() {
        add(text("隐私说明", 13, INK), 2);
        add(text("地图由滴滴地图（滴图）SDK 提供。启用后，SDK 会在手表上收集位置、设备型号与系统版本、"
                + "网络类型、Wi-Fi 与基站信息、IP 地址等，用于显示地图，按《滴滴地图隐私政策》处理。"
                + "政策全文见 lbs.xiaojukeji.com 合规中心，或本项目 PRIVACY.md。", 11, MUTED), 4);
        if (WatchMap.privacyAgreed(this)) {
            add(text("已同意，可使用地图选点和接驾地图", 11, MUTED), 4);
            action("撤回同意并停用地图", false, true, () -> {
                releaseMap();
                WatchMap.setPrivacyAgreed(this, false);
                mapKey("已停用地图");
            });
        } else {
            action("同意并启用地图", true, true, () -> {
                WatchMap.setPrivacyAgreed(this, true);
                mapKey("已同意，地图已启用");
            });
        }
    }

    private EditText entry(String value, String hint, int max) {
        EditText v = new EditText(this);
        v.setSingleLine(true);
        v.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        v.setTextSize(14);
        v.setTextColor(INK);
        v.setHintTextColor(MUTED);
        v.setPadding(dp(8), 0, dp(8), 0);
        v.setMinHeight(dp(ROW_HEIGHT));
        v.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        v.setBackground(tile(SURFACE));
        v.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        v.setText(value);
        v.setHint(hint);
        return v;
    }

    private void pickupChoices(String message) {
        begin("选择上车点");
        if (!message.isEmpty()) add(text(message, 13, ORANGE), 4);
        Runnable choices = () -> pickupChoices("");
        action("使用手表定位", false, true, () -> locate(choices));
        if (SecretStore.mapConfigured(this)) action("在地图上选点", false, true, () -> mapPicker(choices));
        action("手动搜索上车点", false, true, () -> openPickupSearch(choices));
        addFrequentPickups(choices, this::pickupChoices);
    }

    /** 地图选点：起点用已选上车点或手表定位，没有时先定位。 */
    private void mapPicker(Runnable parent) {
        if (!SecretStore.mapConfigured(this)) { mapKey("请先填写滴图地图 Key，再用地图选点"); return; }
        if (!WatchMap.privacyAgreed(this)) { mapKey("使用地图前，请先阅读并同意下方隐私说明"); return; }
        com.dmap.api.maps.model.LatLng start = places[0] == null ? null
                : WatchMap.point(places[0].optString("lat"), places[0].optString("lng"));
        if (start == null && localFix != null) {
            MapCoordinate point = MapCoordinate.fromLocation(localFix);
            start = new com.dmap.api.maps.model.LatLng(point.lat, point.lng);
        }
        if (start != null) { showMapPicker(start, parent, ""); return; }
        // 定位失败时从常用上车点起步：地图选点正是定位不准时最需要的（室内常见）。
        com.dmap.api.maps.model.LatLng fallback = frequentPickupPoint();
        withLocationPermission(() -> {
            hideKeyboard();
            begin("正在定位…", parent);
            route("正在获取手表位置，用于打开地图。");
            requestPosition((fix, error) -> {
                if (fix != null) {
                    localFix = fix;
                    mapPicker(parent);
                } else if (fallback != null) showMapPicker(fallback, parent, "未定位，已从常用上车点开始");
                else pickupChoices(error);
            }, () -> pickupChoices("定位已暂停，可以重新定位或手选地点"));
        }, () -> {
            if (fallback != null) showMapPicker(fallback, parent, "定位未授权，已从常用点开始");
            else pickupChoices("定位未授权，仍可手选地点");
        });
    }

    private com.dmap.api.maps.model.LatLng frequentPickupPoint() {
        JSONArray saved = FrequentPickups.list(this);
        for (int i = 0; i < saved.length(); i++) {
            JSONObject place = saved.optJSONObject(i);
            com.dmap.api.maps.model.LatLng point = place == null ? null
                    : WatchMap.point(place.optString("lat"), place.optString("lng"));
            if (point != null) return point;
        }
        return null;
    }

    private int pinRequest;

    /** 浮在地图上的深色半透明圆钮或胶囊。 */
    private GradientDrawable floatShape(float radiusDp, int stroke) {
        GradientDrawable d = new GradientDrawable();
        // 半透明 55%，少挡地图。
        d.setColor(0x8c121315);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(dp(1.5f), stroke);
        return d;
    }

    private View floatButton(int kind, String label, Runnable onClick) {
        WatchMap.Icon icon = new WatchMap.Icon(this, kind, INK);
        icon.setBackground(floatShape(16, 0));
        icon.setContentDescription(label);
        icon.setClickable(true);
        icon.setOnClickListener(v -> onClick.run());
        return icon;
    }

    private static android.widget.FrameLayout.LayoutParams at(int w, int h, int gravity, int x, int y) {
        android.widget.FrameLayout.LayoutParams p = new android.widget.FrameLayout.LayoutParams(w, h, gravity);
        if ((gravity & Gravity.END) == Gravity.END) p.rightMargin = x; else p.leftMargin = x;
        if ((gravity & Gravity.BOTTOM) == Gravity.BOTTOM) p.bottomMargin = y; else p.topMargin = y;
        return p;
    }

    private void tick() {
        android.os.Vibrator vibrator = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
        if (vibrator == null || !vibrator.hasVibrator()) return;
        vibrator.vibrate(android.os.VibrationEffect.createOneShot(18, 120));
    }

    /**
     * 全屏地图选点：
     * 地图铺满全屏，左上返回，右上缩放与定位；底部橙色大按钮写识别出的地点名，点按即用作上车点。
     * 拖动时按钮变灰防误点；识别完成轻震。只保留拖动选点（不支持点地图移针、手势缩放）。
     */
    private void showMapPicker(com.dmap.api.maps.model.LatLng start, Runnable parent, String notice) {
        begin("地图选点", parent);
        WatchMap.Frame frame = createMap(true);
        if (frame == null) { action("返回", false, true, parent); return; }
        overlay.addView(frame, new android.widget.FrameLayout.LayoutParams(-1, -1));
        overlay.setVisibility(View.VISIBLE);
        startMap(frame);
        // 右上缩放与定位按钮 36dp（兼顾点按和遮挡），左上返回保持 32dp。
        int edge = dp(7), size = dp(32), big = dp(36), cardGap = dp(6), cardHeight = dp(60);
        WatchMap.Pin pin = new WatchMap.Pin(this, ORANGE, BG);
        overlay.addView(pin, new android.widget.FrameLayout.LayoutParams(-1, -1));
        overlay.addView(floatButton(WatchMap.BACK, "返回", this::onBackPressed),
                at(size, size, Gravity.TOP | Gravity.START, edge, edge));
        LinearLayout zoom = new LinearLayout(this);
        zoom.setOrientation(LinearLayout.VERTICAL);
        zoom.setBackground(floatShape(18, 0));
        WatchMap.Icon plus = new WatchMap.Icon(this, WatchMap.PLUS, INK), minus = new WatchMap.Icon(this, WatchMap.MINUS, INK);
        plus.scale = minus.scale = 1.15f;
        plus.setContentDescription("放大");
        minus.setContentDescription("缩小");
        View divider = new View(this);
        divider.setBackgroundColor(0x40f5f3ee);
        zoom.addView(plus, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.5f)));
        line.leftMargin = line.rightMargin = dp(7);
        zoom.addView(divider, line);
        zoom.addView(minus, new LinearLayout.LayoutParams(-1, 0, 1f));
        overlay.addView(zoom, at(big, 2 * big, Gravity.TOP | Gravity.END, edge, edge));
        // 定位图标用颜色表示状态（防呆，不弹提示）：橙色＝地图已在手表位置；
        // 白色＝已偏离，点按回到手表位置；灰色＝还没有定位，点按开始定位；定位中灰色缓慢闪烁。
        WatchMap.Icon locate = new WatchMap.Icon(this, WatchMap.LOCATE, notice.isEmpty() ? INK : MUTED);
        locate.scale = 1.15f;
        locate.setContentDescription("回到手表位置");
        locate.setBackground(floatShape(18, 0));
        overlay.addView(locate, at(big, big, Gravity.TOP | Gravity.END, edge, edge + 2 * big + dp(6)));
        // 未定位不再显示提示条（会与定位图标重叠）：灰色定位图标已表示未定位，
        // 地图停在常用上车点、底部按钮写着它的名字，用户能看出起点。
        // 识别失败时点按底部按钮重试（retry 在地图就绪后设置）。
        Runnable[] retry = { null };
        boolean[] failed = { false };
        // 底部大按钮：地点名 + 「点按在这里上车」 + 右侧确认圆钮。
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(11), 0, dp(8), 0);
        GradientDrawable cardShape = new GradientDrawable();
        cardShape.setCornerRadius(dp(15));
        card.setBackground(cardShape);
        LinearLayout lines = new LinearLayout(this);
        lines.setOrientation(LinearLayout.VERTICAL);
        TextView title = text("", 15.5f, INK), sub = text("", 10.5f, MUTED);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        for (TextView t : new TextView[] { title, sub }) {
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setIncludeFontPadding(false);
        }
        lines.addView(title);
        LinearLayout.LayoutParams subParams = new LinearLayout.LayoutParams(-2, -2);
        subParams.topMargin = dp(3);
        lines.addView(sub, subParams);
        card.addView(lines, new LinearLayout.LayoutParams(0, -2, 1f));
        WatchMap.Icon check = new WatchMap.Icon(this, WatchMap.CHECK, ORANGE);
        GradientDrawable checkShape = new GradientDrawable();
        checkShape.setShape(GradientDrawable.OVAL);
        check.setBackground(checkShape);
        LinearLayout.LayoutParams checkParams = new LinearLayout.LayoutParams(dp(30), dp(30));
        checkParams.leftMargin = dp(6);
        card.addView(check, checkParams);
        android.widget.FrameLayout.LayoutParams cardParams = at(-1, cardHeight, Gravity.BOTTOM | Gravity.START, cardGap, cardGap);
        cardParams.rightMargin = cardGap;
        overlay.addView(card, cardParams);
        JSONObject[] chosen = new JSONObject[1];
        // 按钮状态：已识别为橙色可点；拖动、识别中、失败为灰色，点了也不会提交。
        java.util.function.BiConsumer<String, String> grey = (head, detail) -> {
            chosen[0] = null;
            failed[0] = false;
            cardShape.setColor(0xff2b2d31);
            checkShape.setColor(0);
            checkShape.setStroke(dp(1.5f), 0xff4a4c52);
            check.setVisibility(View.VISIBLE);
            check.setKind(WatchMap.CHECK);
            check.setColor(0);
            title.setTextColor(MUTED);
            sub.setTextColor(0xffa9a59d);
            title.setTextSize(15.5f);
            title.setSingleLine(true);
            title.setText(head);
            sub.setText(detail);
            card.setContentDescription(head);
        };
        java.util.function.Consumer<JSONObject> ready = place -> {
            chosen[0] = place;
            cardShape.setColor(ORANGE);
            checkShape.setColor(BG);
            checkShape.setStroke(0, 0);
            check.setKind(WatchMap.CHECK);
            check.setColor(ORANGE);
            title.setTextColor(0xff1d120a);
            sub.setTextColor(0xff4a2c16);
            String name = place.optString("name");
            // 长地名缩小一号、最多两行，尽量完整显示（长名称一行只能显示约 6 个字）。
            boolean longName = name.length() > 7;
            title.setTextSize(longName ? 13 : 15.5f);
            title.setSingleLine(!longName);
            title.setMaxLines(longName ? 2 : 1);
            title.setText(name);
            sub.setText("点按在这里上车");
            card.setContentDescription("在这里上车：" + name);
        };
        grey.accept("正在识别位置…", "针尖所指即上车点");
        card.setOnClickListener(v -> {
            if (chosen[0] == null) {
                if (failed[0] && retry[0] != null) retry[0].run();
                return;
            }
            if (samePosition(chosen[0], places[1])) grey.accept("和目的地相同", "请把针移到别处");
            else selectPlace(0, chosen[0]);
        });
        android.os.Handler handler = new android.os.Handler(getMainLooper());
        frame.map.getMap(map -> overlay.post(() -> {
            if (mapFrame != frame) return;
            plainMap(map);
            // 地图中心放在底部按钮以上可见区域的正中，针尖画在同一点（布局完成后才有高度）。
            float visible = overlay.getHeight() - cardGap - cardHeight;
            float proportion = overlay.getHeight() > 0 ? visible / 2f / overlay.getHeight() : 0.5f;
            pin.tipY = visible / 2f;
            pin.invalidate();
            map.setMapScreenCenterProportion(0.5f, proportion);
            map.moveCamera(com.dmap.api.maps.model.CameraUpdateFactory.newLatLngZoom(start, 17));
            boolean[] settled = { false };
            // 上次识别的坐标：缩放等不改变针尖位置的镜头变化不再重新识别。
            com.dmap.api.maps.model.LatLng[] resolved = { null };
            boolean[] locating = { false };
            Runnable refreshLocate = () -> {
                if (locating[0]) return;
                if (localFix == null) {
                    locate.setColor(MUTED);
                    locate.setBackground(floatShape(18, 0));
                    locate.setContentDescription("开始定位");
                    return;
                }
                MapCoordinate here = MapCoordinate.fromLocation(localFix);
                android.graphics.Point screen = map.getProjection().toScreenLocation(
                        new com.dmap.api.maps.model.LatLng(here.lat, here.lng));
                boolean centered = screen != null
                        && Math.hypot(screen.x - overlay.getWidth() / 2f, screen.y - pin.tipY) <= dp(4);
                locate.setColor(centered ? ORANGE : INK);
                locate.setBackground(floatShape(18, 0));
                locate.setContentDescription(centered ? "已在手表位置" : "回到手表位置");
            };
            Runnable resolve = () -> {
                if (mapFrame != frame) return;
                refreshLocate.run();
                pin.setLifted(false);
                com.dmap.api.maps.model.LatLng target = map.getProjection().fromScreenLocation(
                        new android.graphics.Point(Math.round(overlay.getWidth() / 2f), Math.round(pin.tipY)));
                if (target == null) target = map.getCameraPosition().target;
                com.dmap.api.maps.model.LatLng point = target;
                resolved[0] = point;
                int request = ++pinRequest;
                grey.accept("正在识别位置…", "针尖所指即上车点");
                io.execute(() -> {
                    JSONObject place = null;
                    String error = "";
                    try {
                        place = post("/pin", new JSONObject().put("lng", point.longitude)
                                .put("lat", point.latitude).put("city", localCity)).getJSONObject("place");
                    } catch (Exception e) {
                        error = e instanceof GatewayClient.Rejected ? e.getMessage() : "暂时无法识别这个位置";
                    }
                    JSONObject found = place;
                    String failure = error;
                    runOnUiThread(() -> {
                        if (request != pinRequest || mapFrame != frame || isDestroyed()) return;
                        settled[0] = true;
                        if (found == null) {
                            // 说清楚是「查地名」失败，不是定位失败；写明真实原因（如滴滴限流），可重试的写明点按重试。
                            String reason = failure.contains("限流") ? "滴滴限流，请稍后重试"
                                    : failure.startsWith("暂时无法识别") ? "网络异常，点按重试" : failure;
                            grey.accept("地点识别失败", reason);
                            failed[0] = true;
                            // 失败时右侧圆钮显示重试箭头（空圈表达不了「点按重查」）。
                            checkShape.setColor(0xff3a3d43);
                            checkShape.setStroke(0, 0);
                            check.setKind(WatchMap.RETRY);
                            check.setColor(INK);
                            return;
                        }
                        ready.accept(found);
                        tick();
                    });
                });
            };
            retry[0] = () -> { handler.removeCallbacks(resolve); handler.post(resolve); };
            // 拖动中按钮变灰，停下 0.7 秒后识别一次，避免频繁调用滴滴接口。
            map.setOnCameraChangeListener(position -> {
                refreshLocate.run();
                if (resolved[0] != null) {
                    // 按屏幕像素比较：上次识别的点仍在针尖 4dp 内，视为位置没变（与缩放级别无关）。
                    android.graphics.Point last = map.getProjection().toScreenLocation(resolved[0]);
                    if (last != null && Math.hypot(last.x - overlay.getWidth() / 2f, last.y - pin.tipY) <= dp(4)) return;
                }
                handler.removeCallbacks(resolve);
                pinRequest++;
                if (settled[0]) {
                    pin.setLifted(true);
                }
                grey.accept("松手后识别位置", "针尖所指即上车点");
                handler.postDelayed(resolve, 700);
            });
            // 只保留拖动选点：不设点地图移针（点加减号时易误触地图），也关掉双击、双指缩放，缩放只用右上按钮。
            map.getUiSettings().setZoomEnabled(false);
            plus.setOnClickListener(v -> map.animateCamera(com.dmap.api.maps.model.CameraUpdateFactory.zoomIn()));
            minus.setOnClickListener(v -> map.animateCamera(com.dmap.api.maps.model.CameraUpdateFactory.zoomOut()));
            locate.setOnClickListener(v -> {
                if (locating[0]) return;
                if (localFix != null) {
                    MapCoordinate here = MapCoordinate.fromLocation(localFix);
                    com.dmap.api.maps.model.LatLng point = new com.dmap.api.maps.model.LatLng(here.lat, here.lng);
                    android.graphics.Point screen = map.getProjection().toScreenLocation(point);
                    // 已在手表位置（图标为橙色）：地图不动，只轻震；上次识别失败时顺带重新识别一次。
                    if (screen != null && Math.hypot(screen.x - overlay.getWidth() / 2f, screen.y - pin.tipY) <= dp(4)) {
                        tick();
                        if (chosen[0] == null && settled[0]) {
                            handler.removeCallbacks(resolve);
                            handler.post(resolve);
                        }
                        return;
                    }
                    map.animateCamera(com.dmap.api.maps.model.CameraUpdateFactory.newLatLng(point));
                    return;
                }
                // 定位中：灰色缓慢闪烁（约 1.2 秒一明一暗），结束后按结果恢复颜色。
                locating[0] = true;
                locate.setColor(MUTED);
                stopLocateBlink();
                android.animation.ObjectAnimator blink = android.animation.ObjectAnimator.ofFloat(locate, "alpha", 1f, 0.45f);
                locateBlink = blink;
                blink.setDuration(1200);
                blink.setRepeatMode(android.animation.ValueAnimator.REVERSE);
                blink.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                blink.start();
                Runnable done = () -> {
                    blink.cancel();
                    if (locateBlink == blink) locateBlink = null;
                    locate.setAlpha(1f);
                    locating[0] = false;
                    refreshLocate.run();
                };
                withLocationPermission(() -> requestPosition((fix, error) -> {
                    done.run();
                    if (mapFrame != frame || isDestroyed() || fix == null) return;
                    localFix = fix;
                    MapCoordinate here = MapCoordinate.fromLocation(fix);
                    map.animateCamera(com.dmap.api.maps.model.CameraUpdateFactory.newLatLng(
                            new com.dmap.api.maps.model.LatLng(here.lat, here.lng)));
                }, done), done);
            });
            handler.postDelayed(resolve, 400);
        }));
    }

    private void openPickupSearch(Runnable parent) {
        keywords[0] = "";
        edit(0, "", parent);
    }

    private void editDestination(String message) {
        edit(1, message, () -> home(""));
    }

    private void edit(int side, String message, Runnable parent) {
        begin(side == 0 ? "搜索上车点" : "选择目的地", parent);
        if (!message.isEmpty()) add(text(message, 13, ORANGE), 4);
        keywordField = entry(keywords[side], side == 0 ? "输入上车点名称" : "小区、地名或车站", 64);
        add(keywordField, ROW_GAP);
        Runnable search = () -> search(side, parent);
        Button searchButton = actionButton("搜索", true, true, search);
        searchButton.setGravity(Gravity.CENTER);
        searchButton.setTextSize(16);
        searchButton.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000), tile(ORANGE), null));
        add(searchButton, ROW_GAP);
        configurePlaceKeyboard(keywordField);
        if (side == 1) addFavoriteChoices();
        body.requestFocus();
    }

    private void showPlaceResults(int side, String message, JSONArray rows, Runnable form, Runnable parent) {
        begin(side == 0 ? "搜索上车点" : "选择目的地", form);
        if (!message.isEmpty()) add(text(message, 13, ORANGE), 4);
        if (side == 0) action("保存为常用上车点", false, true,
                () -> savePickupFromResults(rows, form, parent));
        addPlaceRows(rows, places[1 - side], place -> selectPlace(side, place));
        action("重新搜索", false, true, form);
    }

    private void savePickupFromResults(JSONArray rows, Runnable form, Runnable parent) {
        Runnable results = () -> showPlaceResults(0, "", rows, form, parent);
        begin("选择要保存的上车点", results);
        addPlaceRows(rows, null, place -> run("正在保存上车点…",
                () -> GatewayClient.savePickup(this, place), ignored -> {
                    parent.run();
                    Toast.makeText(this, "已添加常用上车点", Toast.LENGTH_SHORT).show();
                },
                error -> showPlaceResults(0, error, rows, form, parent),
                () -> savePickupFromResults(rows, form, parent)));
    }

    private void addPlaceRows(JSONArray rows, JSONObject excluded, Success choose) {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || samePosition(row, excluded)) continue;
            String address = row.optString("address");
            action(row.optString("name") + (address.isEmpty() ? "" : "\n" + address),
                    false, true, () -> choose.accept(row));
        }
    }

    private void configurePlaceKeyboard(EditText input) {
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI |
                android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        // The watch IME can close its first implicit show while the editor is attaching.
        input.setShowSoftInputOnFocus(false);
        Runnable showKeyboard = () -> {
            if (input.isAttachedToWindow() && input.hasWindowFocus() && input.isFocused())
                getSystemService(InputMethodManager.class).showSoftInput(input, 0);
        };
        input.setOnFocusChangeListener((view, focused) -> {
            input.removeCallbacks(showKeyboard);
            if (focused) input.postDelayed(showKeyboard, 180);
        });
        input.setOnClickListener(view -> {
            input.removeCallbacks(showKeyboard);
            input.postDelayed(showKeyboard, 180);
        });
        // Sogou also sends an editor action when it closes. Only the page button submits.
        input.setOnEditorActionListener((view, id, event) -> true);
    }

    private void enableSearchKey(EditText input, Runnable search) {
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI |
                android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        input.setOnEditorActionListener((v, id, event) -> {
            if (id != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) return false;
            search.run();
            return true;
        });
    }

    private void search(int side, Runnable parent) {
        keywords[side] = keywordField.getText().toString().trim();
        if (keywords[side].isEmpty()) {
            edit(side, side == 0 ? "请输入上车点" : "请输入目的地", parent);
            return;
        }
        Runnable form = () -> edit(side, "", parent);
        Failure failure = error -> edit(side, error, parent);
        searchInCity(keywords[side], routeCity(side), form, failure, result -> {
            JSONArray rows = result.optJSONArray("places");
            if (rows == null || rows.length() == 0) failure.accept("没有匹配的地点");
            else showPlaceResults(side, "", rows, form, parent);
        });
    }

    private String routeCity(int side) {
        if (side == 0) return localCity;
        JSONObject other = places[0];
        if (other != null && !other.optString("city").isEmpty()) return other.optString("city");
        return localCity;
    }

    private void searchInCity(String query, String city, Runnable parent, Failure failure, Success success) {
        if (!city.isEmpty()) {
            Location center = localFix;
            run("正在搜索…", () -> {
                JSONObject args = fields("city", city, "query", query);
                if (center != null) args.put("location", MapCoordinate.fromLocation(center).toString());
                return post("/search", args);
            }, success, failure, parent);
            return;
        }
        withLocationPermission(() -> {
            hideKeyboard();
            begin("正在定位…", parent);
            requestPosition((fix, error) -> {
                if (fix == null) {
                    failure.accept(error);
                    return;
                }
                cityFromLocation(fix, parent, failure,
                        currentCity -> searchInCity(query, currentCity, parent, failure, success));
            }, () -> failure.accept("定位已暂停，请重试"));
        }, () -> failure.accept("请允许定位，以搜索附近的地点"));
    }

    private void cityFromLocation(Location fix, Runnable parent, Failure failure, java.util.function.Consumer<String> success) {
        int current = ++generation;
        begin("正在识别位置…", parent);
        io.execute(() -> {
            try {
                JSONObject locality = post("/locality", MapCoordinate.fromLocation(fix).toJson());
                if (!locality.optString("city").isEmpty()) {
                    runOnUiThread(() -> acceptCity(current, fix, locality.optString("city"), success));
                    return;
                }
            } catch (Exception ignored) { /* Fall back to the watch geocoder. */ }
            android.os.Handler main = new android.os.Handler(getMainLooper());
            Runnable timeout = () -> {
                if (current != generation || isDestroyed()) return;
                generation++;
                failure.accept("暂时无法识别所在城市，请重新定位");
            };
            main.postDelayed(timeout, 8000);
            main.post(() -> {
                if (current != generation || isDestroyed()) return;
                addressLookup.execute(() -> {
                    String city = cityOf(addressFor(fix));
                    main.post(() -> {
                        main.removeCallbacks(timeout);
                        if (current != generation || isDestroyed()) return;
                        if (city.isEmpty()) timeout.run();
                        else acceptCity(current, fix, city, success);
                    });
                });
            });
        });
    }

    private void acceptCity(int current, Location fix, String city, java.util.function.Consumer<String> success) {
        if (current != generation || isDestroyed()) return;
        localFix = fix;
        localCity = city;
        success.accept(city);
    }

    private static String cityOf(Address address) {
        if (address == null) return "";
        String region = address.getAdminArea();
        if ("北京市".equals(region) || "上海市".equals(region) ||
                "天津市".equals(region) || "重庆市".equals(region)) return region;
        String locality = address.getLocality();
        if (locality != null && locality.endsWith("市")) return locality;
        String prefecture = address.getSubAdminArea();
        if (prefecture != null && !prefecture.isEmpty()) return prefecture;
        return locality == null ? "" : locality.trim();
    }

    private void quote() {
        final String from = places[0].optString("id"), to = places[1].optString("id");
        run("正在查报价…", () -> post("/quote", fields("from", from, "to", to)),
            this::showQuote, error -> {
                if (error.startsWith("地点已失效")) places[0] = places[1] = null;
                home(error);
            });
    }

    private static final String LAST_PRODUCTS = "last_products";

    private java.util.Set<String> lastProducts() {
        java.util.Set<String> names = new java.util.HashSet<>();
        try {
            JSONArray saved = new JSONArray(GatewayClient.prefs(this).getString(LAST_PRODUCTS, "[]"));
            for (int i = 0; i < saved.length(); i++) names.add(saved.optString(i));
        } catch (org.json.JSONException ignored) { }
        return names;
    }

    /** 新报价默认勾选上次叫车时选的车型。 */
    private void showQuote(JSONObject result) {
        Map<String,JSONObject> selected = new LinkedHashMap<>();
        java.util.Set<String> last = lastProducts();
        JSONArray rows = result.optJSONArray("products");
        if (rows != null && !result.optString("quote").isEmpty()) for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && !row.optString("option").isEmpty() && last.contains(row.optString("name")))
                selected.put(row.optString("option"), row);
        }
        showQuote(result, selected);
    }

    private void showQuote(JSONObject result, Map<String,JSONObject> selected) {
        begin("车型与价格");
        add(text("可多选 · 预估车费", 12, ORANGE), 3);
        TextView line = text(places[0].optString("name") + " → " + places[1].optString("name"), 13, MUTED);
        line.setMaxLines(1);
        line.setEllipsize(android.text.TextUtils.TruncateAt.END);
        add(line, 4);
        Button next = actionButton("", true, true, () -> {
            if (!selected.isEmpty()) confirmRide(result, selected);
        });
        updateVehicleCount(next, selected.size());
        add(next, ROW_GAP);
        JSONArray products = result.optJSONArray("products");
        // 上次选过的车型排在最前，其余保持滴滴返回的顺序。
        java.util.Set<String> last = lastProducts();
        List<JSONObject> rows = new ArrayList<>();
        if (products != null) {
            for (int i = 0; i < products.length(); i++) {
                JSONObject row = products.optJSONObject(i);
                if (row != null && last.contains(row.optString("name"))) rows.add(row);
            }
            for (int i = 0; i < products.length(); i++) {
                JSONObject row = products.optJSONObject(i);
                if (row != null && !last.contains(row.optString("name"))) rows.add(row);
            }
        }
        if (rows.isEmpty()) add(text("暂无可用车型", 16, MUTED), 6);
        else for (JSONObject row : rows) {
            String option = row.optString("option");
            android.widget.CheckBox item = new android.widget.CheckBox(this);
            item.setText(row.optString("name") + "  " + money(row.optString("price")));
            item.setTextSize(16);
            item.setTextColor(INK);
            item.setButtonTintList(ColorStateList.valueOf(ORANGE));
            item.setMinHeight(dp(ROW_HEIGHT));
            item.setBackground(tile(SURFACE));
            item.setChecked(selected.containsKey(option));
            item.setEnabled(!result.optString("quote").isEmpty() && !option.isEmpty());
            if (!item.isEnabled()) item.setTextColor(MUTED);
            item.setOnCheckedChangeListener((view, checked) -> {
                if (checked) selected.put(option, row);
                else selected.remove(option);
                updateVehicleCount(next, selected.size());
            });
            add(item, ROW_GAP);
        }
        largeAction("刷新报价", false, true, this::quote);
    }

    private void updateVehicleCount(Button button, int count) {
        button.setEnabled(count > 0);
        button.setBackground(tile(count > 0 ? ORANGE : SURFACE));
        button.setTextColor(count > 0 ? Color.BLACK : MUTED);
        button.setText(count == 0 ? "请选择车型" : "下一步 · 已选 " + count + " 种");
    }

    private void route(String value) {
        TextView line = text(value, 12, MUTED);
        line.setMaxLines(3);
        line.setEllipsize(android.text.TextUtils.TruncateAt.END);
        add(line, 5);
    }

    private static String money(String price) {
        String trimmed = price.trim();
        return trimmed.matches("[0-9]+([.][0-9]+)?") ? trimmed + " 元" : trimmed;
    }

    private void confirmRide(JSONObject quoteResult, Map<String,JSONObject> selected) {
        begin("确认叫车", () -> showQuote(quoteResult, selected));
        add(text(placeLabel("上车点", places[0]), 13, INK), 5);
        add(text(placeLabel("目的地", places[1]), 13, INK), 5);
        JSONArray options = new JSONArray(), names = new JSONArray();
        for (JSONObject product : selected.values()) {
            add(text(product.optString("name") + "  " + money(product.optString("price")), 16, INK), 4);
            options.put(product.optString("option"));
            names.put(product.optString("name"));
        }
        add(text("确认后将呼叫所选车型。", 11, ORANGE), 4);
        action("确认下单", true, true, () -> mutate("正在提交…", () -> {
            JSONObject created = post("/create", new JSONObject().put("quote", quoteResult.optString("quote"))
                    .put("options", options).put("confirm", true));
            GatewayClient.prefs(this).edit().putString(LAST_PRODUCTS, names.toString()).apply();
            return created;
        }));
        action("重新询价", false, true, this::quote);
    }

    private void mutate(String label, Job job) {
        if (mutationPending) return;
        mutationPending = true;
        run(label, job, result -> {
            mutationPending = false;
            showRide("");
        }, error -> {
            mutationPending = false;
            refreshCachedRide();
            renderRide(error + "。请先刷新行程。");
        });
    }

    private void status() {
        run("正在查行程…", () -> post("/status", new JSONObject().put("discover", true)),
                result -> showRide(""), error -> {
                    refreshCachedRide();
                    renderRide(error);
                });
    }

    private void showRide(String message) {
        refreshCachedRide();
        renderRide(message);
    }

    private void renderRide(String message) {
        int savedScroll = showingRide ? scroll.getScrollY() : 0;
        begin("我的行程");
        showingRide = true;
        if (message.isEmpty() && maybeAutoPickup()) return;
        if (message.isEmpty() && GatewayClient.active(ride) && GatewayClient.rideSyncFailed())
            message = "状态暂未同步";
        if (!message.isEmpty()) add(text(message, 13, ORANGE), 4);
        if (ride == null) {
            if (message.isEmpty()) add(text("暂无进行中的行程", 14, MUTED), 5);
        } else {
            int state = ride.optInt("status", -1);
            add(text(ride.optString("label"), 17, INK), 4);
            if (!ride.optString("plate").isEmpty())
                add(text(ride.optString("plate"), 22, ORANGE), 3);
            String driver = (ride.optString("driver") + " " + ride.optString("car")).trim();
            if (!driver.isEmpty()) add(text(driver, 13, INK), 4);
            if (!ride.optString("from").isEmpty()) add(text("上车点 · " + ride.optString("from"), 13, MUTED), 4);
            if (!ride.optString("to").isEmpty()) add(text("目的地 · " + ride.optString("to"), 13, MUTED), 4);
            if (state == -1) add(text("请稍后刷新行程确认结果，避免重复叫车。", 13, ORANGE), 4);
            String synced = syncTime(ride);
            if (!synced.isEmpty()) add(text("状态更新于 " + synced, 11, MUTED), 4);
            String eta = ride.optString("eta"), distance = ride.optString("distance");
            if (state >= 1 && state <= 4 && (!eta.isEmpty() || !distance.isEmpty()))
                add(text((eta.isEmpty() ? "" : "约 " + eta + " 分钟  ") +
                        (distance.isEmpty() ? "" : distance + " 公里"), 13, MUTED), 4);
            if (state >= 1 && state <= 4) {
                String mapLabel = mapReady() ? "查看地图" : (state >= 3 ? "实时位置" : "司机位置");
                action(mapLabel, false, true, this::driverLocation);
                String phone = ride.optString("phone");
                if (!phone.isEmpty()) action("联系司机", false, true, () -> contact(phone));
            }
            if (state == 0 || state == 1 || state == 2)
                action("取消订单", false, true, this::confirmCancel);
            if (state >= 0 && !GatewayClient.active(ride)) action("关闭行程", true, true, () ->
                    run("正在关闭行程…", () -> post("/clear", new JSONObject()), result -> {
                        ride = null;
                        home("");
                    }, this::renderRide));
        }
        if (ride == null || GatewayClient.active(ride) || ride.optInt("status") == -1) action("刷新行程", true, true, this::status);
        if (savedScroll > 0) scroll.post(() -> { if (showingRide) scroll.scrollTo(0, savedScroll); });
    }

    private void confirmCancel() {
        begin("取消订单", () -> renderRide(""));
        showingRideAction = true;
        String orderId = ride == null ? "" : ride.optString("id");
        add(text("确定取消这笔行程？", 14, INK), 6);
        if (ride != null) route(ride.optString("from") + " → " + ride.optString("to"));
        action("确认取消", true, true, () -> mutate("正在取消…", () ->
                post("/cancel", new JSONObject().put("order", orderId).put("confirm", true))));
        action("保留订单", false, true, () -> renderRide(""));
    }

    /** 接驾页状态行：订单状态、预计到达时间和距离。 */
    private String driverStatus() {
        if (ride == null) return "";
        String line = ride.optString("label");
        String eta = ride.optString("eta"), distance = ride.optString("distance");
        if (!eta.isEmpty()) line += " · 约 " + eta + " 分钟";
        if (!distance.isEmpty()) line += " · " + distance + " 公里";
        if (GatewayClient.rideSyncFailed()) line += "\n状态暂未同步";
        return line;
    }

    /** 地图能否使用：已设置地图 Key，且用户已同意滴图隐私说明。 */
    private boolean mapReady() {
        return SecretStore.mapConfigured(this) && WatchMap.privacyAgreed(this);
    }

    /** 文字版位置页：没有滴图 Key、未同意隐私说明或地图初始化失败时使用。 */
    private void driverLocationText() {
        boolean inTrip = ride != null && ride.optInt("status") >= 3;
        begin(inTrip ? "行程位置" : "接驾指引", () -> renderRide(""));
        showingRideAction = showingDriverPosition = true;
        driverStatusText = text(driverStatus(), 14, ORANGE);
        add(driverStatusText, 4);
        if (SecretStore.mapConfigured(this) && !WatchMap.privacyAgreed(this))
            add(text("地图未启用：在「设置 › 滴图地图」同意隐私说明后可查看地图", 11, MUTED), 4);
        add(text(inTrip ? "当前位置" : "司机位置", 12, MUTED), 2);
        driverPositionText = text(inTrip ? "正在查当前位置…" : "正在查司机位置…", 16, INK);
        add(driverPositionText, 5);
        if (ride != null) {
            if (inTrip && !ride.optString("to").isEmpty()) route("目的地：" + ride.optString("to"));
            else if (!inTrip && !ride.optString("from").isEmpty()) route("上车点：" + ride.optString("from"));
        }
        action(inTrip ? "刷新位置" : "刷新司机位置", false, true, () -> refreshDriverPosition(true));
        refreshDriverPosition(true);
    }

    /** 司机接单（状态 1～4）后，在首页或行程页时自动进入一次接驾页。 */
    private boolean maybeAutoPickup() {
        if (ride == null || !GatewayClient.active(ride) || mutationPending) return false;
        int state = ride.optInt("status");
        String id = ride.optString("id");
        if (state < 1 || state > 4 || id.isEmpty() || id.equals(autoPickupShown)) return false;
        if (!showingRide && homeRideCard == null) return false;
        autoPickupShown = id;
        driverLocation();
        return true;
    }

    /**
     * 全屏接驾页：平时只有左上返回和底部卡片；地图自动取景（司机＋上车点），
     * 拖动后显示放大缩小和回到取景，5 秒无操作自动回到取景。司机为按车型和颜色绘制的小车，车头朝行驶方向。
     */
    private void driverLocation() {
        if (!mapReady()) { driverLocationText(); return; }
        begin(ride != null && ride.optInt("status") >= 3 ? "实时地图" : "接驾", () -> renderRide(""));
        showingRideAction = showingDriverPosition = true;
        WatchMap.Frame frame = createMap(true);
        if (frame == null) { driverLocationText(); return; }
        overlay.addView(frame, new android.widget.FrameLayout.LayoutParams(-1, -1));
        overlay.setVisibility(View.VISIBLE);
        startMap(frame);
        int edge = dp(7), big = dp(36), cardGap = dp(6), cardHeight = dp(65);
        WatchMap.Icon back = new WatchMap.Icon(this, WatchMap.BACK, INK);
        back.scale = 1.15f;
        back.setBackground(floatShape(18, 0));
        back.setContentDescription("返回");
        back.setOnClickListener(v -> onBackPressed());
        overlay.addView(back, at(big, big, Gravity.TOP | Gravity.START, edge, edge));
        // 放大缩小与回到取景：只在手动浏览时显示，大小和位置同地图选点。
        LinearLayout zoom = new LinearLayout(this);
        zoom.setOrientation(LinearLayout.VERTICAL);
        zoom.setBackground(floatShape(18, 0));
        WatchMap.Icon plus = new WatchMap.Icon(this, WatchMap.PLUS, INK), minus = new WatchMap.Icon(this, WatchMap.MINUS, INK);
        plus.scale = minus.scale = 1.15f;
        plus.setContentDescription("放大");
        minus.setContentDescription("缩小");
        View divider = new View(this);
        divider.setBackgroundColor(0x40f5f3ee);
        zoom.addView(plus, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.5f)));
        line.leftMargin = line.rightMargin = dp(7);
        zoom.addView(divider, line);
        zoom.addView(minus, new LinearLayout.LayoutParams(-1, 0, 1f));
        zoom.setVisibility(View.GONE);
        overlay.addView(zoom, at(big, 2 * big, Gravity.TOP | Gravity.END, edge, edge));
        WatchMap.Icon reframe = new WatchMap.Icon(this, WatchMap.FRAME, INK);
        reframe.scale = 1.15f;
        reframe.setBackground(floatShape(18, 0));
        reframe.setContentDescription("回到取景");
        reframe.setVisibility(View.GONE);
        overlay.addView(reframe, at(big, big, Gravity.TOP | Gravity.END, edge, edge + 2 * big + dp(6)));
        pickupZoom = zoom;
        pickupFrameButton = reframe;
        // 底部卡片：状态（橙）、车牌、车型与司机（行程中为目的地），右侧电话。
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(11), 0, dp(7), 0);
        GradientDrawable cardShape = new GradientDrawable();
        cardShape.setColor(SURFACE);
        cardShape.setCornerRadius(dp(14));
        card.setBackground(cardShape);
        card.setClickable(true);
        LinearLayout lines = new LinearLayout(this);
        lines.setOrientation(LinearLayout.VERTICAL);
        pickupLine1 = text("", 10, ORANGE);
        pickupLine1.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        pickupPlate = text("", 17, INK);
        pickupPlate.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        pickupPlate.setLetterSpacing(0.03f);
        pickupLine3 = text("", 9, MUTED);
        for (TextView t : new TextView[] { pickupLine1, pickupPlate, pickupLine3 }) {
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setIncludeFontPadding(false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.topMargin = t == pickupLine1 ? 0 : dp(2);
            lines.addView(t, lp);
        }
        card.addView(lines, new LinearLayout.LayoutParams(0, -2, 1f));
        WatchMap.Icon phone = new WatchMap.Icon(this, WatchMap.PHONE, BG);
        phone.scale = 1.15f;
        GradientDrawable phoneShape = new GradientDrawable();
        phoneShape.setShape(GradientDrawable.OVAL);
        phoneShape.setColor(ORANGE);
        phone.setBackground(phoneShape);
        phone.setContentDescription("联系司机");
        phone.setOnClickListener(v -> { if (ride != null) contact(ride.optString("phone")); });
        LinearLayout.LayoutParams phoneParams = new LinearLayout.LayoutParams(big, big);
        phoneParams.leftMargin = dp(6);
        card.addView(phone, phoneParams);
        pickupPhone = phone;
        android.widget.FrameLayout.LayoutParams cardParams = at(-1, cardHeight, Gravity.BOTTOM | Gravity.START, cardGap, cardGap);
        cardParams.rightMargin = cardGap;
        overlay.addView(card, cardParams);
        updatePickupCard();
        frame.onUserTouch = this::startManualBrowse;
        String orderId = ride == null ? "" : ride.optString("id");
        frame.map.getMap(map -> overlay.post(() -> {
            if (mapFrame != frame) return;
            plainMap(map);
            map.getUiSettings().setScrollEnabled(true);
            map.getUiSettings().setZoomEnabled(true);
            driverMap = map;
            com.dmap.api.maps.model.LatLng pickup = pickupPoint();
            if (pickup != null) pickupMarker = map.addMarker(new com.dmap.api.maps.model.MarkerOptions()
                    .position(pickup).anchor(0.5f, 1f).icon(WatchMap.pickupPin(this, ORANGE, BG)));
            // 先显示上次已知位置（同一订单），刷新到新位置后再更新。
            if (orderId.equals(trackOrder) && trackPoint != null) driverPoint = trackPoint;
            map.setOnMarkerClickListener(marker -> {
                if (marker.equals(driverLabel) || marker.equals(driverMarker)) refreshDriverPosition(true);
                return true;
            });
            plus.setOnClickListener(v -> { map.animateCamera(com.dmap.api.maps.model.CameraUpdateFactory.zoomIn()); startManualBrowse(); });
            minus.setOnClickListener(v -> { map.animateCamera(com.dmap.api.maps.model.CameraUpdateFactory.zoomOut()); startManualBrowse(); });
            reframe.setOnClickListener(v -> reframePickup());
            map.setOnCameraChangeListener(position -> {
                pickupHandler.removeCallbacks(pickupRelabel);
                pickupHandler.postDelayed(pickupRelabel, 300);
            });
            showDriverOnMap();
            frameCamera();
        }));
        refreshDriverPosition(true);
    }

    private void updatePickupCard() {
        if (pickupLine1 == null || ride == null) return;
        int state = ride.optInt("status");
        String eta = ride.optString("eta"), distance = ride.optString("distance");
        String line1;
        if (state == 2) line1 = "司机已到达，请上车";
        else if (state >= 3) line1 = "行程中" + (eta.isEmpty() ? "" : " · 约 " + eta + " 分钟");
        else if (!eta.isEmpty() || !distance.isEmpty())
            line1 = (eta.isEmpty() ? "" : "约 " + eta + " 分钟") + (eta.isEmpty() || distance.isEmpty() ? "" : " · ")
                    + (distance.isEmpty() ? "" : distance + " 公里");
        else line1 = ride.optString("label");
        if (GatewayClient.rideSyncFailed()) line1 += " · 未同步";
        pickupLine1.setText(line1);
        String plate = ride.optString("plate");
        pickupPlate.setText(plate.isEmpty() ? "车牌待更新" : plate);
        String to = ride.optString("to");
        String car = (ride.optString("car") + " · " + ride.optString("driver")).replaceAll("^ · | · $", "").trim();
        pickupLine3.setText(state >= 3 ? (to.isEmpty() ? "行程中" : "前往 " + to) : car);
        pickupPhone.setVisibility(ride.optString("phone").isEmpty() ? View.GONE : View.VISIBLE);
        if (pickupMarker != null) pickupMarker.setVisible(state < 3);
    }

    /** 用户拖动或点缩放：显示放大缩小与回到取景，并重新计时 5 秒。 */
    private void startManualBrowse() {
        if (!showingDriverPosition || pickupZoom == null) return;
        if (!manualBrowse) {
            manualBrowse = true;
            pickupZoom.setVisibility(View.VISIBLE);
            pickupFrameButton.setVisibility(View.VISIBLE);
        }
        pickupHandler.removeCallbacks(pickupIdle);
        pickupHandler.postDelayed(pickupIdle, 5000);
    }

    private void reframePickup() {
        pickupHandler.removeCallbacks(pickupIdle);
        manualBrowse = false;
        if (pickupZoom != null) pickupZoom.setVisibility(View.GONE);
        if (pickupFrameButton != null) pickupFrameButton.setVisibility(View.GONE);
        frameCamera();
    }

    /** 自动取景：接驾中框住司机和上车点，到达后放大到上车点附近，行程中跟随车辆。手动浏览时不动。 */
    private void frameCamera() {
        if (driverMap == null || manualBrowse || ride == null) return;
        int state = ride.optInt("status");
        framedState = state;
        com.dmap.api.maps.model.LatLng pickup = pickupPoint();
        List<com.dmap.api.maps.model.LatLng> points = new ArrayList<>();
        if (state >= 3) {
            com.dmap.api.maps.model.LatLng center = driverPoint != null ? driverPoint : pickup;
            if (center != null) points.addAll(WatchMap.box(center, 250));
        } else {
            if (pickup != null) {
                points.add(pickup);
                points.addAll(WatchMap.box(pickup, state == 2 ? 50 : 80));
            }
            if (driverPoint != null) {
                points.add(driverPoint);
                if (pickup == null) points.addAll(WatchMap.box(driverPoint, 150));
            }
        }
        if (points.isEmpty()) return;
        // 上下边距合计不能太大（屏幕只有 215dp 高），否则可用区域过小、两点挤在一起；
        // 标签放不下时改到小车下方，所以上边距只需留出小车和针的高度。下方留出卡片。
        int side = dp(36), top = dp(40), bottom = dp(65 + 6 + 8);
        driverMap.animateCamera(com.dmap.api.maps.model.CameraUpdateFactory.newLatLngBoundsRect(points, side, side, top, bottom),
                new com.dmap.api.maps.DiMap.CancelableCallback() {
                    @Override public void onFinish() { showDriverOnMap(); }
                    @Override public void onCancel() { }
                });
    }

    /** 自动刷新（行程状态更新时触发）至少间隔 DRIVER_GAP，避免叠加查单造成限流。 */
    private static final long DRIVER_GAP = 15000;
    private long lastDriverRequest;

    private void refreshDriverPosition() { refreshDriverPosition(false); }

    private com.dmap.api.maps.model.LatLng pickupPoint() {
        return ride == null ? null : WatchMap.point(ride.optString("fromLat"), ride.optString("fromLng"));
    }

    /** 从完整地址里取出道路名（如「某市某区某某路某某小区…」取「某某路」）。 */
    static String roadName(String address) {
        if (address == null || address.isEmpty() || address.startsWith("滴滴未提供")) return "";
        String rest = address.replaceFirst("^.*?(?:区|县)", "");
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^[\\u4e00-\\u9fa5A-Za-z0-9]{1,10}?(?:大街|大道|路|街|胡同|巷|桥|环|道)").matcher(rest);
        return m.find() ? m.group() : "";
    }

    private void showDriverOnMap() {
        if (driverMap == null) return;
        if (pickupLine1 == null) {
            // 文字版页面不显示地图。
            return;
        }
        if (driverPoint == null || ride == null) return;
        String[] style = WatchMap.carStyle(ride.optString("car"), ride.optString("plate"));
        float heading = Float.isNaN(trackHeading) ? 0 : trackHeading;
        com.dmap.api.maps.model.BitmapDescriptor carIcon = WatchMap.car(this, style[0], style[1], heading);
        if (driverMarker == null) driverMarker = driverMap.addMarker(new com.dmap.api.maps.model.MarkerOptions()
                .position(driverPoint).anchor(0.5f, 0.5f).icon(carIcon));
        else {
            driverMarker.setPosition(driverPoint);
            driverMarker.setIcon(carIcon);
        }
        driverMarker.setZIndex(2);
        int state = ride.optInt("status");
        String text = checkingDriverPosition && driverStale ? "正在刷新…"
                : driverStale ? "未更新 · 点按刷新"
                : state == 2 ? "已到上车点"
                : driverRoad.isEmpty() ? (state >= 3 ? "当前位置" : "司机位置") : driverRoad;
        // 标签默认在小车上方；会碰到左上返回键或屏幕顶部时改到下方。
        // 靠近左右边缘时整体内移，三角仍对准小车。
        boolean below = false;
        float u = 0.5f;
        android.graphics.Point at = driverMap.getProjection().toScreenLocation(driverPoint);
        if (at != null && overlay.getWidth() > 0) {
            int w = WatchMap.labelWidth(this, text), labelTop = at.y - dp(WatchMap.LABEL_REACH_DP);
            int left = Math.max(dp(4), Math.min(overlay.getWidth() - dp(4) - w, at.x - w / 2));
            u = Math.max(0f, Math.min(1f, (at.x - left) / (float) w));
            boolean hitsBack = labelTop < dp(7 + 36 + 3) && left < dp(7 + 36 + 3);
            below = labelTop < dp(2) || hitsBack;
        }
        com.dmap.api.maps.model.BitmapDescriptor labelIcon = WatchMap.label(this, text, driverStale ? MUTED : INK, below, u);
        if (driverLabel == null) driverLabel = driverMap.addMarker(new com.dmap.api.maps.model.MarkerOptions()
                .position(driverPoint).anchor(u, below ? 0f : 1f).icon(labelIcon));
        else {
            driverLabel.setPosition(driverPoint);
            driverLabel.setAnchor(u, below ? 0f : 1f);
            driverLabel.setIcon(labelIcon);
        }
        driverLabel.setZIndex(3);
    }

    /** 更新行驶方向：滴滴给方向就用；否则用相邻两次位置；首次接驾按「司机→上车点」估计；移动不足 5 米保持原方向。 */
    private void trackDriver(String orderId, com.dmap.api.maps.model.LatLng point, String direction) {
        if (!orderId.equals(trackOrder)) {
            trackOrder = orderId;
            trackPoint = null;
            trackHeading = Float.NaN;
        }
        if (direction != null && direction.matches("-?\\d+(?:[.]\\d+)?")) {
            trackHeading = ((Float.parseFloat(direction) % 360) + 360) % 360;
        } else if (trackPoint != null && WatchMap.meters(trackPoint, point) >= 5) {
            trackHeading = WatchMap.bearing(trackPoint, point);
        } else if (Float.isNaN(trackHeading) && ride != null && ride.optInt("status") <= 1) {
            com.dmap.api.maps.model.LatLng pickup = pickupPoint();
            if (pickup != null && WatchMap.meters(point, pickup) >= 5) trackHeading = WatchMap.bearing(point, pickup);
        }
        if (trackPoint == null || WatchMap.meters(trackPoint, point) >= 5) trackPoint = point;
    }

    private void refreshDriverPosition(boolean manual) {
        if (!showingDriverPosition || checkingDriverPosition || !GatewayClient.active(ride)) return;
        if (demoRide != null) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (!manual && now - lastDriverRequest < DRIVER_GAP) return;
        lastDriverRequest = now;
        String orderId = ride.optString("id");
        boolean inTrip = ride.optInt("status") >= 3;
        checkingDriverPosition = true;
        if (driverStale) showDriverOnMap();
        io.execute(() -> {
            String position, road = "", direction = "";
            com.dmap.api.maps.model.LatLng point = null;
            try {
                JSONObject result = post("/driver", new JSONObject().put("order", orderId));
                point = WatchMap.point(result.optString("lat"), result.optString("lng"));
                direction = result.optString("direction");
                String address = result.optString("address");
                road = roadName(address);
                // 有道路名时只显示道路名，坐标对手表用户没有意义。
                position = address.isEmpty() || address.startsWith("滴滴未提供")
                        ? "暂无道路名称\n" + result.optString("lat") + " / " + result.optString("lng") : address;
                position += "\n" + new java.text.SimpleDateFormat("HH:mm", Locale.ROOT).format(new java.util.Date()) + " 更新";
            } catch (Exception e) {
                position = e instanceof GatewayClient.Rejected ? e.getMessage() : (inTrip ? "暂时无法刷新位置" : "暂时无法刷新司机位置");
            }
            String update = position, roadName = road, dir = direction;
            com.dmap.api.maps.model.LatLng located = point;
            runOnUiThread(() -> {
                checkingDriverPosition = false;
                if (!showingDriverPosition) return;
                // 期间页面重建过也只更新当前的文字，不再立刻重复请求。
                if (driverPositionText != null) driverPositionText.setText(update);
                if (located != null) {
                    trackDriver(orderId, located, dir);
                    driverPoint = located;
                    driverRoad = roadName;
                    driverStale = false;
                } else driverStale = true;
                showDriverOnMap();
                if (located != null) frameCamera();
            });
        });
    }

    private void contact(String raw) {
        String phone = raw.replaceAll("[ -]", "");
        begin("联系司机", () -> renderRide(""));
        showingRideAction = true;
        if (phone.matches("[+]?[0-9]{5,20}")) {
            add(text(phone, 16, INK), 4);
            action("打开手表电话", true, true, () -> {
                try { startActivity(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null))); }
                catch (android.content.ActivityNotFoundException e) { renderRide("找不到手表拨号应用"); }
            });
        } else add(text("滴滴未返回可拨号码", 13, MUTED), 5);
    }

    private void addFrequentPickups(Runnable parent, Failure failure) {
        JSONArray saved = FrequentPickups.list(this);
        boolean headingAdded = false;
        for (int i = 0; i < saved.length(); i++) {
            JSONObject place = saved.optJSONObject(i);
            if (place == null || samePosition(place, places[1])) continue;
            if (!headingAdded) {
                add(text("常用上车点", 13, ORANGE), 4);
                headingAdded = true;
            }
            action(pickupLabel(place.optString("name"), place), false, true,
                    () -> run("正在选择上车点…", () -> post("/saved-place", place),
                            result -> selectPlace(0, result.optJSONObject("place")), failure, parent));
        }
    }

    private void addFavoriteChoices() {
        add(text("常用目的地", 13, ORANGE), 4);
        for (FavoritePlaces.Item item : FavoritePlaces.list(this)) {
            if (item.saved()) action(item.label + " · " + item.query, false, true, () -> useFavorite(item));
        }
        action("管理常用目的地", false, true, () -> {
            keywords[1] = keywordField.getText().toString().trim();
            favorites(() -> editDestination(""));
        });
    }

    private void favorites(Runnable parent) {
        begin("常用目的地", parent);
        for (FavoritePlaces.Item item : FavoritePlaces.list(this)) {
            String title = item.label + (item.saved() ? " · " + item.query : "  未设置");
            action(title, false, true, () -> editFavorite(item, parent));
        }
        action("添加常用目的地", true, true, () -> editFavorite(FavoritePlaces.custom(), parent));
    }

    private void editFavorite(FavoritePlaces.Item item, Runnable parent) {
        editFavorite(item, item.label, item.query, "", parent);
    }

    private void editFavorite(FavoritePlaces.Item item, String label, String query, String message, Runnable parent) {
        Runnable list = () -> favorites(parent);
        begin(item.builtIn ? item.label : "自定义常用目的地", list);
        if (!message.isEmpty()) add(text(message, 13, ORANGE), 4);
        EditText name = item.builtIn ? null : entry(label, "名称，例如健身房", 24);
        if (name != null) add(name, 4);
        EditText place = entry(query, "地名或地址", 64);
        add(place, 4);
        Runnable search = () -> {
            String alias = name == null ? item.label : name.getText().toString().trim();
            String keyword = place.getText().toString().trim();
            if (alias.isEmpty()) { name.setError("请输入名称"); return; }
            if (keyword.isEmpty()) { place.setError("请输入地点"); return; }
            Runnable form = () -> editFavorite(item, alias, keyword, "", parent);
            Failure failure = error -> editFavorite(item, alias, keyword, error, parent);
            String city = routeCity(1);
            if (city.isEmpty()) city = item.city;
            searchInCity(keyword, city, form, failure, result -> {
                JSONArray rows = result.optJSONArray("places");
                if (rows == null || rows.length() == 0) {
                    failure.accept("没有匹配的地点");
                    return;
                }
                begin("选择要保存的地点", form);
                addPlaceRows(rows, null, selected -> {
                    FavoritePlaces.save(this, item, alias, selected);
                    list.run();
                });
            });
        };
        action("搜索并保存", true, true, search);
        enableSearchKey(place, search);
        if (item.saved()) action("移除此地点", false, true, () -> {
            FavoritePlaces.remove(this, item);
            list.run();
        });
        body.requestFocus();
    }

    private void useFavorite(FavoritePlaces.Item item) {
        Runnable form = () -> editDestination("");
        Failure failure = this::editDestination;
        if (item.place != null) {
            run("正在选择常用地点…", () -> post("/saved-place", item.place), result -> {
                JSONObject selected = result.optJSONObject("place");
                if (samePosition(selected, places[0])) failure.accept("目的地与上车点相同");
                else selectPlace(1, selected);
            }, failure, form);
            return;
        }
        searchInCity(item.query, item.city, form, failure, result -> {
            JSONArray rows = result.optJSONArray("places");
            if (rows == null || rows.length() == 0) failure.accept("没找到常用地点");
            else showPlaceResults(1, "", rows, form, () -> home(""));
        });
    }

    private void fillHomePickup() {
        if (homePickupStatus == null || locationRequest != null || pickupLookup != null) return;
        int screen = screens;
        withLocationPermission(() -> {
            if (screen != screens || isDestroyed()) return;
            pickupStatus("正在定位上车点…");
            requestPosition(true, (fix, error) -> {
                if (fix == null) {
                    pickupStatus(error);
                    return;
                }
                pickupStatus("正在查找最近上车点…");
                int request = generation;
                pickupLookup = io.submit(() -> {
                    JSONObject place;
                    try {
                        JSONObject position = MapCoordinate.fromLocation(fix).toJson()
                                .put("accuracy", fix.getAccuracy());
                        place = post("/nearest-pickup", position).getJSONObject("place");
                    } catch (Exception e) {
                        String message = e instanceof GatewayClient.Rejected ? e.getMessage() : "暂时无法查找附近上车点";
                        runOnUiThread(() -> finishHomePickup(request, fix, null, message));
                        return;
                    }
                    runOnUiThread(() -> finishHomePickup(request, fix, place, ""));
                });
            }, () -> pickupStatus(""));
        }, () -> {
            if (screen == screens && !isDestroyed()) pickupStatus("定位未授权，可手动选择上车点");
        });
    }

    private void finishHomePickup(int request, Location fix, JSONObject place, String message) {
        if (request != generation || isDestroyed() || pickupLookup == null) return;
        pickupLookup = null;
        if (place == null) {
            pickupStatus(message);
        } else if (samePosition(place, places[1])) {
            pickupStatus("当前位置与目的地相同，请手动选择上车点");
        } else {
            localFix = fix;
            localCity = place.optString("city");
            places[0] = place;
            home("");
        }
    }

    private void pickupStatus(String message) {
        homePickupStatus.setText(message);
        homePickupStatus.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void stopHomePickup() {
        stopLocation();
        if (pickupLookup != null) {
            pickupLookup.cancel(true);
            pickupLookup = null;
        }
    }

    private void locate(Runnable parent) {
        withLocationPermission(() -> {
            hideKeyboard();
            begin("正在定位…", parent);
            route("正在获取手表位置。室内可能需要稍等。");
            action("手动选择", true, true, () -> {
                generation++;
                stopLocation();
                pickupChoices("");
            });
            requestPosition((fix, error) -> {
                if (fix == null) pickupChoices(error);
                else nearby(fix, parent);
            }, () -> pickupChoices("定位已暂停，可以重新定位或手选地点"));
        }, () -> pickupChoices("定位未授权，仍可手选地点"));
    }

    private void withLocationPermission(Runnable granted, Runnable denied) {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            granted.run();
        } else {
            resumeLocationAfterPermission = granted;
            locationPermissionDenied = denied;
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION}, 31);
        }
    }

    private void requestPosition(WatchLocation.Result result, Runnable interrupted) {
        requestPosition(false, result, interrupted);
    }

    private void requestPosition(boolean preferFreshGps, WatchLocation.Result result, Runnable interrupted) {
        stopLocation();
        int current = ++generation;
        locationInterrupted = interrupted;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        locationRequest = new WatchLocation(this, preferFreshGps, (fix, error) -> {
            stopLocation();
            if (current == generation && !isDestroyed()) result.complete(fix, error);
        });
        locationRequest.start(this);
    }

    private void stopLocateBlink() {
        if (locateBlink != null) locateBlink.cancel();
        locateBlink = null;
    }

    private void stopLocation() {
        stopLocateBlink();
        if (locationRequest != null) locationRequest.cancel();
        locationRequest = null;
        locationInterrupted = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request != 31) return;
        Runnable granted = resumeLocationAfterPermission;
        Runnable denied = locationPermissionDenied;
        resumeLocationAfterPermission = null;
        locationPermissionDenied = null;
        for (int grant : grants) {
            if (grant == PackageManager.PERMISSION_GRANTED) {
                if (granted != null) granted.run();
                return;
            }
        }
        if (denied != null) denied.run();
    }

    private void selectPlace(int side, JSONObject place) {
        places[side] = place;
        if (places[0] != null && places[1] != null) quote();
        else home("");
    }

    private static boolean samePosition(JSONObject first, JSONObject second) {
        return second != null && first.optString("lat").equals(second.optString("lat"))
                && first.optString("lng").equals(second.optString("lng"));
    }

    private void nearby(Location location, Runnable parent) {
        localFix = location;
        run("选择上车点", () -> post("/nearby", MapCoordinate.fromLocation(location).toJson()),
                result -> {
                    if (!result.optString("city").isEmpty()) localCity = result.optString("city");
                    showPickupCandidates(location, parent, result.optJSONArray("places"), "");
                },
                error -> showPickupCandidates(location, parent, null, error), parent);
        add(text("正在获取候选上车点…", 13, MUTED), 5);
        action("查看当前位置", false, true, () -> showPickupPosition(location));
    }

    private void showPickupCandidates(Location location, Runnable parent, JSONArray rows, String error) {
        begin("选择上车点", parent);
        java.util.ArrayList<JSONObject> candidates = new java.util.ArrayList<>();
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        if (rows != null) {
            for (int i = 0; i < rows.length(); i++) {
                JSONObject place = rows.optJSONObject(i);
                if (place == null || samePosition(place, places[1])) continue;
                String point = place.optString("lat") + "," + place.optString("lng");
                if (seen.add(place.optString("name") + point)) candidates.add(place);
            }
        }
        if (!error.isEmpty()) add(text(error, 13, ORANGE), 5);
        if (candidates.isEmpty()) {
            if (error.isEmpty()) add(text("附近没有找到可选上车点", 13, ORANGE), 5);
            action("重试", true, true, () -> nearby(location, parent));
        } else {
            add(text("附近上车点", 13, ORANGE), 5);
            for (JSONObject place : candidates) {
                String name = place.optString("name"), address = place.optString("address");
                String detail = "约 " + place.optInt("meters") + " 米";
                if (!address.isEmpty() && !address.equals(name)) detail += " · " + address;
                action(name + "\n" + detail, false, true, () -> {
                    if (!place.optString("id").isEmpty()) {
                        selectPlace(0, place);
                        return;
                    }
                    Runnable list = () -> showPickupCandidates(location, parent, rows, "");
                    run("正在确认上车点…", () -> {
                        if (place.optString("city").isEmpty()) {
                            String city = cityOf(addressFor(location));
                            if (!city.isEmpty()) place.put("city", city);
                        }
                        return post("/resolve-place", place);
                    }, result -> selectPlace(0, result.optJSONObject("place")),
                            reason -> showPickupCandidates(location, parent, rows, reason), list);
                });
            }
        }
        Runnable list = () -> showPickupCandidates(location, parent, rows, error);
        action("手动搜索上车点", false, true, () -> openPickupSearch(list));
        addFrequentPickups(list, reason -> showPickupCandidates(location, parent, rows, reason));
        action("查看当前位置", false, true, () -> showPickupPosition(location));
    }

    private void showPickupPosition(Location location) {
        String coordinates = String.format(Locale.ROOT, "纬度 %.5f\n经度 %.5f",
                location.getLatitude(), location.getLongitude());
        String summary = "定位精度约 " + Math.round(location.getAccuracy()) + " 米\n" + coordinates;
        // The candidate request can update the underlying page while this dialog stays open.
        TextView title = text("当前位置", TITLE_SIZE, INK);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setPadding(dp(24), dp(16), dp(24), 0);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setCustomTitle(title)
                .setMessage(summary)
                .setPositiveButton("返回候选", null)
                .show();
        if (!Geocoder.isPresent()) return;
        addressLookup.execute(() -> {
            Address result = addressFor(location);
            String address = result == null ? null : result.getAddressLine(0);
            if (address == null || address.trim().isEmpty()) return;
            runOnUiThread(() -> {
                if (dialog.isShowing() && !isDestroyed()) dialog.setMessage(address + "\n\n" + summary);
            });
        });
    }

    private Address addressFor(Location location) {
        try {
            if (!Geocoder.isPresent()) return null;
            List<Address> results = new Geocoder(this, Locale.SIMPLIFIED_CHINESE)
                    .getFromLocation(location.getLatitude(), location.getLongitude(), 1);
            return results == null || results.isEmpty() ? null : results.get(0);
        } catch (java.io.IOException | RuntimeException ignored) {
            return null;
        }
    }

    private String link() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        android.net.Network active = cm.getActiveNetwork();
        NetworkCapabilities n = active == null ? null : cm.getNetworkCapabilities(active);
        return n == null ? "未联网" : n.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                ? "蜂窝数据" : n.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi" : "其他网络";
    }

    private void network(String message) {
        Runnable parent = SecretStore.configured(this) ? this::settings : () -> home("");
        begin("滴滴连接", parent);
        if (!message.isEmpty()) add(text(message, 13, ORANGE), 4);
        add(text(link() + " · 手表直连", 13, MUTED), 4);
        add(text("滴滴正式服务", 11, MUTED), 4);
        add(text("Key 很长时，可在电脑上运行 scripts/set-keys.sh 经 ADB 写入", 11, MUTED), 4);
        boolean saved = SecretStore.configured(this);
        EditText key = entry("", saved ? "更换 Key（可留空）" : "滴滴 MCP Key", 258);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD |
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        add(key, 4);
        action("验证连接", true, true, () -> {
            String value = key.getText().toString().trim();
            if ((!saved || !value.isEmpty()) && !SecretStore.valid(value)) {
                key.setError("请输入滴滴控制台的完整 Key"); return;
            }
            run("正在连接滴滴…", () -> {
                String use = value.isEmpty() ? SecretStore.load(this) : value;
                JSONObject result = GatewayClient.test(this,use);
                if (!value.isEmpty()) GatewayClient.replaceKey(this,use);
                return result;
            }, result -> home("滴滴直连正常 · " + link()), this::network, () -> network(""));
        });
        body.requestFocus();
    }

    private interface Job { JSONObject get() throws Exception; }
    private interface Success { void accept(JSONObject o); }
    private interface Failure { void accept(String error); }

    private void run(String label, Job job, Success success, Failure failure) {
        run(label, job, success, failure, () -> home(""));
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus != null) ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(focus.getWindowToken(), 0);
    }

    private void run(String label, Job job, Success success, Failure failure, Runnable parent) {
        hideKeyboard();
        int current = ++generation;
        begin(label, mutationPending ? null : parent);
        io.execute(() -> {
            try {
                JSONObject result = job.get();
                runOnUiThread(() -> {
                    if (current != generation || isDestroyed()) return;
                    success.accept(result);
                });
            } catch (Exception e) {
                String error = e instanceof GatewayClient.Rejected ? e.getMessage() : "滴滴直连暂不可用，请检查手表网络后重试";
                runOnUiThread(() -> { if (current == generation && !isDestroyed()) failure.accept(error); });
            }
        });
    }

    private JSONObject fields(String k1, String v1, String k2, String v2) throws Exception {
        return new JSONObject().put(k1, v1).put(k2, v2);
    }

    private JSONObject post(String path, JSONObject body) throws Exception {
        return GatewayClient.post(this, path, body);
    }

    @Override public void onBackPressed() {
        if (mutationPending) return;
        stopLocation();
        generation++;
        if (backAction != null) backAction.run();
        else super.onBackPressed();
    }

    @Override protected void onStop() {
        if (mapFrame != null) mapFrame.map.onStop();
        if (homePickupStatus != null && (locationRequest != null || pickupLookup != null)) {
            stopHomePickup();
            pickupStatus("");
        } else if (locationRequest != null) {
            Runnable interrupted = locationInterrupted;
            generation++;
            stopLocation();
            if (!isFinishing() && interrupted != null) interrupted.run();
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        releaseMap();
        generation++;
        stopHomePickup();
        unregisterReceiver(rideUpdates);
        io.shutdownNow();
        addressLookup.shutdownNow();
        super.onDestroy();
    }
}
