// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.PublicTransportMendRelationAction.names;
import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/** What the routing helper asks about ways that people cannot ride back along, and what the mapper answered. */
final class WayBackQuestions {
    private final PersonalTransportMendRelationAction helper;
    /** The ways that people take in both directions, whatever their tags say. */
    private final Set<Way> bothWays = new HashSet<>();
    /** The ways that people cannot ride back along, for which the question comes again at the end of the route. */
    private final Set<Way> later = new LinkedHashSet<>();
    /** The ways after which the directions do not join. */
    private final Set<Way> notAfter = new HashSet<>();
    /** Those that stay without a way back. */
    private final Set<Way> left = new HashSet<>();

    WayBackQuestions(PersonalTransportMendRelationAction helper) {
        this.helper = helper;
    }

    /** Forgets what is only for one walk along the route. */
    void newWalk() {
        later.clear();
        notAfter.clear();
        left.clear();
    }

    /** Remembers that people take ways in both directions, whatever their tags say. */
    void ridesBothWays(Collection<Way> ways) {
        bothWays.addAll(ways);
    }

    /** Returns whether the mapper said that people take a way in both directions. */
    boolean isRiddenBothWays(Way way) {
        return bothWays.contains(way);
    }

    /** Returns what is known about the directions of ways, next to their tags. */
    WayBack.Directions directions(Map<Way, Node> onlyFrom) {
        return new WayBack.Directions(bothWays, onlyFrom);
    }

    /**
     * Asks for the way back where a stretch that people cannot ride back along may be over: the next way can be taken in
     * both directions.
     *
     * @return whether the question is shown; the walk goes on when it is answered
     */
    boolean offersWayBack(int idx) {
        if (idx >= helper.tidier().endOfLine() - 1 || helper.abort) {
            return false;
        }
        WayBack.Stretch there = helper.stretch(idx, null);
        RelationMember next = helper.members.get(idx + 1);
        if (there == null || !there.known().isOpen(next) || !next.getWay().isFirstLastNode(there.end())
                || there.isOneDirection(new Step(next.getWay(), there.end())) || RouteUtils.isOnewayForBicycles(next.getWay()) != 0) {
            return false;
        }
        List<Way> ways = there.oneDirection();
        if (ways.isEmpty() || later.containsAll(ways) || notAfter.contains(there.lastWay())) {
            return false;
        }
        Runnable goOn = () -> helper.callNextWay(idx);
        askForWayBack(there, noOtherWay(ways),
            List.of(new ChoiceOption('G', trn("Keep it, only for the way there. Go to the next way, and ask again there",
                "Keep them, only for the way there. Go to the next way, and ask again there", ways.size()), null, () -> {
                    notAfter.add(there.lastWay());
                    goOn.run();
                }), new ChoiceOption('N', tr("Go on, and ask again at the end of the route"), null, () -> {
                later.addAll(ways);
                goOn.run();
            })), goOn);
        return true;
    }

    private static String noOtherWay(List<Way> ways) {
        return trn("The white way ({0}) is oneway for bicycles, and the route has no other way to ride back. "
                + "Which way do people ride back?",
            "The white ways ({0}) are oneway for bicycles, and the route has no other way to ride back. "
                + "Which way do people ride back?", ways.size(), names(ways));
    }

    /**
     * Asks for the way back, and shows the ones there are.
     *
     * @param there the way there
     * @param question what is asked
     * @param others the answers that only belong to this question
     * @param goOn asks again what still has to be asked, and goes on
     */
    private void askForWayBack(WayBack.Stretch there, String question, List<ChoiceOption> others, Runnable goOn) {
        List<Way> ways = there.oneDirection();
        helper.currentWay = there.lastWay();
        List<ChoiceOption> options = new ArrayList<>(others);
        options.add(new ChoiceOption('K', trn("People do ride both ways along it: leave it as it is",
            "People do ride both ways along them: leave them as they are", ways.size()),
            null, () -> {
                ridesBothWays(ways);
                goOn.run();
            }));
        options.add(new ChoiceOption('X', removeLabel(ways.size()), null,
            () -> removeOneDirection(there)));
        options.add(new ChoiceOption('\u238B', tr("Cancel"), null, helper::pause));
        new WayBack(helper, there, goOn).propose(question, there.sinceOneDirection(), options);
    }

    /** Takes the ways out that people cannot ride back along, and goes on before the first of them. */
    private void removeOneDirection(WayBack.Stretch there) {
        List<Way> ways = there.oneDirection();
        List<Integer> indices = IntStream.range(0, there.steps().size())
            .filter(i -> ways.contains(there.steps().get(i).way())).map(i -> there.first() + i).boxed().toList();
        int before = indices.get(0) - 1;
        helper.removeByMapper(indices);
        helper.save();
        helper.notice = null;
        helper.currentNode = before < there.first() ? null : there.steps().get(before - there.first()).to();
        helper.noLinkToPreviousWay = helper.currentNode == null;
        helper.currentIndex = Math.max(0, before);
        helper.callNextWay(helper.currentIndex);
    }

    /** Before the walk ends: the last ways of the route may need a way back too, and those that were left for later. */
    void askAtEnd() {
        int last = helper.tidier().endOfLine() - 1;
        WayBack.Stretch end = helper.stretch(last, null);
        if (needsWayBack(end)) {
            List<Way> ways = end.oneDirection();
            askForMissing(end, trn("The route ends here, but people cannot ride back along the white way ({0}).",
                "The route ends here, but people cannot ride back along the white ways ({0}).", ways.size(), names(ways)));
            return;
        }
        WayBack.Stretch there = IntStream.rangeClosed(0, last)
            .filter(i -> later.contains(helper.members.get(i).getWay()))
            .mapToObj(i -> helper.stretch(i, null)).filter(this::needsWayBack).findFirst().orElse(null);
        if (there == null) {
            askAboutStrays(last + 1);
        } else {
            helper.currentIndex = there.first() + there.steps().size() - 1;
            askForMissing(there, noOtherWay(there.oneDirection()));
        }
    }

    /** Asks what to do with the ways at the end of the list that lead away from the route; ends the walk if there are none. */
    private void askAboutStrays(int first) {
        List<RelationMember> strays = List.copyOf(helper.members.subList(first, helper.members.size()));
        List<Way> ways = strays.stream().map(RelationMember::getWay).toList();
        if (ways.isEmpty()) {
            helper.endWalk();
            return;
        }
        helper.ask(trn("The white way ({0}) is in the route, but the route does not go on over it.",
            "The white ways ({0}) are in the route, but the route does not go on over them.", ways.size(), names(ways)),
            ways, List.of(), number -> { }, List.of(
                new ChoiceOption('X', removeLabel(ways.size()), null, () -> {
                    helper.removeByMapper(IntStream.range(first, helper.members.size()).boxed().toList());
                    helper.save();
                    helper.endWalk();
                }),
                new ChoiceOption('N', trn("Leave it at the end of the list", "Leave them at the end of the list", ways.size()), null,
                    helper::endWalk),
                new ChoiceOption('\u238B', tr("Cancel"), null, helper::pause)));
    }

    private static String removeLabel(int ways) {
        return trn("Remove it from the route", "Remove them from the route", ways);
    }

    private boolean needsWayBack(WayBack.Stretch there) {
        return there != null && !left.containsAll(there.oneDirection());
    }

    private void askForMissing(WayBack.Stretch there, String question) {
        askForWayBack(there, question, List.of(new ChoiceOption('N', tr("Leave it without a way back"), null, () -> {
            left.addAll(there.oneDirection());
            helper.deleteExtraWays();
        })), helper::deleteExtraWays);
    }
}
