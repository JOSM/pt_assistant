// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.PublicTransportMendRelationAction.names;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.DirectionSorter;
import org.openstreetmap.josm.plugins.pt_assistant.data.DirectionSorter.Repair;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * Tidies the ways that a bicycle route has already, before the routing helper goes over them: where the directions part, they
 * get their roles and their order, as far as that is certain. It also knows which ways are not on the line of the route.
 */
final class DirectionTidier {
    private final PersonalTransportMendRelationAction helper;
    /** The ways of each change that was made in this walk: what the mapper takes back is not done again. */
    private final Set<Set<Way>> tidied = new HashSet<>();

    /** The members for which the rest was found out, and what else can change that. */
    private List<RelationMember> known = List.of();
    private int[] marks = {};
    private DirectionSorter.Strays strays = new DirectionSorter.Strays(List.of(), 0, Set.of());
    private Map<Way, Node> open = Map.of();
    /** The first member after which these members were tidied; -1 if they were not. */
    private int tidiedAfter = -1;

    DirectionTidier(PersonalTransportMendRelationAction helper) {
        this.helper = helper;
    }

    /** Forgets what was done in the last walk. */
    void newWalk() {
        tidied.clear();
        tidiedAfter = -1;
    }

    /** Returns the ways of each change that was made in this walk. */
    Set<Set<Way>> tidied() {
        return tidied;
    }

    private boolean isRiddenThereAndBack() {
        return RouteUtils.isRiddenThereAndBack(helper.relation);
    }

    /**
     * Gives the ways after a member their roles and their order where the directions part, as far as that follows from the
     * ways that the route has. What the mapper took back is not done again.
     *
     * @param idx the index of the current member
     * @return its index after that
     */
    int tidy(int idx) {
        if (helper.abort || idx >= helper.members.size() || !isRiddenThereAndBack()) {
            return idx;
        }
        look();
        if (tidiedAfter >= 0 && tidiedAfter <= idx) {
            return idx;
        }
        removeCopies(idx);
        int current = idx;
        for (Repair repair = nextRepair(current); repair != null; repair = nextRepair(current)) {
            tidied.add(repair.ways());
            current = repair(repair, current);
        }
        putStraysAtEnd(current);
        look();
        tidiedAfter = current;
        return current;
    }

    /** At the end of the walk, the same for the whole route: ways that the mapper added can have completed a stretch behind it. */
    void tidyAll() {
        if (!isRiddenThereAndBack()) {
            return;
        }
        for (Repair repair = nextRepair(-1); repair != null; repair = nextRepair(-1)) {
            tidied.add(repair.ways());
            repair(repair, helper.members.size() - 1);
        }
    }

    private Repair nextRepair(int current) {
        return DirectionSorter.repairs(helper.relation, helper.members).stream()
            .filter(r -> r.first() > current && !r.elsewhere().contains(current) && !tidied.contains(r.ways())
                && r.members().stream().noneMatch(m -> !m.getRole().isEmpty() && helper.questions().isRiddenBothWays(m.getWay())))
            .findFirst().orElse(null);
    }

    /** Puts the ways of a stretch in their place; returns the index of the current member after that. */
    private int repair(Repair repair, int current) {
        int first = repair.first();
        List<Integer> removed = new ArrayList<>(repair.elsewhere());
        IntStream.range(first, first + repair.count()).forEach(removed::add);
        helper.removeMembers(removed);
        helper.insertMembers(repair.members(), first - countBefore(repair.elsewhere(), first) - 1);
        noteDirections(repair.members());
        helper.currentIndex = current - countBefore(repair.elsewhere(), current);
        helper.save();
        return helper.currentIndex;
    }

    private static int countBefore(List<Integer> indices, int index) {
        return (int) indices.stream().filter(i -> i < index).count();
    }

