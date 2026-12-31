// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.wizard;

import static org.openstreetmap.josm.tools.I18n.marktr;
import static org.openstreetmap.josm.tools.I18n.tr;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.spi.preferences.Config;

/** The queries that the wizard can add to the ones saved in JOSM's window for downloads from Overpass. */
final class OverpassQueries {

    /** Where JOSM keeps the queries, and how it writes the time of the last change. */
    static final String PREF = "download.overpass.queries";
    private static final DateTimeFormatter LAST_EDIT = DateTimeFormatter.ofPattern("HH:mm:ss, dd-MM-yyyy");

    private static final String START = "[out:xml][timeout:325][bbox:{{bbox}}];\n(\n";
    private static final String END = ");\n(._;>;);\nout meta;";

    /**
     * A query.
     *
     * @param name its name in English
     * @param topic what it is of use for
     * @param text the query
     */
    record Query(String name, Topic topic, String text) {
        String label() {
            return tr(name);
        }
    }

    static final List<Query> ALL = List.of(
        new Query(marktr("Buses"), Topic.PUBLIC_TRANSPORT, stops("""
                node["highway"="bus_stop"];
                node["public_transport"="platform"]["train"!="yes"]["ferry"!="yes"];
                node["public_transport"="stop_position"]["train"!="yes"]["ferry"!="yes"];
            """, """
              way["highway"="platform"];
              nwr["amenity"="shelter"];
              relation["route"~"^(bus|trolleybus|coach)$"];
            """)),
        new Query(marktr("Trams"), Topic.PUBLIC_TRANSPORT, stops("""
                node["railway"="tram_stop"];
                node["public_transport"="platform"]["train"!="yes"]["ferry"!="yes"];
                node["public_transport"="stop_position"]["train"!="yes"]["ferry"!="yes"];
            """, """
              way["railway"="platform"];
              nwr["amenity"="shelter"];
              relation["route"="tram"];
            """)),
        new Query(marktr("Subway / Metro"), Topic.PUBLIC_TRANSPORT, stops("""
                node["railway"="station"]["station"="subway"];
                node["railway"="subway_entrance"];
                node["public_transport"]["subway"="yes"];
            """, """
              way["railway"="platform"];
              relation["route"="subway"];
            """)),
        new Query(marktr("Trains"), Topic.PUBLIC_TRANSPORT, stops("""
                node["railway"~"^(station|halt|stop)$"];
                node["public_transport"]["train"="yes"];
            """, """
              way["railway"="platform"];
              relation["route"~"^(train|light_rail)$"];
            """)),
        new Query(marktr("Cycling routes"), Topic.CYCLING, START
            + "  relation[\"type\"~\"^(route|network)$\"][\"route\"~\"^(bicycle|mtb)$\"];\n"
            + "  relation[\"type\"=\"network\"][\"network:type\"=\"node_network\"];\n"
            + "  node[~\"^[lrni]cn_ref$\"~\".\"];\n" + END),
        new Query(marktr("Hiking routes"), Topic.HIKING, START
            + "  relation[\"type\"~\"^(route|network)$\"][\"route\"~\"^(hiking|foot|walking)$\"];\n"
            + "  relation[\"type\"=\"network\"][\"network:type\"=\"node_network\"];\n"
            + "  node[~\"^[lrni]wn_ref$\"~\".\"];\n" + END));

    private OverpassQueries() {
    }

    private static String stops(String stops, String others) {
        return START + "  (\n" + stops + "  );\n  ._;<;\n" + others + END;
    }

    /** Returns the queries as things to choose from. */
    static List<ChoicePage.Item> items() {
        List<ChoicePage.Item> items = new ArrayList<>();
        for (Query q : ALL) {
            Map<String, String> saved = find(q);
            String name = q.label();
            boolean present = saved != null && q.text().equals(saved.get("query"));
            boolean old = saved != null && isFromOldWizard(saved.get("query"));
            WizardPage.Change add = saved == null
                ? new WizardPage.Change(tr("Add the Overpass query ''{0}''", name), () -> save(q))
                : old ? new WizardPage.Change(tr("Replace the Overpass query ''{0}'' by a corrected one, with line breaks",
                    name), () -> save(q)) : null;
            String description = present || saved == null ? describe(q.topic())
                : old ? tr("The earlier wizard saved it as one long line. This one has line breaks, and is corrected.")
                : tr("You have a query of your own with this name. It is left as it is.");
            items.add(new ChoicePage.Item(name, description, Set.of(q.topic()), present, add,
                new WizardPage.Change(tr("Remove the Overpass query ''{0}''", name), () -> remove(q))));
        }
        return items;
    }

    private static String describe(Topic topic) {
        return switch (topic) {
            case CYCLING, HIKING -> tr("The routes, the networks, and the numbered nodes.");
            case PUBLIC_TRANSPORT -> tr("The stops, the platforms, and the routes.");
        };
    }

    /** Returns whether the wizard of earlier versions wrote the query: it lost the line breaks. */
    static boolean isFromOldWizard(String query) {
        return query != null && query.startsWith("[out:xml][timeout:325][bbox:{{bbox}}];(") && !query.contains("\n");
    }

    private static Map<String, String> find(Query q) {
        return Config.getPref().getListOfMaps(PREF, Collections.emptyList()).stream().filter(m -> isCalled(m, q)).findFirst()
            .orElse(null);
    }

    private static boolean isCalled(Map<String, String> saved, Query q) {
        return q.label().equals(saved.get("key")) || q.name().equals(saved.get("key"));
    }

    static void save(Query q) {
        Map<String, String> entry = new HashMap<>();
        entry.put("key", q.label());
        entry.put("query", q.text());
        entry.put("lastEdit", LocalDateTime.now(ZoneId.systemDefault()).format(LAST_EDIT));
        List<Map<String, String>> all = new ArrayList<>(Config.getPref().getListOfMaps(PREF, Collections.emptyList()));
        all.removeIf(m -> isCalled(m, q));
        all.add(entry);
        Config.getPref().putListOfMaps(PREF, all);
    }

    private static void remove(Query q) {
        List<Map<String, String>> all = new ArrayList<>(Config.getPref().getListOfMaps(PREF, Collections.emptyList()));
        all.removeIf(m -> isCalled(m, q) && q.text().equals(m.get("query")));
        Config.getPref().putListOfMaps(PREF, all);
    }
}
