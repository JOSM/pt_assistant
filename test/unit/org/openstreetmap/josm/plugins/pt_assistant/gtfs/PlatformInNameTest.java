// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.spi.preferences.Config;

class PlatformInNameTest {

    private static final PlatformInName DUTCH = new PlatformInName(true, false,
        List.of("perron", "tramperron", "perr.", "p.", "quai"));

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private static String split(String name) {
        PlatformInName.Split s = DUTCH.split(name);
        return s == null ? null : s.name() + " | " + s.platform();
    }

    @Test
    void thePlatformNumberIsSplitOffTheName() {
        assertEquals("Oostende Station | 4", split("Oostende Station perron 4"));
        assertEquals("Oostende Station | 4", split("Oostende Station Perron 4"));
        assertEquals("Gent Dampoort | 14bis", split("Gent Dampoort perron 14bis"));
        assertEquals("Gent Korenmarkt | 2bis", split("Gent Korenmarkt perron 2 bis"));
        assertEquals("Maastricht Station | D", split("Maastricht Station perron D"));
        assertEquals("Hasselt Station | B2", split("Hasselt Station perron B2"));
        assertEquals("Westende Bad | 3", split("Westende Bad Tramperron 3"));
        assertEquals("Geldenaken Gare Autobus | 8", split("Geldenaken Gare Autobus Quai 8"));
        assertEquals("Leuven Station | 7", split("Leuven Station perr. 7"));
        assertEquals("Leuven Station | 7", split("Leuven Station p. 7"));
        assertEquals("Leuven Station | 7", split("Leuven Station - Perron 7"));
        // what follows the platform stays in the name
        assertEquals("Mechelen Station (eindhalte) | 15", split("Mechelen Station perron 15 (eindhalte)"));
    }

    @Test
    void namesWithoutAPlatformNumberStayWhole() {
        assertNull(split("Antwerpen Roosevelt perron Italië"));
        assertNull(split("Brugge 't Zand perron Flex"));
        assertNull(split("Knokke Station Tramperron"));
        assertNull(split("Kerkstraat 12"));
        assertNull(split("Sp. 3"));
        assertNull(split("Perron 3"));
        assertNull(new PlatformInName(true, false, List.of()).split("Oostende Station perron 4"));
    }

    @Test
    void aStopMappedEitherWayStaysSo() {
        Map<String, String> edits = new LinkedHashMap<>();
        // the number in local_ref, the operator's name whole: as Belgium is mapped
        GtfsStopChangeAnalyzer.nameEdit(Map.of("name", "Oostende Station", "local_ref", "4",
            "name:operator:De_Lijn", "Oostende Station perron 4"), "name:operator:De_Lijn",
            "Oostende Station perron 4", DUTCH.withToLocalRef(false), edits);
        assertEquals(Map.of("name", "Oostende Station", "name:operator:De_Lijn", "Oostende Station perron 4"), edits);
        // the number in the name
        edits.clear();
        GtfsStopChangeAnalyzer.nameEdit(Map.of("name", "Oostende Station perron 4"), "",
            "Oostende Station perron 4", DUTCH, edits);
        assertEquals(Map.of("name", "Oostende Station perron 4"), edits);
        // the number in local_ref, and the platform moved
        edits.clear();
        GtfsStopChangeAnalyzer.nameEdit(Map.of("name", "Oostende Station", "local_ref", "4"), "",
            "Oostende Station perron 5", DUTCH.withToLocalRef(false), edits);
        assertEquals(Map.of("name", "Oostende Station", "local_ref", "5"), edits);
    }

    @Test
    void aNameThatChangesAnywayGoesTheProfilesWay() {
        Map<String, String> edits = new HashMap<>();
        GtfsStopChangeAnalyzer.nameEdit(Map.of("name", "Oostende"), "", "Oostende Station perron 4", DUTCH, edits);
        assertEquals(Map.of("name", "Oostende Station", "local_ref", "4"), edits);
        edits.clear();
        GtfsStopChangeAnalyzer.nameEdit(Map.of("name", "Oostende"), "", "Oostende Station perron 4",
            DUTCH.withToLocalRef(false), edits);
        assertEquals(Map.of("name", "Oostende Station perron 4"), edits);
    }