    /** Takes out ways that the route has twice, where they interrupt it. */
    private void removeCopies(int current) {
        DirectionSorter.Copies copies = DirectionSorter.copies(helper.relation, helper.members, current);
        if (copies.extra().isEmpty()) {
            return;
        }
        List<Way> ways = copies.extra().stream().map(i -> helper.members.get(i).getWay()).toList();
        List<Way> bothWays = copies.bothWays().stream().map(i -> helper.members.get(i).getWay()).toList();
        for (int i : copies.bothWays()) {
            RelationMember withoutRole = new RelationMember("", helper.members.get(i).getWay());
            helper.removeMembers(List.of(i));
            helper.insertMembers(List.of(withoutRole), i - 1);
        }
        helper.noteRemoved(ways, () -> trn("the route has the way in another place as well, and was interrupted here",
            "the route has these ways in another place as well, and was interrupted here", ways.size()));
        if (!bothWays.isEmpty()) {
            helper.journal().changed(HelperJournal.Kind.REORDERED, bothWays.size(), trn("Took the role away from {0} way: {1}",
                "Took the role away from {0} ways: {1}", bothWays.size(), bothWays.size(),
                names(bothWays)),
                () -> trn("it was listed for both directions; once without a role is enough",
                    "they were listed for both directions; once without a role is enough", bothWays.size()));
        }
        helper.removeMembers(copies.extra());
        helper.save();
    }

    /**
     * Ways that lead away from the route, or lie loose, can be a part of the other direction somewhere. They go to the end of
     * the list, so that the route is not interrupted; the helper uses them when it looks for the other direction.
     */
    private void putStraysAtEnd(int current) {
        look();
        List<Integer> between = strays.between().stream().filter(i -> i > current).toList();
        List<RelationMember> moved = between.stream().map(helper.members::get).toList();
        Set<Way> ways = moved.stream().map(RelationMember::getWay).collect(Collectors.toSet());
        if (moved.isEmpty() || !tidied.add(ways)) {
            return;
        }
        helper.removeMembers(between);
        helper.insertMembers(moved, helper.members.size() - 1);
        helper.journal().changed(HelperJournal.Kind.REORDERED, ways.size(), trn("Put {0} way at the end of the list: {1}",
            "Put {0} ways at the end of the list: {1}", ways.size(), ways.size(), names(ways)),
            () -> trn("the route was interrupted there, and goes on without it",
                "the route was interrupted there, and goes on without them", ways.size()));
        helper.save();
    }

    /** Tells that ways got the roles and the order that they need. */
    void noteDirections(List<RelationMember> members) {
        List<Way> only = members.stream().filter(m -> !m.getRole().isEmpty()).map(RelationMember::getWay).toList();
        helper.journal().changed(HelperJournal.Kind.REORDERED, only.size(),
            trn("Gave {0} way the role it needs, and put it in its place: {1}",
                "Gave {0} ways the roles they need, and put them in order: {1}", only.size(), only.size(),
                names(only)),
            () -> trn("it is only taken there or only back; the role tells whether that is in the direction in which it is drawn",
                "they are only taken there or only back; the role tells whether that is in the direction in which they are drawn",
                only.size()));
    }

    // ------------------------------------------------------------------ what is known about the members as they are

    /** Looks at the members again if something changed: a walk over a long route asks this for each way. */
    private void look() {
        List<RelationMember> now = helper.members;
        boolean isSame = now.size() == known.size()
            && IntStream.range(0, now.size()).allMatch(i -> mark(now.get(i)) == marks[i] && now.get(i).equals(known.get(i)));
        if (isSame) {
            return;
        }
        known = List.copyOf(now);
        marks = known.stream().mapToInt(DirectionTidier::mark).toArray();
        tidiedAfter = -1;
        strays = DirectionSorter.strays(helper.relation, known);
        Map<Way, Node> before = open;
        open = DirectionSorter.open(helper.relation, known);
        if (!open.equals(before)) {
            helper.updateLinks();
        }
    }

    /** Returns a number that changes when a way is downloaded or split, or gets another tag. */
    private static int mark(RelationMember member) {
        return member.isWay() ? 64 * member.getWay().getNodesCount() + member.getWay().getNumKeys() : 0;
    }

    /** Returns the ways that the route has already, but that are not on its line. */
    Set<Way> strays() {
        look();
        Set<Way> ways = new HashSet<>(strays.apart());
        strays.between().forEach(i -> ways.add(helper.members.get(i).getWay()));
        helper.members.subList(helper.members.size() - strays.atEnd(), helper.members.size()).forEach(m -> ways.add(m.getWay()));
        return ways;
    }

    /** Returns the index after the last member on the line of the route: after it, the list can have ways that lead away from it. */
    int endOfLine() {
        if (!isRiddenThereAndBack()) {
            return helper.members.size();
        }
        look();
        return helper.members.size() - strays.atEnd();
    }

    /** Returns the ways that have a role, but not the other direction next to them: with the node where people enter them. */
    Map<Way, Node> open() {
        return open;
    }
}
