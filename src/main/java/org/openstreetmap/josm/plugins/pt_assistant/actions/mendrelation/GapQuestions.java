// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.WayBackFinder.Piece;
import org.openstreetmap.josm.plugins.pt_assistant.data.DirectionGap;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * Asks which ways are missing in a stretch where the directions part and that is only there for a part. The ways that are
 * there keep their roles.
 */
final class GapQuestions {
    private final PersonalTransportMendRelationAction helper;

    GapQuestions(PersonalTransportMendRelationAction helper) {
        this.helper = helper;
    }

    /**
     * Asks for the ways in the first gap of the stretch after a member; the route can also start with it.
     *
     * @return whether the question is shown; the walk goes on when it is answered
     */
    boolean asks(int idx) {
        if (helper.abort || !RouteUtils.isRiddenThereAndBack(helper.relation)) {
            return false;
        }
        boolean isAtStart = idx == 0 && !helper.members.isEmpty() && !helper.members.get(0).getRole().isEmpty();
        DirectionGap gap = DirectionGap.find(helper.members, isAtStart ? 0 : idx + 1);
        if (gap == null) {
            return false;
        }
        new Question(idx, gap, helper.currentNode).ask();
        return true;
    }

    private static Set<Way> ways(DirectionGap gap) {
        return Stream.concat(gap.there().stream(), gap.back().stream()).map(Step::way).collect(Collectors.toSet());
    }

    /** The question for one gap. */
    private final class Question {
        private final int idx;
        private final DirectionGap gap;
        private final Node before;
        private final List<Step> same;
        private final List<Step> other;
        private final WayBackFinder finder;
        private final Set<Node> asked = new HashSet<>();
        private int downloads;

        Question(int idx, DirectionGap gap, Node before) {
            this.idx = idx;
            this.gap = gap;
            this.before = before;
            same = gap.isThere() ? gap.there() : gap.back();
            other = gap.isThere() ? gap.back() : gap.there();
            Set<Way> strays = new HashSet<>(helper.tidier().strays());
            strays.removeAll(ways(gap));
            Set<Way> used = helper.members.stream().map(RelationMember::getWay).collect(Collectors.toSet());
            used.removeAll(strays);
            // where a way was missing that is taken both ways, it was added for the other direction
            other.forEach(s -> used.remove(s.way()));
            finder = new WayBackFinder(helper.relation, used, strays, List.of(gap.to()));
        }

        void ask() {
            List<Way> around = List.copyOf(white());
            if (helper.history().loadsFirst(around, this::ask)) {
                return;
            }
            List<List<Piece>> usual = finder.find(gap.from(), WayBackFinder.PROPOSALS);
            Set<Node> passed = new LinkedHashSet<>(finder.passed());
            List<List<Piece>> found = HistoryProposals.merge(
                helper.history().find(around, finder, List.of(gap.from()), passed), usual);
            if (downloads < WayBack.MOST_DOWNLOADS && helper.downloadsFirst(passed, asked, this::ask)) {
                downloads++;
                return;
            }
            String question = gap.isThere() ? tr("Ways are missing in the way there, between the white ways. Where do people ride?")
                : tr("Ways are missing in the way back, between the white ways. Where do people ride?");
            helper.ask(question, around, found, number -> fill(found.get(number)), List.of(
                new ChoiceOption('N', tr("Leave the gap, and go on after this stretch"), null,
                    () -> helper.goPast(idx, gap.first() + gap.count())),
                new ChoiceOption('X', gap.isThere() ? tr("Choose the whole way there again") : tr("Choose the whole way back again"),
                    null, this::chooseAgain),
                new ChoiceOption('\u238B', tr("Cancel"), null, helper::pause)));
        }

        /** Puts the ways of this direction at the end of the list: the helper then asks for it, and prefers them. */
        private void chooseAgain() {
            List<Way> ways = same.stream().map(Step::way).toList();
            List<Integer> indices = IntStream.range(gap.first(), gap.first() + gap.count())
                .filter(i -> ways.contains(helper.members.get(i).getWay())).boxed().toList();
            List<RelationMember> moved = indices.stream().map(helper.members::get).toList();
            helper.removeMembers(indices);
            helper.insertMembers(moved, helper.members.size() - 1);
            helper.save();
            helper.callNextWay(idx);
        }

        /** Returns the ways on both sides of the gap. */
        private Set<Way> white() {
            int part = gap.first() - 1;
            int join = gap.first() + gap.count();
            Set<Way> white = new LinkedHashSet<>();
            white.add(gap.at() > 0 ? same.get(gap.at() - 1).way() : helper.members.get(gap.isThere() ? part : join).getWay());
            white.add(gap.at() < same.size() ? same.get(gap.at()).way() : helper.members.get(gap.isThere() ? join : part).getWay());
            return white;
        }

        private void fill(List<Piece> path) {
            Command last = UndoRedoHandler.getInstance().getLastCommand();
            List<Piece> wholeOther = other.stream().map(WayBack::whole).toList();
            Map<Way, Set<Node>> places = new LinkedHashMap<>();
            path.forEach(p -> WayBack.addPlaces(places, p));
            Map<Way, List<Way>> parts = places.isEmpty() ? new HashMap<>()
                : WayBack.split(helper, places, () -> tr("the route only uses a part of it"));
            if (parts == null) {
                WayBack.undoFailedSplit(helper, last, helper.members.get(idx).getWay(), this::ask);
                return;
            }
            List<Step> ways = new ArrayList<>();
            path.forEach(p -> ways.addAll(WayBack.steps(p, parts)));
            List<Step> splitOther = new ArrayList<>();
            wholeOther.forEach(p -> splitOther.addAll(WayBack.steps(p, parts)));
            helper.currentNode = before;
            helper.fillGap(gap.first(), gap.count() + splitOther.size() - other.size(), gap.filledWith(ways, splitOther),
                ways.stream().map(Step::way).toList());
        }
    }
}
