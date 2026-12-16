// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;

/**
 * What the routes a mapper created or fixed teach about the network: the ways between two consecutive stops (a hop).
 * A hop is trusted when its route follows a GPX track for at least {@link #TRUSTED_SHARE} of its length. Another
 * route that runs between the same two stops can take the same ways.
 *
 * <p>The hops are kept in memory for lookups on the event dispatch thread; those whose stops and ways exist on the
 * server (positive ids) are also stored in the cache, see {@link OsmCacheDb#storeLearnedHops}.
 */
public final class LearnedHops {

    /** A route that follows a GPX track for at least this share of its length is trusted. */
    public static final double TRUSTED_SHARE = 0.97;

    /**
     * The ways between two consecutive stops of a route.
     *
     * @param fromPos the position of the first stop among the route's stops
     * @param fromPlatform the first stop's platform as type and id ({@code n123}), or null
     * @param fromPosition the first stop's stop_position, or null
     * @param wayIds the ways in order of travel, from the way the first stop lies on to the one the second lies on;
     *        for a stop where two ways meet, both of them
     * @param gpxShare the share of the route's length that follows a GPX track, NaN if there was no track for it
     * @param learnedAt when it was learned, in milliseconds
     */
    public record Hop(long relationId, int fromPos, String fromPlatform, String fromPosition, String toPlatform,
        String toPosition, List<Long> wayIds, double lengthMetres, double gpxShare, long learnedAt) {

        public Hop {
            wayIds = List.copyOf(wayIds);
        }

        /** @return whether the route it comes from follows a GPX track */
        public boolean trusted() {
            return gpxShare >= TRUSTED_SHARE;
        }

        /** @return whether its route, stops and ways all exist on the server, so that it means something later */
        public boolean persistent() {
            return relationId > 0 && wayIds.stream().allMatch(id -> id > 0)
                && List.of(fromKeys(), toKeys()).stream().allMatch(keys -> !keys.isEmpty());
        }

        List<String> fromKeys() {
            return serverKeys(fromPlatform, fromPosition);
        }

        List<String> toKeys() {
            return serverKeys(toPlatform, toPosition);
        }

        private static List<String> serverKeys(String platform, String position) {
            List<String> out = new ArrayList<>(2);
            for (String key : new String[] {platform, position}) {
                if (key != null && !key.contains("-")) {
                    out.add(key);
                }
            }
            return out;
        }
    }

    private static final Map<Long, List<Hop>> BY_RELATION = new ConcurrentHashMap<>();
    /** "from>to" (either stop by its platform or its stop_position) to the hops between them. */
    private static volatile Map<String, List<Hop>> index = Map.of();

    private LearnedHops() {
    }

    /** @return the key of a stop: its type and id */
    public static String key(OsmPrimitive stop) {
        return stop == null ? null : OsmCacheDb.typeCode(stop) + stop.getUniqueId();
    }

    /**
     * @param tracks the GPX tracks that are loaded
     * @return the share of the route's length that follows its track: the track named by the route's tags, else the
     * one it follows best if it is trusted then. NaN when there is no such track. Call under the read lock.
     */
    public static double gpxShare(Relation route, List<TrackEntry> tracks) {
        if (tracks == null || tracks.isEmpty()) {
            return Double.NaN;
        }
        GpxRouteComparison.OsmShape shape = GpxRouteComparison.osmShape(route);
        if (shape == null || shape.points().size() < 2) {
            return Double.NaN;
        }
        TrackEntry named = GpxRouteComparison.findTagMatchedTrack(route, tracks);
        if (named != null) {
            return GpxRouteComparison.followShare(shape.points(), named, GpxRouteComparison.DEFAULT_WAY_THRESHOLD_METRES);
        }
        BBox box = new BBox();
        for (LatLon p : shape.points()) {
            box.add(p);
        }
        double best = Double.NaN;
        for (TrackEntry t : tracks) {
            if (t.bbox() != null && t.bbox().intersects(box)) {
                double share = GpxRouteComparison.followShare(shape.points(), t,
                    GpxRouteComparison.DEFAULT_WAY_THRESHOLD_METRES);
                if (share >= TRUSTED_SHARE && !(share <= best)) {
                    best = share;
                }
            }
        }
        // a track that happens to be loaded and is not the route's own says nothing against the route
        return best;
    }

    /**
     * @param gpxShare see {@link #gpxShare}
     * @return the hops of a route: its legs whose ways join up, from one placed stop to the next. Empty if the
     * route's ways are not all loaded. Call under the read lock.
     */
    public static List<Hop> hopsOf(Relation route, double gpxShare) {
        TripSnap trip = TripSnap.of(route);
        if (trip == null) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        List<Hop> out = new ArrayList<>();
        for (TripSnap.LegRow leg : trip.legs()) {
            if (leg.gap() || leg.fromPos() < 0 || leg.toPos() < 0 || leg.wayFrom() < 0 || leg.wayTo() < leg.wayFrom()
                || leg.wayTo() >= trip.ways().size()) {
                continue;
            }
            // a stop at the node where two ways meet lies on either: the way before and the way after go along
            int start = leg.wayFrom() > 0 && trip.ways().get(leg.wayFrom()).linked() ? leg.wayFrom() - 1 : leg.wayFrom();
            int end = leg.wayTo() + 1 < trip.ways().size() && trip.ways().get(leg.wayTo() + 1).linked()
                ? leg.wayTo() + 1 : leg.wayTo();
            List<Long> ways = new ArrayList<>();
            boolean joined = end > start;
            for (int w = start; w <= end; w++) {
                TripSnap.WayRow row = trip.ways().get(w);
                joined &= w == start || row.linked();
                ways.add(row.wayId());
            }
            TripSnap.StopRow from = trip.stops().get(leg.fromPos());
            TripSnap.StopRow to = trip.stops().get(leg.toPos());
            if (joined) {
                out.add(new Hop(route.getUniqueId(), leg.fromPos(), stopKey(from.platformType(), from.platformId()),
                    stopKey("n", from.stopPositionId()), stopKey(to.platformType(), to.platformId()),
                    stopKey("n", to.stopPositionId()), ways, leg.lengthMetres(), gpxShare, now));
            }
        }
        return out;
    }

