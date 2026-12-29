// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.GridBagLayout;
import java.util.List;

import javax.swing.ButtonGroup;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTextArea;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.plugins.pt_assistant.actions.ConvertToV2Action.Questions;
import org.openstreetmap.josm.plugins.pt_assistant.data.PtV2Conversion;
import org.openstreetmap.josm.plugins.pt_assistant.data.RoundTrip;
import org.openstreetmap.josm.tools.GBC;

/** Asks whether a round trip stays one route when it is converted to PTv2, or where to split it. */
final class RoundTripQuestions extends JPanel {
    private static final long serialVersionUID = 1L;
    final JRadioButton keep = new JRadioButton(tr("Keep it as one route"), true);
    final JRadioButton split = new JRadioButton(tr("Split it into two routes, at this stop:"));
    final JComboBox<String> stops = new JComboBox<>();
    final JCheckBox routeMaster = new JCheckBox();
    private final transient Relation route;
    private final transient RoundTrip trip;
    private final transient List<Integer> turns;
    private final JTextArea firstTags;
    private final JTextArea secondTags;

    /**
     * Creates the questions.
     *
     * @param route the route
     * @param trip the same route as a round trip
     */
    RoundTripQuestions(Relation route, RoundTrip trip) {
        super(new GridBagLayout());
        this.route = route;
        this.trip = trip;
        this.turns = trip.turns();
        List<OsmPrimitive> all = trip.stops();
        turns.forEach(i -> stops.addItem((i + 1) + ". " + Questions.name(all.get(i))));
        stops.setSelectedIndex(turns.indexOf(trip.suggestedTurn()));
        routeMaster.setText(Questions.routeMasterText(route, PtV2Conversion.routeMasterOf(route)));
        routeMaster.setSelected(true);
        ButtonGroup group = new ButtonGroup();
        group.add(keep);
        group.add(split);

        Questions.addText(this, tr("This route is a round trip: it comes back to {0}, and its {1} stops are in the order in "
            + "which it passes them. It has stops on both sides of the road because it goes there and back.",
            Questions.name(all.get(0)), all.size()), 0);
        add(keep, GBC.eol().insets(0, 8, 0, 0));
        Questions.addText(this, tr("It only gets the tag public_transport:version=2, and the roles that go with it. This is "
            + "right if the passengers can stay on board where it turns."), 22);
        add(split, GBC.eol().insets(0, 6, 0, 0));
        add(stops, GBC.eol().insets(22, 2, 0, 2));
        firstTags = Questions.addText(this, tagsOf(true), 22);
        secondTags = Questions.addText(this, tagsOf(false), 22);
        add(routeMaster, GBC.eol().insets(22, 2, 0, 0));
        split.setEnabled(!turns.isEmpty());
        keep.addActionListener(e -> update());
        split.addActionListener(e -> update());
        stops.addActionListener(e -> update());
        update();
    }

    /** Returns the number of the stop where the route is to be split. */
    int turn() {
        return turns.get(stops.getSelectedIndex());
    }

    private void update() {
        stops.setEnabled(split.isSelected());
        routeMaster.setEnabled(split.isSelected());
        firstTags.setEnabled(split.isSelected());
        secondTags.setEnabled(split.isSelected());
        firstTags.setText(tagsOf(true));
        secondTags.setText(tagsOf(false));
    }

    /** Returns the tags that one of the two routes gets, one on each line. */
    private String tagsOf(boolean first) {
        Relation half = new Relation(route);
        if (!turns.isEmpty()) {
            trip.tags(turn(), first).forEach(half::put);
        }
        return Questions.tagsOf(half) + "\n";
    }
}
