// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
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
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile.StopMembers;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests of {@link MissingStops}, on a street from west to east with a node every 350 m. */
class MissingStopsTest {
    /** South of the street: where one gets on when going east. */
    private static final double SOUTH = 50.9999;
    private static final double NORTH = 51.0001;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private final DataSet ds = new DataSet();
    private long nextId = 1;
    private final List<Node> street = new ArrayList<>();
    private final List<Way> ways = new ArrayList<>();

    MissingStopsTest() {
        for (int i = 0; i <= 5; i++) {
            street.add(node(i, 51.0));
        }
        for (int i = 0; i < 5; i++) {
            // every other way is drawn against the direction of travel
            ways.add(way("primary", i % 2 == 0 ? List.of(street.get(i), street.get(i + 1))
                : List.of(street.get(i + 1), street.get(i))));
        }
    }

    private Node node(double x, double lat) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(lat, 4 + x * 0.005));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(String highway, List<Node> nodes) {
        Way w = new Way(nextId++, 1);
        w.setNodes(nodes);
        w.put("highway", highway);
        ds.addPrimitive(w);
        return w;
    }

    private Node busStop(double x, double lat, String name) {
        Node n = node(x, lat);
        n.put("highway", "bus_stop");
        n.put("name", name);
        return n;
    }

    private Node position(int i, String name) {
        Node n = street.get(i);
        n.put("public_transport", "stop_position");
        n.put("bus", "yes");
        n.put("name", name);
        return n;
    }

    private Relation route(List<RelationMember> stops, List<Way> path) {
        Relation r = new Relation(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        List<RelationMember> members = new ArrayList<>(stops);
        path.forEach(w -> members.add(new RelationMember("", w)));
        r.setMembers(members);
        ds.addPrimitive(r);
        return r;
    }

    private static RelationMember platform(OsmPrimitive p) {
        return new RelationMember("platform", p);
    }

    private static RelationMember stop(Node p) {
        return new RelationMember("stop", p);
    }

    private static List<RelationMember> stopsAfter(Relation r, StopMembers style) {
        return MissingStops.of(r, style, false, 35).members().stream().filter(m -> !ways(m)).toList();
    }

    private static boolean ways(RelationMember m) {
        return m.isWay() && m.getRole().isEmpty();
    }

    @Test
    void newStopsGetTheirPlaceAmongTheOnesThereAre() {
        Node a = busStop(0.2, SOUTH, "A");
        Node b = busStop(1.5, SOUTH, "B");
        Node c = busStop(2.5, SOUTH, "C");
        Node d = busStop(4.5, SOUTH, "D");
        busStop(2.4, NORTH, "Across the road");
        Relation r = route(List.of(platform(a), platform(c)), ways);
        MissingStops.Result found = MissingStops.of(r, StopMembers.PLATFORMS, false, 35);
        assertEquals(List.of(platform(b), platform(d)), found.added());
        assertEquals(List.of(platform(a), platform(b), platform(c), platform(d)), found.members().subList(0, 4));
        assertEquals(ways, found.members().subList(4, 9).stream().map(RelationMember::getMember).toList());
    }

    @Test
    void theProfileSaysWhichMembersAStopGets() {
        Node a = busStop(1, SOUTH, "A");
        Node at = position(1, "A");
        Node b = busStop(2.5, SOUTH, "B");
        Relation r = route(List.of(), ways);
        assertEquals(List.of(platform(a), platform(b)), stopsAfter(r, StopMembers.PLATFORMS));
        assertEquals(List.of(stop(at), platform(a), platform(b)), stopsAfter(r, StopMembers.BOTH));
        assertEquals(List.of(stop(at)), stopsAfter(r, StopMembers.STOP_POSITIONS), "B has no stop_position");
    }

    @Test
    void aRouteWithoutPlatformsGetsOnlyStopPositions() {
        Relation tram = route(List.of(), ways);
        assertEquals(StopMembers.PLATFORMS, MissingStops.styleFor(tram, tram.getMembers()), "a bus without stops");
        tram.put("route", "tram");
        assertEquals(StopMembers.STOP_POSITIONS, MissingStops.styleFor(tram, tram.getMembers()), "a tram without stops");
        List<RelationMember> positions = List.of(stop(position(1, "A")));
        assertEquals(StopMembers.STOP_POSITIONS, MissingStops.styleFor(tram, positions));
        List<RelationMember> mixed = List.of(positions.get(0), platform(busStop(1, SOUTH, "A")));
        assertEquals(StopMembers.PLATFORMS, MissingStops.styleFor(tram, mixed));
        Relation bus = route(positions, ways);
        assertEquals(StopMembers.STOP_POSITIONS, MissingStops.styleFor(bus, bus.getMembers()));
    }

    @Test
    void aStrayPlatformDoesNotChangeARouteWithStopPositions() {
        List<RelationMember> members = new ArrayList<>(List.of(stop(position(1, "A")), stop(position(2, "B")),
            stop(position(3, "C")), platform(busStop(1, SOUTH, "A"))));
        Relation tram = route(members, ways);
        tram.put("route", "tram");
        assertEquals(StopMembers.STOP_POSITIONS, MissingStops.styleFor(tram, members));
        assertEquals(List.of(), MissingStops.of(tram, StopMembers.STOP_POSITIONS, false, 35).added());
        members.add(platform(busStop(2, SOUTH, "B")));
        assertEquals(StopMembers.PLATFORMS, MissingStops.styleFor(tram, members), "most stops have a platform");
        assertEquals(StopMembers.PLATFORMS, MissingStops.styleFor(tram, members.subList(3, 5)), "only platforms");
    }

    @Test
    void aPlatformWithoutStopPositionDoesNotHideTheStopNextToIt() {
        busStop(1.1, SOUTH, "A");
        Node at = position(1, "A");
        assertEquals(List.of(stop(at)), stopsAfter(route(List.of(), ways), StopMembers.STOP_POSITIONS));
    }

    @Test
    void aStopOfTheRouteGetsTheMemberItLacks() {
        Node a = busStop(1, SOUTH, "A");
        Node atA = position(1, "A");
        Node b = busStop(3, SOUTH, "B");
        Node atB = position(3, "B");
        Relation r = route(List.of(new RelationMember("platform_entry_only", a), stop(atB)), ways);
        assertEquals(List.of(new RelationMember("stop_entry_only", atA), new RelationMember("platform_entry_only", a),
            stop(atB), platform(b)), stopsAfter(r, StopMembers.BOTH));
        assertEquals(List.of(new RelationMember("platform_entry_only", a), stop(atB), platform(b)),
            stopsAfter(r, StopMembers.PLATFORMS));
        assertEquals(r.getMembers().subList(0, 2), stopsAfter(r, StopMembers.STOP_POSITIONS));
    }

    @Test
    void theStopPositionComesBeforeThePlatformThatWasThereFirst() {
        Node a = busStop(1, SOUTH, "A");
        Node at = position(1, "A");
        Node b = busStop(3.5, SOUTH, "B");
        Relation r = route(List.of(platform(a), stop(at)), ways);
        assertEquals(List.of(stop(at), platform(a), platform(b)), stopsAfter(r, StopMembers.BOTH));
    }

    @Test
    void theStopPositionOfTheOtherDirectionIsNotUsed() {
        Node a = busStop(1, SOUTH, "A");
        Node b = busStop(1.02, NORTH, "A");
        Node theirs = node(1.015, 51.0);
        ways.get(1).setNodes(List.of(street.get(2), theirs, street.get(1)));
        theirs.put("public_transport", "stop_position");
        theirs.put("bus", "yes");
        Relation r = route(List.of(), ways);
        Node ours = position(1, "A");
        assertEquals(List.of(stop(ours), platform(a)), stopsAfter(r, StopMembers.BOTH));
        List<Way> back = new ArrayList<>(ways);
        java.util.Collections.reverse(back);
        assertEquals(List.of(stop(theirs), platform(b)), stopsAfter(route(List.of(), back), StopMembers.BOTH));
    }

    @Test
    void anOutAndBackRouteGetsTheStopsOnBothSides() {
        Node a = busStop(1.5, SOUTH, "A");
        Node b = busStop(1.5, NORTH, "A");
        List<Way> path = new ArrayList<>(ways);
        for (int i = ways.size() - 1; i >= 0; i--) {
            path.add(ways.get(i));
        }
        assertEquals(List.of(platform(a), platform(b)), stopsAfter(route(List.of(), path), StopMembers.PLATFORMS));
    }

    @Test
    void stopsOfOtherModesAndOtherStreetsAreLeftOut() {
        Node tram = node(1.5, SOUTH);
        tram.put("public_transport", "platform");
        tram.put("tram", "yes");
        // a street 25 m to the south, with a stop in between, right next to it
        way("residential", List.of(node(2, 50.99977), node(3, 50.99977)));
        busStop(2.5, 50.99980, "Other street");
        // on the carriageway itself, as it was mapped long ago
        street.get(4).put("highway", "bus_stop");
        Node bus = node(3.5, SOUTH);
        bus.put("public_transport", "platform");
        bus.put("bus", "yes");
        assertEquals(List.of(platform(bus)), stopsAfter(route(List.of(), ways), StopMembers.PLATFORMS));
    }

    @Test
    void aStopAcrossTheRoadNearACornerIsLeftOut() {
        // the route comes from the west and turns north; this stop is on the left, 4 m from the street,
        // but it would be on the right side for a route that had only the street to the north
        Way north = way("primary", List.of(street.get(2), node(2, 51.01)));
        Node across = busStop(2.0002, 51.0002, "A");
        across.setCoor(new LatLon(51.00020, 4.00994));
        Node right = busStop(1.5, SOUTH, "B");
        assertEquals(List.of(platform(right)),
            stopsAfter(route(List.of(), List.of(ways.get(0), ways.get(1), north)), StopMembers.PLATFORMS));
        // the other way round it is on the side where one gets on, for both streets
        assertEquals(List.of(platform(across)),
            stopsAfter(route(List.of(), List.of(north, ways.get(1), ways.get(0))), StopMembers.PLATFORMS));
    }

    @Test
    void aStopThatIsMappedTwiceOrHasMoreBaysIsAddedOnce() {
        Node a = busStop(1.5, SOUTH, "A");
        Way outline = way("platform", List.of(node(1.49, 50.99988), node(1.53, 50.99988)));
        outline.put("public_transport", "platform");
        outline.put("bus", "yes");
        busStop(1.6, SOUTH, "A");
        assertEquals(List.of(platform(a)), stopsAfter(route(List.of(platform(a)), ways), StopMembers.PLATFORMS));
        assertEquals(1, stopsAfter(route(List.of(), ways), StopMembers.PLATFORMS).size());
    }

    @Test
    void aCompleteRouteStaysAsItIs() {
        Node a = busStop(1, SOUTH, "A");
        Relation r = route(List.of(stop(position(1, "A")), platform(a)), ways);
        MissingStops.Result found = MissingStops.of(r, StopMembers.BOTH, false, 35);
        assertEquals(List.of(), found.added());
        assertEquals(r.getMembers(), found.members());
    }

    @Test
    void aStopIsLeftOutIfTheDirectionOfTravelIsUnknown() {
        busStop(1.5, SOUTH, "A");
        MissingStops.Result found = MissingStops.of(route(List.of(), List.of(ways.get(1))), StopMembers.PLATFORMS, false, 35);
        assertEquals(found.added().isEmpty() ? 1 : 0, found.unclear());
        assertEquals(1, MissingStops.of(route(List.of(), List.of(ways.get(1))), StopMembers.PLATFORMS, true, 35).added().size());
    }

    /** A stop at the mouth of a side road, 11 m from the street and 2 m from the side road. */
    private Node stopAtSideRoad(String name) {
        way("service", List.of(street.get(4), node(4, 50.999)));
        return busStop(4.0003, 50.9999, name);
    }

    @Test
    void theLastStopOfTheRouteCanBeAtASideRoad() {
        Node a = busStop(1.5, SOUTH, "A");
        Node end = stopAtSideRoad("New Town");
        Relation r = route(List.of(platform(a)), ways);
        assertEquals(List.of(platform(a)), stopsAfter(r, StopMembers.PLATFORMS), "a stop of the side road");
        r.put("to", "New town");
        assertEquals(List.of(platform(a), platform(end)), stopsAfter(r, StopMembers.PLATFORMS));
        r.remove("to");
        r.put("from", "New Town");
        assertEquals(List.of(platform(a)), stopsAfter(r, StopMembers.PLATFORMS), "the route has a stop before it");
    }

    @Test
    void theFirstStopOfTheRouteCanBeAtASideRoad() {
        Node b = busStop(4.5, SOUTH, "B");
        Node start = stopAtSideRoad("New Town");
        Relation r = route(List.of(platform(b)), ways);
        r.put("from", "New Town");
        assertEquals(List.of(platform(start), platform(b)), stopsAfter(r, StopMembers.PLATFORMS));
        r.remove("from");
        r.put("to", "New Town");
        assertEquals(List.of(platform(b)), stopsAfter(r, StopMembers.PLATFORMS), "the route goes on after it");
    }
}
