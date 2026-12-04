// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.Projection;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.Subroute;

class ComposedBusRoutesTest {
    @Test
    void sharesDirectedSectionsAndKeepsCallsOnTheirRoutes() {
        Node a = node(0), b = node(1), c = node(2), d = node(3);
        Node e = node(4), f = node(5), g = node(6);
        Way ab = way(a, b), bc = way(c, b), cd = way(c, d);
        Way de = way(d, e), ef = way(e, f), fg = way(f, g);
        Way branch = way(c, node(7)), approach = way(node(8), d);

        Relation routeA = route(List.of(a, b, d, e, f), ab, bc, cd, de, ef, fg);
        Relation routeB = route(List.of(b), ab, bc, branch);
        Relation routeC = route(List.of(d, e, f), approach, de, ef, fg);
        Relation reverse = route(List.of(f, e, d), fg, ef, de, cd, bc, ab);
        ComposedBusRoutes model = ComposedBusRoutes.build(List.of(routeA, routeB, routeC, reverse));
        ComposedBusRoutes.Route composedA = model.routes().get(0);
        Subroute first = composedA.path().get(0).subroute();
        Subroute second = composedA.path().get(2).subroute();

        assertEquals(2, model.subroutes().size());
        assertSame(first, model.routes().get(1).path().get(0).subroute());
        assertSame(second, model.routes().get(2).path().get(1).subroute());
        assertEquals(List.of(ab, bc), first.ways());
        assertEquals(List.of(a, b, c), first.nodes());
        assertEquals(List.of(de, ef, fg), second.ways());
        assertNull(composedA.path().get(1).subroute());
        assertEquals(List.of(a, b), calls(first, routeA));
        assertEquals(List.of(b), calls(first, routeB));
        assertEquals(List.of(d, e, f), calls(second, routeA));
        assertEquals(List.of(d, e, f), calls(second, routeC));
        assertEquals(2, second.uses().size());
        assertEquals(routeA.getMembers(), composedA.expandMembers());
        assertEquals(reverse.getMembers(), model.routes().get(3).expandMembers());
        assertEquals(5, composedA.stops().size());
    }

    @Test
    void leavesSharedSingletonInlineAndKeepsRepeatedCallsDistinct() {
        Node a = node(0), b = node(1), c = node(2), d = node(3), e = node(4);
        Way ab = way(a, b), bc = way(b, c), ca = way(c, a), ad = way(a, d), de = way(d, e);
        Relation loop = route(List.of(b, c, b, d), ab, bc, ca, ab, way(b, d), de);
        Relation other = route(List.of(d), ad, de);

        ComposedBusRoutes model = ComposedBusRoutes.build(List.of(loop, other));
        ComposedBusRoutes.Route composed = model.routes().get(0);
        assertEquals(List.of(), model.subroutes());
        assertEquals(List.of(4, 5, 7, 8), composed.stops().stream()
                .map(ComposedBusRoutes.StopCall::wayMemberIndex).collect(Collectors.toList()));
        assertEquals(loop.getMembers(), composed.expandMembers());
    }

    @Test
    void locatesPlatformCallsByStopAreaAndRetainsBoardingRole() {
        Node a = node(0), b = node(1), c = node(2);
        Node platform = new Node(new LatLon(50.001, 4.001));
        platform.put("public_transport", "platform");
        Way ab = way(a, b), bc = way(b, c);
        Relation aRoute = route(List.of(), ab, bc);
        aRoute.addMember(0, new RelationMember("platform_exit_only", platform));
        Relation bRoute = route(List.of(), ab, bc);
        Relation area = new Relation();
        area.put("type", "public_transport");
        area.put("public_transport", "stop_area");
        area.addMember(new RelationMember("platform", platform));
        area.addMember(new RelationMember("stop", b));
        DataSet data = new DataSet();
        for (Node node : List.of(a, b, c, platform)) {
            data.addPrimitive(node);
        }
        data.addPrimitive(ab);
        data.addPrimitive(bc);
        data.addPrimitive(area);
        data.addPrimitive(aRoute);
        data.addPrimitive(bRoute);

        ComposedBusRoutes model = ComposedBusRoutes.build(List.of(aRoute, bRoute));
        Subroute subroute = model.subroutes().get(0);
        assertEquals(List.of(b), calls(subroute, aRoute));
        assertEquals(List.of(), calls(subroute, bRoute));
        assertEquals("platform_exit_only", subroute.servedStops().get(0).call().member().getRole());
        assertEquals(aRoute.getMembers(), model.routes().get(0).expandMembers());
    }

