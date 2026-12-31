// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.swing.JCheckBox;
import javax.swing.JOptionPane;

import org.openstreetmap.josm.data.preferences.EnumProperty;

/** A question with a tick box to give the same answer from now on. */
public final class RememberedQuestion {

    private RememberedQuestion() {
    }

    /**
     * Asks a question, unless it was answered for good before.
     *
     * @param parent the window the question belongs to
     * @param setting where the answer for good is kept
     * @param ask the value of the setting for asking each time
     * @param options the answers there are, with the text of their buttons; the first one is the default
     * @param tip tells at the tick box where the answer can be changed later
     * @return the answer that was given now or before; null if the window was closed without an answer
     */
    public static <E extends Enum<E>> E ask(Component parent, EnumProperty<E> setting, E ask, String title, String text,
            Map<E, String> options, String tip) {
        E before = setting.get();
        if (before != ask) {
            return before;
        }
        JCheckBox always = new JCheckBox(tr("Don’t ask again, always do what I choose now"));
        always.setToolTipText(tip);
        List<E> answers = new ArrayList<>(options.keySet());
        Object[] buttons = options.values().toArray();
        int chosen = JOptionPane.showOptionDialog(parent, new Object[] {text, always}, title,
            JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, buttons, buttons[0]);
        return answered(setting, chosen < 0 ? null : answers.get(chosen), always.isSelected());
    }

    /**
     * Keeps the answer if it is for good; a window that was closed is no answer.
     *
     * @param setting where the answer for good is kept
     * @param answer the answer, or null
     * @param always whether it is for good
     * @return the answer
     */
    public static <E extends Enum<E>> E answered(EnumProperty<E> setting, E answer, boolean always) {
        if (always && answer != null) {
            setting.put(answer);
        }
        return answer;
    }
}
