// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Component;
import java.awt.FlowLayout;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

import org.openstreetmap.josm.data.preferences.BooleanProperty;
import org.openstreetmap.josm.gui.help.HelpUtil;
import org.openstreetmap.josm.gui.preferences.DefaultTabPreferenceSetting;
import org.openstreetmap.josm.gui.preferences.PreferenceTabbedPane;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.HelperJournal;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.tools.GBC;

/**
 * PT assistant plugin preferences.
 */
public class PTAssistantPluginPreferences extends DefaultTabPreferenceSetting {
    private final JCheckBox downloadIncompleteMembers;
    private final JCheckBox includeNonPTRoutes;
    private final JCheckBox stopArea;
    private final JCheckBox transferDetails;
    private final JCheckBox optionsForMendAction;
    private final JCheckBox substitutePlatformRelation;
    private final JCheckBox stopPositionNodeTag;
    private final JCheckBox platformWayDetailsTag;
    private final JCheckBox compareNameWithFirstStop;
    private final JCheckBox compareNameWithLastStop;
    private final JCheckBox checkStartEndIsStopPosition;
    private final JCheckBox modeOfTransportToStop;
    private final JCheckBox splitWay1;
    private final JCheckBox splitWay2;
    private final JCheckBox hideLabelsAboveScale;
    private final JSpinner labelMaxScaleSpinner;
    private final JComboBox<HelperJournal.Verbosity> helperExplains;
    public static final BooleanProperty TRANSFER_DETAILS = new BooleanProperty("pt_assistant.transfer-details-action", false);
    public static final BooleanProperty NUMERICAL_OPTIONS = new BooleanProperty("pt_assistant.keep-options-numerical-in-mend-action", false);
    public static final BooleanProperty COMPARE_FROM_TAG = new BooleanProperty("pt_assistant.compare-name-from-tag", false);
    public static final BooleanProperty COMPARE_TO_TAG = new BooleanProperty("pt_assistant.compare-name-to-tag", false);
    public static final BooleanProperty CHECK_START_END = new BooleanProperty("pt_assistant.check-route-relation-start-end", false);
    public static final BooleanProperty ADD_MODE_OF_TRANSPORT = new BooleanProperty("pt_assistant.add-mode-of-transport-to-stop", false);
    public static final BooleanProperty SPLITWAY_1 = new BooleanProperty("pt_assistant.split-way-1", true);
    public static final BooleanProperty SPLITWAY_2 = new BooleanProperty("pt_assistant.split-way-2", false);

    public PTAssistantPluginPreferences() {
        super("bus", tr("PTAssistantPlugin settings"),
                tr("Here you can change some preferences of PTAssistant functions"));

        // CHECKSTYLE.OFF: LineLength
        downloadIncompleteMembers = new JCheckBox(tr("Download incomplete route relation members"));
        includeNonPTRoutes = new JCheckBox(tr("Include bicycle, foot, and horse routes"));
        downloadIncompleteMembers.setToolTipText(tr("Incomplete route relations will be downloaded on validation start, but may not be available for validation until the next validation run."));
        stopArea = new JCheckBox(tr("Include stop_area tests"));
        transferDetails = new JCheckBox(tr("Remove public_transport=platform from platform ways"));
        optionsForMendAction = new JCheckBox(tr("Use 1/2/3/4 instead of A/B/C/D for selecting which way to follow"));
        substitutePlatformRelation = new JCheckBox(tr("Replace platform way in the route relations by node representing the stop"));
        stopPositionNodeTag = new JCheckBox(tr("Transfer details from stop_position nodes to node representing the stop"));
        platformWayDetailsTag = new JCheckBox(tr("Transfer details from platform way to node representing the stop (leave tactile_paving and wheelchair on the platform way)"));
        compareNameWithFirstStop = new JCheckBox(tr("Don’t compare name of first stop with from tag in route relation"));
        compareNameWithLastStop = new JCheckBox(tr("Don’t compare name of last stop with to tag in route relation"));
        checkStartEndIsStopPosition = new JCheckBox(tr("Don’t check whether route relation starts and ends on stop_position node"));
        modeOfTransportToStop = new JCheckBox(tr("Don’t add public_transport=platform and mode of transport to node representing the stop (suffice with highway=bus_stop or railway=tram_stop)"));
        splitWay1 = new JCheckBox(tr("Add public_transport=stop_position + mode of transport on these nodes"));
        splitWay2 = new JCheckBox(tr("Always split ways, even if they are not at the end of the itinerary"));
        hideLabelsAboveScale = new JCheckBox(tr("Hide stop/route labels when zoomed out beyond map scale (m/px):"));
        labelMaxScaleSpinner = new JSpinner(new SpinnerNumberModel(0.7, 0.0, 1000.0, 0.1));
        hideLabelsAboveScale.addActionListener(e -> labelMaxScaleSpinner.setEnabled(hideLabelsAboveScale.isSelected()));
        helperExplains = new JComboBox<>(HelperJournal.Verbosity.values());
        helperExplains.setToolTipText(tr("Brief: what the helper changed on its own, and why. Detailed: also why ways are offered or left out. Your own choices are not listed."));
        // CHECKSTYLE.ON: LineLength
    }

