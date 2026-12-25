// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.wizard;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.GridBagLayout;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

import org.openstreetmap.josm.data.preferences.BooleanProperty;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.properties.TagEditHelper;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.GBC;

/** The settings that matter most to start with. The others are in the preferences. */
class SettingsPage implements WizardPage {

    private static final int SUGGESTED_RECENT_TAGS = 12;
    /** JOSM's own setting: the first of these tags that an object has goes in brackets behind its name on the map. */
    private static final String BEHIND_NAME = "mappaint.nameComplementOrder";
    // JOSM looks for null in the list, which that of List.of does not allow
    private static final List<String> BEHIND_NAME_DEFAULT = Arrays.asList("capacity");

    private final JPanel panel = new JPanel(new GridBagLayout());
    private final Map<BooleanProperty, JCheckBox> boxes = new LinkedHashMap<>();
    private final JSpinner recentTags;
    private final JCheckBox platformOnMap;

    /**
     * Creates the page.
     *
     * @param suggest whether to suggest more recent tags than JOSM shows by default, and platform numbers on the map
     */
    SettingsPage(boolean suggest) {
        int now = TagEditHelper.PROPERTY_RECENT_TAGS_NUMBER.get();
        recentTags = new JSpinner(new SpinnerNumberModel(suggest ? Math.max(now, SUGGESTED_RECENT_TAGS) : now, 0,
            Math.max(now, TagEditHelper.MAX_LRU_TAGS_NUMBER), 1));
        panel.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        panel.add(WizardDialog.text(tr("These and more settings are also in the preferences of PT Assistant.")),
            GBC.eol().fill(GBC.HORIZONTAL));
        heading(tr("Adding tags"));
        JPanel row = new JPanel();
        row.add(new JLabel(tr("Recently added tags to show when adding a tag:")));
        row.add(recentTags);
        panel.add(row, GBC.eol());
        heading(tr("Map"));
        platformOnMap = new JCheckBox(tr("Show the platform number (local_ref) behind the name of stops"),
            suggest || isPlatformOnMap());
        panel.add(platformOnMap, GBC.eol().insets(8, 0, 0, 0));
        heading(tr("Validator"));
        add(PTProperties.INCLUDE_NON_PT_ROUTES, tr("Include bicycle, foot, and horse routes"));
        add(PTProperties.DOWNLOAD_INCOMPLETE, tr("Download incomplete route relation members"));
        add(PTProperties.STOP_AREA_TESTS, tr("Include stop_area tests"));
        heading(tr("Routing helper"));
        add(PTAssistantPluginPreferences.NUMERICAL_OPTIONS,
            tr("Use 1/2/3/4 instead of A/B/C/D for selecting which way to follow"));
        add(PTAssistantPluginPreferences.ZOOM_ON_GREEN, tr("Zoom in on the way it proposes first, then zoom out"));
        panel.add(new JPanel(), GBC.eol().fill(GBC.BOTH));
    }

    private static List<String> behindName() {
        return Config.getPref().getList(BEHIND_NAME, BEHIND_NAME_DEFAULT);
    }

    static boolean isPlatformOnMap() {
        return behindName().contains("local_ref");
    }

    private static void showPlatformOnMap(boolean on) {
        List<String> tags = new ArrayList<>(behindName());
        tags.remove("local_ref");
        if (on) {
            tags.add(0, "local_ref");
        }
        Config.getPref().putList(BEHIND_NAME, tags.equals(BEHIND_NAME_DEFAULT) ? null : tags);
        if (MainApplication.getMap() != null) {
            MainApplication.getMap().mapView.repaint();
        }
    }

    void selectPlatformOnMap(boolean on) {
        platformOnMap.setSelected(on);
    }

    private void heading(String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(java.awt.Font.BOLD));
        panel.add(label, GBC.eol().insets(8, 8, 0, 2));
    }

    private void add(BooleanProperty property, String label) {
        JCheckBox box = new JCheckBox(label, property.get());
        boxes.put(property, box);
        panel.add(box, GBC.eol().insets(8, 0, 0, 0));
    }

    /** Ticks or unticks a setting. */
    void select(BooleanProperty property, boolean selected) {
        boxes.get(property).setSelected(selected);
    }

    @Override
    public String getTitle() {
        return tr("Settings");
    }

    @Override
    public JComponent getComponent() {
        return panel;
    }

    @Override
    public List<Change> getChanges() {
        List<Change> changes = new ArrayList<>();
        int tags = ((Number) recentTags.getValue()).intValue();
        if (tags != TagEditHelper.PROPERTY_RECENT_TAGS_NUMBER.get()) {
            changes.add(new Change(tr("Recently added tags to show: {0} instead of {1}", tags,
                TagEditHelper.PROPERTY_RECENT_TAGS_NUMBER.get()),
                () -> TagEditHelper.PROPERTY_RECENT_TAGS_NUMBER.put(tags)));
        }
        boolean platform = platformOnMap.isSelected();
        if (platform != isPlatformOnMap()) {
            changes.add(new Change(platform ? tr("Turn on: {0}", platformOnMap.getText())
                : tr("Turn off: {0}", platformOnMap.getText()), () -> showPlatformOnMap(platform)));
        }
        boxes.forEach((property, box) -> {
            boolean on = box.isSelected();
            if (on != property.get()) {
                changes.add(new Change(on ? tr("Turn on: {0}", box.getText()) : tr("Turn off: {0}", box.getText()),
                    () -> property.put(on)));
            }
        });
        return changes;
    }
}
