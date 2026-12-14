// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.io.OsmApiException;
import org.openstreetmap.josm.spi.preferences.Config;

class OsmApiFallbackTest {

    private OsmApiFallback.BoxReader saved;
    private final List<Bounds> requests = new ArrayList<>();

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        Config.setUrlsProvider(org.openstreetmap.josm.data.preferences.JosmUrls.getInstance());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @BeforeEach
    void save() {
        saved = OsmApiFallback.boxReader;
    }

    @AfterEach
    void restore() {
        OsmApiFallback.boxReader = saved;
    }

    /** A fake API: one stop node in the middle of every requested area; refuses areas larger than {@code max}. */
    private void fakeApi(double max) {
        AtomicInteger ids = new AtomicInteger(1);
        OsmApiFallback.boxReader = b -> {
            requests.add(b);
            if (b.getHeight() > max || b.getWidth() > max) {
                throw new OsmApiException(400, "You requested too many nodes (limit is 50000)", null);
            }
            DataSet ds = new DataSet();
            Node n = new Node(ids.getAndIncrement(), 1);
            n.setCoor(b.getCenter());
            n.put("highway", "bus_stop");
            ds.addPrimitive(n);
            return ds;
        };
    }

    @Test
    void stopsCloseTogetherShareOneArea() {
        // a street with a stop every 250 m: the margins overlap, so it is one download, not one per stop
        List<double[]> street = new java.util.ArrayList<>();
        for (int k = 0; k < 6; k++) {
            street.add(new double[] {51.0, 4.0 + k * 0.0035});
        }
        street.add(new double[] {51.2, 4.5}); // a stop far away
        List<OsmCacheDb.BBox> areas = OsmApiFallback.boxesAround(street);
        assertEquals(2, areas.size());
        OsmCacheDb.BBox one = areas.get(0);
        assertTrue(one.minLon() < 4.0 && one.maxLon() > 4.0175, one.toString());
    }

    @Test
    void areasStayWithinTheSizeLimit() {
        // stops every 250 m along 11 km: several areas, none wider than the limit, every stop covered
        List<double[]> line = new java.util.ArrayList<>();
        for (int k = 0; k < 45; k++) {
            line.add(new double[] {51.0, 4.0 + k * 0.0035});
        }
        List<OsmCacheDb.BBox> areas = OsmApiFallback.boxesAround(line);
        assertTrue(areas.size() >= 4 && areas.size() <= 8, String.valueOf(areas.size()));
        double limit = OsmApiFallback.MAX_SPAN_DEG / Math.cos(Math.toRadians(51.0));
        for (OsmCacheDb.BBox area : areas) {
            assertTrue(area.maxLon() - area.minLon() <= limit + 1e-9, area.toString());
        }
        for (double[] stop : line) {
            assertTrue(areas.stream().anyMatch(a -> a.minLat() < stop[0] && a.maxLat() > stop[0]
                && a.minLon() < stop[1] && a.maxLon() > stop[1]), stop[1] + " is not covered");
        }
    }

    @Test
    void theAreaReaches150mAroundTheStops() {
        List<OsmCacheDb.BBox> boxes = OsmApiFallback.boxesAround(List.of(
            new double[] {51.0001, 4.0001}, new double[] {51.0005, 4.0007}, // close together
            new double[] {51.0501, 4.0501}));                                 // far away
        assertEquals(2, boxes.size());
        OsmCacheDb.BBox first = boxes.get(0);
        // 150 m around the stops
        assertEquals(51.0001 - 150 / 111_320.0, first.minLat(), 1e-9);
        double east = new LatLon(51.0005, 4.0007).greatCircleDistance(new LatLon(51.0005, first.maxLon()));
        assertTrue(east > 149 && east < 151, String.valueOf(east));
    }

    @Test
    void tooBigAreasAreSplit() throws Exception {
        fakeApi(0.003);
        OsmApiFallback.AreaDownload d = OsmApiFallback.downloadAround(List.of(new double[] {51.0005, 4.0005}),
            Set.of(), Set.of(), s -> { });
        assertTrue(d.complete());
        assertEquals(1, d.boxes());
        // the 0.0044° box was refused once, then fetched as four quarters
        assertEquals(5, requests.size());
        assertEquals(4, d.dataSet().getNodes().size());
    }

    @Test
    void failuresAreCountedNotHidden() {
        OsmApiFallback.boxReader = b -> {
            throw new OsmApiException(500, "Internal Server Error", null);
        };
        OsmApiFallback.AreaDownload d = OsmApiFallback.downloadAround(List.of(new double[] {51.0, 4.0},
            new double[] {52.0, 5.0}), Set.of(), Set.of(), s -> { });
        assertFalse(d.complete());
        assertEquals(2, d.boxes());
        assertEquals(2, d.failedBoxes());
        assertTrue(d.lastError().contains("500") || d.lastError().contains("Internal"), d.lastError());
    }

    @Test
    void downloadedStopsAreRecognised() throws Exception {
        fakeApi(1);
        OsmApiFallback.AreaDownload d = OsmApiFallback.downloadAround(List.of(new double[] {51.0, 4.0}), Set.of(),
            Set.of(), s -> { });
        Node n = d.dataSet().getNodes().iterator().next();
        assertTrue(OsmCacheDb.isServerState(n));
        assertTrue(OsmCacheDb.isStop(n));
        assertTrue(new LatLon(51.0, 4.0).greatCircleDistance(n.getCoor()) < 10);
    }

    /** Each area is handed over as soon as it is downloaded, before the next one is asked for. */
    @Test
    void eachAreaArrivesAsSoonAsItIsDownloaded() {
        fakeApi(1);
        List<Integer> requestsWhenArrived = new ArrayList<>();
        List<DataSet> arrived = new ArrayList<>();
        OsmApiFallback.AreaDownload d = OsmApiFallback.downloadAround(List.of(new double[] {51.0, 4.0},
            new double[] {52.0, 5.0}), Set.of(), Set.of(), s -> { }, ds -> {
                requestsWhenArrived.add(requests.size());
                arrived.add(ds);
            });
        assertEquals(List.of(1, 2), requestsWhenArrived, "the first area is shown before the second is asked for");
        assertEquals(2, d.dataSet().getNodes().size(), "all of it is also in the result");
        assertTrue(arrived.stream().allMatch(ds -> ds.getNodes().size() == 1));
    }

    /** An area that fails sends nothing; the others still arrive. */
    @Test
    void aFailedAreaSendsNothing() {
        AtomicInteger calls = new AtomicInteger();
        fakeApi(1);
        OsmApiFallback.BoxReader ok = OsmApiFallback.boxReader;
        OsmApiFallback.boxReader = b -> {
            if (calls.incrementAndGet() == 1) {
                throw new OsmApiException(500, "Internal Server Error", null);
            }
            return ok.read(b);
        };
        List<DataSet> arrived = new ArrayList<>();
        OsmApiFallback.downloadAround(List.of(new double[] {51.0, 4.0}, new double[] {52.0, 5.0}), Set.of(),
            Set.of(), s -> { }, arrived::add);
        assertEquals(1, arrived.size());
    }
}
