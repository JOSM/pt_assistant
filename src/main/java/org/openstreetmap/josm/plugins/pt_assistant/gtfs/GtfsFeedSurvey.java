// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.sql.SQLException;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile.AgencyTags;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheSeeder;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmStopBboxFetcher;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.RightAndLefthandTraffic;

/**
 * What a feed and the OSM stops in its area tell about how the feed is best set up: which tag has the reference of the
 * stops, what that is in the feed, and how the operators are written.
 *
 * @param stops the stops of the feed
 * @param platforms how many OSM stops were looked at
 * @param keys for each identifier tag of those, how often it holds a stop of the feed; the best one first
 * @param rule how a tag follows from a part of the stop_id; null if that was not found
 * @param operators the values of {@code operator} in OSM, and how often each was seen
 * @param refKeys the {@code ref:*} tags of the OSM stops, and how often each was seen
 * @param linePrefixes the capitals before line numbers in route_ref, and how often each was seen
 * @param leftHand whether vehicles drive on the left there; null if not known
 * @param area the area to download for this feed; null if its stops have no coordinates
 * @param lastDownload when that area was downloaded completely; null if it was not
 */
record GtfsFeedSurvey(List<GtfsStop> stops, int platforms, List<GtfsStopKeyDetector.Finding> keys,
    GtfsStopRefRuleDetector.Finding rule, Map<String, Integer> operators, Map<String, Integer> refKeys,
    Map<String, Integer> linePrefixes,
    Boolean leftHand, BBox area, Instant lastDownload) {

    /** With fewer OSM stops than this in the cache, those of one busy spot are downloaded. */
    private static final int ENOUGH_PLATFORMS = 30;
    /** More stops than this do not tell more. */
    private static final int MAX_PLATFORMS = 2000;
    /** How often a busy server is asked. */
    private static final int ATTEMPTS = 3;
    /** An abbreviation and a line number. A single letter is more likely a part of the number. */
    private static final Pattern LINE_PREFIX = Pattern.compile("(\\p{Lu}{2,5}) ?\\d.*");
    /** How often an abbreviation is seen before it is taken for one. */
    private static final int ENOUGH_PREFIXES = 2;
    private static final long PAUSE_MILLIS = 5_000;
    /** The size of the spot to look at, in degrees. */
    private static final double SPOT_DEG = 0.04;

    /**
     * Looks at a feed and at the OSM stops in its area. Run it on the cache thread: if the cache has hardly any stops
     * there, those of one busy spot are downloaded.
     *
     * @param feedId the id of the feed
     * @param feed the feed
     * @param profile the profile in use
     * @param modes the modes of transport of the feed
     * @return what was found
     * @throws SQLException if the feed or the cache cannot be read
     */
    static GtfsFeedSurvey make(String feedId, DuckDbGtfsFeed feed, GtfsOperatorProfile profile, Set<String> modes)
        throws SQLException {
        List<GtfsStop> stops = List.copyOf(feed.loadAllStops().values());
        BBox box = OsmCacheDb.feedBBox(feedId);
        if (box == null) {
            box = OsmCacheDb.syncGtfsStops(feedId, feed, profile);
        }
        if (box == null) {
            return of(stops, List.of(), Map.of(), profile, null, null);
        }
        BBox area = OsmCacheSeeder.area(box);
        List<Node> osm = platforms(OsmCacheDb.loadCachedStopsInBbox(area));
        BBox spot = busiestSpot(stops);
        if (osm.size() < ENOUGH_PLATFORMS && spot != null && OsmCacheDb.latestCoveringStopBboxFetch(spot) == null) {
            int attempts = 1;
            while (OsmStopBboxFetcher.downloadSample(spot) && attempts < ATTEMPTS && pause()) {
                attempts++;
            }
            osm = platforms(OsmCacheDb.loadCachedStopsInBbox(area));
        }
        return of(stops, osm, OsmCacheDb.countRouteOperators(), profile, area, OsmCacheDb.latestAreaFetch(area, modes));
    }

    /** Waits a little; returns false if the thread is to stop. */
    private static boolean pause() {
        try {
            Thread.sleep(PAUSE_MILLIS);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Looks at the stops of a feed and at OSM stops.
     *
     * @param stops the stops of the feed
     * @param osm the OSM stops in its area; they are in no data set yet
     * @param routeOperators the operators of OSM routes, and how often each was seen
     * @param profile the profile in use
     * @param area the area to download
     * @param lastDownload when it was downloaded
     * @return what was found
     */
    static GtfsFeedSurvey of(List<GtfsStop> stops, List<Node> osm, Map<String, Integer> routeOperators,
        GtfsOperatorProfile profile, BBox area, Instant lastDownload) {
        DataSet data = new DataSet();
        Map<String, Integer> operators = new HashMap<>(routeOperators);
        Map<String, Integer> refKeys = new HashMap<>();
        Map<String, Integer> linePrefixes = new HashMap<>();
        int step = Math.max(1, osm.size() / MAX_PLATFORMS);
        for (int i = 0; i < osm.size(); i++) {
            Node n = osm.get(i);
            if (n.hasKey("operator")) {
                for (String o : n.get("operator").split(";")) {
                    operators.merge(o.trim(), 1, Integer::sum);
                }
            }
            n.keySet().stream().filter(k -> k.startsWith("ref:")).forEach(k -> refKeys.merge(k, 1, Integer::sum));
            for (String line : GtfsStopChangeAnalyzer.parseTokens(n.get("route_ref"))) {
                Matcher m = LINE_PREFIX.matcher(line);
                if (m.matches()) {
                    linePrefixes.merge(m.group(1), 1, Integer::sum);
                }
            }
            if (i % step == 0) {
                data.addPrimitive(n);
            }
        }
        return new GtfsFeedSurvey(stops, data.getNodes().size(),
            GtfsStopKeyDetector.scan(data, stops).stream().filter(f -> f.matches() > 0).toList(),
            GtfsStopRefRuleDetector.propose(data, stops, profile), operators, refKeys, linePrefixes, drivesLeft(stops), area,
            lastDownload);
    }

    private static List<Node> platforms(Collection<OsmCacheDb.CachedStopRow> rows) {
        List<Node> out = new ArrayList<>();
        for (OsmCacheDb.CachedStopRow row : rows) {
            Node n = new Node(new LatLon(row.lat(), row.lon()));
            row.tags().forEach(n::put);
            if (GtfsOsmIntegrator.isOsmPlatform(n)) {
                out.add(n);
            }
        }
        return out;
    }

    /** Returns the box of the grid with the most stops, or null if none has coordinates. */
    static BBox busiestSpot(List<GtfsStop> stops) {
        Map<List<Long>, Integer> cells = new LinkedHashMap<>();
        for (GtfsStop s : stops) {
            if (s.hasValidCoords()) {
                cells.merge(List.of((long) Math.floor(s.getLat() / SPOT_DEG), (long) Math.floor(s.getLon() / SPOT_DEG)),
                    1, Integer::sum);
            }
        }
        return cells.entrySet().stream().max(Map.Entry.comparingByValue()).map(e -> {
            double lat = e.getKey().get(0) * SPOT_DEG;
            double lon = e.getKey().get(1) * SPOT_DEG;
            return new BBox(Math.max(-90, lat), Math.max(-180, lon), Math.min(90, lat + SPOT_DEG),
                Math.min(180, lon + SPOT_DEG));
        }).orElse(null);
    }

    private static Boolean drivesLeft(List<GtfsStop> stops) {
        try {
            return stops.stream().filter(GtfsStop::hasValidCoords).findFirst()
                .map(s -> !RightAndLefthandTraffic.isRightHandTraffic(new LatLon(s.getLat(), s.getLon()))).orElse(null);
        } catch (RuntimeException e) {
            // JOSM has not loaded its boundaries
            Logging.trace(e);
            return null;
        }
    }

    /** Returns the tag, other than those of GTFS itself, that clearly holds the stops of the feed; null if none does. */
    GtfsStopKeyDetector.Finding bestKey() {
        return keys.stream().filter(f -> !f.key().startsWith("gtfs") && f.matches() >= GtfsStopKeyDetector.MIN_MATCHES
            && f.matches() >= GtfsStopKeyDetector.MIN_SHARE * f.platforms()).findFirst().orElse(null);
    }

    /**
     * Returns the tags for an agency, written as in OSM if it is known there.
     *
     * @param agencyName the name of the agency in the feed
     * @return the tags to propose
     */
    AgencyTags propose(String agencyName) {
        String operator = mostUsed(operators, agencyName, "");
        AgencyTags plain = AgencyTags.proposedFor(operator == null ? agencyName : operator);
        String key = mostUsed(refKeys, agencyName, "ref:");
        if (key == null) {
            key = mostUsed(refKeys, plain.operator(), "ref:");
        }
        return new AgencyTags(agencyName, plain.operator(), key == null ? plain.refKey() : key,
            abbreviation(agencyName));
    }

    /** Returns the name or its initials, if mappers put that before line numbers in route_ref; else nothing. */
    private String abbreviation(String agencyName) {
        String initials = Pattern.compile("[^\\p{L}]+").splitAsStream(agencyName).filter(w -> !w.isEmpty())
            .map(w -> w.substring(0, 1)).collect(Collectors.joining()).toUpperCase(Locale.ROOT);
        return Stream.of(agencyName.trim(), initials)
            .filter(a -> linePrefixes.getOrDefault(a, 0) >= ENOUGH_PREFIXES).findFirst().orElse("");
    }

    /** Returns the text seen most that is the name, apart from case, accents, spaces and the like; null if none is. */
    private static String mostUsed(Map<String, Integer> seen, String name, String prefix) {
        String wanted = simplified(name);
        return wanted.isEmpty() ? null : seen.entrySet().stream()
            .filter(e -> e.getKey().startsWith(prefix) && simplified(e.getKey().substring(prefix.length())).equals(wanted))
            .max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey(
                Comparator.reverseOrder()))).map(Map.Entry::getKey).orElse(null);
    }

    static String simplified(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFD).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "");
    }
}
