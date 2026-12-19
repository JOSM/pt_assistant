// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.Component;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.actions.downloadtasks.DownloadOsmTask;
import org.openstreetmap.josm.actions.downloadtasks.DownloadParams;
import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.command.SplitWayCommand;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.io.NetworkManager;
import org.openstreetmap.josm.io.OnlineResource;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxReroute;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxReroute.Section;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxReroute.Step;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.ComparisonResult;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.tools.Logging;

/**
 * "Reroute along the track": replaces the stretches of a route that leave its GPX track by the roads along the track,
 * downloading those roads first when they are not loaded, splitting ways where the new path enters or leaves them
 * partway. One undoable command.
 */
final class GpxRerouteSupport {

    private GpxRerouteSupport() {
        // static only
    }

    private record Planned(Section section, List<Step> path, double deviation) {
        boolean ok() {
            return path != null && deviation <= GpxReroute.MAX_PATH_DEVIATION_METRES;
        }
    }

    /**
     * Plans, asks and applies. Call on the EDT.
     *
     * @param done receives the route compared again after a change (not called when nothing changes)
     */
    static void reroute(Component parent, ComparisonResult result, Consumer<ComparisonResult> done) {
        reroute(parent, result, done, false);
    }

    private static void reroute(Component parent, ComparisonResult result, Consumer<ComparisonResult> done,
            boolean afterDownload) {
        Relation route = result.relation();
        DataSet ds = route.getDataSet();
        if (ds == null || route.isDeleted()) {
            return;
        }
        Trip trip = PtNetwork.build(List.of(route)).trip(route);
        if (trip == null) {
            new Notification(tr("The route has no complete ways to compare.")).show();
            return;
        }
        List<Section> sections = GpxReroute.sections(ds, route, trip, result);
        if (sections.isEmpty()) {
            new Notification(tr("No stretch of the route leaves its GPX track between ways that follow it."))
                    .setIcon(JOptionPane.INFORMATION_MESSAGE).show();
            return;
        }
        List<Planned> plans = new ArrayList<>();
        for (Section s : sections) {
            List<Step> path = GpxReroute.path(ds, route, s);
            plans.add(new Planned(s, path, path == null ? Double.MAX_VALUE : GpxReroute.maxDeviation(path, s.track())));
        }

        // the roads along the track may not be loaded: download them once, then plan again
        if (!afterDownload && plans.stream().anyMatch(p -> !p.ok())
                && !NetworkManager.isOffline(OnlineResource.OSM_API)) {
            List<Bounds> pieces = new ArrayList<>();
            for (Planned p : plans) {
                if (!p.ok()) {
                    pieces.addAll(new GpxGuide(p.section().track()).downloadPieces(ds.getDataSourceArea()));
                }
            }
            OsmDataLayer layer = MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class).stream()
                    .filter(l -> l.getDataSet() == ds).findFirst().orElse(null);
            if (!pieces.isEmpty() && layer != null) {
                download(layer, pieces, () -> reroute(parent, result, done, true));
                return;
            }
        }

        List<Planned> usable = plans.stream().filter(Planned::ok).toList();
        if (usable.isEmpty()) {
            JOptionPane.showMessageDialog(parent, trn("The route leaves its GPX track in {0} place, but the loaded "
                    + "roads do not lead along the track there. Download the area along the track and try again.",
                    "The route leaves its GPX track in {0} places, but the loaded "
                    + "roads do not lead along the track there. Download the area along the track and try again.",
                    plans.size(), plans.size()), tr("Reroute along the GPX track"), JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (!confirm(parent, route, plans)) {
            return;
        }
        apply(route, usable);
        ComparisonResult again = GpxRouteComparison.compareToTrack(ComposedBusRoutes.build(List.of(route)),
                result.track(), GpxRouteComparison.DEFAULT_WAY_THRESHOLD_METRES,
                GpxRouteComparison.DEFAULT_STOP_THRESHOLD_METRES);
        done.accept(again != null ? again : result);
    }

    /**
     * Plans and applies without asking or downloading: for tests and checks on real data.
     *
     * @return the number of stretches rerouted
     */
    static int rerouteLoaded(ComparisonResult result) {
        Relation route = result.relation();
        Trip trip = PtNetwork.build(List.of(route)).trip(route);
        if (trip == null) {
            return 0;
        }
        List<Planned> usable = new ArrayList<>();
        for (Section s : GpxReroute.sections(route.getDataSet(), route, trip, result)) {
            List<Step> path = GpxReroute.path(route.getDataSet(), route, s);
            Planned p = new Planned(s, path, path == null ? Double.MAX_VALUE : GpxReroute.maxDeviation(path, s.track()));
            if (p.ok()) {
                usable.add(p);
            }
        }
        if (!usable.isEmpty()) {
            apply(route, usable);
        }
        return usable.size();
    }

    /** Downloads the areas into the layer one after the other, then runs {@code then} on the EDT. */
    private static void download(OsmDataLayer layer, List<Bounds> pieces, Runnable then) {
        MainApplication.getLayerManager().setActiveLayer(layer);
        new Notification(trn("Downloading {0} area along the GPX track…", "Downloading {0} areas along the GPX track…",
                pieces.size(), pieces.size())).setIcon(JOptionPane.INFORMATION_MESSAGE).show();
        List<Future<?>> futures = new ArrayList<>();
        for (Bounds b : pieces) {
            futures.add(new DownloadOsmTask().download(new DownloadParams(), b, null));
        }
        MainApplication.worker.submit(() -> {
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (java.util.concurrent.ExecutionException e) {
                    Logging.warn(e);
                }
            }
            GuiHelper.runInEDT(then);
        });
    }

