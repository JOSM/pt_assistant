// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SplitWayCommand;
import org.openstreetmap.josm.data.SystemOfMeasurement;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.WayBackFinder.Piece;
import org.openstreetmap.josm.plugins.pt_assistant.data.DirectionSorter;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/**
 * Adds the way back to a bicycle route, from the place where both directions use the same street again. The mapper
 * chooses one that is proposed, or draws it in the direction in which people ride. It is ready where it meets the way
 * there: that is where the directions part. Nothing in the route changes before that.
 */
final class WayBack {
    /** How many ways back are proposed. */
    private static final int PROPOSALS = 3;
    /** How many times more roads are downloaded for one search. */
    static final int MOST_DOWNLOADS = 5;
    /** How many choices there are at a junction. */
    private static final int MOST_CHOICES = 5;
    /** The key for {@link Stretch the way back}; also with number keys, as those can all be taken. */
    static final char KEY = 'R';

    /**
     * The ways without a role that lead to a place, as they are taken on the way there.
     *
     * @param first the index of the first one among the members
     * @param steps the ways
     * @param bothWays ways that people take in both directions, whatever their tags say
     */
    record Stretch(int first, List<Step> steps, Set<Way> bothWays) {
        /** Returns the ways that people cannot ride back along. */
        List<Way> oneDirection() {
            return steps.stream().filter(this::isOneDirection).map(Step::way).toList();
        }

        private boolean isOneDirection(Step step) {
            return !bothWays.contains(step.way()) && ThereAndBack.isAgainstOneway(new Step(step.way(), step.to()));
        }

        Way lastWay() {
            return steps.get(steps.size() - 1).way();
        }

        /** Returns the last place. */
        Node end() {
            return steps.get(steps.size() - 1).to();
        }

        /** Returns the places from which people can ride back to the start of the stretch. */
        Set<Node> targets() {
            Set<Node> targets = new LinkedHashSet<>();
            for (Step step : steps) {
                targets.add(step.from());
                if (isOneDirection(step)) {
                    return targets;
                }
                targets.addAll(step.way().getNodes());
            }
            // people can ride back all the way, but the mapper wants another way back
            targets.remove(end());
            return targets;
        }
    }

    private final PersonalTransportMendRelationAction helper;
    private final Stretch there;
    private final Runnable cancelled;
    private final WayBackFinder finder;
    /** What was drawn, a list for each choice, so that the last choice can be taken back. */
    private final List<List<Piece>> drawn = new ArrayList<>();
    private final Set<Node> asked = new HashSet<>();
    private int downloads;

    /**
     * Prepares the way back.
     *
     * @param helper the routing helper
     * @param there the way there
     * @param cancelled what to do when the mapper does not want it any more
     */
    WayBack(PersonalTransportMendRelationAction helper, Stretch there, Runnable cancelled) {
        this.helper = helper;
        this.there = there;
        this.cancelled = cancelled;
        Set<Way> elsewhere = usedElsewhere(helper.members, there);
        Set<Node> targets = there.targets();
        // a way that the route uses in another place as well is not split
        there.steps().stream().map(Step::way).filter(w -> elsewhere.contains(w) && !isRing(w))
            .forEach(w -> targets.removeIf(n -> w.containsNode(n) && !w.isFirstLastNode(n)));
        if (there.oneDirection().isEmpty()) {
            // another way back than the way there
            there.steps().forEach(s -> elsewhere.add(s.way()));
        }
        finder = new WayBackFinder(helper.relation, elsewhere, targets);
    }

    /**
     * Returns the ways that the route has outside a stretch. Those that lie loose, where they do not belong, are not among
     * them: they can be what the mapper is looking for.
     */
    static Set<Way> usedElsewhere(List<RelationMember> members, Stretch stretch) {
        List<Integer> loose = DirectionSorter.loose(members);
        return IntStream.range(0, members.size())
            .filter(i -> i < stretch.first() || i >= stretch.first() + stretch.steps().size())
            .filter(i -> !loose.contains(i)).mapToObj(i -> members.get(i).getWay()).collect(Collectors.toSet());
    }

