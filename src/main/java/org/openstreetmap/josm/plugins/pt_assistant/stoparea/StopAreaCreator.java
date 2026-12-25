// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopSurroundingsFetcher;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.tools.Logging;

/**
 * Makes the stop_area relations that the mapper wants for some stops. First it downloads what is around the stops,
 * as a relation or a bench that is not loaded would be missed.
 */
public final class StopAreaCreator {

    private StopAreaCreator() {
    }

    /**
     * Makes the relations for the stops of routes that were just added or updated, if the mapper wants them there.
     *
     * @param layer the layer they are in
     * @param changed what was changed; only the routes count
     */
    public static void afterRoutes(OsmDataLayer layer, Collection<? extends OsmPrimitive> changed) {
        List<OsmPrimitive> stops = stopsOf(changed.stream()
            .filter(p -> p instanceof Relation && p.isUsable() && p.hasTag("type", "route")).toList());
        create(layer, stops, false);
    }

    /** Returns the stops among some objects, and those of the routes and stop areas among them. */
    static List<OsmPrimitive> stopsOf(Collection<? extends OsmPrimitive> selection) {
        Set<OsmPrimitive> stops = new LinkedHashSet<>();
        for (OsmPrimitive p : selection) {
            if (StopRoles.kindOf(new RelationMember("", p)) != null) {
                stops.add(p);
            } else if (p instanceof Relation r && (r.hasTag("type", "route") || StopUtils.isStopArea(r))) {
                r.getMembers().stream().filter(m -> m.getMember().isUsable() && StopRoles.kindOf(m) != null)
                    .forEach(m -> stops.add(m.getMember()));
            }
        }
        return new ArrayList<>(stops);
    }

    /** Returns the stops by what the mapper wants for them; without the ones for which that is not known. */
    static Map<StopAreaStyle, List<OsmPrimitive>> byStyle(Collection<? extends OsmPrimitive> stops) {
        Map<StopAreaStyle, List<OsmPrimitive>> out = new EnumMap<>(StopAreaStyle.class);
        if (MappingAreas.all().isEmpty()) {
            return out;
        }
        Map<String, GtfsOperatorProfile> profiles = GtfsOperatorProfile.loadAllProfiles().stream()
            .collect(Collectors.toMap(GtfsOperatorProfile::getId, p -> p, (a, b) -> b));
        for (OsmPrimitive stop : stops) {
            MappingArea area = MappingAreas.of(stop, profiles);
            if (area != null && area.stopAreas() != null) {
                out.computeIfAbsent(area.stopAreas(), k -> new ArrayList<>()).add(stop);
            }
        }
        return out;
    }

    /**
     * Makes the relations for some stops.
     *
     * @param layer the layer they are in
     * @param stops the stops
     * @param asked whether the mapper asked for it, and wants to know if there is nothing to do
     */
    static void create(OsmDataLayer layer, List<OsmPrimitive> stops, boolean asked) {
        Map<StopAreaStyle, List<OsmPrimitive>> byStyle = byStyle(stops);
        byStyle.remove(StopAreaStyle.NONE);
        if (byStyle.isEmpty()) {
            if (asked) {
                say(tr("You chose to have no stop areas here. That can be changed with ''{0}'' in the menu Public Transport.",
                    tr("Settings for this area...")), JOptionPane.INFORMATION_MESSAGE);
            }
            return;
        }
        List<OsmPrimitive> wanted = byStyle.values().stream().flatMap(List::stream).toList();
        MainApplication.worker.submit(() -> {
            try {
                DataSet around = StopSurroundingsFetcher.fetch(wanted, StopAreas.GROUP_METRES, StopAreas.FURNITURE_METRES);
                GuiHelper.runInEDT(() -> finish(layer, byStyle, around, asked));
            } catch (IOException | RuntimeException e) {
                Logging.warn(e);
                // without that, relations that exist would be made again
                GuiHelper.runInEDT(() -> say(tr("No stop areas were made, as what is around the stops could not be "
                    + "downloaded: {0}\nSelect the routes or stops and choose ''{1}'' to try again.", e.getMessage(),
                    tr("Create stop areas")), JOptionPane.WARNING_MESSAGE));
            }
        });
    }

    private static void finish(OsmDataLayer layer, Map<StopAreaStyle, List<OsmPrimitive>> byStyle, DataSet around,
            boolean asked) {
        if (!MainApplication.getLayerManager().containsLayer(layer)) {
            return;
        }
        DataSet ds = layer.getDataSet();
        layer.mergeFrom(around);
        List<StopAreas> plans = new ArrayList<>();
        byStyle.forEach((style, stops) -> plans.add(StopAreas.of(ds,
            stops.stream().filter(p -> p.isUsable() && p.getDataSet() == ds).toList(), style)));
        List<StopAreas.Doubt> doubts = plans.stream().flatMap(p -> p.doubts().stream()).toList();
        List<StopAreas.Doubt> excluded = List.of();
        if (!doubts.isEmpty()) {
            excluded = StopAreaReview.ask(MainApplication.getMainFrame(), doubts);
            if (excluded == null) {
                return;
            }
        }
        apply(ds, plans, excluded, asked);
    }

    /** Executes the commands as one that can be undone, and tells what was done. */
    static void apply(DataSet ds, List<StopAreas> plans, List<StopAreas.Doubt> excluded, boolean asked) {
        List<Command> commands = new ArrayList<>();
        List<Relation> relations = new ArrayList<>();
        int created = 0;
        int completed = 0;
        int grouped = 0;
        for (StopAreas plan : plans) {
            StopAreas.Outcome outcome = plan.outcome(excluded);
            commands.addAll(outcome.commands());
            relations.addAll(outcome.relations());
            created += outcome.created();
            completed += outcome.completed();
            grouped += outcome.grouped();
        }
        if (commands.isEmpty()) {
            if (asked) {
                say(tr("These stops need no stop areas, or have them already."), JOptionPane.INFORMATION_MESSAGE);
            }
            return;
        }
        UndoRedoHandler.getInstance().add(new SequenceCommand(tr("Create stop areas"), commands));
        if (asked) {
            ds.setSelected(relations);
        }
        List<String> lines = new ArrayList<>();
        if (created > 0) {
            lines.add(trn("{0} stop area was made.", "{0} stop areas were made.", created, created));
        }
        if (completed > 0) {
            lines.add(trn("{0} stop area got the members it lacked.", "{0} stop areas got the members they lacked.",
                completed, completed));
        }
        if (grouped > 0) {
            lines.add(trn("{0} group of stop areas was made or completed.",
                "{0} groups of stop areas were made or completed.", grouped, grouped));
        }
        say(String.join("\n", lines), JOptionPane.INFORMATION_MESSAGE);
    }

    private static void say(String text, int icon) {
        new Notification(text).setIcon(icon).setDuration(Notification.TIME_LONG).show();
    }
}
