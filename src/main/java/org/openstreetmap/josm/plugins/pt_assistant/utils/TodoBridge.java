// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.awt.event.ActionEvent;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import javax.swing.Action;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.dialogs.ToggleDialog;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.PluginHandler;
import org.openstreetmap.josm.tools.Logging;

/**
 * Adds objects to the TODO list of the {@code todo} plugin, without depending on it at compile time: it selects them
 * and runs the list's "Add" button, which adds the selection, then restores the selection.
 */
public final class TodoBridge {

    /** The plugin's name. */
    public static final String PLUGIN_NAME = "todo";
    private static final String DIALOG_CLASS = "org.openstreetmap.josm.plugins.todo.TodoDialog";

    private TodoBridge() {
        // utility class
    }

    /** Returns whether the TODO list is there to add to. */
    public static boolean isAvailable() {
        return dialog() != null && addAction(dialog()) != null;
    }

    private static ToggleDialog dialog() {
        Object plugin = PluginHandler.getPlugin(PLUGIN_NAME);
        MapFrame map = MainApplication.getMap();
        if (plugin == null || map == null) {
            return null;
        }
        try {
            Class<?> type = Class.forName(DIALOG_CLASS, false, plugin.getClass().getClassLoader());
            return map.getToggleDialog(type.asSubclass(ToggleDialog.class));
        } catch (ClassNotFoundException | ClassCastException | LinkageError e) {
            Logging.debug(e);
            return null;
        }
    }

    /** Returns the dialog's action that adds the selection to the list. */
    private static Action addAction(ToggleDialog dialog) {
        for (Field f : dialog.getClass().getDeclaredFields()) {
            if (Action.class.isAssignableFrom(f.getType()) && f.getType().getSimpleName().equals("AddAction")) {
                try {
                    f.setAccessible(true);
                    return (Action) f.get(dialog);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    Logging.debug(e);
                    return null;
                }
            }
        }
        return null;
    }

    /**
     * Adds {@code primitives} of {@code layer} to the TODO list and shows the list. Call on the event dispatch thread.
     * @return whether they were added; false if the TODO list is not there
     */
    public static boolean add(OsmDataLayer layer, Collection<? extends OsmPrimitive> primitives) {
        ToggleDialog dialog = dialog();
        Action add = dialog == null ? null : addAction(dialog);
        if (add == null || primitives.isEmpty()) {
            return false;
        }
        if (MainApplication.getLayerManager().getEditLayer() != layer) {
            MainApplication.getLayerManager().setActiveLayer(layer);
        }
        List<OsmPrimitive> before = new ArrayList<>(layer.data.getSelected());
        layer.data.setSelected(primitives);
        try {
            add.actionPerformed(new ActionEvent(dialog, ActionEvent.ACTION_PERFORMED, "add"));
        } finally {
            layer.data.setSelected(before);
        }
        dialog.unfurlDialog();
        return true;
    }
}