    @Override
    public void addGui(PreferenceTabbedPane gui) {
        JPanel mainPanel = new JPanel();
        mainPanel.setLayout(new BoxLayout(mainPanel, BoxLayout.Y_AXIS));
        mainPanel.setBorder(BorderFactory.createEmptyBorder(5, 20, 5, 5));

        markCheckBoxes();

        mainPanel.add(new JLabel("<html><b>"+tr("Validator :")+"</b></html>"), GBC.eol().fill(GBC.HORIZONTAL));
        mainPanel.add(downloadIncompleteMembers);
        mainPanel.add(includeNonPTRoutes);
        mainPanel.add(stopArea);
        mainPanel.add(compareNameWithFirstStop);
        mainPanel.add(compareNameWithLastStop);
        mainPanel.add(checkStartEndIsStopPosition);
        mainPanel.add(new JLabel("<html><br></html>"), GBC.eol().fill(GBC.HORIZONTAL));

        mainPanel.add(new JLabel("<html><b>"+tr("Move details to nodes next to highway/railway :")+"</b></html>"),
                GBC.eol().fill(GBC.HORIZONTAL));
        mainPanel.add(substitutePlatformRelation);
        mainPanel.add(transferDetails);
        mainPanel.add(platformWayDetailsTag);
        mainPanel.add(stopPositionNodeTag);
        mainPanel.add(modeOfTransportToStop);
        mainPanel.add(new JLabel("<html><br></html>"), GBC.eol().fill(GBC.HORIZONTAL));

        mainPanel.add(new JLabel("<html><b>"+tr("Routing Assistant :")+"</b></html>"), GBC.eol().fill(GBC.HORIZONTAL));
        mainPanel.add(optionsForMendAction);
        JPanel explainPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        explainPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        explainPanel.add(new JLabel(tr("Explain what the routing helper does to the data, and why:") + " "));
        explainPanel.add(helperExplains);
        mainPanel.add(explainPanel);
        mainPanel.add(new JLabel("<html><br></html>"), GBC.eol().fill(GBC.HORIZONTAL));

        mainPanel.add(new JLabel("<html><b>"+tr("Split way at start/end of route relations mapping mode :")+"</b></html>"),
                GBC.eol().fill(GBC.HORIZONTAL));
        mainPanel.add(splitWay1);
        mainPanel.add(splitWay2);
        mainPanel.add(new JLabel("<html><br></html>"), GBC.eol().fill(GBC.HORIZONTAL));

        mainPanel.add(new JLabel("<html><b>"+tr("Visualization :")+"</b></html>"), GBC.eol().fill(GBC.HORIZONTAL));
        JPanel labelScalePanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        labelScalePanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        labelScalePanel.add(hideLabelsAboveScale);
        labelScalePanel.add(labelMaxScaleSpinner);
        mainPanel.add(labelScalePanel);

        createPreferenceTabWithScrollPane(gui, mainPanel);
    }

