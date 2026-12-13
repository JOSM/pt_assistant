// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;

/** Downloads are kept until "Do all" streams them into a layer; from then on each goes there as it arrives. */
class DownloadStreamTest {

    @AfterEach
    void reset() {
        OsmCacheUpdater.streamDownloadsTo(null);
        OsmCacheUpdater.takeDownloaded();
    }

    private static DataSet one(long id) {
        DataSet ds = new DataSet();
        Node n = new Node(id, 1);
        n.setCoor(new LatLon(51, 4));
        ds.addPrimitive(n);
        return ds;
    }

    @Test
    void keptUntilStreamedThenPassedOnAsTheyArrive() {
        OsmCacheUpdater.keepDownloaded(one(1));
        List<DataSet> received = new ArrayList<>();

        OsmCacheUpdater.streamDownloadsTo(received::add);
        assertEquals(1, received.size(), "what was kept before goes first");
        OsmCacheUpdater.keepDownloaded(one(2));
        assertEquals(2, received.size(), "then each download as it comes");
        assertTrue(OsmCacheUpdater.takeDownloaded().allPrimitives().isEmpty(), "nothing is kept twice");

        OsmCacheUpdater.streamDownloadsTo(null);
        OsmCacheUpdater.keepDownloaded(one(3));
        assertEquals(2, received.size());
        assertEquals(1, OsmCacheUpdater.takeDownloaded().allPrimitives().size(), "kept again once streaming stops");
    }
}
