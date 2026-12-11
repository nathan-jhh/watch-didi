package io.homelab.wristdidi;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class FrequentPickups {
    private static final String KEY = "pickup_usage";
    private static final int MIN_TRIPS = 2;

    static JSONArray list(Context context) {
        JSONArray rows = read(GatewayClient.prefs(context));
        JSONArray places = new JSONArray();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject entry = rows.optJSONObject(i);
            if (entry == null || (!entry.optBoolean("saved") && entry.optInt("trips") < MIN_TRIPS)) continue;
            JSONObject place = entry.optJSONObject("place");
            if (place != null) places.put(place);
        }
        return places;
    }

    // The caller commits the order and usage together, under the order lock.
    static void record(SharedPreferences prefs, SharedPreferences.Editor editor, JSONObject pickup)
            throws JSONException {
        if (pickup == null || pickup.optString("name").isEmpty()) return;
        update(prefs, editor, pickup, false);
    }

    static boolean save(SharedPreferences prefs, JSONObject pickup) throws JSONException {
        JSONObject place = new JSONObject(pickup.toString());
        place.remove("id");
        SharedPreferences.Editor editor = prefs.edit();
        update(prefs, editor, place, true);
        return editor.commit();
    }

    private static void update(SharedPreferences prefs, SharedPreferences.Editor editor, JSONObject pickup,
                               boolean manuallySaved) throws JSONException {
        JSONArray rows = read(prefs);
        boolean saved = manuallySaved;
        int trips = 0;
        JSONObject entry = new JSONObject().put("place", pickup);
        JSONArray updated = new JSONArray().put(entry);
        for (int i = 0; i < rows.length(); i++) {
            JSONObject previous = rows.optJSONObject(i);
            if (previous == null) continue;
            if (samePickup(pickup, previous.optJSONObject("place"))) {
                trips = Math.max(trips, previous.optInt("trips"));
                saved |= previous.optBoolean("saved");
            } else {
                updated.put(previous);
            }
        }
        entry.put("trips", Math.min(MIN_TRIPS, trips + (manuallySaved ? 0 : 1)));
        entry.put("saved", saved);
        editor.putString(KEY, updated.toString());
    }

    private static boolean samePickup(JSONObject a, JSONObject b) {
        if (b == null || !a.optString("name").equals(b.optString("name"))) return false;
        double lat = b.optDouble("lat"), lng = b.optDouble("lng");
        if (!Double.isFinite(lat) || !Double.isFinite(lng)) return false;
        float[] meters = new float[1];
        Location.distanceBetween(a.optDouble("lat"), a.optDouble("lng"), lat, lng, meters);
        return meters[0] <= 10;
    }

    private static JSONArray read(SharedPreferences prefs) {
        try { return new JSONArray(prefs.getString(KEY, "[]")); }
        catch (JSONException e) { return new JSONArray(); }
    }
}