    /**
     * Action to be performed when the OK button is pressed.
     * Saves the checkbox state in properties.
     */
    @Override
    public boolean ok() {
        PTProperties.DOWNLOAD_INCOMPLETE.put(this.downloadIncompleteMembers.isSelected());
        PTProperties.INCLUDE_NON_PT_ROUTES.put(this.includeNonPTRoutes.isSelected());
        PTProperties.STOP_AREA_TESTS.put(this.stopArea.isSelected());
        TRANSFER_DETAILS.put(this.transferDetails.isSelected());
        NUMERICAL_OPTIONS.put(this.optionsForMendAction.isSelected());
        HelperJournal.LEVEL.put((HelperJournal.Verbosity) this.helperExplains.getSelectedItem());
        PTProperties.SUBSTITUTE_PLATFORMWAY_RELATION.put(this.substitutePlatformRelation.isSelected());
        PTProperties.TRANSFER_STOPPOSITION_TAG.put(this.stopPositionNodeTag.isSelected());
        PTProperties.TRANSFER_PLATFORMWAY_TAG.put(this.platformWayDetailsTag.isSelected());
        COMPARE_FROM_TAG.put(this.compareNameWithFirstStop.isSelected());
        COMPARE_TO_TAG.put(this.compareNameWithLastStop.isSelected());
        CHECK_START_END.put(this.checkStartEndIsStopPosition.isSelected());
        ADD_MODE_OF_TRANSPORT.put(this.modeOfTransportToStop.isSelected());
        SPLITWAY_1.put(this.splitWay1.isSelected());
        SPLITWAY_2.put(this.splitWay2.isSelected());
        PTProperties.HIDE_LABELS_ABOVE_SCALE.put(this.hideLabelsAboveScale.isSelected());
        PTProperties.LABEL_MAX_SCALE.put(((Number) this.labelMaxScaleSpinner.getValue()).doubleValue());

        return false;
    }

    private void markCheckBoxes() {
        downloadIncompleteMembers.setSelected(PTProperties.DOWNLOAD_INCOMPLETE.get());
        includeNonPTRoutes.setSelected(PTProperties.INCLUDE_NON_PT_ROUTES.get());

        stopArea.setSelected(PTProperties.STOP_AREA_TESTS.get());

        transferDetails.setSelected(TRANSFER_DETAILS.get());

        optionsForMendAction.setSelected(NUMERICAL_OPTIONS.get());

        helperExplains.setSelectedItem(HelperJournal.LEVEL.get());

        substitutePlatformRelation.setSelected(PTProperties.SUBSTITUTE_PLATFORMWAY_RELATION.get());

        stopPositionNodeTag.setSelected(PTProperties.TRANSFER_STOPPOSITION_TAG.get());

        platformWayDetailsTag.setSelected(PTProperties.TRANSFER_PLATFORMWAY_TAG.get());

        compareNameWithFirstStop.setSelected(COMPARE_FROM_TAG.get());

        compareNameWithLastStop.setSelected(COMPARE_TO_TAG.get());

        checkStartEndIsStopPosition.setSelected(CHECK_START_END.get());

        modeOfTransportToStop.setSelected(ADD_MODE_OF_TRANSPORT.get());

        splitWay1.setSelected(SPLITWAY_1.get());

        splitWay2.setSelected(SPLITWAY_2.get());

        boolean hideLabels = PTProperties.HIDE_LABELS_ABOVE_SCALE.get();
        hideLabelsAboveScale.setSelected(hideLabels);
        labelMaxScaleSpinner.setValue(PTProperties.LABEL_MAX_SCALE.get());
        labelMaxScaleSpinner.setEnabled(hideLabels);
    }

    @Override
    public String getHelpContext() {
        return HelpUtil.ht("/Plugin/PT_Assistant");
    }
}
