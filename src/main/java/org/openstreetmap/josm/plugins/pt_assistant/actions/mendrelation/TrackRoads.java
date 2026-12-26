// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.awt.geom.Area;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;

/**
 * The road at a stop that the GPX track (or the GTFS shape) of the route runs on. Where there is one it is the
 * road the helper proposes first, and takes without asking: the nearest road, a parallel service road or a dead
 * end, is not necessarily the one the route uses.
 */
public final class TrackRoads {

    /** The track must pass this near a stop for it to say which road the stop is on. */
    static final double TRACK_NEAR_STOP_METRES = 50;
    /** A road is on the track where the road's nearest point to the stop is this near the track. */
    static final double ON_TRACK_METRES = GpxGuide.FOLLOW_THRESHOLD_METRES;
    /** How far around a stop the roads are downloaded when the one the track runs on is not loaded. */
    static final double DOWNLOAD_BOX_METRES = 60;
    private static final double METRES_PER_DEGREE = 111_320.0;

    private TrackRoads() {
    }

    /**
     * Finds the road the track runs on at the stop.
     *
     * @param near the roads near the stop, nearest first
     * @return the one the track runs on at the stop (the nearest to the track, within {@link #ON_TRACK_METRES}),
     *         or null if there is no track, it does not pass the stop, or none of the roads is on it
     */
    static Way roadAt(GpxGuide guide, LatLon stop, List<StopWayFinder.Candidate> near) {
        if (guide == null || stop == null || guide.track().distanceMetres(stop) > TRACK_NEAR_STOP_METRES) {
            return null;
        }
        Way best = null;
        double bestOffTrack = Double.MAX_VALUE;
        for (StopWayFinder.Candidate c : near) {
            LatLon onRoad = nearestPoint(stop, c.way());
            double offTrack = onRoad == null ? Double.MAX_VALUE : guide.track().distanceMetres(onRoad);
            // two roads equally near the track (within 2 m): the one nearer the stop, which comes first
            if (offTrack <= ON_TRACK_METRES && offTrack < bestOffTrack - 2) {
                best = c.way();
                bestOffTrack = offTrack;
            }
        }
        return best;
    }

    /**
     * Returns the way chosen for the stop: the road the track runs on if there is one, else what.
     *         {@link StopWayFinder#pick} says
     */
    static StopWayFinder.Pick pick(Relation route, GpxGuide guide, LatLon stop, List<StopWayFinder.Candidate> near) {
        StopWayFinder.Pick plain = StopWayFinder.pick(route, near);
        Way onTrack = roadAt(guide, stop, near);
        return onTrack == null || onTrack == plain.way() ? plain : new StopWayFinder.Pick(onTrack, null);
    }

    /**
     * Returns the way chosen for the stop among the loaded ones: the road the track runs on if there is one, else what
     * {@link StopWayFinder#pick} says.
     *
     * @param route the route
     * @param guide the track of the route, or null
     * @param stop the member that is the stop
     * @param metres how far from the stop the way may be
     * @return the way, which is null if there is none
     */
    public static StopWayFinder.Pick pick(Relation route, GpxGuide guide, RelationMember stop, double metres) {
        return pick(route, guide, StopLegConnector.position(stop.getMember()), StopWayFinder.candidates(route, stop, metres));
    }

    /**
     * Returns the track of a route: a loaded GPX track, or else its GTFS shape.
     *
     * @param route the route
     * @return the track, or null if there is none
     */
    public static GpxGuide guideFor(Relation route) {
        return PublicTransportMendRelationAction.guideFor(route);
    }

    /**
     * Returns the areas to download from the OSM API for the stops that the track passes where no road on the track.
     *         is loaded, and that are not downloaded around: a small box each
     */
    static List<Bounds> downloadsNeeded(Relation route, GpxGuide guide) {
        List<Bounds> out = new ArrayList<>();
        DataSet data = route.getDataSet();
        if (guide == null || data == null) {
            return out;
        }
        Area done = data.getDataSourceArea();
        List<Way> routeWays = route.getMembers().stream().filter(PublicTransportMendRelationAction::isRouteWayMember)
            .map(RelationMember::getWay).filter(w -> !w.isIncomplete()).toList();
        for (RelationMember member : route.getMembers()) {
            OsmPrimitive stop = member.getMember();
            LatLon at = stop == null || !stop.isUsable() || !PTStop.isPTStop(member) ? null
                : StopLegConnector.position(stop);
            if (at == null || guide.track().distanceMetres(at) > TRACK_NEAR_STOP_METRES
                || routeWays.stream().anyMatch(w -> StopWayFinder.distanceMetres(at, w)
                    <= PublicTransportMendRelationAction.STOP_WAY_METRES)) {
                continue;
            }
            List<StopWayFinder.Candidate> near = StopWayFinder.candidates(route, member,
                StopWayFinder.MAX_DISTANCE_METRES);
            if (roadAt(guide, at, near) != null) {
                continue;
            }
            Bounds box = boxAround(at, DOWNLOAD_BOX_METRES);
            if (done != null && done.contains(box.asRect())) {
                continue; // downloaded: the road is not there
            }
            out.add(box);
        }
        return PublicTransportMendRelationAction.joinAreas(out);
    }

    /** How far apart the points are that the track is checked at for a road. */
    static final double SAMPLE_METRES = 15;
    /** Around a stretch of the track without a road, this much is downloaded. */
    static final double GAP_BUFFER_METRES = 30;
    /** A piece of the track without a road is asked for in pieces of at most this size. */
    static final double MAX_GAP_METRES = 120;
    /** Most pieces asked for at once. */
    static final int MAX_GAP_PIECES = 12;

