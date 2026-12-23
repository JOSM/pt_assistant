// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.PleaseWaitRunnable;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.plugins.PluginDownloadTask;
import org.openstreetmap.josm.plugins.PluginHandler;
import org.openstreetmap.josm.plugins.PluginInformation;
import org.openstreetmap.josm.plugins.ReadRemotePluginInformationTask;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;

/**
 * Installs and enables another JOSM plugin on request: downloads it if its jar is not there yet, adds it to the
 * enabled plugins and, if it can be loaded at runtime, loads it so that it can be used without restarting JOSM.
 */
public final class PluginInstaller {

    private PluginInstaller() {
        // utility class
    }

    /** Returns whether the plugin is loaded. */
    public static boolean isLoaded(String name) {
        return PluginHandler.getPlugin(name) != null;
    }

    /**
     * Asks {@code question} and, if the user agrees, installs and enables the plugin, then runs {@code whenReady}
     * once {@code ready} says it can be used. Call on the event dispatch thread.
     * @param name the plugin's name
     * @param question the question, saying why the plugin is needed
     * @param ready whether the plugin can be used
     * @param whenReady what to do with it
     */
    public static void offer(String name, String question, BooleanSupplier ready, Runnable whenReady) {
        int answer = JOptionPane.showConfirmDialog(MainApplication.getMainFrame(), question, tr("Plugin needed"),
            JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer == JOptionPane.YES_OPTION) {
            MainApplication.worker.submit(new InstallTask(name, ready, whenReady));
        }
    }

    /**
     * Installs and enables the plugin, without asking. Call on the event dispatch thread.
     *
     * @param name the plugin's name
     */
    public static void install(String name) {
        MainApplication.worker.submit(new InstallTask(name, () -> isLoaded(name), () -> { }));
    }

    /** Returns a copy of the list of enabled plugins with {@code name} added, if it is not there yet. */
    public static List<String> withPlugin(List<String> enabled, String name) {
        List<String> plugins = new ArrayList<>(enabled);
        if (!plugins.contains(name)) {
            plugins.add(name);
        }
        return plugins;
    }

    private static final class InstallTask extends PleaseWaitRunnable {
        private final String name;
        private final BooleanSupplier ready;
        private final Runnable whenReady;
        private String error;
        private PluginInformation installed;
        private boolean canceled;

        InstallTask(String name, BooleanSupplier ready, Runnable whenReady) {
            super(tr("Installing plugin {0}", name));
            this.name = name;
            this.ready = ready;
            this.whenReady = whenReady;
        }

        @Override
        protected void cancel() {
            canceled = true;
        }

        @Override
        protected void realRun() {
            File pluginsDir = Preferences.main().getPluginsDirectory();
            File jar = new File(pluginsDir, name + ".jar");
            if (!jar.isFile()) {
                ReadRemotePluginInformationTask read = new ReadRemotePluginInformationTask(
                    getProgressMonitor().createSubTaskMonitor(1, false),
                    Preferences.main().getOnlinePluginSites(), false);
                read.run();
                PluginInformation remote = read.getAvailablePlugins().stream()
                    .filter(p -> name.equals(p.name)).findFirst().orElse(null);
                if (remote == null) {
                    error = tr("The plugin ''{0}'' was not found in the plugin list.", name);
                    return;
                }
                if (canceled) {
                    return;
                }
                PluginDownloadTask download = new PluginDownloadTask(
                    getProgressMonitor().createSubTaskMonitor(1, false), List.of(remote),
                    tr("Downloading plugin {0}", name));
                download.run();
                if (download.getDownloadedPlugins().isEmpty()) {
                    error = tr("The plugin ''{0}'' could not be downloaded.", name);
                    return;
                }
                PluginHandler.installDownloadedPlugins(List.of(remote), false);
            }
            try {
                installed = new PluginInformation(jar, name);
            } catch (Exception e) {
                Logging.error(e);
                error = tr("The plugin ''{0}'' could not be read: {1}", name, e.getMessage());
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
            Config.getPref().putList("plugins", withPlugin(Config.getPref().getList("plugins"), name));
            if (installed.canloadatruntime && !isLoaded(name)) {
                PluginHandler.loadPlugins(MainApplication.getMainFrame(), List.of(installed),
                    NullProgressMonitor.INSTANCE);
            }
            if (ready.getAsBoolean()) {
                whenReady.run();
            } else {
                JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                    tr("The plugin ''{0}'' is installed. Restart JOSM to use it.", name),
                    tr("Plugin needed"), JOptionPane.INFORMATION_MESSAGE);
            }
        }
    }
}
