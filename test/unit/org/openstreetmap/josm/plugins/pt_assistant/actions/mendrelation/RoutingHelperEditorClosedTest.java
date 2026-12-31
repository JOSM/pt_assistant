// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Graphics2D;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyListener;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.AbstractMapViewPaintable;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.testutils.annotations.Main;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** When the relation editor is closed, nothing of its routing helper stays on the map. */
@Main
@Projection
class RoutingHelperEditorClosedTest {
    private final DataSet ds = new DataSet();
    private OsmDataLayer layer;

    @BeforeEach
    void setUp() {
        layer = new OsmDataLayer(ds, OsmDataLayer.createNewName(), null);
        MainApplication.getLayerManager().addLayer(layer);
    }

    @AfterEach
    void tearDown() {
        RoutingHelperChoicePanel.hideFromMap();
        if (MainApplication.getLayerManager().containsLayer(layer)) {
            MainApplication.getLayerManager().removeLayer(layer);
        }
    }

    private RoutingHelperHarness helper() throws Exception {
        Node a = new Node(new LatLon(50, 4));
        Node b = new Node(new LatLon(50, 4.001));
        ds.addPrimitive(a);
        ds.addPrimitive(b);
        Way way = new Way();
        way.setNodes(List.of(a, b));
        ds.addPrimitive(way);
        Relation route = RoutingHelperHarness.busRoute(ds, way);
        return RoutingHelperHarness.on(route);
    }

    private static AbstractMapViewPaintable drawnBy(RoutingHelperHarness h) {
        h.temporaryLayer = new MendRelationOverlay.Drawing() {
            @Override
            public void paint(Graphics2D g, MapView mv, Bounds bbox) {
                // nothing to draw in this test
            }
        };
        MainApplication.getMap().mapView.addTemporaryLayer(h.temporaryLayer);
        return h.temporaryLayer;
    }

    private static RoutingHelperChoicePanel panel() {
        return MainApplication.getMap().getTopPanel(RoutingHelperChoicePanel.class);
    }

    private static List<?> drawn() {
        return MainApplication.getMap().mapView.getTemporaryLayers().stream()
            .filter(MendRelationOverlay.Drawing.class::isInstance).toList();
    }

    private static void close(RoutingHelperHarness h) {
        h.new WindowEventHandler().windowClosed(null);
    }

    @Test
    void theDrawingAndThePanelGo() throws Exception {
        RoutingHelperHarness h = helper();
        h.journal().changed(HelperJournal.Kind.ADDED, 1, "Added a way", () -> "for this test");
        drawnBy(h);
        RoutingHelperChoicePanel.showLogOnly(h.journal());
        assertNotNull(panel());

        close(h);
        assertEquals(List.of(), drawn());
        assertNull(panel());
        assertTrue(h.abort);

        // work that was still under way does not bring the panel back
        h.removeTemporarylayers();
        h.stop();
        assertNull(panel());
    }

    @Test
    void theHelperOfAnotherRouteStays() throws Exception {
        RoutingHelperHarness closed = helper();
        RoutingHelperHarness working = helper();
        AbstractMapViewPaintable drawing = drawnBy(working);
        RoutingHelperChoicePanel.showLogOnly(working.journal());
        RoutingHelperChoicePanel shown = panel();

        close(closed);
        closed.removeTemporarylayers();
        assertEquals(List.of(drawing), drawn());
        assertSame(shown, panel());
    }

    @Test
    void aPanelAboutTheRouteFromElsewhereGoesToo() throws Exception {
        RoutingHelperHarness h = helper();
        RoutingHelperChoicePanel.showLogOnly(new HelperJournal().withRoute(h.relation));
        close(h);
        assertNull(panel());
    }

    @Test
    void onlyTheLastQuestionListensToTheKeys() throws Exception {
        RoutingHelperHarness h = helper();
        KeyListener earlier = new KeyAdapter() { };
        KeyListener last = new KeyAdapter() { };
        h.listenForChoice(earlier);
        h.listenForChoice(last);
        List<KeyListener> listening = List.of(MainApplication.getMap().mapView.getKeyListeners());
        assertFalse(listening.contains(earlier));
        assertTrue(listening.contains(last));
    }

    @Test
    void aStoppedHelperDoesNotListenToTheKeys() throws Exception {
        RoutingHelperHarness h = helper();
        KeyListener keys = new KeyAdapter() { };
        h.listenForChoice(keys);
        h.stop();
        assertFalse(List.of(MainApplication.getMap().mapView.getKeyListeners()).contains(keys));
    }

    @Test
    void withoutDownloadsTheRemovalIsAskedOnce() throws Exception {
        RoutingHelperHarness h = helper();
        h.asksBeforeRemoval = true;
        h.downloadAreaBeforeRemovalOption(List.of(h.members.get(0).getWay()), List.of(0));
        assertEquals(1, h.removalsShown);
        assertEquals(List.of(), h.journal().entries(), "no download was noted");
    }

    @Test
    void whatOthersDrawStays() throws Exception {
        RoutingHelperHarness h = helper();
        AbstractMapViewPaintable grid = new AbstractMapViewPaintable() {
            @Override
            public void paint(Graphics2D g, MapView mv, Bounds bbox) {
                // stands for the map grid of JOSM
            }
        };
        MapView view = MainApplication.getMap().mapView;
        view.addTemporaryLayer(grid);
        drawnBy(h);
        h.removeTemporarylayers();
        assertEquals(List.of(), drawn());
        assertTrue(view.getTemporaryLayers().contains(grid));
        view.removeTemporaryLayer(grid);
    }

    @Test
    void closingTheLayerAsWellIsFine() throws Exception {
        RoutingHelperHarness h = helper();
        drawnBy(h);
        MainApplication.getLayerManager().removeLayer(layer);
        close(h);
        assertNull(h.temporaryLayer);
    }
}
