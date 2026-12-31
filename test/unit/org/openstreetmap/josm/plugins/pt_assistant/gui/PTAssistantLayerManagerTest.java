// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

@BasicPreferences
class PTAssistantLayerManagerTest {

    @Test
    void testShareTaxiRouteV2IsHighlightable() {
        Relation shareTaxiV2 = new Relation();
        shareTaxiV2.put("type", "route");
        shareTaxiV2.put("route", "share_taxi");
        shareTaxiV2.put("public_transport:version", "2");

        assertTrue(RouteUtils.isPTRoute(shareTaxiV2));
        assertTrue(RouteUtils.isVersionTwoPTRoute(shareTaxiV2));
        assertTrue(PTAssistantLayerManager.isHighlightableRoute(shareTaxiV2));

        Relation shareTaxiV1 = new Relation();
        shareTaxiV1.put("type", "route");
        shareTaxiV1.put("route", "share_taxi");
        assertFalse(PTAssistantLayerManager.isHighlightableRoute(shareTaxiV1));
    }

    /** They have no public_transport:version, and are shown whether or not the validator checks them. */
    @Test
    void testBicycleFootAndHorseRoutesAreHighlightable() {
        assertFalse(PTProperties.INCLUDE_NON_PT_ROUTES.get());
        for (String mode : List.of("bicycle", "mtb", "foot", "walking", "hiking", "horse")) {
            Relation route = new Relation();
            route.put("type", "route");
            route.put("route", mode);
            assertTrue(PTAssistantLayerManager.isHighlightableRoute(route), mode);
        }
        Relation road = new Relation();
        road.put("type", "route");
        road.put("route", "road");
        assertFalse(PTAssistantLayerManager.isHighlightableRoute(road));
    }

    @Test
    void testCoachRouteV2IsAPublicTransportBusRoute() {
        Relation coach = new Relation();
        coach.put("type", "route");
        coach.put("route", "coach");
        coach.put("public_transport:version", "2");

        assertTrue(RouteUtils.isPTRoute(coach));
        assertTrue(RouteUtils.isVersionTwoPTRoute(coach));
        assertTrue(RouteUtils.isBusRoute(coach));
        assertTrue(PTAssistantLayerManager.isHighlightableRoute(coach));

        Relation tram = new Relation();
        tram.put("type", "route");
        tram.put("route", "tram");
        assertFalse(RouteUtils.isBusRoute(tram));
    }
}
