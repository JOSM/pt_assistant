// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** Every gap of a route is reported, whatever its stops and tags are. */
@BasicPreferences
@Projection
class RouteGapTest {

    private final DataSet ds = new DataSet();
    private final Relation route = new Relation();

    RouteGapTest() {
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        ds.addPrimitive(route);
    }

    @AfterEach
    void forgetSegments() {
        SegmentChecker.reset();
    }

    private Node node(double lon) {
        Node n = new Node(new LatLon(50, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Node stop(Node n, String name) {
        n.put("public_transport", "stop_position");
        n.put("bus", "yes");
        n.put("name", name);
        route.addMember(new RelationMember("stop", n));
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private void ways(Way... ways) {
        for (Way w : ways) {
            route.addMember(new RelationMember("", w));
        }
    }

    private List<TestError> errors() {
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        test.startTest(null);
        test.visit(route);
        test.endTest();
        return test.getErrors();
    }

    private static long count(List<TestError> errors, int code) {
        return errors.stream().filter(e -> e.getCode() == code).count();
    }

    @Test
    void aGapOfARouteWithoutStopsIsReportedUntilItIsClosed() {
        Node b = node(4.01);
        Node c = node(4.03);
        Way first = way(node(4.0), b);
        Way last = way(c, node(4.04));
        ways(first, last);

        List<TestError> gaps = new ArrayList<>(errors().stream()
            .filter(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_GAP).toList());
        assertEquals(1, gaps.size());
        assertEquals(Set.of(first, last), Set.copyOf(gaps.get(0).getHighlighted()));
        assertFalse(RouteErrorReevaluator.clearResolvedErrors(gaps, List.of(route), RouteErrorReevaluator.RULES));

        route.addMember(1, new RelationMember("", way(b, c)));
        assertTrue(RouteErrorReevaluator.clearResolvedErrors(gaps, List.of(route), RouteErrorReevaluator.RULES));
        assertEquals(0, count(errors(), PTAssistantValidatorTest.ERROR_CODE_GAP));
    }

    @Test
    void aFromTagThatDiffersDoesNotHideAGap() {
        Node a = stop(node(4.0), "Aarschot");
        Node d = stop(node(4.04), "Diest");
        route.put("from", "Leuven");
        ways(way(a, node(4.01)), way(node(4.03), d));

        List<TestError> errors = errors();
        assertEquals(1, count(errors, PTAssistantValidatorTest.ERROR_CODE_FROM_TO_ROUTE_TAG));
        assertEquals(1, count(errors, PTAssistantValidatorTest.ERROR_CODE_GAP)
            + count(errors, PTAssistantValidatorTest.ERROR_CODE_STOP_BY_STOP), "the gap is reported once");
    }

    @Test
    void aGapIsReportedNextToOneThatASingleWayCloses() {
        Node b = node(4.01);
        Node c = node(4.02);
        Node d = node(4.03);
        way(b, c);
        // enough ways beside each gap: taking one or two away closes nothing
        Node a = node(4.0);
        Node e = node(4.04);
        Node f = node(4.05);
        Node g = node(4.08);
        Node h = node(4.09);
        ways(way(node(3.9), a), way(a, b), way(c, d), way(d, e), way(e, f),
            way(node(4.07), g), way(g, h), way(h, node(4.1)));

        List<TestError> errors = errors();
        assertEquals(1, count(errors, PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX));
        assertEquals(1, count(errors, PTAssistantValidatorTest.ERROR_CODE_GAP));
    }

    @Test
    void aClosedWayCanBeEnteredAndLeftAnywhere() {
        Node a = node(4.01);
        Node b = new Node(new LatLon(50.001, 4.015));
        ds.addPrimitive(b);
        Node c = node(4.02);
        Node start = new Node(new LatLon(49.999, 4.015));
        ds.addPrimitive(start);
        ways(way(node(4.0), a), way(start, c, b, a, start), way(c, node(4.03)));

        assertEquals(0, count(errors(), PTAssistantValidatorTest.ERROR_CODE_GAP));
    }

    @Test
    void theNameOfAPlatformIsComparedToo() {
        Node platform = node(4.0);
        platform.put("public_transport", "platform");
        platform.put("name", "Leuven Station perron 3");
        route.addMember(new RelationMember("platform", platform));
        route.put("from", "Leuven");
        assertEquals(0, count(errors(), PTAssistantValidatorTest.ERROR_CODE_FROM_TO_ROUTE_TAG));
        route.put("from", "Aarschot");
        assertEquals(1, count(errors(), PTAssistantValidatorTest.ERROR_CODE_FROM_TO_ROUTE_TAG));
    }

    @Test
    void theEdgeOfAPlatformIsNoTrack() {
        route.put("route", "train");
        route.put("from", "Aarschot");
        route.put("to", "Diest");
        Node a = stop(node(4.0), "Aarschot");
        Node b = node(4.01);
        Way edge = way(node(4.0001), node(4.0005));
        edge.remove("highway");
        edge.put("railway", "platform_edge");
        route.addMember(new RelationMember("platform", edge));
        Node d = stop(node(4.02), "Diest");
        for (Way track : List.of(way(a, b), way(b, d))) {
            track.remove("highway");
            track.put("railway", "rail");
            ways(track);
        }
        assertEquals(List.of(), errors().stream().map(TestError::getMessage).toList());
    }

    @Test
    void fromAndToCanBeSwapped() {
        Node a = stop(node(4.0), "Aarschot");
        Node d = stop(node(4.04), "Diest");
        ways(way(a, d));
        route.put("from", "Diest");
        route.put("to", "Aarschot");
        List<TestError> swapped = errors();
        assertEquals(List.of("PT: The from and to tags of the route seem to be swapped"),
            swapped.stream().map(TestError::getMessage).toList());
        route.put("to", "Hasselt");
        assertEquals(2, count(errors(), PTAssistantValidatorTest.ERROR_CODE_FROM_TO_ROUTE_TAG));
    }

    @Test
    void theGapFixOnlyAddsARoadThatTheVehicleCanUse() {
        Node b = node(4.01);
        Node c = node(4.02);
        Node a = node(4.0);
        Node d = node(4.03);
        ways(way(node(3.9), a), way(a, b), way(c, d), way(d, node(4.04)));
        Way between = way(b, c);
        for (String[] closed : List.of(new String[] {"coach", "coach", "no"}, new String[] {"share_taxi", "access", "no"})) {
            route.put("route", closed[0]);
            between.put(closed[1], closed[2]);
            between.put("bus", "yes");
            assertEquals(0, count(errors(), PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX), closed[0]);
            between.remove(closed[1]);
            assertEquals(1, count(errors(), PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX), closed[0]);
        }
    }

    @Test
    void anAreaWithoutItsOutlineIsNotReported() {
        Relation area = new Relation();
        area.put("type", "multipolygon");
        area.put("public_transport", "platform");
        Way outline = new Way(12345);
        ds.addPrimitive(outline);
        area.addMember(new RelationMember("outer", outline));
        ds.addPrimitive(area);
        route.addMember(new RelationMember("platform", area));
        ways(way(node(4.0), node(4.01)));
        assertEquals(0, count(errors(), PTAssistantValidatorTest.ERROR_CODE_STOP_NOT_SERVED));
    }
}
