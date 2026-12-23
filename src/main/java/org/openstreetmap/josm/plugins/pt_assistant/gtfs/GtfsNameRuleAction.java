// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import javax.swing.SwingUtilities;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Shortcut;

/**
 * Makes a rule for the stop names of a feed out of a selected stop that has an abbreviation in its name, and a selected
 * street that has the full name.
 */
public class GtfsNameRuleAction extends JosmAction {

    /** How far a stop of the feed may be from the selected one, if no reference tells which it is. */
    private static final double MAX_DISTANCE_METRES = 100;

    /**
     * What the dialog is about.
     *
     * @param stop the selected stop
     * @param rawName its name in the feed
     * @param zone its zone in the feed
     * @param inFeed whether the name is from the feed; otherwise it is the name of the OSM stop
     * @param fullName the full name of the street
     * @param stops all stops of the feed
     * @param profile the profile of the feed
     * @param feedName what the feed is called
     * @param agencies the agencies in the feed
     * @param routeIds the routes of the feed
     */
    record Example(OsmPrimitive stop, String rawName, String zone, boolean inFeed, String fullName,
        Collection<GtfsStop> stops, GtfsOperatorProfile profile, String feedName, List<String> agencies,
        List<String> routeIds) {
    }

    private record FeedStops(Collection<GtfsStop> stops, GtfsOperatorProfile profile, String name,
        List<String> agencies, List<String> routeIds) {
    }

    /** What is read from the selected stop on the event dispatch thread, for the search in the feeds. */
    private record StopData(String name, Map<String, String> tags, LatLon at) {
    }

    /** Creates the action. */
    public GtfsNameRuleAction() {
        super(tr("Make a stop name rule from stop and street..."), "dialogs/edit",
            tr("Select a stop with an abbreviation in its name, and the street with the full name: makes a rule that "
                + "writes out the abbreviation in the stop names of the GTFS feed"),
            Shortcut.registerShortcut("pt_assistant:gtfsnamerule",
                tr("Public Transport: {0}", tr("Make a stop name rule from stop and street...")),
                KeyEvent.CHAR_UNDEFINED, Shortcut.NONE), true, "pt_assistant/gtfsnamerule", true);
    }

    @Override
    protected void updateEnabledState() {
        updateEnabledStateOnCurrentSelection();
    }

    @Override
    protected void updateEnabledState(Collection<? extends OsmPrimitive> selection) {
        setEnabled(selection != null && stop(selection) != null && !fullNames(selection).isEmpty());
    }

    private static OsmPrimitive stop(Collection<? extends OsmPrimitive> selection) {
        List<OsmPrimitive> stops = selection.stream().filter(p -> OsmCacheDb.isStop(p) && p.hasKey("name"))
            .collect(Collectors.toList());
        return stops.size() == 1 ? stops.get(0) : null;
    }

    /** Returns the names of what is selected besides stops: first the names, then those in one language. */
    static Set<String> fullNames(Collection<? extends OsmPrimitive> selection) {
        Set<String> names = new LinkedHashSet<>();
        List<OsmPrimitive> others = selection.stream().filter(p -> !OsmCacheDb.isStop(p)).collect(Collectors.toList());
        others.stream().filter(p -> p.hasKey("name")).forEach(p -> names.add(p.get("name")));
        others.forEach(p -> p.getKeys().forEach((k, v) -> {
            if (k.startsWith("name:")) {
                names.add(v);
            }
        }));
        return names;
    }

    /** Returns the names of the streets in the data. */
    static Set<String> streetNames(DataSet data) {
        Set<String> names = new LinkedHashSet<>();
        for (Way w : data.getWays()) {
            if (!w.isDeleted() && w.hasKey("highway") && w.hasKey("name")) {
                names.add(w.get("name"));
            }
        }
        return names;
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        DataSet data = getLayerManager().getEditDataSet();
        OsmPrimitive stop = data == null ? null : stop(data.getSelected());
        Set<String> names = data == null ? Set.of() : fullNames(data.getSelected());
        if (stop == null || names.isEmpty()) {
            new Notification(tr("Select one stop with an abbreviation in its name, and the street with the full name."))
                .show();
            return;
        }
        StopData read = new StopData(stop.get("name"), Map.copyOf(stop.getKeys()),
            stop.getBBox().isValid() ? stop.getBBox().getCenter() : null);
        List<GtfsRelationMatcher.Feed> loaded = GtfsReferenceLookup.loadedFeeds();
        String lastFeed = Config.getPref().get(GtfsBrowserDialog.PREF_LAST_DIR, "");
        DuckDbInstaller.runWithDuckDb(tr("Making a rule for stop names"), () -> MainApplication.worker.submit(() -> {
            try {
                Example example = find(stop, read, names, feeds(loaded, lastFeed));
                SwingUtilities.invokeLater(() -> show(data, example));
            } catch (Exception ex) {
                Logging.error(ex);
                SwingUtilities.invokeLater(() -> new Notification(
                    tr("The stops of the GTFS feed could not be read: {0}", ex.getMessage())).show());
            }
        }));
    }