    private static Map<String, String> edit(Map<String, String> tags, String gtfsName) {
        Map<String, String> edits = new HashMap<>();
        GtfsStopChangeAnalyzer.nameEdit(tags, "name:De_Lijn", gtfsName, DUTCH.withMappedToo(true), edits);
        TagEdits.dropNoOps(tags, edits);
        return edits;
    }

    @Test
    void aMappedStopLosesTheNumberInItsNameIfTheProfileSaysSo() {
        String whole = "Oostende Station perron 4";
        Map<String, String> all = Map.of("name", "Oostende Station", "local_ref", "4", "name:De_Lijn", whole);
        assertEquals(all, edit(Map.of("name", whole), whole));
        // only what is not there yet
        assertEquals(Map.of("name:De_Lijn", whole), edit(Map.of("name", "Oostende Station", "local_ref", "4"), whole));
        assertEquals(Map.of(), edit(all, whole));
        // a name of its own stays, without the number
        assertEquals(Map.of("name", "Seaside Terminal", "local_ref", "4"),
            edit(Map.of("name", "Seaside Terminal perron 4", "name:De_Lijn", whole), whole));
        // without a platform number nothing is added
        assertEquals(Map.of(), edit(Map.of("name", "Oostende Markt"), "Oostende Markt"));
        // it does not go without the other switch
        assertFalse(DUTCH.withMappedToo(true).withToLocalRef(false).mappedToo());
    }

    @Test
    void theTerminiOfARouteHaveTheNameOfTheStop() {
        assertEquals("Oostende Station", DUTCH.nameOnly("Oostende Station perron 4"));
        assertEquals("Oostende Station perron 4", DUTCH.withToLocalRef(false).nameOnly("Oostende Station perron 4"));
        assertEquals("", DUTCH.nameOnly(""));
    }

    @Test
    void aNewStopGetsItsPlatformNumberInLocalRef() throws Exception {
        GtfsOperatorProfile dl;
        try (InputStream in = GtfsOperatorProfile.class.getResourceAsStream("/data/gtfs/profiles/delijn.json")) {
            dl = GtfsOperatorProfile.fromJson(in);
        }
        assertTrue(dl.getPlatformInName().toLocalRef());
        GtfsModels.GtfsStop stop = new GtfsModels.GtfsStop("dl:101515", "101515", "Berchem Station perron 15",
            51.199, 4.432);
        Node n = GtfsOsmIntegrator.newStopNode(stop, "bus", dl, "");
        assertEquals("Berchem Station", n.get("name"));
        assertEquals("15", n.get("local_ref"));
        assertEquals("Berchem Station Perron 15", n.get(dl.getStopOperatorNameKey()));

        Node whole = GtfsOsmIntegrator.newStopNode(stop, "bus",
            dl.withPlatformInName(dl.getPlatformInName().withToLocalRef(false)), "");
        assertEquals("Berchem Station Perron 15", whole.get("name"));
        assertFalse(whole.hasKey("local_ref"));
    }

    @Test
    void theSettingIsSavedWithTheProfile() throws Exception {
        GtfsOperatorProfile generic = GtfsOperatorProfile.GENERIC;
        assertFalse(generic.getPlatformInName().toLocalRef());
        GtfsOperatorProfile set = generic.withPlatformInName(DUTCH);
        GtfsOperatorProfile back = GtfsOperatorProfile.fromJson(
            new ByteArrayInputStream(set.toJsonString().getBytes(StandardCharsets.UTF_8)));
        assertEquals(DUTCH, back.getPlatformInName());
        assertEquals(DUTCH, set.withLeftHandTraffic(true).getPlatformInName());
        // a profile saved before the setting existed knows the words of several languages
        GtfsOperatorProfile old = GtfsOperatorProfile.fromJson(new ByteArrayInputStream(
            "{\"id\":\"x\"}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(PlatformInName.DEFAULT, old.getPlatformInName());
        // a user's copy of a built-in profile saved before then takes the built-in setting
        GtfsOperatorProfile builtin = old.withPlatformInName(DUTCH);
        assertEquals(DUTCH, GtfsOperatorProfile.inheritNewSettings(old, "{\"id\":\"x\"}", builtin)
            .getPlatformInName());
        assertEquals(PlatformInName.DEFAULT, GtfsOperatorProfile.inheritNewSettings(old,
            "{\"id\":\"x\",\"platformToLocalRef\":false}", builtin).getPlatformInName());
    }
}
