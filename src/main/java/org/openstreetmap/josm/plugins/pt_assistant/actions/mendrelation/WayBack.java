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
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;
import org.openstreetmap.josm.plugins.pt_assistant.data.TravelMode;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/**
 * Adds the way back to a bicycle route, from the place where both directions use the same street again. The mapper
 * chooses one that is proposed, or draws it in the direction in which people ride. It is ready where it meets the way
 * there: that is where the directions part. Nothing in the route changes before that.
 */
final class WayBack {
    /** How many times more roads are downloaded for one search. */
    static final int MOST_DOWNLOADS = 5;
    /** How many ways further on the directions can join, in ways that the route has already. */
    private static final int MOST_AHEAD = 10;
    /** How many choices there are at a junction. */
    private static final int MOST_CHOICES = 5;
    /** The key for "Way back"; also with number keys, as those can all be taken. */
    static final char KEY = 'R';

    /**
     * The ways without a role that lead to a place, as they are taken on the way there.
     *
     * @param first the index of the first one among the members
     * @param steps the ways
     * @param known what is known about the directions of ways, next to their tags
     */
    record Stretch(int first, List<Step> steps, Directions known) {
        /** Returns the ways that people cannot ride back along. */
        List<Way> oneDirection() {
            return steps.stream().filter(this::isOneDirection).map(Step::way).toList();
        }

        boolean isOneDirection(Step step) {
            return known.isAgainst(step.reversed());
        }

        /** Returns the ways from the first one that people cannot ride back along. */
        List<Way> sinceOneDirection() {
            return steps.stream().dropWhile(s -> !isOneDirection(s)).map(Step::way).toList();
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

    /**
     * What is known about the directions in which people take ways, next to the tags of these ways.
     *
     * @param mode how they travel
     * @param bothWays ways that they take in both directions, whatever the tags say
     * @param onlyFrom ways that have a role, but not the other direction next to them: with the node where people enter them
     */
    record Directions(TravelMode mode, Set<Way> bothWays, Map<Way, Node> onlyFrom) {
        /** Returns whether people do not take the way in this direction. */
        boolean isAgainst(Step step) {
            return !bothWays.contains(step.way()) && (ThereAndBack.isAgainstOneway(mode, step)
                || !onlyFrom.getOrDefault(step.way(), step.from()).equals(step.from()));
        }

        /** Returns whether a member can be a part of a stretch: it has no role, or its other direction is missing. */
        boolean isOpen(RelationMember member) {
            return member.isWay() && (member.getRole().isEmpty() || onlyFrom.containsKey(member.getWay()))
                && member.getWay().isUsable() && member.getWay().getNodesCount() > 1
                && (!member.getWay().isClosed() || isRing(member.getWay()));
        }
    }

    private final PersonalTransportMendRelationAction helper;
    private final Stretch there;
    private final Runnable cancelled;
    private final WayBackFinder finder;
    /** Where the way back can also start and end: the route ends or starts at a junction with more than one node. */
    private final List<Node> otherStarts;
    private final List<Node> otherTargets;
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
        Set<Way> elsewhere = usedElsewhere(helper, there);
        Set<Node> targets = there.targets();
        // a way that the route uses in another place as well is not split
        there.steps().stream().map(Step::way).filter(w -> elsewhere.contains(w) && !isRing(w))
            .forEach(w -> targets.removeIf(n -> w.containsNode(n) && !w.isFirstLastNode(n)));
        if (there.oneDirection().isEmpty()) {
            // another way back than the way there
            there.steps().forEach(s -> elsewhere.add(s.way()));
        }
        boolean isWhole = there.oneDirection().isEmpty();
        otherStarts = there.first() + there.steps().size() >= helper.tidier().endOfLine()
            && (isWhole || there.isOneDirection(there.steps().get(there.steps().size() - 1)))
            ? ThereAndBack.otherNodesOfJunction(there.end()) : List.of();
        otherTargets = there.first() == 0 && (isWhole || there.isOneDirection(there.steps().get(0)))
            ? ThereAndBack.otherNodesOfJunction(there.steps().get(0).from()) : List.of();
        targets.addAll(otherTargets);
        finder = new WayBackFinder(helper.relation, elsewhere, helper.tidier().strays(), targets);
    }

