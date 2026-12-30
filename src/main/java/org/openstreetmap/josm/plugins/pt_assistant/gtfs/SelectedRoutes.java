// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.swing.DefaultCellEditor;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.AbstractTableModel;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.IPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.PrimitiveId;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;

/**
 * Offers the routes the mapper selected in JOSM for the variants that would otherwise get a new route, and tells how
 * much each looks like its variant. The mapper has the last word, so nothing is ruled out here.
 */
final class SelectedRoutes {

    /** A stop of a route this near to a stop of the feed is the same stop, whatever its tags. */
    private static final double SAME_STOP_METRES = 50;

    /**
     * A variant that has no route yet.
     *
     * @param variant the variant of the feed
     * @param route its GTFS route
     * @param label what to call it
     * @param calls the stops it calls at
     */
    record Wanted(GtfsVariant variant, GtfsRoute route, String label, List<VariantCalls.Call> calls) {
    }

    /**
     * How much a route looks like a variant.
     *
     * @param shared how many stops they have in common, in the same order
     * @param backwards how many they would have in common if the route went the other way
     * @param variantStops how many stops the variant has
     * @param routeStops how many stops the OSM route has
     */
    record Similarity(int shared, int backwards, int variantStops, int routeStops) {
        /** Returns the part of the stops of the longer one that both have, in percent. */
        int percent() {
            int most = Math.max(variantStops, routeStops);
            return most == 0 ? 0 : 100 * shared / most;
        }

        boolean isOppositeDirection() {
            return backwards > shared;
        }

        /** Returns whether they have at least half of the stops of the shorter one in common. */
        boolean isLikely() {
            return shared >= 2 && 2 * shared >= Math.min(variantStops, routeStops) && !isOppositeDirection();
        }
    }

    private SelectedRoutes() {
    }

    /**
     * Returns the routes among some objects: the route relations themselves and those of a route_master.
     *
     * @param selected the selected objects; they may be of another data set
     * @param data the data set to find them in
     */
    static List<Relation> routes(Collection<? extends PrimitiveId> selected, DataSet data) {
        Set<Relation> out = new LinkedHashSet<>();
        for (PrimitiveId id : selected) {
            if (!(data.getPrimitiveById(id) instanceof Relation relation) || relation.isDeleted()) {
                continue;
            }
            if (relation.hasTag("type", "route_master")) {
                relation.getMemberPrimitives(Relation.class).stream().filter(SelectedRoutes::isRoute).forEach(out::add);
            } else if (isRoute(relation)) {
                out.add(relation);
            }
        }
        return new ArrayList<>(out);
    }

    private static boolean isRoute(Relation relation) {
        return !relation.isDeleted() && !relation.isIncomplete() && relation.hasTag("type", "route");
    }

    /** Compares the stops of a variant with those of a route: its platforms or, if it has none, its stop positions. */
    static Similarity compare(List<VariantCalls.Call> calls, Relation route) {
        List<OsmPrimitive> stops = new ArrayList<>();
        List<RelationMember> members = route.getMembers();
        for (int i = 0; i < members.size(); i++) {
            if (GtfsRouteMatcher.isPlatformMember(members, i)) {
                stops.add(members.get(i).getMember());
            }
        }
        if (stops.isEmpty()) {
            members.stream().filter(m -> m.getRole().startsWith("stop")).forEach(m -> stops.add(m.getMember()));
        }
        int shared = GtfsRouteMatcher.orderedOverlap(calls, stops, SelectedRoutes::isAt);
        List<OsmPrimitive> back = new ArrayList<>(stops);
        Collections.reverse(back);
        return new Similarity(shared, GtfsRouteMatcher.orderedOverlap(calls, back, SelectedRoutes::isAt), calls.size(),
            stops.size());
    }

    private static boolean isAt(VariantCalls.Call call, OsmPrimitive stop) {
        if (call.keys().contains(new PlatformKey(stop.getType(), stop.getUniqueId()))) {
            return true;
        }
        LatLon at = GtfsOsmIntegrator.primitiveCenter(stop);
        return at != null && call.stop() != null && call.stop().hasValidCoords()
            && at.greatCircleDistance(new LatLon(call.stop().getLat(), call.stop().getLon())) <= SAME_STOP_METRES;
    }

