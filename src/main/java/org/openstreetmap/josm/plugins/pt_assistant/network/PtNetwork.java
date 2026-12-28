// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;

/**
 * The public-transport network of a data set in five levels: {@link PtStop stops}, {@link BundleSegment bundle
 * segments} (ways shared by the same set of routes), {@link Leg legs} (stop to stop), {@link Trip trips} (route
 * relations) and {@link Line lines} (route_masters). Immutable once built; {@link #forDataSet} keeps one per data set
 * and rebuilds it after the data changed.
 */
public final class PtNetwork {

    private static final PtNetwork EMPTY = new PtNetwork(List.of(), List.of(), List.of(), List.of(), Map.of(),
        Map.of(), Map.of(), Map.of());
    private static final Map<DataSet, Snapshot> CACHE = new WeakHashMap<>();
    /** For how many routes a network of their own is built before the network of all routes is. */
    private static final int MOST_AROUND = 8;

    private final List<Line> lines;
    private final List<Trip> trips;
    private final List<BundleSegment> segments;
    private final List<PtStop> stops;
    private final Map<Relation, Trip> tripByRelation;
    private final Map<OsmPrimitive, PtStop> stopByPrimitive;
    private final Map<Way, List<BundleSegment>> segmentsByWay;
    private final Map<PtStop, List<Leg>> legsFrom;

    PtNetwork(List<Line> lines, List<Trip> trips, List<BundleSegment> segments, List<PtStop> stops,
        Map<Relation, Trip> tripByRelation, Map<OsmPrimitive, PtStop> stopByPrimitive,
        Map<Way, List<BundleSegment>> segmentsByWay, Map<PtStop, List<Leg>> legsFrom) {
        this.lines = List.copyOf(lines);
        this.trips = List.copyOf(trips);
        this.segments = List.copyOf(segments);
        this.stops = List.copyOf(stops);
        this.tripByRelation = Map.copyOf(tripByRelation);
        this.stopByPrimitive = Map.copyOf(stopByPrimitive);
        this.segmentsByWay = Map.copyOf(segmentsByWay);
        this.legsFrom = Map.copyOf(legsFrom);
    }

    /** Returns the network of the data set's route relations, rebuilt only when the data set changed. */
    public static PtNetwork forDataSet(DataSet data) {
        if (data == null) {
            return EMPTY;
        }
        return snapshotOf(data).get(data);
    }

    private static Snapshot snapshotOf(DataSet data) {
        synchronized (CACHE) {
            return CACHE.computeIfAbsent(data, Snapshot::new);
        }
    }

    /**
     * Returns a network with this route and the routes that share a stop with it: enough for the ways, stops and legs
     * of the route and for the legs of other routes between its stops, and much faster to build than the network of all
     * routes when many are loaded. Its bundle segments and lines are not complete. It is rebuilt only when the data
     * set changed.
     */
    public static PtNetwork forRoute(Relation route) {
        DataSet data = route == null ? null : route.getDataSet();
        if (data == null) {
            return EMPTY;
        }
        return snapshotOf(data).getAround(data, route);
    }

    /** Returns the route and the routes that share a stop, or the stop_area of a stop, with it. */
    static Set<Relation> routesAtStopsOf(Relation route) {
        Set<OsmPrimitive> stops = new LinkedHashSet<>();
        for (RelationMember member : route.getMembers()) {
            if (!StopRoles.isStopLike(member) || !stops.add(member.getMember())) {
                continue;
            }
            for (OsmPrimitive referrer : member.getMember().getReferrers()) {
                if (referrer instanceof Relation area && StopUtils.isStopArea(area)) {
                    area.getMembers().stream().filter(StopRoles::isStopLike).map(RelationMember::getMember).forEach(stops::add);
                }
            }
        }
        Set<Relation> routes = new LinkedHashSet<>();
        routes.add(route);
        for (OsmPrimitive stop : stops) {
            for (OsmPrimitive referrer : stop.getReferrers()) {
                if (referrer instanceof Relation other && other.hasTag("type", "route")) {
                    routes.add(other);
                }
            }
        }
        return routes;
    }

    /** Returns the network of these route relations (not cached). */
    public static PtNetwork build(Collection<Relation> relations) {
        return PtNetworkBuilder.build(relations);
    }

