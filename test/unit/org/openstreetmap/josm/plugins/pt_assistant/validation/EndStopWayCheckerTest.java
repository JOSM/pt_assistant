// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.spi.preferences.Config;

class EndStopWayCheckerTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private final DataSet ds = new DataSet();
    private long id = 1;

    private Node node(double lon, double lat, String... tags) {
        Node n = new Node(id++, 1);
        n.setCoor(new LatLon(lat, lon));
        for (int i = 0; i < tags.length; i += 2) {
            n.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(n);
        return n;
    }

    /** A street along lat 51 from lon {@code from} to {@code to}, in its own nodes (joined to {@code start}). */
    private Way street(Node start, double to) {
        Node end = node(to, 51.0);
        Way w = new Way(id++, 1);
        w.setNodes(List.of(start, end));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private Node platform(double lon) {
        return node(lon, 51.00005, "public_transport", "platform", "bus", "yes", "highway", "bus_stop");
    }

    private Relation route(RelationMember... members) {
        Relation r = new Relation(id++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("public_transport:version", "2");
        r.setMembers(List.of(members));
        ds.addPrimitive(r);
        return r;
    }

    private final Node n0 = node(4.000, 51.0);
    private final Way a = street(n0, 4.002);
    private final Way b = street(a.lastNode(), 4.004);
    private final Way c = street(b.lastNode(), 4.006);
    private final Way d = street(c.lastNode(), 4.008);
    private final Node first = platform(4.001);
    private final Node last = platform(4.007);

    private List<TestError> check(Relation r) {
        return EndStopWayChecker.check(new PTAssistantValidatorTest(), r, new PTRouteDataManager(r));
    }

    @Test
    void ends_without_their_way_are_reported_and_fixed() {
        Relation r = route(new RelationMember("platform", first), new RelationMember("platform", last),
            new RelationMember("", b), new RelationMember("", c));
        List<TestError> errors = check(r);
        assertEquals(2, errors.size());
        assertTrue(errors.stream().allMatch(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_END_STOP_WAY));

        for (TestError e : errors) {
            Command fix = EndStopWayChecker.fix(e);
            assertNotNull(fix);
            fix.executeCommand();
        }
        List<Way> ways = new ArrayList<>();
        for (RelationMember m : r.getMembers()) {
            if (m.isWay()) {
                ways.add(m.getWay());
            }
        }
        assertEquals(List.of(a, b, c, d), ways);
        assertTrue(check(r).isEmpty());
    }

    /** A platform mapped as a way is a stop, not itinerary: the way of the stop goes after all the stops. */
    @Test
    void a_platform_mapped_as_a_way_is_no_part_of_the_itinerary() {
        Node p0 = node(4.0005, 51.0001);
        Node p1 = node(4.0015, 51.0001);
        Way platformWay = new Way(id++, 1);
        platformWay.setNodes(List.of(p0, p1));
        platformWay.put("highway", "platform");
        platformWay.put("public_transport", "platform");
        ds.addPrimitive(platformWay);
        Relation r = route(new RelationMember("platform", first), new RelationMember("platform", platformWay),
            new RelationMember("platform", last), new RelationMember("", b), new RelationMember("", c),
            new RelationMember("", d));
        List<TestError> errors = check(r);
        assertEquals(1, errors.size());
        EndStopWayChecker.fix(errors.get(0)).executeCommand();

        List<RelationMember> members = r.getMembers();
        assertEquals(List.of(first, platformWay, last, a, b, c, d),
            members.stream().map(RelationMember::getMember).toList(),
            "the way comes after the platform that is a way, before the other ways");
    }

    @Test
    void ends_with_their_way_in_the_route_are_fine() {
        Relation r = route(new RelationMember("platform", first), new RelationMember("platform", last),
            new RelationMember("", a), new RelationMember("", b), new RelationMember("", c),
            new RelationMember("", d));
        assertTrue(check(r).isEmpty());
    }

    @Test
    void only_the_end_that_lacks_its_way_is_reported() {
        Relation r = route(new RelationMember("platform", first), new RelationMember("platform", last),
            new RelationMember("", a), new RelationMember("", b), new RelationMember("", c));
        List<TestError> errors = check(r);
        assertEquals(1, errors.size());
        assertEquals("PT: The way of the last stop is not in the route", errors.get(0).getMessage());
    }

    @Test
    void the_whole_validator_reports_the_way_instead_of_the_missing_stop_position() {
        Relation r = route(new RelationMember("platform", first), new RelationMember("platform", last),
            new RelationMember("", b), new RelationMember("", c));
        r.put("name", "Bus 1: A => B");
        PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
        validator.startTest(null);
        validator.visit(r);
        List<Integer> codes = validator.getErrors().stream().map(TestError::getCode).toList();
        assertEquals(2, codes.stream().filter(c -> c == PTAssistantValidatorTest.ERROR_CODE_END_STOP_WAY).count());
        assertEquals(0, codes.stream().filter(c -> c == PTAssistantValidatorTest.ERROR_CODE_END_STOP).count());
    }

    /** Bays of a bus station in one stop_area, which has a stop_position for one of them only. */
    @Test
    void the_stop_position_of_another_bay_does_not_count() {
        Node otherEnd = node(4.002, 50.9994);
        Node position = node(4.001, 50.9994, "public_transport", "stop_position", "bus", "yes");
        Way otherBay = new Way(id++, 1);
        otherBay.setNodes(List.of(node(4.000, 50.9994), position, otherEnd));
        otherBay.put("highway", "busway");
        ds.addPrimitive(otherBay);
        Node otherPlatform = node(4.001, 50.99943, "public_transport", "platform", "bus", "yes", "highway", "bus_stop");
        Relation area = new Relation(id++, 1);
        area.put("type", "public_transport");
        area.put("public_transport", "stop_area");
        area.setMembers(List.of(new RelationMember("stop", position), new RelationMember("platform", otherPlatform),
            new RelationMember("platform", first)));
        ds.addPrimitive(area);

        RelationMember bay = new RelationMember("platform", first);
        Relation r = route(bay, new RelationMember("platform", last), new RelationMember("", a),
            new RelationMember("", b), new RelationMember("", c), new RelationMember("", d));
        assertEquals(List.of(), check(r));
        assertEquals(a, StopWayFinder.find(r, bay));
        // another route from the other bay does not change that, one from this bay does not have to come first
        route(new RelationMember("platform", otherPlatform), new RelationMember("", otherBay));
        route(bay, new RelationMember("", a));
        assertEquals(a, StopWayFinder.certain(r, bay));
        assertEquals(otherBay, StopWayFinder.find(r, new RelationMember("platform", otherPlatform)));

        // without the platform it belongs to, it is the one of this stop, however far away
        area.setMembers(List.of(new RelationMember("stop", position), new RelationMember("platform", first)));
        assertEquals(1, check(r).size());
    }

    /**
     * A platform between two tracks, as at Hornusstraße in Freiburg: the trams arrive on one of them and depart on the
     * other, each with its own stop_position in the stop_area.
     */
    @Test
    void the_stop_position_in_the_route_tells_the_track_at_a_platform_between_two() {
        Node arrival = node(4.010, 51.0, "public_transport", "stop_position", "tram", "yes", "railway", "tram_stop");
        Node departure = node(4.010, 51.0001, "public_transport", "stop_position", "tram", "yes", "railway", "tram_stop");
        Way arriving = track(node(4.009, 51.0), arrival);
        Way departing = track(departure, node(4.009, 51.0001));
        Node platform = node(4.010, 51.00008, "public_transport", "platform", "tram", "yes", "railway", "platform");
        Relation area = new Relation(id++, 1);
        area.put("type", "public_transport");
        area.put("public_transport", "stop_area");
        area.setMembers(List.of(new RelationMember("stop", arrival), new RelationMember("stop", departure),
            new RelationMember("platform", platform)));
        ds.addPrimitive(area);
        Node start = arriving.firstNode();
        start.put("public_transport", "stop_position");
        start.put("tram", "yes");

        Relation r = route(new RelationMember("stop", start), new RelationMember("stop", arrival),
            new RelationMember("platform", platform), new RelationMember("", arriving));
        r.put("route", "tram");
        assertEquals(List.of(), check(r));
        // the same if the route lists the platforms only, on whichever of the tracks it is
        r.setMembers(List.of(new RelationMember("stop", start), new RelationMember("platform", platform),
            new RelationMember("", arriving)));
        assertEquals(List.of(), check(r));
        Relation other = route(new RelationMember("platform", platform), new RelationMember("stop", departing.lastNode()),
            new RelationMember("", departing));
        other.put("route", "tram");
        assertEquals(List.of(), check(other));

        // the track is missing: the one of the stop_position is proposed, not the one the platform is nearest to
        Way before = track(node(4.008, 51.0), start);
        r.setMembers(List.of(new RelationMember("stop", start), new RelationMember("stop", arrival),
            new RelationMember("platform", platform), new RelationMember("", before)));
        List<TestError> errors = check(r);
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).getHighlighted().contains(arriving), "not " + departing);
    }

    private Way track(Node from, Node to) {
        Way w = new Way(id++, 1);
        w.setNodes(List.of(from, to));
        w.put("railway", "tram");
        w.put("oneway", "yes");
        ds.addPrimitive(w);
        return w;
    }
}
