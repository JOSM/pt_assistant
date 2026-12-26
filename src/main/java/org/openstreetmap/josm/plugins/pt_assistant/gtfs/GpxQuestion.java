// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.swing.JCheckBox;
import javax.swing.JOptionPane;

import org.openstreetmap.josm.data.preferences.EnumProperty;
import org.openstreetmap.josm.gui.MainApplication;

/** The questions about the GPX track of a route when the routing helper starts, which can be answered for good. */
public final class GpxQuestion {

    /** What to do when the GPX track of the GTFS shape of a route is not loaded. */
    public enum Load {
        /** Ask each time. */
        ASK,
        /** Load the tracks of the whole line. */
        LINE,
        /** Load the track of the route. */
        ROUTE,
        /** Leave it. */
        NO;

        @Override
        public String toString() {
            return switch (this) {
                case ASK -> tr("Ask");
                case LINE -> tr("Load the tracks of the whole line");
                case ROUTE -> tr("Load only the track of the route");
                case NO -> tr("Do not load it");
            };
        }
    }

    /** What to do when the GPX track of a route is loaded but hidden. */
    public enum Show {
        /** Ask each time. */
        ASK,
        /** Show it. */
        SHOW,
        /** Show it and hide the other tracks. */
        ONLY,
        /** Leave it. */
        NO;

        @Override
        public String toString() {
            return switch (this) {
                case ASK -> tr("Ask");
                case SHOW -> tr("Show it");
                case ONLY -> tr("Show only this one");
                case NO -> tr("Leave it hidden");
            };
        }
    }

    /** What the mapper wants when the track is not loaded. */
    public static final EnumProperty<Load> LOAD =
        new EnumProperty<>("pt_assistant.routing-helper.load-gpx-track", Load.class, Load.ASK);
    /** What the mapper wants when the track is hidden. */
    public static final EnumProperty<Show> SHOW =
        new EnumProperty<>("pt_assistant.routing-helper.show-gpx-track", Show.class, Show.ASK);

    private GpxQuestion() {
    }

    /**
     * Asks a question, with a tick box to give the same answer from now on.
     *
     * @param setting where that answer is kept
     * @param ask the value of the setting for asking each time
     * @param options the answers there are, with the text of their buttons; the first one is the default
     * @return the answer that was given now or before; null if the window was closed without an answer
     */
    public static <E extends Enum<E>> E ask(EnumProperty<E> setting, E ask, String title, String text,
            Map<E, String> options) {
        E before = setting.get();
        if (before != ask) {
            return before;
        }
        JCheckBox always = new JCheckBox(tr("Don’t ask again, always do what I choose now"));
        always.setToolTipText(tr("You can change this in the preferences of PT Assistant, under Routing Helper."));
        List<E> answers = new ArrayList<>(options.keySet());
        Object[] buttons = options.values().toArray();
        int chosen = JOptionPane.showOptionDialog(MainApplication.getMainFrame(), new Object[] {text, always}, title,
            JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, buttons, buttons[0]);
        return answered(setting, chosen < 0 ? null : answers.get(chosen), always.isSelected());
    }

    /** Keeps the answer if it is for good; a window that was closed is no answer. */
    static <E extends Enum<E>> E answered(EnumProperty<E> setting, E answer, boolean always) {
        if (always && answer != null) {
            setting.put(answer);
        }
        return answer;
    }
}