    /**
     * Finds the ways without a role that lead to the end of a member.
     *
     * @param members the ways of the route
     * @param last the index of the member
     * @param end where the route goes on after it, if that is known
     * @param bothWays ways that people take in both directions, whatever their tags say
     * @return the ways; null if the member has a role, or does not go from one place to another
     */
    static Stretch stretch(List<RelationMember> members, int last, Node end, Set<Way> bothWays) {
        if (last < 0 || last >= members.size() || !isPlain(members.get(last))) {
            return null;
        }
        Way way = members.get(last).getWay();
        Way previous = last > 0 && isPlain(members.get(last - 1)) ? members.get(last - 1).getWay() : null;
        boolean first = previous != null && touches(previous, way.firstNode());
        boolean second = previous != null && touches(previous, way.lastNode());
        Node to = !isRing(way) && first != second ? first ? way.lastNode() : way.firstNode()
            : end != null && touches(way, end) ? end : endThatGoesOn(members, last, way);
        List<Step> steps = new ArrayList<>();
        int i = last;
        while (i >= 0 && isPlain(members.get(i)) && touches(members.get(i).getWay(), to)) {
            Way w = members.get(i).getWay();
            Node from = isRing(w) ? entryOfRing(members, i, to) : WayUtils.getOtherNode(w, to);
            steps.add(0, new Step(w, from, to));
            to = from;
            i--;
        }
        return new Stretch(i + 1, steps, bothWays);
    }

    private static boolean isRing(Way way) {
        return WayUtils.isNonSplitRoundAbout(way);
    }

    /** Returns whether a way can be left or entered at a node. */
    private static boolean touches(Way way, Node node) {
        return isRing(way) ? way.containsNode(node) : way.isFirstLastNode(node);
    }

    /** Returns where the way before a ring reaches it; the place where the ring is left if there is none. */
    private static Node entryOfRing(List<RelationMember> members, int ring, Node exit) {
        return ring == 0 || !isPlain(members.get(ring - 1)) ? exit : members.get(ring).getWay().getNodes().stream()
            .filter(n -> touches(members.get(ring - 1).getWay(), n)).findFirst().orElse(exit);
    }

    private static Node endThatGoesOn(List<RelationMember> members, int last, Way way) {
        if (isRing(way)) {
            return last + 1 == members.size() ? way.firstNode() : way.getNodes().stream()
                .filter(n -> touches(members.get(last + 1).getWay(), n)).findFirst().orElse(way.firstNode());
        }
        boolean atFirst = last + 1 < members.size() && members.get(last + 1).getWay().isFirstLastNode(way.firstNode())
            && !members.get(last + 1).getWay().isFirstLastNode(way.lastNode());
        return atFirst ? way.firstNode() : way.lastNode();
    }

    private static boolean isPlain(RelationMember member) {
        return member.isWay() && member.getRole().isEmpty() && member.getWay().isUsable() && member.getWay().getNodesCount() > 1
            && (!member.getWay().isClosed() || isRing(member.getWay()));
    }

    // ------------------------------------------------------------------ the proposals

    /** Searches for ways back, and shows them. */
    void propose() {
        List<List<Piece>> found = finder.find(there.end(), PROPOSALS);
        if (downloads < MOST_DOWNLOADS && helper.downloadsFirst(finder.passed(), asked, this::propose)) {
            downloads++;
            return;
        }
        List<ChoiceOption> actions = new ArrayList<>();
        actions.add(new ChoiceOption(isNumeric() ? '8' : 'M', tr("Draw it myself"), null, this::draw));
        actions.add(new ChoiceOption('\u238B', tr("Cancel"), null, cancelled));
        helper.ask(found.isEmpty() ? tr("No way back was found that respects the oneway streets.")
                : tr("Which way do people ride back?"), lastWay(),
            found, number -> finish(found.get(number)), actions);
    }

    private List<Way> lastWay() {
        return List.of(there.lastWay());
    }

    private static boolean isNumeric() {
        return PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
    }

