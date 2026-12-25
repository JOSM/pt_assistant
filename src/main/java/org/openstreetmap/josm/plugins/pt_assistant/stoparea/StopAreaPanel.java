// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Font;
import java.awt.GridBagLayout;
import java.util.ArrayList;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTextArea;

import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardDialog;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardPage;
import org.openstreetmap.josm.tools.GBC;

/** Asks which stop_area relations the mapper wants, and proposes the map style that goes with them. */
public final class StopAreaPanel extends JPanel {
    private static final long serialVersionUID = 1L;

    private final JRadioButton none = new JRadioButton(tr("None"));
    private final JRadioButton unclear = new JRadioButton(tr("Only where a stop position and a platform could be paired "
        + "wrongly by distance"));
    private final JRadioButton all = new JRadioButton(tr("For all stops:"));
    private final JRadioButton separate = new JRadioButton(tr("two separate ones, one for each direction of travel"));
    private final JCheckBox group = new JCheckBox(tr("and a third one that contains them, and other stops of the same "
        + "name around the corner"));
    private final JRadioButton together = new JRadioButton(tr("a single one with the stop positions and platforms of both "
        + "directions"));
    private final JCheckBox applyStyle = new JCheckBox("", true);
    private final JTextArea styleReason = WizardDialog.text("");

    /**
     * Creates the panel.
     *
     * @param intro the first lines
     * @param chosen what was chosen before; null if nothing was
     */
    public StopAreaPanel(String intro, StopAreaStyle chosen) {
        super(new GridBagLayout());
        setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        text(intro);
        text(tr("A stop_area relation holds the stop position and the platform of a stop, with the shelter, benches and "
            + "waste baskets that are mapped there. Many mappers do without them."));
        JLabel question = new JLabel(tr("Which stop areas do you want?"));
        question.setFont(question.getFont().deriveFont(Font.BOLD));
        add(question, GBC.eol().insets(8, 8, 0, 2));
        ButtonGroup which = new ButtonGroup();
        List.of(none, unclear, all).forEach(which::add);
        ButtonGroup how = new ButtonGroup();
        List.of(separate, together).forEach(how::add);
        add(none, GBC.eol().insets(8, 0, 0, 0));
        add(unclear, GBC.eol().insets(8, 0, 0, 0));
        add(all, GBC.eol().insets(8, 0, 0, 0));
        add(separate, GBC.eol().insets(30, 0, 0, 0));
        add(group, GBC.eol().insets(52, 0, 0, 0));
        add(together, GBC.eol().insets(30, 0, 0, 0));
        text(tr("They are made for the stops of the routes that you add or update from GTFS, and for the ones you select "
            + "with ''{0}'' in the menu Public Transport. You are asked about members that are not certain.",
            tr("Create stop areas")));
        JLabel map = new JLabel(tr("Map style"));
        map.setFont(map.getFont().deriveFont(Font.BOLD));
        add(map, GBC.eol().insets(8, 8, 0, 2));
        add(applyStyle, GBC.eol().insets(8, 0, 0, 0));
        add(styleReason, GBC.eol().insets(22, 0, 0, 0).fill(GBC.HORIZONTAL));
        add(new JPanel(), GBC.eol().fill(GBC.BOTH));
        List.of(none, unclear, all, separate, group, together).forEach(b -> b.addActionListener(e -> update()));
        show(chosen == null ? StopAreaStyle.NONE : chosen);
    }

    private void text(String text) {
        add(WizardDialog.text(text), GBC.eol().fill(GBC.HORIZONTAL));
    }

    private void show(StopAreaStyle style) {
        none.setSelected(style == StopAreaStyle.NONE);
        unclear.setSelected(style == StopAreaStyle.WHERE_UNCLEAR);
        all.setSelected(style.isForAllStops());
        together.setSelected(style == StopAreaStyle.TOGETHER);
        separate.setSelected(style != StopAreaStyle.TOGETHER);
        group.setSelected(style == StopAreaStyle.GROUPED);
        update();
    }

    private void update() {
        separate.setEnabled(all.isSelected());
        together.setEnabled(all.isSelected());
        group.setEnabled(all.isSelected() && separate.isSelected());
        MapStyleProposal proposal = MapStyleProposal.of(chosen());
        applyStyle.setVisible(proposal != MapStyleProposal.KEEP);
        if (proposal == MapStyleProposal.KEEP) {
            styleReason.setText(tr("The map styles that are on go well with this choice."));
        } else {
            applyStyle.setText(proposal.change().text());
            styleReason.setText(proposal.reason());
        }
        revalidate();
    }

    /** Returns what is chosen. */
    public StopAreaStyle chosen() {
        if (none.isSelected()) {
            return StopAreaStyle.NONE;
        }
        if (unclear.isSelected()) {
            return StopAreaStyle.WHERE_UNCLEAR;
        }
        return together.isSelected() ? StopAreaStyle.TOGETHER
            : group.isSelected() ? StopAreaStyle.GROUPED : StopAreaStyle.PER_DIRECTION;
    }

    /** Returns the change of the map styles, if the mapper agrees with it. */
    public List<WizardPage.Change> styleChanges() {
        MapStyleProposal proposal = MapStyleProposal.of(chosen());
        List<WizardPage.Change> out = new ArrayList<>();
        if (proposal != MapStyleProposal.KEEP && applyStyle.isSelected()) {
            out.add(proposal.change());
        }
        return out;
    }
}
