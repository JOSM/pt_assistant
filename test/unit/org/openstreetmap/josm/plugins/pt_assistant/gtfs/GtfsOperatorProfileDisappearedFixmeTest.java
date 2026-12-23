// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.spi.preferences.Config;

class GtfsOperatorProfileDisappearedFixmeTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private static GtfsOperatorProfile parse(String json) throws Exception {
        return GtfsOperatorProfile.fromJson(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void theFixmeIsTheProfilesTextElseTheDefault() throws Exception {
        GtfsOperatorProfile plain = parse("{\"id\":\"x\",\"name\":\"X\",\"operatorTag\":\"X Bus\"}");
        assertEquals("Not served by X Bus according to its GTFS feed: remove the stop, or keep it and explain why in"
            + " note", plain.getDisappearedFixme());
        GtfsOperatorProfile own = plain.withDisappearedFixme(" Staat de halte er nog? ");
        assertEquals("Staat de halte er nog?", own.getDisappearedFixme());
        // it is saved, and the other settings keep it
        assertEquals("Staat de halte er nog?", parse(own.toJsonString()).getDisappearedFixme());
        assertEquals("Staat de halte er nog?", own.withLeftHandTraffic(true).withStopRefKeys(List.of("ref"))
            .getDisappearedFixme());
        assertEquals(plain.getDisappearedFixme(), own.withDisappearedFixme("").getDisappearedFixme());
    }

    @Test
    void deLijnAsksInDutchWhetherThePoleIsStillThere() throws Exception {
        try (InputStream in = GtfsOperatorProfile.class.getResourceAsStream("/data/gtfs/profiles/delijn.json")) {
            assertEquals("Deze halte wordt niet meer bediend door De Lijn, staat er nog een haltepaal? Of mag deze"
                + " worden verwijderd?", GtfsOperatorProfile.fromJson(in).getDisappearedFixme());
        }
    }

    @Test
    void aUserCopySavedBeforeTheSettingExistedTakesTheBuiltInText() throws Exception {
        GtfsOperatorProfile builtin = parse("{\"id\":\"dl\",\"disappearedFixme\":\"Nog een paal?\"}");
        String oldCopy = "{\"id\":\"dl\",\"operatorTag\":\"De Lijn\"}";
        assertEquals("Nog een paal?", GtfsOperatorProfile.inheritNewSettings(parse(oldCopy), oldCopy, builtin)
            .getDisappearedFixme());
        // a copy that says so keeps the default
        String cleared = "{\"id\":\"dl\",\"operatorTag\":\"De Lijn\",\"disappearedFixme\":\"\"}";
        GtfsOperatorProfile user = parse(cleared);
        assertSame(user, GtfsOperatorProfile.inheritNewSettings(user, cleared, builtin));
        assertSame(user, GtfsOperatorProfile.inheritNewSettings(user, oldCopy, null));
    }

    @Test
    void anExportedProfileIsReadBackWithTheSettingsItPredates(@TempDir Path dir) throws Exception {
        Path exported = dir.resolve("be-delijn.json");
        GtfsOperatorProfile shared = parse("{\"id\":\"x\",\"operatorTag\":\"X\"}").withDisappearedFixme("Nog daar?");
        Files.writeString(exported, shared.toJsonString(), StandardCharsets.UTF_8);
        assertEquals("Nog daar?", GtfsOperatorProfile.readProfileFile(exported).getDisappearedFixme());
        // an old export of a built-in profile takes the built-in text
        Files.writeString(exported, "{\"id\":\"be-delijn\",\"operatorTag\":\"De Lijn\"}", StandardCharsets.UTF_8);
        assertTrue(GtfsOperatorProfile.readProfileFile(exported).getDisappearedFixme().startsWith("Deze halte"));
        Files.writeString(exported, "no profile", StandardCharsets.UTF_8);
        assertThrows(java.io.IOException.class, () -> GtfsOperatorProfile.readProfileFile(exported));
    }
}