    /** Reads the stops of the feeds in the GTFS browser; if none is loaded, of the one that was open last. */
    private static List<FeedStops> feeds(List<GtfsRelationMatcher.Feed> loaded, String lastFeed) throws Exception {
        List<FeedStops> out = new ArrayList<>();
        for (GtfsRelationMatcher.Feed f : loaded) {
            out.add(new FeedStops(f.data().loadAllStops().values(), f.profile(), f.source(), f.data().loadAgencyNames(),
                f.lines().stream().map(GtfsLine::getRoutes).flatMap(List::stream).map(GtfsRoute::getRouteId).toList()));
        }
        if (out.isEmpty() && !lastFeed.isBlank() && Path.of(lastFeed).toFile().exists()) {
            DuckDbGtfsFeed feed = DuckDbGtfsFeed.open(Path.of(lastFeed));
            List<GtfsRoute> routes = feed.loadRoutes();
            List<String> agencies = feed.loadAgencyNames();
            out.add(new FeedStops(feed.loadAllStops().values(),
                GtfsOperatorProfile.forFeed(GtfsOperatorProfile.loadAllProfiles(), agencies, routes),
                Path.of(lastFeed).getFileName().toString(), agencies,
                routes.stream().map(GtfsRoute::getRouteId).toList()));
        }
        return out;
    }

    /** Finds the selected stop in the feeds. Returns null if there is no feed. */
    private static Example find(OsmPrimitive stop, StopData read, Set<String> names, List<FeedStops> feeds) {
        FeedStops feed = null;
        GtfsStop match = null;
        for (FeedStops f : feeds) {
            GtfsStop s = match(read.tags(), read.name(), read.at(), f.stops(), f.profile());
            if (s != null) {
                feed = f;
                match = s;
                break;
            }
        }
        if (feed == null) {
            if (feeds.isEmpty()) {
                return null;
            }
            feed = feeds.get(feeds.size() - 1);
        }
        String raw = match == null ? read.name() : match.getStopName();
        String full = GtfsNameRuleSuggester.bestFullName(raw, names);
        return new Example(stop, raw, match == null ? "" : match.getZoneId(), match != null,
            full == null ? names.iterator().next() : full, feed.stops(), feed.profile(), feed.name(), feed.agencies(),
            feed.routeIds());
    }

    /**
     * Finds the stop of the feed that an OSM stop is: by its reference, else the closest one with the same name.
     *
     * @param tags the tags of the OSM stop
     * @param name its name
     * @param at where it is, or null
     * @param stops the stops of the feed
     * @param profile the profile of the feed
     * @return the stop, or null
     */
    static GtfsStop match(Map<String, String> tags, String name, LatLon at, Collection<GtfsStop> stops,
        GtfsOperatorProfile profile) {
        for (String key : profile.getStopRefKeys()) {
            String value = tags.get(key);
            if (value == null || "local_ref".equals(key)) {
                continue;
            }
            Set<String> values = Set.copyOf(List.of(value.split("\\s*;\\s*")));
            GtfsStop byRef = closest(stops.stream().filter(s -> values.contains(s.getStopId())
                || values.contains(profile.stopRef(s))).toList(), at, 5 * MAX_DISTANCE_METRES);
            if (byRef != null) {
                return byRef;
            }
        }
        return closest(stops.stream().filter(s -> s.getStopName().equals(name)
            || distance(s, at) <= MAX_DISTANCE_METRES && profile.normalizeStopName(s).equals(name)).toList(), at,
            MAX_DISTANCE_METRES);
    }

