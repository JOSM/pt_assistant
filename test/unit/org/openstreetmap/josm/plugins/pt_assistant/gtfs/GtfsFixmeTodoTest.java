// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;

/** Which stops are offered for the TODO list after applying GTFS data. */
class GtfsFixmeTodoTest {

    private static Node stop(DataSet ds, long id, String fixme) {
        Node n = id == 0 ? new Node(new LatLon(51, 4)) : new Node(id, 1);
        if (id != 0) {
            n.setCoor(new LatLon(51, 4));
        }
        n.put("public_transport", "platform");
        if (fixme != null) {
            n.put("fixme", fixme);
        }
        ds.addPrimitive(n);
        return n;
    }

    @Test
    void onlyNewStopsWithTheGtfsPositionFixme() {
        DataSet ds = new DataSet();
        Node added = stop(ds, 0, GtfsFixmeTodo.FIXME_POSITION);
        Node existing = stop(ds, 5, GtfsFixmeTodo.FIXME_POSITION);
        Node otherFixme = stop(ds, 0, "check the name");
        Node plain = stop(ds, 0, null);
        Node deleted = stop(ds, 0, GtfsFixmeTodo.FIXME_POSITION);
        deleted.setDeleted(true);
        Relation route = new Relation();
        ds.addPrimitive(route);

        List<OsmPrimitive> in = List.of(route, added, existing, otherFixme, plain, deleted, added);
        assertEquals(List.of(added), GtfsFixmeTodo.stopsToCheck(in), "once, even when listed twice");
    }
}
