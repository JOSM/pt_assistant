// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * The corner of Worthingtonstraße and Wilhelmstraße in Crailsheim: Worthingtonstraße has a side for each direction, and
 * many routes had both of them.
 */
class GapRepairTest {

    private final DataSet ds = new DataSet();
    private final Node south = node(49.13970, 10.06830);
    private final Node fork = node(49.13980, 10.06840);
    private final Node west = node(49.14000, 10.06850);
    private final Node east = node(49.13998, 10.06860);
    private final Node jagst = node(49.13990, 10.06890);
    private final Way station = way("station", node(49.13900, 10.06800), south);
    private final Way worthington = way("worthington", south, fork);
    /** The side for the traffic to the station. */
    private final Way in = way("in", west, fork);
    /** The side for the traffic from the station. */
    private final Way out = way("out", fork, east);
    private final Way crossing = way("crossing", west, east);
    private final Way wilhelm = way("wilhelm", east, jagst);
    private final Way bridge = way("bridge", jagst, node(49.13980, 10.06990));

    GapRepairTest() {
        in.put("oneway", "yes");
        out.put("oneway", "yes");
    }

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(String name, Node a, Node b) {
        Way w = new Way();
        w.setNodes(List.of(a, b));
        w.put("highway", "primary");
        w.put("name", name);
        ds.addPrimitive(w);
        return w;
    }

    private Relation route(Way... ways) {
        Relation r = new Relation();
        r.put("type", "route");
        r.put("route", "bus");
        r.put("public_transport:version", "2");
        for (Way w : ways) {
            r.addMember(new RelationMember("", w));
        }
        ds.addPrimitive(r);
        return r;
    }

    private static List<String> names(Relation route) {
        return route.getMembers().stream().map(RelationMember::getMember).map(OsmPrimitive::getName).toList();
    }

    /** Runs the validator, and the one fix for the gap that it offers. */
    private static String fix(Relation route) {
        PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
        validator.visit(route);
        List<TestError> gaps = validator.getErrors().stream().filter(e -> List.of(
            PTAssistantValidatorTest.ERROR_CODE_SORTING, PTAssistantValidatorTest.ERROR_CODE_PARTIAL_SORTING,
            PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX, PTAssistantValidatorTest.ERROR_CODE_STUB_GAP)
            .contains(e.getCode())).toList();
        assertEquals(1, gaps.size(), validator.getErrors().toString());
        (gaps.get(0).getCode() == PTAssistantValidatorTest.ERROR_CODE_SORTING ? RouteChecker.fixSortingError(gaps.get(0))
            : RouteChecker.fixGap(gaps.get(0))).executeCommand();
        PTAssistantValidatorTest again = new PTAssistantValidatorTest();
        again.visit(route);
        assertTrue(again.getErrors().stream().noneMatch(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_DIRECTION
            || e.getCode() == PTAssistantValidatorTest.ERROR_CODE_GAP), names(route).toString());
        return gaps.get(0).getMessage();
    }

    /** As bus 67: taking out the one way right before the gap would leave the side against the traffic. */
    @Test
    void theSideForTheOtherDirectionIsTakenOut() {
        Relation route = route(station, worthington, in, crossing, out, wilhelm, bridge);
        assertEquals("PT: Route gap can be closed by removing two ways", fix(route));
        assertEquals(List.of("station", "worthington", "out", "wilhelm", "bridge"), names(route));
    }

    /** As bus 55: one more way would make it a loop around the traffic island, against the traffic. */
    @Test
    void noLoopIsMadeAroundTheTrafficIsland() {
        Relation route = route(bridge, wilhelm, out, in, crossing, worthington, station);
        fix(route);
        assertEquals(List.of("bridge", "wilhelm", "crossing", "in", "worthington", "station"), names(route));
    }

    /** As bus 66: the order of the sorter is without gaps, and against the traffic on both sides. */
    @Test
    void sortingDoesNotMakeThatLoopEither() {
        List<Way> ways = new ArrayList<>(List.of(station, worthington, in, out, crossing, wilhelm, bridge));
        Relation route = route(ways.toArray(Way[]::new));
        fix(route);
        assertEquals(List.of("station", "worthington", "out", "wilhelm", "bridge"), names(route));
        Collections.reverse(ways);
        Relation back = route(ways.toArray(Way[]::new));
        fix(back);
        assertEquals(List.of("bridge", "wilhelm", "crossing", "in", "worthington", "station"), names(back));
    }

    @Test
    void aMissingWayIsOnlyAddedInItsDirection() {
        Relation route = route(station, worthington, wilhelm, bridge);
        assertEquals("PT: Route gap can be closed by adding a single way", fix(route));
        assertEquals(List.of("station", "worthington", "out", "wilhelm", "bridge"), names(route));

        PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
        validator.visit(route(bridge, wilhelm, worthington, station));
        assertFalse(validator.getErrors().stream()
            .anyMatch(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX));
    }

    @Test
    void aWayWithAStopStays() {
        Relation route = route(station, worthington, in, crossing, out, wilhelm, bridge);
        List<RelationMember> itinerary = GapRepair.itinerary(route.getMembers());
        assertTrue(GapRepair.find(route, itinerary, 4, List.of()).isPresent());
        assertTrue(GapRepair.find(route, itinerary, 4, List.of(in)).isEmpty());
    }

    /** Weinmarkt in Dinkelsbühl has a stop_position, and bus=no. */
    @Test
    void aStopPositionOnAClosedRoadIsPartOfAWay() {
        south.put("public_transport", "stop_position");
        NodeChecker open = new NodeChecker(south, new PTAssistantValidatorTest());
        open.performSolitaryStopPositionTest();
        assertEquals(List.of(), open.getErrors());

        List.of(station, worthington).forEach(w -> w.put("bus", "no"));
        NodeChecker closed = new NodeChecker(south, new PTAssistantValidatorTest());
        closed.performSolitaryStopPositionTest();
        assertEquals(List.of("PT: Stop_position is on a way that public transport can not use"),
            closed.getErrors().stream().map(TestError::getMessage).toList());
        assertFalse(new PTAssistantValidatorTest().isFixable(closed.getErrors().get(0)), "it is no platform");
    }
}
