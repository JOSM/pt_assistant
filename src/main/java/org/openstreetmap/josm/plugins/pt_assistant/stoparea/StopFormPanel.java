// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Component;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import javax.swing.DefaultListCellRenderer;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;

import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.widgets.JosmTextField;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardDialog;
import org.openstreetmap.josm.tools.GBC;

/** The form for one stop. */
final class StopFormPanel extends JPanel {
    private static final long serialVersionUID = 1L;

    private final transient StopForm form;
    private final Map<String, JosmTextField> texts = new LinkedHashMap<>();
    private final Map<String, JComboBox<String>> details = new LinkedHashMap<>();
    private final Map<String, JCheckBox> modes = new LinkedHashMap<>();
    private final JCheckBox version2 = new JCheckBox(tr("Add public_transport=platform, the tag of PTv2"));
    private final JCheckBox position = new JCheckBox(tr("Add a stop position on the road"));
    private final JCheckBox area = new JCheckBox();

    /**
     * Creates the form.
     *
     * @param form the stop
     */
    StopFormPanel(StopForm form) {
        super(new GridBagLayout());
        this.form = form;
        StopForm.Values values = form.values();
        add(WizardDialog.text(describe()), GBC.eol().fill(GBC.HORIZONTAL));
        for (String key : StopForm.TEXTS) {
            JosmTextField field = new JosmTextField(values.tags().getOrDefault(key, ""), 28);
            texts.put(key, field);
            JLabel label = new JLabel(label(key));
            label.setLabelFor(field);
            field.setToolTipText(key);
            add(label, GBC.std().insets(8, 2, 8, 2));
            add(field, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 2, 8, 2));
        }

        JPanel vehicles = new JPanel(new GridLayout(0, 3));
        for (String mode : StopForm.MODES) {
            JCheckBox box = new JCheckBox(label(mode), values.modes().contains(mode));
            box.setToolTipText(mode + "=yes");
            box.addActionListener(e -> update());
            modes.put(mode, box);
            vehicles.add(box);
        }
        add(new JLabel(tr("Vehicles")), GBC.std().insets(8, 10, 8, 0).anchor(GBC.NORTHWEST));
        add(vehicles, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 6, 8, 0));

        if (form.platform() == null) {
            add(WizardDialog.text(tr("This is only a stop position. Shelters, benches and the like are details of a platform.")),
                GBC.eol().fill(GBC.HORIZONTAL));
        } else {
            JPanel grid = new JPanel(new GridLayout(0, 2, 12, 3));
            for (String key : form.details()) {
                JPanel cell = new JPanel(new GridLayout(1, 2, 4, 0));
                JComboBox<String> choice = choice(key, values.tags().get(key));
                details.put(key, choice);
                JLabel label = new JLabel(label(key));
                label.setLabelFor(choice);
                cell.add(label);
                cell.add(choice);
                grid.add(cell);
            }
            add(new JLabel(tr("Details")), GBC.std().insets(8, 12, 8, 0).anchor(GBC.NORTHWEST));
            add(grid, GBC.eol().fill(GBC.HORIZONTAL).insets(4, 8, 8, 4));
        }

        version2.setSelected(values.version2());
        position.setSelected(values.position());
        if (form.lacksVersion2()) {
            add(version2, GBC.eol().insets(4, 4, 0, 0));
        }
        if (form.platform() != null) {
            add(position, GBC.eol().insets(4, 0, 0, 0));
        }
        if (form.missingArea() != null) {
            area.setText(tr("Make what you chose for this area: {0}", form.missingArea().describe()));
            area.setToolTipText(tr("What is around the stop is downloaded first."));
            area.setSelected(true);
            add(area, GBC.eol().insets(4, 0, 0, 0));
        }
        update();
    }

    private void update() {
        boolean possible = form.canAddPosition(chosenModes());
        position.setVisible(possible);
    }

    private String describe() {
        String objects = form.objects().stream().map(StopFormPanel::describe).collect(Collectors.joining("\n"));
        return form.isNew() ? tr("This will be a new stop.") + "\n" + objects : objects;
    }

    private static String describe(OsmPrimitive p) {
        String name = p.getDisplayName(DefaultNameFormatter.getInstance());
        return StopUtils.isStopPosition(p) ? tr("Stop position: {0}", name)
            : p.isTagged() ? tr("Platform: {0}", name) : name;
    }

    private static JComboBox<String> choice(String key, String value) {
        Set<String> values = new LinkedHashSet<>(List.of("", "yes", "no"));
        if ("wheelchair".equals(key)) {
            values.add("limited");
        }
        if (value != null) {
            values.add(value);
        }
        JComboBox<String> box = new JComboBox<>(values.toArray(String[]::new));
        box.setSelectedItem(value == null ? "" : value);
        box.setToolTipText(key);
        box.setRenderer(new DefaultListCellRenderer() {
            private static final long serialVersionUID = 1L;

            @Override
            public Component getListCellRendererComponent(JList<?> list, Object item, int index, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list, answer(String.valueOf(item)), index, selected, focus);
            }
        });
        return box;
    }

    private static String answer(String value) {
        return switch (value) {
            case "" -> tr("not known");
            case "yes" -> tr("yes");
            case "no" -> tr("no");
            case "limited" -> tr("limited");
            default -> value;
        };
    }

    private static String label(String key) {
        return switch (key) {
            case "name" -> tr("Name");
            case "name:en" -> tr("Name in English");
            case "local_ref" -> tr("Platform or bay");
            case "operator" -> tr("Operator");
            case "network" -> tr("Network");
            case "bus" -> tr("Bus");
            case "trolleybus" -> tr("Trolleybus");
            case "coach" -> tr("Coach");
            case "share_taxi" -> tr("Share taxi");
            case "tram" -> tr("Tram");
            case "light_rail" -> tr("Light rail");
            case "subway" -> tr("Subway");
            case "train" -> tr("Train");
            case "ferry" -> tr("Ferry");
            case "shelter" -> tr("Shelter");
            case "bench" -> tr("Bench");
            case "bin" -> tr("Waste basket");
            case "lit" -> tr("Lit");
            case "tactile_paving" -> tr("Tactile paving");
            case "covered" -> tr("Covered");
            case "wheelchair" -> tr("Wheelchair");
            case "area" -> tr("Area");
            default -> key;
        };
    }

    private Set<String> chosenModes() {
        return modes.entrySet().stream().filter(e -> e.getValue().isSelected()).map(Map.Entry::getKey)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** Returns what is in the form. */
    StopForm.Values values() {
        Map<String, String> tags = new LinkedHashMap<>();
        texts.forEach((key, field) -> tags.put(key, field.getText().trim()));
        details.forEach((key, box) -> tags.put(key, (String) box.getSelectedItem()));
        tags.values().removeIf(String::isEmpty);
        return new StopForm.Values(tags, chosenModes(), version2.isSelected(), position.isVisible() && position.isSelected());
    }

    /** Returns whether a stop_area is to be made. */
    boolean wantsArea() {
        return form.missingArea() != null && area.isSelected();
    }
}
