// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison;

class RelatedBusRouteChecksTest {
    @Test
    void doesNotOfferARepairThatLeavesTheGpxTrackOfTheOtherRoute() {
        DataSet data = new DataSet();
        Node a = node(data, 0, 0);
        Node b = node(data, 0, 0.002);
        Node c = node(data, 0.002, 0.001);
        // the other route takes the shortcut straight from a to b, the repaired route goes round by c
        Way shortcut = way(data, a, b);
        Way roundA = way(data, a, c);
        Way roundB = way(data, c, b);
        Relation other = new Relation();
        other.put("type", "route");
        other.put("route", "bus");
        other.addMember(new RelationMember("", shortcut));
        data.addPrimitive(other);
        RelatedBusRouteChecks.Issue issue = new RelatedBusRouteChecks.Issue(other, List.of(shortcut),
                List.of(roundA, roundB), "a", "b");
        GpxRouteComparison.TrackEntry straight = new GpxRouteComparison.TrackEntry("straight",
                List.of(new LatLon(0, 0), new LatLon(0, 0.002)));
        GpxRouteComparison.TrackEntry round = new GpxRouteComparison.TrackEntry("round",
                List.of(new LatLon(0, 0), new LatLon(0.002, 0.001), new LatLon(0, 0.002)));

        assertTrue(RelatedBusRouteChecks.contradictsGpx(issue, List.of(straight)));
        assertFalse(RelatedBusRouteChecks.contradictsGpx(issue, List.of(round)));
        assertFalse(RelatedBusRouteChecks.contradictsGpx(issue, List.of()));
    }

    @Test
    void offersRelatedReverseAndDisconnectedBusRoutesAtSharedOneWay() {
        DataSet data = new DataSet();
        Node start = node(data), end = node(data);
        Way shared = way(data, start, end);
        shared.put("oneway", "yes");
        Way approach = way(data, node(data), start);
        Way extension = way(data, end, node(data));
        Way disconnected = way(data, node(data), node(data));

        Relation active = route(data, approach, shared, extension);
        Relation healthy = route(data, shared, extension);
        Relation reverse = route(data, shared, approach);
        Relation gap = route(data, shared, disconnected);
        Map<Relation, Boolean> issues = RelatedBusRouteChecks.findIssues(active, List.of(shared)).stream()
                .collect(Collectors.toMap(issue -> issue.route, issue -> issue.gap));

        assertEquals(2, issues.size());
        assertFalse(issues.containsKey(healthy));
        assertEquals(Boolean.FALSE, issues.get(reverse));
        assertEquals(Boolean.TRUE, issues.get(gap));
        shared.put("oneway:bus", "no");
        assertTrue(RelatedBusRouteChecks.findIssues(active, List.of(shared)).isEmpty());
    }

    @Test
    void offersDifferentWaysOnlyBetweenTheStopsAroundTheRepair() {
        DataSet data = new DataSet();
        Node from = stop(data, "Engels Plein");
        Node to = stop(data, "Station");
        Node later = stop(data, "Next stop");
        Node activeMiddle = node(data);
        Way bridge = way(data, from, activeMiddle);
        Way exit = way(data, activeMiddle, to);
        Way continuation = way(data, to, later);
        Relation active = route(data, bridge, exit, continuation);
        addStops(active, from, to, later);

        Node extra = node(data);
        Way alternativeEntry = way(data, from, extra);
        Way alternativeExit = way(data, extra, to);
        Relation alternative = route(data, alternativeEntry, alternativeExit);
        addStops(alternative, from, to);

        Node interveningStop = stop(data, "Intervening stop");
        Relation extraStopRoute = route(data, way(data, from, interveningStop), way(data, interveningStop, to));
        extraStopRoute.addMember(0, new RelationMember("stop", from));
        extraStopRoute.addMember(1, new RelationMember("stop", interveningStop));
        extraStopRoute.addMember(2, new RelationMember("stop", to));

        Relation reverse = route(data, alternativeExit, alternativeEntry);
        addStops(reverse, to, from);

        Node elsewhere = node(data);
        Relation differsLater = route(data, bridge, exit, way(data, to, elsewhere), way(data, elsewhere, later));
        addStops(differsLater, from, to, later);

        Node remote = node(data);
        Relation disconnected = route(data, alternativeEntry, way(data, remote, to));
        addStops(disconnected, from, to);

        List<RelatedBusRouteChecks.Issue> differences = RelatedBusRouteChecks.findAlternatives(active, List.of(bridge));
        assertEquals(1, differences.size());
        assertEquals(alternative, differences.get(0).route);
        assertEquals(List.of(alternativeEntry, alternativeExit), differences.get(0).ways);
        assertEquals(List.of(bridge, exit), differences.get(0).replacementWays);
        assertTrue(differences.get(0).toString().contains("Engels Plein"));
        assertTrue(differences.get(0).toString().contains("Station"));

        org.openstreetmap.josm.command.Command command = differences.get(0).createReplacementCommand().orElseThrow();
        command.executeCommand();
        assertEquals(List.of(
                new RelationMember("stop", from),
                new RelationMember("stop", to),
                new RelationMember("", bridge),
                new RelationMember("", exit)), alternative.getMembers());
    }

