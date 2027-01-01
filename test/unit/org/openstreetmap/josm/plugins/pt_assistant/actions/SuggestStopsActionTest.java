// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.swing.JComboBox;
import javax.swing.JOptionPane;
import javax.swing.JPanel;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Main;
import org.openstreetmap.josm.testutils.annotations.Projection;
import org.openstreetmap.josm.testutils.mockers.JOptionPaneSimpleMocker;

/**
 * Tests "Add missing stops" in the menu, on a tram with a stop_position and a platform next to it. It rides at sea: for
 * a place in a country, the tag panel of JOSM needs data from the internet.
 */
@BasicPreferences
@Main
@Projection
class SuggestStopsActionTest {

    /** Answers OK in the window, after choosing something else in the list if {@link #pick} is set. */
    private static class Window extends JOptionPaneSimpleMocker {
        final List<Object> offered = new ArrayList<>();
        String pick;

        @Override
        protected Object getMockResultForMessage(Object message) {
            JComboBox<?> stops = (JComboBox<?>) Arrays.stream(((JPanel) message).getComponents())
                .filter(JComboBox.class::isInstance).findFirst().orElseThrow();
            offered.add(stops.getSelectedItem());
            if (pick != null) {
                stops.setSelectedItem(pick);
            }
            return JOptionPane.OK_OPTION;
        }
    }

    private final DataSet ds = new DataSet();
    private final Relation tram = new Relation();
    private final Way track = new Way();
    private final Node position = node(0, -20.01);
    private final Node platform = node(-0.0001, -20.01);

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        n.put("tram", "yes");
        ds.addPrimitive(n);
        return n;
    }

    @BeforeEach
    void makeTram() {
        position.put("public_transport", "stop_position");
        platform.put("public_transport", "platform");
        track.setNodes(List.of(node(0, -20.0), position, node(0, -20.02)));
        track.put("railway", "tram");
        ds.addPrimitive(track);
        tram.put("type", "route");
        tram.put("route", "tram");
        tram.setMembers(List.of(new RelationMember("", track)));
        ds.addPrimitive(tram);
        MainApplication.getLayerManager().addLayer(new OsmDataLayer(ds, "tram", null));
    }

    @Test
    void theSelectedTramGetsItsStopPositions() {
        ds.setSelected(tram);
        Window window = new Window();
        new SuggestStopsAction.MenuAction().actionPerformed(null);
        assertEquals(List.of("stop_positions only"), window.offered);
        assertEquals(List.of(new RelationMember("stop", position), new RelationMember("", track)), tram.getMembers());
        assertEquals(List.of(position), List.copyOf(ds.getSelected()));
        UndoRedoHandler.getInstance().undo();
        assertEquals(List.of(new RelationMember("", track)), tram.getMembers());
    }

    @Test
    void theUserCanChooseSomethingElse() {
        ds.setSelected(tram);
        new Window().pick = "stop_position and platform";
        new SuggestStopsAction.MenuAction().actionPerformed(null);
        assertEquals(List.of(new RelationMember("stop", position), new RelationMember("platform", platform),
            new RelationMember("", track)), tram.getMembers());
    }

    @Test
    void nothingIsAskedWithoutARoute() {
        Window window = new Window();
        new SuggestStopsAction.MenuAction().actionPerformed(null);
        assertEquals(List.of(), window.offered);
    }
}
