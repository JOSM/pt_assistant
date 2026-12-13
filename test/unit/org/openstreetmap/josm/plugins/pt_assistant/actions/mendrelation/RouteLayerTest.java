// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/** JOSM merges a download into the active data layer: the helper makes that the route's layer first. */
@BasicPreferences
class RouteLayerTest {
    private OsmDataLayer routeLayer;
    private OsmDataLayer otherLayer;

    @AfterEach
    void removeLayers() {
        for (OsmDataLayer l : new OsmDataLayer[] {routeLayer, otherLayer}) {
            if (l != null && MainApplication.getLayerManager().containsLayer(l)) {
                MainApplication.getLayerManager().removeLayer(l);
            }
        }
    }

    @Test
    void theRoutesLayerBecomesTheOneDownloadsGoInto() throws Exception {
        DataSet routeData = new DataSet();
        Relation route = new Relation(1, 1);
        route.put("type", "route");
        route.put("route", "bus");
        routeData.addPrimitive(route);
        routeLayer = new OsmDataLayer(routeData, "route", null);
        otherLayer = new OsmDataLayer(new DataSet(), "other", null);
        MainApplication.getLayerManager().addLayer(routeLayer);
        MainApplication.getLayerManager().addLayer(otherLayer);
        MainApplication.getLayerManager().setActiveLayer(otherLayer);
        assertSame(otherLayer, MainApplication.getLayerManager().getEditLayer());

        RoutingHelperHarness.on(route).activateRouteLayer();

        assertSame(routeLayer, MainApplication.getLayerManager().getEditLayer());
    }
}
