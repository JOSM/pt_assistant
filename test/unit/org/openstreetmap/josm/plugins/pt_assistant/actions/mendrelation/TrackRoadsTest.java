// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.DataSource;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.spi.preferences.Config;

class TrackRoadsTest {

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

    /** A residential street from lon 4.000 to 4.002 at the given latitude. */
    private Way street(double lat) {
        Way w = new Way(id++, 1);
        w.setNodes(List.of(node(4.000, lat), node(4.002, lat)));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private static GpxGuide trackAt(double lat) {
        return new GpxGuide(new TrackEntry("track", List.of(new LatLon(lat, 3.999), new LatLon(lat, 4.003))));
    }

    private final Node platform = node(4.001, 50.00004, "public_transport", "platform", "bus", "yes",
        "highway", "bus_stop");
    /** 4 m from the platform, the nearest road. */
    private final Way near = street(50.0);
    /** 11 m further, where the track runs. */
    private final Way far = street(50.0001);

    private Relation route() {
        Relation r = new Relation(id++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("public_transport:version", "2");
        r.setMembers(List.of(new RelationMember("platform", platform)));
        ds.addPrimitive(r);
        return r;
    }

    @Test
    void theRoadTheTrackRunsOnWinsOverTheNearestRoad() {
        Relation r = route();
        List<StopWayFinder.Candidate> roads = StopWayFinder.candidates(r, r.getMember(0), 50);
        assertSame(near, roads.get(0).way());
        GpxGuide guide = trackAt(50.0001);
        assertSame(far, TrackRoads.roadAt(guide, platform.getCoor(), roads));
        StopWayFinder.Pick pick = TrackRoads.pick(r, guide, platform.getCoor(), roads);
        assertSame(far, pick.way());
        assertNull(pick.doubt());
    }

    @Test
    void withoutATrackNearTheStopTheNearestRoadStays() {
        Relation r = route();
        List<StopWayFinder.Candidate> roads = StopWayFinder.candidates(r, r.getMember(0), 50);
        // 110 m away from the stop: it says nothing about the road at this stop
        GpxGuide away = trackAt(50.001);
        assertNull(TrackRoads.roadAt(away, platform.getCoor(), roads));
        assertSame(StopWayFinder.pick(r, roads).way(), TrackRoads.pick(r, away, platform.getCoor(), roads).way());
        assertNull(TrackRoads.roadAt(null, platform.getCoor(), roads));
    }

    @Test
    void aSmallAreaIsDownloadedWhereTheRoadOnTheTrackIsNotLoaded() {
        // the track runs on a road that is not there: 40 m north of the nearest road, outside what was downloaded
        ds.removePrimitive(far);
        Relation r = route();
        GpxGuide guide = trackAt(50.0004);
        List<Bounds> boxes = TrackRoads.downloadsNeeded(r, guide);
        assertEquals(1, boxes.size());
        assertTrue(boxes.get(0).contains(platform.getCoor()));
        assertTrue(boxes.get(0).asRect().getWidth() < 0.003, "a small area");

        // downloaded already: the road is not there, nothing to fetch
        ds.addDataSource(new DataSource(new Bounds(49.999, 3.999, 50.002, 4.003), "test"));
        assertTrue(TrackRoads.downloadsNeeded(r, guide).isEmpty());
    }

    @Test
    void nothingIsDownloadedWhenTheRoadOnTheTrackIsLoaded() {
        Relation r = route();
        assertTrue(TrackRoads.downloadsNeeded(r, trackAt(50.0001)).isEmpty());
        assertTrue(TrackRoads.downloadsNeeded(r, null).isEmpty());
    }
}
