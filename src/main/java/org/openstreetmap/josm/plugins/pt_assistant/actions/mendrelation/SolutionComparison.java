// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.awt.Color;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.layer.AbstractMapViewPaintable;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.editor.DrivingSide;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.ColorPalette;

/**
 * Different ways between the same two stops, next to each other on the map, with a choice for each in the helper's
 * panel. The map stays free: the mapper can zoom in or look at the imagery before choosing.
 */
final class SolutionComparison {

    /** How many solutions can be compared at once: each needs a colour and a key. */
    static final int MOST = ColorPalette.FIVE_COLORS.size();

    private final MapFrame map;
    private final AbstractMapViewPaintable layer;
    private KeyListener keys;

    private SolutionComparison(MapFrame map, AbstractMapViewPaintable layer) {
        this.map = map;
        this.layer = layer;
    }

    AbstractMapViewPaintable layer() {
        return layer;
    }

    KeyListener keys() {
        return keys;
    }

    /**
     * Shows the solutions.
     *
     * @param route the route that is being edited
     * @param question what is asked, above the choices
     * @param paths the ways of each solution, from the way of the one stop to that of the other; at most {@link #MOST}
     * @param labels what tells the solutions apart
     * @param actions what else can be done; the comparison is taken off the map before they run
     * @param escape what the Escape key does; as for {@code actions}
     * @param journal what the helper did so far, or null
     * @param chosen gets the number of the solution that was chosen, from 0; as for {@code actions}
     */
    static SolutionComparison show(Relation route, String question, List<List<Way>> paths, List<String> labels,
            List<ChoiceOption> actions, ChoiceOption escape, HelperJournal journal, IntConsumer chosen) {
        List<ProposalLines.Proposal> proposals = proposals(paths.stream()
            .map(ways -> PublicTransportMendRelationAction.pathNodes(null, ways, null)).toList());
        MapFrame map = MainApplication.getMap();
        SolutionComparison shown = new SolutionComparison(map, MendRelationOverlay.proposalsLayer(proposals,
            DrivingSide.isLeftHand(route), List::of, () -> null, Color.WHITE, Color.GRAY));
        if (route.getDataSet() != null) {
            route.getDataSet().clearSelection();
        }
        Bounds view = PublicTransportMendRelationAction.proposalView(null, null, null, paths);
        if (view != null) {
            map.mapView.zoomTo(view);
        }
        shown.ask(question, variants(labels, chosen), Stream.concat(actions.stream(), Stream.of(escape)).toList(), journal);
        return shown;
    }

    private static char firstKey() {
        return PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get() ? '1' : 'A';
    }

    /** Returns the lines for the map, each with its colour and key; at most {@link #MOST}. */
    static List<ProposalLines.Proposal> proposals(List<List<Node>> paths) {
        return IntStream.range(0, paths.size()).mapToObj(i -> new ProposalLines.Proposal((char) (firstKey() + i),
            ColorPalette.FIVE_COLORS.get(i), paths.get(i))).toList();
    }

    /** Returns the choices that go with {@link #proposals}. */
    static List<ChoiceOption> variants(List<String> labels, IntConsumer chosen) {
        return IntStream.range(0, labels.size()).mapToObj(i -> new ChoiceOption((char) (firstKey() + i), labels.get(i),
            ColorPalette.FIVE_COLORS.get(i), () -> chosen.accept(i))).toList();
    }

    /** Returns a question that is not asked yet, about what the layer draws. */
    static SolutionComparison open(AbstractMapViewPaintable layer) {
        return new SolutionComparison(MainApplication.getMap(), layer);
    }

    /**
     * Shows the layer on the map and the choices in the panel, each with its key. All of it is taken off the map
     * before what was chosen runs.
     *
     * @param escape the other choices, that of the Escape key last
     */
    void ask(String question, List<ChoiceOption> choices, List<ChoiceOption> escape, HelperJournal journal) {
        List<ChoiceOption> variants = choices.stream().map(this::closing).toList();
        List<ChoiceOption> others = escape.stream().map(this::closing).toList();
        char last = escape.get(escape.size() - 1).key();
        keys = new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                char typed = e.getKeyCode() == KeyEvent.VK_ESCAPE ? last : Character.toUpperCase(e.getKeyChar());
                Stream.concat(variants.stream(), others.stream()).filter(option -> option.key() == typed).findFirst()
                    .ifPresent(option -> {
                        e.consume();
                        option.onSelect().run();
                    });
            }
        };
        map.mapView.addTemporaryLayer(layer);
        map.mapView.addKeyListener(keys);
        RoutingHelperChoicePanel.showOnMap(new RoutingHelperChoicePanel(question, variants, others, journal,
            ColorPalette.ROUTING_HELPER_STOP_WAY_BACKGROUND));
        map.mapView.requestFocus();
    }

    private ChoiceOption closing(ChoiceOption option) {
        return new ChoiceOption(option.key(), option.label(), option.badgeColor(), closing(option.onSelect()));
    }

    /** Takes the comparison off the map without an answer. */
    void close() {
        closing(() -> { }).run();
    }

    private Runnable closing(Runnable then) {
        return () -> {
            map.mapView.removeKeyListener(keys);
            map.mapView.removeTemporaryLayer(layer);
            RoutingHelperChoicePanel.hideFromMap();
            then.run();
        };
    }
}
