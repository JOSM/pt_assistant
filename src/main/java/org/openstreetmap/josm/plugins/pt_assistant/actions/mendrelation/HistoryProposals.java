// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.time.ZoneId;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.io.OsmTransferException;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.WayBackFinder.Piece;
import org.openstreetmap.josm.plugins.pt_assistant.data.RouteHistory;
import org.openstreetmap.josm.plugins.pt_assistant.data.RouteHistory.Shape;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.ColorPalette;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.date.DateUtils;

/** Proposes the ways that a route had before, where some are missing now. */
final class HistoryProposals {
    /** The key for what the route was before it changed a lot. */
    static final char KEY = 'H';

    /**
     * A path along which the route went before.
     *
     * @param path the path, over the ways that are there now
     * @param isMoved whether the route changed a lot around it since
     * @param isAgainstOneway whether it goes against a oneway street now
     */
    record Old(List<Piece> path, boolean isMoved, boolean isAgainstOneway) {
        /** Returns whether the roads that are there now come before it. */
        boolean isLast() {
            return isMoved || isAgainstOneway;
        }
    }

    private final PersonalTransportMendRelationAction helper;
    private final RouteHistory history;
    private final Map<List<Way>, List<Shape>> shapes = new HashMap<>();
    /** What is told about the paths that were proposed. */
    private final IdentityHashMap<List<Piece>, String> notes = new IdentityHashMap<>();
    private final Set<Node> asked = new HashSet<>();
    /** The ways after the gaps for which the mapper went on with the roads that are there. */
    private final Set<Way> passedGaps = new HashSet<>();
    private boolean isFailed;

    HistoryProposals(PersonalTransportMendRelationAction helper, RouteHistory.Source source) {
        this.helper = helper;
        this.history = new RouteHistory(source);
    }

    /**
     * Gets the old versions for a gap if that did not happen yet.
     *
     * @param white the ways before and after the gap
     * @param next what to do when they are there, or when they cannot be had
     * @return whether they are being loaded
     */
    boolean loadsFirst(List<Way> white, Runnable next) {
        long id = helper.relation.getUniqueId();
        List<Way> ways = helper.members.stream().map(RelationMember::getWay).toList();
        int before = white.stream().mapToInt(ways::indexOf).min().orElse(-1);
        int after = white.stream().mapToInt(ways::indexOf).max().orElse(-1);
        if (!helper.onFly || isFailed || id <= 0 || before < 0 || shapes.containsKey(white)) {
            return false;
        }
        shapes.put(white, List.of());
        new Notification(tr("Loading how the route was before")).setIcon(JOptionPane.INFORMATION_MESSAGE)
            .setDuration(Notification.TIME_SHORT).show();
        List<Long> now = ways.stream().map(Way::getUniqueId).toList();
        Map<Long, List<Long>> nodes = new HashMap<>();
        white.forEach(w -> nodes.put(w.getUniqueId(), w.getNodes().stream().map(Node::getUniqueId).toList()));
        DataSet data = helper.relation.getDataSet();
        Thread reader = new Thread(() -> {
            List<Shape> found = List.of();
            String error = null;
            try {
                found = history.shapes(id, now, before, after, nodes, node -> place(data, node));
            } catch (OsmTransferException | RuntimeException e) {
                Logging.warn(e);
                error = String.valueOf(e.getMessage());
            }
            List<Shape> arrived = found;
            String failure = error;
            SwingUtilities.invokeLater(() -> {
                if (helper.abort) {
                    return;
                }
                shapes.put(white, arrived);
                isFailed = failure != null;
                if (isFailed) {
                    helper.journal().changed(HelperJournal.Kind.DECISION, 0,
                        tr("The history of the route could not be loaded: {0}", failure));
                }
                next.run();
            });
        }, "pt_assistant-route-history");
        reader.setDaemon(true);
        reader.start();
        return true;
    }

    private static LatLon place(DataSet data, long id) {
        data.getReadLock().lock();
        try {
            return data.getPrimitiveById(id, OsmPrimitiveType.NODE) instanceof Node node && node.isUsable() ? node.getCoor() : null;
        } finally {
            data.getReadLock().unlock();
        }
    }

    /**
     * Finds the paths along which the route went before, the newest first. Only if there are none, they can go against oneway streets.
     *
     * @param white the ways before and after the gap
     * @param finder searches for paths in this place
     * @param starts where they can start
     * @param passed gets the nodes where other roads may be missing in the data
     */
    List<Old> find(List<Way> white, WayBackFinder finder, Collection<Node> starts, Set<Node> passed) {
        List<Old> found = search(white, finder, starts, passed);
        return found.isEmpty() ? search(white, finder.againstOneways(), starts, passed) : found;
    }