    /**
     * The repaired route serves a stop on an island between two stops that the other route serves as well. The
     * other route does not call there and runs straight on: that is no difference to review.
     *
     * <pre>
     *        island
     *        /    \
     *   first ---- third
     * </pre>
     */
    @Test
    void doesNotOfferTheDetourByAStopThatTheOtherRouteDoesNotServe() {
        DataSet data = new DataSet();
        Node first = stop(data, "First");
        Node island = stop(data, "Island");
        Node third = stop(data, "Third");
        Way in = way(data, first, island);
        Way out = way(data, island, third);
        Relation active = route(data, in, out);
        addStops(active, first, island, third);
        Relation direct = route(data, way(data, first, third));
        addStops(direct, first, third);

        assertEquals(List.of(), RelatedBusRouteChecks.findAlternatives(active, List.of(in)));
        assertEquals(List.of(), RelatedBusRouteChecks.findAlternatives(active, List.of(in, out)));
    }

    @Test
    void matchesDifferentStopPositionsInTheSameStopAreas() {
        DataSet data = new DataSet();
        Node from = stop(data, "Engels Plein");
        Node to = stop(data, "Station");
        Node otherFrom = stop(data, "Engels Plein platform");
        Node otherTo = stop(data, "Station platform");
        addStopArea(data, from, otherFrom);
        addStopArea(data, to, otherTo);
        Node firstMiddle = node(data), otherMiddle = node(data);
        Way bridge = way(data, from, firstMiddle);
        Relation active = route(data, bridge, way(data, firstMiddle, to));
        addStops(active, from, to);
        Relation alternative = route(data, way(data, otherFrom, otherMiddle), way(data, otherMiddle, otherTo));
        addStops(alternative, otherFrom, otherTo);

        assertEquals(List.of(alternative), RelatedBusRouteChecks.findAlternatives(active, List.of(bridge)).stream()
                .map(issue -> issue.route).collect(Collectors.toList()));
    }

    @Test
    void locatesSharedPlatformsAlongDifferentWaysDespiteAnUnloadedIntermediatePlatform() {
        DataSet data = new DataSet();
        Node from = platform(data, "Engels Plein", 50.000025, 4.0002);
        Node to = platform(data, "Station", 50.000025, 4.0028);
        Node start = node(data, 50.0, 4.0);
        Node end = node(data, 50.0, 4.003);
        Node bridge = node(data, 50.0002, 4.0015);
        Node otherRoad = node(data, 49.9999, 4.0015);
        Way bridgeApproach = way(data, start, bridge);
        Relation active = route(data, bridgeApproach, way(data, bridge, end));
        active.addMember(0, new RelationMember("platform", from));
        active.addMember(1, new RelationMember("platform", to));
        Relation alternative = route(data, way(data, start, otherRoad), way(data, otherRoad, end));
        alternative.addMember(0, new RelationMember("platform", from));
        Node incomplete = new Node(1000);
        data.addPrimitive(incomplete);
        alternative.addMember(1, new RelationMember("platform", incomplete));
        alternative.addMember(2, new RelationMember("platform", to));

        assertEquals(List.of(alternative), RelatedBusRouteChecks.findAlternatives(active, List.of(bridgeApproach)).stream()
                .map(issue -> issue.route).collect(Collectors.toList()));
        assertEquals(List.of(alternative),
                RelatedBusRouteChecks.candidateRoutesWithIncompleteMembers(active, List.of(bridgeApproach)));
    }

