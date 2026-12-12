// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

class GtfsOperatorProfileDrivingSideTest {

    private static GtfsOperatorProfile roundTrip(GtfsOperatorProfile profile) throws Exception {
        return GtfsOperatorProfile.fromJson(
            new ByteArrayInputStream(profile.toJsonString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void drivingSideSurvivesJson() throws Exception {
        assertFalse(GtfsOperatorProfile.GENERIC.isLeftHandTraffic());
        assertFalse(roundTrip(GtfsOperatorProfile.GENERIC).isLeftHandTraffic());
        GtfsOperatorProfile left = GtfsOperatorProfile.GENERIC.withLeftHandTraffic(true);
        assertTrue(left.isLeftHandTraffic());
        assertTrue(left.toJsonString().contains("\"drivingSide\": \"left\"")
            || left.toJsonString().contains("\"drivingSide\":\"left\""));
        GtfsOperatorProfile back = roundTrip(left);
        assertTrue(back.isLeftHandTraffic());
        assertEquals(GtfsOperatorProfile.GENERIC.getStopRefKeys(), back.getStopRefKeys());
    }

    @Test
    void profilesWithoutTheFieldDriveOnTheRight() throws Exception {
        GtfsOperatorProfile old = GtfsOperatorProfile.fromJson(new ByteArrayInputStream(
            "{\"id\":\"x\",\"name\":\"X\"}".getBytes(StandardCharsets.UTF_8)));
        assertFalse(old.isLeftHandTraffic());
    }
}
