package io.homelab.wristdidi;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.RectF;
import android.view.View;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import com.dmap.api.auth.DiDiAuth;
import com.dmap.api.maps.MapView;
import com.dmap.api.maps.model.BitmapDescriptor;
import com.dmap.api.maps.model.BitmapDescriptorFactory;
import com.dmap.api.maps.model.LatLng;
import com.dmap.api.privacy.DMapMapViewClientPrivacy;
import java.util.Locale;

/**
 * 滴图地图封装：鉴权初始化、地图容器和标记图标。
 * 坐标与滴滴叫车接口一致（国内地图坐标），无需转换。
 */
final class WatchMap {
    private static String initializedKey;
    static volatile String authFailure = "";

    private WatchMap() { }

    /** 用户是否已在手表上阅读并同意滴图隐私说明（滴图合规要求：同意前不得初始化 SDK）。 */
    private static final String PRIVACY_PREF = "didimap_privacy_agreed";

    static boolean privacyAgreed(Context c) {
        return GatewayClient.prefs(c).getBoolean(PRIVACY_PREF, false);
    }

    /** 记录同意或撤回；撤回后同步告知 SDK，并让下次使用地图时重新检查。 */
    static synchronized void setPrivacyAgreed(Context c, boolean agreed) {
        GatewayClient.prefs(c).edit().putBoolean(PRIVACY_PREF, agreed).apply();
        if (!agreed && initializedKey != null) {
            DiDiAuth.destroy();
            DMapMapViewClientPrivacy.updatePrivacyAgree(c.getApplicationContext(), false);
            initializedKey = null;
        }
    }

    /** 用手表上加密保存的滴图 Key 初始化 SDK；Key 变更后重新初始化。未同意隐私说明时不初始化。 */
    static synchronized void init(Context c) throws Exception {
        if (!privacyAgreed(c))
            throw new GatewayClient.Rejected("使用地图前，请在「设置 › 滴图地图」阅读并同意隐私说明");
        String key = SecretStore.loadMap(c);
        if (key.equals(initializedKey)) return;
        if (initializedKey != null) DiDiAuth.destroy();  // 更换 Key：先释放旧的鉴权句柄
        Context app = c.getApplicationContext();
        // 隐私说明已在 mapKey 页面展示（含滴图隐私政策），且用户已点「同意」。
        DMapMapViewClientPrivacy.updatePrivacyShow(app, true, true);
        DMapMapViewClientPrivacy.updatePrivacyAgree(app, true);
        DiDiAuth.setGetter(new DiDiAuth.Getter() {
            @Override public String getUserId() { return "wrist-didi"; }
            @Override public String getOAID() { return ""; }
            @Override public String getDevHost() { return null; }
        });
        DiDiAuth.setAuthFailCallback((code, message, detail) -> {
            authFailure = "滴图 Key 鉴权失败" + (code == null ? "" : "（" + code + "）");
            android.util.Log.w("WatchMap", "auth fail " + code + " " + message);
        });
        authFailure = "";
        DiDiAuth.init(app, key);
        initializedKey = key;
    }

    /**
     * 地图容器。可交互时按下即让外层 ScrollView 不再拦截手势，地图才能拖动和缩放；
     * 静态地图（接驾页）把手势全部交给页面滚动，地图本身不响应触摸。
     */
    static final class Frame extends FrameLayout {
        final MapView map;
        final boolean interactive;

        Frame(Activity activity, boolean interactive) {
            super(activity);
            this.interactive = interactive;
            map = new MapView(activity);
            addView(map, new LayoutParams(-1, -1));
        }

