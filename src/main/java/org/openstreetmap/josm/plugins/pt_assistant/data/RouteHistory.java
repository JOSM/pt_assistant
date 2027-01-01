// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongFunction;
import java.util.stream.IntStream;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.RelationMemberData;
import org.openstreetmap.josm.data.osm.history.History;
import org.openstreetmap.josm.data.osm.history.HistoryOsmPrimitive;
import org.openstreetmap.josm.data.osm.history.HistoryRelation;
import org.openstreetmap.josm.data.osm.history.HistoryWay;
import org.openstreetmap.josm.io.OsmTransferException;

/**
 * Finds out how a route was before, in a place where ways are missing now. The ways can have been split, drawn again or deleted
 * since, so what counts is the line that they had when that version of the route was saved.
 */
public final class RouteHistory {
    /** How many versions of the route are looked at: those with other ways than the version after them. */
    private static final int MOST_VERSIONS = 8;
    /** How many ways are asked for. */
    private static final int MOST_WAYS = 30;
    /** How many members on each side of the gap tell whether the route is still the same there. */
    private static final int NEIGHBOURS = 10;

    /** Where the old versions come from. */
    public interface Source {
        /** Returns all versions of a route or a way; null if there are none. */
        History history(OsmPrimitiveType type, long id) throws OsmTransferException;

        /** Returns where nodes are, or where they were before they were deleted; those that are not known are left out. */
        Map<Long, LatLon> nodes(Collection<Long> ids) throws OsmTransferException;
    }

    /**
     * How the route was during some time, as far as that differs from how it is now.
     *
     * @param version the version of the relation
     * @param until when it was changed; null if that did not happen: then it is how the server has it
     * @param lines the lines of the ways that are not in the route any more, and of those next to the gap that were changed
     * @param isMoved whether most of the route around the gap is different now: it may have been moved on purpose
     */
    public record Shape(long version, Instant until, List<List<LatLon>> lines, boolean isMoved) {
    }

    /** A version of the route with the ways of which the line is needed. */
    private record Version(HistoryRelation relation, Instant until, Set<Long> ways, boolean isMoved) {
    }

    private final Source source;
    private final Map<Long, History> ways = new HashMap<>();
    private final Map<Long, LatLon> places = new HashMap<>();
    private History route;

    /** Uses this source; what it gives is kept. */
    public RouteHistory(Source source) {
        this.source = source;
    }

    /**
     * Returns how the route was before, the newest version first. This waits for the server.
     *
     * @param relation the id of the route
     * @param now the ids of its ways as they are now, in order
     * @param before the index of the last one before the gap
     * @param after the index of the first one after it
     * @param nodesNow the nodes that the two ways next to the gap have now, by the id of the way
     * @param known gives the place of a node that is in the data; null if it is not
     * @return the shapes
     * @throws OsmTransferException if the server does not answer
     */
    public synchronized List<Shape> shapes(long relation, List<Long> now, int before, int after, Map<Long, List<Long>> nodesNow,
            LongFunction<LatLon> known) throws OsmTransferException {
        if (route == null) {
            route = source.history(OsmPrimitiveType.RELATION, relation);
        }
        if (route == null) {
            return List.of();
        }
        List<Version> versions = versions(now, before, after);
        Map<Version, List<HistoryWay>> then = new LinkedHashMap<>();
        for (Version version : versions) {
            List<HistoryWay> old = new ArrayList<>();
            for (long id : version.ways()) {
                if (!ways.containsKey(id)) {
                    ways.put(id, source.history(OsmPrimitiveType.WAY, id));
                }
                if (at(ways.get(id), version.relation().getInstant()) instanceof HistoryWay way
                        && !way.getNodes().equals(nodesNow.get(id))) {
                    old.add(way);
                }
            }
            then.put(version, old);
        }
        findPlaces(then.values().stream().flatMap(List::stream).flatMap(w -> w.getNodes().stream()).toList(), known);
        List<Shape> shapes = new ArrayList<>();
        then.forEach((version, old) -> {
            List<List<LatLon>> lines = old.stream().map(w -> w.getNodes().stream().map(places::get).filter(Objects::nonNull).toList())
                .filter(line -> line.size() > 1).toList();
            if (!lines.isEmpty() && shapes.stream().noneMatch(s -> s.lines().equals(lines))) {
                shapes.add(new Shape(version.relation().getVersion(), version.until(), lines, version.isMoved()));
            }
        });
        return shapes;
    }

