// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;

/**
 * Matches GTFS route variants to existing OSM {@code type=route} relations.
 *
 * <p>Exact {@code gtfs:shape_id} matches take precedence (using mutual-best scoring).
 * Remaining variants are matched by minimizing stop mismatch relative to the longest
 * common ordered platform subsequence (LCS).
 */
public final class GtfsRouteMatcher {

    private static final Set<String> PLATFORM_ROLES = Set.of(
        "platform", "platform_entry_only", "platform_exit_only"
    );

    private GtfsRouteMatcher() {
    }

    public static final class PlatformKey {
        private final OsmPrimitiveType type;
        private final long id;

        public PlatformKey(OsmPrimitiveType type, long id) {
            this.type = Objects.requireNonNull(type, "type");
            this.id = id;
        }

        public OsmPrimitiveType getType() {
            return type;
        }

        public long getId() {
            return id;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof PlatformKey other)) {
                return false;
            }
            return id == other.id && type == other.type;
        }

        @Override
        public int hashCode() {
            return Objects.hash(type, id);
        }
    }

    public static List<PlatformKey> platformSequence(Relation relation) {
        List<PlatformKey> result = new ArrayList<>();
        if (relation == null) {
            return result;
        }
        for (RelationMember member : relation.getMembers()) {
            String role = member.getRole();
            if (role == null || !PLATFORM_ROLES.contains(role)) {
                continue;
            }
            long id = member.getUniqueId();
            if (id == 0) {
                continue;
            }
            result.add(new PlatformKey(member.getType(), id));
        }
        return result;
    }

    public static <T> int orderedOverlap(List<T> left, List<T> right) {
        int[] lengths = new int[right.size() + 1];
        for (T leftItem : left) {
            int diagonal = 0;
            for (int j = 0; j < right.size(); j++) {
                int previous = lengths[j + 1];
                lengths[j + 1] = Objects.equals(leftItem, right.get(j))
                    ? diagonal + 1
                    : Math.max(lengths[j], previous);
                diagonal = previous;
            }
        }
        return lengths[right.size()];
    }

    /**
     * Returns an array of matched OSM {@link Relation} indices (or {@code -1} if unmatched)
     * for each GTFS variant in {@code variants}.
     */
    public static int[] matchRoutes(
        List<GtfsVariant> variants,
        List<List<PlatformKey>> variantPlatforms,
        List<Relation> relations
    ) {
        if (variants.size() != variantPlatforms.size()) {
            throw new IllegalArgumentException("Expected a platform list for each GTFS variant");
        }
        int n = variants.size();
        int m = relations.size();
        int[] matches = new int[n];
        for (int i = 0; i < n; i++) {
            matches[i] = -1;
        }
        if (n == 0 || m == 0) {
            return matches;
        }

        List<List<PlatformKey>> osmRefs = new ArrayList<>(m);
        boolean[] uniqueRel = new boolean[m];
        String[] osmRouteIds = new String[m];
        String[] osmShapeIds = new String[m];
        Set<Long> seenIds = new HashSet<>();

        for (int j = 0; j < m; j++) {
            Relation rel = relations.get(j);
            osmRefs.add(platformSequence(rel));
            long id = rel.getUniqueId();
            uniqueRel[j] = id == 0 || seenIds.add(id);
            osmRouteIds[j] = rel.get("gtfs:route_id") == null ? "" : rel.get("gtfs:route_id").trim();
            osmShapeIds[j] = rel.get("gtfs:shape_id") == null ? "" : rel.get("gtfs:shape_id").trim();
        }

        // Phase 1: exact gtfs:shape_id mutual-best matches.
        Integer[][] exactScores = new Integer[n][m];
        for (int i = 0; i < n; i++) {
            GtfsVariant v = variants.get(i);
            for (int j = 0; j < m; j++) {
                boolean routeCompat = osmRouteIds[j].isEmpty() || osmRouteIds[j].equals(v.getRouteId());
                if (uniqueRel[j] && routeCompat && !osmShapeIds[j].isEmpty()
                    && osmShapeIds[j].equals(v.getShapeId())) {
                    exactScores[i][j] = osmRouteIds[j].isEmpty() ? 0 : 1;
                }
            }
        }
        assignMutualMatches(matches, exactScores, n, m);

        // Phase 2: greedy LCS platform-sequence matching for remaining variants.
        Set<Integer> matchedRelations = new HashSet<>();
        for (int idx : matches) {
            if (idx >= 0) {
                matchedRelations.add(idx);
            }
        }

        List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (matches[i] >= 0) {
                continue;
            }
            List<PlatformKey> left = variantPlatforms.get(i);
            if (left.isEmpty()) {
                continue;
            }
            String variantRouteId = variants.get(i).getRouteId();
            for (int j = 0; j < m; j++) {
                if (!uniqueRel[j] || matchedRelations.contains(j)) {
                    continue;
                }
                if (!osmRouteIds[j].isEmpty() && !osmRouteIds[j].equals(variantRouteId)) {
                    continue;
                }
                List<PlatformKey> right = osmRefs.get(j);
                if (right.isEmpty()) {
                    continue;
                }
                int shared = orderedOverlap(left, right);
                if (shared < 2 || 2 * shared < Math.min(left.size(), right.size())) {
                    continue;
                }
                int mismatch = left.size() + right.size() - 2 * shared;
                boolean routeIdMatch = !osmRouteIds[j].isEmpty() && osmRouteIds[j].equals(variantRouteId);
                candidates.add(new Candidate(mismatch, -shared, !routeIdMatch, i, j));
            }
        }

        candidates.sort(Comparator
            .comparingInt((Candidate c) -> c.mismatch)
            .thenComparingInt(c -> c.negShared)
            .thenComparing(c -> c.routeMismatch)
            .thenComparingInt(c -> c.variantIdx)
            .thenComparingInt(c -> c.relationIdx));

        for (Candidate c : candidates) {
            if (matches[c.variantIdx] >= 0 || matchedRelations.contains(c.relationIdx)) {
                continue;
            }
            matches[c.variantIdx] = c.relationIdx;
            matchedRelations.add(c.relationIdx);
        }
        return matches;
    }

    private static void assignMutualMatches(int[] matches, Integer[][] scores, int n, int m) {
        int[] bestForCol = new int[m];
        for (int j = 0; j < m; j++) {
            Integer best = null;
            int winner = -1;
            for (int i = 0; i < n; i++) {
                Integer s = scores[i][j];
                if (s == null) {
                    continue;
                }
                if (best == null || s > best) {
                    best = s;
                    winner = i;
                } else if (s.equals(best)) {
                    winner = -1;
                }
            }
            bestForCol[j] = winner;
        }
        for (int i = 0; i < n; i++) {
            Integer best = null;
            int winner = -1;
            for (int j = 0; j < m; j++) {
                Integer s = scores[i][j];
                if (s == null) {
                    continue;
                }
                if (best == null || s > best) {
                    best = s;
                    winner = j;
                } else if (s.equals(best)) {
                    winner = -1;
                }
            }
            if (winner >= 0 && bestForCol[winner] == i) {
                matches[i] = winner;
            }
        }
    }

    private static final class Candidate {
        final int mismatch;
        final int negShared;
        final boolean routeMismatch;
        final int variantIdx;
        final int relationIdx;

        Candidate(int mismatch, int negShared, boolean routeMismatch, int variantIdx, int relationIdx) {
            this.mismatch = mismatch;
            this.negShared = negShared;
            this.routeMismatch = routeMismatch;
            this.variantIdx = variantIdx;
            this.relationIdx = relationIdx;
        }
    }
}
