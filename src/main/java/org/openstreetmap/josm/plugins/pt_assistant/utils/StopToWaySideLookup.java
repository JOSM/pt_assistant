// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;

import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.event.AbstractDatasetChangedEvent;
import org.openstreetmap.josm.data.osm.event.DataChangedEvent;
import org.openstreetmap.josm.data.osm.event.DataSetListener;
import org.openstreetmap.josm.data.osm.event.NodeMovedEvent;
import org.openstreetmap.josm.data.osm.event.PrimitivesAddedEvent;
import org.openstreetmap.josm.data.osm.event.PrimitivesRemovedEvent;
import org.openstreetmap.josm.data.osm.event.RelationMembersChangedEvent;
import org.openstreetmap.josm.data.osm.event.TagsChangedEvent;
import org.openstreetmap.josm.data.osm.event.WayNodesChangedEvent;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;

/**
 * Bidirectional lookup between PT stops/platforms and adjacent ways (with left/right side).
 * Automatically invalidates affected entries on {@link DataSet} edits (splits, moves, tag/relation changes).
 */
public final class StopToWaySideLookup implements DataSetListener {
    public enum StopSide {
        LEFT,
        RIGHT,
        ON_WAY
    }

    public enum SideFilter {
        RIGHT,
        LEFT,
        BOTH;

        public boolean matches(StopSide side) {
            return switch (this) {
                case BOTH -> true;
                case RIGHT -> side == StopSide.RIGHT || side == StopSide.ON_WAY;
                case LEFT -> side == StopSide.LEFT || side == StopSide.ON_WAY;
            };
        }
    }

    public record StopWayAssociation(OsmPrimitive stop, Way way, StopSide side, double distanceMeters, double positionAlongWay) {}

    public static final double DEFAULT_MAX_DISTANCE_METERS = 35.0;

    private static final Map<DataSet, StopToWaySideLookup> INSTANCES = new WeakHashMap<>();

    private final DataSet dataSet;
    private final double maxDistanceMeters;
    private final Map<OsmPrimitive, Optional<StopWayAssociation>> stopToWayCache = new HashMap<>();
    private final Map<Way, List<StopWayAssociation>> wayToStopsCache = new HashMap<>();

    public StopToWaySideLookup(DataSet dataSet) {
        this(dataSet, DEFAULT_MAX_DISTANCE_METERS);
    }

    public StopToWaySideLookup(DataSet dataSet, double maxDistanceMeters) {
        this.dataSet = dataSet;
        this.maxDistanceMeters = maxDistanceMeters;
        if (dataSet != null) {
            dataSet.addDataSetListener(this);
        }
    }

    public static synchronized StopToWaySideLookup forDataSet(DataSet dataSet) {
        if (dataSet == null) {
            return new StopToWaySideLookup(null);
        }
        return INSTANCES.computeIfAbsent(dataSet, StopToWaySideLookup::new);
    }

    /**
     * Finds the adjacent way and side for a stop/platform primitive, populating the lookup lazily.
     */
    public Optional<StopWayAssociation> findWayForStop(OsmPrimitive stop) {
        if (stop == null || stop.isDeleted() || stop.isIncomplete()) {
            return Optional.empty();
        }
        Optional<StopWayAssociation> cached = stopToWayCache.get(stop);
        if (cached != null) {
            return cached;
        }
        Optional<StopWayAssociation> computed = computeWayForStop(stop);
        stopToWayCache.put(stop, computed);
        return computed;
    }

    /**
     * Finds stops/platforms near {@code way} (relative to its forward node order), filtered by {@code sideFilter}.
     */
    public List<StopWayAssociation> findStopsNearWay(Way way, SideFilter sideFilter) {
        if (way == null || way.isDeleted() || way.isIncomplete() || way.getNodesCount() < 2) {
            return List.of();
        }
        List<StopWayAssociation> all = wayToStopsCache.computeIfAbsent(way, this::computeStopsNearWay);
        return all.stream()
            .filter(assoc -> sideFilter == null || sideFilter.matches(assoc.side()))
            .toList();
    }

