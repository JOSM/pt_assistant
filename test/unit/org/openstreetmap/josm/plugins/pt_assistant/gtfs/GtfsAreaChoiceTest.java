// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.swing.JTable;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsAreaChoice.Operator;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheSeeder;

/** Tests for {@link GtfsAreaChoice}: which operators of a feed the cache is filled for. */
class GtfsAreaChoiceTest {

    private static final List<GtfsStop> STOPS = List.of(
        new GtfsStop("n1", "", "North 1", 65.0, 21.0), new GtfsStop("n2", "", "North 2", 65.2, 21.4),
        new GtfsStop("n3", "", "North 3", 65.1, 21.2),
        new GtfsStop("s1", "", "South 1", 55.5, 13.0), new GtfsStop("s2", "", "South 2", 55.7, 13.4),
        new GtfsStop("unused", "", "Unused", 10.0, 10.0), new GtfsStop("nowhere", "", "Nowhere", 0, 0));
    private static final Map<String, Set<String>> CALLS = Map.of("n1", Set.of("1", "3"), "n2", Set.of("1"),
        "n3", Set.of("4"), "s1", Set.of("2", "3"), "s2", Set.of("2"));
    /** Two agencies have the same name. */
    private static final Map<String, String> NAMES = Map.of("1", "North", "4", "North", "2", "South", "3", "Train");
    private static final BBox WHOLE = OsmCacheSeeder.area(new BBox(55.5, 13.0, 65.2, 21.4));

    private static List<Operator> operators(BBox view) {
        return GtfsAreaChoice.operators(STOPS, CALLS, NAMES, view);
    }

    private static List<String> names(List<Operator> operators) {
        return operators.stream().map(Operator::name).toList();
    }

    @Test
    void eachOperatorHasTheAreaOfItsOwnStops() {
        List<Operator> operators = operators(null);
        assertEquals(List.of("North", "South", "Train"), names(operators));
        assertEquals(List.of(3, 2, 2), operators.stream().map(Operator::stops).toList());
        assertEquals(Set.of("1", "4"), operators.get(0).agencyIds());
        assertEquals(OsmCacheSeeder.area(new BBox(65.0, 21.0, 65.2, 21.4)), operators.get(0).area());
    }

    @Test
    void theOperatorOfTheMapViewIsTicked() {
        GtfsAreaChoice south = new GtfsAreaChoice(operators(new BBox(55, 12, 56, 14)), WHOLE);
        assertEquals(List.of("South"), names(south.chosen()));
        assertEquals(List.of(OsmCacheSeeder.area(new BBox(55.5, 13.0, 55.7, 13.4))), south.areas());
        assertEquals(Set.of("2"), south.agencyIds());
        // nothing of the feed in view, or no map: all, as one area
        assertEquals(List.of(WHOLE), new GtfsAreaChoice(operators(new BBox(1, 1, 2, 2)), WHOLE).areas());
        assertEquals(List.of(WHOLE), new GtfsAreaChoice(operators(null), WHOLE).areas());
    }

    @Test
    void whatLiesBetweenTwoOperatorsIsNotDownloaded() {
        GtfsAreaChoice choice = new GtfsAreaChoice(operators(new BBox(55, 12, 56, 14)), WHOLE);
        JTable table = table(choice.panel());
        table.getModel().setValueAt(true, 0, 0);
        assertEquals(List.of("North", "South"), names(choice.chosen()));
        assertEquals(2, choice.areas().size());
        table.getModel().setValueAt(false, 0, 0);
        table.getModel().setValueAt(false, 1, 0);
        assertTrue(choice.areas().isEmpty());
    }

    @Test
    void areasThatOverlapAreTakenTogether() {
        BBox a = new BBox(50, 4, 51, 5);
        BBox inside = new BBox(50.2, 4.2, 50.4, 4.4);
        BBox far = new BBox(55, 4, 56, 5);
        assertEquals(List.of(a, far), GtfsAreaChoice.merge(List.of(a, far, inside)).stream()
            .sorted(java.util.Comparator.comparingDouble(BBox::minLat)).toList());
        // the last one joins the first two
        BBox left = new BBox(50, 4, 51, 5);
        BBox right = new BBox(50, 6, 51, 7);
        assertEquals(List.of(new BBox(50, 4, 51, 7)),
            GtfsAreaChoice.merge(List.of(left, right, new BBox(50, 5, 51, 6))));
    }

    private static JTable table(Container in) {
        for (Component c : in.getComponents()) {
            if (c instanceof JTable t) {
                return t;
            }
            JTable found = c instanceof Container inner ? table(inner) : null;
            if (found != null) {
                return found;
            }
        }
        return null;
    }
}
