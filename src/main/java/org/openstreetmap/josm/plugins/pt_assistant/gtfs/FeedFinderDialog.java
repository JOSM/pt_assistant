// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.download.DownloadDialog;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.FeedCatalog.Feed;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.FeedCatalog.Key;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.OpenBrowser;

/** Lists the GTFS feeds for the area on the map, with where to download them and where their licence is. */
class FeedFinderDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    private final transient Supplier<Bounds> area;
    private transient FeedCatalog catalog;
    private transient PtnaFeedCodes codes = PtnaFeedCodes.none();
    private boolean codesMissing;

    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JLabel status = new JLabel(" ");
    private final JTextArea details = new JTextArea(6, 60);
    private final JButton searchBtn = new JButton(tr("Search the map view again"));
    private final JButton downloadBtn = new JButton(tr("Download"));
    private final JButton copyBtn = new JButton(tr("Download the copy"));
    private final JButton keyBtn = new JButton(tr("Get a key"));
    private final JButton licenceBtn = new JButton(tr("Licence"));
    private final JButton ptnaBtn = new JButton("PTNA");

    /** Returns the title of the dialog, which is also what the button to open it says. */
    static String title() {
        return tr("Find a feed for this area");
    }

    FeedFinderDialog(Window owner) {
        this(owner, FeedFinderDialog::shownArea);
    }

    /**
     * Creates the dialog.
     *
     * @param owner the window it belongs to
     * @param area gives the area to look in, or null
     */
    FeedFinderDialog(Window owner, Supplier<Bounds> area) {
        super(owner, title(), ModalityType.MODELESS);
        this.area = area;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        JTextArea intro = text(new JTextArea(tr("These feeds are in the catalogue of the Mobility Database, those for the "
            + "smallest area first. After the download, open the file with ''{0}''. A feed that can be downloaded cannot "
            + "always be used for OSM: read its licence first.", tr("Browse..."))));
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoCreateRowSorter(true);
        DefaultTableCellRenderer plain = new DefaultTableCellRenderer();
        plain.putClientProperty("html.disable", Boolean.TRUE);
        table.setDefaultRenderer(Object.class, plain);
        int[] widths = {330, 210, 55, 110, 65, 45, 65, 140};
        for (int i = 0; i < widths.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        table.getSelectionModel().addListSelectionListener(e -> showSelected());
        text(details);

        downloadBtn.addActionListener(e -> open(selected().download(), true));
        copyBtn.setToolTipText(tr("The latest copy that the Mobility Database made of this feed, which needs no key"));
        copyBtn.addActionListener(e -> open(selected().copy(), true));
        keyBtn.addActionListener(e -> open(selected().keyPage(), false));
        licenceBtn.addActionListener(e -> open(selected().licence(), false));
        ptnaBtn.setToolTipText(tr("What PTNA says about this feed and its licence"));
        ptnaBtn.addActionListener(e -> PtnaLinks.open(PtnaLinks.feed(codes.of(selected()))));
        searchBtn.addActionListener(e -> search());
        JButton closeBtn = new JButton(tr("Close"));
        closeBtn.addActionListener(e -> dispose());

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        List.of(downloadBtn, copyBtn, keyBtn, licenceBtn, ptnaBtn).forEach(left::add);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        right.add(searchBtn);
        right.add(closeBtn);
        JPanel buttons = new JPanel(new BorderLayout());
        buttons.add(left, BorderLayout.WEST);
        buttons.add(right, BorderLayout.EAST);
        JPanel bottom = new JPanel(new BorderLayout(4, 6));
        bottom.add(status, BorderLayout.NORTH);
        JScrollPane detailsScroll = new JScrollPane(details);
        detailsScroll.setMinimumSize(new Dimension(100, 90));
        bottom.add(detailsScroll, BorderLayout.CENTER);
        bottom.add(buttons, BorderLayout.SOUTH);

        JPanel content = new JPanel(new BorderLayout(6, 6));
        content.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        content.add(intro, BorderLayout.NORTH);
        content.add(new JScrollPane(table), BorderLayout.CENTER);
        content.add(bottom, BorderLayout.SOUTH);
        setContentPane(content);
        setPreferredSize(new Dimension(1060, 620));
        pack();
        setLocationRelativeTo(owner);
        showSelected();
    }

    private static JTextArea text(JTextArea area) {
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setOpaque(false);
        return area;
    }

    /** Gets the list of feeds and shows those for the area. */
    void load() {
        searchBtn.setEnabled(false);
        status.setText(tr("Getting the list of feeds..."));
        new SwingWorker<FeedCatalog, Void>() {
            private PtnaFeedCodes found;

            @Override
            protected FeedCatalog doInBackground() throws IOException {
                FeedCatalog read = FeedCatalog.load();
                try {
                    found = PtnaFeedCodes.load();
                } catch (IOException e) {
                    // the feeds can be used without it
                    Logging.warn(e);
                }
                return read;
            }

            @Override
            protected void done() {
                searchBtn.setEnabled(true);
                try {
                    FeedCatalog read = get();
                    show(read, found);
                } catch (InterruptedException | ExecutionException e) {
                    Logging.warn(e);
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    status.setText(tr("Could not get the list of feeds: {0}", cause.getMessage()));
                }
            }
        }.execute();
    }

    /**
     * Shows the feeds for the area.
     *
     * @param read all feeds
     * @param found the codes of PTNA, or null if they could not be read
     */
    void show(FeedCatalog read, PtnaFeedCodes found) {
        catalog = read;
        codesMissing = found == null;
        codes = found == null ? PtnaFeedCodes.none() : found;
        search();
    }

    private void search() {
        if (catalog == null) {
            load();
            return;
        }
        Bounds where = area.get();
        model.set(where == null ? List.of() : catalog.in(where));
        if (where == null) {
            status.setText(tr("Show the area on the map first, then search again."));
            return;
        }
        int count = model.getRowCount();
        String text = count == 0 ? tr("No feed is known for this area.")
            : trn("{0} feed for this area", "{0} feeds for this area", count, count);
        status.setText(codesMissing ? text + " — " + tr("the codes of PTNA could not be read") : text);
        if (count > 0) {
            table.setRowSelectionInterval(0, 0);
        }
    }

    /** Returns the area on the map, or without a map the one that was last downloaded. */
    private static Bounds shownArea() {
        return MainApplication.isDisplayingMapView() ? MainApplication.getMap().mapView.getRealBounds()
            : DownloadDialog.getSavedDownloadBounds();
    }

    private Feed selected() {
        int row = table.getSelectedRow();
        return row < 0 ? null : model.feeds.get(table.convertRowIndexToModel(row));
    }

    private void open(String url, boolean isFeed) {
        if (isFeed) {
            ChosenFeeds.remember(selected(), codes.of(selected()), url, System.currentTimeMillis());
        }
        OpenBrowser.displayUrl(url);
    }

    private void showSelected() {
        Feed feed = selected();
        downloadBtn.setEnabled(feed != null && feed.key() == Key.NONE);
        downloadBtn.setToolTipText(feed == null ? null : feed.key() == Key.NONE ? feed.download()
            : tr("This address needs a key"));
        copyBtn.setEnabled(feed != null && !feed.copy().isEmpty());
        keyBtn.setEnabled(feed != null && feed.key() != Key.NONE && !feed.keyPage().isEmpty());
        keyBtn.setToolTipText(feed == null || feed.keyPage().isEmpty() ? null : feed.keyPage());
        licenceBtn.setEnabled(feed != null && !feed.licence().isEmpty());
        licenceBtn.setToolTipText(feed == null || feed.licence().isEmpty() ? null : feed.licence());
        ptnaBtn.setEnabled(feed != null && !codes.of(feed).isEmpty());
        details.setText(feed == null ? "" : describe(feed));
        details.setCaretPosition(0);
    }

    private String describe(Feed feed) {
        List<String> lines = new ArrayList<>();
        lines.add(tr("Address: {0}", feed.download()));
        String name = feed.keyName().isEmpty() ? "?" : feed.keyName();
        if (feed.key() == Key.IN_ADDRESS) {
            lines.add(tr("This address needs a key, in the parameter {0} behind it.", name));
        } else if (feed.key() == Key.IN_HEADER) {
            lines.add(tr("This address needs a key, in the HTTP header {0}. A web browser cannot send that.", name));
        }
        lines.add(feed.licence().isEmpty()
            ? tr("Licence: the catalogue does not know it. Ask the publisher whether the data can be used for OSM.")
            : tr("Licence: {0}", feed.licence()));
        if (Boolean.FALSE.equals(feed.shapes())) {
            lines.add(tr("Without shapes there are no GPX tracks of the lines."));
        }
        String code = codes.of(feed);
        if (!code.isEmpty()) {
            lines.add(tr("Code of the feed on PTNA: {0}. ''{1}'' fills it in after you open the file.", code,
                tr("Set up feed...")));
        }
        if (!feed.note().isEmpty()) {
            lines.add(tr("Note: {0}", feed.note()));
        }
        return String.join("\n", lines);
    }

    /** The feeds, one in each row. */
    private final class Model extends AbstractTableModel {
        private static final long serialVersionUID = 1L;

        private final String[] columns = {tr("Feed"), tr("Place"), tr("Country"), tr("Area"), tr("Shapes"), tr("Key"),
            tr("Licence"), tr("Code on PTNA")};
        private transient List<Feed> feeds = List.of();

        void set(List<Feed> found) {
            feeds = found;
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return feeds.size();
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
            return column == 3 ? Size.class : String.class;
        }

        @Override
        public Object getValueAt(int row, int column) {
            Feed feed = feeds.get(row);
            return switch (column) {
                case 0 -> feed.title();
                case 1 -> feed.place();
                case 2 -> feed.country();
                case 3 -> new Size(feed);
                case 4 -> feed.shapes() == null ? "?" : feed.shapes() ? tr("yes") : tr("no");
                case 5 -> feed.key() == Key.NONE ? tr("no") : tr("yes");
                case 6 -> feed.licence().isEmpty() ? "?" : tr("link");
                default -> codes.of(feed);
            };
        }
    }

    /** The size of the area of a feed, which is sorted by how large it is. */
    private record Size(Feed feed) implements Comparable<Size> {
        @Override
        public int compareTo(Size other) {
            return Double.compare(feed.area(), other.feed.area());
        }

        @Override
        public String toString() {
            return feed.box() == null ? "?"
                : tr("{0} × {1} km", Math.max(1, Math.round(feed.widthKm())), Math.max(1, Math.round(feed.heightKm())));
        }
    }
}
