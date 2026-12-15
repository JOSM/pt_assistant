// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * The helper keeps its own list of the members next to the member table of the relation editor, and changes both
 * side by side. The editor's table can change on its own all the same: it drops members whose object was deleted
 * when it applies, and the mapper can edit it. A choice applied to two lists that differ used to count past the
 * end of the shorter one. Now the helper stops and asks to be run again.
 *
 * <pre>
 *   A ---- B ---- C ---- D
 *     first  second  third
 * </pre>
 */
@BasicPreferences
@Projection
class RoutingHelperOutOfStepTest {
    private final DataSet ds = new DataSet();
    private final Node a = node(50.0, 4.0);
    private final Node b = node(50.0, 4.001);
    private final Node c = node(50.0, 4.002);
    private final Node d = node(50.0, 4.003);

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(String name, Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        w.put("name", name);
        ds.addPrimitive(w);
        return w;
    }

    @Test
    void stopsWhenTheEditorListsOtherMembersThanTheHelper() throws Exception {
        Way first = way("First", a, b);
        Way second = way("Second", b, c);
        Way third = way("Third", c, d);
        Relation route = RoutingHelperHarness.busRoute(ds, first, third, second);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.callNextWay(0);
        assertTrue(h.inStepWithEditor());

        // the editor loses a member behind the helper's back
        h.memberTableModel.remove(h.memberTableModel.getRowCount() - 1);
        assertFalse(h.inStepWithEditor());

        assertDoesNotThrow(() -> h.getNextWayAfterSelection(List.of(second)));

        assertEquals(List.of(first, third, second), StopLegConnector.routeWays(h.members), "nothing was changed");
        assertTrue(h.journal().isFinished(), "the run ended");
        assertTrue(h.journal().text().contains("member list in the relation editor"), h.journal().text());
    }
}
