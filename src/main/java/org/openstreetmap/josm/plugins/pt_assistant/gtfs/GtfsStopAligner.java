// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;

/**
 * Aligns multiple GTFS route variants and OSM route relations side-by-side by stop sequence
 * using iterative pairwise Longest Common Subsequence (LCS) alignment, grouped by direction.
 */
public final class GtfsStopAligner {

    private static final Set<String> PLATFORM_ROLES = Set.of(
        "platform", "platform_entry_only", "platform_exit_only"
    );

    private GtfsStopAligner() {
    }

    public enum ColumnKind {
        GTFS,
        OSM
    }

    public static final class StopCell {
        private final String key;
        private final String name;
        private final String ref;
        private final OsmPrimitive osmPrimitive;
        private final boolean newStop;

        public StopCell(String key, String name, String ref, OsmPrimitive osmPrimitive, boolean newStop) {
            this.key = key;
            this.name = name == null ? "" : name;
            this.ref = ref == null ? "" : ref;
            this.osmPrimitive = osmPrimitive;
            this.newStop = newStop;
        }

        public String getKey() {
            return key;
        }

        public String getName() {
            return name;
        }

        public String getRef() {
            return ref;
        }

        public OsmPrimitive getOsmPrimitive() {
            return osmPrimitive;
        }

        public boolean isNewStop() {
            return newStop;
        }
    }

    public static final class StopColumn {
        private final ColumnKind kind;
        private final String title;
        private final String subtitle;
        private final String meta;
        private final Relation osmRelation;
        private final List<StopCell> stops;
        private final Set<String> pairKeys;

        public StopColumn(
            ColumnKind kind,
            String title,
            String subtitle,
            String meta,
            Relation osmRelation,
            List<StopCell> stops,
            Set<String> pairKeys
        ) {
            this.kind = kind;
            this.title = title;
            this.subtitle = subtitle;
            this.meta = meta;
            this.osmRelation = osmRelation;
            this.stops = Collections.unmodifiableList(stops);
            this.pairKeys = pairKeys == null ? null : Collections.unmodifiableSet(pairKeys);
        }

        public ColumnKind getKind() {
            return kind;
        }

        public String getTitle() {
            return title;
        }

        public String getSubtitle() {
            return subtitle;
        }

        public String getMeta() {
            return meta;
        }

        public Relation getOsmRelation() {
            return osmRelation;
        }

        public List<StopCell> getStops() {
            return stops;
        }

        public Set<String> getPairKeys() {
            return pairKeys;
        }

        public StopColumn withPairKeys(Set<String> keys) {
            return new StopColumn(kind, title, subtitle, meta, osmRelation, stops, keys);
        }
    }

    public static final class AlignedGroup {
        private final String directionLabel;
        private final List<StopColumn> columns;
        private final List<String> rowKeys;
        private final StopCell[][] grid;

        public AlignedGroup(String directionLabel, List<StopColumn> columns, List<String> rowKeys, StopCell[][] grid) {
            this.directionLabel = directionLabel;
            this.columns = Collections.unmodifiableList(columns);
            this.rowKeys = Collections.unmodifiableList(rowKeys);
            this.grid = grid;
        }

        public String getDirectionLabel() {
            return directionLabel;
        }

        public List<StopColumn> getColumns() {
            return columns;
        }

        public List<String> getRowKeys() {
            return rowKeys;
        }

        public StopCell[][] getGrid() {
            return grid;
        }
    }

