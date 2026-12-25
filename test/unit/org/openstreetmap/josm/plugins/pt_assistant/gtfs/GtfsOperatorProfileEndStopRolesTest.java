// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.Relation;

class GtfsOperatorProfileEndStopRolesTest {

    private static GtfsOperatorProfile read(String json) throws IOException {
        return GtfsOperatorProfile.fromJson(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }

    private static Relation route(String key, String value) {
        Relation r = new Relation();
        r.put(key, value);
        return r;
    }

    @Test
    void theSettingIsOffByDefaultAndSurvivesSavingAndOtherChanges() throws IOException {
        assertFalse(GtfsOperatorProfile.GENERIC.hasEndStopRoles());
        assertFalse(read("{\"id\": \"x\", \"name\": \"X\"}").hasEndStopRoles());
        GtfsOperatorProfile on = GtfsOperatorProfile.GENERIC.withEndStopRoles(true);
        assertTrue(read(on.toJsonString()).hasEndStopRoles());
        assertTrue(on.withLeftHandTraffic(true).withStopMembers(GtfsOperatorProfile.StopMembers.BOTH)
            .withDisappearedFixme("gone").hasEndStopRoles());
        assertFalse(on.withEndStopRoles(false).hasEndStopRoles());
    }

    @Test
    void aRouteHasTheProfileOfItsOperatorOrReferenceKeyElseTheGenericOne() throws IOException {
        GtfsOperatorProfile a = read("{\"id\": \"a\", \"operatorTag\": \"A\", \"operatorRefKey\": \"ref:A\"}");
        GtfsOperatorProfile b = read("{\"id\": \"b\", \"operatorTag\": \"\", \"operatorRefKey\": \"ref\"}")
            .withAgencies(Map.of("1", new GtfsOperatorProfile.AgencyTags("B", "B", "ref:B")));
        List<GtfsOperatorProfile> all = List.of(GtfsOperatorProfile.GENERIC, a, b);
        assertEquals("a", GtfsOperatorProfile.ofRoute(all, route("operator", "A")).getId());
        assertEquals("b", GtfsOperatorProfile.ofRoute(all, route("operator", "B")).getId());
        assertEquals("b", GtfsOperatorProfile.ofRoute(all, route("ref:B", "7")).getId());
        assertEquals("generic", GtfsOperatorProfile.ofRoute(all, route("ref", "7")).getId());
        assertEquals("generic", GtfsOperatorProfile.ofRoute(all, route("operator", "C")).getId());
    }
}
