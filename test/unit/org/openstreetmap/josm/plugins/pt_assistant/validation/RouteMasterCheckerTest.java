// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests the check for routes in the route_master of another line. */
class RouteMasterCheckerTest {
    private final DataSet ds = new DataSet();

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private Relation relation(String... tags) {
        Relation r = new Relation();
        for (int i = 0; i < tags.length; i += 2) {
            r.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(r);
        return r;
    }

    private Relation route(String... tags) {
        Relation r = relation(tags);
        r.put("type", "route");
        if (!r.hasKey("route")) {
            r.put("route", "bus");
        }
        return r;
    }

    private Relation master(Relation route, String... tags) {
        Relation r = relation(tags);
        r.put("type", "route_master");
        r.put("route_master", "bus");
        r.addMember(new RelationMember("", route));
        return r;
    }

    private static List<TestError> check(Relation r) {
        return RouteMasterChecker.check(new PTAssistantValidatorTest(), r);
    }

    @Test
    void routeOfAnotherLineIsReportedFromBothSides() {
        Relation stray = route("ref", "43b");
        Relation master = master(stray, "ref", "437");
        master.addMember(new RelationMember("", route("ref", "437")));
        for (Relation r : List.of(master, stray)) {
            List<TestError> errors = check(r);
            assertEquals(1, errors.size());
            assertEquals(PTAssistantValidatorTest.ERROR_CODE_ROUTE_MASTER_MEMBER, errors.get(0).getCode());
            assertEquals(Set.of(master, stray), Set.copyOf(errors.get(0).getPrimitives()));
        }
    }

    @Test
    void validatorReportsAPairOnce() {
        Relation stray = route("ref", "43b");
        Relation master = master(stray, "ref", "437");
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        test.visit(master);
        test.visit(stray);
        assertEquals(1, test.getErrors().stream()
            .filter(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_ROUTE_MASTER_MEMBER).count());
    }

    @Test
    void anotherModeIsReported() {
        assertEquals(1, check(master(route("ref", "4", "route", "tram"), "ref", "4")).size());
        assertTrue(check(master(route("ref", "4", "route", "trolleybus"), "ref", "4")).isEmpty());
    }

    @Test
    void operatorsOwnLineNumberDecidesBeforeRef() {
        assertEquals(1, check(master(route("ref", "4", "ref:De_Lijn", "3004"), "ref", "4", "ref:De_Lijn", "2004")).size());
        assertTrue(check(master(route("ref", "43b", "ref:De_Lijn", "3043"), "ref", "44", "ref:De_Lijn", "3043")).isEmpty());
    }

    @Test
    void variantsAndMissingTagsAreNotReported() {
        assertTrue(check(master(route("ref", "43b"), "ref", "43")).isEmpty());
        assertTrue(check(master(route("ref", "43 B"), "ref", "43b")).isEmpty());
        assertTrue(check(master(route("ref", "12"), "ref", "11;12")).isEmpty());
        assertTrue(check(master(route(), "ref", "43")).isEmpty());
        assertTrue(check(master(route("ref", "43"))).isEmpty());
        // but a longer number or another letter is another line
        assertEquals(1, check(master(route("ref", "437"), "ref", "43")).size());
        assertEquals(1, check(master(route("ref", "43b"), "ref", "43a")).size());
    }

    @Test
    void routeInTwoRouteMastersIsReportedFromEachSide() {
        Relation route = route("ref", "43");
        Relation first = master(route, "ref", "43");
        assertEquals(List.of(), check(route));
        Relation second = master(route, "ref", "43");
        for (Relation r : List.of(route, first, second)) {
            List<TestError> errors = check(r);
            assertEquals(1, errors.size());
            assertEquals(PTAssistantValidatorTest.ERROR_CODE_SEVERAL_ROUTE_MASTERS, errors.get(0).getCode());
            assertEquals(Set.of(route, first, second), Set.copyOf(errors.get(0).getPrimitives()));
        }
        second.setMembers(List.of());
        assertEquals(List.of(), check(route));
    }

    @Test
    void aSharedNumberCanBeWrittenWithASlash() {
        Relation route = route("ref", "5");
        assertEquals(List.of(), check(master(route, "ref", "5/15")));
        assertEquals(1, check(master(route("ref", "6"), "ref", "5/15")).size());
    }

    @Test
    void membersThatAreNotRoutesAreReported() {
        Relation master = master(route("ref", "5"), "ref", "5");
        Relation stopArea = relation("type", "public_transport", "public_transport", "stop_area");
        master.addMember(new RelationMember("", stopArea));
        List<TestError> errors = check(master);
        assertEquals(List.of(PTAssistantValidatorTest.ERROR_CODE_ROUTE_MASTER_CONTENT),
            errors.stream().map(TestError::getCode).toList());
        assertEquals(Set.of(stopArea), Set.copyOf(errors.get(0).getHighlighted()));
    }
}
