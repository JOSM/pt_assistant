// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.wizard;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextArea;

import org.openstreetmap.josm.tools.GBC;

/** A page with things the mapper can add to JOSM or take away. What is ticked at first is what JOSM has now. */
class ChoicePage implements WizardPage {

    /**
     * Something that can be added to JOSM.
     *
     * @param label what it is called
     * @param description what it is good for
     * @param topics what it is of use for
     * @param present whether JOSM has it already
     * @param add adds it; null if it cannot be added
     * @param remove takes it away; null if the wizard does not do that
     */
    record Item(String label, String description, Set<Topic> topics, boolean present, Change add, Change remove) {
        /** Returns whether the mapper can choose here. */
        boolean canChange() {
            return present ? remove != null : add != null;
        }
    }

    private final String title;
    private final Map<Item, JCheckBox> boxes = new LinkedHashMap<>();
    private final Map<Item, JTextArea> descriptions = new LinkedHashMap<>();
    private final Set<Topic> topics;
    private final JPanel panel = new JPanel(new java.awt.GridBagLayout());

    /**
     * Creates the page.
     *
     * @param title its title
     * @param intro what it is about
     * @param items what can be chosen
     * @param topics what the mapper wants to map; it can change while the wizard is open
     * @param suggest whether to tick what JOSM does not have yet: only the first time, as the mapper may have left it
     *     out on purpose
     */
    ChoicePage(String title, String intro, List<Item> items, Set<Topic> topics, boolean suggest) {
        this.title = title;
        this.topics = topics;
        panel.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        panel.add(WizardDialog.text(intro), GBC.eol().fill(GBC.HORIZONTAL));
        for (Item item : items) {
            JCheckBox box = new JCheckBox(item.label(), item.present() || (suggest && item.canChange()));
            box.setEnabled(item.canChange());
            JTextArea description = WizardDialog.text(item.description());
            description.setBorder(BorderFactory.createEmptyBorder(0, 30, 6, 8));
            boxes.put(item, box);
            descriptions.put(item, description);
            panel.add(box, GBC.eol().insets(4, 2, 0, 0));
            panel.add(description, GBC.eol().fill(GBC.HORIZONTAL));
        }
        panel.add(new JPanel(), GBC.eol().fill(GBC.BOTH));
        topicsChanged();
    }

    /** Shows what is of use for the topics. */
    final void topicsChanged() {
        boxes.forEach((item, box) -> {
            box.setVisible(isOffered(item));
            descriptions.get(item).setVisible(isOffered(item));
        });
    }

    private boolean isOffered(Item item) {
        return item.present() || item.topics().stream().anyMatch(topics::contains);
    }

    /** Ticks or unticks the item with this label. */
    void select(String label, boolean selected) {
        boxes.forEach((item, box) -> {
            if (item.label().equals(label)) {
                box.setSelected(selected);
            }
        });
    }

    @Override
    public String getTitle() {
        return title;
    }

    @Override
    public JComponent getComponent() {
        return panel;
    }

    @Override
    public List<Change> getChanges() {
        List<Change> changes = new ArrayList<>();
        boxes.forEach((item, box) -> {
            if (isOffered(item) && item.canChange() && box.isSelected() != item.present()) {
                changes.add(item.present() ? item.remove() : item.add());
            }
        });
        return changes;
    }
}