    /**
     * Proposes a route for each variant, the best fits first. A route that hardly fits is only proposed if there is no
     * choice: one variant and one route.
     *
     * @return for each variant the index of its route, or -1; no route is proposed twice
     */
    static int[] propose(Similarity[][] similarities) {
        int[] out = new int[similarities.length];
        Arrays.fill(out, -1);
        if (similarities.length == 1 && similarities[0].length == 1) {
            out[0] = 0;
            return out;
        }
        List<int[]> pairs = new ArrayList<>();
        for (int i = 0; i < similarities.length; i++) {
            for (int j = 0; j < similarities[i].length; j++) {
                if (similarities[i][j].isLikely()) {
                    pairs.add(new int[] {i, j});
                }
            }
        }
        pairs.sort(Comparator.comparingInt((int[] p) -> -similarities[p[0]][p[1]].percent())
            .thenComparingInt(p -> -similarities[p[0]][p[1]].shared()));
        Set<Integer> used = new LinkedHashSet<>();
        for (int[] p : pairs) {
            if (out[p[0]] < 0 && used.add(p[1])) {
                out[p[0]] = p[1];
            }
        }
        return out;
    }

    /** Tells what does not fit: the direction, the mode, the number of the line, the operator. */
    static List<String> differences(Wanted wanted, Relation route, Similarity similarity, GtfsOperatorProfile profile) {
        List<String> out = new ArrayList<>();
        if (similarity.isOppositeDirection()) {
            out.add(tr("opposite direction"));
        }
        differs(out, tr("mode"), route.get("route"), wanted.route().getOsmRouteType());
        String number = wanted.route().getShortName();
        if (!profile.linePrefixesOf(wanted.route().getAgencyId()).isLine(route.get("ref"), number)) {
            differs(out, tr("number"), route.get("ref"), number);
        }
        String operator = profile.forRoute(wanted.route()).getOperatorTag();
        String ofRoute = route.get("operator");
        if (ofRoute == null || Arrays.stream(ofRoute.split(";")).noneMatch(o -> operator.equalsIgnoreCase(o.trim()))) {
            differs(out, tr("operator"), ofRoute, operator);
        }
        return out;
    }

    private static void differs(List<String> out, String what, String osm, String feed) {
        if (osm != null && !osm.isBlank() && !feed.isEmpty() && !osm.trim().equalsIgnoreCase(feed)) {
            out.add(tr("{0} {1}, in the feed {2}", what, osm, feed));
        }
    }

    /**
     * Asks which of the selected routes to use for which variant.
     *
     * @param parent the window that asks
     * @param wanted the variants without a route
     * @param routes the selected routes
     * @param matchedTo for the routes that already belong to another variant, what to call that variant
     * @param profile the operator profile
     * @return the routes to update instead of making new ones, by variant; null if the mapper cancelled
     */
    static Map<GtfsVariant, Relation> ask(Component parent, List<Wanted> wanted, List<Relation> routes,
        Map<Relation, String> matchedTo, GtfsOperatorProfile profile) {
        ChoiceModel model = new ChoiceModel(wanted, routes, matchedTo, profile);
        JPanel panel = createPanel(model);
        String[] buttons = {tr("Update the chosen routes"), tr("Make new routes for all"), tr("Cancel")};
        int choice = JOptionPane.showOptionDialog(parent, panel, tr("Use the selected routes?"),
            JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, buttons, buttons[2]);
        if (choice != 0) {
            return choice == 1 ? Map.of() : null;
        }
        return model.chosen();
    }

