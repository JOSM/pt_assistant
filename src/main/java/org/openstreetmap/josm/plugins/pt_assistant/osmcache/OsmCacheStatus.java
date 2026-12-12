// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import javax.swing.SwingUtilities;

/** Human-readable status of the OSM cache, so the UI can tell the user what is going on. */
public final class OsmCacheStatus {

    private static final List<Consumer<String>> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile String current = "";

    private OsmCacheStatus() {
    }

    public static String get() {
        return current;
    }

    /** Publishes a new status message; listeners are always called on the EDT. */
    public static void set(String message) {
        current = message == null ? "" : message;
        final String msg = current;
        SwingUtilities.invokeLater(() -> LISTENERS.forEach(l -> l.accept(msg)));
    }

    public static void addListener(Consumer<String> listener) {
        LISTENERS.add(listener);
    }

    public static void removeListener(Consumer<String> listener) {
        LISTENERS.remove(listener);
    }
}
