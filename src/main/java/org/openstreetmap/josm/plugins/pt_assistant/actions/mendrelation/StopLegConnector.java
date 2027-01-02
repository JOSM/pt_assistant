// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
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
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopAdjacency;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/**
 * Connects a route stop by stop. Every stop has a way it lies on (the route's own way next to it, or else the way
 * {@link StopWayFinder} finds); those ways, in the order of the stops, are fixed points. Between two neighbouring
 * fixed points the route keeps its own ways when they join up (and follow the GPX track, if there is one); otherwise
 * a path is searched: along the track when there is one, else the shortest drivable one. Route ways on no leg are
 * proposed for removal.
 */
final class StopLegConnector {

    /** How far a stop may be from the way it lies on. */
    static final double STOP_WAY_METRES = 30;
    /** Below this share on the GPX track a way does not follow it. */
    static final double FOLLOW_SHARE = 0.5;
    private static final double CORRIDOR_METRES = 3 * GpxGuide.FOLLOW_THRESHOLD_METRES;
    private static final double BACKWARD_METRES = 30;
    private static final int SEARCH_LIMIT = 50_000;
    /** Without a track, a leg may be at most this many times as long as the straight line, plus a margin. */
    private static final double DETOUR_FACTOR = 4;
    private static final double DETOUR_MARGIN_METRES = 2000;
    /**
     * Along the track, a leg is downloaded as a narrow corridor: pieces this long, with this much on either side
     * (as much as around a stop without a way).
     */
    private static final double TRACK_PIECE_METRES = 150;
    private static final double TRACK_BUFFER_METRES = STOP_WAY_METRES;
    /** Taken beyond the two stops along the track, to reach the junctions just past them. */
    private static final double TRACK_SLACK_METRES = 50;
    /** Without a track, the roads between two stops are only downloaded if these are no further apart than this. */
    static final double MAX_STRAIGHT_METRES = 5000;
    private static final double MIN_STRAIGHT_BUFFER_METRES = 150;
    private static final double MAX_STRAIGHT_BUFFER_METRES = 400;
    /** Around stops that those roads do not connect: as far as the stops are apart, within these limits. */
    private static final double MIN_WIDE_BUFFER_METRES = 500;
    private static final double MAX_WIDE_BUFFER_METRES = 1000;

    /**
     * A stop with the way it lies on.
     *
     * @param member index of the stop among the route's members
     * @param stop the stop: a stop position or platform member of the route
     * @param way the way the stop lies on
     * @param routeIndex index of the way among the route's members, or -1 if it is not in the route yet
     */
    record Anchor(int member, OsmPrimitive stop, Way way, int routeIndex) {
        String name() {
            String n = stop.getName();
            return n != null ? n : stop.getDisplayName(org.openstreetmap.josm.data.osm.DefaultNameFormatter.getInstance());
        }
    }

    /**
     * The route between two neighbouring stops' ways.
     *
     * @param from the stop the leg starts at
     * @param to the stop the leg ends at
     * @param ways the ways between them (neither stop's own way)
     * @param existing whether these are the route's own ways, already joined up
     * @param found whether a path was found (false: the route keeps what it has there)
     * @param followsGpx whether the whole leg follows the GPX track (false without one)
     * @param replaced the route's own ways between the two stops' ways, which stay if the leg is not taken
     * @param learnedFrom the id of the route whose ways between the same two stops these are ({@link LearnedHops});
     *        0 if they were searched for
     * @param runStart the number (1 based) of the first leg of the run of stops in a row that this leg belongs to
     * @param runLegs how many legs that run has: they are taken or left together
     */
    record LegPlan(Anchor from, Anchor to, List<Way> ways, boolean existing, boolean found, boolean followsGpx,
            List<Way> replaced, long learnedFrom, int runStart, int runLegs) {
        LegPlan(Anchor from, Anchor to, List<Way> ways, boolean existing, boolean found, boolean followsGpx,
                List<Way> replaced) {
            this(from, to, ways, existing, found, followsGpx, replaced, 0, 0, 0);
        }

        LegPlan(Anchor from, Anchor to, List<Way> ways, boolean existing, boolean found, boolean followsGpx,
                List<Way> replaced, long learnedFrom) {
            this(from, to, ways, existing, found, followsGpx, replaced, learnedFrom, 0, 0);
        }

        /** Returns whether this leg is one of several that another route takes over stops in a row. */
        boolean inRun() {
            return runLegs > 1;
        }

        /** Returns whether taking this leg changes the route. */
        boolean isNew() {
            return found && !existing && !ways.equals(replaced);
        }
    }

    /**
     * What connecting the stops would change.
     *
     * @param anchors the route's stops with their ways, in route order
     * @param legs the legs between each two neighbouring stops
     * @param chain the route's ways in order, with every leg that was found
     * @param added ways that are not in the route yet
     * @param removed route ways on no leg
     * @param offTrack those of {@code removed} that leave the GPX track, with the short stretches on it that they
     *        surround in the route: the ones to tick
     * @param before the route's ways leading onto the first stop's way, which stay
     * @param after the route's ways on from the last stop's way, which stay
     * @param cuts the places where a part of a roundabout has to be split for the legs to join up
     */
    record Plan(List<Anchor> anchors, List<LegPlan> legs, List<Way> chain, List<Way> added, List<Way> removed,
            Set<Way> offTrack, List<Way> before, List<Way> after, List<Cut> cuts) {
        Plan(List<Anchor> anchors, List<LegPlan> legs, List<Way> chain, List<Way> added, List<Way> removed,
                Set<Way> offTrack, List<Way> before, List<Way> after) {
            this(anchors, legs, chain, added, removed, offTrack, before, after, List.of());
        }

        boolean changes() {
            return !added.isEmpty() || !removed.isEmpty() || !newLegs().isEmpty();
        }

        /** Returns the legs that change the route, in the order of the stops. */
        List<LegPlan> newLegs() {
            return legs.stream().filter(LegPlan::isNew).toList();
        }
    }

