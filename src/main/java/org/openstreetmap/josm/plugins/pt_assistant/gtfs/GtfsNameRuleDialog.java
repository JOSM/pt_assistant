// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.regex.PatternSyntaxException;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleSuggester.Evidence;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleSuggester.Suggestion;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.Logging;

/**
 * Shows the rules that can be made from an abbreviated and a full name, and what each does to the names in the feed,
 * and adds the chosen ones to the profile.
 */
class GtfsNameRuleDialog extends JDialog {

    /** Rows of the preview: a feed can have ten thousands of names. */
    private static final int MAX_ROWS = 500;

    private final GtfsNameRuleAction.Example example;
    private final transient GtfsNameRuleSuggester.Streets streets;
    private final transient List<Choice> choices = new ArrayList<>();
    private final JComboBox<String> target = new JComboBox<>();
    private final JLabel result = new JLabel(" ");
    private final JLabel summary = new JLabel(" ");
    private final JCheckBox renameStop = new JCheckBox(tr("Correct the name of the selected stop"), true);
    private final JCheckBox renameOthers = new JCheckBox(" ");
    private final JButton save = new JButton(tr("Save the rule"));
    private final DefaultTableModel preview = new DefaultTableModel(
        new String[] {tr("Name in the feed"), tr("Now"), tr("With the rule"), tr("Streets in the loaded data")}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final Timer delay = new Timer(300, e -> update());
    private transient GtfsOperatorProfile updated;
    private transient Map<OsmPrimitive, String> others = Map.of();
    private int generation;

    /** One proposed rule, as the mapper sees and can change it. */
    private static final class Choice {
        private final Suggestion proposed;
        private final JCheckBox box;
        private final JTextField pattern;
        private final JTextField replacement;

        Choice(Suggestion proposed, boolean selected) {
            this.proposed = proposed;
            box = new JCheckBox(describe(proposed), selected);
            pattern = new JTextField(proposed.pattern(), 34);
            replacement = new JTextField(proposed.to(), 20);
            Font mono = new Font(Font.MONOSPACED, Font.PLAIN, pattern.getFont().getSize());
            pattern.setFont(mono);
            replacement.setFont(mono);
        }

        Suggestion suggestion() {
            return new Suggestion(proposed.scope(), proposed.from(), replacement.getText(), pattern.getText());
        }

        private static String describe(Suggestion s) {
            switch (s.scope()) {
            case THIS_NAME:
                return tr("Only stops that are called exactly ''{0}''", s.from());
            case PHRASE:
                return tr("''{0}'' in the name of any stop", s.from());
            case WORD:
                return tr("The word ''{0}'' in any name becomes ''{1}''", s.from(), s.to().trim());
            default:
                return tr("Any word that ends in ''{0}'' gets ''{1}'' there", s.from(), s.to());
            }
        }
    }

    private record Row(String raw, String before, String after, Evidence evidence) {
    }

    private record Outcome(GtfsOperatorProfile profile, String stopName, List<Row> rows) {
    }

    GtfsNameRuleDialog(Window owner, GtfsNameRuleAction.Example example, List<Suggestion> rules, Set<String> streets) {
        super(owner, tr("Rule for stop names"), ModalityType.APPLICATION_MODAL);
        this.example = example;
        this.streets = new GtfsNameRuleSuggester.Streets(streets);
        // the narrowest rule that also helps the next stop in this street
        int selected = rules.size() > 1 && rules.get(1).scope() == GtfsNameRuleSuggester.Scope.PHRASE ? 1 : 0;
        for (int i = 0; i < rules.size(); i++) {
            choices.add(new Choice(rules.get(i), i == selected));
        }
        delay.setRepeats(false);
        setContentPane(build());
        pack();
        setLocationRelativeTo(owner);
        update();
    }

    private JPanel build() {
        JPanel top = new JPanel(new GridBagLayout());
        top.add(new JLabel(example.inFeed()
            ? tr("Name in the feed: {0}", example.rawName())
            : tr("Name of the stop, which was not found in the feed: {0}", example.rawName())), GBC.eol());
        top.add(new JLabel(tr("Full name: {0}", example.fullName())), GBC.eol().insets(0, 0, 0, 8));
        for (Choice c : choices) {
            top.add(c.box, GBC.eol());
            top.add(c.pattern, GBC.std().insets(24, 0, 4, 4).fill(GBC.HORIZONTAL));
            top.add(new JLabel("→"), GBC.std().insets(0, 0, 4, 4));
            top.add(c.replacement, GBC.eol().insets(0, 0, 0, 4).fill(GBC.HORIZONTAL));
            c.box.addActionListener(e -> update());
            DocumentListener edited = new DocumentListener() {
                @Override
                public void insertUpdate(DocumentEvent e) {
                    changed();
                }

                @Override
                public void removeUpdate(DocumentEvent e) {
                    changed();
                }

                @Override
                public void changedUpdate(DocumentEvent e) {
                    changed();
                }

                private void changed() {
                    save.setEnabled(false);
                    delay.restart();
                }
            };
            c.pattern.getDocument().addDocumentListener(edited);
            c.replacement.getDocument().addDocumentListener(edited);
        }
        result.setFont(result.getFont().deriveFont(Font.BOLD));
        top.add(result, GBC.eol().insets(0, 8, 0, 0));
        top.add(summary, GBC.eol().insets(0, 2, 0, 4).fill(GBC.HORIZONTAL));

        JTable table = new JTable(preview);
        table.setAutoCreateRowSorter(true);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(900, 260));

        fillTargets(target, example.profile(), example.feedName());
        JPanel bottom = new JPanel(new GridBagLayout());
        bottom.add(renameStop, GBC.eol());
        renameOthers.setVisible(false);
        bottom.add(renameOthers, GBC.eol());
        bottom.add(new JLabel(tr("Save in the profile:")), GBC.std().insets(4, 4, 6, 0));
        bottom.add(target, GBC.eol().insets(0, 4, 0, 0));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        save.addActionListener(e -> save());
        JButton cancel = new JButton(tr("Cancel"));
        cancel.addActionListener(e -> dispose());
        buttons.add(save);
        buttons.add(cancel);
        bottom.add(buttons, GBC.eol().fill(GBC.HORIZONTAL));

        JPanel root = new JPanel(new BorderLayout(6, 6));
        root.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        root.add(top, BorderLayout.NORTH);
        root.add(scroll, BorderLayout.CENTER);
        root.add(bottom, BorderLayout.SOUTH);
        return root;
    }

