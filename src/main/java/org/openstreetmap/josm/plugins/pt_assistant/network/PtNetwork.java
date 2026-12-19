// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;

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
        Snapshot snapshot;
        synchronized (CACHE) {
            snapshot = CACHE.computeIfAbsent(data, Snapshot::new);
        }
        return snapshot.get(data);
    }

    /** Returns the network of these route relations (not cached). */
    public static PtNetwork build(Collection<Relation> relations) {
        return PtNetworkBuilder.build(relations);
    }

    private static final class Snapshot {
        private final AtomicLong version = new AtomicLong();
        private long builtVersion = -1;
        private WeakReference<PtNetwork> cached = new WeakReference<>(null);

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
                        cached = new WeakReference<>(network);
                        builtVersion = current;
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
