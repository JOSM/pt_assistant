// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteSegment;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTWay;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** The search for the fixes of a stretch between two stops, and for how long they can be used. */
@Projection
class SegmentCheckerFixesTest {
    private final DataSet ds = new DataSet();

    @BeforeEach
    @AfterEach
    void clean() {
        SegmentChecker.reset();
    }

    private Node node(double lon) {
        Node node = new Node(new LatLon(50, lon));
        ds.addPrimitive(node);
        return node;
    }

    private Way way(Node... nodes) {
        Way way = new Way();
        way.put("railway", "tram");
        way.setNodes(List.of(nodes));
        ds.addPrimitive(way);
        return way;
    }

    private Relation route(List<Way> ways) {
        return routeOf(ways.stream().map(way -> new RelationMember("", way)).toList());
    }

    private Relation routeOf(List<RelationMember> members) {
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "tram");
        route.put("public_transport:version", "2");
        members.forEach(route::addMember);
        ds.addPrimitive(route);
        return route;
    }

    private static TestError.Builder error(Relation route) {
        return TestError.builder(new PTAssistantValidatorTest(), Severity.WARNING,
            PTAssistantValidatorTest.ERROR_CODE_STOP_BY_STOP).message("wrong").primitives(route);
    }

    private static PTRouteSegment segment(Relation route, Stream<PTWay> ways) {
        return new PTRouteSegment(null, null, ways.toList(), route);
    }

    private static PTRouteSegment segment(Relation route, Way... ways) {
        return segment(route, Stream.of(ways).map(way -> new PTWay(new RelationMember("", way))));
    }

    /** Looks for the fixes of a segment with all the ways of the route. */
    private static PTRouteSegment search(Relation route) {
        return search(route, route.getMembersCount());
    }

    /** Looks for the fixes of a segment with the first {@code ways} ways of the route. */
    private static PTRouteSegment search(Relation route, int ways) {
        PTRouteDataManager manager = new PTRouteDataManager(route);
        SegmentChecker checker = new SegmentChecker(route, new PTAssistantValidatorTest());
        checker.setManager(manager);
        PTRouteSegment wrong = segment(route, manager.getPTWays().stream().limit(ways));
        SegmentChecker.wrongSegmentBuilders.put(error(route), wrong);
        checker.findFixes();
        return wrong;
    }

    @Test
    void aRouteCanEndOnALoopOfTwoHalves() {
        Node in = node(4.0);
        Node out = node(4.001);
        PTRouteSegment wrong = search(route(List.of(way(in, out), way(out, in))));
        assertEquals(1, wrong.getFixVariants().size());
    }

    @Test
    void aLongRoadThatIsDrivenOutAndBackIsSearchedOnce() {
        List<Node> nodes = new ArrayList<>();
        for (int i = 0; i <= 40; i++) {
            nodes.add(node(4 + i / 1000.0));
        }
        List<Way> out = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            out.add(way(nodes.get(i), nodes.get(i + 1)));
        }
        List<Way> back = new ArrayList<>(out);
        Collections.reverse(back);
        List<Way> all = new ArrayList<>(out);
        all.addAll(back);
        // the road at the far end is missing: nothing leads to the last way
        all.add(way(node(4.5), node(4.501)));
        Relation route = route(all);
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> search(route));
    }

    @Test
    void theDirectWayIsNotLostBecauseOfAllTheWaysThroughADetour() {
        Node junction = node(4.001);
        Node beforeEnd = node(4.002);
        Way first = way(node(4.0), junction);
        Way direct = way(junction, beforeEnd);
        Way last = way(beforeEnd, node(4.003));
        List<Way> all = new ArrayList<>(List.of(first, direct, last));
        // a later part of the route, with a choice between two halves at each of its loops
        Node from = junction;
        for (int i = 0; i < 12; i++) {
            Node to = node(4.01 + i / 1000.0);
            all.add(way(from, to));
            all.add(way(from, to));
            from = to;
        }
        PTRouteSegment wrong = search(route(all), 3);
        // the others go around the first loop and come back
        assertEquals(List.of(first, direct, last),
            wrong.getFixVariants().get(0).stream().map(RelationMember::getWay).toList());
    }

    @Test
    void aRoadWithAnotherRoleOnTheWayBackIsOneChoice() {
        List<Node> nodes = new ArrayList<>();
        for (int i = 0; i <= 14; i++) {
            nodes.add(node(4 + i / 1000.0));
        }
        List<RelationMember> members = new ArrayList<>();
        members.add(new RelationMember("", way(nodes.get(0), nodes.get(1))));
        // two halves of a loop: this is the only real choice
        members.add(new RelationMember("", way(nodes.get(1), nodes.get(2))));
        members.add(new RelationMember("", way(nodes.get(1), nodes.get(2))));
        for (int i = 2; i < 13; i++) {
            members.add(new RelationMember("forward", way(nodes.get(i), nodes.get(i + 1))));
        }
        for (int i = 13; i > 2; i--) {
            members.add(new RelationMember("backward", members.get(i).getMember()));
        }
        members.add(new RelationMember("", way(nodes.get(13), nodes.get(14))));
        assertEquals(2, search(routeOf(members)).getFixVariants().size());
    }

    @Test
    void anErrorCanStillBeFixedAfterAnotherLayerWasValidated() {
        Node a = node(4.0);
        Node b = node(4.001);
        Node c = node(4.002);
        Way first = way(a, b);
        Way detour = way(b, node(4.003));
        Way last = way(c, node(4.004));
        Way link = way(b, c);
        Relation route = route(List.of(first, detour, last));
        TestError error = error(route).build();
        SegmentChecker.addCorrectSegment(segment(new Relation(), first, link, last));
        SegmentChecker.keepForFixes(Map.of(error, segment(route, first, detour, last)));

        // another validation starts and ends
        SegmentChecker.reset();
        SegmentChecker.keepForFixes(Map.of());

        Command fix = SegmentChecker.fixError(error);
        assertNotNull(fix, "the fix is still known");
        fix.executeCommand();
        assertEquals(List.of(first, link, last), route.getMembers().stream().map(RelationMember::getWay).toList());
    }
}
