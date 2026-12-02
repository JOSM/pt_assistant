// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;

class BoundsUtilsTest {
    @Test
    void combinesWayBoundsWithoutChangingTheOriginal() {
        Way first = new Way();
        first.setNodes(List.of(new Node(new LatLon(50, 4)), new Node(new LatLon(51, 5))));
        Way second = new Way();
        second.setNodes(List.of(new Node(new LatLon(51, 5)), new Node(new LatLon(52, 6))));

        DataSet data = new DataSet();
        first.getNodes().forEach(data::addPrimitive);
        second.getNodes().forEach(data::addPrimitive);
        data.addPrimitive(first);
        data.addPrimitive(second);

        Bounds bounds = BoundsUtils.createBoundsWithPadding(List.of(first, second), 0.5).orElseThrow();

        assertEquals(new LatLon(49, 3), bounds.getMin());
        assertEquals(new LatLon(53, 7), bounds.getMax());
        assertEquals(51, first.getBBox().getTopLeftLat());
        assertEquals(5, first.getBBox().getBottomRightLon());
    }
}
