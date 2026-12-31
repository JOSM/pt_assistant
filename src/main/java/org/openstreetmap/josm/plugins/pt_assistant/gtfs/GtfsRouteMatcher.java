// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;

import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsLineIdentity.Verdict;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;

/**
 * Matches GTFS route variants to existing OSM {@code type=route} relations.
 *
 * <p>Exact {@code gtfs:shape_id} matches take precedence (using mutual-best scoring).
 * Remaining variants are matched by minimizing stop mismatch relative to the longest
 * common ordered platform subsequence (LCS). Lines share long stretches of stops, so shared stops
 * alone do not make a match: the tags must not name another line.
 */
public final class GtfsRouteMatcher {

    private static final Set<String> PLATFORM_ROLES = Set.of(
        "platform", "platform_entry_only", "platform_exit_only"
    );

    /** The part of the stops of the longer one that a variant and a route share, if no tag tells the route's line. */
    private static final double MIN_SHARED_UNKNOWN_LINE = 0.8;

    private GtfsRouteMatcher() {
    }

    private static String modeOf(GtfsRoute route) {
        return route == null ? "" : route.getOsmRouteType();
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

    /**
     * Returns whether the member is a stop of its route where passengers wait: it has the role platform, or the role
     * stop (as in a version 1 route) on a pole or platform beside the road. Such a pole is only a double of the
     * platform when that comes next in the route.
     *
     * @param members the members of a route
     * @param index which of them to look at
     */
    static boolean isPlatformMember(List<RelationMember> members, int index) {
        RelationMember member = members.get(index);
        String role = member.getRole() == null ? "" : member.getRole();
        if (PLATFORM_ROLES.contains(role)) {
            return true;
        }
        if ((!role.isEmpty() && !role.startsWith("stop")) || !GtfsOsmIntegrator.isOsmPlatform(member.getMember())) {
            return false;
        }
        RelationMember next = index + 1 < members.size() ? members.get(index + 1) : null;
        if (next == null || !PLATFORM_ROLES.contains(next.getRole())) {
            return true;
        }
        String name = member.getMember().get("name");
        String nextName = next.getMember().get("name");
        return name != null && nextName != null && !name.equals(nextName);
    }

    /**
     * Returns the platforms a route calls at.
     *
     * @param relation the OSM route, or null
     * @return its platforms, in the order of the members
     */
    public static List<PlatformKey> platformSequence(Relation relation) {
        List<PlatformKey> result = new ArrayList<>();
        if (relation == null) {
            return result;
        }
        List<RelationMember> members = relation.getMembers();
        for (int i = 0; i < members.size(); i++) {
            if (!isPlatformMember(members, i)) {
                continue;
            }
            RelationMember member = members.get(i);
            long id = member.getUniqueId();
            if (id == 0) {
                continue;
            }
            result.add(new PlatformKey(member.getType(), id));
        }
        return result;
    }

    public static <T> int orderedOverlap(List<T> left, List<T> right) {
        return orderedOverlap(left, right, Objects::equals);
    }

    /** Returns how many calls of a variant a route has too, in that order, each at one of the platforms it can be at. */
    static int sharedCalls(List<Set<PlatformKey>> calls, List<PlatformKey> ofRoute) {
        return orderedOverlap(calls, ofRoute, Set::contains);
    }

    static <L, R> int orderedOverlap(List<L> left, List<R> right, BiPredicate<L, R> same) {
        int[] lengths = new int[right.size() + 1];
        for (L leftItem : left) {
            int diagonal = 0;
            for (int j = 0; j < right.size(); j++) {
                int previous = lengths[j + 1];
                lengths[j + 1] = same.test(leftItem, right.get(j))
                    ? diagonal + 1
                    : Math.max(lengths[j], previous);
                diagonal = previous;
            }
        }
        return lengths[right.size()];
    }

    /**
     * Returns an array of matched OSM {@link Relation} indices (or {@code -1} if unmatched)
     * for each GTFS variant in {@code variants}. A relation of another transport mode or another line
     * ({@link GtfsLineIdentity}) is never matched; one whose tags do not tell its line has to have nearly the same
     * stops.
     *
     * @param variants the GTFS variants
     * @param variantPlatforms the platforms of each variant
     * @param relations the OSM route relations to choose from
     * @param routesById the GTFS routes of the variants, by route_id
     * @param profile the operator profile, or null for the generic one
     * @return the index in {@code relations} for each variant, or -1
     */
    public static int[] matchRoutes(
        List<GtfsVariant> variants,
        List<List<PlatformKey>> variantPlatforms,
        List<Relation> relations,
        Map<String, GtfsRoute> routesById,
        GtfsOperatorProfile profile
    ) {
        return matchCalls(variants, variantPlatforms.stream().map(l -> l.stream().map(Set::of).toList()).toList(),
            relations, routesById, profile);
    }

    /**
     * As {@link #matchRoutes(List, List, List, Map, GtfsOperatorProfile)}, for stops that can be at one of several
     * platforms.
     *
     * @param variantCalls for each variant the platforms each of its stops can be, see {@link VariantCalls}
     */
    static int[] matchCalls(List<GtfsVariant> variants, List<List<Set<PlatformKey>>> variantCalls,
        List<Relation> relations, Map<String, GtfsRoute> routesById, GtfsOperatorProfile profile) {
        return matchRoutes(variants, variantCalls, relations, routesById, profile, false);
    }

    /**
     * As {@link #matchRoutes(List, List, List, Map, GtfsOperatorProfile)}, but only finds the routes that have the
     * number of the line and at least half of the stops, and another operator. Whether such a route is the same line is
     * for the mapper to say.
     */
    static int[] matchRoutesOfOtherOperators(List<GtfsVariant> variants, List<List<Set<PlatformKey>>> variantPlatforms,
        List<Relation> relations, Map<String, GtfsRoute> routesById, GtfsOperatorProfile profile) {
        return matchRoutes(variants, variantPlatforms, relations, routesById, profile, true);
    }

    private static int[] matchRoutes(List<GtfsVariant> variants, List<List<Set<PlatformKey>>> variantPlatforms,
        List<Relation> relations, Map<String, GtfsRoute> routesById, GtfsOperatorProfile profile, boolean otherOperators) {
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
        GtfsOperatorProfile activeProfile = profile != null ? profile : GtfsOperatorProfile.GENERIC;

        List<List<PlatformKey>> osmRefs = new ArrayList<>(m);
        boolean[] uniqueRel = new boolean[m];
        String[] osmRouteIds = new String[m];
        String[] osmShapeIds = new String[m];
        String[] osmModes = new String[m];
        Set<Long> seenIds = new HashSet<>();

        for (int j = 0; j < m; j++) {
            Relation rel = relations.get(j);
            osmRefs.add(platformSequence(rel));
            long id = rel.getUniqueId();
            uniqueRel[j] = id == 0 || seenIds.add(id);
            osmRouteIds[j] = activeProfile.getFeedTags().get(rel, GtfsFeedTags.ROUTE_ID);
            osmShapeIds[j] = activeProfile.getFeedTags().get(rel, GtfsFeedTags.SHAPE_ID);
            osmModes[j] = rel.get("route") == null ? "" : rel.get("route").trim().toLowerCase(java.util.Locale.ROOT);
        }

        Verdict[][] lines = new Verdict[n][m];
        for (int i = 0; i < n; i++) {
            String routeId = variants.get(i).getRouteId();
            GtfsRoute route = routesById.get(routeId);
            for (int j = 0; j < m; j++) {
                String ref = route == null ? null : route.getShortName();
                GtfsOperatorProfile ofLine = route == null ? activeProfile
                    : activeProfile.withLinePrefixes(activeProfile.linePrefixesOf(route.getAgencyId()));
                if (otherOperators) {
                    lines[i][j] = GtfsLineIdentity.differsOnlyInOperator(relations.get(j), routeId, ref, ofLine)
                        ? Verdict.SAME : Verdict.DIFFERENT;
                } else {
                    lines[i][j] = GtfsLineIdentity.compare(relations.get(j), routeId, ref, ofLine);
                }
            }
        }

        // Phase 1: exact gtfs:shape_id mutual-best matches.
        Integer[][] exactScores = new Integer[n][m];
        for (int i = 0; i < n; i++) {
            GtfsVariant v = variants.get(i);
            String expectedMode = modeOf(routesById.get(v.getRouteId()));
            for (int j = 0; j < m; j++) {
                boolean modeCompat = expectedMode.isEmpty() || osmModes[j].isEmpty()
                    || expectedMode.equalsIgnoreCase(osmModes[j]);
                if (uniqueRel[j] && modeCompat && lines[i][j] != Verdict.DIFFERENT && !osmShapeIds[j].isEmpty()
                    && osmShapeIds[j].equals(v.getShapeId())) {
                    exactScores[i][j] = osmRouteIds[j].isEmpty() ? 0 : 1;
                }
            }
        }
        assignMutualMatches(matches, exactScores, n, m);

        // Phase 2: maximum-cardinality minimum-cost bipartite matching over LCS platform-sequence candidates.
        Set<Integer> matchedRelations = new HashSet<>();
        for (int idx : matches) {
            if (idx >= 0) {
                matchedRelations.add(idx);
            }
        }

        List<List<Candidate>> adj = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            adj.add(new ArrayList<>());
        }
        for (int i = 0; i < n; i++) {
            if (matches[i] >= 0) {
                continue;
            }
            List<Set<PlatformKey>> left = variantPlatforms.get(i);
            if (left.isEmpty()) {
                continue;
            }
            String variantRouteId = variants.get(i).getRouteId();
            String expectedMode = modeOf(routesById.get(variantRouteId));
            for (int j = 0; j < m; j++) {
                if (!uniqueRel[j] || matchedRelations.contains(j)) {
                    continue;
                }
                if (!expectedMode.isEmpty() && !osmModes[j].isEmpty() && !expectedMode.equalsIgnoreCase(osmModes[j])) {
                    continue;
                }
                if (lines[i][j] == Verdict.DIFFERENT) {
                    continue;
                }
                List<PlatformKey> right = osmRefs.get(j);
                if (right.isEmpty()) {
                    continue;
                }
                int shared = sharedCalls(left, right);
                if (shared < 2 || 2 * shared < Math.min(left.size(), right.size())) {
                    continue;
                }
                if (lines[i][j] == Verdict.UNKNOWN
                    && shared < MIN_SHARED_UNKNOWN_LINE * Math.max(left.size(), right.size())) {
                    continue;
                }
                int mismatch = left.size() + right.size() - 2 * shared;
                int lineDoubt = lines[i][j] == Verdict.UNKNOWN ? 2 : osmRouteIds[j].isEmpty() ? 1 : 0;
                adj.get(i).add(new Candidate(mismatch, -shared, lineDoubt, j));
            }
            adj.get(i).sort(Comparator
                .comparingInt((Candidate c) -> c.mismatch)
                .thenComparingInt(c -> c.negShared)
                .thenComparingInt(c -> c.lineDoubt)
                .thenComparingInt(c -> c.relationIdx));
        }

        assignMaxCardinalityMinCost(matches, adj, n, m);
        return matches;
    }

