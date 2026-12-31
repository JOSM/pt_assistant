// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/** The files in which the profiles of the mapper are kept. */
@BasicPreferences
class GtfsProfileFilesTest {

    @BeforeEach
    @AfterEach
    void deleteFiles() throws Exception {
        for (String id : List.of("my_feed", "other", "_")) {
            GtfsOperatorProfile.deleteUserOverride(id);
        }
    }

    private static GtfsOperatorProfile profile(String id) {
        return GtfsOperatorProfile.GENERIC.asProfileFor(id, id, "");
    }

    private static GtfsNameConverter.Rule rule(String pattern) {
        return new GtfsNameConverter.Rule(100, true, false, false, pattern, "x");
    }

    @Test
    void aSecondRuleKeepsTheFirst() throws Exception {
        GtfsOperatorProfile open = profile("other");
        GtfsOperatorProfile.saveToUserDirectory(open);
        int before = open.getNameConverter().getRules().size();
        // the window still has the profile as it was
        GtfsOperatorProfile.saveWithRule(open, rule("one"));
        GtfsOperatorProfile.saveWithRule(open, rule("two"));
        List<GtfsNameConverter.Rule> rules = GtfsOperatorProfile.loadAllProfiles().stream()
            .filter(p -> p.getId().equals("other")).findFirst().orElseThrow().getNameConverter().getRules();
        assertEquals(before + 2, rules.size());
    }

    @Test
    void aProfileWithAnotherIdForTheSameFileIsKept() throws Exception {
        GtfsOperatorProfile.saveToUserDirectory(profile("my feed"));
        GtfsOperatorProfile.replaceInUserDirectory("my feed", profile("my_feed"));
        assertTrue(GtfsOperatorProfile.hasUserOverride("my_feed"));

        GtfsOperatorProfile.replaceInUserDirectory("my_feed", profile("other"));
        assertFalse(GtfsOperatorProfile.hasUserOverride("my_feed"));
        assertTrue(GtfsOperatorProfile.hasUserOverride("other"));
        assertFalse(Files.exists(GtfsOperatorProfile.userOverrideFile("other").resolveSibling("other.json.tmp")));
    }

    @Test
    void aProfileThatWouldBeOverwrittenIsFound() throws Exception {
        GtfsOperatorProfile.saveToUserDirectory(profile("Стокгольм"));
        assertEquals("Стокгольм", GtfsOperatorProfile.idInTheWay("Уппсала", "other"));
        assertNull(GtfsOperatorProfile.idInTheWay("Уппсала", "Стокгольм"), "the one that is edited");
        assertNull(GtfsOperatorProfile.idInTheWay("other", null));
    }
}
