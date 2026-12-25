// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.wizard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.gui.mappaint.styleelement.LabelCompositionStrategy.DeriveLabelFromNameTagsCompositionStrategy;
import org.openstreetmap.josm.gui.preferences.ToolbarPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

@BasicPreferences
class PTWizardTest {

    private static final String OLD_BUSES = "[out:xml][timeout:325][bbox:{{bbox}}];(  (    node[\"highway\"=\"bus_stop\"];  );"
        + "  ._;<;);(._;>;);out meta;";

    @BeforeEach
    void clear() {
        Config.getPref().putListOfMaps(OverpassQueries.PREF, null);
        Config.getPref().putList("toolbar", null);
        PTProperties.INCLUDE_NON_PT_ROUTES.put(false);
    }

    private static List<String> texts(Set<Topic> topics, boolean suggest) {
        return WizardDialog.changes(PTWizard.pages(topics, suggest)).stream().map(WizardPage.Change::text)
            .collect(Collectors.toList());
    }

    private static List<Map<String, String>> saved() {
        return Config.getPref().getListOfMaps(OverpassQueries.PREF, java.util.Collections.emptyList());
    }

    @Test
    void theFirstTimeItSuggestsWhatFitsTheTopic() {
        List<String> pt = texts(EnumSet.of(Topic.PUBLIC_TRANSPORT), true);
        assertTrue(pt.contains("Install the plugin 'todo'"), pt.toString());
        assertTrue(pt.contains("Install the plugin 'duckdb-geoparquet'"));
        assertTrue(pt.contains("Add the Overpass query 'Buses'"));
        assertTrue(pt.contains("Add the map style 'Public Transport'"));
        assertFalse(pt.contains("Add the Overpass query 'Hiking routes'"));
        List<String> hiking = texts(EnumSet.of(Topic.HIKING), true);
        assertTrue(hiking.contains("Add the Overpass query 'Hiking routes'"), hiking.toString());
        assertTrue(hiking.contains("Add the map style 'Numbered Walking Node Networks'"));
        assertFalse(hiking.contains("Install the plugin 'duckdb-geoparquet'"));
        // afterwards it leaves out what the mapper left out
        assertEquals(List.of(), texts(EnumSet.allOf(Topic.class), false));
    }

    @Test
    void nothingChangesBeforeTheEnd() {
        List<String> toolbar = new ArrayList<>(ToolbarPreferences.getToolString());
        PTWizard.pages(EnumSet.allOf(Topic.class), true).forEach(WizardPage::getChanges);
        assertEquals(toolbar, new ArrayList<>(ToolbarPreferences.getToolString()));
        assertEquals(List.of(), saved());
    }

    @Test
    void queriesHaveLineBreaksAndTheOldOneIsReplaced() {
        Map<String, String> mine = query("Mine", "node[a=b];out;");
        Map<String, String> trams = query("Trams", "my own trams");
        Config.getPref().putListOfMaps(OverpassQueries.PREF, new ArrayList<>(List.of(mine,
            query("Buses", OLD_BUSES), trams)));
        ChoicePage page = page(true);
        List<WizardPage.Change> changes = page.getChanges();
        assertTrue(changes.stream().anyMatch(c -> c.text().startsWith("Replace the Overpass query 'Buses'")));
        // a query of the mapper with the same name is not touched
        assertTrue(changes.stream().noneMatch(c -> c.text().contains("Trams")));
        WizardDialog.apply(changes);
        assertTrue(saved().contains(mine));
        assertTrue(saved().contains(trams));
        List<Map<String, String>> buses = saved().stream().filter(m -> "Buses".equals(m.get("key"))).toList();
        assertEquals(1, buses.size());
        assertTrue(buses.get(0).get("query").lines().count() > 10);
        assertEquals("[out:xml][timeout:325][bbox:{{bbox}}];", buses.get(0).get("query").lines().findFirst().orElse(""));

        assertEquals(List.of(), page(true).getChanges());
        page = page(false);
        page.select("Buses", false);
        WizardDialog.apply(page.getChanges());
        assertTrue(saved().stream().noneMatch(m -> "Buses".equals(m.get("key"))));
        assertTrue(saved().contains(mine));
    }

    private static Map<String, String> query(String key, String text) {
        return new java.util.HashMap<>(Map.of("key", key, "query", text));
    }

    private static ChoicePage page(boolean suggest) {
        return new ChoicePage("", "", OverpassQueries.items(), EnumSet.allOf(Topic.class), suggest);
    }

    @Test
    void theQueriesAreWellFormed() {
        for (OverpassQueries.Query q : OverpassQueries.ALL) {
            assertEquals(count(q.text(), '('), count(q.text(), ')'), q.name());
            assertEquals(count(q.text(), '['), count(q.text(), ']'), q.name());
            assertEquals(0, count(q.text(), '"') % 2, q.name());
            assertTrue(q.text().lines().skip(1).filter(l -> !l.strip().equals("(")).allMatch(l -> l.endsWith(";")),
                q.text());
        }
        String trains = OverpassQueries.ALL.stream().filter(q -> "Trains".equals(q.name())).findFirst().orElseThrow().text();
        assertFalse(trains.contains("tram\""));
    }

    private static long count(String text, char c) {
        return text.chars().filter(x -> x == c).count();
    }

    @Test
    void buttonsAreAddedToTheToolbarAsItIs() {
        List<String> before = new ArrayList<>(ToolbarPreferences.getToolString());
        PTWizard.changeToolbar("icons/splitroundabout", true);
        PTWizard.changeToolbar("icons/splitroundabout", true);
        List<String> expected = new ArrayList<>(before);
        expected.add("icons/splitroundabout");
        assertEquals(expected, new ArrayList<>(ToolbarPreferences.getToolString()));
        PTWizard.changeToolbar("icons/splitroundabout", false);
        assertEquals(before, new ArrayList<>(ToolbarPreferences.getToolString()));
    }

    @Test
    void thePlatformNumberComesBehindTheNameOnTheMap() {
        SettingsPage page = new SettingsPage(false);
        page.selectPlatformOnMap(true);
        WizardDialog.apply(page.getChanges());
        Node stop = new Node();
        stop.put("name", "Station");
        stop.put("local_ref", "3");
        assertEquals("Station (3)", new DeriveLabelFromNameTagsCompositionStrategy().compose(stop));

        page.selectPlatformOnMap(false);
        WizardDialog.apply(page.getChanges());
        assertEquals("Station", new DeriveLabelFromNameTagsCompositionStrategy().compose(stop));
        assertEquals(List.of(), page.getChanges());
    }

    @Test
    void settingsAreOnlyChangedWhenTheyDiffer() {
        SettingsPage page = new SettingsPage(false);
        assertEquals(List.of(), page.getChanges());
        page.select(PTProperties.INCLUDE_NON_PT_ROUTES, true);
        assertEquals(1, page.getChanges().size());
        WizardDialog.apply(page.getChanges());
        assertTrue(PTProperties.INCLUDE_NON_PT_ROUTES.get());
        assertEquals(List.of(), page.getChanges());
    }

    @Test
    void aChangeThatFailsDoesNotStopTheOthers() {
        List<String> done = new ArrayList<>();
        WizardDialog.apply(List.of(new WizardPage.Change("bad", () -> {
            throw new IllegalStateException("test");
        }), new WizardPage.Change("good", () -> done.add("good"))));
        assertEquals(List.of("good"), done);
    }
}