    /**
     * Returns the ways that the route has outside a stretch. Those that are not on its line are not among them: they can be
     * what the mapper is looking for.
     */
    static Set<Way> usedElsewhere(PersonalTransportMendRelationAction helper, Stretch stretch) {
        Set<Way> ways = IntStream.range(0, helper.members.size())
            .filter(i -> i < stretch.first() || i >= stretch.first() + stretch.steps().size())
            .mapToObj(i -> helper.members.get(i).getWay()).collect(Collectors.toSet());
        ways.removeAll(helper.tidier().strays());
        return ways;
    }

    /**
     * Finds the ways without a role that lead to the end of a member.
     *
     * @param members the ways of the route
     * @param last the index of the member
     * @param end where the route goes on after it, if that is known
     * @param known what is known about the directions of ways, next to their tags
     * @return the ways; null if the member has its role, or does not go from one place to another
     */
    static Stretch stretch(List<RelationMember> members, int last, Node end, Directions known) {
        if (last < 0 || last >= members.size() || !known.isOpen(members.get(last))) {
            return null;
        }
        Way way = members.get(last).getWay();
        Way previous = last > 0 && known.isOpen(members.get(last - 1)) ? members.get(last - 1).getWay() : null;
        boolean first = previous != null && touches(previous, way.firstNode());
        boolean second = previous != null && touches(previous, way.lastNode());
        Node to = !isRing(way) && first != second ? first ? way.lastNode() : way.firstNode()
            : end != null && touches(way, end) ? end : endThatGoesOn(members, last, way);
        List<Step> steps = new ArrayList<>();
        int i = last;
        while (i >= 0 && known.isOpen(members.get(i)) && touches(members.get(i).getWay(), to)) {
            Way w = members.get(i).getWay();
            Node from = isRing(w) ? entryOfRing(members, i, to, known) : WayUtils.getOtherNode(w, to);
            steps.add(new Step(w, from, to));
            to = from;
            i--;
        }
        Collections.reverse(steps);
        return new Stretch(i + 1, steps, known);
    }

    /** Returns a stretch, and the ones that go on over the next ways of the route that people can take in both directions. */
    static List<Stretch> longer(List<RelationMember> members, Stretch stretch, int most) {
        List<Stretch> all = new ArrayList<>(List.of(stretch));
        List<Step> steps = new ArrayList<>(stretch.steps());
        for (int i = stretch.first() + steps.size(); i < members.size() && all.size() <= most; i++) {
            RelationMember member = members.get(i);
            Node at = steps.get(steps.size() - 1).to();
            if (!stretch.known().isOpen(member) || member.getWay().isClosed() || !member.getWay().isFirstLastNode(at)
                    || steps.stream().anyMatch(s -> s.way().equals(member.getWay()))) {
                break;
            }
            Step step = new Step(member.getWay(), at);
            if (stretch.isOneDirection(step)) {
                break;
            }
            steps.add(step);
            all.add(new Stretch(stretch.first(), List.copyOf(steps), stretch.known()));
        }
        return all;
    }

    private static boolean isRing(Way way) {
        return WayUtils.isNonSplitRoundAbout(way);
    }

    /** Returns whether a way can be left or entered at a node. */
    private static boolean touches(Way way, Node node) {
        return isRing(way) ? way.containsNode(node) : way.isFirstLastNode(node);
    }

