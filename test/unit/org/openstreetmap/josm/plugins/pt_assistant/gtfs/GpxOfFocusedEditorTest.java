// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.gpx.GpxData;
import org.openstreetmap.josm.data.gpx.WayPoint;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Main;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** Tests which GPX layers can be seen when a relation editor gets the focus. */
@BasicPreferences
@Main
@Projection
class GpxOfFocusedEditorTest {

    private GpxLayer first;
    private GpxLayer second;
    private GpxLayer stops;

    @BeforeEach
    void layers() {
        first = track("GTFS Bus 1 (shape-1)", 50.0);
        second = track("GTFS Bus 2 (shape-2)", 51.0);
        GpxData waypoints = new GpxData();
        waypoints.addWaypoint(new WayPoint(new LatLon(50, 4)));
        stops = new GpxLayer(waypoints, "Recorded stops");
        Stream.of(first, second, stops).forEach(l -> MainApplication.getLayerManager().addLayer(l));
    }

    @AfterEach
    void clean() {
        PTProperties.SHOW_GPX_OF_EDITOR.put(true);
        List.copyOf(MainApplication.getLayerManager().getLayers()).forEach(MainApplication.getLayerManager()::removeLayer);
    }

    private static GpxLayer track(String name, double lat) {
        GpxData gpx = new GpxData();
        List<WayPoint> points = List.of(new WayPoint(new LatLon(lat, 4)), new WayPoint(new LatLon(lat, 4.01)),
            new WayPoint(new LatLon(lat, 4.02)));
        gpx.addTrack(new org.openstreetmap.josm.data.gpx.GpxTrack(List.of(points), Map.of("name", name)));
        return new GpxLayer(gpx, name);
    }

    private static Relation route(String shapeId) {
        Relation r = new Relation();
        r.put("type", "route");
        r.put("route", "bus");
        if (shapeId != null) {
            r.put("gtfs:shape_id", shapeId);
        }
        return r;
    }

    private void assertVisible(boolean one, boolean two) {
        assertEquals(List.of(one, two, true), List.of(first.isVisible(), second.isVisible(), stops.isVisible()));
    }

    @Test
    void theTrackFollowsTheEditor() {
        Relation one = route("shape-1");
        Relation two = route("shape-2");
        GtfsGpxLayerHelper.showForFocusedEditor(one);
        assertVisible(true, false);
        GtfsGpxLayerHelper.showForFocusedEditor(two);
        assertVisible(false, true);
        GtfsGpxLayerHelper.showForFocusedEditor(one);
        assertVisible(true, false);

        // the mapper compares two tracks: a click in the same editor does not undo that
        second.setVisible(true);
        GtfsGpxLayerHelper.showForFocusedEditor(one);
        assertVisible(true, true);
    }

    @Test
    void withoutATrackNothingChanges() {
        GtfsGpxLayerHelper.showForFocusedEditor(route("shape-3"));
        GtfsGpxLayerHelper.showForFocusedEditor(null);
        assertVisible(true, true);
        PTProperties.SHOW_GPX_OF_EDITOR.put(false);
        GtfsGpxLayerHelper.showForFocusedEditor(route("shape-1"));
        assertVisible(true, true);
    }

    @Test
    void aTrackThatIsLoadedAgainIsShown() {
        Relation one = route("shape-1");
        GtfsGpxLayerHelper.showForFocusedEditor(one);
        MainApplication.getLayerManager().removeLayer(first);
        first = track("GTFS Bus 1 (shape-1)", 50.0);
        MainApplication.getLayerManager().addLayer(first);
        first.setVisible(false);
        second.setVisible(true);
        GtfsGpxLayerHelper.showForFocusedEditor(one);
        assertVisible(true, false);
    }

    @Test
    void aRouteWithoutShapeIdIsFoundByItsStops() {
        DataSet ds = new DataSet();
        Relation r = route(null);
        for (double lon : new double[] {4.0005, 4.01, 4.0195}) {
            Node stop = new Node(new LatLon(51.0001, lon));
            stop.put("highway", "bus_stop");
            ds.addPrimitive(stop);
            r.addMember(new RelationMember("platform", stop));
        }
        ds.addPrimitive(r);
        assertSame(second, GtfsGpxLayerHelper.findGpxLayer(r));
        GtfsGpxLayerHelper.showForFocusedEditor(r);
        assertVisible(false, true);
    }
}
