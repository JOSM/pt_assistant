// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.IntConsumer;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.validation.GpxItineraryChecker;

/** Lets the mapper choose between several repairs of a route that the validator found, as the routing helper does. */
public final class RepairChoice {

    /** How many repairs can be compared at once. */
    public static final int MOST = SolutionComparison.MOST;

    private RepairChoice() {
    }

    /**
     * Shows the repairs next to each other on the map, with a button for each in the panel. Call it on the event
     * dispatch thread.
     *
     * @param route the route to repair
     * @param from the stop where the part to repair starts
     * @param to the stop where it ends
     * @param paths the ways of each repair, at most {@link #MOST}
     * @param routes for each repair the other routes that go that way; can be empty
     * @param more shows other repairs, or null if these are all
     * @param chosen gets the number of the repair that was chosen, from 0; not called if there is none
     * @param closed runs before anything else once the question is answered or left
     * @return takes the question off the map without an answer
     */
    public static Runnable show(Relation route, OsmPrimitive from, OsmPrimitive to, List<List<Way>> paths,
            List<? extends Collection<Relation>> routes, Runnable more, IntConsumer chosen, Runnable closed) {
        List<LegSolutions.Solution> solutions = new ArrayList<>();
        for (int i = 0; i < paths.size(); i++) {
            solutions.add(new LegSolutions.Solution(paths.get(i), List.copyOf(routes.get(i))));
        }
        List<ChoiceOption> actions = more == null ? List.of() : List.of(new ChoiceOption(
            PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get() ? '6' : 'N', tr("Show other ways"), null, () -> {
                closed.run();
                more.run();
            }));
        SolutionComparison shown = SolutionComparison.show(route,
            tr("The route has a problem from {0} to {1}. Which way does it go?", LegSolutions.nameOf(from),
                LegSolutions.nameOf(to)), paths,
            LegSolutions.labels(route, solutions, null, GpxItineraryChecker.collectLoadedGpxTracks()), actions,
            new ChoiceOption('\u238B', tr("Leave the route as it is"), null, closed), null, number -> {
                closed.run();
                chosen.accept(number);
            });
        return shown::close;
    }
}
