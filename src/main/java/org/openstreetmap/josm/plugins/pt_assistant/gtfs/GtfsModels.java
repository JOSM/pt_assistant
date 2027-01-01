// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Immutable data models for GTFS routes, stops, stop-pattern variants, shapes, and schedules.
 */
public final class GtfsModels {

    /** Several spaces, or one that is not an ordinary space, such as a tab or a no-break space. */
    private static final Pattern SPACES = Pattern.compile("\\s{2,}|[\\t\\n\\r\\u00a0]", Pattern.UNICODE_CHARACTER_CLASS);

    private static final Pattern TRAILING_DIGITS = Pattern.compile("([0-9]+)$");

    private GtfsModels() {
    }

    public static final class GtfsRoute {
        private final String routeId;
        private final String shortName;
        private final String longName;
        private final int routeType;
        private final String color;
        private final String textColor;
        private final String agencyId;

        public GtfsRoute(String routeId, String shortName, String longName, int routeType, String color) {
            this(routeId, shortName, longName, routeType, color, "");
        }

        public GtfsRoute(
            String routeId,
            String shortName,
            String longName,
            int routeType,
            String color,
            String textColor
        ) {
            this(routeId, shortName, longName, routeType, color, textColor, "");
        }

        /**
         * Creates a route of a feed.
         *
         * @param routeId the route_id
         * @param shortName the public number
         * @param longName the long name
         * @param routeType the GTFS route_type
         * @param color the colour, without #
         * @param textColor the colour of the text on it, without #
         * @param agencyId the agency_id of who runs it; empty if the feed does not tell
         */
        public GtfsRoute(
            String routeId,
            String shortName,
            String longName,
            int routeType,
            String color,
            String textColor,
            String agencyId
        ) {
            this.agencyId = safe(agencyId);
            this.routeId = safe(routeId);
            this.shortName = safe(shortName);
            this.longName = singleSpaced(longName);
            this.routeType = routeType;
            this.color = safe(color);
            this.textColor = safe(textColor);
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

        public String getTextColor() {
            return textColor;
        }

        /** Returns the agency_id of who runs the route; empty if the feed does not tell. */
        public String getAgencyId() {
            return agencyId;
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

    /**
     * Groups one or more GTFS {@link GtfsRoute} entries into a single logical transit line
     * (for operators like De Lijn that emit separate {@code route_id}s per direction).
     */
    public static final class GtfsLine {
        private final String lineId;
        private final String network;
        private final String shortName;
        private final String longName;
        private final String osmRouteType;
        private final List<GtfsRoute> routes;

        public GtfsLine(
            String lineId,
            String network,
            String shortName,
            String longName,
            String osmRouteType,
            List<GtfsRoute> routes
        ) {
            this.lineId = safe(lineId);
            this.network = safe(network);
            this.shortName = safe(shortName);
            this.longName = singleSpaced(longName);
            this.osmRouteType = safe(osmRouteType);
            this.routes = Collections.unmodifiableList(new ArrayList<>(routes));
        }

        public String getLineId() {
            return lineId;
        }

        public String getNetwork() {
            return network;
        }

        public String getShortName() {
            return shortName;
        }

        public String getLongName() {
            return longName;
        }

        public String getOsmRouteType() {
            return osmRouteType;
        }

        public List<GtfsRoute> getRoutes() {
            return routes;
        }

        public List<String> getRouteIds() {
            List<String> ids = new ArrayList<>(routes.size());
            for (GtfsRoute r : routes) {
                ids.add(r.getRouteId());
            }
            return ids;
        }

        public String getDisplayLabel() {
            String mode = capitalize(osmRouteType.isEmpty() ? "bus" : osmRouteType);
            String ref = shortName.isEmpty() ? lineId : shortName;
            String suffix = network.isEmpty() ? lineId : network + " · " + lineId;
            if (longName.isEmpty()) {
                return mode + " " + ref + " (" + suffix + ")";
            }
            return mode + " " + ref + " — " + longName + " (" + suffix + ")";
        }

        @Override
        public String toString() {
            return getDisplayLabel();
        }

        public static List<GtfsLine> groupRoutes(List<GtfsRoute> routes, GtfsOperatorProfile profile) {
            if (routes == null || routes.isEmpty()) {
                return List.of();
            }
            GtfsOperatorProfile active = profile != null ? profile : GtfsOperatorProfile.GENERIC;
            // two operators can have a line with the same id
            Map<List<String>, List<GtfsRoute>> grouped = new LinkedHashMap<>();
            for (GtfsRoute r : routes) {
                String lineKey = active.resolveLineId(r.getRouteId());
                if (lineKey.isEmpty()) {
                    lineKey = r.getRouteId();
                }
                String agency = active.getAgencies().containsKey(r.getAgencyId()) ? r.getAgencyId() : "";
                grouped.computeIfAbsent(List.of(lineKey, agency), k -> new ArrayList<>()).add(r);
            }

            List<GtfsLine> lines = new ArrayList<>(grouped.size());
            for (Map.Entry<List<String>, List<GtfsRoute>> entry : grouped.entrySet()) {
                String lid = entry.getKey().get(0);
                List<GtfsRoute> members = entry.getValue();
                Set<String> shortNames = new LinkedHashSet<>();
                Set<String> longNames = new LinkedHashSet<>();
                for (GtfsRoute r : members) {
                    if (!r.getShortName().isEmpty()) {
                        shortNames.add(r.getShortName());
                    }
                    if (!r.getLongName().isEmpty()) {
                        longNames.add(r.getLongName());
                    }
                }
                String joinedShort = String.join(" / ", shortNames);
                String joinedLong = String.join(" / ", longNames);
                String mode = members.get(0).getOsmRouteType();
                String net = active.resolveNetwork(lid);
                lines.add(new GtfsLine(lid, net, joinedShort, joinedLong, mode, members));
            }

            lines.sort(Comparator
                .comparing((GtfsLine l) -> numericSortKey(l.getShortName()))
                .thenComparing(GtfsLine::getShortName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(GtfsLine::getNetwork)
                .thenComparing(GtfsLine::getLineId));
            return lines;
        }

        private static int numericSortKey(String s) {
            if (s == null || s.isEmpty()) {
                return Integer.MAX_VALUE;
            }
            int end = 0;
            while (end < s.length() && Character.isDigit(s.charAt(end))) {
                end++;
            }
            if (end == 0) {
                return Integer.MAX_VALUE;
            }
            try {
                return Integer.parseInt(s.substring(0, end));
            } catch (NumberFormatException ignored) {
                return Integer.MAX_VALUE;
            }
        }
    }

    public static final class GtfsStop {
        private final String stopId;
        private final String stopCode;
        private final String stopName;
        private final double lat;
        private final double lon;
        private final String zoneId;
        private final String parentStation;

        public GtfsStop(String stopId, String stopCode, String stopName, double lat, double lon) {
            this(stopId, stopCode, stopName, lat, lon, "");
        }

        public GtfsStop(String stopId, String stopCode, String stopName, double lat, double lon, String zoneId) {
            this(stopId, stopCode, stopName, lat, lon, zoneId, "");
        }

        GtfsStop(String stopId, String stopCode, String stopName, double lat, double lon, String zoneId,
            String parentStation) {
            this.parentStation = safe(parentStation);
            this.stopId = safe(stopId);
            this.stopCode = safe(stopCode);
            this.stopName = stopName == null ? "" : stopName;
            this.lat = lat;
            this.lon = lon;
            this.zoneId = safe(zoneId);
        }

        /** Returns the stop_id of the station this stop is a part of, or an empty string. */
        public String getParentStation() {
            return parentStation;
        }

        public String getZoneId() {
            return zoneId;
        }

        public String getStopId() {
            return stopId;
        }

        public String getStopCode() {
            return stopCode;
        }

        public String getStopName() {
            return stopName.trim();
        }

        String getRawStopName() {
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
        private final List<String> tripIds;
        private final String shapeId;
        private final String headsign;
        private final List<GtfsVariant> subVariants;
        private final List<GtfsVariant> bayVariants;

        public GtfsVariant(String routeId, List<String> stopIds, int tripCount, String shapeId, String headsign) {
            this(routeId, stopIds, tripCount, shapeId, headsign, List.of());
        }

        GtfsVariant(String routeId, List<String> stopIds, int tripCount, String shapeId, String headsign,
            List<String> tripIds) {
            this(routeId, stopIds, tripCount, shapeId, headsign, tripIds, List.of(), List.of());
        }

        private GtfsVariant(String routeId, List<String> stopIds, int tripCount, String shapeId, String headsign,
            List<String> tripIds, List<GtfsVariant> subVariants, List<GtfsVariant> bayVariants) {
            this.routeId = safe(routeId);
            this.stopIds = List.copyOf(stopIds);
            this.tripCount = tripCount;
            this.tripIds = List.copyOf(tripIds);
            this.shapeId = safe(shapeId);
            this.headsign = safe(headsign);
            this.subVariants = List.copyOf(subVariants);
            this.bayVariants = List.copyOf(bayVariants);
        }

        /**
         * Returns the shorter variants of the same route that run over a part of these stops and were left out of
         * the list for that reason; most trips first.
         */
        public List<GtfsVariant> getSubVariants() {
            return subVariants;
        }

        /** Returns this variant, with the shorter variants that it stands for. */
        public GtfsVariant withSubVariants(List<GtfsVariant> shorter) {
            return new GtfsVariant(routeId, stopIds, tripCount, shapeId, headsign, tripIds, shorter, bayVariants);
        }

        /**
         * Returns the variants this one stands for because they differ only in the bay where they start or end, most
         * trips first; empty if it stands for itself only.
         */
        public List<GtfsVariant> getBayVariants() {
            return bayVariants;
        }

        /** Returns {@link #getBayVariants()}, or this variant if there are none. */
        List<GtfsVariant> bayVariantsOrSelf() {
            return bayVariants.isEmpty() ? List.of(this) : bayVariants;
        }

        /** Returns the ids of the stops of this variant and of those it stands for. */
        public Set<String> getAllStopIds() {
            Set<String> ids = new LinkedHashSet<>(stopIds);
            bayVariants.forEach(v -> ids.addAll(v.stopIds));
            return ids;
        }

        /** Returns this variant with the trips of all of {@code bays}, which differ only in the bay of a terminus. */
        GtfsVariant withBayVariants(List<GtfsVariant> bays) {
            List<String> trips = new ArrayList<>();
            bays.forEach(v -> trips.addAll(v.tripIds));
            return new GtfsVariant(routeId, stopIds, bays.stream().mapToInt(GtfsVariant::getTripCount).sum(), shapeId,
                headsign, trips, subVariants, bays);
        }

        /** Returns this variant with the stops and the shape of {@code bay}, one of {@link #getBayVariants()}. */
        GtfsVariant atBay(GtfsVariant bay) {
            return bay == this || bay.stopIds.equals(stopIds) ? this : new GtfsVariant(routeId, bay.stopIds, tripCount,
                bay.shapeId, bay.headsign, tripIds, subVariants, bayVariants);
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

        public List<String> getTripIds() {
            return tripIds;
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
        private final String interval;
        private final String duration;
        private final double distanceKm;
        private final List<String> notes;
        private final double[][] gridAvg;
        private final int[][] gridDays;
        private final List<Integer> departureMinutes;
        private final LocalDate firstDate;
        private final LocalDate lastDate;
        private final LocalDate feedFirstDate;
        private final LocalDate feedLastDate;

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
            this(variantIndex, tripCount, activeDates, category, exactDates,
                openingHours, "", "", 0.0, notes, gridAvg, gridDays);
        }

        public GtfsVariantSchedule(
            int variantIndex,
            int tripCount,
            int activeDates,
            ScheduleCategory category,
            List<LocalDate> exactDates,
            String openingHours,
            String interval,
            String duration,
            double distanceKm,
            List<String> notes,
            double[][] gridAvg,
            int[][] gridDays
        ) {
            this(variantIndex, tripCount, activeDates, category, exactDates,
                openingHours, interval, duration, distanceKm, notes, gridAvg, gridDays, List.of());
        }

        public GtfsVariantSchedule(
            int variantIndex,
            int tripCount,
            int activeDates,
            ScheduleCategory category,
            List<LocalDate> exactDates,
            String openingHours,
            String interval,
            String duration,
            double distanceKm,
            List<String> notes,
            double[][] gridAvg,
            int[][] gridDays,
            List<Integer> departureMinutes
        ) {
            this(variantIndex, tripCount, activeDates, category, exactDates, openingHours, interval, duration,
                distanceKm, notes, gridAvg, gridDays, departureMinutes, null, null, null, null);
        }

        /**
         * Creates the schedule of a variant with the dates it runs and the dates the feed covers.
         *
         * @param firstDate the first date the variant runs on; null if the feed gives no dates
         * @param lastDate the last date it runs on
         * @param feedFirstDate the first date the feed gives for the operator
         * @param feedLastDate the last date the feed gives for the operator
         */
        public GtfsVariantSchedule(
            int variantIndex,
            int tripCount,
            int activeDates,
            ScheduleCategory category,
            List<LocalDate> exactDates,
            String openingHours,
            String interval,
            String duration,
            double distanceKm,
            List<String> notes,
            double[][] gridAvg,
            int[][] gridDays,
            List<Integer> departureMinutes,
            LocalDate firstDate,
            LocalDate lastDate,
            LocalDate feedFirstDate,
            LocalDate feedLastDate
        ) {
            this.firstDate = firstDate;
            this.lastDate = lastDate;
            this.feedFirstDate = feedFirstDate;
            this.feedLastDate = feedLastDate;
            this.variantIndex = variantIndex;
            this.tripCount = tripCount;
            this.activeDates = activeDates;
            this.category = category;
            this.exactDates = Collections.unmodifiableList(exactDates);
            this.openingHours = safe(openingHours);
            this.interval = safe(interval);
            this.duration = safe(duration);
            this.distanceKm = Double.isFinite(distanceKm) && distanceKm > 0 ? distanceKm : 0.0;
            this.notes = Collections.unmodifiableList(notes);
            this.gridAvg = gridAvg;
            this.gridDays = gridDays;
            this.departureMinutes = departureMinutes == null ? List.of() : Collections.unmodifiableList(departureMinutes);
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

        public String getInterval() {
            return interval;
        }

        public String getDuration() {
            return duration;
        }

        public double getDistanceKm() {
            return distanceKm;
        }

        public String getFormattedDistanceKm() {
            return distanceKm > 0 ? String.format(Locale.ROOT, "%.1f", distanceKm) : "";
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

        public List<Integer> getDepartureMinutes() {
            return departureMinutes;
        }

        /** Returns the first date the variant runs on, null if the feed gives no dates. */
        public LocalDate getFirstDate() {
            return firstDate;
        }

        /** Returns the last date the variant runs on, null if the feed gives no dates. */
        public LocalDate getLastDate() {
            return lastDate;
        }

        /** Returns the first date the feed gives for the operator, null if it gives none. */
        public LocalDate getFeedFirstDate() {
            return feedFirstDate;
        }

        /** Returns the last date the feed gives for the operator, null if it gives none. */
        public LocalDate getFeedLastDate() {
            return feedLastDate;
        }

        /** Returns the days from the first to the last date the variant runs on, both counted; 0 without dates. */
        public int getLifespanDays() {
            return firstDate == null || lastDate == null ? 0
                : (int) java.time.temporal.ChronoUnit.DAYS.between(firstDate, lastDate) + 1;
        }

        /**
         * Tells whether the variant runs for a short time only.
         *
         * @param maxDays the longest lifespan in days that counts as short; 0 or less: none does
         * @return whether the variant runs for a short time only, see {@link GtfsScheduleAnalyzer#isShortLived}
         */
        public boolean isShortLived(int maxDays) {
            return GtfsScheduleAnalyzer.isShortLived(firstDate, lastDate, feedFirstDate, feedLastDate, maxDays);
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
        if (routeType == 12 || routeType == 405) {
            return "monorail";
        }
        if (routeType >= 200 && routeType <= 299) {
            return "coach";
        }
        return "bus";
    }

    public static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    /**
     * Returns a name without the spaces that are too many: feeds have names such as "Rodovia  Régis Bittencourt", and
     * a rule that takes a word out of a name can leave the spaces on both sides of it.
     *
     * @param name a name, may be null
     * @return the name with one space wherever it has several, and none at its ends
     */
    public static String singleSpaced(String name) {
        return name == null ? "" : SPACES.matcher(name).replaceAll(" ").trim();
    }

    public static String capitalize(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        return s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
    }
}
