// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.PleaseWaitRunnable;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.plugins.PluginDownloadTask;
import org.openstreetmap.josm.plugins.PluginHandler;
import org.openstreetmap.josm.plugins.PluginInformation;
import org.openstreetmap.josm.plugins.ReadRemotePluginInformationTask;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheUpdater;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;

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
        int answer = JOptionPane.showConfirmDialog(MainApplication.getMainFrame(),
            tr("{0} needs the ''{1}'' plugin, which is not installed or not enabled.\n"
                + "Install and enable it now?", feature, PLUGIN_NAME),
            tr("Plugin needed"), JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer == JOptionPane.YES_OPTION) {
            MainApplication.worker.submit(new InstallTask(whenReady));
        }
    }

    /** Returns a copy of the list of enabled plugins with {@code name} added, if it is not there yet. */
    static List<String> withPlugin(List<String> enabled, String name) {
        List<String> plugins = new ArrayList<>(enabled);
        if (!plugins.contains(name)) {
            plugins.add(name);
        }
        return plugins;
    }

    private static final class InstallTask extends PleaseWaitRunnable {
        private final Runnable whenReady;
        private String error;
        private PluginInformation installed;
        private boolean canceled;

        InstallTask(Runnable whenReady) {
            super(tr("Installing plugin {0}", PLUGIN_NAME));
            this.whenReady = whenReady;
        }

        @Override
        protected void cancel() {
            canceled = true;
        }

        @Override
        protected void realRun() {
            File pluginsDir = Preferences.main().getPluginsDirectory();
            File jar = new File(pluginsDir, PLUGIN_NAME + ".jar");
            if (!jar.isFile()) {
                ReadRemotePluginInformationTask read = new ReadRemotePluginInformationTask(
                    getProgressMonitor().createSubTaskMonitor(1, false),
                    Preferences.main().getOnlinePluginSites(), false);
                read.run();
                PluginInformation remote = read.getAvailablePlugins().stream()
                    .filter(p -> PLUGIN_NAME.equals(p.name)).findFirst().orElse(null);
                if (remote == null) {
                    error = tr("The plugin ''{0}'' was not found in the plugin list.", PLUGIN_NAME);
                    return;
                }
                if (canceled) {
                    return;
                }
                PluginDownloadTask download = new PluginDownloadTask(
                    getProgressMonitor().createSubTaskMonitor(1, false), List.of(remote),
                    tr("Downloading plugin {0}", PLUGIN_NAME));
                download.run();
                if (download.getDownloadedPlugins().isEmpty()) {
                    error = tr("The plugin ''{0}'' could not be downloaded.", PLUGIN_NAME);
                    return;
                }
                PluginHandler.installDownloadedPlugins(List.of(remote), false);
            }
            try {
                installed = new PluginInformation(jar, PLUGIN_NAME);
            } catch (Exception e) {
                Logging.error(e);
                error = tr("The plugin ''{0}'' could not be read: {1}", PLUGIN_NAME, e.getMessage());
            }
        }

        @Override
        protected void finish() {
            if (canceled) {
                return;
            }
            if (error != null || installed == null) {
                JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                    error + "\n" + tr("Install it in Preferences => Plugins instead."),
                    tr("Plugin needed"), JOptionPane.WARNING_MESSAGE);
                return;
            }
            Config.getPref().putList("plugins", withPlugin(Config.getPref().getList("plugins"), PLUGIN_NAME));
            if (installed.canloadatruntime) {
                PluginHandler.loadPlugins(MainApplication.getMainFrame(), List.of(installed),
                    NullProgressMonitor.INSTANCE);
            }
            if (DuckDbBridge.isAvailable()) {
                OsmCacheUpdater.register();
                whenReady.run();
            } else {
                JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                    tr("The plugin ''{0}'' is installed. Restart JOSM to use it.", PLUGIN_NAME),
                    tr("Plugin needed"), JOptionPane.INFORMATION_MESSAGE);
            }
        }
    }
}
