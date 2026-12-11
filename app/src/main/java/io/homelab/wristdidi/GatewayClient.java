package io.homelab.wristdidi;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.*;
import javax.net.ssl.HttpsURLConnection;

final class GatewayClient {
    static final String ENDPOINT = "https://mcp.didichuxing.com/mcp-servers";
    private static final String MODE = "正式服务";
    private static final int AUTO_PICKUP_RADIUS = 300;
    private static final Set<String> TOOLS = new HashSet<>(Arrays.asList("maps_textsearch", "maps_place_around", "taxi_estimate",
            "taxi_create_order", "taxi_query_order", "taxi_cancel_order", "taxi_get_driver_location", "maps_regeocode"));
    private static final AtomicInteger IDS = new AtomicInteger();
    private static final Map<String,JSONObject> PLACES = new LinkedHashMap<>();
    private static final Object ORDER = new Object();
    private static JSONObject quote;
    private static long quoteUntil, lastPoll, lastAccountPoll;
    private static volatile boolean accountMissedRide;
    private static volatile boolean rideSyncFailed;

    static boolean rideSyncFailed() { return rideSyncFailed; }
    private static final String RIDE = "production_ride", UNKNOWN = "production_submit_pending";
    private static final String PENDING_AT = "production_submit_at";
    private static final String QUERY_RETRY_AT = "production_query_retry_at";
    private static final String QUERY_BACKOFF = "production_query_backoff";
    private static final long MIN_QUERY_BACKOFF = 60000, MAX_QUERY_BACKOFF = 15 * 60000;
    static final String ALERTED = "production_ride_alerted";
    static final int ALERTED_END = 9;

    static class Rejected extends IOException {
        Rejected(String message) { super(message); }
    }
    private static final class BusinessRejection extends Rejected {
        BusinessRejection(String message) { super(message); }
    }
    private static final class AlreadyCanceled extends Rejected {
        AlreadyCanceled() { super("订单已经取消"); }
    }
    private static final class RateLimited extends Rejected {
        final long retryAfterMs;

        RateLimited(long retryAfterMs) {
            super("滴滴限流，请稍后再试");
            this.retryAfterMs = retryAfterMs;
        }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("wrist_didi", Context.MODE_PRIVATE); }

    static JSONObject savePickup(Context c, JSONObject place) throws Rejected {
        synchronized (ORDER) {
            try {
                if (FrequentPickups.save(prefs(c), place)) return place;
            } catch (org.json.JSONException ignored) { }
            throw new Rejected("暂时无法保存常用上车点，请重试");
        }
    }

    /** 账号查单未见进行中订单、正在复核行程是否已结束。 */
    static boolean confirmingEnd() { return accountMissedRide; }

    static boolean ended(JSONObject order) {
        if (order == null) return false;
        int state = order.optInt("status", -1);
        return state >= 5;
    }

    /** 首次进入结束状态时记录时间，供首页短时显示「行程已结束」。 */
    private static void markSynced(JSONObject order, boolean wasActive) throws org.json.JSONException {
        long now = System.currentTimeMillis();
        order.put("syncedAt", now);
        if (wasActive && ended(order) && !order.has("endedAt")) order.put("endedAt", now);
    }

    static boolean active(JSONObject order) {
        if (order == null) return false;
        int state = order.optInt("status", -1);
        return state == 0 || state == 1 || state == 2 || state == 4;
    }

    static JSONObject cachedRide(Context c) {
        try {
            JSONObject order = readRide(c);
            if (order != null) return orderReply(order).optJSONObject("order");
            if (prefs(c).getBoolean(UNKNOWN, false))
                return obj("status", -1, "label", "叫车结果待确认");
        } catch (org.json.JSONException ignored) { }
        return null;
    }

    static void replaceKey(Context c, String key) throws Exception {
        synchronized (ORDER) {
            if (active(readRide(c)) || prefs(c).getBoolean(UNKNOWN,false))
                throw new Rejected("请先处理当前行程，再更换 Key");
            saveRide(c,null,false);
            SecretStore.save(c,key);
            clearQueryBackoff(c);
            quote=null;
            lastPoll=lastAccountPoll=0;
            accountMissedRide=false;
        }
    }

    static JSONObject test(Context c, String key) throws Exception {
        JSONObject result = rpc(c, key, "tools/list", obj("_meta",obj("progressToken",1)));
        JSONArray tools = result.optJSONArray("tools");
        if (tools == null || tools.length() == 0) throw new Rejected("滴滴未返回可用工具，请检查 Key");
        return obj("mode",MODE);
    }

    static JSONObject post(Context c, String path, JSONObject body) throws Exception {
        JSONObject data;
        switch (path) {
            case "/search": data = search(c, body); break;
            case "/locality": data = locality(c, body); break;
            case "/nearby": data = nearby(c, body); break;
            case "/nearest-pickup": data = nearestPickup(c, body); break;
            case "/saved-place": data = savedPlace(body); break;
            case "/resolve-place": data = resolvePlace(c, body); break;
            case "/pin": data = pinPlace(c, body); break;
            case "/quote": data = quote(c, body); break;
            case "/create": synchronized (ORDER) { data = create(c, body); } break;
            case "/status": synchronized (ORDER) {
                try {
                    data = status(c, body.optBoolean("discover"));
                    rideSyncFailed = false;
                } catch (Exception e) {
                    rideSyncFailed = true;
                    throw e;
                }
            } break;
            case "/cancel": synchronized (ORDER) { data = cancel(c, body); } break;
            case "/clear": synchronized (ORDER) {
                JSONObject old = readRide(c);
                if (prefs(c).getBoolean(UNKNOWN,false) || active(old))
                    throw new Rejected("行程尚未结束");
                saveRide(c,null,false);
                data = new JSONObject();
            } break;
            case "/driver": data = driver(c, body.optString("order")); break;
            default: throw new Rejected("此操作未开放");
        }
        return data.put("mode",MODE);
    }

