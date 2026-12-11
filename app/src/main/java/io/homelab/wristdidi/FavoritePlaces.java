package io.homelab.wristdidi;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class FavoritePlaces {
    private static final String KEY = "favorite_places";
    private static final String[] BUILT_INS = {"回家", "去公司"};

    static final class Item {
        final String id, label, query, city;
        final boolean builtIn;
        final JSONObject place;

        Item(String id, String label, String query, String city, boolean builtIn, JSONObject place) {
            this.id = id;
            this.label = label;
            this.query = query;
            this.city = city;
            this.builtIn = builtIn;
            this.place = place;
        }

        boolean saved() { return !query.isEmpty(); }
    }

    static Item custom() { return new Item(UUID.randomUUID().toString(), "", "", "", false, null); }

    static List<Item> list(Context context) {
        SharedPreferences prefs = GatewayClient.prefs(context);
        JSONArray stored = read(prefs);
        List<Item> items = new ArrayList<>();
        for (String label : BUILT_INS) {
            JSONObject saved = find(stored, label);
            if (saved != null) {
                items.add(toItem(saved, true));
            } else {
                String[] old = prefs.getString("fav_" + label, "").split("\n", 2);
                items.add(new Item(label, label, old.length == 2 ? old[1] : "",
                        old.length == 2 ? old[0] : "", true, null));
            }
        }
        for (int i = 0; i < stored.length(); i++) {
            JSONObject item = stored.optJSONObject(i);
            if (item != null && !item.optBoolean("builtIn")) items.add(toItem(item, false));
        }
        return items;
    }

    static void save(Context context, Item item, String label, JSONObject place) {
        SharedPreferences prefs = GatewayClient.prefs(context);
        try {
            JSONObject selected = new JSONObject(place.toString());
            selected.remove("id");
            JSONObject entry = new JSONObject().put("id", item.id).put("label", label)
                    .put("builtIn", item.builtIn).put("place", selected);
            JSONArray stored = read(prefs);
            int i = indexOf(stored, item.id);
            if (i < 0) stored.put(entry);
            else stored.put(i, entry);
            SharedPreferences.Editor edit = prefs.edit().putString(KEY, stored.toString());
            if (item.builtIn) edit.remove("fav_" + item.id);
            edit.apply();
        } catch (JSONException e) { throw new IllegalStateException(e); }
    }

    static void remove(Context context, Item item) {
        SharedPreferences prefs = GatewayClient.prefs(context);
        JSONArray stored = read(prefs);
        int i = indexOf(stored, item.id);
        if (i >= 0) stored.remove(i);
        SharedPreferences.Editor edit = prefs.edit().putString(KEY, stored.toString());
        if (item.builtIn) edit.remove("fav_" + item.id);
        edit.apply();
    }

    private static JSONArray read(SharedPreferences prefs) {
        try { return new JSONArray(prefs.getString(KEY, "[]")); }
        catch (JSONException e) { return new JSONArray(); }
    }

    private static JSONObject find(JSONArray stored, String id) {
        int i = indexOf(stored, id);
        return i < 0 ? null : stored.optJSONObject(i);
    }

    private static int indexOf(JSONArray stored, String id) {
        for (int i = 0; i < stored.length(); i++) {
            JSONObject item = stored.optJSONObject(i);
            if (item != null && id.equals(item.optString("id"))) return i;
        }
        return -1;
    }

    private static Item toItem(JSONObject saved, boolean builtIn) {
        JSONObject place = saved.optJSONObject("place");
        return new Item(saved.optString("id"), saved.optString("label"),
                place == null ? "" : place.optString("name"), place == null ? "" : place.optString("city"), builtIn, place);
    }
}