    private List<Old> search(List<Way> white, WayBackFinder finder, Collection<Node> starts, Set<Node> passed) {
        List<Old> found = new ArrayList<>();
        Set<List<Node>> seen = new HashSet<>();
        for (Shape shape : shapes.getOrDefault(white, List.of())) {
            WayBackFinder along = finder.along(shape.lines());
            for (Node start : starts) {
                List<Piece> path = along.find(start, 1).stream().findFirst().orElse(List.of());
                passed.addAll(along.passed());
                if (!path.isEmpty() && found.size() < WayBackFinder.PROPOSALS && seen.add(WayBackFinder.nodes(path))) {
                    notes.put(path, note(shape));
                    found.add(new Old(path, shape.isMoved(), isAgainstOneway(path)));
                }
            }
        }
        return found;
    }

    /** Puts the paths along which the route went before the others, or after them if it changed a lot or goes against a oneway street. */
    static List<List<Piece>> merge(List<Old> old, List<List<Piece>> others) {
        List<List<Node>> seen = old.stream().map(o -> WayBackFinder.nodes(o.path())).toList();
        Stream<List<Piece>> first = old.stream().filter(o -> !o.isLast()).map(Old::path);
        Stream<List<Piece>> last = old.stream().filter(Old::isLast).map(Old::path);
        return Stream.of(first, others.stream().filter(p -> !seen.contains(WayBackFinder.nodes(p))), last).flatMap(s -> s)
            .limit(ColorPalette.FIVE_COLORS.size()).toList();
    }

    private static String note(Shape shape) {
        if (shape.until() == null) {
            return tr("as on the server now");
        }
        String date = DateUtils.getDateFormatter(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()).format(shape.until());
        return shape.isMoved() ? tr("as it was until {0}, the route changed a lot since", date) : tr("as it was until {0}", date);
    }

    /** Returns the text for a path that can be chosen. */
    String label(List<Piece> path) {
        String label = WayBack.label(path);
        if (notes.containsKey(path)) {
            label += " \u00b7 " + notes.get(path);
            if (isAgainstOneway(path)) {
                label += " \u00b7 " + tr("against a oneway street");
            }
        }
        return label;
    }

    private boolean isAgainstOneway(List<Piece> path) {
        return RouteUtils.isBicycleRoute(helper.relation) && path.stream().anyMatch(HistoryProposals::isAgainstOneway);
    }

    private static boolean isAgainstOneway(Piece piece) {
        int oneway = RouteUtils.isOnewayForBicycles(piece.way());
        List<Node> nodes = piece.way().getNodes();
        int at = nodes.indexOf(piece.from());
        boolean isForward = at + 1 < nodes.size() && nodes.get(at + 1).equals(piece.nodes().get(1));
        return oneway == (isForward ? -1 : 1);
    }

    // ------------------------------------------------------------------ a gap in the line of the route

    /**
     * Asks whether the route has to be as it was before, in a gap.
     *
     * @param way the way before the gap
     * @param next the way after it
     * @param starts the ends of the way where the route can go on
     * @param usual shows the roads that go on there
     */
    void askAtGap(Way way, Way next, Collection<Node> starts, Runnable usual) {
        helper.offerOlder(null);
        if (next == null || passedGaps.contains(next)) {
            usual.run();
            return;
        }
        List<Way> white = List.of(way, next);
        if (loadsFirst(white, () -> askAtGap(way, next, starts, usual))) {
            return;
        }
        if (shapes.getOrDefault(white, List.of()).isEmpty()) {
            usual.run();
            return;
        }
        Set<Way> used = new HashSet<>();
        helper.members.forEach(m -> used.add(m.getWay()));
        used.removeAll(helper.tidier().strays());
        WayBackFinder finder = new WayBackFinder(helper.relation, used, helper.tidier().strays(),
            next.isClosed() ? next.getNodes() : List.of(next.firstNode(), next.lastNode()));
        Set<Node> passed = new LinkedHashSet<>();
        List<Old> old = find(white, finder, starts, passed);
        if (helper.downloadsFirst(passed, asked, () -> askAtGap(way, next, starts, usual))) {
            return;
        }
        boolean isMoved = old.stream().allMatch(Old::isMoved);
        Runnable ask = () -> ask(white, old, isMoved, usual);
        helper.offerOlder(isMoved && !old.isEmpty() ? ask : null);
        if (isMoved) {
            usual.run();
        } else {
            ask.run();
        }
    }

    private void ask(List<Way> white, List<Old> old, boolean isMoved, Runnable usual) {
        List<List<Piece>> paths = merge(old, List.of());
        helper.ask(isMoved ? tr("The route changed a lot here, so it may have been moved on purpose. This is how it went before.")
                : tr("The route has a gap here now. Do you want it to go as it did before?"), white, paths,
            number -> helper.fillFromHistory(paths.get(number)), List.of(
                new ChoiceOption('N', tr("None of these: show the roads that go on here"), null, () -> {
                    passedGaps.add(white.get(1));
                    usual.run();
                }),
                new ChoiceOption('\u238B', tr("Cancel"), null, helper::pause)));
    }
}
