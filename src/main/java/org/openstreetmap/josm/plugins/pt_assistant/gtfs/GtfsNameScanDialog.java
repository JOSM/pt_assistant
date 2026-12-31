// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.stream.Stream;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.table.AbstractTableModel;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleSuggester.Scope;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleSuggester.Suggestion;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameScan.OsmNames;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameScan.OsmStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameScan.Proposal;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameScan.Rename;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopWayFetcher;
import org.openstreetmap.josm.tools.Logging;

/**
 * Shows the abbreviations in the stop names of a whole feed with what they stand for, and the OSM stops that have
 * abbreviations in their name, and applies the ones the mapper ticks.
 */
class GtfsNameScanDialog extends JDialog {

    /** What the button that opens this dialog is called. */
    static final String TITLE = tr("Abbreviations...");

    /** Stops of which the streets and places are downloaded at a time. */
    private static final int DOWNLOAD_CHUNK = 50;
    private static final int MAX_DOWNLOAD = 1000;
    private static final int TICK = 0;
    private static final int FULL = 2;

    private final transient DuckDbGtfsFeed feed;
    private final transient GtfsOperatorProfile profile;
    private final String feedName;
    private final List<String> agencies;
    private final List<String> routeIds;
    private final transient DataSet data;
    private transient OsmNames names;
    private transient Collection<GtfsStop> stops = List.of();
    private transient GtfsNameScan scan;
    private transient List<GtfsStop> toDownload = List.of();
    /** The stops where everything with a name was downloaded. */
    private final transient Set<GtfsStop> downloaded = new HashSet<>();
    private int generation;

    private final Rows<Proposal> rules = new Rows<>(new String[] {"", tr("Abbreviation"), tr("Stands for"),
        tr("Where"), tr("For example"), tr("Name in OSM"), tr("Changes"), tr("Found in OSM")}, this::rulesChanged) {
        @Override
        Object value(Proposal p, int column) {
            Suggestion r = p.rule();
            return switch (column) {
                case 1 -> r.from();
                case 3 -> where(r.scope());
                case 4 -> p.example().getStopName();
                case 5 -> p.fullName();
                case 6 -> p.changes();
                default -> evidence(p);
            };
        }
    };
    private final Rows<Rename> renames = new Rows<>(new String[] {"", tr("Name in OSM"), tr("Full name"),
        tr("According to"), tr("Objects")}, () -> { }) {
        @Override
        Object value(Rename r, int column) {
            return switch (column) {
                case 1 -> r.oldName();
                case 3 -> r.fromFeed() ? tr("the GTFS feed") : tr("a street at the stop");
                default -> r.stops().size();
            };
        }
    };
    private final JLabel status = new JLabel(" ");
    private final JLabel osmStatus = new JLabel(" ");
    private final JButton download = new JButton();
    private final JButton apply = new JButton(tr("Apply the ticked ones"));
    private final JComboBox<String> target = new JComboBox<>();

    /** A table with a tick box and one column that can be edited. */
    private abstract static class Rows<T> extends AbstractTableModel {
        private final String[] columns;
        private final transient Runnable changed;
        private transient List<T> rows = List.of();
        private boolean[] ticked = {};
        private String[] full = {};

        Rows(String[] columns, Runnable changed) {
            this.columns = columns;
            this.changed = changed;
        }

        abstract Object value(T row, int column);

        void set(List<T> newRows, boolean[] newTicked, String[] newFull) {
            rows = newRows;
            ticked = newTicked;
            full = newFull;
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return columns.length;
        }

        @Override
        public String getColumnName(int column) {
            return columns[column];
        }

        @Override
        public Class<?> getColumnClass(int column) {
            if (column == TICK) {
                return Boolean.class;
            }
            return tr("Changes").equals(columns[column]) || tr("Objects").equals(columns[column]) ? Integer.class
                : String.class;
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column == TICK || column == FULL;
        }

