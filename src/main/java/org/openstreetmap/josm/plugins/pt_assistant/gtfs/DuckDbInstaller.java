// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheUpdater;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PluginInstaller;

/**
 * Offers to install the {@code duckdb-geoparquet} plugin when the user starts something that needs DuckDB. The plugin
 * can be loaded at runtime, so after installing it the action goes ahead without restarting JOSM.
 */
public final class DuckDbInstaller {

    static final String PLUGIN_NAME = "duckdb-geoparquet";

    private DuckDbInstaller() {
        // utility class
    }

    /**
     * Runs {@code whenReady} if DuckDB is available. Otherwise asks whether to install the plugin, and runs
     * {@code whenReady} once it is loaded. Call on the event dispatch thread.
     * @param feature what the user started, for the question (e.g. "The GTFS Browser")
     * @param whenReady what to do with DuckDB available
     */
    public static void runWithDuckDb(String feature, Runnable whenReady) {
        if (DuckDbBridge.isAvailable()) {
            whenReady.run();
            return;
        }
        PluginInstaller.offer(PLUGIN_NAME,
            tr("{0} needs the ''{1}'' plugin, which is not installed or not enabled.\n"
                + "Install and enable it now?", feature, PLUGIN_NAME),
            DuckDbBridge::isAvailable, () -> {
                OsmCacheUpdater.register();
                whenReady.run();
            });
    }
}
