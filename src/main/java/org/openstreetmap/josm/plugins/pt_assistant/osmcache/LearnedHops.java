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

        /** Returns whether the route it comes from follows a GPX track. */
        public boolean trusted() {
            return gpxShare >= TRUSTED_SHARE;
        }

        /** Returns whether its route, stops and ways all exist on the server, so that it means something later. */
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

    /** Returns the key of a stop: its type and id. */
    public static String key(OsmPrimitive stop) {
        return stop == null ? null : OsmCacheDb.typeCode(stop) + stop.getUniqueId();
    }

    /**
     * Computes the share of the route that follows its GPX track.
     *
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
     * Finds the hops of a route, from one placed stop to the next.
     *
     * @param gpxShare see {@link #gpxShare}
     * @return the hops of a route: its legs whose ways join up, from one placed stop to the next. Empty if the
     * route's ways are not all loaded. Call under the read lock.
     */
    public static List<Hop> hopsOf(Relation route, double gpxShare) {
        TripSnap trip = TripSnap.of(route);
        return trip == null ? List.of() : hopsOf(trip, route.getUniqueId(), gpxShare);
    }

    /** Returns the hops of the route with this id, whose trip is {@code trip}. */
    static List<Hop> hopsOf(TripSnap trip, long relationId, double gpxShare) {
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
                out.add(new Hop(relationId, leg.fromPos(), stopKey(from.platformType(), from.platformId()),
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
    public static void clear() {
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

    /**
     * The hops of one route that follow each other: the ways it takes over several stops in a row.
     *
     * @param stops how many stops it covers (the hops plus one)
     * @param wayIds the ways in order of travel, a way that two hops share (at a stop on a junction) once
     * @param trusted whether the route it comes from follows a GPX track
     */
    public record Run(long relationId, int stops, List<Long> wayIds, long learnedAt, boolean trusted) {
    }

    /**
     * Finds the runs of other routes that go over the same stops as the given ones.
     *
     * @param stopKeys the route's stops in order, each by {@link #key}
     * @param from the position in {@code stopKeys} the runs start at
     * @param exclude the route that is being edited: what it taught itself is no help
     * @return the runs of other routes that go over {@code stopKeys[from]}, {@code stopKeys[from + 1]} and on, as
     * many stops in a row as they have in common with it, the longest first
     */
    public static List<Run> runs(List<String> stopKeys, int from, Relation exclude) {
        List<Run> out = new ArrayList<>();
        if (from < 0 || from + 1 >= stopKeys.size()) {
            return out;
        }
        for (Hop first : index.getOrDefault(stopKeys.get(from) + '>' + stopKeys.get(from + 1), List.of())) {
            if (exclude != null && first.relationId() == exclude.getUniqueId()) {
                continue;
            }
            List<Hop> hops = BY_RELATION.getOrDefault(first.relationId(), List.of());
            int at = hops.indexOf(first);
            if (at < 0) {
                continue;
            }
            List<Long> ways = new ArrayList<>(first.wayIds());
            int stops = 2;
            Hop previous = first;
            for (int k = at + 1; k < hops.size() && from + stops < stopKeys.size(); k++) {
                Hop next = hops.get(k);
                String target = stopKeys.get(from + stops);
                if (!sameStop(previous.toKeys(), next.fromKeys()) || !next.toKeys().contains(target)) {
                    break;
                }
                join(ways, next.wayIds());
                stops++;
                previous = next;
            }
            out.add(new Run(first.relationId(), stops, ways, first.learnedAt(), first.trusted()));
        }
        // the longest first, then, as in the index, one that follows a GPX track, then the one learned last
        out.sort(Comparator.comparing(Run::stops, Comparator.reverseOrder())
            .thenComparing(Run::trusted, Comparator.reverseOrder())
            .thenComparing(Run::learnedAt, Comparator.reverseOrder()));
        return out;
    }

    /**
     * Adds the ways of the next hop to those so far. A hop starts with the way its first stop lies on, and so the
     * ways the two hops have in common (the stop's way, and a way next to it where the stop is at a junction) are
     * added once: the longest tail of {@code ways} that is the start of {@code next} is not repeated.
     */
    public static void join(List<Long> ways, List<Long> next) {
        for (int k = Math.min(ways.size(), next.size()); k >= 1; k--) {
            if (ways.subList(ways.size() - k, ways.size()).equals(next.subList(0, k))) {
                ways.addAll(next.subList(k, next.size()));
                return;
            }
        }
        ways.addAll(next);
    }

    private static boolean sameStop(List<String> a, List<String> b) {
        return a.stream().anyMatch(b::contains);
    }

    /**
     * Finds the routes that were learned from and go over a way.
     *
     * @param wayId the id of the way
     * @return the hops of each of those routes, by the id of the route
     */
    public static Map<Long, List<Hop>> over(long wayId) {
        Map<Long, List<Hop>> out = new HashMap<>();
        BY_RELATION.forEach((id, hops) -> {
            if (hops.stream().anyMatch(hop -> hop.wayIds().contains(wayId))) {
                out.put(id, hops);
            }
        });
        return out;
    }

    /** Returns how many routes hops are known from. */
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
     * Finds the ways another route takes between two stops.
     *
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
     * Finds the ways of the best learned hop between two stops.
     *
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
                    || (!ways.isEmpty() && !touch(ways.get(ways.size() - 1), w))) {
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
        return org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils.shareNode(a, b);
    }
}