    static JPanel createPanel(ChoiceModel model) {
        JComboBox<String> box = new JComboBox<>();
        box.addItem(ChoiceModel.makeNew());
        model.names.forEach(box::addItem);
        JTable table = new JTable(model);
        table.putClientProperty("terminateEditOnFocusLost", true);
        table.setRowHeight(Math.max(table.getRowHeight(), box.getPreferredSize().height));
        table.getColumnModel().getColumn(1).setCellEditor(new DefaultCellEditor(box));
        int[] widths = {250, 330, 190, 300};
        for (int i = 0; i < widths.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(1070, Math.min(320, 40 + table.getRowHeight() * (model.getRowCount() + 1))));
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.add(new JLabel("<html>" + trn("{0} variant matches no route in OSM and would get a new one.",
            "{0} variants match no route in OSM and would get new ones.", model.getRowCount(), model.getRowCount())
            + " " + trn("You selected {0} route. Is it the same one?",
                "You selected {0} routes. Are they the same ones?", model.routes.size(), model.routes.size())
            + "<br>" + tr("A route that is used gets the tags and stops of the feed and keeps its ways. "
                + "Click on a route to choose another one.") + "</html>"), BorderLayout.NORTH);
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    /** The variants, the route chosen for each, and how well the two fit. */
    static final class ChoiceModel extends AbstractTableModel {
        private static final long serialVersionUID = 1L;

        private final transient List<Wanted> wanted;
        private final transient List<Relation> routes;
        private final transient Map<Relation, String> matchedTo;
        private final transient GtfsOperatorProfile profile;
        private final transient Similarity[][] similarities;
        private final List<String> names;
        private final int[] choices;

        ChoiceModel(List<Wanted> wanted, List<Relation> routes, Map<Relation, String> matchedTo,
            GtfsOperatorProfile profile) {
            this.wanted = wanted;
            this.routes = routes;
            this.matchedTo = matchedTo;
            this.profile = profile;
            this.names = routes.stream().map(OtherOperatorRoutes::describe).toList();
            this.similarities = wanted.stream()
                .map(w -> routes.stream().map(r -> compare(w.calls(), r)).toArray(Similarity[]::new))
                .toArray(Similarity[][]::new);
            this.choices = propose(similarities);
        }

        static String makeNew() {
            return tr("(make a new route)");
        }

        Map<GtfsVariant, Relation> chosen() {
            Map<GtfsVariant, Relation> out = new LinkedHashMap<>();
            for (int i = 0; i < choices.length; i++) {
                if (choices[i] >= 0) {
                    out.put(wanted.get(i).variant(), routes.get(choices[i]));
                }
            }
            return out;
        }

        @Override
        public int getRowCount() {
            return wanted.size();
        }

        @Override
        public int getColumnCount() {
            return 4;
        }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> tr("Variant in the feed");
                case 1 -> tr("Route in OSM");
                case 2 -> tr("Stops in common");
                default -> tr("Differences");
            };
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column == 1;
        }

        @Override
        public Object getValueAt(int row, int column) {
            int choice = choices[row];
            if (column == 0) {
                return wanted.get(row).label();
            }
            if (choice < 0) {
                return column == 1 ? makeNew() : "";
            }
            if (column == 1) {
                return names.get(choice);
            }
            Similarity s = similarities[row][choice];
            if (column == 2) {
                return tr("{0}% – {1} (feed: {2}, OSM: {3})", s.percent(), s.shared(), s.variantStops(), s.routeStops());
            }
            List<String> out = differences(wanted.get(row), routes.get(choice), s, profile);
            if (matchedTo.containsKey(routes.get(choice))) {
                out.add(tr("now the route of variant {0}", matchedTo.get(routes.get(choice))));
            }
            return String.join("; ", out);
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            int choice = names.indexOf(value);
            for (int i = 0; i < choices.length; i++) {
                // a route can only be that of one variant
                if (choice >= 0 && choices[i] == choice) {
                    choices[i] = -1;
                }
            }
            choices[row] = choice;
            fireTableRowsUpdated(0, choices.length - 1);
        }
    }

    /** Returns the ids of the selected objects: they stay valid when data is merged into the layer. */
    static List<PrimitiveId> ids(Collection<? extends IPrimitive> selected) {
        return selected.stream().<PrimitiveId>map(IPrimitive::getPrimitiveId).toList();
    }
}