        /** 用户触碰地图时回调（接驾页据此进入手动浏览）。 */
        Runnable onUserTouch;

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (!interactive) return true;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN && getParent() != null)
                getParent().requestDisallowInterceptTouchEvent(true);
            if (onUserTouch != null && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE))
                onUserTouch.run();
            return false;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            return interactive && super.onTouchEvent(event);
        }
    }

    static LatLng point(String lat, String lng) {
        try {
            double a = Double.parseDouble(lat), o = Double.parseDouble(lng);
            if (Math.abs(a) > 90 || Math.abs(o) > 180 || (a == 0 && o == 0)) return null;
            return new LatLng(a, o);
        } catch (NumberFormatException | NullPointerException e) {
            return null;
        }
    }

    /** 实心圆点标记：fill 为填充色，ring 为描边色。 */
    static BitmapDescriptor dot(Context c, int fill, int ring, float radiusDp) {
        float density = c.getResources().getDisplayMetrics().density;
        int r = Math.round(radiusDp * density), stroke = Math.round(2.5f * density);
        Bitmap bitmap = Bitmap.createBitmap(2 * (r + stroke), 2 * (r + stroke), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float center = r + stroke;
        paint.setColor(ring);
        canvas.drawCircle(center, center, r + stroke, paint);
        paint.setColor(fill);
        canvas.drawCircle(center, center, r, paint);
        return BitmapDescriptorFactory.fromBitmap(bitmap);
    }

    /**
     * 全屏地图选点的定位针。
     * 针尖画在 tipY（像素），拖动时针头抬起、影子变淡，松手后落下。
     */
    static final class Pin extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int orange, ink;
        float tipY = -1;
        private boolean lifted;

        Pin(Context c, int orange, int ink) {
            super(c);
            this.orange = orange;
            this.ink = ink;
        }

        void setLifted(boolean value) {
            if (lifted == value) return;
            lifted = value;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float x = getWidth() / 2f, tip = tipY < 0 ? getHeight() / 2f : tipY;
            float lift = lifted ? 9 * d : 0;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(lifted ? 0x1f000000 : 0x38000000);
            float shadow = lifted ? 9 * d : 7 * d;
            canvas.drawOval(new RectF(x - shadow, tip - 2.5f * d, x + shadow, tip + 2.5f * d), paint);
            if (lifted) {
                paint.setColor(ink);
                canvas.drawCircle(x, tip, 1.6f * d, paint);
            }
            paint.setColor(ink);
            canvas.drawRoundRect(new RectF(x - d, tip - lift - 9 * d, x + d, tip - lift), d, d, paint);
            canvas.drawCircle(x, tip - lift - 16 * d, 8 * d, paint);
            paint.setColor(orange);
            canvas.drawCircle(x, tip - lift - 16 * d, 6 * d, paint);
        }
    }

    static final int BACK = 0, PLUS = 1, MINUS = 2, LOCATE = 3, CHECK = 4, FRAME = 5, PHONE = 6, RETRY = 7;

    /** 浮在地图上的线条图标：返回、放大、缩小、定位、确认。 */
    static final class Icon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int kind;
        /** 图标缩放：右上缩放与定位按钮加大时用 1.15。 */
        float scale = 1f;

        Icon(Context c, int kind, int color) {
            super(c);
            this.kind = kind;
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        /** 切换图标种类（地图选点按钮：确认↔重试）。 */
        void setKind(int value) {
            if (kind == value) return;
            kind = value;
            invalidate();
        }

        void setColor(int color) {
            paint.setColor(color);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density * scale;
            float x = getWidth() / 2f, y = getHeight() / 2f;
            paint.setStrokeWidth(1.6f * d);
            switch (kind) {
                case BACK:
                    canvas.drawLine(x + 2.5f * d, y - 5 * d, x - 2.5f * d, y, paint);
                    canvas.drawLine(x - 2.5f * d, y, x + 2.5f * d, y + 5 * d, paint);
                    break;
                case PLUS:
                    canvas.drawLine(x, y - 5.5f * d, x, y + 5.5f * d, paint);
                    // fall through：加号再画一条横线
                case MINUS:
                    canvas.drawLine(x - 5.5f * d, y, x + 5.5f * d, y, paint);
                    break;
                case LOCATE:
                    paint.setStrokeWidth(1.4f * d);
                    canvas.drawCircle(x, y, 5 * d, paint);
                    canvas.drawLine(x, y - 8 * d, x, y - 6 * d, paint);
                    canvas.drawLine(x, y + 6 * d, x, y + 8 * d, paint);
                    canvas.drawLine(x - 8 * d, y, x - 6 * d, y, paint);
                    canvas.drawLine(x + 6 * d, y, x + 8 * d, y, paint);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(x, y, 1.8f * d, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    break;
                case FRAME: {
                    // 取景：四角框加中心点
                    float k = 0.75f * d, o = 12 * k;
                    canvas.save();
                    canvas.translate(x - o, y - o);
                    canvas.scale(k, k);
                    paint.setStrokeWidth(2.2f);
                    Path f = new Path();
                    f.moveTo(4, 9); f.lineTo(4, 4); f.lineTo(9, 4);
                    f.moveTo(15, 4); f.lineTo(20, 4); f.lineTo(20, 9);
                    f.moveTo(20, 15); f.lineTo(20, 20); f.lineTo(15, 20);
                    f.moveTo(9, 20); f.lineTo(4, 20); f.lineTo(4, 15);
                    canvas.drawPath(f, paint);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(12, 12, 2.2f, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    canvas.restore();
                    break;
                }
                case RETRY: {
                    // 重试：圆弧加箭头（与接驾页刷新图标同形）
                    float k = 0.75f * d, o = 12 * k;
                    canvas.save();
                    canvas.translate(x - o, y - o);
                    canvas.scale(k, k);
                    paint.setStrokeWidth(2.2f);
                    Path r = new Path();
                    r.arcTo(new RectF(5, 5, 19, 19), 0, 315, true);
                    r.moveTo(19, 4.5f); r.lineTo(19, 8.5f); r.lineTo(15, 8.5f);
                    canvas.drawPath(r, paint);
                    canvas.restore();
                    break;
                }
                case PHONE: {
                    float k = 0.8f * d, o = 12 * k;
                    canvas.save();
                    canvas.translate(x - o, y - o);
                    canvas.scale(k, k);
                    paint.setStrokeWidth(2);
                    Path ph = new Path();
                    ph.moveTo(6.6f, 3.5f); ph.lineTo(9.4f, 3.5f); ph.lineTo(10.9f, 7.4f); ph.lineTo(9, 8.9f);
                    ph.quadTo(11, 13, 15.1f, 15); ph.lineTo(16.6f, 13.1f); ph.lineTo(20.5f, 14.6f); ph.lineTo(20.5f, 17.4f);
                    ph.quadTo(20.5f, 19.4f, 18.5f, 19.4f); ph.quadTo(5, 18, 4.6f, 5.5f); ph.quadTo(4.6f, 3.5f, 6.6f, 3.5f); ph.close();
                    canvas.drawPath(ph, paint);
                    canvas.restore();
                    break;
                }
                default:
                    paint.setStrokeWidth(1.9f * d);
                    canvas.drawLine(x - 5 * d, y + 0.5f * d, x - 1.5f * d, y + 4 * d, paint);
                    canvas.drawLine(x - 1.5f * d, y + 4 * d, x + 5 * d, y - 3.5f * d, paint);
            }
        }
    }

    // ===== 接驾页：小车、标签与上车点 =====

    static final String SEDAN = "sedan", SUV = "suv", MPV = "mpv", TAXI = "taxi";
    /** 车身颜色：高光、主色、边缘。 */
    private static final java.util.Map<String, int[]> COLORS = new java.util.HashMap<>();
    static {
        COLORS.put("white", new int[] { 0xffffffff, 0xffe6e9ed, 0xffb4bac3 });
        COLORS.put("black", new int[] { 0xff61666f, 0xff33363c, 0xff16181c });
        COLORS.put("silver", new int[] { 0xfff1f3f5, 0xffc9ced5, 0xff8f959e });
        COLORS.put("grey", new int[] { 0xffa3a9b1, 0xff737a83, 0xff474c54 });
        COLORS.put("blue", new int[] { 0xff6593f2, 0xff3463d1, 0xff1c3d92 });
        COLORS.put("red", new int[] { 0xfff0766a, 0xffd0413a, 0xff8b1f19 });
        COLORS.put("taxi", new int[] { 0xffffe46b, 0xfff6c21c, 0xffc08e00 });
    }

    /**
     * 由订单「车型」文字和号牌推断车型与颜色：{kind, color}。
     * 滴滴订单没有单独的颜色字段，车型文字里有颜色词才用，否则银灰。
     */
    static String[] carStyle(String model, String plate) {
        String m = model == null ? "" : model, p = plate == null ? "" : plate.replaceAll("[·\\s]", "");
        if (m.contains("出租") || p.startsWith("京B")) return new String[] { TAXI, "taxi" };
        String color = "silver";
        if (m.matches(".*(白).*")) color = "white";
        else if (m.matches(".*(黑).*")) color = "black";
        else if (m.matches(".*(银|香槟|金).*")) color = "silver";
        else if (m.matches(".*(灰).*")) color = "grey";
        else if (m.matches(".*(蓝).*")) color = "blue";
        else if (m.matches(".*(红|橙|粉).*")) color = "red";
        String u = m.toUpperCase(Locale.ROOT);
        String kind = SEDAN;
        if (u.matches(".*(GL8|艾力绅|奥德赛|传祺M|M8|M6|威然|威霆|埃尔法|赛那|嘉华|腾势D9|MPV|商务|别克GL).*")) kind = MPV;
        else if (u.matches(".*(SUV|途观|途岳|探岳|CR-V|CRV|RAV4|汉兰达|哈弗|H6|CS75|CS55|宋|唐|元PLUS|理想|问界|昂科威|奇骏|逍客|XR-V|缤智|皓影|锋兰达|荣放|探界者|途昂|ID.4|ID4).*")) kind = SUV;
        return new String[] { kind, color };
    }

    /** 正北为 0、顺时针的方位角（度）。 */
    static float bearing(LatLng from, LatLng to) {
        double lat1 = Math.toRadians(from.latitude), lat2 = Math.toRadians(to.latitude);
        double dLng = Math.toRadians(to.longitude - from.longitude);
        double y = Math.sin(dLng) * Math.cos(lat2);
        double x = Math.cos(lat1) * Math.sin(lat2) - Math.sin(lat1) * Math.cos(lat2) * Math.cos(dLng);
        return (float) ((Math.toDegrees(Math.atan2(y, x)) + 360) % 360);
    }

    static double meters(LatLng a, LatLng b) {
        double dLat = Math.toRadians(b.latitude - a.latitude);
        double dLng = Math.toRadians(b.longitude - a.longitude) * Math.cos(Math.toRadians((a.latitude + b.latitude) / 2));
        return 6371000 * Math.sqrt(dLat * dLat + dLng * dLng);
    }

    /** 以 center 为中心、半径约 radius 米的四个角，用于取景框。 */
    static java.util.List<LatLng> box(LatLng center, double radius) {
        double dLat = radius / 111000.0, dLng = radius / (111000.0 * Math.cos(Math.toRadians(center.latitude)));
        java.util.List<LatLng> out = new java.util.ArrayList<>();
        out.add(new LatLng(center.latitude + dLat, center.longitude + dLng));
        out.add(new LatLng(center.latitude - dLat, center.longitude - dLng));
        return out;
    }

    /**
     * 俯视写实小车，车头朝 heading（正北为 0、顺时针）。地图不允许旋转，屏幕上方即正北，
     * 所以直接把图片按方位角转好；位图为正方形，中心即车辆位置。
     */
    static BitmapDescriptor car(Context c, String kind, String color, float heading) {
        float d = c.getResources().getDisplayMetrics().density;
        int[] col = COLORS.containsKey(color) ? COLORS.get(color) : COLORS.get("silver");
        if (TAXI.equals(kind)) col = COLORS.get("taxi");
        float W, H, wt, wb, rt, rb;
        if (SUV.equals(kind)) { W = 44; H = 76; wt = 15; wb = 26; rt = 58; rb = 65; }
        else if (MPV.equals(kind)) { W = 42; H = 84; wt = 13; wb = 24; rt = 66; rb = 73; }
        else { W = 40; H = 76; wt = 19; wb = 30; rt = 51; rb = 59; }
        float widthPx = 17 * d * (W / 40f), scale = widthPx / W;
        int size = (int) Math.ceil(Math.hypot(W, H) * scale + 8 * d);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.translate(size / 2f, size / 2f);
        canvas.rotate(heading);
        canvas.scale(scale, scale);
        canvas.translate(-W / 2, -H / 2);
        float cx = W / 2;
        int hi = col[0], base = col[1], edge = col[2];
        boolean dark = "black".equals(color) || "grey".equals(color);
        int g1 = dark ? 0xff5d6b80 : 0xff46546a, g2 = dark ? 0xff2a3442 : 0xff1d242e;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // 后视镜
        p.setColor(edge);
        canvas.drawOval(new RectF(0, wb - 4, 5.2f, wb), p);
        canvas.drawOval(new RectF(W - 5.2f, wb - 4, W, wb), p);
        // 车身（阴影 + 横向渐变）
        float r = SUV.equals(kind) ? 9 : 12;
        p.setShadowLayer(3f / scale * d, 0, 1.5f / scale * d, 0x55000000);
        p.setShader(new LinearGradient(3, 0, W - 3, 0, new int[] { edge, base, hi, base, edge },
                new float[] { 0, 0.2f, 0.5f, 0.8f, 1 }, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(new RectF(3, 1, W - 3, H - 1), r, r, p);
        p.clearShadowLayer();
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(0.8f);
        p.setColor(edge);
        canvas.drawRoundRect(new RectF(3, 1, W - 3, H - 1), r, r, p);
        p.setStyle(Paint.Style.FILL);
        // 车灯
        p.setColor(0xfffff4c2);
        Path lamp = new Path();
        lamp.moveTo(6.5f, 7); lamp.quadTo(8, 3.2f, 13, 3); lamp.lineTo(12.5f, 6.5f); lamp.close();
        canvas.drawPath(lamp, p);
        lamp.reset();
        lamp.moveTo(W - 6.5f, 7); lamp.quadTo(W - 8, 3.2f, W - 13, 3); lamp.lineTo(W - 12.5f, 6.5f); lamp.close();
        canvas.drawPath(lamp, p);
        p.setColor(0xffe0453b);
        canvas.drawRoundRect(new RectF(6, H - 5, 13.5f, H - 2.4f), 1.3f, 1.3f, p);
        canvas.drawRoundRect(new RectF(W - 13.5f, H - 5, W - 6, H - 2.4f), 1.3f, 1.3f, p);
        // 前挡风（靠车头宽、靠车顶窄）
        p.setShader(new LinearGradient(0, wt - 3, 0, wb, g1, g2, Shader.TileMode.CLAMP));
        Path glass = new Path();
        glass.moveTo(7.5f, wt + 1); glass.quadTo(cx, wt - 3, W - 7.5f, wt + 1);
        glass.lineTo(W - 10, wb); glass.quadTo(cx, wb - 1.5f, 10, wb); glass.close();
        canvas.drawPath(glass, p);
        // 后窗（靠车顶窄、靠车尾宽）
        p.setShader(new LinearGradient(0, rt, 0, rb + 2.5f, g1, g2, Shader.TileMode.CLAMP));
        glass.reset();
        glass.moveTo(10, rt); glass.quadTo(cx, rt + 1.5f, W - 10, rt);
        glass.lineTo(W - 8, rb); glass.quadTo(cx, rb + 2.5f, 8, rb); glass.close();
        canvas.drawPath(glass, p);
        p.setShader(null);
        // 侧窗
        p.setColor(g2);
        p.setAlpha(230);
        Path side = new Path();
        side.moveTo(7, wb + 1); side.lineTo(9.2f, wb + 0.5f); side.lineTo(9.2f, rt - 0.5f); side.lineTo(7, rt - 1.5f); side.close();
        canvas.drawPath(side, p);
        side.reset();
        side.moveTo(W - 7, wb + 1); side.lineTo(W - 9.2f, wb + 0.5f); side.lineTo(W - 9.2f, rt - 0.5f); side.lineTo(W - 7, rt - 1.5f); side.close();
        canvas.drawPath(side, p);
        // 车顶高光
        p.setColor(hi);
        p.setAlpha(90);
        canvas.drawRoundRect(new RectF(10, wb + 0.5f, W - 10, rt - 0.5f), 3, 3, p);
        p.setAlpha(255);
        if (SUV.equals(kind)) {
            p.setColor(edge);
            canvas.drawRoundRect(new RectF(11, wb + 3, 12.6f, rt - 3), 0.8f, 0.8f, p);
            canvas.drawRoundRect(new RectF(W - 12.6f, wb + 3, W - 11, rt - 3), 0.8f, 0.8f, p);
        }
        if (TAXI.equals(kind)) {
            float m = (wb + rt) / 2;
            p.setColor(0xffffffff);
            canvas.drawRoundRect(new RectF(cx - 7, m - 4.5f, cx + 7, m + 4.5f), 2.2f, 2.2f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(0.9f);
            p.setColor(edge);
            canvas.drawRoundRect(new RectF(cx - 7, m - 4.5f, cx + 7, m + 4.5f), 2.2f, 2.2f, p);
            p.setStyle(Paint.Style.FILL);
            canvas.drawRoundRect(new RectF(cx - 4.5f, m - 1, cx + 4.5f, m + 1), 1, 1, p);
        }
        return BitmapDescriptorFactory.fromBitmap(bitmap);
    }

    /** 标签气泡加小三角与小车之间的总高度（dp），用于判断上方是否放得下。 */
    static final int LABEL_REACH_DP = 48;

    /**
     * 小车旁的道路标签（深色气泡加小三角）。below=false 时在小车上方，锚点为图片底边中点；
     * below=true 时在小车下方（上方会碰到返回键或屏幕顶时使用），锚点为图片顶边中点。
     */
    static BitmapDescriptor label(Context c, String text, int textColor) { return label(c, text, textColor, false, 0.5f); }

    static int labelWidth(Context c, String text) {
        float d = c.getResources().getDisplayMetrics().density;
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setTextSize(10 * d);
        return (int) Math.ceil(t.measureText(text) + 14 * d);
    }

    /** tail：小三角在标签宽度上的位置（0～1），标签靠屏幕边缘平移时让三角仍对准小车。 */
    static BitmapDescriptor label(Context c, String text, int textColor, boolean below, float tail01) {
        float d = c.getResources().getDisplayMetrics().density;
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setTextSize(10 * d);
        t.setColor(textColor);
        float tw = t.measureText(text);
        int w = (int) Math.ceil(tw + 14 * d), bubble = (int) (20 * d), tail = (int) (4 * d), gap = (int) (24 * d);
        Bitmap bitmap = Bitmap.createBitmap(w, bubble + tail + gap, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xd1121315);
        float top = below ? gap + tail : 0;
        canvas.drawRoundRect(new RectF(0, top, w, top + bubble), bubble / 2f, bubble / 2f, p);
        Path tri = new Path();
        float tx = Math.max(bubble / 2f, Math.min(w - bubble / 2f, w * tail01));
        if (below) { tri.moveTo(tx - 3.5f * d, top); tri.lineTo(tx + 3.5f * d, top); tri.lineTo(tx, top - tail); }
        else { tri.moveTo(tx - 3.5f * d, bubble); tri.lineTo(tx + 3.5f * d, bubble); tri.lineTo(tx, bubble + tail); }
        tri.close();
        canvas.drawPath(tri, p);
        Paint.FontMetrics fm = t.getFontMetrics();
        canvas.drawText(text, (w - tw) / 2f, top + bubble / 2f - (fm.ascent + fm.descent) / 2f, t);
        return BitmapDescriptorFactory.fromBitmap(bitmap);
    }

    /** 上车点：与地图选点一致的橙色针，锚点在针尖（图片底边中点）。 */
    static BitmapDescriptor pickupPin(Context c, int orange, int ink) {
        float d = c.getResources().getDisplayMetrics().density;
        int w = (int) (20 * d), h = (int) (30 * d);
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float x = w / 2f, tip = h - 3 * d;
        p.setColor(0x38000000);
        canvas.drawOval(new RectF(x - 7 * d, tip - 2.5f * d, x + 7 * d, tip + 2.5f * d), p);
        p.setColor(ink);
        canvas.drawRoundRect(new RectF(x - d, tip - 9 * d, x + d, tip), d, d, p);
        canvas.drawCircle(x, tip - 16 * d, 8 * d, p);
        p.setColor(orange);
        canvas.drawCircle(x, tip - 16 * d, 6 * d, p);
        return BitmapDescriptorFactory.fromBitmap(bitmap);
    }
}