    /**
     * Evaluates a stop's association against a directed way ({@code forward == true} means first->last).
     */
    public Optional<StopWayAssociation> evaluateStopOnDirectedWay(OsmPrimitive stop, Way way, boolean forward) {
        if (stop == null || way == null || stop.isDeleted() || way.isDeleted()
                || stop.isIncomplete() || way.isIncomplete() || way.getNodesCount() < 2) {
            return Optional.empty();
        }
        ILatLon point = stopPoint(stop);
        if (point == null) {
            return Optional.empty();
        }
        List<Node> nodes = way.getNodes();
        if (stop instanceof Node node && nodes.contains(node)) {
            int idx = nodes.indexOf(node);
            double pos = forward
                ? idx / (double) (nodes.size() - 1)
                : (nodes.size() - 1 - idx) / (double) (nodes.size() - 1);
            return Optional.of(new StopWayAssociation(stop, way, StopSide.ON_WAY, 0.0, pos));
        }

        double bestDist = Double.POSITIVE_INFINITY;
        StopSide bestSide = StopSide.ON_WAY;
        double bestPos = 0.0;
        int segCount = nodes.size() - 1;

        for (int step = 0; step < segCount; step++) {
            int i = forward ? step : (segCount - 1 - step);
            Node a = forward ? nodes.get(i) : nodes.get(i + 1);
            Node b = forward ? nodes.get(i + 1) : nodes.get(i);
            if (!a.isLatLonKnown() || !b.isLatLonKnown()) {
                continue;
            }
            double t = projectParameter(a, b, point);
            LatLon proj = new LatLon(
                a.lat() + t * (b.lat() - a.lat()),
                a.lon() + t * (b.lon() - a.lon())
            );
            double distMeters = proj.greatCircleDistance(point);
            if (distMeters < bestDist) {
                bestDist = distMeters;
                double cross = (b.lon() - a.lon()) * (point.lat() - a.lat())
                    - (b.lat() - a.lat()) * (point.lon() - a.lon());
                if (distMeters < 1.5 || Math.abs(cross) < 1e-12) {
                    bestSide = StopSide.ON_WAY;
                } else {
                    bestSide = cross > 0 ? StopSide.LEFT : StopSide.RIGHT;
                }
                bestPos = (step + t) / segCount;
            }
        }

        if (bestDist <= maxDistanceMeters) {
            return Optional.of(new StopWayAssociation(stop, way, bestSide, bestDist, bestPos));
        }
        return Optional.empty();
    }

    public static boolean isCandidateStop(OsmPrimitive p) {
        if (p == null || p.isDeleted() || p.isIncomplete()) {
            return false;
        }
        return p.hasTag("highway", "bus_stop")
            || p.hasTag("railway", "tram_stop", "station", "halt")
            || p.hasTag("public_transport", "platform", "stop_position");
    }

    public void clear() {
        stopToWayCache.clear();
        wayToStopsCache.clear();
    }

