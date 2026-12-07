// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Immutable data models for GTFS routes, stops, stop-pattern variants, shapes, and schedules.
 */
public final class GtfsModels {

    private static final Pattern TRAILING_DIGITS = Pattern.compile("([0-9]+)$");

    private GtfsModels() {
    }

    public static final class GtfsRoute {
        private final String routeId;
        private final String shortName;
        private final String longName;
        private final int routeType;
        private final String color;

        public GtfsRoute(String routeId, String shortName, String longName, int routeType, String color) {
            this.routeId = safe(routeId);
            this.shortName = safe(shortName);
            this.longName = safe(longName);
            this.routeType = routeType;
            this.color = safe(color);
        }

        public String getRouteId() {
            return routeId;
        }

        public String getShortName() {
            return shortName;
        }

        public String getLongName() {
            return longName;
        }

        public int getRouteType() {
            return routeType;
        }

        public String getColor() {
            return color;
        }

        public String getOsmRouteType() {
            return mapRouteTypeToOsm(routeType);
        }

        public String getDisplayLabel() {
            String mode = capitalize(getOsmRouteType());
            String ref = shortName.isEmpty() ? routeId : shortName;
            if (longName.isEmpty()) {
                return mode + " " + ref + " (" + routeId + ")";
            }
            return mode + " " + ref + " — " + longName + " (" + routeId + ")";
        }

        @Override
        public String toString() {
            return getDisplayLabel();
        }
    }

    public static final class GtfsStop {
        private final String stopId;
        private final String stopCode;
        private final String stopName;
        private final double lat;
        private final double lon;

        public GtfsStop(String stopId, String stopCode, String stopName, double lat, double lon) {
            this.stopId = safe(stopId);
            this.stopCode = safe(stopCode);
            this.stopName = safe(stopName);
            this.lat = lat;
            this.lon = lon;
        }

        public String getStopId() {
            return stopId;
        }

        public String getStopCode() {
            return stopCode;
        }

        public String getStopName() {
            return stopName;
        }

        public double getLat() {
            return lat;
        }

        public double getLon() {
            return lon;
        }

        public boolean hasValidCoords() {
            return Double.isFinite(lat) && Double.isFinite(lon)
                && lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0;
        }

        public String getEffectiveRef() {
            if (!stopCode.isEmpty()) {
                return stopCode;
            }
            Matcher m = TRAILING_DIGITS.matcher(stopId);
            return m.find() ? m.group(1) : "";
        }
    }

    public static final class GtfsVariant {
        private final String routeId;
        private final List<String> stopIds;
        private final int tripCount;
        private final String shapeId;
        private final String headsign;

        public GtfsVariant(String routeId, List<String> stopIds, int tripCount, String shapeId, String headsign) {
            this.routeId = safe(routeId);
            this.stopIds = Collections.unmodifiableList(stopIds);
            this.tripCount = tripCount;
            this.shapeId = safe(shapeId);
            this.headsign = safe(headsign);
        }

        public String getRouteId() {
            return routeId;
        }

        public List<String> getStopIds() {
            return stopIds;
        }

        public int getTripCount() {
            return tripCount;
        }

        public String getShapeId() {
            return shapeId;
        }

        public String getHeadsign() {
            return headsign;
        }
    }

    public static final class GtfsShapePoint {
        private final double lat;
        private final double lon;
        private final int sequence;

        public GtfsShapePoint(double lat, double lon, int sequence) {
            this.lat = lat;
            this.lon = lon;
            this.sequence = sequence;
        }

        public double getLat() {
            return lat;
        }

        public double getLon() {
            return lon;
        }

        public int getSequence() {
            return sequence;
        }
    }

    public enum ScheduleCategory {
        REGULAR,
        SINGLE_DAY_WEEKLY,
        UNCOMMON,
        UNKNOWN
    }

    public static final class GtfsVariantSchedule {
        private final int variantIndex;
        private final int tripCount;
        private final int activeDates;
        private final ScheduleCategory category;
        private final List<LocalDate> exactDates;
        private final String openingHours;
        private final List<String> notes;
        private final double[][] gridAvg;
        private final int[][] gridDays;

        public GtfsVariantSchedule(
            int variantIndex,
            int tripCount,
            int activeDates,
            ScheduleCategory category,
            List<LocalDate> exactDates,
            String openingHours,
            List<String> notes,
            double[][] gridAvg,
            int[][] gridDays
        ) {
            this.variantIndex = variantIndex;
            this.tripCount = tripCount;
            this.activeDates = activeDates;
            this.category = category;
            this.exactDates = Collections.unmodifiableList(exactDates);
            this.openingHours = safe(openingHours);
            this.notes = Collections.unmodifiableList(notes);
            this.gridAvg = gridAvg;
            this.gridDays = gridDays;
        }

        public int getVariantIndex() {
            return variantIndex;
        }

        public int getTripCount() {
            return tripCount;
        }

        public int getActiveDates() {
            return activeDates;
        }

        public ScheduleCategory getCategory() {
            return category;
        }

        public List<LocalDate> getExactDates() {
            return exactDates;
        }

        public String getOpeningHours() {
            return openingHours;
        }

        public List<String> getNotes() {
            return notes;
        }

        public double[][] getGridAvg() {
            return gridAvg;
        }

        public int[][] getGridDays() {
            return gridDays;
        }
    }

    public static String mapRouteTypeToOsm(int routeType) {
        if (routeType == 0 || (routeType >= 900 && routeType <= 999)) {
            return "tram";
        }
        if (routeType == 1 || (routeType >= 400 && routeType <= 499)) {
            return "subway";
        }
        if (routeType == 2 || (routeType >= 100 && routeType <= 199)) {
            return "train";
        }
        if (routeType == 4 || routeType == 1000 || routeType == 1200) {
            return "ferry";
        }
        if (routeType == 6 || routeType == 1300) {
            return "aerialway";
        }
        if (routeType == 7 || routeType == 1400) {
            return "funicular";
        }
        if (routeType == 11 || routeType == 800) {
            return "trolleybus";
        }
        return "bus";
    }

    public static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    public static String capitalize(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        return s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
    }
}