        @Override
        public Object getValueAt(int row, int column) {
            return column == TICK ? (Object) ticked[row] : column == FULL ? full[row] : value(rows.get(row), column);
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            if (column == TICK) {
                ticked[row] = Boolean.TRUE.equals(value);
            } else if (!full[row].equals(value)) {
                full[row] = String.valueOf(value).strip();
                // whoever corrects it wants it
                ticked[row] = !full[row].isEmpty();
            }
            fireTableRowsUpdated(row, row);
            changed.run();
        }
    }

    /**
     * Creates the dialog, and starts looking.
     *
     * @param owner the window it belongs to
     * @param feed the feed
     * @param profile its profile
     * @param feedName what the feed is called
     * @param agencies the agencies in the feed
     * @param routeIds the routes of the feed
     */
    GtfsNameScanDialog(Window owner, DuckDbGtfsFeed feed, GtfsOperatorProfile profile, String feedName,
        List<String> agencies, List<String> routeIds) {
        super(owner, tr("Abbreviations in stop names"), ModalityType.MODELESS);
        this.feed = feed;
        this.profile = profile;
        this.feedName = feedName;
        this.agencies = agencies;
        this.routeIds = routeIds;
        data = MainApplication.getLayerManager().getEditDataSet();
        names = data == null ? new OsmNames(List.of(), List.of(), List.of()) : GtfsNameScan.read(data);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setContentPane(build());
        pack();
        setLocationRelativeTo(owner);
        look();
    }

    private JPanel build() {
        JPanel lists = new JPanel(new GridLayout(2, 1, 0, 8));
        lists.add(list(tr("Names in the feed: a ticked row becomes a rule in the profile"), status, table(rules,
            new int[] {30, 90, 150, 130, 170, 190, 60, 190}, row -> zoom(row.example()))));
        lists.add(list(tr("Names of stops in OSM: a ticked row corrects the name"), osmStatus, table(renames,
            new int[] {30, 280, 280, 160, 60}, row -> zoom(row.stops()))));

        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        download.setVisible(false);
        download.setToolTipText(tr("Downloads the streets, buildings and other objects with a name at the stops, "
            + "only to compare the names. They do not go in a layer."));
        download.addActionListener(e -> downloadNames());
        south.add(download);
        south.add(new JLabel(tr("Save in the profile:")));
        GtfsNameRuleDialog.fillTargets(target, profile, feedName);
        south.add(target);
        apply.setEnabled(false);
        apply.addActionListener(e -> apply());
        south.add(apply);
        JButton close = new JButton(tr("Close"));
        close.addActionListener(e -> dispose());
        south.add(close);

        JPanel root = new JPanel(new BorderLayout(6, 6));
        root.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        root.add(lists, BorderLayout.CENTER);
        root.add(south, BorderLayout.SOUTH);
        return root;
    }