    private Optional<StopWayAssociation> computeWayForStop(OsmPrimitive stop) {
        // 1) Check stop_area relations for a stop_position on a way
        for (OsmPrimitive ref : stop.getReferrers()) {
            if (ref instanceof Relation rel && StopUtils.isStopArea(rel)) {
                for (RelationMember rm : rel.getMembers()) {
                    if (rm.isNode() && StopUtils.isStopPosition(rm.getMember()) && rm.getNode() != null
                            && !StopUtils.isOfAnotherPlatform(rm.getNode(), stop, rel)) {
                        for (OsmPrimitive wayRef : rm.getNode().getReferrers()) {
                            if (wayRef instanceof Way w && isCandidateRouteWay(w)) {
                                Optional<StopWayAssociation> assoc = evaluateStopOnDirectedWay(stop, w, true);
                                if (assoc.isPresent()) {
                                    return assoc;
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2) Check ways in parent route relations
        Set<Way> routeWays = new LinkedHashSet<>();
        for (OsmPrimitive ref : stop.getReferrers()) {
            if (ref instanceof Relation rel && RouteUtils.isRoute(rel)) {
                collectWaysFromRoute(rel, new LinkedHashSet<>(), routeWays);
            }
        }
        Optional<StopWayAssociation> fromRoute = bestWayForStop(stop, routeWays);
        if (fromRoute.isPresent()) {
            return fromRoute;
        }

        // 3) Fallback: nearby highway/railway ways in DataSet
        if (dataSet == null) {
            return Optional.empty();
        }
        List<Way> dsWays = dataSet.getWays().stream().filter(StopToWaySideLookup::isCandidateRouteWay).toList();
        return bestWayForStop(stop, dsWays);
    }

    private Optional<StopWayAssociation> bestWayForStop(OsmPrimitive stop, Collection<Way> candidateWays) {
        return candidateWays.stream()
            .map(w -> evaluateStopOnDirectedWay(stop, w, true))
            .flatMap(Optional::stream)
            .min(Comparator.comparingDouble(StopWayAssociation::distanceMeters));
    }

    private List<StopWayAssociation> computeStopsNearWay(Way way) {
        if (dataSet == null) {
            return List.of();
        }
        List<StopWayAssociation> result = new ArrayList<>();
        for (Node n : dataSet.getNodes()) {
            if (isCandidateStop(n)) {
                evaluateStopOnDirectedWay(n, way, true).ifPresent(result::add);
            }
        }
        for (Way w : dataSet.getWays()) {
            if (!w.equals(way) && isCandidateStop(w)) {
                evaluateStopOnDirectedWay(w, way, true).ifPresent(result::add);
            }
        }
        result.sort(Comparator.comparingDouble(StopWayAssociation::positionAlongWay)
            .thenComparingDouble(StopWayAssociation::distanceMeters));
        return List.copyOf(result);
    }

    private static void collectWaysFromRoute(Relation rel, Set<Relation> visited, Set<Way> out) {
        if (rel == null || rel.isIncomplete() || !visited.add(rel)) {
            return;
        }
        for (RelationMember rm : rel.getMembers()) {
            if (rm.isWay() && RouteUtils.isPTWay(rm) && rm.getWay() != null && !rm.getWay().isIncomplete()) {
                out.add(rm.getWay());
            } else if (rm.isRelation() && !PTStop.isPTStop(rm) && rm.getRelation() != null) {
                collectWaysFromRoute(rm.getRelation(), visited, out);
            }
        }
    }

    private static boolean isCandidateRouteWay(Way w) {
        return w != null && !w.isDeleted() && !w.isIncomplete()
            && (w.hasKey("highway") || w.hasKey("railway"));
    }

    private static ILatLon stopPoint(OsmPrimitive stop) {
        if (stop instanceof Node n) {
            return n.isLatLonKnown() ? n : null;
        }
        return stop.getBBox().getCenter();
    }

    private static double projectParameter(ILatLon a, ILatLon b, ILatLon p) {
        double dx = b.lon() - a.lon();
        double dy = b.lat() - a.lat();
        double lenSq = dx * dx + dy * dy;
        if (lenSq < 1e-18) {
            return 0.0;
        }
        double t = ((p.lon() - a.lon()) * dx + (p.lat() - a.lat()) * dy) / lenSq;
        return Math.max(0.0, Math.min(1.0, t));
    }

    private void invalidateForPrimitives(Collection<? extends OsmPrimitive> primitives) {
        for (OsmPrimitive p : primitives) {
            stopToWayCache.remove(p);
            if (p instanceof Way w) {
                wayToStopsCache.remove(w);
            } else if (p instanceof Node n) {
                for (OsmPrimitive ref : n.getReferrers()) {
                    if (ref instanceof Way w) {
                        wayToStopsCache.remove(w);
                    }
                }
            }
        }
    }

    @Override
    public void primitivesAdded(PrimitivesAddedEvent event) {
        wayToStopsCache.clear();
    }

    @Override
    public void primitivesRemoved(PrimitivesRemovedEvent event) {
        // what is gone can be in any association, and no longer knows which ways it was in
        clear();
    }

    @Override
    public void tagsChanged(TagsChangedEvent event) {
        invalidateForPrimitives(List.of(event.getPrimitive()));
    }

    @Override
    public void nodeMoved(NodeMovedEvent event) {
        invalidateForPrimitives(List.of(event.getNode()));
    }

    @Override
    public void wayNodesChanged(WayNodesChangedEvent event) {
        invalidateForPrimitives(List.of(event.getChangedWay()));
    }

    @Override
    public void relationMembersChanged(RelationMembersChangedEvent event) {
        clear();
    }

    @Override
    public void dataChanged(DataChangedEvent event) {
        clear();
    }

    @Override
    public void otherDatasetChange(AbstractDatasetChangedEvent event) {
        clear();
    }
}