    /**
     * Aligns {@code columns} onto a common row grid by iteratively merging each column into
     * the consensus key sequence via LCS dynamic programming (starting from the longest column).
     */
    public static AlignedGroup alignColumns(String directionLabel, List<StopColumn> columns) {
        if (columns == null || columns.isEmpty()) {
            return new AlignedGroup(directionLabel, List.of(), List.of(), new StopCell[0][0]);
        }

        List<Integer> order = new ArrayList<>(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            order.add(i);
        }
        order.sort(Comparator.comparingInt((Integer i) -> columns.get(i).getStops().size()).reversed());

        int firstIdx = order.get(0);
        List<String> rowKeys = new ArrayList<>();
        List<StopCell> firstCol = new ArrayList<>();
        for (StopCell cell : columns.get(firstIdx).getStops()) {
            rowKeys.add(cell.getKey());
            firstCol.add(cell);
        }
        Map<Integer, List<StopCell>> aligned = new HashMap<>();
        aligned.put(firstIdx, firstCol);

        for (int oi = 1; oi < order.size(); oi++) {
            int colIdx = order.get(oi);
            List<StopCell> seq = columns.get(colIdx).getStops();
            int n = rowKeys.size();
            int m = seq.size();
            int[][] dp = new int[n + 1][m + 1];
            for (int i = 0; i < n; i++) {
                String rk = rowKeys.get(i);
                for (int j = 0; j < m; j++) {
                    dp[i + 1][j + 1] = rk.equals(seq.get(j).getKey())
                        ? dp[i][j] + 1
                        : Math.max(dp[i][j + 1], dp[i + 1][j]);
                }
            }

            List<String> newKeys = new ArrayList<>();
            List<Integer> existingIndices = new ArrayList<>(aligned.keySet());
            Map<Integer, List<StopCell>> newExisting = new HashMap<>();
            for (int k : existingIndices) {
                newExisting.put(k, new ArrayList<>());
            }
            List<StopCell> newCol = new ArrayList<>();

            int i = n;
            int j = m;
            while (i > 0 || j > 0) {
                if (i > 0 && j > 0 && rowKeys.get(i - 1).equals(seq.get(j - 1).getKey())) {
                    newKeys.add(rowKeys.get(i - 1));
                    for (int k : existingIndices) {
                        newExisting.get(k).add(aligned.get(k).get(i - 1));
                    }
                    newCol.add(seq.get(j - 1));
                    i--;
                    j--;
                } else if (j > 0 && (i == 0 || dp[i][j - 1] >= dp[i - 1][j])) {
                    newKeys.add(seq.get(j - 1).getKey());
                    for (int k : existingIndices) {
                        newExisting.get(k).add(null);
                    }
                    newCol.add(seq.get(j - 1));
                    j--;
                } else {
                    newKeys.add(rowKeys.get(i - 1));
                    for (int k : existingIndices) {
                        newExisting.get(k).add(aligned.get(k).get(i - 1));
                    }
                    newCol.add(null);
                    i--;
                }
            }

            Collections.reverse(newKeys);
            for (int k : existingIndices) {
                Collections.reverse(newExisting.get(k));
            }
            Collections.reverse(newCol);

            rowKeys = newKeys;
            aligned = newExisting;
            aligned.put(colIdx, newCol);
        }

        int nrows = rowKeys.size();
        int ncols = columns.size();
        StopCell[][] grid = new StopCell[nrows][ncols];
        for (int c = 0; c < ncols; c++) {
            List<StopCell> colVec = aligned.get(c);
            for (int r = 0; r < nrows; r++) {
                grid[r][c] = colVec.get(r);
            }
        }
        return new AlignedGroup(directionLabel, columns, rowKeys, grid);
    }

