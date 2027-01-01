// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.ColorPalette;

/**
 * Asks about roads that a bus route goes over and that {@code access=no} closes to buses: when the bus really passes
 * there, it is the tags of the road that need fixing, not the route.
 */
public final class BusAccessQuestion {

    private BusAccessQuestion() {
    }

    /**
     * What the mapper can answer.
     *
     * @param tag adds the key with the value yes to the ways
     * @param otherWays shows other ways for the route, or null if there are none to show
     * @param closed runs before anything else once the question is answered or left
     */
    public record Answers(TagWays tag, Runnable otherWays, Runnable closed) {
    }

    /** Adds a tag to roads. */
    @FunctionalInterface
    public interface TagWays {
        /** Adds {@code key=yes} to the ways. */
        void add(Collection<Way> ways, String key);
    }

    /**
     * Shows the roads on the map and the question in the panel. Call it on the event dispatch thread.
     *
     * @param roads the roads the question is about
     * @param all these and the others that are closed to buses in the same way in the routes concerned
     * @param keys the tags to choose from, each of them opens the roads
     * @return takes the question off the map without an answer
     */
    public static Runnable show(Collection<Way> roads, Collection<Way> all, List<String> keys, Answers answers) {
        List<ProposalLines.OnRoad> drawn = List.of(new ProposalLines.OnRoad('?', ColorPalette.ORANGE,
            roads.stream().map(Way::getNodes).toList()));
        AutoScaleAction.zoomTo(roads);
        boolean numeric = PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
        SolutionComparison shown = SolutionComparison.open(MendRelationOverlay.stopWayLayer(drawn, () -> null));
        List<ChoiceOption> choices = new ArrayList<>();
        for (String key : keys) {
            choices.add(option(numeric, choices.size(), trn("Add {1} to this road", "Add {1} to these {0} roads",
                roads.size(), roads.size(), key + "=yes"), answers, () -> answers.tag().add(roads, key)));
        }
        if (all.size() > roads.size()) {
            for (String key : keys) {
                choices.add(option(numeric, choices.size(), trn("Add {1} to the {0} road of the route with access=no",
                    "Add {1} to all {0} roads of the route with access=no", all.size(), all.size(), key + "=yes"), answers,
                    () -> answers.tag().add(all, key)));
            }
        }
        List<ChoiceOption> others = new ArrayList<>();
        if (answers.otherWays() != null) {
            others.add(new ChoiceOption(numeric ? '6' : 'N', tr("The bus goes another way"), null, () -> {
                answers.closed().run();
                answers.otherWays().run();
            }));
        }
        others.add(new ChoiceOption('\u238B', tr("Leave it as it is"), null, answers.closed()));
        shown.ask(trn("access=no closes {1} to buses. Does the bus really pass there?",
            "access=no closes {0} roads of this route to buses: {1}. Does the bus really pass there?", roads.size(),
            roads.size(), RoutingHelperChoicePanel.describeWays(new ArrayList<>(roads))), choices, others, null);
        MainApplication.getMap().mapView.repaint();
        return shown::close;
    }

    private static ChoiceOption option(boolean numeric, int number, String label, Answers answers, Runnable then) {
        return new ChoiceOption((char) ((numeric ? '1' : 'A') + number), label, null, () -> {
            answers.closed().run();
            then.run();
        });
    }
}