    private static void assignMaxCardinalityMinCost(int[] matches, List<List<Candidate>> adj, int n, int m) {
        // Successive shortest augmenting path (Bellman-Ford / SPFA) on the sparse bipartite graph:
        // maximizes number of matched variants first, then minimizes total (mismatch, -shared, lineDoubt).
        int[] matchR = new int[m];
        java.util.Arrays.fill(matchR, -1);
        long[][] edgeCost = new long[n][m];
        boolean[][] hasEdge = new boolean[n][m];
        for (int i = 0; i < n; i++) {
            for (Candidate c : adj.get(i)) {
                long cost = c.mismatch * 1_000_000L + c.negShared * 100L + c.lineDoubt * 10L;
                edgeCost[i][c.relationIdx] = cost;
                hasEdge[i][c.relationIdx] = true;
            }
        }

        while (true) {
            int totalNodes = n + m;
            long[] dist = new long[totalNodes];
            int[] parent = new int[totalNodes];
            boolean[] inQueue = new boolean[totalNodes];
            java.util.Arrays.fill(dist, Long.MAX_VALUE / 4);
            java.util.Arrays.fill(parent, -1);
            java.util.ArrayDeque<Integer> q = new java.util.ArrayDeque<>();

            for (int i = 0; i < n; i++) {
                if (matches[i] < 0 && !adj.get(i).isEmpty()) {
                    dist[i] = 0;
                    q.add(i);
                    inQueue[i] = true;
                }
            }
            if (q.isEmpty()) {
                break;
            }

            while (!q.isEmpty()) {
                int u = q.poll();
                inQueue[u] = false;
                if (u < n) {
                    for (Candidate c : adj.get(u)) {
                        int j = c.relationIdx;
                        if (matches[u] == j) {
                            continue;
                        }
                        int v = n + j;
                        long nd = dist[u] + edgeCost[u][j];
                        if (nd < dist[v]) {
                            dist[v] = nd;
                            parent[v] = u;
                            if (!inQueue[v]) {
                                q.add(v);
                                inQueue[v] = true;
                            }
                        }
                    }
                } else {
                    int j = u - n;
                    int matchedLeft = matchR[j];
                    if (matchedLeft >= 0 && hasEdge[matchedLeft][j]) {
                        long nd = dist[u] - edgeCost[matchedLeft][j];
                        if (nd < dist[matchedLeft]) {
                            dist[matchedLeft] = nd;
                            parent[matchedLeft] = u;
                            if (!inQueue[matchedLeft]) {
                                q.add(matchedLeft);
                                inQueue[matchedLeft] = true;
                            }
                        }
                    }
                }
            }

            int bestFreeRight = -1;
            long bestDist = Long.MAX_VALUE / 4;
            for (int j = 0; j < m; j++) {
                if (matchR[j] < 0 && dist[n + j] < bestDist) {
                    bestDist = dist[n + j];
                    bestFreeRight = j;
                }
            }
            if (bestFreeRight < 0) {
                break;
            }

            // Augment along the shortest path to bestFreeRight.
            int curRight = bestFreeRight;
            while (curRight >= 0) {
                int left = parent[n + curRight];
                int prevRightNode = parent[left];
                matches[left] = curRight;
                matchR[curRight] = left;
                curRight = prevRightNode >= n ? (prevRightNode - n) : -1;
            }
        }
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
        /** 0 if gtfs:route_id tells that the line is the same, 1 if other tags do, 2 if none does. */
        final int lineDoubt;
        final int relationIdx;

        Candidate(int mismatch, int negShared, int lineDoubt, int relationIdx) {
            this.mismatch = mismatch;
            this.negShared = negShared;
            this.lineDoubt = lineDoubt;
            this.relationIdx = relationIdx;
        }
    }
}
