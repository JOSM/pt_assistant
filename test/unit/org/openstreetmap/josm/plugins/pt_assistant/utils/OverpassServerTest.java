// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.io.OverpassDownloadReader;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

@BasicPreferences
class OverpassServerTest {

    @AfterEach
    void tearDown() {
        Config.getPref().put(OverpassServer.NEXTGIS_KEY_PREF, null);
        OverpassDownloadReader.OVERPASS_SERVER.remove();
    }

    @Test
    void withoutAKeyTheServerOfJosmsPreferencesIsUsed() {
        OverpassDownloadReader.OVERPASS_SERVER.put("https://overpass.example.org/api");
        assertFalse(OverpassServer.isNextGis());
        assertEquals("https://overpass.example.org/api/", OverpassServer.url());
        assertEquals("overpass.example.org", OverpassServer.name());
    }

    @Test
    void withAKeyOfTheNextGisPluginItsServerIsUsed() {
        OverpassDownloadReader.OVERPASS_SERVER.put("https://overpass.example.org/api/");
        Config.getPref().put(OverpassServer.NEXTGIS_KEY_PREF, " abc123XYZ ");
        assertTrue(OverpassServer.isNextGis());
        assertEquals("https://overpass.nextgis.com/my-abc123XYZ/api/", OverpassServer.url());
        // the key is not shown
        assertEquals("overpass.nextgis.com", OverpassServer.name());
    }

    @Test
    void somethingThatCannotBeAKeyIsIgnored() {
        OverpassDownloadReader.OVERPASS_SERVER.put("https://overpass.example.org/api/");
        Config.getPref().put(OverpassServer.NEXTGIS_KEY_PREF, "a/b?c");
        assertFalse(OverpassServer.isNextGis());
        assertEquals("https://overpass.example.org/api/", OverpassServer.url());
    }
}
