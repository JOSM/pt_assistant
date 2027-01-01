// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTWay;

/**
 * Assigns stops to ways in following steps: (1) checks if the stop is in the
 * list of already assigned stops, (2) checks if the stop has a stop position,
 * (3) calculates it using proximity / growing bounding boxes
 *
 * @author darya
 *
 */
public final class StopToWayAssigner {

    /** A stop farther from all ways of the route than this is not served by it, in metres. */
    private static final double SERVED_METRES = 60;

    /*
     * The ways found so far. They are kept no longer than this assigner: when a way is split, the part next to the
     * stop can be the new one, and the way found before may still be in the route.
     */
    private final Map<PTStop, Way> stopToWay = new HashMap<>();

    /*
     * contains all PTWays of the route relation for which this assigner was created
     */
    private final Set<Way> ways = new HashSet<>();

    public StopToWayAssigner(List<PTWay> ptways) {
        for (PTWay ptway : ptways) {
            ways.addAll(ptway.getWays());
        }
    }

    public StopToWayAssigner(Collection<Way> ways) {
        this.ways.addAll(ways);
    }

    public StopToWayAssigner() {
        // TODO Auto-generated constructor stub
    }

    /**
     * Returns the PTWay for the given PTStop
     *
     * @param stop stop
     * @return the PTWay for the given PTStop
     */

    public Way get(PTStop stop) {

        // 1) Search if this stop has already been assigned:
        if (stopToWay.containsKey(stop)) {
            return stopToWay.get(stop);
        }

        // 2) Search if the stop has a stop position:
        Way wayOfStopPosition = findWayForNode(stop.getStopPosition());
        if (wayOfStopPosition != null) {
            stopToWay.put(stop, wayOfStopPosition);
            return wayOfStopPosition;
        }

        // 3) Search if the stop has a stop_area:
        for (Node stopPosition : stopPositionsInArea(stop)) {
            Way rmWay = findWayForNode(stopPosition);
            if (rmWay != null) {
                stopToWay.put(stop, rmWay);
                return rmWay;
            }
        }

        // 4) Search if a stop position is in the vicinity of a platform:
        if (stop.getPlatform() != null) {
            final Optional<Node> closestStopPosition = closestStopPosition(stop);
            if (closestStopPosition.isPresent()) {
                final Optional<Way> closestWay = this.ways.stream()
                    .filter(way -> way.containsNode(closestStopPosition.get()))
                    .collect(WayUtils.nearestToPointCollector(stop.getPlatform().getBBox().getCenter()));
                if (closestWay.isPresent()) {
                    stopToWay.put(stop, closestWay.get());
                    return closestWay.get();
                }
            }
        }

        // 5) Run the growing-bounding-boxes algorithm:
        double searchRadius = 0.001;
        while (searchRadius < 0.005) {

            Way foundWay = this.findNearestWayInRadius(stop.getPlatform(), searchRadius);

            if (foundWay != null) {
                stopToWay.put(stop, foundWay);
                return foundWay;
            }

            foundWay = this.findNearestWayInRadius(stop.getStopPosition(), searchRadius);

            if (foundWay != null) {
                stopToWay.put(stop, foundWay);
                return foundWay;
            }

            searchRadius = searchRadius + 0.001;
        }

        stopToWay.put(stop, null); // not searched for again
        return null;
    }

    /**
     * Returns whether the stop is on the given way of the route. A stop where ways meet is on each of them, whichever
     * one {@link #get} returns for it: a route can start and end at the same stop_position, or pass the last stop
     * before it ends there.
     *
     * @param stop stop
     * @param way a way of the route
     * @return whether the stop is on that way
     */
    public boolean isOn(PTStop stop, Way way) {
        Way assigned = get(stop);
        if (assigned == null || assigned.equals(way)) {
            return assigned != null;
        }
        // the node of the assigned way at which the vehicle stops, found in the same order as the way:
        List<Node> stopPositions = new ArrayList<>();
        if (stop.getStopPosition() != null) {
            stopPositions.add(stop.getStopPosition());
        }
        if (stopPositions.stream().noneMatch(assigned::containsNode)) {
            stopPositions.addAll(stopPositionsInArea(stop));
        }
        if (stopPositions.stream().noneMatch(assigned::containsNode) && stop.getPlatform() != null) {
            closestStopPosition(stop).ifPresent(stopPositions::add);
        }
        return stopPositions.stream().anyMatch(n -> assigned.containsNode(n) && way.containsNode(n));
    }

    /**
     * Returns whether a way of the route passes the stop: over its stop_position, or next to it. Of an area whose outline
     * is not downloaded, that is not known.
     *
     * @param stop stop
     * @return false if the stop is on none of the ways and farther than {@value #SERVED_METRES} m from all of them
     */
    public boolean isServed(PTStop stop) {
        if (stop.getPlatform() instanceof Relation area && area.hasIncompleteMembers()) {
            return true;
        }
        Way assigned = get(stop);
        List<Node> stopPositions = new ArrayList<>(stopPositionsInArea(stop));
        if (stop.getStopPosition() != null) {
            stopPositions.add(stop.getStopPosition());
        }
        if (stop.getPlatform() != null) {
            closestStopPosition(stop).ifPresent(stopPositions::add);
        }
        return (assigned != null && stopPositions.stream().anyMatch(assigned::containsNode))
            || Stream.of(stop.getPlatform(), stop.getStopPosition()).filter(Objects::nonNull)
                .flatMap(StopToWayAssigner::outline).anyMatch(this::isNearWay);
    }