    /**
     * Builds direction-grouped, side-by-side aligned stop columns comparing GTFS variants
     * against their matched OSM route relations (plus any unmatched OSM relations of the same line).
     */
    public static List<AlignedGroup> buildDirectionGroups(
        List<GtfsVariant> variants,
        Map<String, GtfsRoute> routeById,
        Map<String, GtfsStop> stops,
        List<Relation> matchedRelations,
        Map<String, List<OsmPrimitive>> platformsByRef,
        org.openstreetmap.josm.data.osm.DataSet dataSet,
        GtfsOperatorProfile profile
    ) {
        GtfsOperatorProfile activeProfile = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        boolean hasOsm = dataSet != null;

        List<StopColumn> gtfsCols = new ArrayList<>();
        Map<Relation, Integer> matchedByOsm = new LinkedHashMap<>();

        for (int i = 0; i < variants.size(); i++) {
            GtfsVariant v = variants.get(i);
            GtfsRoute route = routeById.get(v.getRouteId());
            Relation matchedRel = i < matchedRelations.size() ? matchedRelations.get(i) : null;
            if (matchedRel != null) {
                matchedByOsm.put(matchedRel, i);
            }

            String mode = route != null ? GtfsModels.capitalize(route.getOsmRouteType()) : "Route";
            String ref = route != null && !route.getShortName().isEmpty() ? route.getShortName() : v.getRouteId();
            String fromName = !v.getStopIds().isEmpty() && stops.containsKey(v.getStopIds().get(0))
                ? activeProfile.normalizeStopName(stops.get(v.getStopIds().get(0))) : "";
            String toName = !v.getStopIds().isEmpty() && stops.containsKey(v.getStopIds().get(v.getStopIds().size() - 1))
                ? activeProfile.normalizeStopName(stops.get(v.getStopIds().get(v.getStopIds().size() - 1))) : "";

            List<StopCell> seq = new ArrayList<>();
            String prevId = null;
            for (String stopId : v.getStopIds()) {
                if (stopId.equals(prevId)) {
                    continue;
                }
                prevId = stopId;
                GtfsStop stop = stops.get(stopId);
                if (stop == null) {
                    continue;
                }
                String sref = activeProfile.stopRef(stop);
                String displayName = activeProfile.normalizeStopName(stop);
                OsmPrimitive platform = hasOsm ? GtfsOsmIntegrator.findMatchingPlatform(stop, platformsByRef, dataSet, activeProfile) : null;
                if (platform != null) {
                    String key = platform.getType().getAPIName() + "/" + platform.getUniqueId();
                    seq.add(new StopCell(key, displayName, sref, platform, false));
                } else {
                    String fallbackKey = sref.isEmpty() ? "gtfs:" + stop.getStopId() : "ref:" + sref;
                    seq.add(new StopCell(fallbackKey, displayName, sref, null, hasOsm));
                }
            }

            String title = String.format("GTFS #%02d", i + 1);
            String subtitle = mode + " " + ref + " · " + fromName + " -> " + toName;
            String meta = v.getTripCount() + " trips"
                + (matchedRel == null ? (hasOsm ? " · new" : "") : " · <-> OSM " + matchedRel.getUniqueId());
            gtfsCols.add(new StopColumn(ColumnKind.GTFS, title, subtitle, meta, null, seq, null));
        }

        // Build OSM columns for all matched relations (preserving pairing with GTFS columns).
        Map<Relation, StopColumn> osmColByRel = new LinkedHashMap<>();
        for (Map.Entry<Relation, Integer> entry : matchedByOsm.entrySet()) {
            Relation rel = entry.getKey();
            int gIdx = entry.getValue();
            osmColByRel.put(rel, buildOsmColumn(rel, gIdx, activeProfile));
        }

        // Pair matched GTFS and OSM columns as units.
        List<List<StopColumn>> units = new ArrayList<>();
        for (int i = 0; i < gtfsCols.size(); i++) {
            StopColumn gcol = gtfsCols.get(i);
            Relation matchedRel = i < matchedRelations.size() ? matchedRelations.get(i) : null;
            if (matchedRel != null && osmColByRel.containsKey(matchedRel)) {
                StopColumn ocol = osmColByRel.get(matchedRel);
                Set<String> gKeys = new HashSet<>();
                for (StopCell c : gcol.getStops()) {
                    gKeys.add(c.getKey());
                }
                Set<String> oKeys = new HashSet<>();
                for (StopCell c : ocol.getStops()) {
                    oKeys.add(c.getKey());
                }
                units.add(List.of(gcol.withPairKeys(oKeys), ocol.withPairKeys(gKeys)));
            } else {
                units.add(List.of(gcol));
            }
        }

        // Also include any unmatched OSM route relations belonging to the same line.
        if (hasOsm && !routeById.isEmpty()) {
            Set<String> lineIds = new HashSet<>();
            Set<String> refs = new HashSet<>();
            Set<String> modes = new HashSet<>();
            for (GtfsRoute r : routeById.values()) {
                String lid = activeProfile.resolveLineId(r.getRouteId());
                if (!lid.isEmpty()) {
                    lineIds.add(lid);
                }
                if (!r.getShortName().isEmpty()) {
                    refs.add(r.getShortName());
                }
                if (!r.getOsmRouteType().isEmpty()) {
                    modes.add(r.getOsmRouteType());
                }
            }
            String opRefKey = activeProfile.getOperatorRefKey();
            String opTag = activeProfile.getOperatorTag();
            for (Relation rel : GtfsOsmIntegrator.findCandidateRouteRelations(dataSet)) {
                if (matchedByOsm.containsKey(rel)) {
                    continue;
                }
                String relGtfsRouteId = rel.get("gtfs:route_id");
                String relOpRef = opRefKey.isEmpty() ? null : rel.get(opRefKey);
                String relRef = rel.get("ref");
                String relMode = rel.get("route");
                String relOp = rel.get("operator");
                boolean sameLine = (relGtfsRouteId != null && routeById.containsKey(relGtfsRouteId))
                    || (relOpRef != null && lineIds.contains(relOpRef.trim()))
                    || (relRef != null && refs.contains(relRef.trim())
                        && (modes.isEmpty() || (relMode != null && modes.contains(relMode)))
                        && (opTag.isEmpty() || relOp == null || relOp.isBlank() || opTag.equalsIgnoreCase(relOp.trim())));
                if (sameLine) {
                    units.add(List.of(buildOsmColumn(rel, -1, activeProfile)));
                }
            }
        }

        // Group units by direction using ordered overlap of stop keys.
        List<List<StopColumn>> groups = new ArrayList<>();
        List<List<String>> groupReps = new ArrayList<>();
        for (List<StopColumn> unit : units) {
            List<String> unitKeys = unit.get(0).getStops().stream().map(StopCell::getKey).toList();
            int bestG = -1;
            int bestOverlap = 1;
            for (int g = 0; g < groupReps.size(); g++) {
                int ov = GtfsRouteMatcher.orderedOverlap(unitKeys, groupReps.get(g));
                if (ov > bestOverlap) {
                    bestOverlap = ov;
                    bestG = g;
                }
            }
            if (bestG >= 0) {
                groups.get(bestG).addAll(unit);
                if (unitKeys.size() > groupReps.get(bestG).size()) {
                    groupReps.set(bestG, unitKeys);
                }
            } else {
                groups.add(new ArrayList<>(unit));
                groupReps.add(unitKeys);
            }
        }

        List<AlignedGroup> result = new ArrayList<>(groups.size());
        for (int g = 0; g < groups.size(); g++) {
            List<StopColumn> cols = groups.get(g);
            String label = groups.size() == 1
                ? "Stop sequences"
                : "Direction " + (g + 1) + " (" + cols.get(0).getSubtitle() + ")";
            result.add(alignColumns(label, cols));
        }
        return result;
    }

