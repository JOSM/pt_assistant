// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * Where the map goes when the helper shows its proposals.
 *
 * <pre>
 *   white: W0 --- S                                                   grey: D --- G1
 *                 S ===== shared, 400 m ===== F ---- up ----- D
 *                                             F ---- down --- D
 * </pre>
 */
@BasicPreferences
@Projection
class RoutingHelperProposalZoomTest {
    private final DataSet ds = new DataSet();

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        ds.addPrimitive(w);
        return w;
    }

    private static boolean inside(Bounds b, Node n) {
        return b.contains(n.getCoor());
    }

    @Test
    void theWhiteAndTheGreyWayFitWhenTheProposalsPartAtOnce() {
        Node w0 = node(51.0, 3.99);
        Node s = node(51.0, 4.0);
        Node d = node(51.0, 4.004);
        Node g1 = node(51.0, 4.006);
        Way white = way(w0, s);
        Way grey = way(d, g1);
        Way up = way(s, node(51.001, 4.002), d);
        Way down = way(s, node(50.999, 4.002), d);

        Bounds b = PublicTransportMendRelationAction.proposalView(white, grey, s, List.of(List.of(up), List.of(down)));
        for (Node n : List.of(w0, s, d, g1)) {
            assertTrue(inside(b, n), "every node of the white and the grey way: " + n);
        }
    }

    @Test
    void afterALongSharedStretchFromWhereTheyPartToTheGreyWay() {
        Node w0 = node(51.0, 3.99);
        Node s = node(51.0, 4.0);
        Node f = node(51.0, 4.006); // about 420 m further
        Node d = node(51.0, 4.008);
        Node g1 = node(51.0, 4.03);
        Way white = way(w0, s);
        Way grey = way(d, g1);
        Way shared = way(s, node(51.0, 4.003), f);
        Node top = node(51.0008, 4.007);
        Node bottom = node(50.9992, 4.007);
        Way up = way(f, top, d);
        Way down = way(f, bottom, d);

        Bounds b = PublicTransportMendRelationAction.proposalView(white, grey, s,
            List.of(List.of(shared, up), List.of(shared, down)));
        for (Node n : List.of(f, top, bottom, d)) {
            assertTrue(inside(b, n), "from the bifurcation to the grey way: " + n);
        }
        assertFalse(inside(b, s), "not the long shared stretch before it");
        assertFalse(inside(b, g1), "not the far end of the grey way");
    }

    @Test
    void whatTheProposalsShareAtTheirEndIsLeftOutToo() {
        Node w0 = node(51.0, 3.99);
        Node s = node(51.0, 4.0);
        Node top = node(51.0008, 4.001);
        Node bottom = node(50.9992, 4.001);
        Node j = node(51.0, 4.002);
        Node far = node(51.0, 4.02); // 1.2 km of road they share again
        Way white = way(w0, s);
        Way grey = way(far, node(51.0, 4.03));
        Way up = way(s, top, j);
        Way down = way(s, bottom, j);
        Way sharedEnd = way(j, node(51.0, 4.01), far);

        Bounds b = PublicTransportMendRelationAction.proposalView(white, grey, s,
            List.of(List.of(up, sharedEnd), List.of(down, sharedEnd)));
        for (Node n : List.of(s, top, bottom, j)) {
            assertTrue(inside(b, n), "where they differ: " + n);
        }
        assertFalse(inside(b, far), "not the stretch they share after coming together");
    }

    @Test
    void aShortSharedStretchIsLeftOutAsWell() {
        Node w0 = node(51.0, 3.999);
        Node s = node(51.0, 4.0);
        Node f = node(51.0, 4.0005); // about 35 m
        Node d = node(51.0, 4.002);
        Way white = way(w0, s);
        Way grey = way(d, node(51.0, 4.003));
        Way shared = way(s, f);
        Way up = way(f, node(51.0005, 4.001), d);
        Way down = way(f, node(50.9995, 4.001), d);

        Bounds b = PublicTransportMendRelationAction.proposalView(white, grey, s,
            List.of(List.of(shared, up), List.of(shared, down)));
        assertTrue(inside(b, f) && inside(b, d), "from where they part to where they meet");
        assertFalse(inside(b, w0), "not the white way: the proposals do not differ there");
    }

    @Test
    void aPathRunsFromWhereItEntersEachWayToWhereItLeaves() {
        Node a = node(51.0, 4.0);
        Node b = node(51.0, 4.001);
        Node c = node(51.0, 4.002);
        Node e = node(51.001, 4.002);
        Way ab = way(c, b, a); // drawn the other way round
        Way ce = way(c, e);
        assertEquals(List.of(a, b, c, e), PublicTransportMendRelationAction.pathNodes(a, List.of(ab, ce), null));
        assertEquals(2, PublicTransportMendRelationAction.sharedPrefix(List.of(List.of(a, b, c, e),
            List.of(a, b, c, node(50.999, 4.002)))));
    }

    @Test
    void aPathGoesAroundARoundaboutTheWayItIsDrawn() {
        Node a = node(51.0, 4.0);
        Node b = node(51.001, 4.001);
        Node c = node(51.0, 4.002);
        Node d = node(50.999, 4.001);
        Way ring = way(a, b, c, d, a);
        Node out = node(51.002, 4.001);
        Way exit = way(b, out);
        assertEquals(List.of(c, d, a, b, out), PublicTransportMendRelationAction.pathNodes(c, List.of(ring, exit), null));
        assertEquals(List.of(c, d, a, b), PublicTransportMendRelationAction.pathNodes(c, List.of(ring), exit));
        assertEquals(List.of(c, d, a, b, c), PublicTransportMendRelationAction.pathNodes(c, List.of(ring), null),
            "all around it");
    }
}
