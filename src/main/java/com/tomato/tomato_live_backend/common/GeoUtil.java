package com.tomato.tomato_live_backend.common;

public final class GeoUtil {

    private static final double EARTH_RADIUS_KM = 6371.0;
    private static final double AVG_CITY_SPEED_KMH = 22.0;

    private GeoUtil() {}

    public static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * EARTH_RADIUS_KM * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    public static int estimateEtaMinutes(double distanceKm, boolean beforePickup) {
        double travelMins = (distanceKm / AVG_CITY_SPEED_KMH) * 60.0;
        double bufferMins = beforePickup ? 3.0 : 1.0;
        return Math.max(1, (int) Math.round(travelMins + bufferMins));
    }
}