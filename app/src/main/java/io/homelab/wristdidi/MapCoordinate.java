package io.homelab.wristdidi;

import android.location.Location;
import org.json.JSONException;
import org.json.JSONObject;

/** Converts system WGS84 fixes to the coordinates used by the mainland China map. */
final class MapCoordinate {
    private static final double SEMI_MAJOR_AXIS = 6378245.0;
    private static final double ECCENTRICITY_SQUARED = 0.006693421622965943;
    final double lng, lat;

    private MapCoordinate(double lng, double lat) {
        this.lng = lng;
        this.lat = lat;
    }

    static MapCoordinate fromLocation(Location fix) {
        double lng = fix.getLongitude(), lat = fix.getLatitude();
        // The mainland offset is local to the map coverage in China.
        if (lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271)
            return new MapCoordinate(lng, lat);

        double x = lng - 105.0, y = lat - 35.0;
        double shared = (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0;
        double latOffset = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y
                + 0.2 * Math.sqrt(Math.abs(x)) + shared
                + (20.0 * Math.sin(y * Math.PI) + 40.0 * Math.sin(y / 3.0 * Math.PI)) * 2.0 / 3.0
                + (160.0 * Math.sin(y / 12.0 * Math.PI) + 320.0 * Math.sin(y / 30.0 * Math.PI)) * 2.0 / 3.0;
        double lngOffset = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y
                + 0.1 * Math.sqrt(Math.abs(x)) + shared
                + (20.0 * Math.sin(x * Math.PI) + 40.0 * Math.sin(x / 3.0 * Math.PI)) * 2.0 / 3.0
                + (150.0 * Math.sin(x / 12.0 * Math.PI) + 300.0 * Math.sin(x / 30.0 * Math.PI)) * 2.0 / 3.0;
        double latitudeRadians = Math.toRadians(lat);
        double sin = Math.sin(latitudeRadians);
        double scale = 1.0 - ECCENTRICITY_SQUARED * sin * sin;
        double root = Math.sqrt(scale);
        latOffset *= scale * root / (SEMI_MAJOR_AXIS * (1.0 - ECCENTRICITY_SQUARED));
        lngOffset *= root / (SEMI_MAJOR_AXIS * Math.cos(latitudeRadians));
        return new MapCoordinate(lng + Math.toDegrees(lngOffset), lat + Math.toDegrees(latOffset));
    }

    JSONObject toJson() throws JSONException {
        return new JSONObject().put("lng", lng).put("lat", lat);
    }

    @Override public String toString() { return lng + "," + lat; }
}
