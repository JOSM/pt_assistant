// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.RowFilter;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableRowSorter;
import javax.swing.text.JTextComponent;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameConverter.CityOmission;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameConverter.ConversionTrace;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameConverter.Rule;
import org.openstreetmap.josm.gui.widgets.VerticallyScrollablePanel;
import org.openstreetmap.josm.tools.GBC;

/**
 * Interactive editor for {@link GtfsOperatorProfile} name conversion rules, city omissions,
 * and operator metadata, with a live tester bar and instant save to JOSM's user profile directory.
 */
public class GtfsProfileEditorDialog extends JDialog {

    /** The choices of the line prefix field, in the order of its labels. */
    private static final List<LinePrefixes.Style> LINE_PREFIX_STYLES = List.of(LinePrefixes.Style.values());
    /** The choices of the stop members field, in the order of its labels. */
    private static final List<GtfsOperatorProfile.StopMembers> STOP_MEMBERS = List.of(
        GtfsOperatorProfile.StopMembers.PLATFORMS, GtfsOperatorProfile.StopMembers.BOTH,
        GtfsOperatorProfile.StopMembers.STOP_POSITIONS);
    /** The choices of the stop update target field, in the order of its labels. */
    private static final List<GtfsOperatorProfile.StopUpdateTarget> STOP_UPDATE_TARGETS =
        List.of(GtfsOperatorProfile.StopUpdateTarget.values());

    private final GtfsOperatorProfile initialProfile;
    private final RuleTableModel ruleTableModel;
    private final CityTableModel cityTableModel;

    private final JComboBox<String> testerInput;
    private final JLabel testerResultLabel = new JLabel(" ");
    private final JLabel testerTraceLabel = new JLabel(" ");

    private final JTextField ruleFilterField = new JTextField(24);
    private JTable ruleTable;
    private TableRowSorter<RuleTableModel> ruleSorter;

    private JTable cityTable;
    private final JTextField leaveCityRegexField;
    private final JTextField keepZonesField;
    private final JTextField keepSubstringsField;
    private final JCheckBox platformToLocalRefBox;
    private final JCheckBox platformFromMappedBox;
    private final JTextField platformWordsField;

    private final AgencyTableModel agencyTableModel;
    private JTable agencyTable;

    private final JTextField idField;
    private final JTextField nameField;
    private final JTextField autoPrefixField;
    private final JTextField operatorTagField;
    private final JTextField operatorRefKeyField;
    private final JTextField stopOperatorNameKeyField;
    private final JTextField disappearedFixmeField;
    private final JComboBox<String> drivingSideField;
    private final JComboBox<String> stopMembersField;
    private final JCheckBox endStopRolesBox;
    private final JCheckBox busStopTagOnlyBox;
    private final JTextField lineAbbreviationField;
    private final JComboBox<String> linePrefixStyleField;
    private final JComboBox<String> stopUpdateTargetField;
    private final JSpinner temporaryMaxDaysField;
    private final RouteNamesPanel routeNamesPanel;
    private final FeedTagsPanel feedTagsPanel;
    private final JCheckBox openingHoursBox;
    private final JCheckBox shorterOpeningHoursBox;
    private final JTextField stopRefKeysField;
    private final JTextField stopRefPatternField;
    private final JTextField stopRefReplacementField;
    private final JTextField lineIdRegexField;
    private final JTextField networkMapField;
    private final JTextField stopTagsToRemoveField;

    private boolean savedOrReset;
    private String selectedProfileId;