    private static GtfsStop closest(List<GtfsStop> stops, LatLon at, double max) {
        GtfsStop best = null;
        double distance = max;
        for (GtfsStop s : stops) {
            double d = distance(s, at);
            if (d <= distance) {
                best = s;
                distance = d;
            }
        }
        return best;
    }

    private static double distance(GtfsStop s, LatLon at) {
        return at == null || !s.hasValidCoords() ? Double.MAX_VALUE
            : at.greatCircleDistance(new LatLon(s.getLat(), s.getLon()));
    }

    private static void show(DataSet data, Example example) {
        if (example == null) {
            new Notification(tr("Load the GTFS feed of this stop in the GTFS browser first.")).show();
            return;
        }
        if (example.stop().getDataSet() != data || example.stop().isDeleted()) {
            return;
        }
        Set<String> streets = streetNames(data);
        streets.add(example.fullName());
        List<GtfsNameRuleSuggester.Suggestion> rules =
            GtfsNameRuleSuggester.suggest(example.rawName(), example.fullName(), streets);
        if (rules.isEmpty()) {
            new Notification(example.rawName().contains(example.fullName())
                ? tr("The GTFS feed already has the full name ''{0}''. No rule is needed.", example.fullName())
                : tr("''{0}'' does not look like an abbreviation of ''{1}''.", example.rawName(), example.fullName()))
                .show();
            return;
        }
        rules = GtfsNameRuleSuggester.effective(example.profile().getNameConverter(), rules, example.rawName(),
            example.zone());
        if (rules.isEmpty()) {
            new Notification(tr("The profile ''{0}'' already makes ''{1}'' of ''{2}''. No rule is needed.",
                example.profile().getName(),
                example.profile().getNameConverter().convert(example.rawName(), example.zone()), example.rawName()))
                .show();
            return;
        }
        new GtfsNameRuleDialog(MainApplication.getMainFrame(), example, rules, streets).setVisible(true);
    }

    /**
     * Returns the stops in the data that still have the name from before the rule, with the name they get.
     *
     * @param data the OSM data
     * @param example the example the rule was made from
     * @param updated the profile with the rule
     * @return the new names, without the selected stop
     */
    static Map<OsmPrimitive, String> otherStops(DataSet data, Example example, GtfsOperatorProfile updated) {
        Map<String, List<GtfsStop>> changed = new LinkedHashMap<>();
        for (GtfsStop s : example.stops()) {
            String before = example.profile().normalizeStopName(s);
            if (!before.equals(updated.normalizeStopName(s))) {
                changed.computeIfAbsent(before, k -> new ArrayList<>()).add(s);
                if (!before.equals(s.getStopName())) {
                    changed.computeIfAbsent(s.getStopName(), k -> new ArrayList<>()).add(s);
                }
            }
        }
        Map<OsmPrimitive, String> out = new LinkedHashMap<>();
        for (OsmPrimitive p : data.allNonDeletedPrimitives()) {
            if (p == example.stop() || !p.hasKey("name") || !OsmCacheDb.isStop(p) || !p.getBBox().isValid()) {
                continue;
            }
            GtfsStop s = closest(changed.getOrDefault(p.get("name"), List.of()), p.getBBox().getCenter(),
                MAX_DISTANCE_METRES);
            if (s != null) {
                out.put(p, updated.normalizeStopName(s));
            }
        }
        return out;
    }

    /** Gives the stops their new names, as one step to undo. */
    static void rename(Map<OsmPrimitive, String> names) {
        List<Command> commands = new ArrayList<>();
        names.forEach((p, name) -> {
            if (!name.isBlank() && !name.equals(p.get("name"))) {
                commands.add(new ChangePropertyCommand(p, "name", name));
            }
        });
        if (!commands.isEmpty()) {
            UndoRedoHandler.getInstance().add(commands.size() == 1 ? commands.get(0)
                : new SequenceCommand(tr("Write out abbreviations in stop names"), commands));
        }
    }

    /** Lets the open GTFS browsers use the changed profile. */
    static void profileSaved(String oldId, String newId, List<String> agencies) {
        for (Window w : Window.getWindows()) {
            if (w instanceof GtfsBrowserDialog && w.isDisplayable()) {
                ((GtfsBrowserDialog) w).profileSaved(oldId, newId, agencies);
            }
        }
    }
}