    /** Returns where the way before a ring reaches it; the place where the ring is left if there is none. */
    private static Node entryOfRing(List<RelationMember> members, int ring, Node exit, Directions known) {
        return ring == 0 || !known.isOpen(members.get(ring - 1)) ? exit : members.get(ring).getWay().getNodes().stream()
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

    // ------------------------------------------------------------------ the proposals

    /** A way back, with the way there up to the place where it starts. */
    private record Proposal(WayBack from, List<Piece> path, double cost) {
    }

    /** Searches for ways back, and shows them. */
    void propose() {
        propose(null, lastWay(), List.of(new ChoiceOption('\u238B', tr("Cancel"), null, cancelled)));
    }

    /**
     * Searches for ways back, and shows them. They can also start further on, where the route comes by after this.
     *
     * @param question what is asked; null for only asking which one
     * @param white the ways that are drawn in white
     * @param others what else can be chosen; the last one is also done when Escape is pressed
     */
    void propose(String question, List<Way> white, List<ChoiceOption> others) {
        if (helper.history().loadsFirst(around(), () -> propose(question, white, others))) {
            return;
        }
        Set<Node> passed = new LinkedHashSet<>();
        List<Proposal> found = withOld(find(passed), passed);
        if (downloads < MOST_DOWNLOADS && helper.downloadsFirst(passed, asked, () -> propose(question, white, others))) {
            downloads++;
            return;
        }
        List<ChoiceOption> actions = new ArrayList<>();
        actions.add(new ChoiceOption(isNumeric() ? '8' : 'M', tr("Draw the way back myself, from the end of the white way"), null,
            this::draw));
        actions.addAll(others);
        helper.ask(question != null ? question : found.isEmpty() ? tr("No way back was found that respects the oneway streets.")
                : tr("Which way do people go back?"), white,
            found.stream().map(Proposal::path).toList(), number -> found.get(number).from().finish(found.get(number).path()), actions);
    }

    /** Returns the last way, and the one that the route goes on with. */
    private List<Way> around() {
        int next = there.first() + there.steps().size();
        return next < helper.members.size() ? List.of(there.lastWay(), helper.members.get(next).getWay()) : lastWay();
    }

    /** Adds the ways back that the route had before. */
    private List<Proposal> withOld(List<Proposal> found, Set<Node> passed) {
        List<Node> starts = new ArrayList<>(List.of(there.end()));
        starts.addAll(otherStarts);
        List<List<Piece>> paths = found.stream().map(Proposal::path).toList();
        List<Way> oneDirection = there.oneDirection();
        // the old line of the way there is no way back
        List<HistoryProposals.Old> old = helper.history().find(around(), finder, starts, passed).stream()
            .filter(o -> o.path().stream().noneMatch(p -> oneDirection.contains(p.way()))).toList();
        return HistoryProposals.merge(old, paths).stream()
            .map(path -> paths.contains(path) ? found.get(paths.indexOf(path)) : new Proposal(this, path, finder.cost(path))).toList();
    }

    private List<Proposal> find(Set<Node> passed) {
        List<Proposal> all = new ArrayList<>();
        for (Node start : otherStarts) {
            finder.find(start, 1).forEach(path -> all.add(new Proposal(this, path, finder.cost(path))));
            passed.addAll(finder.passed());
        }
        for (WayBack start : starts()) {
            // what people have to ride less over ways that they can take in both directions
            double shared = start.there.steps().stream().skip(there.steps().size()).filter(s -> !start.there.isOneDirection(s))
                .mapToDouble(s -> s.way().getLength()).sum();
            start.finder.find(start.there.end(), start == this ? WayBackFinder.PROPOSALS : 1)
                .forEach(path -> all.add(new Proposal(start, path, start.finder.cost(path) - shared)));
            passed.addAll(start.finder.passed());
        }
        all.sort(Comparator.comparingDouble(Proposal::cost));
        return WayBackFinder.different(all, Proposal::path);
    }

    /** Returns this one, and those for the places where the route comes by next: the directions can also join there. */
    private List<WayBack> starts() {
        List<WayBack> starts = new ArrayList<>(List.of(this));
        int last = there.first() + there.steps().size() - 1;
        for (int i = last + 1; i <= last + MOST_AHEAD && i < helper.members.size(); i++) {
            Stretch longer = stretch(helper.members, i, null, there.known());
            if (longer == null || longer.first() != there.first() || longer.steps().size() != i + 1 - there.first()
                    || longer.steps().stream().map(Step::way).distinct().count() < longer.steps().size()) {
                break;
            }
            starts.add(new WayBack(helper, longer, cancelled));
        }
        return starts;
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
        if (last == null) {
            otherStarts.forEach(n -> choices.addAll(finder.goOn(n, null)));
        }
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
        helper.ask(offered.isEmpty() ? tr("People cannot go on from here. Undo the last choice.")
                : tr("Draw the way back in the direction in which people go. It is ready when it meets the way there."),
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
        // as they are before a split
        List<Piece> wholeThere = there.steps().stream().map(WayBack::whole).toList();
        List<RelationMember> listed = members(helper, there);
        Node end = there.end();
        Map<Way, Set<Node>> places = places(back);
        there.steps().forEach(s -> addPlace(places, s.way(), back.get(back.size() - 1).to()));
        Map<Way, List<Way>> parts = split(helper, places, () -> tr("the way back only uses a part of it"), there.lastWay(), cancelled);
        if (parts == null) {
            return;
        }
        List<Step> stepsThere = new ArrayList<>();
        // the members that were there, with their roles
        List<RelationMember> without = new ArrayList<>();
        for (int i = 0; i < wholeThere.size(); i++) {
            String role = listed.get(i).getRole();
            List<Step> steps = steps(wholeThere.get(i), parts);
            stepsThere.addAll(steps);
            steps.forEach(s -> without.add(new RelationMember(role, s.way())));
        }
        List<Step> stepsBack = new ArrayList<>();
        back.forEach(p -> stepsBack.addAll(steps(p, parts)));
        // the ways before the place where the directions part stay as they are
        Node part = back.get(back.size() - 1).to();
        int same = 0;
        while (!otherTargets.contains(part) && !stepsThere.get(same).from().equals(part) && !isOnRing(stepsThere.get(same), part)) {
            same++;
        }
        List<RelationMember> stretch = new ArrayList<>(without.subList(0, same));
        if (isOnRing(stepsThere.get(same), part)) {
            // both directions use the ring where they part
            stretch.add(new RelationMember("", stepsThere.get(same).way()));
            same++;
        }
        stretch.addAll(ThereAndBack.arrange(stepsThere.subList(same, stepsThere.size()), stepsBack));
        helper.replaceStretch(there, stretch, end, without);
    }

    /** Returns the members of a stretch as they are now. */
    static List<RelationMember> members(PersonalTransportMendRelationAction helper, Stretch stretch) {
        return List.copyOf(helper.members.subList(stretch.first(), stretch.first() + stretch.steps().size()));
    }

    private static boolean isOnRing(Step step, Node node) {
        return isRing(step.way()) && step.way().containsNode(node);
    }

    static Piece whole(Step step) {
        if (isRing(step.way())) {
            return new Piece(step.way(), List.of(step.from(), step.to()));
        }
        List<Node> nodes = step.way().getNodes();
        if (!nodes.get(0).equals(step.from())) {
            Collections.reverse(nodes);
        }
        return new Piece(step.way(), nodes);
    }

    /**
     * Splits ways. If one of them cannot be split, the others are put back, and the mapper is told.
     *
     * @param helper the routing helper
     * @param places where each way has to be split
     * @param why the reason for the journal
     * @param white the way that is drawn in white when it did not work
     * @param cancelled what to do then
     * @return the parts of each way; null if it did not work
     */
    static Map<Way, List<Way>> split(PersonalTransportMendRelationAction helper, Map<Way, Set<Node>> places, Supplier<String> why,
            Way white, Runnable cancelled) {
        Command before = UndoRedoHandler.getInstance().getLastCommand();
        Map<Way, List<Way>> parts = new HashMap<>();
        for (Map.Entry<Way, Set<Node>> place : places.entrySet()) {
            Way way = place.getKey();
            int others = helper.otherRelationsOf(way);
            SplitWayCommand command = helper.splitMember(() -> SplitWayCommand.split(way, List.copyOf(place.getValue()), List.of()));
            if (command == null) {
                helper.undoSplits(before);
                helper.ask(tr("A way could not be split where the other direction leaves it."), List.of(white), List.of(), number -> { },
                    List.of(new ChoiceOption('\u238B', tr("Cancel"), null, cancelled)));
                return null;
            }
            helper.noteSplit(way, others, why);
            List<Way> all = new ArrayList<>(command.getNewWays());
            all.add(command.getOriginalWay());
            parts.put(way, all);
        }
        return parts;
    }

    /** Returns where the ways of a path have to be split: where the path comes onto them or leaves them halfway. */
    static Map<Way, Set<Node>> places(List<Piece> path) {
        Map<Way, Set<Node>> places = new LinkedHashMap<>();
        for (Piece piece : path) {
            addPlace(places, piece.way(), piece.from());
            addPlace(places, piece.way(), piece.to());
        }
        return places;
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
            "People cannot go back along {0}. Go on to where both directions use the same street again, "
                + "then choose \"{1}\".",
            "People cannot go back along these ways: {0}. Go on to where both directions use the same street again, "
                + "then choose \"{1}\".",
            ways.size(), PublicTransportMendRelationAction.names(ways), tr("Way back"));
    }
}
