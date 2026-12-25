// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests {@link StopAreas}. The road runs from west to east along y = 0; x and y are in metres. */
class StopAreasTest {

    private static final double LAT = 50.9;
    private static final double LON = 4.7;

    private DataSet ds;
    private Node southPlatform;
    private Node southPosition;
    private Node northPlatform;
    private Node northPosition;

    @BeforeAll
    static void initConfig() {
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @BeforeEach
    void twoStopsAtARoad() {
        ds = new DataSet();
        Way road = new Way();
        Node west = node(-300, 0);
        Node east = node(300, 0);
        road.setNodes(List.of(west, east));
        road.put("highway", "tertiary");
        ds.addPrimitive(road);
        southPlatform = platform(0, -5, "Kerk");
        southPosition = position(0, 0, "Kerk");
        northPlatform = platform(40, 5, "Kerk");
        northPosition = position(40, 0, "Kerk");
    }

    private Node node(double x, double y, String... tags) {
        Node n = new Node(new LatLon(LAT + y / 111_320, LON + x / (111_320 * Math.cos(Math.toRadians(LAT)))));
        for (int i = 0; i < tags.length; i += 2) {
            n.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(n);
        return n;
    }

    private Node platform(double x, double y, String name) {
        return node(x, y, "highway", "bus_stop", "public_transport", "platform", "bus", "yes", "name", name);
    }

    private Node position(double x, double y, String name) {
        return node(x, y, "public_transport", "stop_position", "bus", "yes", "name", name);
    }

    private Relation relation(String kind, OsmPrimitive... members) {
        Relation r = new Relation();
        r.put("type", "public_transport");
        r.put("public_transport", kind);
        r.setMembers(Arrays.stream(members).map(p -> new RelationMember("", p)).toList());
        ds.addPrimitive(r);
        return r;
    }

    private List<Relation> make(StopAreaStyle style, OsmPrimitive... stops) {
        StopAreas plan = StopAreas.of(ds, List.of(stops), style);
        assertEquals(List.of(), plan.doubts().stream().map(StopAreas.Doubt::reason).toList());
        return run(plan.outcome(List.of()));
    }

    private static List<Relation> run(StopAreas.Outcome outcome) {
        outcome.commands().forEach(Command::executeCommand);
        return outcome.relations();
    }

    @Test
    void oneForEachDirection() {
        List<Relation> made = make(StopAreaStyle.PER_DIRECTION, southPlatform, northPlatform);
        assertEquals(2, made.size());
        assertEquals(List.of(new RelationMember("stop", southPosition), new RelationMember("platform", southPlatform)),
            made.get(0).getMembers());
        assertEquals(List.of(northPosition, northPlatform), made.get(1).getMemberPrimitivesList());
        assertEquals("Kerk", made.get(0).getName());
        assertTrue(made.get(0).hasTag("type", "public_transport") && made.get(0).hasTag("public_transport", "stop_area"));
        // a second time there is nothing left to do
        assertEquals(List.of(), make(StopAreaStyle.PER_DIRECTION, southPlatform, northPlatform));
    }

    @Test
    void aGroupHoldsTheOnesOfTheSameNameAroundTheCorner() {
        Node corner = platform(150, 60, "Kerk");
        platform(100, -5, "Markt");
        List<Relation> made = make(StopAreaStyle.GROUPED, southPlatform);
        assertEquals(4, made.size());
        Relation group = made.get(3);
        assertTrue(group.hasTag("public_transport", "stop_area_group"));
        assertEquals(made.subList(0, 3), group.getMemberPrimitivesList());
        assertTrue(made.subList(0, 3).stream().anyMatch(r -> r.getMemberPrimitivesList().equals(List.of(corner))));
        assertEquals(List.of(), make(StopAreaStyle.GROUPED, southPlatform, corner));
    }

    @Test
    void oneForBothDirections() {
        List<Relation> made = make(StopAreaStyle.TOGETHER, southPlatform);
        assertEquals(1, made.size());
        assertEquals(Set.of(southPosition, southPlatform, northPosition, northPlatform), made.get(0).getMemberPrimitives());
    }

    @Test
    void onlyWhereDistancePairsTheWrongOnes() {
        assertEquals(List.of(), make(StopAreaStyle.WHERE_UNCLEAR, southPlatform, northPlatform));
        assertEquals(List.of(), make(StopAreaStyle.NONE, southPlatform, northPlatform));
        // the platform is next to the stop_position of the other direction, but a route tells which one is meant
        Node platform = platform(200, -5, "School");
        Node wrong = position(202, 0, "School");
        Node right = position(215, 0, "School");
        platform(214, 5, "School");
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.setMembers(List.of(new RelationMember("stop", right), new RelationMember("platform", platform)));
        ds.addPrimitive(route);
        List<Relation> made = make(StopAreaStyle.WHERE_UNCLEAR, southPlatform, platform);
        assertEquals(1, made.size());
        assertEquals(List.of(right, platform), made.get(0).getMemberPrimitivesList());
        assertTrue(!made.get(0).getMemberPrimitives().contains(wrong));
    }

    @Test
    void whatStandsAtTheStopGoesAlong() {
        Node shelter = node(2, -6, "amenity", "shelter", "shelter_type", "public_transport");
        Node bench = node(-3, -6, "amenity", "bench");
        Node basket = node(4, -5, "amenity", "waste_basket");
        node(3, -7, "amenity", "shelter", "shelter_type", "picnic_shelter");
        node(0, -60, "amenity", "bench");
        // on the other side of the road, where no stop is
        node(1, 3, "amenity", "bench");
        List<Relation> made = make(StopAreaStyle.PER_DIRECTION, southPlatform);
        assertEquals(Set.of(southPosition, southPlatform, shelter, bench, basket), made.get(0).getMemberPrimitives());
        assertEquals("", made.get(0).getMember(2).getRole());
    }

    @Test
    void whatIsNotCertainIsAskedAndCanBeLeftOut() {
        Node far = node(12, -6, "amenity", "bench");
        StopAreas plan = StopAreas.of(ds, List.of(southPlatform), StopAreaStyle.PER_DIRECTION);
        assertEquals(1, plan.doubts().size());
        assertSame(far, plan.doubts().get(0).member());
        assertEquals("Kerk", plan.doubts().get(0).area().label());
        List<Relation> made = run(plan.outcome(plan.doubts()));
        assertEquals(List.of(southPosition, southPlatform), made.get(0).getMemberPrimitivesList());

        // between two stops
        Node a = platform(-100, -5, "A");
        platform(-92, -5, "B");
        Node between = node(-96, -5, "amenity", "waste_basket");
        plan = StopAreas.of(ds, List.of(a), StopAreaStyle.PER_DIRECTION);
        assertEquals(List.of(between), plan.doubts().stream().map(StopAreas.Doubt::member).toList());
        assertEquals(1, run(plan.outcome(List.of())).size());
    }

    @Test
    void aRelationThatExistsGetsOnlyWhatItLacks() {
        Relation existing = relation("stop_area", southPlatform);
        existing.put("name", "Kerk (Dorp)");
        Node bench = node(-3, -6, "amenity", "bench");
        List<Relation> made = make(StopAreaStyle.PER_DIRECTION, southPlatform);
        assertEquals(List.of(existing), made);
        assertEquals(List.of(southPlatform, southPosition, bench), existing.getMemberPrimitivesList());
        assertEquals("Kerk (Dorp)", existing.getName());
    }

    @Test
    void separateRelationsThatExistAreNotJoined() {
        Relation south = relation("stop_area", southPosition, southPlatform);
        Relation north = relation("stop_area", northPosition, northPlatform);
        assertEquals(List.of(), make(StopAreaStyle.TOGETHER, southPlatform, northPlatform));
        assertEquals(2, south.getMembersCount());
        // a group is made from them
        List<Relation> made = make(StopAreaStyle.GROUPED, southPlatform);
        assertEquals(List.of(south, north), made.get(0).getMemberPrimitivesList());
    }

    @Test
    void aNodeOnItsOutlineIsOnePlatform() {
        Way outline = new Way();
        outline.setNodes(List.of(node(-8, -4), node(8, -4)));
        outline.put("public_transport", "platform");
        outline.put("highway", "platform");
        ds.addPrimitive(outline);
        List<Relation> made = make(StopAreaStyle.PER_DIRECTION, southPlatform, outline);
        assertEquals(1, made.size());
        assertEquals(Set.of(southPosition, outline, southPlatform), made.get(0).getMemberPrimitives());
    }

    @Test
    void aStopWithoutAnythingElseGetsNone() {
        Node alone = platform(-200, -5, "Alleen");
        assertEquals(List.of(), make(StopAreaStyle.PER_DIRECTION, alone));
        assertEquals("Oostende Station", StopAreas.withoutPlatform("Oostende Station perron 4"));
        assertNull(StopAreaStyle.fromKey(""));
    }

    @Test
    void aSharedStopPositionWithoutANameIsAsked() {
        ds.removePrimitive(northPosition);
        southPosition.remove("name");
        northPlatform.setCoor(new LatLon(southPlatform.lat() + 10 / 111_320d, southPlatform.lon()));
        StopAreas plan = StopAreas.of(ds, List.of(southPlatform, northPlatform), StopAreaStyle.PER_DIRECTION);
        assertEquals(1, plan.doubts().size());
        assertSame(southPosition, plan.doubts().get(0).member());
    }
}