    private StopLegConnector() {
    }

    private static List<Integer> routeWayIndices(List<RelationMember> ms) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < ms.size(); i++) {
            RelationMember m = ms.get(i);
            if (PublicTransportMendRelationAction.isRouteWayMember(m) && m.getWay().isUsable()
                    && m.getWay().getNodesCount() >= 2) {
                out.add(i);
            }
        }
        return out;
    }

    static boolean isStopMember(RelationMember m) {
        return PTStop.isPTStop(m) || m.getRole().startsWith("stop") || m.getRole().startsWith("platform");
    }

    static LatLon position(OsmPrimitive p) {
        if (p instanceof Node n) {
            return n.isLatLonKnown() ? n.getCoor() : null;
        }
        BBox box = p.getBBox();
        return box != null && box.isValid() ? box.getCenter() : null;
    }

    private static boolean follows(GpxGuide guide, Way way) {
        return guide == null || guide.followShare(List.of(way)) >= FOLLOW_SHARE;
    }

    /** Returns the stops of the route, in order, each with the way it lies on; stops without one are left out. */
    static List<Anchor> anchors(Relation route, GpxGuide guide) {
        return anchors(route, route.getMembers(), guide);
    }

    /**
     * Finds the anchors of the route: the stops with the ways they are placed on.
     *
     * @param ms the route's members as they are being edited (the relation gives its tags and data)
     */
    static List<Anchor> anchors(Relation route, List<RelationMember> ms, GpxGuide guide) {
        return anchors(route, ms, guide, Map.of());
    }

    /**
     * A stop for which no way of the route is near, and for which the nearest road would be a guess.
     *
     * @param member the stop
     * @param candidates the roads near it, nearest first
     * @param doubt why the first of them may not be the one
     */
    record StopDoubt(RelationMember member, List<StopWayFinder.Candidate> candidates, StopWayFinder.Doubt doubt) {
    }

    /** Returns the roads near a stop that has no way of the route next to it, nearest first. */
    private static List<StopWayFinder.Candidate> roadsAt(Relation route, RelationMember stop, GpxGuide guide) {
        List<StopWayFinder.Candidate> out = new ArrayList<>();
        for (StopWayFinder.Candidate c : StopWayFinder.candidates(route, stop, STOP_WAY_METRES)) {
            if (follows(guide, c.way())) {
                out.add(c);
            }
        }
        return out;
    }

    /**
     * Returns the stops whose way would be a guess: no way of the route is next to them, and the nearest road is a
     * dead end or a service road, or another road is about as near.
     */
    static List<StopDoubt> doubtfulStops(Relation route, List<RelationMember> ms, GpxGuide guide) {
        List<Integer> routeWays = routeWayIndices(ms);
        List<StopDoubt> out = new ArrayList<>();
        for (int i = 0; i < ms.size(); i++) {
            RelationMember m = ms.get(i);
            if (!isStopMember(m) || m.getMember() == null || !m.getMember().isUsable()) {
                continue;
            }
            LatLon at = position(m.getMember());
            if (at == null || anchorInRoute(ms, routeWays, i, m, at, -1, guide) != null
                    || StopWayFinder.certain(route, m) != null) {
                continue;
            }
            List<StopWayFinder.Candidate> roads = roadsAt(route, m, guide);
            StopWayFinder.Pick pick = TrackRoads.pick(route, guide, at, roads);
            StopWayFinder.Doubt doubt = pick.doubt();
            if (doubt != null) {
                // the road that would be taken first, then what else is within reach of the stop, to choose from
                List<StopWayFinder.Candidate> choice = new ArrayList<>(roads);
                choice.sort(Comparator.comparingInt(c -> c.way() == pick.way() ? 0 : 1));
                out.add(new StopDoubt(m, choice, doubt));
            }
        }
        return out;
    }

    /**
     * Finds the anchors of the route, using the ways the mapper chose for stops.
     *
     * @param decided the way the mapper chose for a stop where the nearest road would be a guess; a stop with the
     *        value null gets no way
     */
    static List<Anchor> anchors(Relation route, List<RelationMember> ms, GpxGuide guide, Map<OsmPrimitive, Way> decided) {
        List<Integer> routeWays = routeWayIndices(ms);
        List<Anchor> out = new ArrayList<>();
        int after = -1;
        for (int i = 0; i < ms.size(); i++) {
            RelationMember m = ms.get(i);
            if (!isStopMember(m) || m.getMember() == null || !m.getMember().isUsable()) {
                continue;
            }
            LatLon at = position(m.getMember());
            if (at == null) {
                continue;
            }
            Anchor a = anchorInRoute(ms, routeWays, i, m, at, after, guide);
            if (a == null) {
                a = anchorInRoute(ms, routeWays, i, m, at, -1, guide);
            }
            if (a == null) {
                Way found;
                if (decided.containsKey(m.getMember())) {
                    found = decided.get(m.getMember());
                } else {
                    found = TrackRoads.pick(route, guide, at, roadsAt(route, m, guide)).way();
                }
                if (found == null || !found.isUsable()) {
                    continue;
                }
                a = new Anchor(i, m.getMember(), endWay(route, ms, i, found, guide), -1);
            }
            Anchor before = out.isEmpty() ? null : out.get(out.size() - 1);
            if (before != null && before.routeIndex() < 0 && a.routeIndex() < 0 && isSameStop(ms, before.member(), i)
                    && StopWayFinder.goesOnAs(route, before.way(), a.way())) {
                continue; // the stop_position and the platform, each next to another piece of the road
            }
            if (before != null && before.routeIndex() >= 0 && before.member() == i - 1
                    && PTStop.isPTStopPosition(ms.get(before.member())) && isSameStop(ms, before.member(), i)) {
                continue; // the stop_position says where it stops; the platform can be nearer to where a loop comes back
            }
            if (before != null && before.way() == a.way()) {
                continue; // the stop_position and the platform of one stop, or two stops on one way
            }
            out.add(a);
            if (a.routeIndex() >= 0) {
                after = a.routeIndex();
            }
        }
        return out;
    }

    /** Returns whether the two members are the stop_position and the platform of one stop. */
    private static boolean isSameStop(List<RelationMember> ms, int one, int other) {
        LatLon a = position(ms.get(one).getMember());
        LatLon b = position(ms.get(other).getMember());
        return PTStop.isPTStopPosition(ms.get(one)) != PTStop.isPTStopPosition(ms.get(other)) && a != null && b != null
            && a.greatCircleDistance(b) <= STOP_WAY_METRES;
    }

    /**
     * Returns the way of a stop where the road is split next to it: a route starts on the way it departs on from its
     * first stop, and ends on the way it arrives on at its last one. Elsewhere either will do, as the route goes over
     * both.
     *
     * @param member the index of the stop among the members
     * @param way the way found for the stop
     * @return the other way next to the stop if the route is to start or end on that one, else {@code way}
     */
    public static Way endWay(Relation route, List<RelationMember> ms, int member, Way way, GpxGuide guide) {
        List<Integer> stops = new ArrayList<>();
        for (int i = 0; i < ms.size(); i++) {
            if (isStopMember(ms.get(i)) && ms.get(i).getMember().isUsable()) {
                stops.add(i);
            }
        }
        int at = stops.indexOf(member);
        if (at < 0 || way == null) {
            return way;
        }
        int from = at > 0 && isSameStop(ms, stops.get(at - 1), member) ? at - 1 : at;
        int to = from == at && at + 1 < stops.size() && isSameStop(ms, member, stops.get(at + 1)) ? at + 1 : at;
        boolean first = from == 0;
        boolean last = to == stops.size() - 1;
        if (first == last) {
            return way;
        }
        for (int k = from; k <= to; k++) {
            StopAdjacency.Result next = StopAdjacency.of(ms.get(stops.get(k)).getMember());
            Way wanted = next == null || !next.chosen().contains(way) ? null : first ? next.depart() : next.arrive();
            if (wanted == way) {
                return way;
            }
            if (wanted != null && StopWayFinder.goesOnAs(route, way, wanted) && follows(guide, wanted)) {
                return wanted;
            }
        }
        return way;
    }

    private static Anchor anchorInRoute(List<RelationMember> ms, List<Integer> routeWays,
            int member, RelationMember stop,
            LatLon at, int after, GpxGuide guide) {
        Integer best = null;
        double bestDistance = STOP_WAY_METRES;
        for (int idx : routeWays) {
            if (idx <= after) {
                continue;
            }
            Way w = ms.get(idx).getWay();
            if (!follows(guide, w)) {
                continue;
            }
            double d = stop.getMember() instanceof Node n && w.containsNode(n) ? 0
                : StopWayFinder.distanceMetres(at, w);
            if (d < bestDistance) {
                bestDistance = d;
                best = idx;
            }
        }
        return best == null ? null : new Anchor(member,
            stop.getMember(), ms.get(best).getWay(), best);
    }

    /** Returns the route's own ways between the two anchors if they join them up (and follow the track), or null. */
    private static List<Way> existingBetween(List<RelationMember> ms, Anchor a, Anchor b, GpxGuide guide) {
        if (a.routeIndex() < 0 || b.routeIndex() <= a.routeIndex()) {
            return null;
        }
        List<Way> between = new ArrayList<>();
        Way previous = a.way();
        for (int idx : routeWayIndices(ms)) {
            if (idx <= a.routeIndex() || idx > b.routeIndex()) {
                continue;
            }
            Way w = ms.get(idx).getWay();
            if (!touch(previous, w) || (idx < b.routeIndex() && !follows(guide, w))) {
                return null;
            }
            if (idx < b.routeIndex()) {
                between.add(w);
            }
            previous = w;
        }
        return between;
    }

    /**
     * Returns {connected, all}: of the stretches between neighbouring stops (by the way each stop lies on), how
     * many the route's own ways join up already.
     */
    static int[] connectedLegs(Relation route, List<RelationMember> ms, Map<OsmPrimitive, Way> decided) {
        List<Anchor> anchors = anchors(route, ms, null, decided);
        int connected = 0;
        for (int k = 1; k < anchors.size(); k++) {
            if (existingBetween(ms, anchors.get(k - 1), anchors.get(k), null) != null) {
                connected++;
            }
        }
        return new int[] {connected, Math.max(0, anchors.size() - 1)};
    }

    private static boolean touch(Way a, Way b) {
        // a part of a roundabout is driven whole: ways that meet it in the middle do not join it
        for (Node n : a.getNodes()) {
            if (b.containsNode(n) && (!isRoundaboutPart(a) || a.isFirstLastNode(n))
                    && (!isRoundaboutPart(b) || b.isFirstLastNode(n))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRoundaboutPart(Way way) {
        return !way.isClosed() && WayUtils.isRoundabout(way);
    }

    /**
     * Returns the areas to download before connecting: a narrow corridor along the track between the two stops of
     * every leg that cannot be found with the roads loaded already. What is downloaded already, or asked for by
     * another leg, is left out: downloads are costly. Without a track, the corridor goes straight from stop to stop
     * and is wider, as the road does not; stops further than {@link #MAX_STRAIGHT_METRES} apart are left to the walk,
     * which downloads at the loose ends it reaches.
     */
    static List<Bounds> downloadsNeeded(Relation route, GpxGuide guide) {
        return downloadsNeeded(plan(route, guide), route.getDataSet(), guide);
    }

    /**
     * Finds the areas that still have to be downloaded for the plan.
     *
     * @param data where the route's ways are, for what is downloaded already
     */
    static List<Bounds> downloadsNeeded(Plan plan, org.openstreetmap.josm.data.osm.DataSet data, GpxGuide guide) {
        return downloadsNeeded(plan, data, guide, false);
    }

    /**
     * Finds the areas that still have to be downloaded for the plan.
     *
     * @param data where the route's ways are, for what is downloaded already
     * @param wide whether to look further around, where there is no track and the roads near the straight line between
     *        two stops do not connect them
     */
    static List<Bounds> downloadsNeeded(Plan plan, org.openstreetmap.josm.data.osm.DataSet data, GpxGuide guide, boolean wide) {
        List<Bounds> out = new ArrayList<>();
        java.awt.geom.Area done = data == null ? null : data.getDataSourceArea();
        java.awt.geom.Area covered = done == null ? new java.awt.geom.Area() : new java.awt.geom.Area(done);
        for (LegPlan leg : plan.legs()) {
            if (leg.found()) {
                continue;
            }
            LatLon pa = position(leg.from().stop());
            LatLon pb = position(leg.to().stop());
            if (pa == null || pb == null) {
                continue;
            }
            if (guide == null) {
                for (Bounds piece : straightPieces(pa, pb, wide)) {
                    if (!covered.contains(piece.asRect())) {
                        out.add(piece);
                        covered.add(new java.awt.geom.Area(piece.asRect()));
                    }
                }
                continue;
            }
            double from = Math.min(guide.track().progressMetres(pa), guide.track().progressMetres(pb))
                - TRACK_SLACK_METRES;
            double to = Math.max(guide.track().progressMetres(pa), guide.track().progressMetres(pb))
                + TRACK_SLACK_METRES;
            // what earlier legs already ask for counts as covered too
            for (Bounds piece : guide.downloadPieces(covered, from, to, TRACK_PIECE_METRES, TRACK_BUFFER_METRES)) {
                out.add(piece);
                covered.add(new java.awt.geom.Area(piece.asRect()));
            }
        }
        return out;
    }

    /** Returns squares along the straight line between two stops, which overlap by half; none if they are far apart. */
    private static List<Bounds> straightPieces(LatLon a, LatLon b, boolean wide) {
        double metres = a.greatCircleDistance(b);
        if (metres > MAX_STRAIGHT_METRES) {
            return List.of();
        }
        double buffer = wide ? Math.max(MIN_WIDE_BUFFER_METRES, Math.min(MAX_WIDE_BUFFER_METRES, metres))
            : Math.max(MIN_STRAIGHT_BUFFER_METRES, Math.min(MAX_STRAIGHT_BUFFER_METRES, metres / 4));
        int steps = Math.max(1, (int) Math.ceil(metres / buffer));
        List<Bounds> pieces = new ArrayList<>();
        for (int i = 0; i <= steps; i++) {
            BBox box = GeometryUtils.bboxAround(a.interpolate(b, (double) i / steps), buffer);
            pieces.add(new Bounds(box.getBottomRight().lat(), box.getTopLeft().lon(), box.getTopLeft().lat(),
                box.getBottomRight().lon()));
        }
        return pieces;
    }

    /** Returns how the route would run when connected stop by stop. */
    static Plan plan(Relation route, GpxGuide guide) {
        return plan(route, route.getMembers(), guide);
    }

    /**
     * Plans how the legs of the route are to be connected.
     *
     * @param ms the route's members as they are being edited (the relation gives its tags and data)
     */
    static Plan plan(Relation route, List<RelationMember> ms, GpxGuide guide) {
        return plan(route, ms, guide, Map.of());
    }

    /**
     * Plans how the legs of the route are to be connected, using the ways the mapper chose for stops.
     *
     * @param decided the ways the mapper chose for stops, as for {@link #anchors(Relation, List, GpxGuide, Map)}
     */
    static Plan plan(Relation route, List<RelationMember> ms, GpxGuide guide, Map<OsmPrimitive, Way> decided) {
        List<Anchor> anchors = anchors(route, ms, guide, decided);
        List<Integer> routeWays = routeWayIndices(ms);
        List<LegPlan> legs = new ArrayList<>();
        if (anchors.isEmpty()) {
            return new Plan(anchors, legs, List.of(), List.of(), List.of(), Set.of(), List.of(), List.of());
        }
        Node entry = null;
        List<Cut> cuts = new ArrayList<>();
        for (int k = 1; k < anchors.size(); k++) {
            Anchor a = anchors.get(k - 1);
            Anchor b = anchors.get(k);
            // stops in a row that another route goes over: its ways between all of them, as one piece. Where the
            // route's own ways between two stops already follow the GPX track, they stay.
            List<Way> own = existingBetween(ms, a, b, guide);
            if (own == null || guide == null || !followsAll(guide, own)) {
                RunMatch run = learnedRun(route, anchors, k - 1, entry, guide);
                if (run != null) {
                    int first = legs.size() + 1;
                    for (int m = 0; m < run.legs().size(); m++) {
                        RunLeg rl = run.legs().get(m);
                        List<Way> was = routeWaysBetween(ms, routeWays, rl.from(), rl.to());
                        List<Way> kept = existingBetween(ms, rl.from(), rl.to(), guide);
                        boolean same = kept != null && kept.equals(rl.ways());
                        legs.add(new LegPlan(rl.from(), rl.to(), same ? kept : rl.ways(), same, true,
                            guide != null && followsAll(guide, rl.ways()), was, run.relationId(), first,
                            run.legs().size()));
                    }
                    k += run.legs().size() - 1;
                    entry = run.entry();
                    continue;
                }
            }
            List<Way> replaced = new ArrayList<>();
            if (a.routeIndex() >= 0 && b.routeIndex() > a.routeIndex()) {
                for (int idx : routeWays) {
                    if (idx > a.routeIndex() && idx < b.routeIndex()) {
                        replaced.add(ms.get(idx).getWay());
                    }
                }
            }
            List<Way> existing = existingBetween(ms, a, b, guide);
            if (existing != null) {
                legs.add(new LegPlan(a, b, existing, true, true, guide != null && followsAll(guide, existing),
                    replaced));
                entry = null;
                continue;
            }
            Search found = learned(route, a, b, entry, guide);
            long learnedFrom = found == null ? 0 : found.learnedFrom();
            if (found == null) {
                found = search(route, a, entry, b.way(), guide);
            }
            if (found != null) {
                found.cuts().stream().map(c -> new Cut(c.way(), c.node(), a)).filter(c -> !cuts.contains(c))
                    .forEach(cuts::add);
                legs.add(new LegPlan(a, b, found.ways(), false, true, guide != null && followsAll(guide, found.ways()),
                    replaced, learnedFrom));
                entry = found.entry();
            } else {
                // nothing found: the route keeps its own ways between the two stops, if it has them
                legs.add(new LegPlan(a, b, replaced, false, false, false, replaced));
                entry = null;
            }
        }
        Set<Way> used = new LinkedHashSet<>();
        anchors.forEach(a -> used.add(a.way()));
        legs.forEach(l -> used.addAll(l.ways()));
        // the route's ways that lead onto the first stop's way, and on from the last one, stay
        List<Way> before = ends(ms, routeWays, anchors.get(0), -1, guide, used);
        List<Way> after = ends(ms, routeWays, anchors.get(anchors.size() - 1), 1, guide, used);
        Plan all = new Plan(anchors, legs, List.of(), List.of(), List.of(), Set.of(), before, after);
        List<Way> chain = chain(all, all.newLegs());
        Set<Way> inRoute = new LinkedHashSet<>();
        routeWays.forEach(idx -> inRoute.add(ms.get(idx).getWay()));
        List<Way> added = chain.stream().filter(w -> !inRoute.contains(w)).distinct().toList();
        List<Way> removed = removals(ms, chain);
        return new Plan(anchors, legs, chain, added, removed, offTrack(ms, removed, guide), before, after, cuts);
    }

    /** Longest stretch on the track, among ways that leave it, that goes along with them. */
    static final double MAX_ISLAND_METRES = 300;

    /**
     * Returns those of {@code removed} that leave the track, and the stretches on it of at most
     * {@link #MAX_ISLAND_METRES} that the route has between them: crossings, a bit of the right road on the wrong
     * itinerary.
     */
    private static Set<Way> offTrack(List<RelationMember> ms, List<Way> removed, GpxGuide guide) {
        Set<Way> out = new LinkedHashSet<>();
        if (guide == null) {
            return out;
        }
        Set<Way> candidates = new LinkedHashSet<>(removed);
        List<Way> island = new ArrayList<>();
        double islandMetres = 0;
        boolean offSeen = false;
        List<Integer> indices = routeWayIndices(ms);
        for (int k = 0; k <= indices.size(); k++) {
            Way w = k < indices.size() ? ms.get(indices.get(k)).getWay() : null;
            if (w == null || !candidates.contains(w)) {
                // the end of a stretch the legs leave out: what is on the track after the last way off it goes too
                if (offSeen && islandMetres <= MAX_ISLAND_METRES) {
                    out.addAll(island);
                }
                island.clear();
                islandMetres = 0;
                offSeen = false;
            } else if (!follows(guide, w)) {
                if (islandMetres <= MAX_ISLAND_METRES) {
                    out.addAll(island);
                }
                out.add(w);
                offSeen = true;
                island.clear();
                islandMetres = 0;
            } else {
                island.add(w);
                islandMetres += w.getLength();
            }
        }
        return out;
    }

    /** Returns the route's ways in order when {@code accepted} of the plan's new legs are taken. */
    static List<Way> chain(Plan plan, Collection<LegPlan> accepted) {
        List<Way> chain = new ArrayList<>(plan.before());
        chain.add(plan.anchors().get(0).way());
        for (LegPlan leg : plan.legs()) {
            chain.addAll(!leg.isNew() || accepted.contains(leg) ? leg.ways() : leg.replaced());
            chain.add(leg.to().way());
        }
        chain.addAll(plan.after());
        List<Way> out = new ArrayList<>();
        for (Way w : chain) {
            if (out.isEmpty() || out.get(out.size() - 1) != w) {
                out.add(w);
            }
        }
        return out;
    }

    /**
     * Merges the legs of one run into a single leg, for showing.
     *
     * @param group legs of one run, in order
     * @return one leg that stands for them all, for showing: from the first stop to the last, with the ways of every
     *         leg and of the stops between them
     */
    static LegPlan merged(List<LegPlan> group) {
        LegPlan first = group.get(0);
        LegPlan last = group.get(group.size() - 1);
        List<Way> ways = new ArrayList<>();
        List<Way> replaced = new ArrayList<>();
        for (int i = 0; i < group.size(); i++) {
            LegPlan leg = group.get(i);
            if (i > 0) {
                ways.add(leg.from().way());
            }
            ways.addAll(leg.ways());
            replaced.addAll(leg.replaced());
        }
        return new LegPlan(first.from(), last.to(), ways, false, true, group.stream().allMatch(LegPlan::followsGpx),
            replaced, first.learnedFrom(), first.runStart(), group.size());
    }

    /** Returns the route's ways that {@code chain} leaves out. */
    static List<Way> removals(Relation route, List<Way> chain) {
        return removals(route.getMembers(), chain);
    }

    static List<Way> removals(List<RelationMember> ms, List<Way> chain) {
        Set<Way> inChain = new LinkedHashSet<>(chain);
        Set<Way> out = new LinkedHashSet<>();
        for (int idx : routeWayIndices(ms)) {
            Way w = ms.get(idx).getWay();
            if (!inChain.contains(w)) {
                out.add(w);
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * Returns the route's ways before ({@code step} -1) or after ({@code step} 1) the anchor's way, in route order,
     * as long as they join up with it and follow the track, and are not used elsewhere.
     */
    private static List<Way> ends(List<RelationMember> ms, List<Integer> routeWays, Anchor anchor, int step, GpxGuide guide,
            Set<Way> used) {
        List<Way> out = new ArrayList<>();
        int at = routeWays.indexOf(anchor.routeIndex());
        if (at < 0) {
            return out;
        }
        Way previous = anchor.way();
        for (int k = at + step; k >= 0 && k < routeWays.size(); k += step) {
            Way w = ms.get(routeWays.get(k)).getWay();
            if (used.contains(w) || !touch(previous, w) || !follows(guide, w)) {
                break;
            }
            used.add(w);
            out.add(w);
            previous = w;
        }
        if (step < 0) {
            java.util.Collections.reverse(out);
        }
        return out;
    }

    private static boolean followsAll(GpxGuide guide, List<Way> ways) {
        return ways.stream().allMatch(w -> follows(guide, w));
    }

    /** The nodes a leg may leave the stop's way at: away from where the route came onto it, else either end. */
    private static List<Node> exits(Anchor a, Node entry) {
        Way w = a.way();
        if (entry != null && w.containsNode(entry) && !w.isClosed()) {
            Node other = w.firstNode() == entry ? w.lastNode() : w.lastNode() == entry ? w.firstNode() : null;
            if (other != null) {
                return List.of(other);
            }
        }
        if (w.isClosed()) {
            return w.getNodes();
        }
        return List.of(w.firstNode(), w.lastNode());
    }

    /**
     * Searches the path from a stop. Where the route may leave the stop's way at either end, it leaves a oneway in
     * its direction, unless that leads off the GPX track.
     */
    private static Search search(Relation route, Anchor a, Node entry, Way target, GpxGuide guide) {
        Way w = a.way();
        List<Node> exits = exits(a, entry);
        int direction = RouteUtils.isOnewayForPublicTransport(w, route);
        if (direction != 0 && exits.size() == 2 && !w.isClosed()) {
            Search found = search(route, w, List.of(direction > 0 ? w.lastNode() : w.firstNode()), target, guide);
            if (found != null && (guide == null || followsAll(guide, found.ways()))) {
                return found;
            }
        }
        return search(route, w, exits, target, guide);
    }

    /**
     * One leg of a run: the ways between the two stops' own ways.
     *
     * @param from the stop the leg starts at
     * @param to the stop the leg ends at
     * @param ways the ways between the two stops' own ways (neither stop's own way)
     */
    private record RunLeg(Anchor from, Anchor to, List<Way> ways) {
    }

    /**
     * The legs another route takes over stops in a row, with where the last one reaches its stop's way.
     *
     * @param legs the legs of the run, in order
     * @param entry the node where the last leg reaches its stop's way
     * @param relationId the id of the other route the legs were taken from
     */
    private record RunMatch(List<RunLeg> legs, Node entry, long relationId) {
    }

    /** Returns the route's own ways between the ways of two stops, in route order, whether they join up or not. */
    private static List<Way> routeWaysBetween(List<RelationMember> ms, List<Integer> routeWays, Anchor a, Anchor b) {
        List<Way> out = new ArrayList<>();
        if (a.routeIndex() >= 0 && b.routeIndex() > a.routeIndex()) {
            for (int idx : routeWays) {
                if (idx > a.routeIndex() && idx < b.routeIndex()) {
                    out.add(ms.get(idx).getWay());
                }
            }
        }
        return out;
    }

    /**
     * Returns the longest run of stops in a row, from stop {@code from} on, that another route that follows a GPX
     * track goes over ({@link LearnedHops#runs}): its ways between the stops' ways, all loaded, joined up, fit for the
     * route's mode and along the GPX track if there is one; else null. A run whose ways are loaded only in part is
     * taken as far as they go.
     */
    private static RunMatch learnedRun(Relation route, List<Anchor> anchors, int from, Node entry, GpxGuide guide) {
        DataSet data = route.getDataSet();
        if (data == null || from + 1 >= anchors.size()) {
            return null;
        }
        List<String> keys = anchors.stream().map(a -> LearnedHops.key(a.stop())).toList();
        RunMatch best = null;
        for (LearnedHops.Run run : LearnedHops.runs(keys, from, route)) {
            if (best != null && run.stops() - 1 <= best.legs().size()) {
                break; // the runs are longest first: nothing longer is left
            }
            RunMatch match = resolveRun(route, data, run, anchors, from, entry, guide);
            if (match != null && (best == null || match.legs().size() > best.legs().size())) {
                best = match;
            }
        }
        return best;
    }

    private static RunMatch resolveRun(Relation route, DataSet data, LearnedHops.Run run, List<Anchor> anchors,
            int from, Node entry, GpxGuide guide) {
        List<Way> ways = new ArrayList<>();
        for (long id : run.wayIds()) {
            OsmPrimitive p = data.getPrimitiveById(id, org.openstreetmap.josm.data.osm.OsmPrimitiveType.WAY);
            if (!(p instanceof Way w) || !w.isUsable() || w.getNodesCount() < 2
                    || !StopWayFinder.isWaySuitableForMode(route, w)
                    || (!ways.isEmpty() && !touch(ways.get(ways.size() - 1), w)) || !follows(guide, w)) {
                break; // from here on the run cannot be taken
            }
            ways.add(w);
        }
        // the other route can be wrong: up to where it goes against a oneway street
        waysAgainstOneway(route, ways).stream().findFirst().ifPresent(i -> ways.subList(i, ways.size()).clear());
        List<RunLeg> legs = new ArrayList<>();
        int at = ways.indexOf(anchors.get(from).way());
        if (at < 0) {
            return null;
        }
        Node reached = entry;
        for (int m = from + 1; m < anchors.size() && legs.size() < run.stops() - 1; m++) {
            Anchor a = anchors.get(m - 1);
            Anchor b = anchors.get(m);
            int to = -1;
            for (int i = at + 1; i < ways.size() && to < 0; i++) {
                if (ways.get(i) == b.way()) {
                    to = i;
                }
            }
            if (to < 0) {
                break;
            }
            List<Way> between = ways.subList(at + 1, to);
            Way first = between.isEmpty() ? b.way() : between.get(0);
            if (exits(a, reached).stream().noneMatch(first::containsNode)) {
                break;
            }
            Way last = between.isEmpty() ? a.way() : between.get(between.size() - 1);
            Node onto = b.way().getNodes().stream().filter(last::containsNode).findFirst().orElse(null);
            if (onto == null) {
                break;
            }
            legs.add(new RunLeg(a, b, List.copyOf(between)));
            reached = onto;
            at = to;
        }
        return legs.isEmpty() ? null : new RunMatch(legs, reached, run.relationId());
    }

    /**
     * Holds a search state for a path that reaches the target way at a node.
     *
     * @param ways the ways of the path, in order
     * @param entry where the path reaches the target way
     * @param learnedFrom the id of the route the path was taken from; 0 if it was searched for
     * @param cuts the places where a part of a roundabout has to be split for the path to join up
     */
    private record Search(List<Way> ways, Node entry, long learnedFrom, List<Cut> cuts) {
        Search(List<Way> ways, Node entry, long learnedFrom) {
            this(ways, entry, learnedFrom, List.of());
        }
    }

    /**
     * A node in the middle of a part of a roundabout where the route leaves it or joins it: the part has to be split
     * there, as a route drives whole ways.
     *
     * @param way the part of the roundabout to split
     * @param node the node to split it at
     * @param from the stop at the start of the leg that needs the split, or null if not known yet
     */
    record Cut(Way way, Node node, Anchor from) {
        Cut(Way way, Node node) {
            this(way, node, null);
        }
    }

    /**
     * Returns the places where the path of {@code last} leaves or joins a part of a roundabout in the middle of it
     * (a closed roundabout is no part: it is one way for the whole ring).
     */
    private static List<Cut> cuts(Step last, Way target, Node at) {
        List<Cut> out = new ArrayList<>();
        for (Step s = last; s != null && s.previous() != null; s = s.previous()) {
            if (s.previous().way() != s.way()) {
                // the path changes from one way to the other at the node it left from
                addCut(out, s.previous().way(), s.from());
                addCut(out, s.way(), s.from());
            }
        }
        addCut(out, last.way(), at);
        addCut(out, target, at);
        return out;
    }

    private static void addCut(List<Cut> out, Way way, Node node) {
        if (way == null || node == null || way.isClosed() || !WayUtils.isRoundabout(way)
                || way.isFirstLastNode(node) || !way.containsNode(node)) {
            return;
        }
        Cut cut = new Cut(way, node);
        if (!out.contains(cut)) {
            out.add(cut);
        }
    }

    /**
     * Returns the ways another route that was created or fixed takes between the same two stops
     * ({@link LearnedHops}), if they leave the first stop's way where the route may leave it and follow the GPX
     * track when there is one; else null.
     */
    private static Search learned(Relation route, Anchor a, Anchor b, Node entry, GpxGuide guide) {
        LearnedHops.Path path = LearnedHops.between(a.stop(), a.way(), b.stop(), b.way(), route);
        if (path == null || (guide != null && !followsAll(guide, path.ways()))) {
            return null;
        }
        List<Way> driven = new ArrayList<>(path.ways());
        driven.add(0, a.way());
        driven.add(b.way());
        if (!waysAgainstOneway(route, driven).isEmpty()) {
            return null; // the other route is wrong
        }
        Way first = path.ways().isEmpty() ? b.way() : path.ways().get(0);
        if (exits(a, entry).stream().noneMatch(first::containsNode)) {
            return null;
        }
        Way last = path.ways().isEmpty() ? a.way() : path.ways().get(path.ways().size() - 1);
        Node onto = b.way().getNodes().stream().filter(last::containsNode).findFirst().orElse(null);
        return onto == null ? null : new Search(path.ways(), onto, path.relationId());
    }

    private static List<Integer> waysAgainstOneway(Relation route, List<Way> ways) {
        return RouteUtils.waysAgainstOneway(route, ways.stream().map(way -> new RelationMember("", way)).toList());
    }

    private record Key(Node node, Way way) {
    }

    private record Step(Node node, Way way, Node from, double cost, Step previous) {
    }

    /**
     * Searches the cheapest drivable path from {@code start} (left at one of {@code exits}) to a node of
     * {@code target}: along the GPX track if there is one (nothing further from it than the corridor, nothing going
     * back along it), else the shortest. Oneways and turn restrictions are respected.
     */
    private static Search search(Relation route, Way start, Collection<Node> exits, Way target, GpxGuide guide) {
        for (Node e : exits) {
            if (target.containsNode(e)) {
                // the start way meets the target at e: in the middle of a part of a roundabout, that part needs a cut
                List<Cut> direct = new ArrayList<>();
                addCut(direct, start, e);
                addCut(direct, target, e);
                return new Search(List.of(), e, 0, direct);
            }
        }
        double limit = Double.POSITIVE_INFINITY;
        if (guide == null) {
            LatLon a = position(start);
            LatLon b = position(target);
            if (a != null && b != null) {
                limit = a.greatCircleDistance(b) * DETOUR_FACTOR + DETOUR_MARGIN_METRES;
            }
        }
        PriorityQueue<Step> queue = new PriorityQueue<>(Comparator.comparingDouble(Step::cost));
        Map<Key, Double> visited = new HashMap<>();
        for (Node e : exits) {
            if (e.isLatLonKnown()) {
                queue.add(new Step(e, start, null, 0, null));
            }
        }
        int expanded = 0;
        while (!queue.isEmpty() && expanded < SEARCH_LIMIT) {
            Step step = queue.remove();
            Key key = new Key(step.node(), step.way());
            if (visited.getOrDefault(key, Double.POSITIVE_INFINITY) <= step.cost()) {
                continue;
            }
            visited.put(key, step.cost());
            expanded++;
            if (step.way() != start && target.containsNode(step.node())
                    && PublicTransportMendRelationAction.violatedRestriction(route, target, step.way(), step.node())
                        == null
                    && PublicTransportMendRelationAction.checkOneWaySatisfiability(route, target, step.node())) {
                return new Search(ways(step), step.node(), 0, cuts(step, target, step.node()));
            }
            for (Way candidate : step.node().getParentWays()) {
                if (candidate == target || candidate == start || !candidate.isUsable()
                        || candidate.getNodesCount() < 2 || !StopWayFinder.isWaySuitableForMode(route, candidate)) {
                    continue;
                }
                if (candidate != step.way() && step.way() != null && PublicTransportMendRelationAction
                        .violatedRestriction(route, candidate, step.way(), step.node()) != null) {
                    continue;
                }
                expand(route, queue, step, candidate, guide, limit);
            }
        }
        return null;
    }

    private static void expand(Relation route, PriorityQueue<Step> queue, Step step, Way candidate, GpxGuide guide,
            double limit) {
        List<Node> nodes = candidate.getNodes();
        boolean ring = candidate.isClosed();
        int size = ring ? nodes.size() - 1 : nodes.size();
        int direction = RouteUtils.isOnewayForPublicTransport(candidate, route);
        for (int i = 0; i < size; i++) {
            if (nodes.get(i) != step.node()) {
                continue;
            }
            for (int offset : new int[] {1, -1}) {
                if ((offset > 0 && direction < 0) || (offset < 0 && direction > 0)) {
                    continue;
                }
                int j = i + offset;
                if (ring) {
                    j = (j + size) % size;
                } else if (j < 0 || j >= size) {
                    continue;
                }
                Node next = nodes.get(j);
                if (!next.isLatLonKnown() || next == step.from()) {
                    continue;
                }
                LatLon a = step.node().getCoor();
                LatLon b = next.getCoor();
                double length = a.greatCircleDistance(b);
                double cost = step.cost() + length;
                if (guide != null) {
                    double deviation = guide.edgeDeviation(a, b);
                    if (deviation > CORRIDOR_METRES || (!ring && guide.progressDelta(a, b) < -BACKWARD_METRES)) {
                        continue;
                    }
                    double ratio = deviation / GpxGuide.FOLLOW_THRESHOLD_METRES;
                    cost = step.cost() + length * (1 + ratio * ratio);
                } else if (cost > limit) {
                    continue;
                }
                queue.add(new Step(next, candidate, step.node(), cost, step));
            }
        }
    }

    /** The distinct ways of the steps leading to {@code last}, in order, without the start way. */
    private static List<Way> ways(Step last) {
        List<Way> reversed = new ArrayList<>();
        for (Step s = last; s != null && s.previous() != null; s = s.previous()) {
            if (reversed.isEmpty() || reversed.get(reversed.size() - 1) != s.way()) {
                reversed.add(s.way());
            }
        }
        List<Way> out = new ArrayList<>();
        for (int i = reversed.size() - 1; i >= 0; i--) {
            if (out.isEmpty() || out.get(out.size() - 1) != reversed.get(i)) {
                out.add(reversed.get(i));
            }
        }
        return out;
    }

    /**
     * Returns the route's members with the accepted legs and removals applied: the stops and other members first,
     * in their order, then the ways. A leg not taken keeps the route's own ways between its two stops; a route way
     * whose removal was not accepted stays, after the others.
     */
    static List<RelationMember> apply(Relation route, Plan plan, Collection<LegPlan> acceptedLegs,
            Collection<Way> acceptedRemovals) {
        return apply(route.getMembers(), plan, acceptedLegs, acceptedRemovals);
    }

    static List<RelationMember> apply(List<RelationMember> ms, Plan plan, Collection<LegPlan> acceptedLegs,
            Collection<Way> acceptedRemovals) {
        List<Way> chain = chain(plan, acceptedLegs);
        Map<Way, String> roles = new HashMap<>();
        List<RelationMember> out = new ArrayList<>();
        for (RelationMember m : ms) {
            if (PublicTransportMendRelationAction.isRouteWayMember(m)) {
                roles.putIfAbsent(m.getWay(), m.getRole());
            } else {
                out.add(m);
            }
        }
        for (Way w : chain) {
            out.add(new RelationMember(roles.getOrDefault(w, ""), w));
        }
        for (Way w : removals(ms, chain)) {
            if (!acceptedRemovals.contains(w)) {
                out.add(new RelationMember(roles.getOrDefault(w, ""), w));
            }
        }
        return out;
    }

    /** Returns whether every two consecutive ways share a node. */
    static boolean continuous(List<Way> ways) {
        for (int i = 1; i < ways.size(); i++) {
            if (!touch(ways.get(i - 1), ways.get(i))) {
                return false;
            }
        }
        return true;
    }

    static List<Way> routeWays(List<RelationMember> members) {
        return members.stream().filter(PublicTransportMendRelationAction::isRouteWayMember)
            .map(RelationMember::getWay).filter(Objects::nonNull).toList();
    }
}