    private static JSONObject rpc(Context ctx, String key, String method, JSONObject params) throws Exception {
        ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
        if (cm.getActiveNetwork() == null)
            throw new Rejected("手表未联网，请打开移动数据或 Wi-Fi");
        int id = IDS.incrementAndGet();
        HttpsURLConnection c = (HttpsURLConnection) new URL(ENDPOINT+"?key="+URLEncoder.encode(key,"UTF-8")).openConnection(Proxy.NO_PROXY);
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(7000); c.setReadTimeout(10000);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type","application/json; charset=utf-8");
            c.setRequestProperty("Accept","application/json, text/event-stream");
            byte[] raw = obj("jsonrpc","2.0","method",method,"id",id,"params",params).toString().getBytes(StandardCharsets.UTF_8);
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(raw.length);
            try (OutputStream os = c.getOutputStream()) { os.write(raw); }
            int code = c.getResponseCode();
            if (code == 401 || code == 403) throw new BusinessRejection("滴滴未接受该 Key，请检查控制台");
            if (code == 429) throw new RateLimited(retryAfterMs(c));
            if (code != 200) throw new Rejected("滴滴 HTTP "+code+"，请稍后重试");
            JSONObject reply;
            try (InputStream in = c.getInputStream()) {
                String type = c.getContentType();
                boolean stream = type != null && type.toLowerCase(Locale.ROOT).startsWith("text/event-stream");
                reply = stream ? sse(new BufferedInputStream(in),id) : new JSONObject(read(in));
            }
            if (reply.optInt("id",-1) != id) throw new Rejected("滴滴回复编号不匹配");
            JSONObject err = reply.optJSONObject("error"), result = reply.optJSONObject("result");
            if (err != null) {
                switch (err.optInt("code")) {
                    case -32001: throw new RateLimited(retryAfterMs(c));
                    case -32002: throw new BusinessRejection("滴滴未接受该 Key，请检查控制台");
                    case -32011: throw new Rejected("滴滴未找到这笔订单");
                    case -32021: throw new BusinessRejection("报价过期，请刷新报价");
                    case -32030: throw new BusinessRejection("该车型暂不支持叫车，请重新选择");
                    case -32031: throw new BusinessRejection("滴滴有未支付的订单，请先处理");
                    case -32060: throw new BusinessRejection("滴滴支付失败，请检查支付方式");
                    case -32040: throw new AlreadyCanceled();
                    case -32041: throw new BusinessRejection("滴滴当前不允许取消");
                    default: throw new Rejected("滴滴暂未接受该操作");
                }
            }
            if (result == null) throw new Rejected("滴滴暂未返回可用结果");
            return result;
        } catch (SocketTimeoutException e) { throw new Rejected("滴滴连接超时，请重试"); }
        catch (UnknownHostException e) { throw new Rejected("手表无法解析滴滴地址，请检查网络"); }
        catch (javax.net.ssl.SSLException e) { throw new Rejected("滴滴安全连接失败，请检查手表时间和网络"); }
        catch (org.json.JSONException e) { throw new Rejected("滴滴返回格式异常"); }
        finally { c.disconnect(); }
    }

    private static long retryAfterMs(HttpsURLConnection connection) {
        String header = connection.getHeaderField("Retry-After");
        if (header == null) return 0;
        try {
            long seconds = Long.parseLong(header.trim());
            return Math.min(Math.max(0, seconds), Integer.MAX_VALUE) * 1000L;
        } catch (NumberFormatException ignored) {
            return Math.max(0, connection.getHeaderFieldDate("Retry-After", 0) - System.currentTimeMillis());
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        for (int n; (n=in.read(b))!=-1;) {
            if (out.size()+n>524288) throw new IOException();
            out.write(b,0,n);
        }
        return new String(out.toByteArray(),StandardCharsets.UTF_8);
    }

    private static JSONObject sse(InputStream in, int id) throws Exception {
        ByteArrayOutputStream line=new ByteArrayOutputStream();
        StringBuilder event=new StringBuilder();
        int total=0;
        for (int b; (b=in.read())!=-1;) {
            if (++total>524288 || line.size()>131072) throw new IOException();
            if (b!='\n') { line.write(b); continue; }
            String s=new String(line.toByteArray(),StandardCharsets.UTF_8).trim();
            line.reset();
            if (s.startsWith("data:")) event.append(s.substring(5).trim()).append('\n');
            else if (s.isEmpty() && event.length()>0) {
                JSONObject item=null;
                // 跳过心跳等非 JSON 事件，继续等待编号匹配的回复。
                try { item=new JSONObject(event.toString()); } catch (org.json.JSONException ignored) { }
                if (item!=null && item.optInt("id",-1)==id) return item;
                event.setLength(0);
            }
        }
        if (event.length()>0) return new JSONObject(event.toString());
        throw new Rejected("滴滴未返回结果");
    }

    private static JSONObject call(Context c,String tool,JSONObject args) throws Exception {
        if (!TOOLS.contains(tool)) throw new IllegalArgumentException();
        JSONObject result=rpc(c,SecretStore.load(c),"tools/call",obj("name",tool,"arguments",args,
                "_meta",obj("progressToken",IDS.get()+1)));
        if (result.optBoolean("isError") && !tool.equals("taxi_query_order"))
            throw new Rejected("滴滴暂未返回可用结果");
        return result;
    }

    private static JSONArray poiRows(Object data) {
        if (data instanceof JSONArray) return (JSONArray)data;
        if (data instanceof JSONObject) {
            JSONObject object=(JSONObject)data;
            for (String key : new String[]{"pois","results","data","list","items","places"}) {
                JSONArray rows=poiRows(object.opt(key));
                if (rows!=null) return rows;
            }
        }
        return null;
    }

    private static JSONArray poiRows(JSONObject result) throws Exception {
        JSONArray rows=poiRows(result.opt("structuredContent"));
        if (rows!=null) return rows;
        try { rows=poiRows(new org.json.JSONTokener(toolText(result)).nextValue()); }
        catch (org.json.JSONException ignored) { }
        if (rows==null) throw new Rejected("滴滴未返回可用地点");
        return rows;
    }

    private static JSONObject normalizePoi(JSONObject row, String defaultCity) throws Exception {
        JSONObject loc=sub(row,"location");
        String name=value(row,"display_name","displayName","name","poi_name","title");
        String lng=value(loc,"lng","longitude"), lat=value(loc,"lat","latitude");
        if (lng.isEmpty() || lat.isEmpty()) {
            String[] coords=value(row,"location","coordinate").split(",",-1);
            lng=coords.length==2?coords[0].trim():value(row,"lng","longitude");
            lat=coords.length==2?coords[1].trim():value(row,"lat","latitude");
        }
        if (name.isEmpty() || !validCoordinate(lng,180) || !validCoordinate(lat,90)) return null;
        String city=value(row,"city","cityname","cityName","city_name");
        return obj("name",name,"address",value(row,"address","address_all","addressAll"),
                "lng",lng,"lat",lat,"city",city.isEmpty()?defaultCity:city);
    }

    private static boolean validCoordinate(String v, int bound) {
        try { return Math.abs(Double.parseDouble(v)) <= bound; }
        catch (NumberFormatException e) { return false; }
    }

    private static double distance(JSONObject place, double lng, double lat) {
        float[] meters=new float[1];
        android.location.Location.distanceBetween(lat,lng,place.optDouble("lat"),place.optDouble("lng"),meters);
        return meters[0];
    }

    private static JSONObject register(JSONObject place) throws Exception {
        synchronized (PLACES) {
            String id=UUID.randomUUID().toString();
            place.put("id",id);
            PLACES.put(id,place);
            if (PLACES.size()>64) PLACES.remove(PLACES.keySet().iterator().next());
            return place;
        }
    }

    private static JSONArray textSearch(Context c,String query,String city,String location) throws Exception {
        JSONObject args=obj("keywords",query,"city",city);
        if (!location.isEmpty()) args.put("location",location);
        return poiRows(call(c,"maps_textsearch",args));
    }

    private static JSONObject search(Context c,JSONObject args) throws Exception {
        String city=args.getString("city");
        JSONArray rows=textSearch(c,args.getString("query"),city,args.optString("location"));
        JSONArray list=new JSONArray();
        for (int i=0;i<rows.length() && list.length()<6;i++) {
            JSONObject place=normalizePoi(rows.optJSONObject(i),city);
            if (place!=null) list.put(register(place));
        }
        return obj("places",list);
    }

    private static JSONObject locality(Context c,JSONObject point) throws Exception {
        String coords=point.getDouble("lng")+","+point.getDouble("lat");
        JSONObject data=structured(call(c,"maps_regeocode",obj("location",coords)));
        String city=value(data,"city","cityname");
        if (city.isEmpty()) city=value(sub(sub(data,"regeocode"),"addressComponent"),"city");
        if (city.isEmpty() || city.matches("[0-9]+")) city=point.optString("city");
        return obj("city",city,"name",value(data,"display_name","name"),
                "address",value(data,"formatted_address","address"));
    }

    private static JSONObject nearestPickup(Context c,JSONObject point) throws Exception {
        double lng=point.getDouble("lng"), lat=point.getDouble("lat");
        String center=lng+","+lat;
        double accuracy=point.getDouble("accuracy");
        JSONObject saved=null, best=null;
        JSONArray savedPlaces=FrequentPickups.list(c);
        for (int i=0;i<savedPlaces.length();i++) {
            JSONObject place=savedPlaces.optJSONObject(i);
            if (validSavedPlace(place) && distance(place,lng,lat)<=AUTO_PICKUP_RADIUS)
                saved=closerPlace(saved,place,lng,lat);
        }
        Exception mapFailure=null;
        String city="", landmark="";
        try {
            JSONObject address=locality(c,point);
            city=address.optString("city");
            landmark=address.optString("name");
            if (!city.isEmpty() && !landmark.isEmpty())
                best=nearestTextPlace(c,landmark,city,lng,lat,AUTO_PICKUP_RADIUS,false);
        } catch (Exception e) { mapFailure=e; }

        try {
            JSONArray rows=poiRows(call(c,"maps_place_around",obj("location",center,
                    "keywords","出入口","max_distance",String.valueOf(AUTO_PICKUP_RADIUS))));
            List<JSONObject> entrances=new ArrayList<>();
            addNearby(rows,city,lng,lat,landmark,false,entrances);
            entrances.sort(Comparator.comparingDouble(place -> distance(place,lng,lat)));
            Set<String> testedNames=new HashSet<>();
            if (best!=null) testedNames.add(best.optString("name"));
            for (JSONObject entrance:entrances) {
                if (distance(entrance,lng,lat)>AUTO_PICKUP_RADIUS || testedNames.size()>=3) break;
                if (entrance.optString("city").isEmpty() || !testedNames.add(entrance.optString("name"))) continue;
                JSONObject confirmed=nearestTextPlace(c,entrance.getString("name"),entrance.getString("city"),
                        entrance.getDouble("lng"),entrance.getDouble("lat"),150,true);
                if (confirmed!=null && distance(confirmed,lng,lat)<=AUTO_PICKUP_RADIUS)
                    best=closerPlace(best,confirmed,lng,lat);
            }
        } catch (Exception e) { mapFailure=e; }

        if (saved!=null) {
            double savedDistance=distance(saved,lng,lat);
            // A building pin can sit inside its footprint. Prefer a known pickup when
            // it is near the accuracy circle and the distance ranges overlap.
            if (best!=null && savedDistance<=Math.min(120,accuracy+30)
                    && savedDistance-distance(best,lng,lat)<=2*accuracy)
                best=saved;
            else if (best!=null || savedDistance<=Math.min(120,accuracy+30))
                best=closerPlace(best,saved,lng,lat);
        }
        if (best!=null) return obj("place",register(best));
        if (mapFailure!=null) throw mapFailure;
        throw new Rejected("附近没有找到可自动填写的上车点");
    }

    private static JSONObject closerPlace(JSONObject best,JSONObject place,double lng,double lat) {
        return best==null || distance(place,lng,lat)<distance(best,lng,lat) ? place : best;
    }

    private static JSONObject nearby(Context c,JSONObject args) throws Exception {
        double lng=args.getDouble("lng"), lat=args.getDouble("lat");
        String center=lng+","+lat;
        JSONObject address;
        try { address=locality(c,args); }
        catch (Exception e) { address=obj("city",args.optString("city")); }
        String city=address.optString("city"), landmark=address.optString("name");
        List<JSONObject> candidates=new ArrayList<>();
        boolean loaded=false;
        Exception failure=null;
        if (!city.isEmpty() && !landmark.isEmpty()) {
            try {
                JSONArray rows=textSearch(c,landmark,city,center);
                addNearby(rows,city,lng,lat,landmark,true,candidates);
                loaded=true;
            } catch (Exception e) { failure=e; }
        }
        for (String keyword:new String[]{"出入口","小区","停车场"}) {
            if (candidates.stream().map(place -> place.optString("name")).distinct().limit(12).count()>=12) break;
            try {
                JSONArray rows=poiRows(call(c,"maps_place_around",obj("location",center,
                        "keywords",keyword,"max_distance","850")));
                addNearby(rows,city,lng,lat,landmark,false,candidates);
                loaded=true;
            } catch (Exception e) { failure=e; }
        }
        if (!loaded && failure!=null) throw failure;
        // Keep the building/complex and its nearby entrances ahead of unrelated POIs.
        candidates.sort(Comparator.<JSONObject>comparingInt(place -> place.optInt("rank"))
                .thenComparingInt(place -> place.optInt("meters"))
                .thenComparingInt(place -> place.optBoolean("fromText") ? 0 : 1));
        Set<String> seen=new HashSet<>();
        JSONArray list=new JSONArray();
        for (JSONObject place:candidates) {
            String name=place.optString("name");
            if (seen.add(name)) {
                if (place.optBoolean("fromText")) register(place);
                place.remove("fromText");
                list.put(place);
            }
            if (list.length()==12) break;
        }
        return obj("places",list,"city",city);
    }

    private static void addNearby(JSONArray rows,String city,double lng,double lat,String landmark,
                                  boolean fromText,List<JSONObject> candidates) throws Exception {
        for (int i=0;i<rows.length();i++) {
            JSONObject row=rows.optJSONObject(i);
            JSONObject place=normalizePoi(row,city);
            if (place==null) continue;
            double meters=distance(place,lng,lat);
            if (meters>850) continue;
            String name=place.optString("name");
            boolean exact=!landmark.isEmpty() && name.equals(landmark);
            boolean related=!landmark.isEmpty() && name.contains(landmark);
            int rank;
            if (exact && meters<=350) rank=0;
            else if (related && meters<=350) rank=1;
            else if (meters<=150) rank=2+pickupRank(name);
            else if (meters<=350) rank=5+pickupRank(name);
            else rank=8+pickupRank(name);
            place.put("meters",Math.round(meters)).put("rank",rank);
            place.put("fromText",fromText);
            candidates.add(place);
        }
    }

    private static int pickupRank(String name) {
        if (find(name,"上车点|接客区|接驾点|网约车|落客区")) return 0;
        if (find(name,"出入口|停车场|入口|出口|[东西南北]\\d*门|大门|广场")) return 1;
        return 2;
    }

    private static boolean validSavedPlace(JSONObject place) {
        return place!=null && !place.optString("name").isEmpty() && !place.optString("city").isEmpty()
                && validCoordinate(place.optString("lng"),180) && validCoordinate(place.optString("lat"),90);
    }

    private static JSONObject savedPlace(JSONObject place) throws Exception {
        if (!validSavedPlace(place))
            throw new Rejected("常用地点地址已失效，请重新保存");
        return obj("place",register(place));
    }

    /** 地图选点：按地图中心坐标反查地点名，坐标保持用户选定的位置。 */
    private static JSONObject pinPlace(Context c,JSONObject point) throws Exception {
        double lng=point.getDouble("lng"), lat=point.getDouble("lat");
        if (!validCoordinate(String.valueOf(lng),180) || !validCoordinate(String.valueOf(lat),90))
            throw new Rejected("地图位置无效，请重新选择");
        JSONObject address=locality(c,point);
        String name=address.optString("name"), detail=address.optString("address");
        if (name.isEmpty()) name=detail.isEmpty()?"地图选点":detail;
        String city=address.optString("city");
        if (city.isEmpty()) throw new Rejected("无法识别这个位置所在城市，请换个位置");
        // 直辖市的逆地理地址以「北京市北京市」开头，去掉重复的省市前缀，与搜索结果的地址写法一致。
        detail=detail.replaceFirst("^(\\p{IsHan}{2,4}?市)\\1(?=.)","");
        String lngText=String.format(Locale.ROOT,"%.6f",lng), latText=String.format(Locale.ROOT,"%.6f",lat);
        return obj("place",register(obj("name",name,"address",detail,"lng",lngText,"lat",latText,"city",city)));
    }

    private static JSONObject resolvePlace(Context c,JSONObject point) throws Exception {
        String city=point.optString("city"), name=point.getString("name");
        double lng=point.getDouble("lng"), lat=point.getDouble("lat");
        if (city.isEmpty()) throw new Rejected("无法识别地点所在城市，请手动搜索");
        JSONObject best=nearestTextPlace(c,name,city,lng,lat,150,true);
        if (best==null) throw new Rejected("滴滴未能确认这个地点，请重新搜索");
        return obj("place",register(best));
    }

    private static JSONObject nearestTextPlace(Context c,String name,String city,double lng,double lat,
                                               double maxDistance,boolean exactName) throws Exception {
        JSONArray rows=textSearch(c,name,city,lng+","+lat);
        JSONObject best=null;
        double nearest=maxDistance;
        for (int i=0;i<rows.length();i++) {
            JSONObject place=normalizePoi(rows.optJSONObject(i),city);
            if (place==null) continue;
            String candidate=place.optString("name");
            if (!name.equals(candidate) && (exactName || !candidate.contains(name))) continue;
            double meters=distance(place,lng,lat);
            if (meters<=nearest) { best=place; nearest=meters; }
        }
        return best;
    }

    private static JSONObject quote(Context c,JSONObject args) throws Exception {
        JSONObject a,b;
        synchronized (PLACES) {
            a=PLACES.get(args.getString("from")); b=PLACES.get(args.getString("to"));
        }
        if (a==null || b==null) throw new Rejected("地点已失效，请重新选择");
        if (a.optString("lng").equals(b.optString("lng")) && a.optString("lat").equals(b.optString("lat")))
            throw new Rejected("起点和终点相同，请换一个地点");
        JSONObject request=new JSONObject();
        for (String name : new String[]{"name","lng","lat"}) {
            request.put("from_"+name,a.getString(name)); request.put("to_"+name,b.getString(name));
        }
        JSONObject result=structured(call(c,"taxi_estimate",request));
        JSONArray items=result.optJSONArray("items"), products=new JSONArray();
        if (items==null) throw new Rejected("滴滴未返回可用车型");
        JSONObject options=new JSONObject();
        for (int i=0;i<items.length() && i<20;i++) {
            JSONObject item=items.optJSONObject(i);
            String name=value(item,"productName"), price=value(item,"priceText"), cat=value(item,"productCategory");
            if (name.isEmpty() || price.isEmpty()) continue;
            String option=cat.isEmpty()?"":UUID.randomUUID().toString();
            if (!option.isEmpty()) options.put(option,cat);
            products.put(obj("name",name,"price",price,"option",option));
        }
        String trace=value(result,"traceId"), id=trace.isEmpty() || options.length()==0?"":UUID.randomUUID().toString();
        synchronized (ORDER) {
            JSONObject pickup=obj("name",a.getString("name"),"address",a.optString("address"),
                    "city",a.optString("city"),"lng",a.getString("lng"),"lat",a.getString("lat"));
            quote=obj("id",id,"trace",trace,"options",options,"from",a.optString("name"),
                    "to",b.optString("name"),"pickup",pickup);
            quoteUntil=android.os.SystemClock.elapsedRealtime()+90000;
        }
        return obj("products",products,"quote",id);
    }

    private static JSONObject readRide(Context c) throws org.json.JSONException {
        String raw=prefs(c).getString(RIDE,"");
        return raw.isEmpty()?null:new JSONObject(raw);
    }
    private static SharedPreferences.Editor rideUpdate(Context c, JSONObject order, boolean unknown) {
        SharedPreferences.Editor e=prefs(c).edit().putBoolean(UNKNOWN,unknown);
        if (unknown) e.putLong(PENDING_AT,System.currentTimeMillis()); else e.remove(PENDING_AT);
        if (order==null) e.remove(RIDE).remove(ALERTED); else e.putString(RIDE,order.toString());
        return e;
    }

    private static void saveRide(Context c, JSONObject order, boolean unknown) throws IOException {
        if (!rideUpdate(c,order,unknown).commit()) throw new IOException();
    }

    private static JSONObject orderReply(JSONObject order) throws org.json.JSONException {
        if (order==null) return obj("order",JSONObject.NULL);
        JSONObject safe=new JSONObject(order.toString());
        safe.remove("quote");
        return obj("order",safe);
    }

    private static JSONObject create(Context c,JSONObject body) throws Exception {
        if (!body.optBoolean("confirm")) throw new Rejected("请确认叫车");
        JSONObject old=readRide(c);
        if (active(old)) {
            if (old.optString("quote").equals(body.optString("quote"))) return orderReply(old);
            throw new Rejected("已有进行中的订单，请先查看行程");
        }
        if (prefs(c).getBoolean(UNKNOWN,false)) throw new Rejected("上次提交结果未知，请先查行程");
        String category=selectedCategories(body);
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        if (cm.getActiveNetwork()==null) throw new Rejected("手表未联网，请打开移动数据或 Wi-Fi");
        SecretStore.load(c);
        JSONObject request=quote;
        quote=null;
        saveRide(c,null,true); lastPoll=0;
        JSONObject result;
        try { result=structured(call(c,"taxi_create_order",obj("estimate_trace_id",request.getString("trace"),"product_category",category))); }
        catch (BusinessRejection e) { saveRide(c,null,false); throw e; }
        catch (Exception e) { throw new Rejected("叫车结果未知，请先查行程，勿重复提交"); }
        String id=value(result,"orderId","order_id");
        if (id.isEmpty()) throw new Rejected("未收到订单号，请先查行程");
        JSONObject order=obj("id",id,"quote",request.optString("id"),"status",0,"label","叫车中",
                "from",routeName(result,"from",request),"to",routeName(result,"to",request));
        JSONObject pickup=request.optJSONObject("pickup");
        // 接驾地图用上车点坐标标出位置。
        if (pickup!=null) order.put("fromLng",pickup.optString("lng")).put("fromLat",pickup.optString("lat"));
        SharedPreferences.Editor update=rideUpdate(c,order,false);
        FrequentPickups.record(prefs(c),update,request.optJSONObject("pickup"));
        if (!update.commit()) throw new IOException();
        lastPoll=lastAccountPoll=0;
        accountMissedRide=false;
        return orderReply(order);
    }

    private static String selectedCategories(JSONObject body) throws Exception {
        if (quote==null || !quote.optString("id").equals(body.optString("quote")) ||
                android.os.SystemClock.elapsedRealtime()>quoteUntil)
            throw new Rejected("报价过期，请刷新报价");
        JSONArray selected=body.optJSONArray("options");
        if (selected==null || selected.length()==0 || selected.length()>20)
            throw new Rejected("请选择车型");
        JSONObject options=quote.getJSONObject("options");
        Set<String> categories=new LinkedHashSet<>();
        for (int i=0;i<selected.length();i++) {
            String category=options.optString(selected.getString(i));
            if (category.isEmpty()) throw new Rejected("车型已变化，请刷新报价");
            categories.add(category);
        }
        return String.join(",",categories);
    }

    private static String routeName(JSONObject data,String field,JSONObject fallback) {
        String v=value(sub(data,field),"name");
        return v.isEmpty()?fallback.optString(field):v;
    }

    private static JSONObject status(Context c, boolean discover) throws Exception {
        JSONObject order=readRide(c);
        boolean pending=prefs(c).getBoolean(UNKNOWN,false);
        boolean ongoing = active(order);
        if (!ongoing && !pending && !discover) return orderReply(order);
        long remaining = queryRetryDelay(c);
        if (remaining > 0) throw queryRateLimitMessage(remaining);
        long now=android.os.SystemClock.elapsedRealtime();
        long cacheMs = ongoing || pending ? 8000 : 30000;
        if (lastPoll>0 && now-lastPoll<cacheMs) return order==null && pending
                ? obj("order",cachedRide(c)) : orderReply(order);
        try {
            JSONObject result = queryRide(c, order, pending, discover, now);
            clearQueryBackoff(c);
            return result;
        } catch (RateLimited e) {
            long previous = prefs(c).getLong(QUERY_BACKOFF, 0);
            long backoff = Math.max(MIN_QUERY_BACKOFF, Math.min(previous * 2, MAX_QUERY_BACKOFF));
            // 服务端给的 Retry-After 也不超过 15 分钟，避免异常值把查单长时间锁死。
            long delay = Math.min(Math.max(backoff, e.retryAfterMs), MAX_QUERY_BACKOFF);
            prefs(c).edit().putLong(QUERY_RETRY_AT, System.currentTimeMillis() + delay)
                    .putLong(QUERY_BACKOFF, backoff).apply();
            throw queryRateLimitMessage(delay);
        }
    }

    static long queryRetryDelay(Context c) {
        // 退避时刻按墙钟保存；手表校时回拨时剩余时间可能变得很长，这里同样封顶。
        return Math.min(MAX_QUERY_BACKOFF, Math.max(0, prefs(c).getLong(QUERY_RETRY_AT, 0) - System.currentTimeMillis()));
    }

    private static Rejected queryRateLimitMessage(long remaining) {
        return new Rejected("滴滴查单限流，请约 " + ((remaining + 59999) / 60000) + " 分钟后刷新");
    }

    private static void clearQueryBackoff(Context c) {
        if (prefs(c).contains(QUERY_RETRY_AT))
            prefs(c).edit().remove(QUERY_RETRY_AT).remove(QUERY_BACKOFF).apply();
    }

    private static JSONObject queryRide(Context c, JSONObject order, boolean pending, boolean discover, long now)
            throws Exception {
        JSONObject direct=null;
        if (active(order)) {
            try {
                JSONObject reply=call(c,"taxi_query_order",obj("order_id",order.getString("id")));
                String text=toolText(reply);
                if (!noCurrentOrder(text) && !missingOrder(text)) {
                    JSONObject updated=recordStatus(c,order,reply,false);
                    if (order.optInt("status")!=4 || now-lastAccountPoll<60000) return updated;
                    direct=updated;
                }
            } catch (RateLimited e) { throw e; }
            catch (Rejected ignored) { /* Try the account query when the order reply cannot be used. */ }
        }
        // Confirm against the account's unfinished orders before dropping a ride.
        JSONObject result;
        try { result=call(c,"taxi_query_order",new JSONObject()); }
        catch (RateLimited e) { throw e; }
        catch (Exception e) {
            if (direct!=null) return direct;
            throw e;
        }
        String raw=toolText(result);
        if (!result.optBoolean("isError") && noCurrentOrder(raw)) {
            lastAccountPoll=now;
            if (direct!=null && !accountMissedRide) {
                accountMissedRide=true;
                lastAccountPoll=0; // 下一轮（约 15 秒后）立即用账号查单复核。
                return direct;
            }
            accountMissedRide=false;
            if (active(order)) {
                order.put("status",8).put("label","行程已结束");
                order.remove("eta");
                order.remove("distance");
                markSynced(order,true);
                saveRide(c,order,false);
            } else if (pending && discover && System.currentTimeMillis()-prefs(c).getLong(PENDING_AT,0)>=60000) {
                saveRide(c,null,false);
                pending=false;
            }
            lastPoll=android.os.SystemClock.elapsedRealtime();
            return pending ? obj("order",cachedRide(c)) : orderReply(order);
        }
        try {
            JSONObject updated=recordStatus(c,order,result,true);
            lastAccountPoll=now;
            accountMissedRide=false;
            return updated;
        } catch (Rejected e) {
            if (direct!=null) return direct;
            throw e;
        }
    }

    private static JSONObject recordStatus(Context c,JSONObject order,JSONObject result,boolean lookup) throws Exception {
        if (result.optBoolean("isError")) throw new Rejected("滴滴暂未返回行程状态");
        JSONObject data;
        try {
            data=structured(result);
            if (!data.has("statusCode") && !data.has("status_code"))
                data.put("statusCode",parseStatus(value(data,"statusText","status_text","status")+" "+toolText(result))
                        .getInt("statusCode"));
        } catch (Rejected e) { data=parseStatus(toolText(result)); }
        String id=value(data,"orderId","order_id");
        if (lookup && id.isEmpty()) throw new Rejected("滴滴未返回可恢复的订单号");
        if (!lookup && !id.isEmpty() && !id.equals(order.optString("id"))) throw new Rejected("滴滴返回另一笔订单");
        int state=data.optInt("statusCode",data.optInt("status_code",-1));
        String statusText=value(data,"statusText","status_text");
        if (state==4 && find(statusText,"行程(?:已)?(?:完成|结束)|订单(?:已)?(?:完成|结束)|待支付|待评价")) state=5;
        String label;
        switch (state) {
            case 0: label="叫车中"; break; case 1: label="司机已接单"; break; case 2: label="司机已到达"; break;
            case 4: label="行程中"; break; case 5: label="行程完成"; break;
            case 6: case 7: label="已取消"; break;
            default:
                if (state<0) throw new Rejected("滴滴未返回可识别的行程状态");
                label=value(data,"statusText","status_text");
                if (label.isEmpty()) label="行程已结束";
                state=8; break;
        }
        boolean wasActive=active(order);
        if (lookup && (order==null || !id.equals(order.optString("id")))) {
            order=obj("id",id);
            wasActive=true;
            prefs(c).edit().remove(ALERTED).apply();
        }
        String from=routeName(data,"from",order), to=routeName(data,"to",order);
        order.put("status",state).put("label",label).put("from",from).put("to",to);
        JSONObject driver=sub(data,"driver"), map=sub(data,"map");
        copy(order,"driver",driver,"name"); copy(order,"plate",driver,"carPlate");
        copy(order,"car",driver,"carModel"); copy(order,"phone",driver,"phone");
        order.remove("eta"); order.remove("distance");
        copy(order,"eta",map,"eta"); copy(order,"distance",map,"distanceKm");
        markSynced(order,wasActive);
        saveRide(c,order,false); lastPoll=android.os.SystemClock.elapsedRealtime();
        return orderReply(order);
    }

    private static boolean missingOrder(String raw) {
        return raw.length()<100 && find(raw,"订单不存在|未找到(?:该|此|指定)?订单|订单(?:已完成|已结束).{0,15}无法查询");
    }

    private static boolean noCurrentOrder(String raw) {
        return raw.matches("(?s).{0,20}(?:没有|暂无|未找到|不存在|无).{0,16}(?:进行中|未完成|可查询|有效|当前).{0,12}订单.{0,40}");
    }

    private static JSONObject cancel(Context c,JSONObject body) throws Exception {
        if (!body.optBoolean("confirm")) throw new Rejected("请确认取消订单");
        JSONObject order=readRide(c);
        if (!active(order) || order.optInt("status")>=4 || !order.optString("id").equals(body.optString("order")))
            throw new Rejected("行程状态已更新，请查看当前行程");
        try {
            JSONObject result=structured(call(c,"taxi_cancel_order",obj("order_id",order.getString("id"),"reason","乘客在手表取消")));
            if (!result.optBoolean("success")) throw new Rejected("滴滴未确认取消，请刷新行程");
        } catch (AlreadyCanceled ignored) {
            // DiDi has already confirmed that this order is canceled.
        } finally {
            lastPoll=0;
        }
        order.put("status",6).put("label","已取消").put("canceledHere",true);
        markSynced(order,true);
        saveRide(c,order,false);
        return orderReply(order);
    }

    private static JSONObject driver(Context c, String orderId) throws Exception {
        JSONObject order=readRide(c);
        if (!active(order) || order.optInt("status")<1 || !order.optString("id").equals(orderId))
            throw new Rejected("司机接单后才有位置");
        JSONObject result=call(c,"taxi_get_driver_location",obj("order_id",order.getString("id")));
        String lng,lat,direction="";
        try {
            JSONObject data=structured(result);
            lng=value(data,"longitude"); lat=value(data,"latitude");
            // 滴滴若给出行驶方向（正北为 0 的角度）就直接用，否则界面按前后两次位置推算。
            direction=value(data,"direction","bearing","heading","angle","course");
        } catch (Rejected e) {
            String raw=toolText(result);
            lng=match(raw,"经度[:：]\\s*(-?\\d+(?:[.]\\d+)?)");
            lat=match(raw,"纬度[:：]\\s*(-?\\d+(?:[.]\\d+)?)");
        }
        if (lng.isEmpty() || lat.isEmpty()) throw new Rejected("滴滴未返回司机坐标");
        String address="";
        try {
            String raw=toolText(call(c,"maps_regeocode",obj("location",lng+","+lat)));
            JSONObject parsed=new JSONObject(raw);
            address=value(parsed,"formatted_address","formattedAddress","address");
            if (address.isEmpty()) address=value(sub(parsed,"regeocode"),"formatted_address","formattedAddress");
        } catch (Exception ignored) { }
        JSONObject reply=obj("lng",lng,"lat",lat,"address",address.isEmpty()?"滴滴未提供道路名称":address);
        if (direction.matches("-?\\d+(?:[.]\\d+)?")) reply.put("direction",direction);
        return reply;
    }

    static JSONObject parseStatus(String text) throws Exception {
        int state;
        if (find(text,"行程(?:已)?(?:完成|结束)|订单(?:已)?(?:完成|结束)|已(?:完成行程|到达目的地|完单)|已送达|待支付|待评价")) state=5;
        else if (find(text,"订单(?:已|被|已被|已由系统)取消|成功取消")) state=6;
        else if (find(text,"行程中|行程进行中|正在前往目的地|正在送您|行程已开始|已上车|去往目的地")) state=4;
        else if (find(text,"司机(?:师傅)?已(?:经)?到达|师傅已到|已到达(?:上车点|接驾点)|请(?:您)?(?:尽快|及时)?上车")) state=2;
        else if (find(text,"已为您匹配到司机|司机已接单|车牌[:：]")) state=1;
        else if (find(text,"正在.{0,12}匹配.{0,12}司机|匹配中|叫车中")) state=0;
        else throw new Rejected("滴滴未返回可识别的行程状态");
        return obj("statusCode",state,"driver",obj("name",line(text,"称呼"),"carModel",line(text,"车型"),
                "carPlate",line(text,"车牌(?:号)?"),"phone",line(text,"(?:联系)?电话")),
                "map",obj("distanceKm",match(text,"([0-9]+(?:[.][0-9]+)?)\\s*公里"),
                "eta",match(text,"([0-9]+)\\s*分钟")));
    }

    private static boolean find(String s,String re) { return Pattern.compile(re).matcher(s).find(); }
    private static String match(String s,String re) {
        Matcher m=Pattern.compile(re).matcher(s);
        return m.find()?m.group(1).trim():"";
    }
    private static String line(String text,String key) {
        return match(text,"(?m)^\\s*[•·-]?\\s*"+key+"[:：][ \\t]*([^\\r\\n]+)");
    }
    private static void copy(JSONObject into,String key,JSONObject from,String name) throws Exception {
        String v=value(from,name); if (!v.isEmpty()) into.put(key,v);
    }
    private static JSONObject structured(JSONObject result) throws Exception {
        JSONObject v=result.optJSONObject("structuredContent");
        if (v!=null) return v;
        try { return new JSONObject(toolText(result)); }
        catch (org.json.JSONException e) { throw new Rejected("滴滴未返回可读的数据"); }
    }
    private static String toolText(JSONObject result) {
        JSONArray rows=result.optJSONArray("content");
        if (rows==null) return "";
        StringBuilder out=new StringBuilder();
        for (int i=0;i<rows.length();i++) {
            String t=value(rows.optJSONObject(i),"text");
            JSONObject row=rows.optJSONObject(i);
            if (!t.isEmpty() && row!=null) out.append(row.optString("text")).append('\n');
        }
        return out.toString().trim().replaceFirst("^```(?:json)?\\s*","").replaceFirst("\\s*```$","");
    }
    private static JSONObject sub(JSONObject data,String key) {
        JSONObject x=data==null?null:data.optJSONObject(key);
        return x==null?new JSONObject():x;
    }
    private static String value(JSONObject data,String... keys) {
        if (data!=null) for (String key:keys) {
            Object x=data.opt(key);
            if (x instanceof String || x instanceof Number) {
                String v=x.toString().trim(); if (!v.isEmpty()) return v;
            }
        }
        return "";
    }
    private static JSONObject obj(Object... fields) throws org.json.JSONException {
        JSONObject x=new JSONObject();
        for (int i=0;i<fields.length;i+=2) x.put((String)fields[i],fields[i+1]);
        return x;
    }
}
