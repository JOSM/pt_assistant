// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.GridBagLayout;
import java.util.List;
import java.util.function.Consumer;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

import org.openstreetmap.josm.tools.GBC;

/** The choices for {@link GtfsFeedTags}, with an example. */
class FeedTagsPanel extends JPanel {
    /** In the order of the texts below. */
    private static final List<GtfsFeedTags.Style> STYLES = List.of(GtfsFeedTags.Style.values());


    private static final long serialVersionUID = 1L;

    private final JComboBox<String> style = new JComboBox<>(new String[] {tr("only the ids, without the feed"),
        tr("the ids, and the feed in gtfs:feed"), tr("the ids, with the feed behind each key")});
    private final JTextField code = new JTextField(20);
    private final JLabel example = new JLabel(" ");

    /**
     * Creates the panel.
     *
     * @param tags what is chosen at first
     * @param changed gets every new choice
     */
    FeedTagsPanel(GtfsFeedTags tags, Consumer<GtfsFeedTags> changed) {
        super(new GridBagLayout());
        style.setSelectedIndex(STYLES.indexOf(tags.style()));
        code.setText(tags.feedCode());
        code.setToolTipText(tr("The code that PTNA has for this feed: the country, a hyphen and a name"));
        example.putClientProperty("html.disable", true);
        JButton feeds = new JButton(tr("Look it up on PTNA"));
        feeds.setToolTipText(PtnaLinks.FEEDS);
        feeds.addActionListener(e -> PtnaLinks.open(PtnaLinks.FEEDS));
        add(new JLabel(tr("GTFS tags of routes:")), GBC.std().insets(4, 4, 8, 4));
        add(style, GBC.eol().insets(0, 4, 4, 4));
        add(new JLabel(tr("Code of the feed:")), GBC.std().insets(4, 4, 8, 4));
        add(code, GBC.std().insets(0, 4, 4, 4));
        add(feeds, GBC.eol().insets(0, 4, 4, 4));
        add(new JLabel(tr("Example:")), GBC.std().insets(4, 4, 8, 8));
        add(example, GBC.eol().insets(0, 4, 4, 8));
        Runnable update = () -> {
            showExample();
            changed.accept(get());
        };
        style.addActionListener(e -> update.run());
        code.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                update.run();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                update.run();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                update.run();
            }
        });
        showExample();
    }

    private void showExample() {
        GtfsFeedTags tags = get();
        example.setText(tags.style() == GtfsFeedTags.Style.IDS_ONLY || tags.namesFeed() ? tags.example()
            : tr("Without a code such as SE-Samtrafiken, routes only get the ids"));
    }

    /** Returns what is chosen. */
    GtfsFeedTags get() {
        return new GtfsFeedTags(STYLES.get(style.getSelectedIndex()), code.getText());
    }

    /** Returns what this is about, for a page or a tooltip. */
    static String introduction() {
        return tr("Routes get the ids of their line and shape in GTFS. An id only means something together with the feed it "
            + "is from. PTNA, a website that checks the public transport in OSM, has a code for each feed it knows. With "
            + "that code in the tags, PTNA can compare the routes with GTFS. They then also get gtfs:trip_id:sample: the "
            + "id of one trip in the feed that calls at the stops of this route, as an example of all trips that do.");
    }
}
