// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.GridBagLayout;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;

import org.openstreetmap.josm.tools.GBC;

/** The choices for {@link RouteNames}, with an example. */
class RouteNamesPanel extends JPanel {
    /** In the order of the texts below. */
    private static final List<RouteNames.NameTag> NAME_TAGS = List.of(RouteNames.NameTag.values());
    private static final List<RouteNames.Layout> LAYOUTS = List.of(RouteNames.Layout.values());


    private static final long serialVersionUID = 1L;

    private final JComboBox<String> nameTag = new JComboBox<>(new String[] {
        tr("write the name that follows from the other tags"), tr("leave as it is; new routes get none"),
        tr("remove if it only repeats other tags; new routes get none"),
        tr("the same, and write the name that follows from the other tags in note")});
    private final JComboBox<String> layout = new JComboBox<>(new String[] {
        tr("vehicle and number: Bus 5: ..."), tr("operator and number: Operator - 5 - ...")});
    private final JComboBox<String> separator = new JComboBox<>(RouteNames.SEPARATORS.toArray(new String[0]));
    private final JCheckBox via = new JCheckBox(tr("Add a via tag to routes that differ only on the way"));
    private final JCheckBox alwaysShown = new JCheckBox(tr("Show this name in JOSM also for routes that have a name tag"));
    private final JLabel example = new JLabel(" ");
    private final String operator;

    /**
     * Creates the panel.
     *
     * @param names what is chosen at first
     * @param operator the operator for the example
     * @param changed gets every new choice
     */
    RouteNamesPanel(RouteNames names, String operator, Consumer<RouteNames> changed) {
        super(new GridBagLayout());
        this.operator = operator.isEmpty() ? tr("Operator") : operator;
        nameTag.setSelectedIndex(NAME_TAGS.indexOf(names.nameTag()));
        layout.setSelectedIndex(LAYOUTS.indexOf(names.layout()));
        separator.setSelectedItem(names.separator());
        via.setSelected(names.via());
        via.setToolTipText(tr("The stop that the most lines call at, of the stops that only this route has. A via tag that "
            + "is there already stays as it is."));
        alwaysShown.setSelected(names.alwaysShown());
        example.putClientProperty("html.disable", true);
        add(new JLabel(tr("The name tag of routes:")), GBC.std().insets(4, 4, 8, 4));
        add(nameTag, GBC.eol().insets(0, 4, 4, 4));
        add(new JLabel(tr("The name starts with:")), GBC.std().insets(4, 4, 8, 4));
        add(layout, GBC.eol().insets(0, 4, 4, 4));
        add(new JLabel(tr("Between the termini:")), GBC.std().insets(4, 4, 8, 4));
        add(separator, GBC.eol().insets(0, 4, 4, 4));
        add(new JLabel(tr("Example:")), GBC.std().insets(4, 4, 8, 8));
        add(example, GBC.eol().insets(0, 4, 4, 8));
        add(via, GBC.eol().insets(0, 2, 4, 2));
        add(alwaysShown, GBC.eol().insets(0, 2, 4, 2));
        Runnable update = () -> {
            showExample();
            changed.accept(get());
        };
        nameTag.addActionListener(e -> update.run());
        layout.addActionListener(e -> update.run());
        separator.addActionListener(e -> update.run());
        via.addActionListener(e -> update.run());
        alwaysShown.addActionListener(e -> update.run());
        showExample();
    }

    private void showExample() {
        example.setText(get().compose(Map.of("route", "bus", "operator", operator, "ref", "5", "from", tr("Station"),
            "via", tr("Hospital"), "to", tr("Market"))));
    }

    /** Returns what is chosen. */
    RouteNames get() {
        return new RouteNames(NAME_TAGS.get(nameTag.getSelectedIndex()),
            LAYOUTS.get(layout.getSelectedIndex()), (String) separator.getSelectedItem(), via.isSelected(),
            alwaysShown.isSelected());
    }
}