    @Test
    void trimsSharedPrefixAndSuffixWaysToTheFixedSegment() {
        DataSet data = new DataSet();
        Node from = stop(data, "Engels Plein");
        Node n1 = node(data), n2 = node(data), n3 = node(data), n4 = node(data);
        Node to = stop(data, "Station");
        Way sharedPrefix = way(data, from, n1);
        Way fixed = way(data, n1, n2);
        Way sharedSuffix = way(data, n2, to);
        Relation active = route(data, sharedPrefix, fixed, sharedSuffix);
        addStops(active, from, to);

        Way old1 = way(data, n1, n3);
        Way old2 = way(data, n3, n4);
        Way old3 = way(data, n4, n2);
        Relation other = route(data, sharedPrefix, old1, old2, old3, sharedSuffix);
        addStops(other, from, to);

        List<RelatedBusRouteChecks.Issue> differences = RelatedBusRouteChecks.findAlternatives(active, List.of(fixed));
        assertEquals(1, differences.size());
        assertEquals(List.of(old1, old2, old3), differences.get(0).ways);
        assertEquals(List.of(fixed), differences.get(0).replacementWays);

        differences.get(0).createReplacementCommand().orElseThrow().executeCommand();
        assertEquals(List.of(
                new RelationMember("stop", from),
                new RelationMember("stop", to),
                new RelationMember("", sharedPrefix),
                new RelationMember("", fixed),
                new RelationMember("", sharedSuffix)), other.getMembers());
    }

    @Test
    void theWaysOfAnotherRouteCanBeTakenOverInThisOne() {
        DataSet data = new DataSet();
        Node from = stop(data, "Engels Plein");
        Node to = stop(data, "Station");
        Node n1 = node(data);
        Node n2 = node(data);
        Way shared = way(data, from, n1);
        Way own = way(data, n1, to);
        Way other1 = way(data, n1, n2);
        Way other2 = way(data, n2, to);
        Relation active = route(data, shared, own);
        addStops(active, from, to);
        Relation first = route(data, shared, other1, other2);
        first.put("ref", "12");
        addStops(first, from, to);
        Relation second = route(data, shared, other1, other2);
        second.put("ref", "14");
        addStops(second, from, to);

        List<RelatedBusRouteChecks.Comparison> comparisons = RelatedBusRouteChecks.Comparison.of(active,
                RelatedBusRouteChecks.findAlternatives(active, List.of(shared)));
        assertEquals(1, comparisons.size(), "one for the stretch, not one for each route");
        RelatedBusRouteChecks.Comparison comparison = comparisons.get(0);
        assertTrue(comparison.toString().contains("12, 14"), comparison.toString());
        assertEquals(List.of(List.of(shared, own), List.of(shared, other1, other2)),
                comparison.solutions().stream().map(LegSolutions.Solution::ways).toList());
        assertEquals(2, comparison.commandsForOthers(List.of()).size());

        comparison.commandForThisRoute(comparison.solutions().get(1)).orElseThrow().executeCommand();
        assertEquals(List.of(shared, other1, other2), ways(active));
        assertEquals(List.of(), RelatedBusRouteChecks.findAlternatives(active, List.of(shared)));
    }

    @Test
    void aSolutionTheMapperRejectedIsNotOfferedAgain() {
        LegSolutions.forgetRejected();
        DataSet data = new DataSet();
        Node from = stop(data, "Engels Plein");
        Node to = stop(data, "Station");
        Way in = way(data, node(data), from);
        Way own = way(data, from, to);
        Way other = way(data, from, to);
        Relation active = route(data, in, own);
        addStops(active, from, to);
        addStops(route(data, in, other), from, to);
        Relation third = route(data, in, other);
        addStops(third, from, to);
        assertEquals(2, RelatedBusRouteChecks.findAlternatives(active, List.of(own)).size());
        LegSolutions.reject(active, List.of(other));
        assertEquals(List.of(), RelatedBusRouteChecks.findAlternatives(active, List.of(own)));
        assertEquals(1, RelatedBusRouteChecks.findAlternatives(third, List.of(other)).size(), "only for that route");
        LegSolutions.forgetRejected();
    }

