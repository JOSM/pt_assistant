// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.SelectedRoutes.ChoiceModel;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.SelectedRoutes.Similarity;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.SelectedRoutes.Wanted;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/** A line that has number 5 in the feed and still has number 7 in OSM, so that its routes are not found by themselves. */
@BasicPreferences
class SelectedRoutesTest {
    private static final GtfsRoute LINE_5 = new GtfsRoute("r5", "5", "North - South", 3, "");
    private static final GtfsOperatorProfile PROFILE = GtfsOperatorProfile.GENERIC;

    private final DataSet ds = new DataSet();
    private final Map<String, GtfsStop> stops = new LinkedHashMap<>();
    private GtfsVariant there;
    private GtfsVariant back;
    private Relation routeThere;
    private Relation routeBack;

    /** Six stops, 500 m apart, with a pole at both sides of the road, 20 m apart; OSM lacks the last one. */
    @BeforeEach
    void setUp() {
        List<Node> east = new ArrayList<>();
        List<Node> west = new ArrayList<>();
        List<String> idsThere = new ArrayList<>();
        List<String> idsBack = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            double lat = 52.05 + i * 0.005;
            stops.put("e" + i, new GtfsStop("e" + i, "", "Stop " + i, lat, 20.44, ""));
            stops.put("w" + i, new GtfsStop("w" + i, "", "Stop " + i, lat, 20.4403, ""));
            idsThere.add("e" + i);
            idsBack.add(0, "w" + i);
            if (i < 5) {
                east.add(node(100 + i, lat, 20.44));
                west.add(0, node(200 + i, lat, 20.4403));
            }
        }
        there = new GtfsVariant("r5", idsThere, 11, "s1", "Stop 5");
        back = new GtfsVariant("r5", idsBack, 11, "s2", "Stop 0");
        routeThere = route(1, "platform", east);
        routeBack = route(2, "platform", west);
    }

    private Node node(long id, double lat, double lon) {
        Node n = new Node(id, 1);
        n.setCoor(new LatLon(lat, lon));
        n.put("public_transport", "platform");
        ds.addPrimitive(n);
        return n;
    }

    private Relation route(long id, String role, List<Node> nodes) {
        Relation r = new Relation(id, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("ref", "7");
        nodes.forEach(n -> r.addMember(new RelationMember(role, n)));
        ds.addPrimitive(r);
        return r;
    }

    private Wanted wanted(GtfsVariant variant) {
        return new Wanted(variant, LINE_5, variant.getShapeId(), VariantCalls.of(variant, LINE_5, stops,
            GtfsOsmIntegrator.indexPlatformsByRef(ds, PROFILE), ds, PROFILE));
    }

    private ChoiceModel model(List<Relation> routes, GtfsVariant... variants) {
        return new ChoiceModel(java.util.Arrays.stream(variants).map(this::wanted).toList(), routes, Map.of(), PROFILE);
    }

    @Test
    void theRoutesOfASelectedRouteMasterCount() {
        Relation master = new Relation(3, 1);
        master.put("type", "route_master");
        master.addMember(new RelationMember("", routeThere));
        master.addMember(new RelationMember("", routeBack));
        ds.addPrimitive(master);
        var other = new Relation(99, 1);
        assertEquals(List.of(routeBack, routeThere),
            SelectedRoutes.routes(SelectedRoutes.ids(List.of(routeBack, ds.getNodes().iterator().next(), master, other)), ds));
    }

    @Test
    void eachVariantGetsTheRouteOfItsDirection() {
        ChoiceModel model = model(List.of(routeBack, routeThere), there, back);
        assertEquals(Map.of(there, routeThere, back, routeBack), model.chosen());
        assertEquals("83% – 5 (feed: 6, OSM: 5)", model.getValueAt(0, 2));
        assertEquals("number 7, in the feed 5", model.getValueAt(0, 3));
    }

    @Test
    void theOppositeDirectionIsOnlyProposedWithoutAChoiceAndIsMentioned() {
        ChoiceModel single = model(List.of(routeBack), there);
        assertEquals(Map.of(there, routeBack), single.chosen());
        assertTrue(single.getValueAt(0, 3).toString().startsWith("opposite direction"), single.getValueAt(0, 3)::toString);
        assertEquals(Map.of(back, routeBack), model(List.of(routeBack), there, back).chosen());
    }

    @Test
    void aRouteWithStopPositionsOnlyIsComparedByPlace() {
        List<Node> positions = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Node n = new Node(300 + i, 1);
            n.setCoor(new LatLon(52.05 + i * 0.005, 20.44015));
            n.put("public_transport", "stop_position");
            ds.addPrimitive(n);
            positions.add(n);
        }
        Similarity s = SelectedRoutes.compare(wanted(there).calls(), route(4, "stop", positions));
        assertEquals(new Similarity(6, 1, 6, 6), s);
        assertEquals(100, s.percent());
    }

    @Test
    void aRouteWithoutStopsHasNothingInCommon() {
        Similarity s = SelectedRoutes.compare(wanted(there).calls(), route(4, "", List.of()));
        assertEquals(0, s.percent());
        assertFalse(s.isLikely());
        assertFalse(s.isOppositeDirection());
    }

    @Test
    void aRouteGoesToTheVariantItFitsBest() {
        Similarity good = new Similarity(6, 1, 6, 6);
        Similarity fair = new Similarity(4, 1, 6, 6);
        assertArrayEquals(new int[] {-1, 0}, SelectedRoutes.propose(new Similarity[][] {{fair}, {good}}));
        assertArrayEquals(new int[] {1, 0}, SelectedRoutes.propose(new Similarity[][] {{fair, fair}, {good, fair}}));
    }

    @Test
    void choosingARouteTakesItFromTheOtherVariant() {
        ChoiceModel model = model(List.of(routeThere, routeBack), there, back);
        model.setValueAt(model.getValueAt(1, 1), 0, 1);
        assertEquals(Map.of(there, routeBack), model.chosen());
        assertEquals(ChoiceModel.makeNew(), model.getValueAt(1, 1));
        model.setValueAt(ChoiceModel.makeNew(), 0, 1);
        assertEquals(Collections.emptyMap(), model.chosen());
    }

    @Test
    void aChosenRouteIsUpdatedInsteadOfANewOne() {
        Command command = GtfsOsmIntegrator.buildApplyLineCommand(ds, GtfsLine.groupRoutes(List.of(LINE_5), PROFILE).get(0),
            List.of(new GtfsOsmIntegrator.VariantApplySpec(LINE_5, there, null, routeThere)), stops, true, PROFILE);
        assertTrue(command.executeCommand());
        assertEquals("5", routeThere.get("ref"));
        assertEquals(6, routeThere.getMembersCount());
        assertEquals(2, GtfsOsmIntegrator.findCandidateRouteRelations(ds).size());
        List<Relation> routes = GtfsOsmIntegrator.findCandidateRouteRelations(ds);
        int[] found = GtfsRouteMatcher.matchCalls(List.of(there), List.of(GtfsOsmIntegrator.resolveVariantCalls(there, LINE_5,
            stops, GtfsOsmIntegrator.indexPlatformsByRef(ds, PROFILE), ds, PROFILE)), routes, Map.of("r5", LINE_5), PROFILE);
        assertSame(routeThere, routes.get(found[0]), "from now on it is found by itself");
    }
}