    /** Returns the text for a path that can be chosen. */
    static String label(List<Piece> path) {
        return RoutingHelperChoicePanel.describeWays(path.stream().map(Piece::way).distinct().toList()) + " \u00b7 "
            + SystemOfMeasurement.getSystemOfMeasurement().getDistText(WayBackFinder.length(path));
    }

    // ------------------------------------------------------------------ drawing

    /** Lets the mapper draw the way back, one junction after the other. */
    void draw() {
        List<Piece> path = path();
        Piece last = path.isEmpty() ? null : path.get(path.size() - 1);
        Node at = last == null ? there.end() : last.to();
        if (last != null && finder.isTarget(at)) {
            finish(path);
            return;
        }
        if (helper.downloadsFirst(List.of(at), asked, this::draw)) {
            return;
        }
        List<Piece> choices = finder.goOn(at, last);
        if (choices.size() == 1 && last != null && isNew(choices.get(0))) {
            // there is nothing to choose
            drawn.get(drawn.size() - 1).add(choices.get(0));
            draw();
            return;
        }
        // straight ahead comes first
        choices.sort(Comparator.comparing(p -> last == null || !p.way().equals(last.way())));
        List<Piece> offered = choices.size() > MOST_CHOICES ? choices.subList(0, MOST_CHOICES) : choices;
        List<ChoiceOption> actions = new ArrayList<>();
        if (!drawn.isEmpty()) {
            actions.add(new ChoiceOption(isNumeric() ? '9' : 'Q', tr("Undo the last choice"), null, () -> {
                drawn.remove(drawn.size() - 1);
                draw();
            }));
        }
        actions.add(new ChoiceOption(isNumeric() ? '8' : 'M', tr("Propose ways back"), null, () -> {
            drawn.clear();
            propose();
        }));
        actions.add(new ChoiceOption('\u238B', tr("Cancel"), null, cancelled));
        helper.ask(offered.isEmpty() ? tr("People cannot ride on from here. Undo the last choice.")
                : tr("Draw the way back in the direction in which people ride. It is ready when it meets the way there."),
            path.isEmpty() ? lastWay() : path.stream().map(Piece::way).toList(),
            offered.stream().map(List::of).toList(), number -> {
                drawn.add(new ArrayList<>(List.of(offered.get(number))));
                draw();
            }, actions);
    }

    private boolean isNew(Piece piece) {
        return drawn.stream().flatMap(List::stream).noneMatch(p -> p.nodes().contains(piece.to()));
    }

    /** Returns what was drawn so far. */
    List<Piece> path() {
        return WayBackFinder.joined(drawn.stream().flatMap(List::stream).toList());
    }

    // ------------------------------------------------------------------ the result

    /** Puts the way back in the route, with the roles and in the order that it needs. */
    private void finish(List<Piece> back) {
        Command before = UndoRedoHandler.getInstance().getLastCommand();
        // as they are before a split
        List<Piece> wholeThere = there.steps().stream().map(WayBack::whole).toList();
        Node end = there.end();
        Map<Way, Set<Node>> places = new LinkedHashMap<>();
        back.forEach(p -> addPlaces(places, p));
        there.steps().forEach(s -> addPlace(places, s.way(), back.get(back.size() - 1).to()));
        Map<Way, List<Way>> parts = split(helper, places, () -> tr("the way back only uses a part of it"));
        if (parts == null) {
            undoFailedSplit(helper, before, there.lastWay(), cancelled);
            return;
        }
        List<Step> stepsThere = new ArrayList<>();
        wholeThere.forEach(p -> stepsThere.addAll(steps(p, parts)));
        List<Step> stepsBack = new ArrayList<>();
        back.forEach(p -> stepsBack.addAll(steps(p, parts)));
        // the ways before the place where the directions part stay as they are
        Node part = back.get(back.size() - 1).to();
        int same = 0;
        while (!stepsThere.get(same).from().equals(part) && !isOnRing(stepsThere.get(same), part)) {
            same++;
        }
        if (isOnRing(stepsThere.get(same), part)) {
            // both directions use the ring where they part
            same++;
        }
        List<RelationMember> stretch = new ArrayList<>(stepsThere.subList(0, same).stream()
            .map(s -> new RelationMember("", s.way())).toList());
        stretch.addAll(ThereAndBack.arrange(stepsThere.subList(same, stepsThere.size()), stepsBack));
        helper.replaceStretch(there, stretch, end, stepsThere.stream().map(Step::way).toList());
    }

