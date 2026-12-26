// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceSnapshot.Entry;
import org.openstreetmap.josm.testutils.annotations.Main;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** Tests which layer the reference of a line goes to. */
@Main
@Projection
class GtfsReferenceCaptureTest {

    private static GtfsReferenceSnapshot snapshot(String lineId, String shape, GtfsOperatorProfile profile) {
        GtfsRoute route = new GtfsRoute("route-" + lineId, lineId, "", 3, "");
        return new GtfsReferenceSnapshot("feed", "feed.zip", profile,
            new GtfsLine(lineId, "Network", lineId, "", "bus", List.of(route)), Map.of(),
            List.of(new Entry(route, new GtfsVariant(route.getRouteId(), List.of("a", "b"), 1, shape, ""), List.of(),
                List.of(), "", 0)));
    }

    @Test
    void eachLineHasOneLayerForTheSameSettings() {
        GtfsOperatorProfile profile = GtfsOperatorProfile.GENERIC;
        GtfsOperatorProfile same = profile.withLeftHandTraffic(true).withLeftHandTraffic(false);
        assertNotSame(profile, same);
        GuiHelper.runInEDTAndWaitWithException(() -> {
            GtfsReferenceLayer first = GtfsReferenceCapture.addLayer(snapshot("1", "s1", profile));
            assertNotSame(first, GtfsReferenceCapture.addLayer(snapshot("2", "s1", profile)));
            assertNotSame(first, GtfsReferenceCapture.addLayer(snapshot("3", "s1", same)));
            assertSame(first, GtfsReferenceCapture.addLayer(snapshot("1", "s2", profile)));
            // another object with the same settings, such as after reading the file again
            assertSame(first, GtfsReferenceCapture.addLayer(snapshot("1", "s3", same)));
            assertEquals(3, first.snapshot().entries().size());
            assertNotSame(first, GtfsReferenceCapture.addLayer(snapshot("1", "s1", profile.withLeftHandTraffic(true))));
            assertEquals(4, MainApplication.getLayerManager().getLayersOfType(GtfsReferenceLayer.class).size());
        });
    }
}