    /** Fills the list of the profiles that rules can be saved in: the first makes a new one if the profile is generic. */
    static void fillTargets(JComboBox<String> target, GtfsOperatorProfile profile, String feedName) {
        if (GtfsOperatorProfile.GENERIC.getId().equals(profile.getId())) {
            target.addItem(tr("a new profile for the feed ''{0}''", feedName));
            target.addItem(tr("''{0}'', which is used for every feed without a profile of its own", profile.getName()));
        } else {
            target.addItem(tr("''{0}''", profile.getName()));
        }
    }

    /** Works out what the ticked rules do to the names in the feed, and shows it. */
    private void update() {
        int mine = ++generation;
        save.setEnabled(false);
        updated = null;
        List<Suggestion> chosen = choices.stream().filter(c -> c.box.isSelected()).map(Choice::suggestion).toList();
        if (chosen.isEmpty()) {
            show(new Outcome(null, example.profile().getNameConverter().convert(example.rawName(), example.zone()),
                List.of()));
            return;
        }
        summary.setText(tr("Trying the rule on the names in the feed..."));
        new SwingWorker<Outcome, Void>() {
            @Override
            protected Outcome doInBackground() {
                return apply(example, chosen, streets);
            }

            @Override
            protected void done() {
                if (mine != generation) {
                    return;
                }
                try {
                    show(get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    preview.setRowCount(0);
                    result.setText(" ");
                    if (e.getCause() instanceof PatternSyntaxException) {
                        summary.setText(tr("This is not a valid regular expression: {0}",
                            ((PatternSyntaxException) e.getCause()).getDescription()));
                    } else {
                        Logging.error(e);
                        summary.setText(tr("The rule could not be tried: {0}", e.getCause().getMessage()));
                    }
                }
            }
        }.execute();
    }

    private static Outcome apply(GtfsNameRuleAction.Example example, List<Suggestion> chosen,
        GtfsNameRuleSuggester.Streets streets) {
        GtfsNameConverter old = example.profile().getNameConverter();
        GtfsNameConverter rules = GtfsNameRuleSuggester.add(old, chosen, example.rawName(), example.zone());
        Map<String, GtfsStop> names = new LinkedHashMap<>();
        example.stops().forEach(s -> names.putIfAbsent(s.getZoneId() + '\0' + s.getStopName(), s));
        List<Row> rows = names.values().parallelStream().map(s -> {
            String before = old.convert(s.getStopName(), s.getZoneId());
            String after = rules.convert(s.getStopName(), s.getZoneId());
            if (before.equals(after)) {
                return null;
            }
            Evidence evidence = Evidence.UNKNOWN;
            for (Suggestion rule : chosen) {
                Evidence e = rule.scope().isGeneral() ? streets.check(s.getStopName(), rule) : Evidence.UNKNOWN;
                if (e == Evidence.CONTRADICTED || evidence == Evidence.UNKNOWN) {
                    evidence = e;
                }
            }
            return new Row(s.getStopName(), before, after, evidence);
        }).filter(r -> r != null).distinct()
            .sorted(Comparator.comparing((Row r) -> r.evidence() == Evidence.CONTRADICTED ? 0
                : r.evidence() == Evidence.UNKNOWN ? 1 : 2).thenComparing(Row::raw)).toList();
        return new Outcome(example.profile().withNameConverter(rules), rules.convert(example.rawName(), example.zone()),
            rows);
    }

    private void show(Outcome outcome) {
        updated = outcome.profile();
        result.setText(tr("The selected stop will be called: {0}", outcome.stopName()));
        preview.setRowCount(0);
        outcome.rows().stream().limit(MAX_ROWS)
            .forEach(r -> preview.addRow(new Object[] {r.raw(), r.before(), r.after(), text(r.evidence())}));
        long confirmed = outcome.rows().stream().filter(r -> r.evidence() == Evidence.CONFIRMED).count();
        long contradicted = outcome.rows().stream().filter(r -> r.evidence() == Evidence.CONTRADICTED).count();
        int n = outcome.rows().size();
        String text = trn("Changes {0} name in the feed.", "Changes {0} names in the feed.", n, n);
        if (confirmed > 0) {
            text += " " + trn("{0} is confirmed by a street in the loaded data.",
                "{0} are confirmed by a street in the loaded data.", confirmed, confirmed);
        }
        if (contradicted > 0) {
            text += " " + trn("{0} looks wrong: the street there has another word.",
                "{0} look wrong: the street there has another word.", contradicted, contradicted);
        }
        if (n > MAX_ROWS) {
            text += " " + tr("The table shows the first {0}.", MAX_ROWS);
        }
        summary.setText("<html>" + text + "</html>");
        DataSet data = example.stop().getDataSet();
        others = updated == null || data == null ? Map.of() : GtfsNameRuleAction.otherStops(data, example, updated);
        renameOthers.setVisible(!others.isEmpty());
        renameOthers.setText(trn("Also correct {0} other loaded stop that still has the old name",
            "Also correct {0} other loaded stops that still have the old name", others.size(), others.size()));
        save.setEnabled(updated != null);
    }

    private static String text(Evidence evidence) {
        switch (evidence) {
        case CONFIRMED:
            return tr("the same");
        case CONTRADICTED:
            return tr("another word");
        default:
            return "";
        }
    }

    private void save() {
        boolean ownProfile = GtfsOperatorProfile.GENERIC.getId().equals(example.profile().getId())
            && target.getSelectedIndex() == 0;
        GtfsOperatorProfile profile = saveProfile(this, updated, ownProfile, example.feedName(), example.agencies(),
            example.routeIds());
        if (profile == null) {
            return;
        }
        Map<OsmPrimitive, String> names = new LinkedHashMap<>();
        if (renameStop.isSelected()) {
            names.put(example.stop(), profile.getNameConverter().convert(example.rawName(), example.zone()));
        }
        if (renameOthers.isVisible() && renameOthers.isSelected()) {
            names.putAll(others);
        }
        dispose();
        GtfsNameRuleAction.rename(names);
        GtfsNameRuleAction.profileSaved(example.profile().getId(), profile.getId(), example.agencies());
    }

    /**
     * Saves a profile with new rules. If that fails, the mapper is told.
     *
     * @param parent the window that asks for it
     * @param updated the profile with the rules
     * @param ownProfile whether to make it a new profile, for this feed only
     * @param feedName what the feed is called
     * @param agencies the agencies in the feed, for which the profile is remembered
     * @param routeIds the routes of the feed
     * @return the profile as it was saved, or null if it could not be saved
     */
    static GtfsOperatorProfile saveProfile(Component parent, GtfsOperatorProfile updated, boolean ownProfile,
        String feedName, List<String> agencies, List<String> routeIds) {
        GtfsOperatorProfile profile = ownProfile ? updated.asProfileFor(newId(feedName), feedName,
            GtfsOperatorProfile.commonRouteIdPrefix(routeIds)) : updated;
        try {
            GtfsOperatorProfile.saveToUserDirectory(profile);
        } catch (IOException e) {
            Logging.warn(e);
            JOptionPane.showMessageDialog(parent, tr("Could not save the profile:\n{0}", e.getMessage()),
                tr("Profile Save Error"), JOptionPane.ERROR_MESSAGE);
            return null;
        }
        GtfsFeedProfiles.remember(agencies, profile.getId());
        return profile;
    }

    /** Returns an id for a profile that no profile has yet: saving under one that exists would overwrite it. */
    private static String newId(String feedName) {
        String base = feedName.toLowerCase(Locale.ROOT).replaceAll("\\.zip$", "").replaceAll("[^a-z0-9]+", "-")
            .replaceAll("^-+|-+$", "");
        List<String> taken = GtfsOperatorProfile.loadAllProfiles().stream().map(GtfsOperatorProfile::getId).toList();
        String id = base.isEmpty() ? "feed" : base;
        for (int i = 2; taken.contains(id); i++) {
            id = (base.isEmpty() ? "feed" : base) + "-" + i;
        }
        return id;
    }
}