    /**
     * Creates the editor.
     *
     * @param owner the window it belongs to
     * @param profile the profile to edit; it need not be saved yet
     * @param sampleStopNames stop names to try the rules on
     * @param feedAgencies the names of the agencies of the feed in use, by agency_id
     */
    public GtfsProfileEditorDialog(Window owner, GtfsOperatorProfile profile, List<String> sampleStopNames,
            Map<String, String> feedAgencies) {
        super(owner, tr("Edit GTFS Operator Profile: {0}", profile.getName()), ModalityType.APPLICATION_MODAL);
        this.initialProfile = profile;
        this.selectedProfileId = profile.getId();

        this.ruleTableModel = new RuleTableModel(profile.getNameConverter().getRules());
        this.cityTableModel = new CityTableModel(profile.getNameConverter().getCityOmissions());
        this.agencyTableModel = new AgencyTableModel(profile.getAgencies(), feedAgencies);

        List<String> samples = new ArrayList<>();
        if (sampleStopNames != null) {
            sampleStopNames.stream().filter(s -> s != null && !s.isBlank()).distinct().limit(100).forEach(samples::add);
        }
        if (samples.isEmpty()) {
            samples.add("Antwerpen E. Claesstr.");
        }
        this.testerInput = new JComboBox<>(samples.toArray(new String[0]));
        this.testerInput.setEditable(true);

        this.leaveCityRegexField = new JTextField(profile.getNameConverter().getLeaveCityNameRegex(), 40);
        this.keepZonesField = new JTextField(
            profile.getNameConverter().getKeepCityZones().stream().sorted().collect(Collectors.joining(", ")), 30);
        this.keepSubstringsField = new JTextField(
            String.join(", ", profile.getNameConverter().getKeepCitySubstrings()), 30);

        this.idField = new JTextField(profile.getId(), 25);
        this.nameField = new JTextField(profile.getName(), 30);
        this.autoPrefixField = new JTextField(profile.getAutoDetectRouteIdPrefix(), 25);
        this.operatorTagField = new JTextField(profile.getOperatorTag(), 25);
        this.operatorRefKeyField = new JTextField(profile.getOperatorRefKey(), 25);
        PlatformInName platform = profile.getPlatformInName();
        this.platformToLocalRefBox = new JCheckBox(tr("Put the platform number in local_ref, not in the name"),
            platform.toLocalRef());
        this.platformToLocalRefBox.setToolTipText(tr("\"Oostende Station perron 4\" becomes name=Oostende Station and "
            + "local_ref=4, and the operator''s stop name keeps it whole. Off: the name stays as the rules make it. "
            + "Stops already mapped either way are left so."));
        this.platformFromMappedBox = new JCheckBox(mappedPlatformsText(profile.getStopOperatorNameKey()), platform.mappedToo());
        this.platformFromMappedBox.setToolTipText(tr("The stop changes then propose to take the number out of the names of "
            + "stops that are mapped already. Otherwise those stay as they are."));
        this.platformFromMappedBox.setEnabled(platform.toLocalRef());
        this.platformWordsField = new JTextField(String.join(", ", platform.words()), 40);
        this.platformWordsField.setToolTipText(tr("The words before a platform number in the stop names, "
            + "abbreviations too (perron, perr., p.), comma-separated"));
        this.stopOperatorNameKeyField = new JTextField(profile.getConfiguredStopOperatorNameKey(), 25);
        this.stopOperatorNameKeyField.setToolTipText(tr("The key that holds the operator''s stop name where it differs "
            + "from name. Leave empty to derive it from the operator ref key: ref:X gives name:X."));
        this.disappearedFixmeField = new JTextField(profile.getConfiguredDisappearedFixme(), 40);
        this.disappearedFixmeField.setToolTipText(tr("The fixme put on a stop that the GTFS feed no longer has, for a "
            + "mapper to check whether it is still there. A stop that has it is not listed again. Leave empty for: {0}",
            profile.withDisappearedFixme("").getDisappearedFixme()));
        this.drivingSideField = new JComboBox<>(new String[] {tr("right-hand traffic"), tr("left-hand traffic")});
        this.drivingSideField.setSelectedIndex(profile.isLeftHandTraffic() ? 1 : 0);
        this.drivingSideField.setToolTipText(tr("Which side of the road vehicles drive on; the PT route editor "
            + "draws stops on that side of the ways"));
        this.stopMembersField = new JComboBox<>(new String[] {tr("platforms only"),
            tr("stop_position and platform"), tr("stop_positions only")});
        this.stopMembersField.setSelectedIndex(STOP_MEMBERS.indexOf(profile.getStopMembers()));
        this.stopMembersField.setToolTipText(tr("Which stops a route relation that is created from GTFS lists. Routes "
            + "that exist already keep the members they have. A platform and a stop_position listed next to each "
            + "other count as one stop."));
        this.endStopRolesBox = new JCheckBox(tr("Use the roles _entry_only and _exit_only"), profile.hasEndStopRoles());
        this.lineAbbreviationField = new JTextField(profile.getLinePrefixes().abbreviation());
        this.lineAbbreviationField.setToolTipText(tr("What mappers put before the line numbers of this operator, such as UL "
            + "in UL806. For a feed with several agencies, each can have its own in the tab with the agencies."));
        this.linePrefixStyleField = new JComboBox<>(LinePrefixes.Style.texts().toArray(new String[0]));
        this.linePrefixStyleField.setSelectedIndex(LINE_PREFIX_STYLES.indexOf(profile.getLinePrefixes().style()));
        this.linePrefixStyleField.setToolTipText("<html><body width='400'>" + LinePrefixes.Style.help() + "</body></html>");
        this.busStopTagOnlyBox = new JCheckBox(busStopTagOnlyText(), profile.hasBusStopTagOnly());
        this.busStopTagOnlyBox.setToolTipText(GtfsFeedSetup.busStopTagHelp());
        this.endStopRolesBox.setToolTipText(GtfsFeedSetup.endStopRolesHelp());
        this.stopUpdateTargetField = new JComboBox<>(STOP_UPDATE_TARGETS.stream()
            .map(GtfsProfileEditorDialog::stopUpdateTargetLabel).toArray(String[]::new));
        this.stopUpdateTargetField.setSelectedIndex(STOP_UPDATE_TARGETS.indexOf(profile.getStopUpdateTarget()));
        this.stopUpdateTargetField.setToolTipText(tr("Which OSM stop objects are checked and updated for name, "
            + "route_ref and ref changes. Normally stop_position nodes do not carry these tags, unless no platforms "
            + "are mapped next to the road."));
        GtfsOperatorProfile.ScheduleOptions schedule = profile.getScheduleOptions();
        this.temporaryMaxDaysField = new JSpinner(new SpinnerNumberModel(schedule.temporaryMaxDays(), 0, 3650, 1));
        this.temporaryMaxDaysField.setToolTipText(tr("A trip pattern that runs for no more than this many days, from "
            + "its first to its last date, counts as temporary, as a deviation for roadworks or an event does. One "
            + "that runs on the first or on the last date of the feed does not: the feed cuts its time short. "
            + "0: none counts as temporary."));
        this.openingHoursBox = new JCheckBox(tr("opening_hours on the routes"), schedule.openingHours());
        this.openingHoursBox.setToolTipText(tr("Put the opening_hours that the schedule gives on a route that is "
            + "created or updated"));
        this.shorterOpeningHoursBox = new JCheckBox(tr("when each shorter trip pattern runs"),
            schedule.shorterVariantOpeningHours());
        this.shorterOpeningHoursBox.setToolTipText(tr("Say when each of the shorter trip patterns that a route stands "
            + "for runs, in the tags that note them"));
        this.routeNamesPanel = new RouteNamesPanel(profile.getRouteNames(),
            profile.getOperatorTags().stream().findFirst().orElse(""), names -> { });
        this.stopRefKeysField = new JTextField(String.join(", ", profile.getConfiguredStopRefKeys()), 40);
        GtfsStopRefRule refRule = profile.getStopRefRule();
        this.stopRefPatternField = new JTextField(refRule == null ? "" : refRule.getPattern(), 25);
        this.stopRefPatternField.setToolTipText(tr("A regular expression for the whole stop_id, with the part that OSM "
            + "has as reference in parentheses. Empty: the reference is the stop_code, or the digits at the end of the stop_id."));
        this.stopRefReplacementField = new JTextField(refRule == null ? "" : refRule.getReplacement(), 12);
        this.stopRefReplacementField.setToolTipText(tr("The reference in OSM; $1 stands for the part in parentheses"));
        this.lineIdRegexField = new JTextField(profile.getLineIdRegex(), 35);
        this.networkMapField = new JTextField(
            profile.getNetworkByLinePrefix().entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining(", ")),
            40
        );
        this.feedTagsPanel = new FeedTagsPanel(profile.getFeedTags(), tags -> { });
        this.stopTagsToRemoveField = new JTextField(String.join(", ", profile.getStopTagsToRemove()), 40);

