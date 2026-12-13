// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

class DuckDbInstallerTest {

    @Test
    void thePluginIsAddedToTheEnabledPluginsOnce() {
        assertEquals(List.of("pt_assistant", "duckdb-geoparquet"),
            DuckDbInstaller.withPlugin(List.of("pt_assistant"), "duckdb-geoparquet"));
        assertEquals(List.of("duckdb-geoparquet", "pt_assistant"),
            DuckDbInstaller.withPlugin(List.of("duckdb-geoparquet", "pt_assistant"), "duckdb-geoparquet"));
    }
}
