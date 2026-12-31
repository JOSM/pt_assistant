// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.WayBackFinder.Piece;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;

/**
 * Adds the way there to a bicycle route that only has the way back somewhere: it goes over ways that people can only take
 * in the other direction.
 */
final class WayThere {
    private static final int PROPOSALS = 3;
    /** How far before the way back the way there can start, in ways. */
    private static final int MOST_BEFORE = 10;

    /** A way there, from the start of one of the steps. */
    private record Proposal(int from, List<Piece> path, double cost) {
    }

    private final PersonalTransportMendRelationAction helper;
    private final WayBack.Stretch stretch;
    private final int run;
    private final Runnable remove;
    private final Set<Way> excluded;
    private final Set<Node> asked = new HashSet<>();
    private int downloads;

    /**
     * Prepares the way there.
     *
     * @param helper the routing helper
     * @param stretch the ways up to the end of the way back, as the route lists them
     * @param run the first of its steps that people can only take back
     * @param remove proposes to remove the way back
     */
    WayThere(PersonalTransportMendRelationAction helper, WayBack.Stretch stretch, int run, Runnable remove) {
        this.helper = helper;
        this.stretch = stretch;
        this.run = run;
        this.remove = remove;
        this.excluded = WayBack.usedElsewhere(helper.members, stretch);
        stretch.steps().forEach(s -> excluded.add(s.way()));
    }

    /** Searches for ways there, and shows them; proposes to remove the way back if there are none. */
    void propose() {
        Set<Node> passed = new LinkedHashSet<>();
        List<Proposal> found = find(passed);
        if (downloads < WayBack.MOST_DOWNLOADS && helper.downloadsFirst(passed, asked, this::propose)) {
            downloads++;
            return;
        }
        if (found.isEmpty()) {
            remove.run();
            return;
        }
        List<Way> ways = stretch.steps().subList(run, stretch.steps().size()).stream().map(Step::way).toList();
        helper.ask(trn("People can only ride back along the white way ({0}). Which way do they ride there?",
                "People can only ride back along the white ways ({0}). Which way do they ride there?",
                ways.size(), PublicTransportMendRelationAction.names(ways)), ways,
            found.stream().map(Proposal::path).toList(), number -> finish(found.get(number)),
            List.of(new ChoiceOption('X', tr("None of these: remove it, or something else"), null, remove),
                new ChoiceOption('\u238B', tr("Cancel"), null, helper::pause)));
    }

    /** The directions can also part before the first way that people can only take back. */
    private List<Proposal> find(Set<Node> passed) {
        WayBackFinder finder = new WayBackFinder(helper.relation, excluded, List.of(stretch.end()));
        List<Proposal> all = new ArrayList<>();
        double shared = 0;
        for (int i = run; i >= Math.max(0, run - MOST_BEFORE); i--) {
            if (i < run) {
                Step step = stretch.steps().get(i);
                if (ThereAndBack.isAgainstOneway(new Step(step.way(), step.to(), step.from()))) {
                    break;
                }
                // what people have to ride less over the ways of the route, when the way there starts before them
                shared += step.way().getLength();
            }
            List<List<Piece>> paths = finder.find(stretch.steps().get(i).from(), 1);
            passed.addAll(finder.passed());
            if (!paths.isEmpty()) {
                all.add(new Proposal(i, paths.get(0), WayBackFinder.length(paths.get(0)) - shared));
            }
        }
        all.sort(Comparator.comparingDouble(Proposal::cost));
        List<Proposal> different = new ArrayList<>();
        Set<Way> used = new HashSet<>();
        for (Proposal proposal : all) {
            if (different.size() < PROPOSALS && (used.isEmpty() || WayBackFinder.isOther(proposal.path(), used))) {
                different.add(proposal);
                proposal.path().forEach(p -> used.add(p.way()));
            }
        }
        return different;
    }

    private void finish(Proposal chosen) {
        Command before = UndoRedoHandler.getInstance().getLastCommand();
        Map<Way, Set<Node>> places = new LinkedHashMap<>();
        chosen.path().forEach(p -> WayBack.addPlaces(places, p));
        Map<Way, List<Way>> parts = WayBack.split(helper, places, () -> tr("the way there only uses a part of it"));
        if (parts == null) {
            WayBack.undoFailedSplit(helper, before, stretch.steps().get(run).way(), this::propose);
            return;
        }
        List<Step> there = new ArrayList<>();
        chosen.path().forEach(p -> there.addAll(WayBack.steps(p, parts)));
        List<Step> back = new ArrayList<>(stretch.steps().subList(chosen.from(), stretch.steps().size()).stream()
            .map(s -> new Step(s.way(), s.to(), s.from())).toList());
        Collections.reverse(back);
        List<RelationMember> members = new ArrayList<>(stretch.steps().subList(0, chosen.from()).stream()
            .map(s -> new RelationMember("", s.way())).toList());
        members.addAll(ThereAndBack.arrange(there, back));
        helper.replaceStretch(stretch, members, stretch.end(), stretch.steps().stream().map(Step::way).toList());
    }
}
