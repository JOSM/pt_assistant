// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsFeedSetup.Source;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.stoparea.MappingArea;
import org.openstreetmap.josm.plugins.pt_assistant.stoparea.MappingAreas;
import org.openstreetmap.josm.plugins.pt_assistant.stoparea.StopAreaPanel;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardDialog;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardPage;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.Logging;

/**
 * Sets up a GTFS feed: who runs it, what the reference of a stop is and in which tag it goes, and some more. What is
 * suggested comes from the feed and from the OSM stops in its area.
 */
final class GtfsFeedWizard {

    private static final int EXAMPLES = 4;

    private final GtfsFeedSetup setup;

    private GtfsFeedWizard(GtfsFeedSetup setup) {
        this.setup = setup;
    }

    /**
     * Shows the wizard.
     *
     * @param owner the window it belongs to
     * @param setup what to start with
     * @param overview what is in the feed
     * @param downloadText what the download of the area does; empty if there is nothing to download
     * @param download starts that download
     * @param finished gets the profile to save; null if it stays as it is
     */
    static void show(Window owner, GtfsFeedSetup setup, String overview, List<String> downloadText, Runnable download,
        Consumer<GtfsOperatorProfile> finished) {
        dialog(owner, setup, overview, downloadText, download, finished).setVisible(true);
    }

    static WizardDialog dialog(Window owner, GtfsFeedSetup setup, String overview, List<String> downloadText,
        Runnable download, Consumer<GtfsOperatorProfile> finished) {
        List<WizardPage> pages = new GtfsFeedWizard(setup).pages(overview, downloadText, download);
        return new WizardDialog(owner, tr("Set up the GTFS feed"), pages,
            () -> finished.accept(setup.isChanged() ? setup.result() : null));
    }

    private List<WizardPage> pages(String overview, List<String> downloadText, Runnable download) {
        List<WizardPage> pages = new ArrayList<>();
        // the first page speaks for all that change the profile, as their choices depend on each other
        pages.add(new Page(tr("Feed"), feedPage(overview), () -> setup.changes().stream()
            .map(text -> new WizardPage.Change(text, () -> { })).toList()));
        if (setup.agencies.getRowCount() > 0) {
            pages.add(new Page(tr("Operators"), operatorsPage(), List::of));
        }
        pages.add(new Page(tr("Stop references"), referencePage(), List::of));
        pages.add(new Page(tr("Stops"), stopsPage(), List::of));
        stopAreaPage().ifPresent(pages::add);
        pages.add(new Page(tr("Route names"), routeNamesPage(), List::of));
        pages.add(new Page(tr("GTFS tags"), feedTagsPage(), List::of));
        if (!downloadText.isEmpty()) {
            JCheckBox box = new JCheckBox(tr("Download the public transport in the area of this feed"),
                setup.survey.lastDownload() == null);
            JPanel panel = panel();
            panel.add(box, GBC.eol().insets(4, 4, 0, 4));
            downloadText.forEach(line -> paragraph(panel, line));
            end(panel);
            pages.add(new Page(tr("OSM cache"), panel, () -> box.isSelected()
                ? List.of(new WizardPage.Change(tr("Download the area of the feed, in the background"), download))
                : List.of()));
        }
        return pages;
    }