    private static StopColumn buildOsmColumn(Relation rel, int matchedGtfsIdx, GtfsOperatorProfile profile) {
        String relName = rel.get("name");
        String relFrom = rel.get("from");
        String relTo = rel.get("to");
        String subtitle = relName != null && !relName.isBlank() ? relName
            : ((relFrom != null || relTo != null)
                ? GtfsModels.safe(relFrom) + " -> " + GtfsModels.safe(relTo)
                : "relation/" + rel.getUniqueId());

        List<StopCell> seq = new ArrayList<>();
        for (RelationMember m : rel.getMembers()) {
            String role = m.getRole();
            if (role == null || !PLATFORM_ROLES.contains(role)) {
                continue;
            }
            OsmPrimitive p = m.getMember();
            String key = m.getType().getAPIName() + "/" + m.getUniqueId();
            String name = p != null && p.get("name") != null && !p.get("name").isBlank()
                ? p.get("name") : key;
            String ref = "";
            if (p != null) {
                for (String rk : profile.getStopRefKeys()) {
                    String val = p.get(rk);
                    if (val != null && !val.isBlank()) {
                        ref = val;
                        break;
                    }
                }
            }
            seq.add(new StopCell(key, name, ref, p, false));
        }

        String title = "OSM " + rel.getUniqueId();
        String meta = matchedGtfsIdx < 0 ? "unmatched" : String.format("<-> GTFS #%02d", matchedGtfsIdx + 1);
        return new StopColumn(ColumnKind.OSM, title, subtitle, meta, rel, seq, null);
    }
}
