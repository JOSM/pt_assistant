// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Component;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

import javax.swing.SwingUtilities;

import org.openstreetmap.josm.data.preferences.EnumProperty;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;

/** Whether the PT Assistant layer shows bicycle, foot and horse routes. The mapper is asked at the first one. */
public final class NonPTRoutesInLayer {

    /** What to do when such a route is selected, or has the focus in the relation editor. */
    public enum Choice {
        /** Ask, once each time JOSM runs. */
        ASK,
        /** Show it. */
        SHOW,
        /** Leave it. */
        HIDE;

        @Override
        public String toString() {
            return switch (this) {
                case ASK -> tr("Ask");
                case SHOW -> tr("Show it in the PT Assistant layer");
                case HIDE -> tr("Do not show it");
            };
        }
    }

    /** The answer for good. */
    static final EnumProperty<Choice> SETTING =
        new EnumProperty<>("pt_assistant.layer.non-pt-routes", Choice.class, Choice.ASK);

    /** The answer until JOSM is closed. */
    private static Choice forNow = Choice.ASK;
    private static boolean asking;
    /** Asks the mapper; the tests replace it. */
    static Function<Component, Choice> question = NonPTRoutesInLayer::showQuestion;

    private NonPTRoutesInLayer() {
    }

    /** Returns what is set in the preferences. */
    public static Choice setting() {
        return SETTING.get();
    }

    /** Keeps what was chosen in the preferences. Going back to asking also forgets the answer that was given before. */
    public static void choose(Choice choice) {
        if (choice != SETTING.get()) {
            SETTING.put(choice);
            forNow = Choice.ASK;
        }
    }

    /**
     * Returns what is known without asking. Who already let the validator include these routes, had them in the layer
     * as well, and need not be asked.
     */
    static Choice known() {
        if (SETTING.get() != Choice.ASK) {
            return SETTING.get();
        }
        return PTProperties.INCLUDE_NON_PT_ROUTES.get() ? Choice.SHOW : forNow;
    }

    /**
     * Asks whether to show these routes, after the current event: a window should not open while JOSM is still telling
     * everyone about a new selection.
     *
     * @param parent the window the question belongs to
     * @param show shows the route; only runs if the mapper wants that
     */
    static void ask(Component parent, Runnable show) {
        SwingUtilities.invokeLater(() -> {
            if (asking) {
                return;
            }
            if (known() == Choice.ASK) {
                asking = true;
                try {
                    Choice answer = question.apply(parent);
                    forNow = answer == null ? Choice.HIDE : answer;
                } finally {
                    asking = false;
                }
            }
            if (known() == Choice.SHOW) {
                show.run();
            }
        });
    }

    private static Choice showQuestion(Component parent) {
        Map<Choice, String> options = new LinkedHashMap<>();
        options.put(Choice.SHOW, tr("Show them"));
        options.put(Choice.HIDE, tr("Do not show them"));
        return RememberedQuestion.ask(parent, SETTING, Choice.ASK, tr("Bicycle, foot and horse routes"),
            tr("Show bicycle, foot and horse routes in the PT Assistant layer when you select or edit them?"), options,
            tr("Otherwise your answer counts until you close JOSM. "
                + "You can change it in the preferences of PT Assistant, under Visualization."));
    }
}