    private JComponent feedPage(String overview) {
        JPanel panel = panel();
        paragraph(panel, overview);
        paragraph(panel, tr("This wizard sets up how the stops and routes of this feed are found and tagged in OSM. "
            + "Nothing changes before you click Finish on the last page, which lists everything that will be changed."));
        if (setup.create) {
            paragraph(panel, tr("The settings go in a new profile for this feed, so that other feeds stay as they are."));
            JTextField name = new JTextField(setup.name, 30);
            listen(name, () -> setup.name = name.getText());
            panel.add(new JLabel(tr("Name of the profile:")), GBC.std().insets(8, 6, 6, 4));
            panel.add(name, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 6, 8, 4));
        } else {
            paragraph(panel, tr("The settings go in the profile ''{0}'', which this feed uses.", setup.base.getName()));
        }
        end(panel);
        return panel;
    }

    private JComponent operatorsPage() {
        JPanel panel = panel();
        paragraph(panel, tr("Who runs the lines, and how is that written in OSM? The routes get this as operator. The "
            + "reference key holds the operator''s own numbers of stops and lines."));
        JTable table = new JTable(setup.agencies);
        // a cell that is still being edited counts when the mapper goes to the next page
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        table.getColumnModel().getColumn(0).setMaxWidth(110);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(560, Math.min(300, 28 + table.getRowHeight() * (table.getRowCount() + 1))));
        scroll.setMinimumSize(scroll.getPreferredSize());
        panel.add(scroll, GBC.eol().fill(GBC.HORIZONTAL).insets(8, 4, 8, 4));
        JButton fill = new JButton(tr("Fill empty cells"));
        fill.setToolTipText(tr("With the name of the agency, written as in OSM if it is known there"));
        fill.addActionListener(e -> setup.fillAgencies());
        panel.add(fill, GBC.eol().insets(8, 0, 0, 6));
        if (setup.agencies.getRowCount() > 1) {
            paragraph(panel, tr("A stop where several of them call gets the reference key of each."));
        }
        heading(panel, tr("Lines in route_ref"));
        paragraph(panel, LinePrefixes.Style.help());
        ButtonGroup styles = new ButtonGroup();
        for (LinePrefixes.Style style : LinePrefixes.Style.values()) {
            radio(panel, styles, style.text(), setup.linePrefixStyle == style, () -> setup.linePrefixStyle = style);
        }
        end(panel);
        return panel;
    }

    private JComponent referencePage() {
        JPanel panel = panel();
        paragraph(panel, evidence());

        DefaultTableModel examples = new DefaultTableModel(new String[] {tr("Stop"), "stop_id", "stop_code",
            tr("Reference")}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        JLabel error = new JLabel(" ");
        error.setForeground(Color.RED);
        JTextField pattern = new JTextField(setup.pattern, 20);
        JTextField replacement = new JTextField(setup.replacement, 8);
        Runnable update = () -> {
            setup.pattern = pattern.getText().trim();
            setup.replacement = replacement.getText().trim();
            pattern.setEnabled(setup.source == Source.RULE);
            replacement.setEnabled(setup.source == Source.RULE);
            String wrong = setup.ruleError();
            error.setText(wrong == null ? " " : tr("The rule is not valid: {0}", wrong));
            showExamples(examples);
        };

        heading(panel, tr("What is the reference of a stop in this feed?"));
        ButtonGroup sources = new ButtonGroup();
        long coded = setup.survey.stops().stream().filter(s -> !s.getStopCode().isEmpty()).count();
        radio(panel, sources, coded == 0 ? tr("The digits at the end of the stop_id (no stop has a stop_code)")
            : tr("The stop_code ({0} of {1} stops have one)", coded, setup.survey.stops().size()), setup.source == Source.CODE, () -> {
                setup.source = Source.CODE;
                update.run();
            });
        radio(panel, sources, tr("The stop_id as it is"), setup.source == Source.STOP_ID, () -> {
            setup.source = Source.STOP_ID;
            update.run();
        });
        radio(panel, sources, tr("A part of the stop_id (regular expression and replacement):"),
            setup.source == Source.RULE, () -> {
                setup.source = Source.RULE;
                update.run();
            });
        JPanel rule = new JPanel();
        rule.add(pattern);
        rule.add(new JLabel("→"));
        rule.add(replacement);
        panel.add(rule, GBC.eol().insets(26, 0, 0, 0));
        panel.add(error, GBC.eol().insets(30, 0, 0, 2));
        listen(pattern, update);
        listen(replacement, update);

        JTable table = new JTable(examples);
        table.setFocusable(false);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(560, 30 + table.getRowHeight() * EXAMPLES));
        scroll.setMinimumSize(scroll.getPreferredSize());
        panel.add(scroll, GBC.eol().fill(GBC.HORIZONTAL).insets(8, 0, 8, 6));

        heading(panel, tr("In which tag does it go?"));
        ButtonGroup tags = new ButtonGroup();
        radio(panel, tags, "ref", !setup.ownKey, () -> setup.ownKey = false);
        radio(panel, tags, tr("The reference key of the operator, such as {0}", exampleKey()), setup.ownKey, () -> {
            setup.ownKey = true;
            setup.fillAgencies();
        });
        end(panel);
        update.run();
        return panel;
    }

    private String exampleKey() {
        return setup.agencies.agencies().values().stream().findFirst()
            .map(t -> t.refKey().isEmpty() ? setup.survey.propose(t.name()).refKey() : t.refKey())
            .filter(k -> !k.isEmpty()).orElse("ref:<operator>");
    }

    /** Says what the OSM stops in the area have. */
    private String evidence() {
        GtfsFeedSurvey survey = setup.survey;
        if (survey.platforms() == 0) {
            return tr("No stops in OSM are known in the area of this feed, so nothing can be told from them.");
        }
        List<String> lines = new ArrayList<>();
        lines.add(trn("{0} stop in OSM in the area of the feed was looked at.",
            "{0} stops in OSM in the area of the feed were looked at.", survey.platforms(), survey.platforms()));
        survey.keys().stream().limit(4).forEach(f -> lines.add("•  " + tr(
            "{0}: on {1} stops; the stop_id of the feed on {2} of them, the stop_code on {3}", f.key(), f.platforms(),
            f.byStopId(), f.byCode())));
        if (survey.rule() != null) {
            lines.add("•  " + tr("{0}: a part of the stop_id on {1} of {2} stops, for example {3} for {4}",
                survey.rule().key(), survey.rule().matches(), survey.rule().platforms(), survey.rule().ref(),
                survey.rule().stopId()));
        }
        if (lines.size() == 1) {
            lines.add(tr("None of them has the stop_id or stop_code of a stop of the feed."));
        }
        return String.join("\n", lines);
    }

    private void showExamples(DefaultTableModel examples) {
        examples.setRowCount(0);
        List<GtfsStop> stops = setup.survey.stops();
        GtfsOperatorProfile p = setup.ruleError() == null ? setup.base.withStopRefRule(setup.rule()) : null;
        int step = Math.max(1, stops.size() / EXAMPLES);
        for (int i = 0; i < stops.size() && examples.getRowCount() < EXAMPLES; i += step) {
            GtfsStop s = stops.get(i);
            examples.addRow(new Object[] {s.getStopName(), s.getStopId(), s.getStopCode(), p == null ? "" : p.stopRef(s)});
        }
    }

    private JComponent stopsPage() {
        JPanel panel = panel();
        heading(panel, tr("Platform numbers"));
        List<String> names = setup.survey.stops().stream().map(setup.base::normalizeStopName)
            .filter(n -> setup.base.getPlatformInName().split(n) != null).toList();
        if (names.isEmpty()) {
            paragraph(panel, tr("No stop name of this feed ends with a platform number that is recognised."));
        } else {
            PlatformInName.Split split = setup.base.getPlatformInName().split(names.get(0));
            paragraph(panel, trn("{0} stop has a platform number in its name, for example ''{1}''.",
                "{0} stops have a platform number in their name, for example ''{1}''.", names.size(), names.size(),
                names.get(0)));
            JCheckBox box = new JCheckBox(tr("Put it in local_ref: name={0}, local_ref={1}", split.name(),
                split.platform()), setup.platformToLocalRef);
            JCheckBox mapped = new JCheckBox(GtfsProfileEditorDialog.mappedPlatformsText(setup.result().getStopOperatorNameKey()),
                setup.platformFromMapped);
            mapped.setEnabled(setup.platformToLocalRef);
            mapped.addActionListener(e -> setup.platformFromMapped = mapped.isSelected());
            box.addActionListener(e -> {
                setup.platformToLocalRef = box.isSelected();
                mapped.setEnabled(box.isSelected());
            });
            panel.add(box, GBC.eol().insets(8, 0, 0, 0));
            panel.add(mapped, GBC.eol().insets(24, 0, 0, 4));
        }
        heading(panel, tr("New bus stops"));
        paragraph(panel, GtfsFeedSetup.busStopTagHelp());
        JCheckBox tagOnly = new JCheckBox(GtfsProfileEditorDialog.busStopTagOnlyText(), setup.busStopTagOnly);
        tagOnly.addActionListener(e -> setup.busStopTagOnly = tagOnly.isSelected());
        panel.add(tagOnly, GBC.eol().insets(8, 0, 0, 4));
        heading(panel, tr("First and last stop"));
        paragraph(panel, GtfsFeedSetup.endStopRolesHelp());
        JCheckBox roles = new JCheckBox(tr("Use the roles _entry_only and _exit_only"), setup.endStopRoles);
        roles.addActionListener(e -> setup.endStopRoles = roles.isSelected());
        panel.add(roles, GBC.eol().insets(8, 0, 0, 4));
        heading(panel, tr("Driving side"));
        ButtonGroup sides = new ButtonGroup();
        radio(panel, sides, tr("Vehicles drive on the right"), !setup.leftHand, () -> setup.leftHand = false);
        radio(panel, sides, tr("Vehicles drive on the left"), setup.leftHand, () -> setup.leftHand = true);
        heading(panel, tr("Names"));
        paragraph(panel, tr("If the feed abbreviates the names of the stops, use the button ''{0}'' in the GTFS Browser "
            + "after this: it compares all names with the streets at the stops. For a single name, select an imported stop "
            + "and the street or the object with the full name on the map, and choose ''{1}'' in the menu Public Transport. "
            + "All the rules are under ''Edit Profile...'' in the GTFS Browser.", GtfsNameScanDialog.TITLE,
            tr("Make a stop name rule from stop and street...")));
        end(panel);
        return panel;
    }

    /** Asks which stop_area relations the mapper wants. The answer goes for the place, so other feeds there share it. */
    private Optional<WizardPage> stopAreaPage() {
        String id = setup.base.getId();
        MappingAreas.reload();
        MappingArea area = MappingAreas.ofFeed(id, setup.name, setup.survey.stops().stream().filter(GtfsStop::hasValidCoords)
            .map(s -> new LatLon(s.getLat(), s.getLon())).toList());
        if (area == null) {
            return Optional.empty();
        }
        MappingArea before = MappingAreas.all().contains(area) ? area : null;
        StopAreaPanel panel = new StopAreaPanel(area.stopAreas() == null
            ? tr("This goes for the area of this feed, ''{0}'', also for other feeds there and for stops that no feed has.",
                area.name())
            : tr("This was chosen before for the area ''{0}''. A change goes for all feeds there.", area.name()),
            area.stopAreas());
        return Optional.of(new Page(tr("Stop areas"), panel, () -> {
            List<WizardPage.Change> changes = new ArrayList<>();
            MappingArea chosen = area.withStopAreas(panel.chosen()).withFeed(id);
            if (chosen.stopAreas() != area.stopAreas() || !area.feeds().contains(id)) {
                changes.add(new WizardPage.Change(tr("In the area ''{0}'': {1}", area.name(), chosen.stopAreas().describe()),
                    () -> saveArea(before, chosen)));
            }
            changes.addAll(panel.styleChanges());
            return changes;
        }));
    }

    private static void saveArea(MappingArea before, MappingArea area) {
        try {
            MappingAreas.save(before, area);
        } catch (IOException e) {
            Logging.warn(e);
            JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                tr("Could not save the settings of the area:\n{0}", e.getMessage()));
        }
    }

    private JComponent routeNamesPage() {
        JPanel panel = panel();
        paragraph(panel, RouteNamesPage.introduction());
        String operator = setup.agencies.agencies().values().stream().map(GtfsOperatorProfile.AgencyTags::operator)
            .filter(o -> !o.isEmpty()).findFirst().orElse(setup.base.getOperatorTag());
        panel.add(new RouteNamesPanel(setup.routeNames, operator, names -> setup.routeNames = names),
            GBC.eol().insets(4, 6, 0, 6));
        paragraph(panel, tr("Where trips with the same first and last stop go along different stops, the stop on the way "
            + "that the most lines call at tells the routes apart. It goes in the via tag."));
        end(panel);
        return panel;
    }

    private JComponent feedTagsPage() {
        JPanel panel = panel();
        paragraph(panel, FeedTagsPanel.introduction());
        panel.add(new FeedTagsPanel(setup.feedTags, tags -> setup.feedTags = tags), GBC.eol().insets(4, 6, 0, 6));
        paragraph(panel, setup.codeFrom.isEmpty()
            ? tr("If you do not know the code, leave this as it is. It can be changed later.")
            : tr("The code is that of ''{0}'', which you found under ''{1}''. Choose above whether the tags get it.",
                setup.codeFrom, FeedFinderDialog.title()));
        end(panel);
        return panel;
    }

    // ------------------------------------------------------------------ building blocks

    private static JPanel panel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        return panel;
    }

    private static void paragraph(JPanel panel, String text) {
        JTextArea area = WizardDialog.text(text);
        panel.add(area, GBC.eol().fill(GBC.HORIZONTAL));
    }

    private static void heading(JPanel panel, String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(java.awt.Font.BOLD));
        panel.add(label, GBC.eol().insets(8, 8, 0, 2));
    }

    private static void radio(JPanel panel, ButtonGroup group, String text, boolean selected, Runnable chosen) {
        JRadioButton button = new JRadioButton(text, selected);
        button.addActionListener(e -> chosen.run());
        group.add(button);
        panel.add(button, GBC.eol().insets(8, 0, 0, 0));
    }

    private static void end(JPanel panel) {
        panel.add(new JPanel(), GBC.eol().fill(GBC.BOTH));
    }

    private static void listen(JTextField field, Runnable changed) {
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                changed.run();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                changed.run();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                changed.run();
            }
        });
    }

    /** A page that is built already. */
    private record Page(String title, JComponent component, java.util.function.Supplier<List<WizardPage.Change>> changes)
        implements WizardPage {

        @Override
        public String getTitle() {
            return title;
        }

        @Override
        public JComponent getComponent() {
            return component;
        }

        @Override
        public List<Change> getChanges() {
            return changes.get();
        }
    }
}