    private static final class Snapshot {
        private final AtomicLong version = new AtomicLong();
        private long builtVersion = -1;
        /** Soft, not weak: painting asks for it all the time, and each garbage collection would have it built again. */
        private SoftReference<PtNetwork> cached = new SoftReference<>(null);
        /** The networks around one route each, of the version {@link #aroundVersion}. */
        private final Map<Relation, SoftReference<PtNetwork>> around = new HashMap<>();
        private long aroundVersion = -1;

        Snapshot(DataSet data) {
            data.addDataSetListener(new DataSetListenerAdapter(event -> version.incrementAndGet()));
        }

        /**
         * Takes the data set's read lock before this monitor, never the other way round: painting holds the read lock
         * and then asks for this monitor, so a thread that held the monitor and waited for the read lock (blocked by
         * a writer in the queue) would be a deadlock.
         */
        PtNetwork get(DataSet data) {
            data.getReadLock().lock();
            try {
                synchronized (this) {
                    long current = version.get();
                    PtNetwork network = cached.get();
                    if (network == null || current != builtVersion) {
                        network = build(new ArrayList<>(data.getRelations()));
                        cached = new SoftReference<>(network);
                        builtVersion = current;
                    }
                    return network;
                }
            } finally {
                data.getReadLock().unlock();
            }
        }

        /** Takes the locks in the order of {@link #get}. */
        PtNetwork getAround(DataSet data, Relation route) {
            data.getReadLock().lock();
            try {
                synchronized (this) {
                    long current = version.get();
                    PtNetwork all = cached.get();
                    if (all != null && current == builtVersion) {
                        return all;
                    }
                    if (current != aroundVersion) {
                        around.clear();
                        aroundVersion = current;
                    }
                    SoftReference<PtNetwork> known = around.get(route);
                    PtNetwork network = known == null ? null : known.get();
                    if (network == null) {
                        if (around.size() >= MOST_AROUND) {
                            // many routes are asked for: one network of all of them is less work
                            return get(data);
                        }
                        network = build(routesAtStopsOf(route));
                        around.put(route, new SoftReference<>(network));
                    }
                    return network;
                }
            } finally {
                data.getReadLock().unlock();
            }
        }
    }

    public List<Line> lines() {
        return lines;
    }

    public List<Trip> trips() {
        return trips;
    }

    public List<BundleSegment> segments() {
        return segments;
    }

    public List<PtStop> stops() {
        return stops;
    }

    /** Returns the trip of a route relation, or null if it is not a (complete) PT route. */
    public Trip trip(Relation route) {
        return tripByRelation.get(route);
    }

    /** Returns the stop that a platform or stop_position belongs to, or null. */
    public PtStop stop(OsmPrimitive platformOrStopPosition) {
        return stopByPrimitive.get(platformOrStopPosition);
    }

    /** Returns the segments that contain the way (in either direction). */
    public List<BundleSegment> segmentsOf(Way way) {
        return segmentsByWay.getOrDefault(way, List.of());
    }

    /** Returns the legs of all trips that leave this stop. */
    public List<Leg> legsFrom(PtStop stop) {
        return legsFrom.getOrDefault(stop, List.of());
    }

    /** Returns the legs of all trips going directly from {@code from} to {@code to}. */
    public List<Leg> legsBetween(PtStop from, PtStop to) {
        return legsFrom(from).stream().filter(l -> l.to().stop() == to).toList();
    }

    /**
     * Where routes go after travelling {@code way} and leaving it at {@code exit}.
     *
     * @param segment the segment containing that way
     * @param index the way's index in the segment: the rest of the segment follows it
     */
    public record Continuation(BundleSegment segment, int index) {

        /** Returns the ways after this one, up to the end of the segment. */
        public List<DirectedWay> after() {
            return segment.ways().subList(index + 1, segment.ways().size());
        }
    }

    /** Returns the segments in which routes travel {@code way} towards {@code exit}, most lines first. */
    public List<Continuation> continuations(Way way, Node exit) {
        List<Continuation> out = new ArrayList<>();
        for (BundleSegment s : segmentsOf(way)) {
            List<DirectedWay> ws = s.ways();
            for (int i = 0; i < ws.size(); i++) {
                if (ws.get(i).way() == way && ws.get(i).exit() == exit) {
                    out.add(new Continuation(s, i));
                }
            }
        }
        out.sort((a, b) -> Integer.compare(b.segment().routes().size(), a.segment().routes().size()));
        return Collections.unmodifiableList(out);
    }
}
