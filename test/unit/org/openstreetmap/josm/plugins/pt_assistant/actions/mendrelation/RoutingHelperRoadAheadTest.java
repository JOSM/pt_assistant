// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;

/**
 * A motorway of which only the ways are loaded, not the exits, as when the members of the bus routes on it were
 * downloaded: it looks like a road without a fork. The route is to take the first exit back.
 *
 * <pre>
 *   white      m0      m1      m2          m19
 *  0 ---- 1 ------ 2 ------ 3 ------ ... ------ 21
 *                  |
 *                  | exit (not loaded)
 *   grey           |
 *  30 ------------ 31
 * </pre>
 */
class RoutingHelperRoadAheadTest {
    private DataSet ds;
    private Node[] at;
    private Way white;
    private Way grey;
    private Node greyEnd;
    private RoutingHelperHarness h;

    @BeforeEach
    void motorway() throws Exception {
        RoutingHelperHarness.load(java.nio.file.Path.of("test/data/routing-helper-tremelo-vinneweg.osm")); // projection
        ds = new DataSet();
        at = new Node[22];
        for (int i = 0; i < at.length; i++) {
            at[i] = node(100 + i, 50.0, 4.0 + i * 0.01);
        }
        white = way(200, "motorway", at[0], at[1]);
        for (int i = 1; i + 1 < at.length; i++) {
            way(200 + i, "motorway", at[i], at[i + 1]);
        }
        greyEnd = node(131, 49.99, 4.02);
        grey = way(300, "secondary", greyEnd, node(130, 49.99, 4.0));
        Relation route = RoutingHelperHarness.busRoute(ds, white, grey);
        h = RoutingHelperHarness.on(route);
    }

    private Node node(long id, double lat, double lon) {
        Node n = new Node(id, 1);
        n.setCoor(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(long id, String highway, Node... nodes) {
        Way w = new Way(id, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", highway);
        if (highway.startsWith("motorway")) {
            w.put("oneway", "yes");
        }
        ds.addPrimitive(w);
        return w;
    }

    private List<List<Long>> proposed() {
        return h.multiWayProposals.stream().map(ways -> ways.stream().map(Way::getUniqueId).toList()).toList();
    }

    @Test
    void theExitsAheadAreFetchedAtOnceAndOffered() {
        h.onFly = true;
        h.parentSimulator = nodes -> {
            if (nodes.contains(at[2]) && ds.getPrimitiveById(400, org.openstreetmap.josm.data.osm.OsmPrimitiveType.WAY) == null) {
                way(400, "motorway_link", at[2], greyEnd);
            }
        };
        h.callNextWay(0);

        assertEquals(1, h.parentDownloads.size(), "one request for all the junctions: " + h.parentDownloads);
        assertTrue(h.parentDownloads.get(0).containsAll(List.of(at[2], at[3], at[4])));
        assertFalse(h.parentDownloads.get(0).contains(at[20]), "not the whole motorway");
        assertTrue(proposed().contains(List.of(201L, 400L)), "the exit: " + proposed());
    }

    @Test
    void aRoadThatOnlyLeadsAwayIsNotFollowedToItsEnd() {
        h.onFly = false;
        h.callNextWay(0);

        assertEquals(1, proposed().size());
        int followed = proposed().get(0).size();
        assertTrue(followed > 1 && followed < 8, "stops some 2 km further away: " + followed);
        assertEquals(List.of(), h.parentDownloads);
    }

    @Test
    void onlyJunctionsWithOneWayOnAreLookedUpAndNoneTwice() {
        Way first = (Way) ds.getPrimitiveById(201, org.openstreetmap.josm.data.osm.OsmPrimitiveType.WAY);
        way(401, "secondary", at[4], node(140, 50.01, 4.04));

        assertEquals(List.of(at[2], at[3]), PublicTransportMendRelationAction.junctionsAhead(
            h.relation, first, at[2], grey, Set.of()), "at the fourth the choice is known");
        assertEquals(List.of(at[3]), PublicTransportMendRelationAction.junctionsAhead(
            h.relation, first, at[2], grey, Set.of(at[2])));
    }
}