    private static boolean confirm(Component parent, Relation route, List<Planned> plans) {
        Set<OsmPrimitive> show = new LinkedHashSet<>();
        StringBuilder text = new StringBuilder(tr("Put {0} back on its GPX track:",
                route.getDisplayName(DefaultNameFormatter.getInstance())));
        int skipped = 0;
        for (Planned p : plans) {
            if (!p.ok()) {
                skipped++;
                continue;
            }
            show.addAll(p.section().remove());
            p.path().forEach(s -> show.add(s.way()));
            long splits = p.path().stream().filter(s -> !s.splitNodes().isEmpty()).count();
            text.append("\n\n• ").append(trn("take out {0} way: {1}", "take out {0} ways: {1}",
                    p.section().remove().size(), p.section().remove().size(),
                    streets(p.section().remove())));
            text.append("\n   ").append(trn("put in {0} way along the track: {1}",
                    "put in {0} ways along the track: {1}", p.path().size(), p.path().size(),
                    streets(p.path().stream().map(Step::way).toList())));
            if (splits > 0) {
                text.append("\n   ").append(trn("{0} way is split where the track enters or leaves",
                "{0} ways are split where the track enters or leaves", splits, splits));
            }
        }
        if (skipped > 0) {
            text.append("\n\n").append(trn("{0} other stretch is left as it is: the loaded roads do not lead "
                    + "along the track there.", "{0} other stretches are left as they are: the loaded roads do not lead "
                    + "along the track there.", skipped, skipped));
        }
        text.append("\n\n").append(tr("Both are selected on the map. Stops stay as they are. This is one step to undo."));
        DataSet ds = route.getDataSet();
        ds.setSelected(show);
        AutoScaleAction.zoomTo(show);
        return JOptionPane.showConfirmDialog(parent, text.toString(), tr("Reroute along the GPX track"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE) == JOptionPane.OK_OPTION;
    }

    /** Returns the street names of the ways, each once, in order. */
    private static String streets(List<Way> ways) {
        Set<String> names = new LinkedHashSet<>();
        for (Way w : ways) {
            String name = w.get("name") != null ? w.get("name") : w.get("ref") != null ? w.get("ref")
                    : tr("unnamed {0}", w.get("highway"));
            names.add(name);
        }
        String all = String.join(", ", names);
        return all.length() > 300 ? all.substring(0, 300) + "…" : all;
    }

    private static void apply(Relation route, List<Planned> plans) {
        List<Command> done = new ArrayList<>();
        // split each way once, at every node where a path enters or leaves it partway
        Map<Way, Set<Node>> splitAt = new LinkedHashMap<>();
        for (Planned p : plans) {
            for (Step s : p.path()) {
                if (!s.splitNodes().isEmpty()) {
                    splitAt.computeIfAbsent(s.way(), k -> new LinkedHashSet<>()).addAll(s.splitNodes());
                }
            }
        }
        Map<Way, List<Way>> pieces = new HashMap<>();
        for (Map.Entry<Way, Set<Node>> e : splitAt.entrySet()) {
            Way way = e.getKey();
            List<List<Node>> chunks = SplitWayCommand.buildSplitChunks(way, new ArrayList<>(e.getValue()));
            if (chunks == null || chunks.size() < 2) {
                continue;
            }
            SplitWayCommand.splitWay(way, chunks, List.of(), SplitWayCommand.Strategy.keepLongestChunk(),
                    SplitWayCommand.WhenRelationOrderUncertain.SPLIT_ANYWAY).ifPresent(cmd -> {
                        cmd.executeCommand();
                        done.add(cmd);
                        List<Way> all = new ArrayList<>();
                        all.add(cmd.getOriginalWay());
                        all.addAll(cmd.getNewWays());
                        pieces.put(way, all);
                    });
        }

        List<RelationMember> members = route.getMembers();
        for (Planned p : plans) {
            Set<Way> remove = new LinkedHashSet<>();
            for (Way w : p.section().remove()) {
                remove.addAll(pieces.getOrDefault(w, List.of(w)));
            }
            List<Way> path = new ArrayList<>();
            for (Step s : p.path()) {
                path.add(pieceOf(s, pieces.getOrDefault(s.way(), List.of(s.way()))));
            }
            members = GpxReroute.replace(members, remove, path);
        }
        done.add(new ChangeMembersCommand(route, members));
        // the splits ran to find their pieces; a sequence undoes only if it ran itself, so take them back and run
        // everything again as one command
        for (int i = done.size() - 2; i >= 0; i--) {
            done.get(i).undoCommand();
        }
        UndoRedoHandler.getInstance().add(new SequenceCommand(tr("Reroute {0} along its GPX track",
                route.getDisplayName(DefaultNameFormatter.getInstance())), done), true);
    }

    /** Returns the piece of a split way that the step runs along: the one holding both its nodes. */
    private static Way pieceOf(Step step, List<Way> pieces) {
        for (Way w : pieces) {
            if (w.containsNode(step.from()) && w.containsNode(step.to())) {
                return w;
            }
        }
        return step.way();
    }
}
