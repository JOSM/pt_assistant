// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.DefaultTableModel;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;

/**
 * Finds the routes that OSM has under another operator for variants that would otherwise get a new route, and asks
 * whether the operator of the feed took them over. The tags alone do not tell: two operators can both have a line 1.
 */
final class OtherOperatorRoutes {

    /**
     * An OSM route that may be the one of a variant.
     *
     * @param variant the variant of the feed
     * @param relation the OSM route
     * @param shared how many platforms they have in common, in the same order
     * @param variantStops how many stops the variant has
     * @param routeStops how many platforms the OSM route has
     */
    record Candidate(GtfsVariant variant, Relation relation, int shared, int variantStops, int routeStops) {
    }

    private OtherOperatorRoutes() {
    }

    /**
     * Finds the routes with the number of the line and at least half of its stops, but another operator.
     *
     * @param variants the variants that have no route
     * @param used the routes that other variants have, or that the mapper said are not the ones
     * @param stops the stops of the variants, by stop_id
     * @param routesById the GTFS routes of the variants, by route_id
     * @param data the OSM data
     * @param profile the operator profile
     * @return at most one route for each variant, in the order of the variants
     */
    static List<Candidate> find(List<GtfsVariant> variants, Collection<Relation> used, Map<String, GtfsStop> stops,
        Map<String, GtfsRoute> routesById, DataSet data, GtfsOperatorProfile profile) {
        List<Relation> relations = GtfsOsmIntegrator.findCandidateRouteRelations(data).stream()
            .filter(r -> !used.contains(r)).toList();
        if (variants.isEmpty() || relations.isEmpty()) {
            return List.of();
        }
        Map<String, List<OsmPrimitive>> platformsByRef = GtfsOsmIntegrator.indexPlatformsByRef(data, profile);
        List<List<Set<PlatformKey>>> platforms = new ArrayList<>();
        for (GtfsVariant variant : variants) {
            platforms.add(GtfsOsmIntegrator.resolveVariantCalls(variant, routesById.get(variant.getRouteId()), stops,
                platformsByRef, data, profile));
        }
        int[] matches = GtfsRouteMatcher.matchRoutesOfOtherOperators(variants, platforms, relations, routesById, profile);
        List<Candidate> out = new ArrayList<>();
        for (int i = 0; i < matches.length; i++) {
            if (matches[i] >= 0) {
                Relation relation = relations.get(matches[i]);
                List<PlatformKey> ofRoute = GtfsRouteMatcher.platformSequence(relation);
                out.add(new Candidate(variants.get(i), relation,
                    GtfsRouteMatcher.sharedCalls(platforms.get(i), ofRoute), variants.get(i).getStopIds().size(),
                    ofRoute.size()));
            }
        }
        return out;
    }

    /**
     * Asks which of the routes to take over.
     *
     * @param parent the window that asks
     * @param candidates the routes found
     * @param labels what to call each variant
     * @param operator the operator of the feed; may be empty
     * @return the routes to update instead of making new ones, by variant; null if the mapper cancelled
     */
    static Map<GtfsVariant, Relation> ask(Component parent, List<Candidate> candidates, Map<GtfsVariant, String> labels,
        String operator) {
        DefaultTableModel model = new DefaultTableModel(new String[] {tr("Take over"), tr("Variant in the feed"),
            tr("Route in OSM"), tr("Its operator"), tr("Stops in common")}, 0) {
            @Override
            public Class<?> getColumnClass(int column) {
                return column == 0 ? Boolean.class : String.class;
            }

            @Override
            public boolean isCellEditable(int row, int column) {
                return column == 0;
            }
        };
        for (Candidate c : candidates) {
            model.addRow(new Object[] {true, labels.get(c.variant()), describe(c.relation()),
                c.relation().get("operator"),
                tr("{0} (feed: {1}, OSM: {2})", c.shared(), c.variantStops(), c.routeStops())});
        }
        JTable table = new JTable(model);
        int[] widths = {70, 230, 300, 170, 150};
        for (int i = 0; i < widths.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(920, Math.min(300, 40 + table.getRowHeight() * (candidates.size() + 1))));
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        String found = trn("OSM has {0} route with the same number and stops, but another operator.",
            "OSM has {0} routes with the same number and stops, but another operator.", candidates.size(),
            candidates.size());
        String question = operator.isEmpty()
            ? tr("If the operator of this feed runs the line now, update the route. If both run a line with this number, "
                + "make new ones.")
            : tr("If {0} runs the line now, update the route. If both run a line with this number, make new ones.",
                operator);
        panel.add(new JLabel("<html>" + escape(found) + "<br>" + escape(question) + "</html>"), BorderLayout.NORTH);
        panel.add(scroll, BorderLayout.CENTER);
        String[] buttons = {tr("Update the ticked routes"), tr("Make new routes for all"), tr("Cancel")};
        int choice = JOptionPane.showOptionDialog(parent, panel, tr("Routes of another operator"),
            JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, buttons, buttons[2]);
        if (choice != 0) {
            return choice == 1 ? Map.of() : null;
        }
        Map<GtfsVariant, Relation> out = new LinkedHashMap<>();
        for (int i = 0; i < candidates.size(); i++) {
            if (Boolean.TRUE.equals(model.getValueAt(i, 0))) {
                out.put(candidates.get(i).variant(), candidates.get(i).relation());
            }
        }
        return out;
    }

    static String describe(Relation relation) {
        String name = relation.get("name");
        if (name == null) {
            Map<String, String> tags = relation.getKeys();
            name = tags.getOrDefault("ref", "") + " " + tags.getOrDefault("from", "?") + " → "
                + tags.getOrDefault("to", "?");
        }
        return name.trim() + " (" + relation.getUniqueId() + ")";
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;");
    }
}