    @Test
    void offersToRepairAnotherRouteThatHasAGapThere() {
        DataSet data = new DataSet();
        Node from = stop(data, "Engels Plein");
        Node to = stop(data, "Station");
        Node n1 = node(data);
        Node n2 = node(data);
        Way in = way(data, node(data), from);
        Way out = way(data, to, node(data));
        Way first = way(data, from, n1);
        Way middle = way(data, n1, n2);
        Way last = way(data, n2, to);
        Relation active = route(data, in, first, middle, last, out);
        addStops(active, from, to);
        Relation connected = route(data, in, first, middle, last, out);
        addStops(connected, from, to);
        Relation broken = route(data, in, first, last, out);
        addStops(broken, from, to);

        List<RelatedBusRouteChecks.Issue> gaps = RelatedBusRouteChecks.findGaps(active, List.of(middle), List.of());
        assertEquals(List.of(broken), gaps.stream().map(issue -> issue.route).toList());
        assertTrue(gaps.get(0).gap);
        assertEquals(List.of(), RelatedBusRouteChecks.findAlternatives(active, List.of(middle)), "a gap is no solution");
        gaps.get(0).createReplacementCommand().orElseThrow().executeCommand();
        assertEquals(List.of(in, first, middle, last, out), ways(broken));
    }

    /**
     * As on Nynäsvägen in Stockholm: the lines share the road, but no two stops in a row, and all of them miss the
     * same way.
     */
    @Test
    void theSameGapIsClosedInRoutesThatShareNoStops() {
        DataSet data = new DataSet();
        Node n0 = node(data);
        Node n1 = node(data);
        Node n2 = node(data);
        Node n3 = node(data);
        Node n4 = node(data);
        Way in = way(data, n0, n1);
        Way before = way(data, n1, n2);
        Way missing = way(data, n2, n3);
        Way after = way(data, n3, n4);
        Way out = way(data, n4, node(data));
        Relation active = route(data, in, before, missing, after, out);
        Way otherIn = way(data, node(data), n1);
        Relation one = route(data, otherIn, before, after, out);
        Node stop = stop(data, "Elsewhere");
        addStops(one, stop);
        Relation two = route(data, in, before, after);
        Relation connected = route(data, in, before, missing, after);
        Relation back = route(data, out, after, before, in);
        Relation otherGap = route(data, in, before, out);

        assertEquals(List.of(), RelatedBusRouteChecks.findGaps(active, List.of(missing), List.of()));
        List<RelatedBusRouteChecks.Issue> gaps = RelatedBusRouteChecks.findSameGaps(active, List.of(missing), List.of());
        assertEquals(java.util.Set.of(one, two), gaps.stream().map(issue -> issue.route).collect(Collectors.toSet()),
            "not the one that is connected, nor the one that goes the other way; the last one lacks more than was repaired: "
                + ways(connected) + ways(back) + ways(otherGap));

        new RelatedBusRouteChecks.AllSameGaps(gaps).command().executeCommand();
        assertEquals(List.of(otherIn, before, missing, after, out), ways(one));
        assertEquals(new RelationMember("stop", stop), one.getMember(0));
        assertEquals(List.of(in, before, missing, after), ways(two));
        assertEquals(List.of(out, after, before, in), ways(back));
        assertEquals(List.of(), RelatedBusRouteChecks.findSameGaps(active, List.of(missing), List.of()));
    }

    private static List<Way> ways(Relation route) {
        return route.getMembers().stream().filter(RelationMember::isWay).map(RelationMember::getWay).toList();
    }

    private static Node platform(DataSet data, String name, double lat, double lon) {
        Node platform = node(data, lat, lon);
        platform.put("public_transport", "platform");
        platform.put("name", name);
        return platform;
    }

    private static Node stop(DataSet data, String name) {
        Node stop = node(data);
        stop.put("public_transport", "stop_position");
        stop.put("name", name);
        return stop;
    }

    private static void addStops(Relation route, Node... stops) {
        for (int i = 0; i < stops.length; i++) {
            route.addMember(i, new RelationMember("stop", stops[i]));
        }
    }

    private static void addStopArea(DataSet data, Node first, Node second) {
        Relation area = new Relation();
        area.put("type", "public_transport");
        area.put("public_transport", "stop_area");
        area.addMember(new RelationMember("stop", first));
        area.addMember(new RelationMember("stop", second));
        data.addPrimitive(area);
    }

    private static Node node(DataSet data) {
        return node(data, 50, 4);
    }

    private static Node node(DataSet data, double lat, double lon) {
        Node node = new Node(new LatLon(lat, lon));
        data.addPrimitive(node);
        return node;
    }

    private static Way way(DataSet data, Node a, Node b) {
        Way way = new Way();
        way.setNodes(List.of(a, b));
        data.addPrimitive(way);
        return way;
    }

    private static Relation route(DataSet data, Way... ways) {
        Relation relation = new Relation();
        relation.put("type", "route");
        relation.put("route", "bus");
        for (Way way : ways) {
            relation.addMember(new RelationMember("", way));
        }
        data.addPrimitive(relation);
        return relation;
    }
}