    /**
     * Finds where the track goes and no road is loaded within {@link #ON_TRACK_METRES} of it, whatever the data
     * set says was downloaded: a track that turns where no road is there needs that road, so that part of the track
     * is downloaded. A place is asked for once: if nothing is there after that, there is nothing.
     *
     * @param tried the places asked for before, as keys; the new ones are added
     * @return a small area for each stretch of the track without a road that was not tried before
     */
    static List<Bounds> gapsAlongTrack(GpxGuide guide, DataSet data, Set<String> tried) {
        List<Bounds> out = new ArrayList<>();
        if (guide == null || data == null) {
            return out;
        }
        List<LatLon> points = guide.track().points();
        Bounds stretch = null;
        for (int i = 0; i < points.size(); i++) {
            LatLon from = points.get(i);
            LatLon to = i + 1 < points.size() ? points.get(i + 1) : from;
            int pieces = Math.max(1, (int) Math.ceil(from.greatCircleDistance(to) / SAMPLE_METRES));
            for (int k = 0; k < pieces; k++) {
                LatLon sample = new LatLon(from.lat() + (to.lat() - from.lat()) * k / pieces,
                    from.lon() + (to.lon() - from.lon()) * k / pieces);
                if (hasRoadNear(data, sample)) {
                    if (stretch != null) {
                        out.add(stretch);
                        stretch = null;
                    }
                } else if (stretch == null) {
                    stretch = new Bounds(sample);
                } else if (stretch.getMin().greatCircleDistance(stretch.getMax()) > MAX_GAP_METRES) {
                    out.add(stretch); // a long stretch is asked for in small pieces
                    stretch = new Bounds(sample);
                } else {
                    stretch.extend(sample);
                }
            }
        }
        if (stretch != null) {
            out.add(stretch);
        }
        List<Bounds> boxes = new ArrayList<>();
        for (Bounds gap : out) {
            double dLat = GAP_BUFFER_METRES / METRES_PER_DEGREE;
            double dLon = dLat / Math.max(0.01, Math.cos(Math.toRadians(gap.getCenter().lat())));
            Bounds box = new Bounds(gap.getMinLat() - dLat, gap.getMinLon() - dLon, gap.getMaxLat() + dLat,
                gap.getMaxLon() + dLon);
            // the same place is asked for once: from 11 m on, the same key
            String key = Math.round(box.getCenter().lat() * 10_000) + "," + Math.round(box.getCenter().lon() * 10_000);
            if (boxes.size() < MAX_GAP_PIECES && tried.add(key)) {
                boxes.add(box);
            }
        }
        return boxes;
    }

    private static boolean hasRoadNear(DataSet data, LatLon p) {
        double dLat = ON_TRACK_METRES / METRES_PER_DEGREE;
        double dLon = dLat / Math.max(0.01, Math.cos(Math.toRadians(p.lat())));
        for (Way w : data.searchWays(new BBox(p.lon() - dLon, p.lat() - dLat, p.lon() + dLon, p.lat() + dLat))) {
            if ((w.hasKey("highway") || w.hasKey("railway") || w.hasKey("route")) && w.isUsable() && !w.isIncomplete()
                && StopWayFinder.distanceMetres(p, w) <= ON_TRACK_METRES) {
                return true;
            }
        }
        return false;
    }

    /** Returns small areas along a way, for the roads that start at its nodes (and so are its parents). */
    static List<Bounds> boxesAlong(Way way, double metres) {
        List<Bounds> boxes = new ArrayList<>();
        for (Node n : way.getNodes()) {
            if (n.isLatLonKnown()) {
                boxes.add(boxAround(n.getCoor(), metres));
            }
        }
        return PublicTransportMendRelationAction.joinAreas(boxes);
    }

    static Bounds boxAround(LatLon p, double metres) {
        double dLat = metres / METRES_PER_DEGREE;
        double dLon = dLat / Math.max(0.01, Math.cos(Math.toRadians(p.lat())));
        return new Bounds(p.lat() - dLat, p.lon() - dLon, p.lat() + dLat, p.lon() + dLon);
    }

    /** Returns the point of the way nearest to {@code p}, or null for a way without known nodes. */
    static LatLon nearestPoint(LatLon p, Way way) {
        LatLon best = null;
        double bestD = Double.MAX_VALUE;
        double kx = Math.cos(Math.toRadians(p.lat())) * METRES_PER_DEGREE;
        List<Node> nodes = way.getNodes();
        for (int i = 0; i < nodes.size(); i++) {
            Node a = nodes.get(i);
            if (!a.isLatLonKnown()) {
                continue;
            }
            LatLon candidate = a.getCoor();
            if (i + 1 < nodes.size() && nodes.get(i + 1).isLatLonKnown()) {
                LatLon b = nodes.get(i + 1).getCoor();
                double ax = (a.lon() - p.lon()) * kx;
                double ay = (a.lat() - p.lat()) * METRES_PER_DEGREE;
                double bx = (b.lon() - p.lon()) * kx;
                double by = (b.lat() - p.lat()) * METRES_PER_DEGREE;
                double dx = bx - ax;
                double dy = by - ay;
                double len2 = dx * dx + dy * dy;
                double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len2));
                candidate = new LatLon(a.lat() + t * (b.lat() - a.lat()), a.lon() + t * (b.lon() - a.lon()));
            }
            double d = candidate.greatCircleDistance(p);
            if (d < bestD) {
                bestD = d;
                best = candidate;
            }
        }
        return best;
    }
}
