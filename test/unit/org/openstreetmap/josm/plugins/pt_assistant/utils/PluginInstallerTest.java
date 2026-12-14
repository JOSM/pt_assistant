// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

class PluginInstallerTest {

    @Test
    void thePluginIsAddedToTheEnabledPluginsOnce() {
        assertEquals(List.of("pt_assistant", "duckdb-geoparquet"),
            PluginInstaller.withPlugin(List.of("pt_assistant"), "duckdb-geoparquet"));
        assertEquals(List.of("duckdb-geoparquet", "pt_assistant"),
            PluginInstaller.withPlugin(List.of("duckdb-geoparquet", "pt_assistant"), "duckdb-geoparquet"));
    }
}
