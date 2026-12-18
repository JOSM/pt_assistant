// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheUpdater;
import org.openstreetmap.josm.spi.preferences.Config;

class TrackGapsTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private static GpxGuide track() {
        // runs east along lat 50, then turns north at lon 4.002
        return new GpxGuide(new TrackEntry("t", List.of(new LatLon(50, 4.000), new LatLon(50, 4.002),
            new LatLon(50.002, 4.002))));
    }

    private static DataSet roadEast() {
        DataSet ds = new DataSet();
        Node a = new Node(new LatLon(50, 3.999));
        Node b = new Node(new LatLon(50, 4.0025));
        ds.addPrimitive(a);
        ds.addPrimitive(b);
        Way w = new Way();
        w.addNode(a);
        w.addNode(b);
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return ds;
    }

    @Test
    void theTurnWithoutARoadIsAskedForOnce() {
        HashSet<String> tried = new HashSet<>();
        List<?> first = TrackRoads.gapsAlongTrack(track(), roadEast(), tried);
        assertFalse(first.isEmpty(), "the road north of the turn is missing");
        assertTrue(TrackRoads.gapsAlongTrack(track(), roadEast(), tried).isEmpty(), "asked for already");
    }

    @Test
    void nothingIsAskedForWhenRoadsFollowTheTrack() {
        DataSet full = new DataSet();
        Node p = new Node(new LatLon(50, 3.999));
        Node q = new Node(new LatLon(50, 4.002));
        Node r = new Node(new LatLon(50.0025, 4.002));
        full.addPrimitive(p);
        full.addPrimitive(q);
        full.addPrimitive(r);
        Way w = new Way();
        w.addNode(p);
        w.addNode(q);
        w.addNode(r);
        w.put("highway", "residential");
        full.addPrimitive(w);
        assertTrue(TrackRoads.gapsAlongTrack(track(), full, new HashSet<>()).isEmpty());
    }

    @Test
    void anOverpassAnswerDoesNotClaimItsAreaAsDownloaded() throws Exception {
        String xml = "<?xml version='1.0' encoding='UTF-8'?><osm version='0.6'>"
            + "<bounds minlat='50.0' minlon='4.0' maxlat='51.0' maxlon='5.0'/>"
            + "<node id='1' version='1' lat='50.5' lon='4.5'/></osm>";
        DataSet ds = OsmCacheUpdater.parseAnswer(xml.getBytes(StandardCharsets.UTF_8));
        assertEquals(1, ds.getNodes().size());
        assertTrue(ds.getDataSources().isEmpty());
    }
}
