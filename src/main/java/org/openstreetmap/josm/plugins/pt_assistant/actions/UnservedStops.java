// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.Point;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JOptionPane;

import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.visitor.BoundingXYVisitor;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.util.GuiHelper;

/** Asks for each stop that a route cannot serve whether to remove it, until the mapper wants all of them removed. */
final class UnservedStops {

    /** What to do with a stop. */
    enum Answer {
        REMOVE, REMOVE_ALL, KEEP
    }

    private final Function<String, Answer> question;
    /** The stops that were removed without a question. */
    private final List<OsmPrimitive> unasked = new ArrayList<>();
    private boolean all;

    /**
     * Prepares the questions about one route.
     *
     * @param question asks about the stop with the given number
     */
    UnservedStops(Function<String, Answer> question) {
        this.question = question;
    }

    /**
     * Shows a stop and asks whether to remove it.
     *
     * @param stop the platform or stop_position
     * @param number the number of the stop in the route, for the question
     * @return whether the mapper wants it removed
     */
    boolean remove(OsmPrimitive stop, String number) {
        if (all) {
            unasked.add(stop);
            return true;
        }
        zoomTo(stop);
        // also where there are other stops close to it, it is clear which one it is
        boolean marked = stop.getDataSet() != null && !stop.isHighlighted();
        if (marked) {
            stop.setHighlighted(true);
        }
        Answer answer;
        try {
            answer = question.apply(number);
        } finally {
            if (marked) {
                stop.setHighlighted(false);
            }
        }
        all = answer == Answer.REMOVE_ALL;
        return answer != Answer.KEEP;
    }

    private static void zoomTo(OsmPrimitive stop) {
        MapFrame map = MainApplication.getMap();
        if (map == null || map.mapView == null) {
            return;
        }
        BoundingXYVisitor box = new BoundingXYVisitor();
        box.computeBoundingBox(List.of(stop));
        for (int i = 0; i < 7; i++) {
            box.enlargeBoundingBox();
        }
        map.mapView.zoomTo(box);
    }

    /** Tells which stops were removed without a question. */
    void report() {
        if (unasked.isEmpty()) {
            return;
        }
        String names = unasked.stream().map(p -> p.getDisplayName(DefaultNameFormatter.getInstance()))
            .collect(Collectors.joining(", "));
        String text = trn("{0} more stop was removed from the route: {1}", "{0} more stops were removed from the route: {1}",
            unasked.size(), unasked.size(), names);
        unasked.clear();
        GuiHelper.runInEDT(() -> new Notification(text).setIcon(JOptionPane.INFORMATION_MESSAGE)
            .setDuration(Notification.TIME_LONG).show());
    }

    /** Asks in a window. Closing it keeps the stop. */
    static Answer ask(String number) {
        JButton yes = button(tr("Yes"), KeyEvent.VK_Y);
        JButton removeAll = button(tr("Remove all"), KeyEvent.VK_A);
        removeAll.setToolTipText(tr("Remove this stop and all others that can not be served, without asking"));
        JButton no = button(tr("No"), KeyEvent.VK_N);
        JOptionPane pane = new JOptionPane(tr("{0} can not be served in this route relation, do you want to remove it?", number),
            JOptionPane.QUESTION_MESSAGE, JOptionPane.DEFAULT_OPTION, null, new Object[] {yes, removeAll, no}, yes);
        for (JButton button : List.of(yes, removeAll, no)) {
            button.addActionListener(e -> pane.setValue(button));
        }
        JDialog dialog = pane.createDialog(MainApplication.getMainFrame(), tr("Stop that can not be served"));
        MapFrame map = MainApplication.getMap();
        if (map != null && map.mapView != null && map.mapView.isShowing()) {
            // at the top of the map, as the stop is in the middle of it
            Point corner = map.mapView.getLocationOnScreen();
            dialog.setLocation(corner.x + (map.mapView.getWidth() - dialog.getWidth()) / 2, corner.y);
        }
        dialog.setVisible(true);
        dialog.dispose();
        Object value = pane.getValue();
        return value == yes ? Answer.REMOVE : value == removeAll ? Answer.REMOVE_ALL : Answer.KEEP;
    }

    private static JButton button(String text, int mnemonic) {
        JButton button = new JButton(text);
        button.setMnemonic(mnemonic);
        return button;
    }
}
