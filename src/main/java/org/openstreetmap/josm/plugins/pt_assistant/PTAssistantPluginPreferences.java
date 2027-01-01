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
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

import org.openstreetmap.josm.data.preferences.BooleanProperty;
import org.openstreetmap.josm.data.preferences.DoubleProperty;
import org.openstreetmap.josm.data.preferences.IntegerProperty;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.help.HelpUtil;
import org.openstreetmap.josm.gui.preferences.DefaultTabPreferenceSetting;
import org.openstreetmap.josm.gui.preferences.PreferenceTabbedPane;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.HelperJournal;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GpxQuestion;
import org.openstreetmap.josm.plugins.pt_assistant.gui.NonPTRoutesInLayer;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassServer;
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
    private final JCheckBox showGpxOfEditor;
    private final JCheckBox showWayTraversal;
    private final JSpinner labelMaxScaleSpinner;
    private final JComboBox<HelperJournal.Verbosity> helperExplains;
    private final JComboBox<GpxQuestion.Load> loadTrack;
    private final JComboBox<GpxQuestion.Show> showTrack;
    private final JComboBox<NonPTRoutesInLayer.Choice> nonPTRoutesInLayer;
    private final JCheckBox zoomOnGreen;
    private final JSpinner zoomOutSteps;
    private final JSpinner zoomOutSeconds;
    private final JComboBox<String> overpassServer;
    public static final BooleanProperty TRANSFER_DETAILS = new BooleanProperty("pt_assistant.transfer-details-action", false);
    public static final BooleanProperty NUMERICAL_OPTIONS = new BooleanProperty("pt_assistant.keep-options-numerical-in-mend-action", false);
    public static final BooleanProperty COMPARE_FROM_TAG = new BooleanProperty("pt_assistant.compare-name-from-tag", false);
    public static final BooleanProperty COMPARE_TO_TAG = new BooleanProperty("pt_assistant.compare-name-to-tag", false);
    /** Whether the check is left out that a route starts and ends at a stop_position, where a way ends: many need none. */
    public static final BooleanProperty CHECK_START_END = new BooleanProperty("pt_assistant.check-route-relation-start-end", true);
    public static final BooleanProperty ADD_MODE_OF_TRANSPORT = new BooleanProperty("pt_assistant.add-mode-of-transport-to-stop", false);
    public static final BooleanProperty SPLITWAY_1 = new BooleanProperty("pt_assistant.split-way-1", true);
    public static final BooleanProperty SPLITWAY_2 = new BooleanProperty("pt_assistant.split-way-2", false);
    /** Whether the routing helper shows its green choice close up first, and then zooms out. */
    public static final BooleanProperty ZOOM_ON_GREEN = new BooleanProperty("pt_assistant.routing-helper.zoom-on-green", true);
    /** The most steps the routing helper zooms out after the close-up. */
    public static final int MAX_ZOOM_OUT_STEPS = 3;
    /** How many steps the routing helper zooms out after the close-up, {@link #MAX_ZOOM_OUT_STEPS} at most. */
    public static final IntegerProperty ZOOM_OUT_STEPS = new IntegerProperty("pt_assistant.routing-helper.zoom-out-steps",
        MAX_ZOOM_OUT_STEPS);
    /** How long the routing helper waits between those steps, in seconds. */
    public static final DoubleProperty ZOOM_OUT_SECONDS = new DoubleProperty("pt_assistant.routing-helper.zoom-out-seconds", 1.0);

    /** Returns how many steps the routing helper zooms out: what is set, but no more than allowed. */
    public static int zoomOutSteps() {
        return Math.max(0, Math.min(MAX_ZOOM_OUT_STEPS, ZOOM_OUT_STEPS.get()));
    }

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
        showWayTraversal = new JCheckBox(tr("Show the way traversal panel above the map when a route is selected"));
        showGpxOfEditor = new JCheckBox(tr("Show the GPX track of the relation editor that has the focus, and hide the other tracks"));
        hideLabelsAboveScale = new JCheckBox(tr("Hide stop/route labels when zoomed out beyond map scale (m/px):"));
        labelMaxScaleSpinner = new JSpinner(new SpinnerNumberModel(0.7, 0.0, 1000.0, 0.1));
        hideLabelsAboveScale.addActionListener(e -> labelMaxScaleSpinner.setEnabled(hideLabelsAboveScale.isSelected()));
        zoomOnGreen = new JCheckBox(tr("Zoom in on the green way (1 or A) first, then zoom out:"));
        zoomOutSteps = new JSpinner(new SpinnerNumberModel(MAX_ZOOM_OUT_STEPS, 0, MAX_ZOOM_OUT_STEPS, 1));
        zoomOutSeconds = new JSpinner(new SpinnerNumberModel(1.0, 0.1, 10.0, 0.1));
        zoomOnGreen.setToolTipText(tr("The map stops zooming out as soon as you move or zoom it yourself."));
        zoomOnGreen.addActionListener(e -> {
            zoomOutSteps.setEnabled(zoomOnGreen.isSelected());
            zoomOutSeconds.setEnabled(zoomOnGreen.isSelected());
        });
        helperExplains = new JComboBox<>(HelperJournal.Verbosity.values());
        helperExplains.setToolTipText(tr("Brief: what the helper changed on its own, and why. Detailed: also why ways are offered or left out. Your own choices are not listed."));
        loadTrack = new JComboBox<>(GpxQuestion.Load.values());
        showTrack = new JComboBox<>(GpxQuestion.Show.values());
        nonPTRoutesInLayer = new JComboBox<>(NonPTRoutesInLayer.Choice.values());
        // CHECKSTYLE.ON: LineLength
        overpassServer = new JComboBox<>();
        overpassServer.setEditable(true);
        overpassServer.setToolTipText(tr("For the stops and routes that PT Assistant downloads itself. "
            + "Choose a server or type the URL of its API, such as {0}", "https://overpass-api.de/api/"));
    }

    /** The entry that stands for no server of our own. */
    private static String automatic() {
        return tr("Automatic: NextGIS if its plugin has a key, otherwise the server of JOSM");
    }

    @Override
    public void addGui(PreferenceTabbedPane gui) {
        JPanel mainPanel = new JPanel();
        mainPanel.setLayout(new BoxLayout(mainPanel, BoxLayout.Y_AXIS));
        mainPanel.setBorder(BorderFactory.createEmptyBorder(5, 20, 5, 5));

        markCheckBoxes();

        mainPanel.add(new JLabel("<html><b>"+tr("Validator:")+"</b></html>"), GBC.eol().fill(GBC.HORIZONTAL));
        mainPanel.add(downloadIncompleteMembers);
        mainPanel.add(includeNonPTRoutes);
        mainPanel.add(stopArea);
        mainPanel.add(compareNameWithFirstStop);
        mainPanel.add(compareNameWithLastStop);
        mainPanel.add(checkStartEndIsStopPosition);
        mainPanel.add(new JLabel("<html><br></html>"), GBC.eol().fill(GBC.HORIZONTAL));

        mainPanel.add(new JLabel("<html><b>"+tr("Move details to nodes next to highway/railway:")+"</b></html>"),
                GBC.eol().fill(GBC.HORIZONTAL));
        mainPanel.add(substitutePlatformRelation);
        mainPanel.add(transferDetails);
        mainPanel.add(platformWayDetailsTag);
        mainPanel.add(stopPositionNodeTag);
        mainPanel.add(modeOfTransportToStop);
        mainPanel.add(new JLabel("<html><br></html>"), GBC.eol().fill(GBC.HORIZONTAL));

        mainPanel.add(new JLabel("<html><b>"+tr("Routing Helper:")+"</b></html>"), GBC.eol().fill(GBC.HORIZONTAL));
        mainPanel.add(optionsForMendAction);
        JPanel explainPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        explainPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        explainPanel.add(new JLabel(tr("Explain what the routing helper does to the data, and why:") + " "));
        explainPanel.add(helperExplains);
        mainPanel.add(explainPanel);
        mainPanel.add(row(tr("When the GPX track of the GTFS shape is not loaded:"), loadTrack));
        mainPanel.add(row(tr("When the GPX track of the route is hidden:"), showTrack));
        JPanel zoomPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        zoomPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        zoomPanel.add(zoomOnGreen);
        zoomPanel.add(new JLabel(" "));
        zoomPanel.add(zoomOutSteps);
        // I18N: the sentence continues in the two controls: "Zoom out [n] steps, one every [n] seconds"
        zoomPanel.add(new JLabel(" " + tr("steps, one every") + " "));
        zoomPanel.add(zoomOutSeconds);
        // I18N: unit after the number of seconds between two zoom-out steps
        zoomPanel.add(new JLabel(" " + tr("seconds")));
        mainPanel.add(zoomPanel);
        mainPanel.add(new JLabel("<html><br></html>"), GBC.eol().fill(GBC.HORIZONTAL));

        mainPanel.add(new JLabel("<html><b>"+tr("Split way at start/end of route relations mapping mode:")+"</b></html>"),
                GBC.eol().fill(GBC.HORIZONTAL));
        mainPanel.add(splitWay1);
        mainPanel.add(splitWay2);
        mainPanel.add(new JLabel("<html><br></html>"), GBC.eol().fill(GBC.HORIZONTAL));

        mainPanel.add(new JLabel("<html><b>"+tr("Downloads:")+"</b></html>"), GBC.eol().fill(GBC.HORIZONTAL));
        JPanel serverPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        serverPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        serverPanel.add(new JLabel(tr("Overpass server:") + " "));
        serverPanel.add(overpassServer);
        mainPanel.add(serverPanel);
        mainPanel.add(new JLabel("<html><br></html>"), GBC.eol().fill(GBC.HORIZONTAL));

        mainPanel.add(new JLabel("<html><b>"+tr("Visualization:")+"</b></html>"), GBC.eol().fill(GBC.HORIZONTAL));
        JPanel labelScalePanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        labelScalePanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        labelScalePanel.add(hideLabelsAboveScale);
        labelScalePanel.add(labelMaxScaleSpinner);
        mainPanel.add(labelScalePanel);
        mainPanel.add(row(tr("When a bicycle, foot or horse route is selected or edited:"), nonPTRoutesInLayer));
        mainPanel.add(showGpxOfEditor);
        mainPanel.add(showWayTraversal);

        createPreferenceTabWithScrollPane(gui, mainPanel);
    }

    private static JPanel row(String label, JComboBox<?> box) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.add(new JLabel(label + " "));
        row.add(box);
        return row;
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
        GpxQuestion.LOAD.put((GpxQuestion.Load) this.loadTrack.getSelectedItem());
        GpxQuestion.SHOW.put((GpxQuestion.Show) this.showTrack.getSelectedItem());
        NonPTRoutesInLayer.choose((NonPTRoutesInLayer.Choice) this.nonPTRoutesInLayer.getSelectedItem());
        ZOOM_ON_GREEN.put(this.zoomOnGreen.isSelected());
        ZOOM_OUT_STEPS.put(((Number) this.zoomOutSteps.getValue()).intValue());
        ZOOM_OUT_SECONDS.put(((Number) this.zoomOutSeconds.getValue()).doubleValue());
        PTProperties.SUBSTITUTE_PLATFORMWAY_RELATION.put(this.substitutePlatformRelation.isSelected());
        PTProperties.TRANSFER_STOPPOSITION_TAG.put(this.stopPositionNodeTag.isSelected());
        PTProperties.TRANSFER_PLATFORMWAY_TAG.put(this.platformWayDetailsTag.isSelected());
        COMPARE_FROM_TAG.put(this.compareNameWithFirstStop.isSelected());
        COMPARE_TO_TAG.put(this.compareNameWithLastStop.isSelected());
        CHECK_START_END.put(this.checkStartEndIsStopPosition.isSelected());
        ADD_MODE_OF_TRANSPORT.put(this.modeOfTransportToStop.isSelected());
        SPLITWAY_1.put(this.splitWay1.isSelected());
        SPLITWAY_2.put(this.splitWay2.isSelected());
        PTProperties.SHOW_WAY_TRAVERSAL.put(this.showWayTraversal.isSelected());
        PTProperties.SHOW_GPX_OF_EDITOR.put(this.showGpxOfEditor.isSelected());
        PTProperties.HIDE_LABELS_ABOVE_SCALE.put(this.hideLabelsAboveScale.isSelected());
        PTProperties.LABEL_MAX_SCALE.put(((Number) this.labelMaxScaleSpinner.getValue()).doubleValue());
        String server = String.valueOf(overpassServer.getEditor().getItem()).trim();
        if (!OverpassServer.choose(server.equals(automatic()) ? "" : server)) {
            new Notification(tr("''{0}'' is not the URL of an Overpass server. PT Assistant keeps using {1}.", server,
                OverpassServer.name())).setIcon(JOptionPane.WARNING_MESSAGE).show();
        }

        return false;
    }

    private void markCheckBoxes() {
        overpassServer.removeAllItems();
        overpassServer.addItem(automatic());
        OverpassServer.known().forEach(overpassServer::addItem);
        overpassServer.setSelectedItem(OverpassServer.chosen().isEmpty() ? automatic() : OverpassServer.chosen());
        downloadIncompleteMembers.setSelected(PTProperties.DOWNLOAD_INCOMPLETE.get());
        includeNonPTRoutes.setSelected(PTProperties.INCLUDE_NON_PT_ROUTES.get());

        stopArea.setSelected(PTProperties.STOP_AREA_TESTS.get());

        transferDetails.setSelected(TRANSFER_DETAILS.get());

        optionsForMendAction.setSelected(NUMERICAL_OPTIONS.get());

        helperExplains.setSelectedItem(HelperJournal.LEVEL.get());
        loadTrack.setSelectedItem(GpxQuestion.LOAD.get());
        showTrack.setSelectedItem(GpxQuestion.SHOW.get());
        nonPTRoutesInLayer.setSelectedItem(NonPTRoutesInLayer.setting());
        zoomOnGreen.setSelected(ZOOM_ON_GREEN.get());
        zoomOutSteps.setValue(zoomOutSteps());
        zoomOutSeconds.setValue(ZOOM_OUT_SECONDS.get());
        zoomOutSteps.setEnabled(zoomOnGreen.isSelected());
        zoomOutSeconds.setEnabled(zoomOnGreen.isSelected());

        substitutePlatformRelation.setSelected(PTProperties.SUBSTITUTE_PLATFORMWAY_RELATION.get());

        stopPositionNodeTag.setSelected(PTProperties.TRANSFER_STOPPOSITION_TAG.get());

        platformWayDetailsTag.setSelected(PTProperties.TRANSFER_PLATFORMWAY_TAG.get());

        compareNameWithFirstStop.setSelected(COMPARE_FROM_TAG.get());

        compareNameWithLastStop.setSelected(COMPARE_TO_TAG.get());

        checkStartEndIsStopPosition.setSelected(CHECK_START_END.get());

        modeOfTransportToStop.setSelected(ADD_MODE_OF_TRANSPORT.get());

        splitWay1.setSelected(SPLITWAY_1.get());

        splitWay2.setSelected(SPLITWAY_2.get());

        showWayTraversal.setSelected(PTProperties.SHOW_WAY_TRAVERSAL.get());
        showGpxOfEditor.setSelected(PTProperties.SHOW_GPX_OF_EDITOR.get());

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
