// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;

/**
 * A route that drives several ways in a row against their oneway direction (the pieces of a roundabout, say): all of
 * them are proposed for removal together. And ways that are selected when the helper starts are where it starts.
 */
class RoutingHelperOnewayRunTest {
    private DataSet ds;
    private final List<Node> nodes = new ArrayList<>();

    @BeforeEach
    void setUp() {
        org.openstreetmap.josm.spi.preferences.Config.setPreferencesInstance(
            new org.openstreetmap.josm.data.Preferences());
        org.openstreetmap.josm.data.projection.ProjectionRegistry.setProjection(
            org.openstreetmap.josm.data.projection.Projections.getProjectionByCode("EPSG:3857"));
        ds = new DataSet();
        nodes.clear();
        for (int i = 0; i < 8; i++) {
            Node n = new Node(new LatLon(50.0, 4.0 + i * 0.001));
            ds.addPrimitive(n);
            nodes.add(n);
        }
    }

    /** A road from node {@code a} to node {@code b}, drawn in that direction. */
    private Way road(int a, int b, String... tags) {
        Way w = new Way();
        w.setNodes(List.of(nodes.get(a), nodes.get(b)));
        w.put("highway", "tertiary");
        for (int i = 0; i < tags.length; i += 2) {
            w.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(w);
        return w;
    }

    private RoutingHelperHarness walkFromStart(Way... ways) throws Exception {
        Relation route = RoutingHelperHarness.busRoute(ds, ways);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.currentIndex = 0;
        h.callNextWay(0);
        return h;
    }

    @Test
    void allTheWaysInARowThatAreDrivenAgainstTheirDirectionAreProposedForRemoval() throws Exception {
        Way approach = road(0, 1);
        Way oneway = road(2, 1, "oneway", "yes");
        // a piece of a roundabout: oneway without the tag
        Way roundabout = road(3, 2, "junction", "roundabout");
        Way reversed = road(3, 4, "oneway", "-1");
        Way exit = road(4, 5);
        RoutingHelperHarness h = walkFromStart(approach, oneway, roundabout, reversed, exit);
        assertEquals(List.of(1, 2, 3), h.removalProposed);
    }

    @Test
    void aOnewayThatIsDrivenTheRightWayAfterItStays() throws Exception {
        Way approach = road(0, 1);
        Way against = road(2, 1, "oneway", "yes");
        Way along = road(2, 3, "oneway", "yes");
        Way exit = road(3, 4);
        RoutingHelperHarness h = walkFromStart(approach, against, along, exit);
        assertEquals(List.of(1), h.removalProposed);
    }

    @Test
    void aOnewayThatBusesMayDriveBothWaysEndsTheRun() throws Exception {
        Way approach = road(0, 1);
        Way against = road(2, 1, "oneway", "yes");
        Way busesBothWays = road(3, 2, "oneway", "yes", "oneway:bus", "no");
        Way exit = road(3, 4);
        RoutingHelperHarness h = walkFromStart(approach, against, busesBothWays, exit);
        assertEquals(List.of(1), h.removalProposed);
    }

    @Test
    void aWayAfterAGapIsNotPartOfTheRun() throws Exception {
        Way approach = road(0, 1);
        Way against = road(2, 1, "oneway", "yes");
        Way elsewhere = road(5, 4, "oneway", "yes");
        Way exit = road(5, 6);
        RoutingHelperHarness h = walkFromStart(approach, against, elsewhere, exit);
        assertEquals(List.of(1), h.removalProposed);
    }

    @Test
    void theHelperStartsOneWayBeforeTheSelectedWaysAndEndsOneWayAfter() {
        Way a = road(0, 1);
        Way b = road(1, 2);
        Way c = road(2, 3);
        Way d = road(3, 4);
        Way e = road(4, 5);
        Way f = road(5, 6);
        Relation route = RoutingHelperHarness.busRoute(ds, a, b, c, d, e, f);
        List<RelationMember> members = new ArrayList<>(route.getMembers());
        members.add(0, new RelationMember("platform", nodes.get(7)));
        // the stop is member 0, the ways are 1 to 6
        assertArrayEquals(new int[] {2, 5},
            PublicTransportMendRelationAction.selectedStretch(members, List.of(d, c)));
        assertArrayEquals(new int[] {1, 3},
            PublicTransportMendRelationAction.selectedStretch(members, List.of(a, b)));
        assertArrayEquals(new int[] {5, 6},
            PublicTransportMendRelationAction.selectedStretch(members, List.of(f)));
    }

    @Test
    void aSelectionWithoutWaysOfTheRouteOrOfAllOfThemIsNoPartToStartWith() {
        Way a = road(0, 1);
        Way b = road(1, 2);
        Way c = road(2, 3);
        Way other = road(6, 7);
        Relation route = RoutingHelperHarness.busRoute(ds, a, b, c);
        assertNull(PublicTransportMendRelationAction.selectedStretch(route.getMembers(), List.of(other)));
        assertNull(PublicTransportMendRelationAction.selectedStretch(route.getMembers(), List.of()));
        assertNull(PublicTransportMendRelationAction.selectedStretch(route.getMembers(), List.of(a, b, c)));
        assertNull(PublicTransportMendRelationAction.selectedStretch(route.getMembers(), List.of(b)));
    }

    @Test
    void afterTheSelectedPartTheHelperStopsUnlessTheWholeRouteIsAskedFor() throws Exception {
        Way a = road(0, 1);
        Way b = road(1, 2);
        Way c = road(2, 3);
        Way d = road(3, 4);
        Way e = road(4, 5);
        Relation route = RoutingHelperHarness.busRoute(ds, a, b, c, d, e);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.fixSelectedPartFirst(a, c);
        h.startMending();
        // nothing is wrong between a and c: the walk ends at c and does not go on to the end of the route
        assertEquals(1, h.asked);
        assertEquals(1, h.ended);
        assertEquals(2, h.currentIndex);
    }

    @Test
    void theWalkOfTheSelectedPartDoesNotEndTheOneThroughTheWholeRoute() throws Exception {
        Relation route = RoutingHelperHarness.busRoute(ds, road(0, 1), road(1, 2), road(2, 3), road(3, 4), road(4, 5));
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.wholeRouteNext = true;
        int[] starts = {0};
        // the new walk asks something on the map and waits for the answer
        h.wholeRouteStart = () -> {
            starts[0]++;
            h.nextIndex = true;
        };
        h.fixSelectedPartFirst(route.getMember(1).getWay(), route.getMember(4).getWay());
        h.startMending();
        assertEquals(1, starts[0]);
        assertEquals(0, h.ended, "the question of the new walk is still open");
    }
}