    private static boolean isOnRing(Step step, Node node) {
        return isRing(step.way()) && step.way().containsNode(node);
    }

    private static Piece whole(Step step) {
        if (isRing(step.way())) {
            return new Piece(step.way(), List.of(step.from(), step.to()));
        }
        List<Node> nodes = step.way().getNodes();
        if (!nodes.get(0).equals(step.from())) {
            Collections.reverse(nodes);
        }
        return new Piece(step.way(), nodes);
    }

    /** Takes back the splits that did work after one that did not, and tells it. */
    static void undoFailedSplit(PersonalTransportMendRelationAction helper, Command before, Way white, Runnable cancelled) {
        helper.undoSplits(before);
        helper.ask(tr("A way could not be split where the other direction leaves it."), List.of(white), List.of(), number -> { },
            List.of(new ChoiceOption('\u238B', tr("Cancel"), null, cancelled)));
    }

    /** Splits ways at the given places; returns their parts, or null if that did not work. */
    static Map<Way, List<Way>> split(PersonalTransportMendRelationAction helper, Map<Way, Set<Node>> places, Supplier<String> why) {
        Map<Way, List<Way>> parts = new HashMap<>();
        for (Map.Entry<Way, Set<Node>> place : places.entrySet()) {
            Way way = place.getKey();
            int others = helper.otherRelationsOf(way);
            SplitWayCommand command = helper.splitMember(() -> SplitWayCommand.split(way, List.copyOf(place.getValue()), List.of()));
            if (command == null) {
                return null;
            }
            helper.noteSplit(way, others, why);
            List<Way> all = new ArrayList<>(command.getNewWays());
            all.add(command.getOriginalWay());
            parts.put(way, all);
        }
        return parts;
    }

    /** Notes that a way has to be split where a piece of it starts and ends. */
    static void addPlaces(Map<Way, Set<Node>> places, Piece piece) {
        addPlace(places, piece.way(), piece.from());
        addPlace(places, piece.way(), piece.to());
    }

    private static void addPlace(Map<Way, Set<Node>> places, Way way, Node node) {
        if (!isRing(way) && way.containsNode(node) && (way.isClosed() || !way.isFirstLastNode(node))) {
            places.computeIfAbsent(way, w -> new LinkedHashSet<>()).add(node);
        }
    }

    /** Returns the parts of a way that lie on a path along it, in the order of the path. */
    static List<Step> steps(Piece piece, Map<Way, List<Way>> parts) {
        if (isRing(piece.way())) {
            return List.of(new Step(piece.way(), piece.from(), piece.to()));
        }
        List<Node> path = piece.nodes();
        return parts.getOrDefault(piece.way(), List.of(piece.way())).stream().filter(p -> path.containsAll(p.getNodes()))
            .sorted(Comparator.comparingInt(p -> Math.min(path.indexOf(p.firstNode()), path.indexOf(p.lastNode()))))
            .map(p -> new Step(p, path.indexOf(p.firstNode()) < path.indexOf(p.lastNode()) ? p.firstNode() : p.lastNode())).toList();
    }

    /** Returns what the mapper has to know while drawing a stretch that people cannot ride back along; null for nothing. */
    static String hint(Stretch stretch) {
        List<Way> ways = stretch == null ? List.of() : stretch.oneDirection();
        return ways.isEmpty() ? null : trn(
            "People cannot ride back along {0}. Go on to where both directions use the same street again, "
                + "then choose \"{1}\".",
            "People cannot ride back along these ways: {0}. Go on to where both directions use the same street again, "
                + "then choose \"{1}\".",
            ways.size(), PublicTransportMendRelationAction.names(ways), tr("Way back"));
    }
}