    @Test
    void sharesTheTraversedArcOfARoundabout() {
        Node a = node(0), b = node(1), c = node(2), d = node(3), e = node(4);
        c.setCoor(new LatLon(50.001, 4.002));
        Way entry = way(a, b), exit = way(d, e);
        Way roundabout = way(b, c, d, new Node(new LatLon(49.999, 4.002)), b);
        roundabout.put("junction", "roundabout");
        Relation first = route(List.of(c), entry, roundabout, exit);
        Relation second = route(List.of(), entry, roundabout, exit);

        Projection oldProjection = ProjectionRegistry.getProjection();
        try {
            ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
            ComposedBusRoutes model = ComposedBusRoutes.build(List.of(first, second));
            Subroute shared = model.subroutes().get(0);
            assertEquals(List.of(entry, roundabout, exit), shared.ways());
            assertEquals(List.of(a, b, c, d, e), shared.nodes());
            assertEquals(List.of(c), calls(shared, first));
        } finally {
            if (oldProjection != null) {
                ProjectionRegistry.setProjection(oldProjection);
            }
        }
    }

    @Test
    void distinguishesDifferentArcsOnSameRoundaboutAndClosedLoops() {
        Node a = node(1), b = node(2), c = node(3), d = node(4);
        b.setCoor(new LatLon(50.001, 4.002));
        d.setCoor(new LatLon(49.999, 4.002));
        Way roundabout = way(a, b, c, d, a);
        roundabout.put("junction", "roundabout");
        Way inA = way(node(0), a);
        Way outB = way(b, node(11));
        Way outC = way(c, node(12));

        Relation routeAB = route(List.of(), inA, roundabout, outB);
        Relation routeAC = route(List.of(), inA, roundabout, outC);

        Projection oldProjection = ProjectionRegistry.getProjection();
        try {
            ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
            ComposedBusRoutes model = ComposedBusRoutes.build(List.of(routeAB, routeAC));
            assertEquals(0, model.subroutes().size());
            assertEquals(List.of(a, b), model.routes().get(0).path().get(1).ways().get(0).nodes());
            assertEquals(List.of(a, b, c), model.routes().get(1).path().get(1).ways().get(0).nodes());
        } finally {
            if (oldProjection != null) {
                ProjectionRegistry.setProjection(oldProjection);
            }
        }
    }

    @Test
    void cachesSnapshotPerDataSetVersionAndInvalidatesOnMutation() {
        DataSet data = new DataSet();
        Node a = new Node(new LatLon(50.85, 4.35));
        Node b = new Node(new LatLon(50.85, 4.36));
        Way ab = new Way();
        ab.setNodes(List.of(a, b));
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.addMember(new RelationMember("", ab));
        data.addPrimitive(a);
        data.addPrimitive(b);
        data.addPrimitive(ab);
        data.addPrimitive(route);

        ComposedBusRoutes first = ComposedBusRoutes.forDataSet(data);
        ComposedBusRoutes second = ComposedBusRoutes.forDataSet(data);
        assertSame(first, second);
        assertEquals(1, first.routes().size());

        route.put("ref", "1");
        ComposedBusRoutes third = ComposedBusRoutes.forDataSet(data);
        assertEquals(1, third.routes().size());
        assertNotSame(first, third);
    }

    @Test
    void buildForPaintingOptionallyIncludesNonPtModesAndLoadsF74F75() {
        DataSet cycling = TestFiles.importOsmFile(TestFiles.F74_F75(), "F74_F75");
        assertEquals(0, ComposedBusRoutes.build(cycling.getRelations()).routes().size());
        ComposedBusRoutes painted = ComposedBusRoutes.buildForPainting(cycling.getRelations(), true);
        assertFalse(painted.routes().isEmpty());
    }

    private static List<Node> calls(Subroute subroute, Relation route) {
        return subroute.servedStops().stream().filter(stop -> stop.route().relation() == route)
                .map(stop -> stop.call().node()).collect(Collectors.toList());
    }

    private static Node node(int offset) {
        Node node = new Node(new LatLon(50, 4 + offset * 0.001));
        node.put("public_transport", "stop_position");
        return node;
    }

    private static Way way(Node... nodes) {
        Way way = new Way();
        way.setNodes(Arrays.asList(nodes));
        return way;
    }

    private static Relation route(List<Node> stops, Way... ways) {
        Relation relation = new Relation();
        relation.put("type", "route");
        relation.put("route", "bus");
        List<RelationMember> members = new ArrayList<>();
        stops.forEach(stop -> members.add(new RelationMember("stop_entry_only", stop)));
        Arrays.stream(ways).forEach(way -> members.add(new RelationMember("", way)));
        relation.setMembers(members);
        return relation;
    }
}
