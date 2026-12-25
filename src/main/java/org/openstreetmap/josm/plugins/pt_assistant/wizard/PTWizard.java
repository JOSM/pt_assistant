// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.wizard;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.GraphicsEnvironment;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;

import org.openstreetmap.josm.data.preferences.BooleanProperty;
import org.openstreetmap.josm.data.preferences.ListProperty;
import org.openstreetmap.josm.data.preferences.sources.SourceEntry;
import org.openstreetmap.josm.data.preferences.sources.SourceType;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.mappaint.MapPaintStyles;
import org.openstreetmap.josm.gui.preferences.ToolbarPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.RouteNamesPage;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PluginInstaller;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.GBC;

/**
 * Sets up JOSM for mapping public transport, cycling and hiking routes: other plugins, map styles, toolbar buttons,
 * Overpass queries and settings.
 */
public final class PTWizard {

    /** Whether the wizard was finished once. After that it no longer suggests what the mapper left out. */
    static final BooleanProperty DONE = new BooleanProperty("pt_assistant.wizard.done", false);
    /** Whether the mapper was told about the wizard. */
    static final BooleanProperty OFFERED = new BooleanProperty("pt_assistant.wizard.offered", false);
    private static final ListProperty TOPICS = new ListProperty("pt_assistant.wizard.topics",
        // JOSM looks for null in the list, which that of List.of does not allow
        new ArrayList<>(List.of(Topic.PUBLIC_TRANSPORT.name())));

    private static final String STYLE_URL = "https://josm.openstreetmap.de/josmfile?page=Styles/%s&zip=1";
    private static final Set<Topic> ALL = EnumSet.allOf(Topic.class);
    private static final Set<Topic> PT = Set.of(Topic.PUBLIC_TRANSPORT);

    private PTWizard() {
    }

    /**
     * Shows the wizard.
     *
     * @param owner the window it belongs to
     */
    public static void show(Window owner) {
        OFFERED.put(true);
        Set<Topic> topics = EnumSet.noneOf(Topic.class);
        for (Topic t : Topic.values()) {
            if (TOPICS.get().contains(t.name())) {
                topics.add(t);
            }
        }
        new WizardDialog(owner, tr("PT Wizard"), pages(topics, !DONE.get()), () -> {
            DONE.put(true);
            TOPICS.put(topics.stream().map(Topic::name).toList());
        }).setVisible(true);
    }

    /** Tells the mapper once that there is a wizard. Nothing is set up without being asked. */
    public static void offerOnce() {
        if (OFFERED.get() || GraphicsEnvironment.isHeadless()) {
            return;
        }
        OFFERED.put(true);
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setOpaque(false);
        panel.add(new JLabel(tr("PT Assistant can set up JOSM for mapping public transport, cycling and hiking routes.")),
            GBC.eol());
        JButton open = new JButton(tr("Open the PT Wizard..."));
        open.addActionListener(e -> show(MainApplication.getMainFrame()));
        panel.add(open, GBC.eol().insets(0, 6, 0, 0));
        new Notification().setContent(panel).setDuration(Notification.TIME_VERY_LONG).show();
    }

    /**
     * Makes the pages.
     *
     * @param topics what the mapper wants to map; the first page changes it
     * @param suggest whether to tick what JOSM does not have yet
     * @return the pages
     */
    static List<WizardPage> pages(Set<Topic> topics, boolean suggest) {
        ChoicePage plugins = new ChoicePage(tr("Plugins"), tr("Other JOSM plugins that go well with this one."),
            plugins(), topics, suggest);
        ChoicePage styles = new ChoicePage(tr("Map styles"),
            tr("Styles that show routes and stops on the map. They can be turned on and off in the Map Paint Styles window."),
            styles(), topics, suggest);
        ChoicePage toolbar = new ChoicePage(tr("Toolbar"), tr("Buttons to add to the toolbar."), toolbar(), topics,
            suggest);
        ChoicePage queries = new ChoicePage(tr("Overpass queries"),
            tr("Queries for the window Download from Overpass API. Each downloads one kind of data in the chosen area."),
            OverpassQueries.items(), topics, suggest);
        SettingsPage settings = new SettingsPage(suggest);
        Runnable changed = () -> {
            List.of(plugins, styles, toolbar, queries).forEach(ChoicePage::topicsChanged);
            if (suggest && !PTProperties.INCLUDE_NON_PT_ROUTES.get()) {
                settings.select(PTProperties.INCLUDE_NON_PT_ROUTES,
                    topics.contains(Topic.CYCLING) || topics.contains(Topic.HIKING));
            }
        };
        return List.of(new TopicPage(topics, changed), plugins, styles, toolbar, queries, new RouteNamesPage(), settings);
    }

    /** The first page: what the mapper wants to map. */
    private static final class TopicPage implements WizardPage {
        private final JPanel panel = new JPanel(new GridBagLayout());