    private void findPlaces(Collection<Long> nodes, LongFunction<LatLon> known) throws OsmTransferException {
        Set<Long> unknown = new LinkedHashSet<>();
        for (long id : nodes) {
            LatLon place = known.apply(id);
            if (place != null) {
                places.put(id, place);
            } else if (!places.containsKey(id)) {
                unknown.add(id);
            }
        }
        if (!unknown.isEmpty()) {
            places.putAll(source.nodes(unknown));
        }
    }

    /** Returns the versions of the route that have other ways than it has now. */
    private List<Version> versions(List<Long> now, int before, int after) {
        List<HistoryOsmPrimitive> all = new ArrayList<>();
        for (int i = 0; i < route.getNumVersions(); i++) {
            all.add(route.get(i));
        }
        all.sort(Collections.reverseOrder());
        List<Version> versions = new ArrayList<>();
        Set<Long> asked = new HashSet<>();
        Instant until = null;
        for (HistoryOsmPrimitive version : all) {
            if (version instanceof HistoryRelation relation && version.isVisible() && versions.size() < MOST_VERSIONS) {
                List<Long> then = relation.getMembers().stream().filter(RelationMemberData::isWay)
                    .map(RelationMemberData::getMemberId).toList();
                Set<Long> wanted = missing(then, now, before, after);
                // these can have been longer
                List.of(before, after).stream().map(now::get).filter(then::contains).forEach(wanted::add);
                Set<Long> more = new HashSet<>(asked);
                more.addAll(wanted);
                if (!wanted.isEmpty() && more.size() <= MOST_WAYS) {
                    asked = more;
                    versions.add(new Version(relation, until, wanted, isMoved(then, now, before, after)));
                }
            }
            until = version.getInstant();
        }
        return versions;
    }

    /** Returns the ways that the route does not have any more: all of them, or only those around the gap if there are many. */
    private static Set<Long> missing(List<Long> then, List<Long> now, int before, int after) {
        Set<Long> missing = new LinkedHashSet<>(then);
        now.forEach(missing::remove);
        if (missing.size() > MOST_WAYS / 2) {
            int from = IntStream.iterate(before, i -> i >= 0, i -> i - 1).map(i -> then.indexOf(now.get(i)))
                .filter(i -> i >= 0).findFirst().orElse(0);
            int to = IntStream.range(after, now.size()).map(i -> then.indexOf(now.get(i)))
                .filter(i -> i >= 0).findFirst().orElse(then.size() - 1);
            missing.retainAll(then.subList(Math.min(from, to), Math.max(from, to) + 1));
        }
        return missing;
    }

    private static boolean isMoved(List<Long> then, List<Long> now, int before, int after) {
        List<Long> around = new ArrayList<>(now.subList(Math.max(0, before + 1 - NEIGHBOURS), before + 1));
        around.addAll(now.subList(after, Math.min(now.size(), after + NEIGHBOURS)));
        return around.stream().filter(then::contains).count() * 2 < around.size();
    }

    /** Returns the version that there was at that time; null if there was none. {@link History#getByDate} gives the next one. */
    private static HistoryOsmPrimitive at(History history, Instant time) {
        HistoryOsmPrimitive found = null;
        for (int i = 0; history != null && i < history.getNumVersions(); i++) {
            HistoryOsmPrimitive version = history.get(i);
            if (!version.getInstant().isAfter(time) && (found == null || version.getVersion() > found.getVersion())) {
                found = version;
            }
        }
        return found != null && found.isVisible() ? found : null;
    }
}
