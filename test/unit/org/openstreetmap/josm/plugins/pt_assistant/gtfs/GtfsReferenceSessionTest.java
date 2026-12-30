// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.io.session.SessionLayerExporter;
import org.openstreetmap.josm.io.session.SessionReader;
import org.openstreetmap.josm.io.session.SessionWriter;
import org.openstreetmap.josm.io.session.SessionWriter.SessionWriterFlags;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceSnapshot.Entry;
import org.openstreetmap.josm.testutils.annotations.Main;
import org.openstreetmap.josm.testutils.annotations.Projection;
import org.openstreetmap.josm.tools.MultiMap;

@Main
@Projection
class GtfsReferenceSessionTest {
    @TempDir
    Path tempDir;

    @BeforeAll
    static void initJosm() {
        GtfsReferenceSession.register();
    }

    @Test
    void restoresSnapshotAndCanRegenerateGpxWithoutTheFeedOrARestoredTrackLayer() throws Exception {
        GtfsReferenceLayer layer = makeLayer();
        layer.setVisible(false);
        var restored = assertInstanceOf(GtfsReferenceLayer.class, roundTrip(List.of(layer)).get(0));
        GtfsReferenceSnapshot snapshot = restored.snapshot();
        Entry entry = snapshot.entries().get(0);

        assertFalse(restored.isVisible());
        assertEquals("line-1", snapshot.line().getLineId());
        assertEquals("feed-revision", snapshot.feedId());
        assertEquals("missing-source.zip", snapshot.feedSource());
        assertEquals(GtfsOperatorProfile.GENERIC.getStopRefKeys(), snapshot.profile().getStopRefKeys());
        assertEquals(List.of("a", "b", "a"), entry.variant().getStopIds());
        assertEquals(List.of("trip-1", "trip-2"), entry.tripIds());
        assertEquals(entry.tripIds(), entry.variant().getTripIds());
        assertEquals("Mo-Fr", entry.serviceSummary());
        assertEquals(6_000_000_000L, entry.relationId());
        assertEquals("Station", snapshot.stops().get("a").getStopName());
        assertEquals("  Station  ", snapshot.stops().get("a").getRawStopName());
        assertTrue(Double.isNaN(snapshot.stops().get("b").getLat()));
        assertEquals(3.721, entry.shape().get(1).getLon());
        assertEquals(2, snapshot.stops().size());

        GuiHelper.runInEDTAndWaitWithException(() -> {
            assertNull(restored.findGpxLayer(entry));
            GpxLayer regenerated = restored.openGpxLayer(entry);
            assertNotNull(regenerated);
            try {
                assertSame(regenerated, restored.findGpxLayer(entry));
                assertSame(regenerated, restored.openGpxLayer(entry));
                assertEquals(1, regenerated.data.getTrackCount());
                assertNull(restored.openGpxLayer(snapshot.entries().get(1)));
            } finally {
                MainApplication.getLayerManager().removeLayer(regenerated);
            }
        });
    }

    @Test
    void restoresLinkToRenamedTrackLayer() throws Exception {
        GtfsReferenceLayer layer = makeLayer();
        Entry entry = layer.snapshot().entries().get(0);
        GpxLayer gpx = GtfsReferenceLayer.buildGpxLayer(layer.snapshot().feedId(), layer.snapshot().profile(), entry.route(),
            entry.variant(), entry.shape(), layer.snapshot().stops(), entry.serviceSummary());
        gpx.rename("Renamed track layer");

        List<Layer> restored = roundTrip(List.of(gpx, layer));
        GpxLayer restoredGpx = restored.stream().filter(GpxLayer.class::isInstance)
            .map(GpxLayer.class::cast).findFirst().orElseThrow();
        GtfsReferenceLayer restoredReference = restored.stream().filter(GtfsReferenceLayer.class::isInstance)
            .map(GtfsReferenceLayer.class::cast).findFirst().orElseThrow();
        assertEquals("Renamed track layer", restoredGpx.getName());
        assertEquals(List.of(layer.snapshot().profile().getId()), restoredGpx.data.getTracks().stream()
            .map(GtfsGpxBuilder::feedOf).toList(), "the feed of the track is saved with it");
        GuiHelper.runInEDTAndWaitWithException(() -> {
            MainApplication.getLayerManager().addLayer(restoredGpx, false);
            try {
                assertSame(restoredGpx, restoredReference.findGpxLayer(restoredReference.snapshot().entries().get(0)));
            } finally {
                MainApplication.getLayerManager().removeLayer(restoredGpx);
            }
        });
    }