    private static String stopKey(String type, Long id) {
        return type == null || id == null ? null : type + id;
    }

    /** Replaces what is known from these routes; an empty list forgets a route. */
    public static void learn(Map<Long, List<Hop>> hopsByRelation) {
        hopsByRelation.forEach((id, hops) -> {
            if (hops.isEmpty()) {
                BY_RELATION.remove(id);
            } else {
                BY_RELATION.put(id, List.copyOf(hops));
            }
        });
        rebuild();
    }

    /** Forgets everything; for tests. */
    static void clear() {
        BY_RELATION.clear();
        rebuild();
    }

    private static synchronized void rebuild() {
        Map<String, List<Hop>> fresh = new HashMap<>();
        for (List<Hop> hops : BY_RELATION.values()) {
            for (Hop h : hops) {
                for (String from : new String[] {h.fromPlatform(), h.fromPosition()}) {
                    for (String to : new String[] {h.toPlatform(), h.toPosition()}) {
                        if (from != null && to != null) {
                            fresh.computeIfAbsent(from + '>' + to, k -> new ArrayList<>()).add(h);
                        }
                    }
                }
            }
        }
        // the best first: a route that follows a GPX track, then the one learned last
        fresh.values().forEach(list -> list.sort(Comparator.comparing((Hop h) -> !h.trusted())
            .thenComparing(Comparator.comparingLong(Hop::learnedAt).reversed())));
        index = fresh;
    }

    /** @return how many routes hops are known from */
    public static int routeCount() {
        return BY_RELATION.size();
    }

    /**
     * The ways a learned hop runs between two stops.
     *
     * @param ways the ways strictly between the two stops' ways, in order of travel
     * @param trusted whether the route they were learned from follows a GPX track
     */
    public record Path(List<Way> ways, boolean trusted, long relationId) {
    }

    /**
     * @param from the stop the leg starts at (a platform or a stop_position)
     * @param fromWay the way that stop lies on
     * @param exclude the route that is being edited: what it taught itself is no help
     * @return the ways another route takes from {@code fromWay} to {@code toWay} between these two stops, if they
     * are all loaded and still join up; null if nothing usable is known
     */
    public static Path between(OsmPrimitive from, Way fromWay, OsmPrimitive to, Way toWay, Relation exclude) {
        DataSet data = fromWay == null ? null : fromWay.getDataSet();
        if (data == null || from == null || to == null || toWay == null || fromWay == toWay) {
            return null;
        }
        // sorted already: trusted hops first, then the ones learned last
        List<Hop> candidates = index.getOrDefault(key(from) + '>' + key(to), List.of());
        for (Hop h : candidates) {
            if (exclude != null && h.relationId() == exclude.getUniqueId()) {
                continue;
            }
            int start = h.wayIds().indexOf(fromWay.getUniqueId());
            int end = h.wayIds().lastIndexOf(toWay.getUniqueId());
            if (start < 0 || end <= start) {
                continue;
            }
            List<Way> ways = new ArrayList<>();
            Way previous = fromWay;
            boolean usable = true;
            for (int i = start + 1; i <= end && usable; i++) {
                OsmPrimitive p = data.getPrimitiveById(h.wayIds().get(i), OsmPrimitiveType.WAY);
                usable = p instanceof Way w && w.isUsable() && w.getNodesCount() >= 2 && touch(previous, w);
                if (usable) {
                    previous = (Way) p;
                    if (i < end) {
                        ways.add(previous);
                    }
                }
            }
            if (usable) {
                return new Path(List.copyOf(ways), h.trusted(), h.relationId());
            }
        }
        return null;
    }

    /**
     * @param data where the ways must be loaded
     * @param exclude the id of a route whose own hops do not count, or 0
     * @return all the ways of the best learned hop between two stops, in order of travel, if they are loaded and
     * still join up; null if nothing usable is known. Where a stop lies at the node where two ways meet, the way
     * before or after it is among them.
     */
    public static List<Way> ways(OsmPrimitive from, OsmPrimitive to, DataSet data, long exclude) {
        if (data == null || from == null || to == null) {
            return null;
        }
        for (Hop h : index.getOrDefault(key(from) + '>' + key(to), List.of())) {
            if (h.relationId() == exclude) {
                continue;
            }
            List<Way> ways = new ArrayList<>();
            for (long id : h.wayIds()) {
                OsmPrimitive p = data.getPrimitiveById(id, OsmPrimitiveType.WAY);
                if (!(p instanceof Way w) || !w.isUsable() || w.getNodesCount() < 2
                    || !ways.isEmpty() && !touch(ways.get(ways.size() - 1), w)) {
                    ways = null;
                    break;
                }
                ways.add(w);
            }
            if (ways != null) {
                return ways;
            }
        }
        return null;
    }

    private static boolean touch(Way a, Way b) {
        return a.getNodes().stream().anyMatch(b::containsNode);
    }
}