    private static JPanel list(String title, JLabel status, JTable table) {
        JPanel panel = new JPanel(new BorderLayout(4, 4));
        panel.setBorder(BorderFactory.createTitledBorder(title));
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(1010, 200));
        panel.add(scroll, BorderLayout.CENTER);
        panel.add(status, BorderLayout.SOUTH);
        return panel;
    }

    private static <T> JTable table(Rows<T> model, int[] widths, Consumer<T> show) {
        JTable table = new JTable(model);
        table.setAutoCreateRowSorter(true);
        table.putClientProperty("terminateEditOnFocusLost", true);
        table.setToolTipText(tr("Double-click a row to see an example on the map. The full name can be changed."));
        for (int i = 0; i < widths.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                int row = table.rowAtPoint(e.getPoint());
                int column = table.columnAtPoint(e.getPoint());
                if (e.getClickCount() == 2 && row >= 0 && column >= 0 && SwingUtilities.isLeftMouseButton(e)
                        && !table.isCellEditable(row, column)) {
                    show.accept(model.rows.get(table.convertRowIndexToModel(row)));
                }
            }
        });
        return table;
    }

    private static String where(Scope scope) {
        return switch (scope) {
            case THIS_NAME -> tr("this name only");
            case PHRASE -> tr("these words in any name");
            case WORD -> tr("a word in any name");
            default -> tr("the end of any word");
        };
    }

    private static String evidence(Proposal p) {
        if (p.source() != null) {
            double metres = p.source().metres();
            return metres < 1000 ? tr("{0}, {1} m from the stop", p.source().kind(), Math.round(metres))
                : tr("{0}, {1} km from the stop", p.source().kind(), Math.round(metres / 1000));
        }
        String confirmed = trn("{0} name confirmed", "{0} names confirmed", p.confirmed(), p.confirmed());
        return p.contradicted() == 0 ? confirmed : tr("{0}, {1}", confirmed,
            trn("{0} has another word", "{0} have another word", p.contradicted(), p.contradicted()));
    }

    private static void zoom(GtfsStop stop) {
        if (MainApplication.isDisplayingMapView()) {
            MainApplication.getMap().mapView.zoomTo(new LatLon(stop.getLat(), stop.getLon()));
        }
    }

    private void zoom(List<OsmStop> found) {
        List<OsmPrimitive> there = found.stream().map(OsmStop::primitive)
            .filter(p -> p.getDataSet() == data && !p.isDeleted()).toList();
        if (!there.isEmpty() && MainApplication.isDisplayingMapView()) {
            data.setSelected(there);
            AutoScaleAction.zoomTo(there);
        }
    }

    /** Runs a part of the work in the background, and uses the result if the dialog still waits for it. */
    private <T> void inBackground(Callable<T> work, Consumer<T> use) {
        int mine = ++generation;
        apply.setEnabled(false);
        download.setEnabled(false);
        new SwingWorker<T, Void>() {
            @Override
            protected T doInBackground() throws Exception {
                return work.call();
            }

            @Override
            protected void done() {
                if (mine != generation || !isDisplayable()) {
                    return;
                }
                download.setEnabled(true);
                try {
                    use.accept(get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    Logging.error(e);
                    status.setText(tr("The names could not be compared: {0}", e.getCause().getMessage()));
                }
            }
        }.execute();
    }

    private record Looked(Collection<GtfsStop> stops, GtfsNameScan scan, GtfsNameScan.Result result) {
    }

    /** The names that were downloaded, for the first stops that needed them, and what went wrong after that. */
    private record Downloaded(List<GtfsNameScan.Named> streets, List<GtfsNameScan.Named> places, int done,
        String problem) {
    }

    private void look() {
        status.setText(tr("Comparing the names of the feed with those in OSM..."));
        OsmNames osm = names;
        Collection<GtfsStop> known = stops;
        inBackground(() -> {
            Collection<GtfsStop> all = known.isEmpty() ? feed.loadAllStops().values() : known;
            GtfsNameScan s = new GtfsNameScan(all, osm);
            return new Looked(all, s, s.scan(profile.getNameConverter()));
        }, this::show);
    }

    private void show(Looked looked) {
        stops = looked.stops();
        scan = looked.scan();
        List<Proposal> found = looked.result().proposals();
        boolean[] ticked = new boolean[found.size()];
        String[] full = new String[found.size()];
        for (int i = 0; i < ticked.length; i++) {
            ticked[i] = found.get(i).sure();
            full[i] = found.get(i).rule().to().strip();
        }
        rules.set(found, ticked, full);
        int n = looked.result().names();
        String text = trn("Compared {0} name.", "Compared {0} names.", n, n);
        if (found.stream().anyMatch(p -> !p.sure())) {
            text += " " + tr("Rows that are not ticked can be wrong: the word may be a full word, or is not the same everywhere.");
        }
        List<GtfsStop> noStreet = looked.result().withoutStreet();
        List<GtfsStop> unexplained = looked.result().unexplained();
        int missing = noStreet.size();
        if (missing > 0) {
            text += " " + trn("For {0} name no street is loaded at the stop.",
                "For {0} names no street is loaded at the stop.", missing, missing);
        }
        int left = unexplained.size();
        if (left > 0) {
            text += " " + trn("{0} other name has an abbreviation that nothing in the loaded data explains.",
                "{0} other names have an abbreviation that nothing in the loaded data explains.", left, left);
        }
        status.setText("<html>" + text + "</html>");
        // the names with an abbreviation first, in case there are too many
        toDownload = Stream.concat(unexplained.stream(), noStreet.stream()).filter(s -> !downloaded.contains(s))
            .limit(MAX_DOWNLOAD).toList();
        int asked = toDownload.size();
        download.setVisible(asked > 0);
        download.setText(trn("Download the names at {0} stop", "Download the names at {0} stops", asked, asked));
        rulesChanged();
    }

    /** Gets the streets and other objects with a name at the stops that need them, to compare the names with. */
    private void downloadNames() {
        List<GtfsStop> wanted = toDownload;
        List<LatLon> at = wanted.stream().map(s -> new LatLon(s.getLat(), s.getLon())).toList();
        int asked = at.size();
        IntConsumer progress = done -> SwingUtilities.invokeLater(() ->
            status.setText(tr("Downloading the names: {0} of {1} stops", done, asked)));
        progress.accept(0);
        inBackground(() -> {
            List<GtfsNameScan.Named> streets = new ArrayList<>();
            List<GtfsNameScan.Named> places = new ArrayList<>();
            String problem = "";
            int done = 0;
            while (done < asked && problem.isEmpty() && isDisplayable()) {
                int end = Math.min(asked, done + DOWNLOAD_CHUNK);
                try {
                    DataSet found = StopWayFetcher.fetchNamed(at.subList(done, end), GtfsNameScan.STREET_METRES);
                    streets.addAll(GtfsNameScan.readStreets(found));
                    places.addAll(GtfsNameScan.readPlaces(found));
                    done = end;
                    progress.accept(end);
                } catch (IOException e) {
                    // what came before it is still of use
                    Logging.warn(e);
                    problem = String.valueOf(e.getMessage());
                }
            }
            return new Downloaded(streets, places, done, problem);
        }, result -> {
            if (!result.problem().isEmpty()) {
                new Notification(tr("The names could not be downloaded: {0}", result.problem())).show();
            }
            downloaded.addAll(wanted.subList(0, result.done()));
            names = names.with(result.streets(), result.places());
            look();
        });
    }

    /** Returns the profile with the ticked rules. */
    private GtfsOperatorProfile withTickedRules() {
        List<Integer> chosen = new ArrayList<>();
        for (int i = 0; i < rules.rows.size(); i++) {
            if (rules.ticked[i] && !rules.full[i].isEmpty()) {
                chosen.add(i);
            }
        }
        // the rule for one street goes before those for a word: it is added later, at the front
        chosen.sort((a, b) -> Boolean.compare(!rules.rows.get(a).rule().scope().isGeneral(),
            !rules.rows.get(b).rule().scope().isGeneral()));
        GtfsNameConverter converter = profile.getNameConverter();
        for (int i : chosen) {
            Proposal p = rules.rows.get(i);
            converter = GtfsNameRuleSuggester.add(converter, List.of(edited(p.rule(), rules.full[i])),
                p.example().getStopName(), p.example().getZoneId());
        }
        return chosen.isEmpty() ? profile : profile.withNameConverter(converter);
    }

    /** Returns the rule with the full word the mapper wants. The space that was missing in the feed stays added. */
    static Suggestion edited(Suggestion rule, String full) {
        return new Suggestion(rule.scope(), rule.from(), rule.to().endsWith(" ") ? full + " " : full, rule.pattern());
    }

    /** Looks for OSM names again: the names of the feed are now what the ticked rules make of them. */
    private void rulesChanged() {
        if (scan == null) {
            return;
        }
        GtfsNameScan s = scan;
        GtfsOperatorProfile with = withTickedRules();
        osmStatus.setText(tr("Comparing the names of the stops in OSM..."));
        inBackground(() -> s.renames(with), this::showRenames);
    }

    private void showRenames(List<Rename> found) {
        // what the mapper did in this list stays
        Map<String, String> edited = new LinkedHashMap<>();
        Set<String> wasTicked = new HashSet<>();
        for (int i = 0; i < renames.rows.size(); i++) {
            Rename old = renames.rows.get(i);
            if (!renames.full[i].equals(old.newName())) {
                edited.put(old.oldName(), renames.full[i]);
            }
            if (renames.ticked[i]) {
                wasTicked.add(old.oldName());
            }
        }
        boolean[] ticked = new boolean[found.size()];
        String[] full = new String[found.size()];
        for (int i = 0; i < ticked.length; i++) {
            Rename r = found.get(i);
            ticked[i] = wasTicked.contains(r.oldName());
            full[i] = edited.getOrDefault(r.oldName(), r.newName());
        }
        renames.set(found, ticked, full);
        osmStatus.setText(data == null ? tr("There is no OSM data to compare with.")
            : trn("{0} name with an abbreviation, of the stops in the loaded data.",
                "{0} names with an abbreviation, of the stops in the loaded data.", found.size(), found.size()));
        apply.setEnabled(true);
    }

    private void apply() {
        GtfsOperatorProfile updated = withTickedRules();
        int newRules = updated == profile ? 0
            : updated.getNameConverter().getRuleCount() - profile.getNameConverter().getRuleCount();
        Map<OsmPrimitive, String> corrected = new LinkedHashMap<>();
        for (int i = 0; i < renames.rows.size(); i++) {
            if (renames.ticked[i] && !renames.full[i].isEmpty()) {
                for (OsmStop s : renames.rows.get(i).stops()) {
                    // it can be changed or deleted since it was read
                    if (s.primitive().getDataSet() == data && !s.primitive().isDeleted()
                            && s.name().equals(s.primitive().get("name"))) {
                        corrected.put(s.primitive(), renames.full[i]);
                    }
                }
            }
        }
        if (newRules == 0 && corrected.isEmpty()) {
            new Notification(tr("Tick what has to be written out first.")).show();
            return;
        }
        GtfsOperatorProfile saved = null;
        if (newRules > 0) {
            boolean own = GtfsOperatorProfile.GENERIC.getId().equals(profile.getId()) && target.getSelectedIndex() == 0;
            saved = GtfsNameRuleDialog.saveProfile(this, updated, own, feedName, agencies, routeIds);
            if (saved == null) {
                return;
            }
        }
        dispose();
        // the undo list belongs to the layer that is being edited
        if (data != null && data == MainApplication.getLayerManager().getEditDataSet()) {
            GtfsNameRuleAction.rename(corrected);
        } else if (!corrected.isEmpty()) {
            corrected.clear();
            new Notification(tr("The names in OSM were not changed: another layer is active now.")).show();
        }
        if (saved != null) {
            GtfsNameRuleAction.profileSaved(profile.getId(), saved.getId(), agencies);
        }
        List<String> done = new ArrayList<>();
        if (newRules > 0) {
            done.add(trn("Added {0} rule to the profile ''{1}''.", "Added {0} rules to the profile ''{1}''.", newRules,
                newRules, saved.getName()));
        }
        if (!corrected.isEmpty()) {
            done.add(trn("Corrected the name of {0} stop in OSM.", "Corrected the names of {0} stops in OSM.",
                corrected.size(), corrected.size()));
        }
        if (!done.isEmpty()) {
            new Notification(String.join(" ", done)).show();
        }
    }
}