    @Test
    void linksOnlyTheLegacyTrackWithMatchingNameAndGeometry() {
        GtfsReferenceLayer layer = makeLayer();
        Entry entry = layer.snapshot().entries().get(0);
        Map<String, GtfsStop> stops = layer.snapshot().stops();
        GpxLayer legacy = GtfsGpxBuilder.buildGpxLayer(entry.route(), entry.variant(), entry.shape(), stops, "");
        GpxLayer wrongGeometry = GtfsGpxBuilder.buildGpxLayer(entry.route(), entry.variant(),
            List.of(entry.shape().get(0), new GtfsShapePoint(50.0, 3.721, 2)), stops, "");
        var manager = MainApplication.getLayerManager();

        assertEquals(legacy.getName(), wrongGeometry.getName());
        GuiHelper.runInEDTAndWaitWithException(() -> {
            manager.addLayer(wrongGeometry, false);
            try {
                assertNull(layer.findGpxLayer(entry));
                manager.addLayer(legacy, false);
                try {
                    assertSame(legacy, layer.findGpxLayer(entry));
                } finally {
                    manager.removeLayer(legacy);
                }
            } finally {
                manager.removeLayer(wrongGeometry);
            }
        });
    }

    @Test
    void showsTheRawNameAndEachDistinctPositionIndependently() {
        GtfsReferenceLayer layer = makeLayer();
        GtfsStop station = layer.snapshot().stops().get("a");

        assertEquals("", layer.stopLabel(station));
        layer.setShowStopNames(true);
        assertEquals("  Station  ", layer.stopLabel(station));
        layer.setShowStopOrder(true);
        assertEquals("1, 3 ·   Station  ", layer.stopLabel(station));
        layer.setShowStopNames(false);
        assertEquals("1, 3", layer.stopLabel(station));
    }

    @Test
    void restoresIndependentStopLabelOptions() throws Exception {
        GtfsReferenceLayer names = makeLayer();
        names.setShowStopNames(true);
        GtfsReferenceLayer order = makeLayer();
        order.setShowStopOrder(true);

        List<Layer> restored = roundTrip(List.of(names, order));
        assertTrue(restored.stream().map(GtfsReferenceLayer.class::cast)
            .anyMatch(layer -> layer.isShowingStopNames() && !layer.isShowingStopOrder()));
        assertTrue(restored.stream().map(GtfsReferenceLayer.class::cast)
            .anyMatch(layer -> !layer.isShowingStopNames() && layer.isShowingStopOrder()));
    }

    private List<Layer> roundTrip(List<Layer> layers) throws Exception {
        Map<Layer, SessionLayerExporter> exporters = new LinkedHashMap<>();
        OsmDataLayer osm = new OsmDataLayer(new DataSet(), "OSM", null);
        GuiHelper.runInEDTAndWaitWithException(() -> {
            MainApplication.getLayerManager().addLayer(osm);
            for (Layer layer : layers) {
                SessionLayerExporter exporter = SessionWriter.getSessionLayerExporter(layer);
                exporter.getExportPanel();
                exporters.put(layer, exporter);
            }
        });
        Path session = tempDir.resolve("references.joz");
        SessionWriter writer = new SessionWriter(layers, -1, exporters, new MultiMap<>(), SessionWriterFlags.IS_ZIP);
        try {
            writer.write(session.toFile());
        } finally {
            MainApplication.getLayerManager().removeLayer(osm);
        }

        SessionReader reader = new SessionReader();
        reader.loadSession(session.toFile(), true, null);
        return reader.getLayers();
    }

    private static GtfsReferenceLayer makeLayer() {
        GtfsRoute route = new GtfsRoute("route-1", "27", "Central station", 3, "");
        GtfsLine line = new GtfsLine("line-1", "Network", "27", "Central station", "bus", List.of(route));
        Map<String, GtfsStop> stops = Map.of(
            "a", new GtfsStop("a", "", "  Station  ", 51.05, 3.720),
            "b", new GtfsStop("b", "B", "Market", Double.NaN, Double.NaN),
            "unrelated", new GtfsStop("unrelated", "", "Unused stop", 51.06, 3.73));
        Entry shaped = new Entry(route, new GtfsVariant("route-1", List.of("a", "b", "a"), 2, "shape-1", ""),
            List.of("trip-1", "trip-2"), List.of(new GtfsShapePoint(51.05, 3.720, 1),
                new GtfsShapePoint(51.051, 3.721, 2)), "Mo-Fr", 6_000_000_000L);
        Entry shapeless = new Entry(route, new GtfsVariant("route-1", List.of("a", "b"), 1, "", ""),
            List.of("trip-3"), List.of(), "", 0);
        return new GtfsReferenceLayer(new GtfsReferenceSnapshot("feed-revision", "missing-source.zip",
            GtfsOperatorProfile.GENERIC, line, stops, List.of(shaped, shapeless)));
    }
}