        setLayout(new BorderLayout(8, 8));
        setPreferredSize(new Dimension(960, 620));

        add(buildTesterPanel(), BorderLayout.NORTH);
        add(buildTabs(), BorderLayout.CENTER);
        add(buildBottomBar(), BorderLayout.SOUTH);

        ruleTableModel.addTableModelListener(e -> updateLiveTest());
        cityTableModel.addTableModelListener(e -> updateLiveTest());
        addDocListener(leaveCityRegexField, this::updateLiveTest);
        addDocListener(keepZonesField, this::updateLiveTest);
        addDocListener(keepSubstringsField, this::updateLiveTest);
        addDocListener(platformWordsField, this::updateLiveTest);
        platformToLocalRefBox.addActionListener(e -> {
            platformFromMappedBox.setEnabled(platformToLocalRefBox.isSelected());
            updateLiveTest();
        });

        updateLiveTest();
        pack();
        setLocationRelativeTo(owner);
    }

    public boolean isSavedOrReset() {
        return savedOrReset;
    }

    public String getSelectedProfileId() {
        return selectedProfileId;
    }

    private JPanel buildTesterPanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createEmptyBorder(8, 8, 0, 8),
            BorderFactory.createTitledBorder(tr("Live Stop Name Tester"))
        ));

        panel.add(new JLabel(tr("Raw GTFS stop name:")), GBC.std().insets(4, 4, 6, 4));
        panel.add(testerInput, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Converted OSM name:")), GBC.std().insets(4, 2, 6, 2));
        panel.add(testerResultLabel, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 2, 4, 2));

        panel.add(new JLabel(tr("Matched rules:")), GBC.std().insets(4, 2, 6, 4));
        testerTraceLabel.setForeground(Color.DARK_GRAY);
        panel.add(testerTraceLabel, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 2, 4, 4));

        testerInput.addActionListener(e -> updateLiveTest());
        if (testerInput.getEditor().getEditorComponent() instanceof JTextComponent tc) {
            addDocListener(tc, this::updateLiveTest);
        }
        return panel;
    }

    private JTabbedPane buildTabs() {
        JTabbedPane tabs = new JTabbedPane();
        tabs.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
        tabs.addTab(tr("Name Rules ({0})", ruleTableModel.getRowCount()), buildRulesTab());
        tabs.addTab(tr("City names"), buildCitiesTab());
        tabs.addTab(tr("Operator Metadata"), scrolling(buildMetadataTab()));
        JPanel routeNamesTab = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 8, 8));
        routeNamesTab.add(routeNamesPanel);
        tabs.addTab(tr("Route Names"), scrolling(routeNamesTab));
        JPanel feedTagsTab = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 8, 8));
        feedTagsPanel.setToolTipText("<html><p width=400>" + FeedTagsPanel.introduction() + "</p></html>");
        feedTagsTab.add(feedTagsPanel);
        tabs.addTab(tr("GTFS tags"), scrolling(feedTagsTab));
        if (agencyTableModel.getRowCount() > 1 || !initialProfile.getAgencies().isEmpty()) {
            tabs.addTab(tr("Agencies ({0})", agencyTableModel.getRowCount()), buildAgenciesTab());
        }
        return tabs;
    }

    /** Returns a form as wide as the window, with a scrollbar if the window is not high enough for it. */
    private static JScrollPane scrolling(JPanel form) {
        VerticallyScrollablePanel view = new VerticallyScrollablePanel(new BorderLayout());
        view.add(form, BorderLayout.NORTH);
        JScrollPane pane = view.getVerticalScrollPane();
        pane.setBorder(BorderFactory.createEmptyBorder());
        pane.getVerticalScrollBar().setUnitIncrement(16);
        return pane;
    }

    private JPanel buildRulesTab() {
        JPanel panel = new JPanel(new BorderLayout(6, 6));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        topBar.add(new JLabel(tr("Filter rules:")));
        topBar.add(ruleFilterField);
        JPanel platformBar = new JPanel(new GridBagLayout());
        platformBar.add(platformToLocalRefBox, GBC.eol().insets(0, 0, 4, 2));
        platformBar.add(platformFromMappedBox, GBC.eol().insets(16, 0, 4, 2));
        platformBar.add(new JLabel(tr("Platform words:")), GBC.std().insets(4, 0, 6, 4));
        platformBar.add(platformWordsField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 0, 4, 4));
        JPanel north = new JPanel(new BorderLayout());
        north.add(platformBar, BorderLayout.NORTH);
        north.add(topBar, BorderLayout.SOUTH);
        panel.add(north, BorderLayout.NORTH);

        ruleTable = new JTable(ruleTableModel);
        ruleTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        ruleSorter = new TableRowSorter<>(ruleTableModel);
        ruleTable.setRowSorter(ruleSorter);
        ruleTable.getColumnModel().getColumn(0).setMaxWidth(65);
        ruleTable.getColumnModel().getColumn(1).setMaxWidth(55);
        ruleTable.getColumnModel().getColumn(2).setMaxWidth(55);
        ruleTable.getColumnModel().getColumn(3).setMaxWidth(85);
        panel.add(new JScrollPane(ruleTable), BorderLayout.CENTER);

        addDocListener(ruleFilterField, () -> {
            String q = ruleFilterField.getText().trim();
            if (q.isEmpty()) {
                ruleSorter.setRowFilter(null);
            } else {
                ruleSorter.setRowFilter(RowFilter.regexFilter("(?i)" + Pattern.quote(q), 4, 5));
            }
        });

        JPanel btnBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        JButton addBtn = new JButton(tr("Add Rule"));
        addBtn.addActionListener(e -> {
            int row = ruleTableModel.addRule(new EditableRule(500, false, false, false, "", ""));
            int viewRow = ruleTable.convertRowIndexToView(row);
            if (viewRow >= 0) {
                ruleTable.setRowSelectionInterval(viewRow, viewRow);
                ruleTable.scrollRectToVisible(ruleTable.getCellRect(viewRow, 4, true));
            }
        });
        JButton deleteBtn = new JButton(tr("Delete"));
        deleteBtn.addActionListener(e -> {
            int viewRow = ruleTable.getSelectedRow();
            if (viewRow >= 0) {
                ruleTableModel.removeRule(ruleTable.convertRowIndexToModel(viewRow));
            }
        });
        JButton upBtn = new JButton(tr("Move Up"));
        upBtn.addActionListener(e -> moveSelectedRule(-1));
        JButton downBtn = new JButton(tr("Move Down"));
        downBtn.addActionListener(e -> moveSelectedRule(1));

        btnBar.add(addBtn);
        btnBar.add(deleteBtn);
        btnBar.add(upBtn);
        btnBar.add(downBtn);
        panel.add(btnBar, BorderLayout.SOUTH);
        return panel;
    }

    private void moveSelectedRule(int delta) {
        int viewRow = ruleTable.getSelectedRow();
        if (viewRow < 0) {
            return;
        }
        int modelRow = ruleTable.convertRowIndexToModel(viewRow);
        int target = modelRow + delta;
        if (target < 0 || target >= ruleTableModel.getRowCount()) {
            return;
        }
        ruleTableModel.swap(modelRow, target);
        int newView = ruleTable.convertRowIndexToView(target);
        if (newView >= 0) {
            ruleTable.setRowSelectionInterval(newView, newView);
        }
    }

    private JPanel buildCitiesTab() {
        cityTable = new JTable(cityTableModel);
        cityTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        JPanel btnBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        JButton addBtn = new JButton(tr("Add City"));
        addBtn.addActionListener(e -> {
            int row = cityTableModel.addCity("", "");
            cityTable.setRowSelectionInterval(row, row);
            cityTable.scrollRectToVisible(cityTable.getCellRect(row, 0, true));
        });
        JButton delBtn = new JButton(tr("Delete"));
        delBtn.addActionListener(e -> {
            int row = cityTable.getSelectedRow();
            if (row >= 0) {
                cityTableModel.removeCity(row);
            }
        });
        btnBar.add(addBtn);
        btnBar.add(delBtn);
        JPanel cities = new JPanel(new BorderLayout(6, 6));
        cities.add(new JScrollPane(cityTable), BorderLayout.CENTER);
        cities.add(btnBar, BorderLayout.SOUTH);

        JPanel exceptions = new JPanel(new GridBagLayout());
        exceptions.setBorder(BorderFactory.createTitledBorder(tr("Exceptions: stops that keep the name of the city")));
        addException(exceptions, tr("If the stop name contains (comma-separated):"), keepSubstringsField);
        addException(exceptions, tr("In these fare zones (comma-separated):"), keepZonesField);
        addException(exceptions, tr("If the stop name matches this regex:"), leaveCityRegexField);

        JPanel panel = new JPanel(new BorderLayout(6, 6));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        panel.add(new JLabel("<html>" + tr("Leaves the name of a city out of the stop names. With the city Stockholm, "
            + "''Stockholm Slussen'' becomes ''Slussen''; ''Stockholmsvägen'' stays as it is.")
            + "<br>" + tr("Write only the name: no space behind it, and no regex. "
            + "What you write instead does need a space at the end.") + "</html>"), BorderLayout.NORTH);
        panel.add(cities, BorderLayout.CENTER);
        panel.add(exceptions, BorderLayout.SOUTH);
        return panel;
    }

    private static void addException(JPanel to, String label, JTextField field) {
        to.add(new JLabel(label), GBC.std().insets(4, 4, 6, 4));
        to.add(field, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));
    }

    private JPanel buildAgenciesTab() {
        JPanel panel = new JPanel(new BorderLayout(6, 6));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        panel.add(new JLabel("<html>" + tr("The routes of each agency get its operator and its reference key; a stop "
            + "where several agencies call gets the reference key of each.")
            + "<br>" + tr("An empty cell stands for what the tab ''Operator Metadata'' has.") + "</html>"), BorderLayout.NORTH);
        agencyTable = new JTable(agencyTableModel);
        agencyTable.getColumnModel().getColumn(0).setMaxWidth(140);
        panel.add(new JScrollPane(agencyTable), BorderLayout.CENTER);
        JButton fill = new JButton(tr("Fill empty cells from the names"));
        fill.addActionListener(e -> {
            stopEditing();
            agencyTableModel.fill(GtfsOperatorProfile.AgencyTags::proposedFor);
        });
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        buttons.add(fill);
        panel.add(buttons, BorderLayout.SOUTH);
        return panel;
    }

    private JPanel buildMetadataTab() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        panel.add(new JLabel(tr("Profile ID:")), GBC.std().insets(4, 4, 8, 4));
        panel.add(idField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Display name:")), GBC.std().insets(4, 4, 8, 4));
        panel.add(nameField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Auto-detect route_id prefix:")), GBC.std().insets(4, 4, 8, 4));
        panel.add(autoPrefixField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("OSM operator tag:")), GBC.std().insets(4, 4, 8, 4));
        panel.add(operatorTagField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("OSM operator ref key (e.g. ref:De_Lijn):")), GBC.std().insets(4, 4, 8, 4));
        panel.add(operatorRefKeyField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("OSM operator stop name key (e.g. name:De_Lijn):")), GBC.std().insets(4, 4, 8, 4));
        panel.add(stopOperatorNameKeyField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Fixme for a stop no longer in the feed:")), GBC.std().insets(4, 4, 8, 4));
        panel.add(disappearedFixmeField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Driving side:")), GBC.std().insets(4, 4, 8, 4));
        panel.add(drivingSideField, GBC.eol().insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Stops in a new route:")), GBC.std().insets(4, 4, 8, 4));
        panel.add(stopMembersField, GBC.eol().insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Abbreviation before line numbers (e.g. UL):")), GBC.std().insets(4, 4, 8, 4));
        panel.add(lineAbbreviationField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Lines in route_ref:")), GBC.std().insets(4, 4, 8, 4));
        panel.add(linePrefixStyleField, GBC.eol().insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("New bus stops:")), GBC.std().insets(4, 4, 8, 4));
        panel.add(busStopTagOnlyBox, GBC.eol().insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("First and last stop of a route:")), GBC.std().insets(4, 4, 8, 4));
        panel.add(endStopRolesBox, GBC.eol().insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Stop tags to update:")), GBC.std().insets(4, 4, 8, 4));
        panel.add(stopUpdateTargetField, GBC.eol().insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Temporary after at most (days):")), GBC.std().insets(4, 4, 8, 4));
        panel.add(temporaryMaxDaysField, GBC.eol().insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Opening hours:")), GBC.std().insets(4, 4, 8, 4));
        JPanel hoursRow = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0));
        hoursRow.add(openingHoursBox);
        hoursRow.add(shorterOpeningHoursBox);
        panel.add(hoursRow, GBC.eol().insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Stop ref keys (comma-separated):")), GBC.std().insets(4, 4, 8, 4));
        panel.add(stopRefKeysField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Stop ref from stop_id (regex, replacement):")), GBC.std().insets(4, 4, 8, 4));
        JPanel refRuleRow = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0));
        refRuleRow.add(stopRefPatternField);
        refRuleRow.add(new JLabel(" → "));
        refRuleRow.add(stopRefReplacementField);
        panel.add(refRuleRow, GBC.eol().insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Line ID regex:")), GBC.std().insets(4, 4, 8, 4));
        panel.add(lineIdRegexField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Network by line prefix (e.g. 1=DLAn, 2=DLOV):")), GBC.std().insets(4, 4, 8, 4));
        panel.add(networkMapField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JLabel(tr("Stop tags to remove when modifying a stop (comma-separated, * matches any text):")),
            GBC.std().insets(4, 4, 8, 4));
        panel.add(stopTagsToRemoveField, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 4, 4));

        panel.add(new JPanel(), GBC.eol().fill(GBC.BOTH));
        return panel;
    }

    private JPanel buildBottomBar() {
        JPanel bottom = new JPanel(new BorderLayout(6, 6));
        bottom.setBorder(BorderFactory.createEmptyBorder(0, 8, 8, 8));

        JPanel leftBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        JButton resetBtn = new JButton(tr("Reset to Built-in Default"));
        resetBtn.setEnabled(GtfsOperatorProfile.hasUserOverride(initialProfile.getId()));
        resetBtn.addActionListener(e -> resetProfile());
        JButton exportBtn = new JButton(tr("Export JSON..."));
        exportBtn.setToolTipText(tr("Save this profile as a file, to share it with other mappers"));
        exportBtn.addActionListener(e -> exportJson());
        JButton importBtn = new JButton(tr("Import JSON..."));
        importBtn.setToolTipText(tr("Use a profile that another mapper exported, so that a community works with the "
            + "same rules"));
        importBtn.addActionListener(e -> importJson());
        leftBtns.add(resetBtn);
        leftBtns.add(exportBtn);
        leftBtns.add(importBtn);

        JPanel rightBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        JButton saveBtn = new JButton(tr("Save"));
        saveBtn.addActionListener(e -> saveProfile());
        JButton cancelBtn = new JButton(tr("Cancel"));
        cancelBtn.addActionListener(e -> dispose());
        rightBtns.add(saveBtn);
        rightBtns.add(cancelBtn);

        bottom.add(leftBtns, BorderLayout.WEST);
        bottom.add(rightBtns, BorderLayout.EAST);
        return bottom;
    }

    private void updateLiveTest() {
        Object item = testerInput.getEditor().getItem();
        String raw = item == null ? "" : item.toString();
        try {
            GtfsNameConverter converter = buildConverter();
            ConversionTrace trace = converter.convertWithTrace(raw, "");
            testerResultLabel.setForeground(new Color(22, 101, 52));
            PlatformInName.Split split = platformSetting().toLocalRef()
                ? platformSetting().split(trace.getResult()) : null;
            testerResultLabel.setText(split == null ? trace.getResult()
                : tr("{0}   (local_ref={1})", split.name(), split.platform()));
            testerTraceLabel.setForeground(Color.DARK_GRAY);
            testerTraceLabel.setText(trace.getMatchedSteps().isEmpty()
                ? tr("(no rules modified this name)")
                : String.join(" | ", trace.getMatchedSteps()));
        } catch (PatternSyntaxException ex) {
            testerResultLabel.setForeground(Color.RED);
            testerResultLabel.setText(tr("Invalid regex: {0}", ex.getDescription()));
            testerTraceLabel.setText(ex.getPattern());
        }
    }

    /** Returns what the choice for the stops that are mapped already does. */
    static String mappedPlatformsText(String operatorNameKey) {
        return operatorNameKey.isEmpty() ? tr("Also for the stops that are mapped with the number in their name")
            : tr("Also for the stops that are mapped with the number in their name, and put the whole name in {0}", operatorNameKey);
    }

    private PlatformInName platformSetting() {
        return new PlatformInName(platformToLocalRefBox.isSelected(), platformFromMappedBox.isSelected(),
            splitCsv(platformWordsField.getText()));
    }

    private GtfsNameConverter buildConverter() {
        List<Rule> rules = new ArrayList<>();
        for (EditableRule er : ruleTableModel.rows) {
            rules.add(new Rule(er.priority, er.isFinal, er.regex, er.caseInsensitive, er.pattern, er.replacement));
        }
        String leaveRegex = leaveCityRegexField.getText().trim();
        Pattern leavePattern = leaveRegex.isEmpty() ? null
            : Pattern.compile(leaveRegex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        Set<String> keepZones = new HashSet<>(splitCsv(keepZonesField.getText()));
        List<String> keepSubs = splitCsv(keepSubstringsField.getText());
        List<CityOmission> omissions = new ArrayList<>();
        for (EditableCity ec : cityTableModel.rows) {
            if (!ec.city.isEmpty()) {
                omissions.add(new CityOmission(ec.city, ec.replacement));
            }
        }
        return new GtfsNameConverter(rules, leavePattern, keepZones, keepSubs, omissions);
    }

    private GtfsOperatorProfile buildProfile() {
        stopEditing();
        GtfsNameConverter converter = buildConverter();
        String lineRegex = lineIdRegexField.getText().trim();
        Pattern linePattern = lineRegex.isEmpty() ? null : Pattern.compile(lineRegex);

        Map<String, String> networkMap = new LinkedHashMap<>();
        for (String entry : splitCsv(networkMapField.getText())) {
            int eq = entry.indexOf('=');
            if (eq > 0 && eq < entry.length() - 1) {
                networkMap.put(entry.substring(0, eq).trim(), entry.substring(eq + 1).trim());
            }
        }

        return new GtfsOperatorProfile(
            idField.getText().trim(),
            nameField.getText().trim(),
            autoPrefixField.getText().trim(),
            operatorTagField.getText().trim(),
            operatorRefKeyField.getText().trim(),
            splitCsv(stopRefKeysField.getText()),
            linePattern,
            networkMap,
            converter,
            initialProfile.getStopMatchDistanceMeters(),
            initialProfile.getStopRouteRefKey(),
            initialProfile.getStopDefaultTags(),
            initialProfile.getExcludeRouteRefRegexes(),
            initialProfile.getNetworkDisplayNames(),
            splitCsv(stopTagsToRemoveField.getText())
        ).withLeftHandTraffic(drivingSideField.getSelectedIndex() == 1)
            .withStopMembers(STOP_MEMBERS.get(stopMembersField.getSelectedIndex()))
            .withEndStopRoles(endStopRolesBox.isSelected())
            .withBusStopTagOnly(busStopTagOnlyBox.isSelected())
            .withLinePrefixes(new LinePrefixes(lineAbbreviationField.getText(),
                LINE_PREFIX_STYLES.get(linePrefixStyleField.getSelectedIndex())))
            .withStopUpdateTarget(STOP_UPDATE_TARGETS.get(stopUpdateTargetField.getSelectedIndex()))
            .withStopOperatorNameKey(stopOperatorNameKeyField.getText())
            .withDisappearedFixme(disappearedFixmeField.getText())
            .withPlatformInName(platformSetting())
            .withStopRefRule(GtfsStopRefRule.of(stopRefPatternField.getText(), stopRefReplacementField.getText()))
            .withScheduleOptions(new GtfsOperatorProfile.ScheduleOptions(
                ((Number) temporaryMaxDaysField.getValue()).intValue(),
                openingHoursBox.isSelected(), shorterOpeningHoursBox.isSelected()))
            .withAgencies(agencyTableModel.agencies())
            .withRouteNames(routeNamesPanel.get())
            .withFeedTags(feedTagsPanel.get());
    }

    private void saveProfile() {
        try {
            GtfsOperatorProfile built = buildProfile();
            if (built.getId().isEmpty()) {
                JOptionPane.showMessageDialog(this,
                    tr("Profile ID cannot be empty."),
                    tr("Profile Save Error"), JOptionPane.WARNING_MESSAGE);
                return;
            }
            String oldId = initialProfile.getId();
            if (!built.getId().equals(oldId)) {
                boolean exists = GtfsOperatorProfile.loadAllProfiles().stream()
                    .anyMatch(p -> p.getId().equals(built.getId()));
                if (exists) {
                    int confirm = JOptionPane.showConfirmDialog(this,
                        tr("A profile with ID ''{0}'' already exists. Overwrite it?", built.getId()),
                        tr("Overwrite Profile?"), JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                    if (confirm != JOptionPane.YES_OPTION) {
                        return;
                    }
                }
            }
            GtfsOperatorProfile.saveToUserDirectory(built);
            if (!built.getId().equals(oldId) && !oldId.isEmpty()) {
                GtfsOperatorProfile.deleteUserOverride(oldId);
            }
            selectedProfileId = built.getId();
            savedOrReset = true;
            dispose();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                tr("Could not save profile:\n{0}", ex.getMessage()),
                tr("Profile Save Error"), JOptionPane.ERROR_MESSAGE);
        }
    }

    private void exportJson() {
        try {
            GtfsOperatorProfile built = buildProfile();
            JFileChooser chooser = new JFileChooser();
            chooser.setSelectedFile(new File(built.getId() + ".json"));
            chooser.setFileFilter(new FileNameExtensionFilter(tr("JSON files (*.json)"), "json"));
            if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
                Files.writeString(chooser.getSelectedFile().toPath(), built.toJsonString() + "\n", StandardCharsets.UTF_8);
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                tr("Could not export profile:\n{0}", ex.getMessage()),
                tr("Export Error"), JOptionPane.ERROR_MESSAGE);
        }
    }

    private void importJson() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter(tr("JSON files (*.json)"), "json"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        try {
            GtfsOperatorProfile imported = GtfsOperatorProfile.readProfileFile(chooser.getSelectedFile().toPath());
            boolean exists = GtfsOperatorProfile.loadAllProfiles().stream()
                .anyMatch(p -> p.getId().equals(imported.getId()));
            String question = exists
                ? tr("Replace the profile ''{0}'' with the imported ''{1}''? Your own edits of it are lost; "
                    + "\"Reset to Built-in Default\" brings back the built-in one.", imported.getId(), imported.getName())
                : tr("Add the imported profile ''{0}'' ({1})?", imported.getName(), imported.getId());
            if (JOptionPane.showConfirmDialog(this, question, tr("Import Profile"), JOptionPane.OK_CANCEL_OPTION)
                != JOptionPane.OK_OPTION) {
                return;
            }
            GtfsOperatorProfile.saveToUserDirectory(imported);
            selectedProfileId = imported.getId();
            savedOrReset = true;
            dispose();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                tr("Could not import profile:\n{0}", ex.getMessage()),
                tr("Import Error"), JOptionPane.ERROR_MESSAGE);
        }
    }

    private void resetProfile() {
        int confirm = JOptionPane.showConfirmDialog(this,
            tr("Delete your local edits for ''{0}'' and restore the built-in default?", initialProfile.getName()),
            tr("Reset Profile"), JOptionPane.YES_NO_OPTION);
        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            GtfsOperatorProfile.deleteUserOverride(initialProfile.getId());
            selectedProfileId = initialProfile.getId();
            savedOrReset = true;
            dispose();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                tr("Could not reset profile:\n{0}", ex.getMessage()),
                tr("Reset Error"), JOptionPane.ERROR_MESSAGE);
        }
    }

    private void stopEditing() {
        if (ruleTable != null && ruleTable.isEditing()) {
            ruleTable.getCellEditor().stopCellEditing();
        }
        if (cityTable != null && cityTable.isEditing()) {
            cityTable.getCellEditor().stopCellEditing();
        }
        if (agencyTable != null && agencyTable.isEditing()) {
            agencyTable.getCellEditor().stopCellEditing();
        }
    }

    /** Returns the label of a stop update target in the editor's drop-down. */
    static String busStopTagOnlyText() {
        return tr("Only highway=bus_stop, no PTv2 tags");
    }

    private static String stopUpdateTargetLabel(GtfsOperatorProfile.StopUpdateTarget target) {
        return switch (target) {
            case PLATFORMS -> tr("platforms only");
            case PLATFORMS_OR_STOP_POSITIONS -> tr("platforms, or stop_positions without a platform");
            case BOTH -> tr("platforms and stop_positions");
            case STOP_POSITIONS -> tr("stop_positions only");
        };
    }

    private static List<String> splitCsv(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        return Arrays.stream(text.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .collect(Collectors.toList());
    }

    private static void addDocListener(JTextComponent comp, Runnable action) {
        comp.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                action.run();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                action.run();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                action.run();
            }
        });
    }

    private static final class EditableRule {
        int priority;
        boolean isFinal;
        boolean regex;
        boolean caseInsensitive;
        String pattern;
        String replacement;

        EditableRule(int priority, boolean isFinal, boolean regex, boolean caseInsensitive,
                     String pattern, String replacement) {
            this.priority = priority;
            this.isFinal = isFinal;
            this.regex = regex;
            this.caseInsensitive = caseInsensitive;
            this.pattern = pattern;
            this.replacement = replacement;
        }
    }

    private static final class RuleTableModel extends AbstractTableModel {
        private static final String[] COLS = {"Priority", "Final", "Regex", "Ignore Case", "Pattern", "Replacement"};
        final List<EditableRule> rows = new ArrayList<>();

        RuleTableModel(List<Rule> initial) {
            for (Rule r : initial) {
                rows.add(new EditableRule(
                    r.getPriority(), r.isFinal(), r.isRegex(), r.isCaseInsensitive(),
                    r.getPattern(), r.getReplacement()));
            }
        }

        int addRule(EditableRule rule) {
            rows.add(rule);
            int idx = rows.size() - 1;
            fireTableRowsInserted(idx, idx);
            return idx;
        }

        void removeRule(int idx) {
            rows.remove(idx);
            fireTableRowsDeleted(idx, idx);
        }

        void swap(int a, int b) {
            EditableRule tmp = rows.get(a);
            rows.set(a, rows.get(b));
            rows.set(b, tmp);
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLS[column];
        }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return switch (columnIndex) {
                case 0 -> Integer.class;
                case 1, 2, 3 -> Boolean.class;
                default -> String.class;
            };
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return true;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            EditableRule r = rows.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> r.priority;
                case 1 -> r.isFinal;
                case 2 -> r.regex;
                case 3 -> r.caseInsensitive;
                case 4 -> r.pattern;
                case 5 -> r.replacement;
                default -> "";
            };
        }

        @Override
        public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
            EditableRule r = rows.get(rowIndex);
            switch (columnIndex) {
                case 0 -> r.priority = aValue instanceof Number n ? n.intValue() : 500;
                case 1 -> r.isFinal = Boolean.TRUE.equals(aValue);
                case 2 -> r.regex = Boolean.TRUE.equals(aValue);
                case 3 -> r.caseInsensitive = Boolean.TRUE.equals(aValue);
                case 4 -> r.pattern = aValue == null ? "" : aValue.toString();
                case 5 -> r.replacement = aValue == null ? "" : aValue.toString();
                default -> {
                }
            }
            fireTableCellUpdated(rowIndex, columnIndex);
        }
    }

    private static final class EditableCity {
        String city;
        String replacement;

        EditableCity(String city, String replacement) {
            this.city = city;
            this.replacement = replacement;
        }
    }

    /** The agencies of the profile and of the feed in use, with the operator and the reference key of each. */
    static final class AgencyTableModel extends AbstractTableModel {
        private final List<String> ids = new ArrayList<>();
        private final List<GtfsOperatorProfile.AgencyTags> tags = new ArrayList<>();

        AgencyTableModel(Map<String, GtfsOperatorProfile.AgencyTags> known, Map<String, String> feedAgencies) {
            Map<String, GtfsOperatorProfile.AgencyTags> all = new LinkedHashMap<>();
            feedAgencies.forEach((id, name) -> {
                GtfsOperatorProfile.AgencyTags t = known.get(id);
                all.put(id, new GtfsOperatorProfile.AgencyTags(name, t == null ? "" : t.operator(),
                    t == null ? "" : t.refKey(), t == null ? "" : t.abbreviation()));
            });
            known.forEach(all::putIfAbsent);
            ids.addAll(all.keySet());
            tags.addAll(all.values());
        }

        Map<String, GtfsOperatorProfile.AgencyTags> agencies() {
            Map<String, GtfsOperatorProfile.AgencyTags> out = new LinkedHashMap<>();
            for (int i = 0; i < ids.size(); i++) {
                out.put(ids.get(i), tags.get(i));
            }
            return out;
        }

        /** Fills the empty cells with the tags that are proposed for the name of the agency. */
        void fill(java.util.function.Function<String, GtfsOperatorProfile.AgencyTags> proposal) {
            for (int i = 0; i < tags.size(); i++) {
                GtfsOperatorProfile.AgencyTags t = tags.get(i);
                GtfsOperatorProfile.AgencyTags proposed = proposal.apply(t.name());
                tags.set(i, new GtfsOperatorProfile.AgencyTags(t.name(),
                    t.operator().isEmpty() ? proposed.operator() : t.operator(),
                    t.refKey().isEmpty() ? proposed.refKey() : t.refKey(),
                    t.abbreviation().isEmpty() ? proposed.abbreviation() : t.abbreviation()));
            }
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return ids.size();
        }

        @Override
        public int getColumnCount() {
            return 5;
        }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> "agency_id";
                case 1 -> tr("Agency");
                case 2 -> "operator";
                case 3 -> tr("Reference key");
                default -> tr("Abbreviation");
            };
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return columnIndex >= 2;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            GtfsOperatorProfile.AgencyTags t = tags.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> ids.get(rowIndex);
                case 1 -> t.name();
                case 2 -> t.operator();
                case 3 -> t.refKey();
                default -> t.abbreviation();
            };
        }

        @Override
        public void setValueAt(Object value, int rowIndex, int columnIndex) {
            GtfsOperatorProfile.AgencyTags t = tags.get(rowIndex);
            String text = value == null ? "" : value.toString();
            tags.set(rowIndex, switch (columnIndex) {
                case 2 -> new GtfsOperatorProfile.AgencyTags(t.name(), text, t.refKey(), t.abbreviation());
                case 3 -> new GtfsOperatorProfile.AgencyTags(t.name(), t.operator(), text, t.abbreviation());
                default -> t.withAbbreviation(text);
            });
            fireTableCellUpdated(rowIndex, columnIndex);
        }
    }

    private static final class CityTableModel extends AbstractTableModel {
        final List<EditableCity> rows = new ArrayList<>();

        CityTableModel(List<CityOmission> initial) {
            for (CityOmission o : initial) {
                rows.add(new EditableCity(o.getCity(), o.getReplacement()));
            }
        }

        int addCity(String city, String replacement) {
            rows.add(new EditableCity(city, replacement));
            int idx = rows.size() - 1;
            fireTableRowsInserted(idx, idx);
            return idx;
        }

        void removeCity(int idx) {
            rows.remove(idx);
            fireTableRowsDeleted(idx, idx);
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return 2;
        }

        @Override
        public String getColumnName(int column) {
            return column == 0 ? tr("Leave out this city name") : tr("Write this instead (usually empty)");
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return true;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            EditableCity c = rows.get(rowIndex);
            return columnIndex == 0 ? c.city : c.replacement;
        }

        @Override
        public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
            EditableCity c = rows.get(rowIndex);
            String val = aValue == null ? "" : aValue.toString();
            if (columnIndex == 0) {
                c.city = val;
            } else {
                c.replacement = val;
            }
            fireTableCellUpdated(rowIndex, columnIndex);
        }
    }
}
