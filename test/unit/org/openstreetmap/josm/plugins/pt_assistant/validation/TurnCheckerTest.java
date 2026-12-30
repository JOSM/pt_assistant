// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/**
 * Tests {@link TurnChecker}.
 * <pre>
 *             n3            n5
 *             | north       | up
 *   n0 ------ n1 ---------- n2 ------ n4
 *      west        middle        east
 * </pre>
 */
@BasicPreferences
class TurnCheckerTest {
    private final DataSet ds = new DataSet();
    private final Node n0 = node(0, 0);
    private final Node n1 = node(0, 1);
    private final Node n2 = node(0, 2);
    private final Node n3 = node(1, 1);
    private final Node n4 = node(0, 3);
    private final Node n5 = node(1, 2);
    private final Way west = way(n0, n1);
    private final Way middle = way(n1, n2);
    private final Way north = way(n3, n1);
    private final Way east = way(n2, n4);
    private final Way up = way(n2, n5);
    private final Relation restriction = new Relation();

    private Node node(double y, double x) {
        Node n = new Node(new LatLon(50 + y / 1000, 4 + x / 1000));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private void restrict(String value, OsmPrimitive from, OsmPrimitive to, OsmPrimitive... via) {
        restriction.put("type", "restriction");
        restriction.put("restriction", value);
        restriction.addMember(new RelationMember("from", from));
        for (OsmPrimitive v : via) {
            restriction.addMember(new RelationMember("via", v));
        }
        restriction.addMember(new RelationMember("to", to));
        ds.addPrimitive(restriction);
    }

    private List<TestError> errors(String mode, Way... ways) {
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", mode);
        route.put("public_transport:version", "2");
        route.setMembers(Arrays.stream(ways).map(w -> new RelationMember("", w)).toList());
        ds.addPrimitive(route);
        return TurnChecker.check(new PTAssistantValidatorTest(), route);
    }

    private int count(String mode, Way... ways) {
        return errors(mode, ways).size();
    }

    @Test
    void aForbiddenTurnIsReportedInItsDirectionOnly() {
        restrict("no_left_turn", west, north, n1);
        List<TestError> errors = errors("bus", west, north);
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).getDescription().startsWith("no_left_turn"), errors.get(0).getDescription());
        assertEquals(List.of(west, north), List.copyOf(errors.get(0).getHighlighted()));
        assertEquals(0, count("bus", north, west), "the other way round");
        assertEquals(0, count("bus", west, middle), "straight on");
    }

    @Test
    void onlyForbidsAllOtherTurns() {
        restrict("only_straight_on", west, middle, n1);
        assertEquals(1, count("bus", west, north));
        assertEquals(0, count("bus", west, middle, east));
        assertEquals(0, count("bus", north, west));
        assertEquals(0, count("bus", west), "the route ends there");
        assertEquals(0, count("bus", west, east), "a gap");
    }

    @Test
    void theExceptionsOfTheVehicleCount() {
        restrict("no_left_turn", west, north, n1);
        restriction.put("except", "bicycle; bus");
        assertEquals(0, count("bus", west, north));
        assertEquals(0, count("coach", west, north));
        assertEquals(1, count("share_taxi", west, north));
        restriction.put("except", "psv");
        assertEquals(0, count("share_taxi", west, north));
        restriction.put("except", "bicycle");
        assertEquals(1, count("bus", west, north));
    }

    @Test
    void aRestrictionForTheVehicleGoesBeforeTheGeneralOne() {
        restrict("no_left_turn", west, north, n1);
        restriction.put("restriction:bus", "none");
        assertEquals(0, count("bus", west, north));
        restriction.remove("restriction");
        restriction.put("restriction:bus", "no_left_turn");
        assertEquals(1, count("bus", west, north));
        assertEquals(0, count("tram", west, north));
        restriction.remove("restriction:bus");
        restriction.put("restriction:hgv", "no_left_turn");
        assertEquals(0, count("bus", west, north));
        restriction.put("type", "restriction:hgv");
        restriction.put("restriction", "no_left_turn");
        assertEquals(0, count("bus", west, north));
    }

    @Test
    void restrictionsAtCertainTimesAreLeftOut() {
        restrict("no_left_turn", west, north, n1);
        restriction.put("hour_on", "07:00");
        assertEquals(0, count("bus", west, north));
        restriction.remove("hour_on");
        restriction.remove("restriction");
        restriction.put("restriction:conditional", "no_left_turn @ (Mo-Fr 07:00-09:00)");
        assertEquals(0, count("bus", west, north));
    }

    @Test
    void overAWay() {
        restrict("no_left_turn", west, up, middle);
        assertEquals(1, count("bus", west, middle, up));
        assertEquals(0, count("bus", west, middle, east));
        assertEquals(0, count("bus", north, middle, up), "from another road");
        assertEquals(0, count("bus", west, middle), "the route ends there");
        restriction.put("restriction", "only_left_turn");
        assertEquals(1, count("bus", west, middle, east));
        assertEquals(0, count("bus", west, middle, up));
    }

    /** Both ends of two ways can be the same; the turn is at the one where the route does not come from. */
    @Test
    void theTurnIsWhereTheRouteLeavesTheWay() {
        Way loop = way(n1, n3, n5, n2);
        restrict("no_right_turn", middle, loop, n1);
        assertEquals(1, count("bus", east, middle, loop));
        assertEquals(0, count("bus", west, middle, loop), "turns at the other end");
        assertEquals(1, count("bus", middle, loop, east), "the route starts there, the way after it tells");
        assertEquals(0, count("bus", middle, loop), "not clear");
    }

    @Test
    void turningBackOnTheSameWay() {
        restrict("no_u_turn", west, west, n1);
        Way before = way(node(0, -1), n0);
        assertEquals(1, count("bus", before, west, west, before));
        assertEquals(0, count("bus", middle, west, west, middle), "at the other end");
    }

    /** A piece of road that was left in the route sticks out at the junction; the route does not come from there. */
    @Test
    void aLeftoverPieceOfRoadIsNotDriven() {
        restrict("no_left_turn", west, north, n1);
        assertEquals(0, count("bus", middle, west, north));
    }

    @Test
    void intoARoundabout() {
        Way roundabout = way(n1, n3, n5, n1);
        roundabout.put("junction", "roundabout");
        restrict("no_entry", west, roundabout, n1);
        assertEquals(1, count("bus", west, roundabout));
    }

    /** The signs along a road are not for trams, but a restriction between tracks is. */
    @Test
    void trams() {
        restrict("no_left_turn", west, north, n1);
        assertEquals(0, count("tram", west, north));
        west.setKeys(null);
        west.put("railway", "tram");
        assertEquals(1, count("tram", west, north));
        restriction.put("except", "tram");
        assertEquals(0, count("tram", west, north));
    }

    @Test
    void aTurnMadeTwiceIsReportedOnce() {
        restrict("no_left_turn", west, north, n1);
        Way back = way(n3, n0);
        assertEquals(1, count("bus", west, north, back, west, north));
    }
}