        TopicPage(Set<Topic> topics, Runnable changed) {
            panel.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
            panel.add(WizardDialog.text(tr("This wizard sets up JOSM for working on routes. Nothing changes before you "
                + "click Finish on the last page, which lists everything that will be changed.")),
                GBC.eol().fill(GBC.HORIZONTAL));
            panel.add(WizardDialog.text(tr("What do you want to map?")), GBC.eol().fill(GBC.HORIZONTAL));
            for (Topic topic : Topic.values()) {
                JCheckBox box = new JCheckBox(topic.getLabel(), topics.contains(topic));
                box.addActionListener(e -> {
                    if (box.isSelected()) {
                        topics.add(topic);
                    } else {
                        topics.remove(topic);
                    }
                    changed.run();
                });
                panel.add(box, GBC.eol().insets(8, 0, 0, 0));
            }
            panel.add(WizardDialog.text(tr("GTFS feeds have settings of their own: open one with Public Transport, "
                + "GTFS Browser. For an area without a feed, choose ''{0}'' in the same menu.", tr("Settings for this area..."))), GBC.eol().insets(0, 10, 0, 0).fill(GBC.HORIZONTAL));
            panel.add(new JPanel(), GBC.eol().fill(GBC.BOTH));
        }

        @Override
        public String getTitle() {
            return tr("What to map");
        }

        @Override
        public JComponent getComponent() {
            return panel;
        }

        @Override
        public List<Change> getChanges() {
            return List.of();
        }
    }

    private static List<ChoicePage.Item> plugins() {
        return List.of(
            plugin("duckdb-geoparquet", PT, tr("Needed for the GTFS browser, and for the cache that knows the routes and "
                + "stops you downloaded before.")),
            plugin("todo", ALL, tr("A list of objects to go through one by one, for example all the stops of a route.")),
            plugin("utilsplugin2", ALL, tr("More tools to select and edit, for example all the ways between two others.")));
    }

    private static ChoicePage.Item plugin(String name, Set<Topic> topics, String description) {
        return new ChoicePage.Item(name, description, topics, PluginInstaller.isLoaded(name),
            new WizardPage.Change(tr("Install the plugin ''{0}''", name), () -> PluginInstaller.install(name)), null);
    }

    private static List<ChoicePage.Item> styles() {
        return List.of(
            style("PublicTransport", "Public Transport", PT, tr("Shows stops, platforms and routes.")),
            style("PublicTransportV2", "Public Transport v2", PT,
                tr("Shows stop areas in colour, and a warning triangle on each stop that is in none. For those who want a "
                    + "stop area for every stop.")),
            style("NumberedCycleNodeNetworks", "Numbered Cycle Node Networks", Set.of(Topic.CYCLING),
                tr("Highlights the numbered nodes and the routes between them.")),
            style("NumberedWalkingNodeNetworks", "Numbered Walking Node Networks", Set.of(Topic.HIKING),
                tr("Highlights the numbered nodes and the routes between them.")));
    }

    private static ChoicePage.Item style(String page, String title, Set<Topic> topics, String description) {
        SourceEntry present = MapPaintStyles.getStyles().getStyleSources().stream()
            .filter(s -> isStyle(s, page)).findFirst().orElse(null);
        return new ChoicePage.Item(title, description, topics, present != null,
            new WizardPage.Change(tr("Add the map style ''{0}''", title), () -> addStyle(page, title)),
            new WizardPage.Change(tr("Remove the map style ''{0}''", title), () -> MapPaintStyles.removeStyle(present)));
    }

    /**
     * Returns whether a map style is the one of that page of the JOSM wiki.
     *
     * @param style a map style
     * @param page the name of the page, without Styles/
     */
    public static boolean isStyle(SourceEntry style, String page) {
        return style.url != null && style.url.matches(".*[?&]page=Styles/" + page + "(&.*)?");
    }

    /**
     * Adds a map style of the JOSM wiki.
     *
     * @param page the name of the page, without Styles/
     * @param title how it is called in JOSM
     */
    public static void addStyle(String page, String title) {
        MapPaintStyles.addStyle(new SourceEntry(SourceType.MAP_PAINT_STYLE, String.format(STYLE_URL, page), null, title,
            true));
    }

    private static List<ChoicePage.Item> toolbar() {
        return List.of(
            button("icons/sortptroutemembers", tr("Sort PT Route Members"), PT,
                tr("Puts the stops and ways of the selected routes in order.")),
            button("icons/splitroundabout", tr("Split Roundabout"), ALL,
                tr("Splits the selected roundabout where the routes enter and leave it.")),
            button("pt_assistant/gtfsbrowser", tr("GTFS Browser..."), PT,
                tr("Opens the timetable data of an operator, to compare it with the routes in OSM.")));
    }

    private static ChoicePage.Item button(String id, String label, Set<Topic> topics, String description) {
        return new ChoicePage.Item(label, description, topics, ToolbarPreferences.getToolString().contains(id),
            new WizardPage.Change(tr("Add the button ''{0}'' to the toolbar", label), () -> changeToolbar(id, true)),
            new WizardPage.Change(tr("Remove the button ''{0}'' from the toolbar", label), () -> changeToolbar(id, false)));
    }

    static void changeToolbar(String id, boolean add) {
        List<String> buttons = new ArrayList<>(ToolbarPreferences.getToolString());
        if (add && !buttons.contains(id)) {
            buttons.add(id);
        } else if (!add) {
            buttons.remove(id);
        }
        Config.getPref().putList("toolbar", buttons);
        if (MainApplication.getToolbar() != null) {
            MainApplication.getToolbar().refreshToolbarControl();
        }
    }
}