    /**
     * Returns the places that tell where an object is: itself, its nodes, or those of its members.
     *
     * @param p a platform or a stop_position
     * @return the places
     */
    private static Stream<LatLon> outline(OsmPrimitive p) {
        if (p instanceof Relation relation) {
            return relation.getMemberPrimitivesList().stream().filter(m -> !(m instanceof Relation))
                .flatMap(StopToWayAssigner::outline);
        }
        Stream<Node> nodes = p instanceof Way way ? way.getNodes().stream() : Stream.of((Node) p);
        return nodes.filter(Node::isLatLonKnown).map(Node::getCoor);
    }

    /**
     * Returns whether a way of the route is near enough to serve a place.
     *
     * @param point the place
     * @return whether there is one
     */
    private boolean isNearWay(LatLon point) {
        BBox near = GeometryUtils.bboxAround(point, SERVED_METRES);
        return ways.stream().filter(way -> way.getNodesCount() > 1 && way.getBBox().intersects(near))
            .anyMatch(way -> StopWayFinder.distanceMetres(point, way) <= SERVED_METRES);
    }

    private static Optional<Node> closestStopPosition(PTStop stop) {
        return stop.findPotentialStopPositions().stream()
            .min(Comparator.comparingDouble(stopPosition ->
                GeometryUtils.distanceSquared(stopPosition, stop.getPlatform().getBBox().getCenter())));
    }

    /** Returns the stop_positions in the stop_area relations of the stop. */
    private static List<Node> stopPositionsInArea(PTStop stop) {
        List<OsmPrimitive> stopElements = new ArrayList<>(2);
        if (stop.getStopPosition() != null) {
            stopElements.add(stop.getStopPosition());
        }
        if (stop.getPlatform() != null) {
            stopElements.add(stop.getPlatform());
        }
        List<Node> found = new ArrayList<>();
        for (Relation parentRelation : Node.getParentRelations(stopElements)) {
            if (StopUtils.isStopArea(parentRelation)) {
                for (RelationMember rm : parentRelation.getMembers()) {
                    if (StopUtils.isStopPosition(rm.getMember()) && (stop.getPlatform() == null
                            || !StopUtils.isOfAnotherPlatform(rm.getNode(), stop.getPlatform(), parentRelation))) {
                        found.add(rm.getNode());
                    }
                }
            }
        }
        return found;
    }

    /**
     * Finds the PTWay of the given stop_position by looking at its referrers
     *
     * @param stopPosition stop position
     * @return the PTWay of the given stop_position by looking at its referrers
     */

    private Way findWayForNode(Node stopPosition) {

        if (stopPosition == null) {
            return null;
        }

        // search in the referrers:
        List<OsmPrimitive> referrers = stopPosition.getReferrers();
        for (OsmPrimitive referredPrimitive : referrers) {
            if (referredPrimitive.getType().equals(OsmPrimitiveType.WAY)) {
                Way referredWay = (Way) referredPrimitive;
                if (this.ways.contains(referredWay)) {
                    return referredWay;
                }
            }
        }

        return null;
    }

    public Way findClosestWayFromRelation(Relation rel, PTStop stop, Node closestStopPosition) {
        if (rel == null || stop == null || closestStopPosition == null) {
            return null;
        }
        return rel.getMembers().stream()
            .filter(it -> it.getType() == OsmPrimitiveType.WAY)
            .map(RelationMember::getWay)
            .filter(way -> way.containsNode(closestStopPosition))
            .collect(WayUtils.nearestToPointCollector(stop))
            .orElse(null);
    }

    /**
     * Finds the PTWay in the given radius of the OsmPrimitive. The PTWay has to
     * belong to the route relation for which this StopToWayAssigner was
     * created. If multiple PTWays were found, the closest one is chosen.
     *
     * @param platform platform
     * @param searchRadius search radius
     * @return the PTWay in the given radius of the OsmPrimitive
     */
    private Way findNearestWayInRadius(OsmPrimitive platform, double searchRadius) {

        if (platform == null) {
            return null;
        }

        LatLon platformCenter = platform.getBBox().getCenter();
        double ax = platformCenter.getX() - searchRadius;
        double bx = platformCenter.getX() + searchRadius;
        double ay = platformCenter.getY() - searchRadius;
        double by = platformCenter.getY() + searchRadius;
        BBox platformBBox = new BBox(ax, ay, bx, by);

        final ILatLon platformNode;
        if (OsmPrimitiveType.NODE.equals(platform.getType())) {
            platformNode = (Node) platform;
        } else {
            platformNode = platform.getBBox().getCenter();
        }

        return platform.getDataSet().searchNodes(platformBBox).stream()
            .flatMap(node -> node.getReferrers().stream()) // operate on the referrers of the nodes
            .map(referrer -> OsmPrimitiveType.WAY.equals(referrer.getType()) ? (Way) referrer : null) // keep only the ways
            .filter(Objects::nonNull)
            .filter(this.ways::contains)
            .collect(WayUtils.nearestToPointCollector(platformNode)) // find the way that is closest to the platformNode
            .orElse(null);
    }
}
