// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.awt.Color;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.openstreetmap.josm.data.coor.LatLon;

/**
 * Lays out the variants of a line as a schematic diagram. Stops of all variants and both directions are merged into
 * places (same stop, same stop_area, or same name within {@link #SAME_NAME_METRES}), the places are put in one order
 * along the line, and each variant becomes a path through them. Coordinates are abstract: x counts places along the
 * line, y counts tracks; {@link Result#portrait()} swaps them.
 */
public final class LineDiagramLayout {

    /** Stops with the same name this close together are one place. */
    public static final double SAME_NAME_METRES = 150;

    /** How the variants are drawn. */
    public enum Style {
        /** One schematic line: both directions folded together, branches off the main line. */
        FOLDED,
        /** One diagram per direction, aligned on the shared places. */
        PER_DIRECTION,
        /** One row per variant, shared places in the same column. */
        PER_VARIANT
    }

    /** Where a variant comes from. */
    public enum Kind {
        /** A route relation in OSM. */
        ROUTE,
        /** A GTFS variant that runs along part of a route relation but has none of its own. */
        GTFS_PART,
        /** A GTFS variant that no route relation covers. */
        GTFS_UNMAPPED
    }

    /**
     * A stop of a variant.
     *
     * @param name the stop's name as shown in the diagram
     * @param at where the stop lies, or null if not known
     * @param identity what makes stops the same (e.g. the PtStop); never null
     * @param area the stop_area, or null
     */
    public record DiagramStop(String name, LatLon at, Object identity, Object area) {
    }

    /**
     * One variant to draw.
     *
     * @param label the text shown for the variant
     * @param kind where the variant comes from
     * @param colour the colour its path is drawn in
     * @param stops the variant's stops, in its own order
     * @param source what the variant was made from (a route's trip or a GTFS variant), for the caller to act on
     */
    public record Variant(String label, Kind kind, Color colour, List<DiagramStop> stops, Object source) {
    }

    /**
     * Stops merged into one place of the diagram.
     *
     * @param id the number of the place, unique within the diagram
     * @param name the name shown for the place, never null
     */
    public record Place(int id, String name) {
    }

    /**
     * A place drawn at a position.
     *
     * @param place the place
     * @param x the place's x coordinate, in abstract units
     * @param y the place's y coordinate, in abstract units
     * @param forward whether a variant in the main direction serves it (in the drawn group)
     * @param backward whether a variant in the opposite direction serves it
     */
    public record PlacePos(Place place, double x, double y, boolean forward, boolean backward) {
    }

    /**
     * A variant's path through the diagram, in the variant's own order of stops.
     *
     * @param variant the variant
     * @param reversed whether the variant runs against the diagram's main direction
     * @param points the positions of the variant's stops, in the variant's own order
     */
    public record VariantPath(Variant variant, boolean reversed, List<PlacePos> points) {
    }

    /**
     * The diagram.
     *
     * @param style how the variants are drawn
     * @param portrait whether the line runs down the diagram instead of across it
     * @param places the places at their positions
     * @param paths each variant's path through the places
     * @param width the extent of the diagram along x, in abstract units
     * @param height the extent of the diagram along y, in abstract units
     */
    public record Result(Style style, boolean portrait, List<PlacePos> places, List<VariantPath> paths,
            double width, double height) {
    }

    private LineDiagramLayout() {
    }

    // ------------------------------------------------------------------ places

    private static String normalize(String name) {
        if (name == null) {
            return "";
        }
        String n = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return n.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private static final class UnionFind {
        private final int[] parent;

        UnionFind(int n) {
            parent = new int[n];
            for (int i = 0; i < n; i++) {
                parent[i] = i;
            }
        }

        int find(int i) {
            while (parent[i] != i) {
                parent[i] = parent[parent[i]];
                i = parent[i];
            }
            return i;
        }

        void union(int a, int b) {
            int ra = find(a);
            int rb = find(b);
            if (ra != rb) {
                parent[Math.max(ra, rb)] = Math.min(ra, rb);
            }
        }
    }

    /** Returns for each variant, its stops as place ids (consecutive repeats removed). */
    static List<List<Integer>> places(List<Variant> variants, Map<Integer, Place> placesOut) {
        List<DiagramStop> unique = new ArrayList<>();
        Map<Object, Integer> byIdentity = new HashMap<>();
        for (Variant v : variants) {
            for (DiagramStop s : v.stops()) {
                byIdentity.computeIfAbsent(s.identity(), k -> {
                    unique.add(s);
                    return unique.size() - 1;
                });
            }
        }
        UnionFind uf = new UnionFind(unique.size());
        Map<Object, Integer> byArea = new HashMap<>();
        for (int i = 0; i < unique.size(); i++) {
            Object area = unique.get(i).area();
            if (area != null) {
                Integer other = byArea.putIfAbsent(area, i);
                if (other != null) {
                    uf.union(i, other);
                }
            }
        }
        Map<String, List<Integer>> byName = new HashMap<>();
        for (int i = 0; i < unique.size(); i++) {
            String name = normalize(unique.get(i).name());
            if (!name.isEmpty()) {
                byName.computeIfAbsent(name, k -> new ArrayList<>()).add(i);
            }
        }
        for (List<Integer> same : byName.values()) {
            for (int a = 0; a < same.size(); a++) {
                for (int b = a + 1; b < same.size(); b++) {
                    LatLon la = unique.get(same.get(a)).at();
                    LatLon lb = unique.get(same.get(b)).at();
                    if (la == null || lb == null || la.greatCircleDistance(lb) <= SAME_NAME_METRES) {
                        uf.union(same.get(a), same.get(b));
                    }
                }
            }
        }
        Map<Integer, Integer> placeOfRoot = new LinkedHashMap<>();
        for (int i = 0; i < unique.size(); i++) {
            int root = uf.find(i);
            Integer id = placeOfRoot.get(root);
            if (id == null) {
                id = placeOfRoot.size();
                placeOfRoot.put(root, id);
                placesOut.put(id, new Place(id, unique.get(i).name() == null ? "" : unique.get(i).name()));
            } else if (placesOut.get(id).name().isEmpty() && unique.get(i).name() != null) {
                placesOut.put(id, new Place(id, unique.get(i).name()));
            }
        }
        List<List<Integer>> sequences = new ArrayList<>();
        for (Variant v : variants) {
            List<Integer> seq = new ArrayList<>();
            for (DiagramStop s : v.stops()) {
                int place = placeOfRoot.get(uf.find(byIdentity.get(s.identity())));
                if (seq.isEmpty() || seq.get(seq.size() - 1) != place) {
                    seq.add(place);
                }
            }
            sequences.add(seq);
        }
        return sequences;
    }

    // ------------------------------------------------------------------ order

    /** Whether the sequence runs against the order, judged by its consecutive places that are both in the order. */
    static boolean runsBackwards(List<Integer> sequence, List<Integer> order) {
        Map<Integer, Integer> index = new HashMap<>();
        for (int i = 0; i < order.size(); i++) {
            index.putIfAbsent(order.get(i), i);
        }
        int along = 0;
        int against = 0;
        Integer previous = null;
        for (int place : sequence) {
            Integer at = index.get(place);
            if (at == null) {
                continue;
            }
            if (previous != null) {
                if (at > previous) {
                    along++;
                } else if (at < previous) {
                    against++;
                }
            }
            previous = at;
        }
        return against > along;
    }

    /** Merges a sequence into the order: places not yet in it go right after the last known place before them. */
    static void merge(List<Integer> order, List<Integer> sequence) {
        int insertAt = 0;
        boolean anchored = false;
        List<Integer> pending = new ArrayList<>();
        for (int place : sequence) {
            int at = order.indexOf(place);
            if (at >= 0) {
                if (!anchored && !pending.isEmpty()) {
                    // places before the first known one go just before it
                    order.addAll(at, pending);
                    at += pending.size();
                    pending.clear();
                }
                anchored = true;
                insertAt = at + 1;
            } else if (!anchored) {
                pending.add(place);
            } else {
                order.add(insertAt++, place);
            }
        }
        if (!pending.isEmpty()) {
            order.addAll(pending);
        }
    }

    // ------------------------------------------------------------------ layout

    /** Lays out the variants. */
    public static Result layout(List<Variant> variants, Style style, boolean portrait) {
        Map<Integer, Place> places = new HashMap<>();
        List<List<Integer>> sequences = places(variants, places);

        // the biggest route relation leads; GTFS-only variants follow
        List<Integer> processing = new ArrayList<>();
        for (int i = 0; i < variants.size(); i++) {
            processing.add(i);
        }
        processing.sort(Comparator
            .comparingInt((Integer i) -> variants.get(i).kind() == Kind.ROUTE ? 0 : 1)
            .thenComparing(i -> -new java.util.HashSet<>(sequences.get(i)).size())
            .thenComparingInt(i -> i));
        List<Integer> order = new ArrayList<>();
        boolean[] reversed = new boolean[variants.size()];
        for (int i : processing) {
            List<Integer> seq = sequences.get(i);
            reversed[i] = !order.isEmpty() && runsBackwards(seq, order);
            List<Integer> oriented = new ArrayList<>(seq);
            if (reversed[i]) {
                Collections.reverse(oriented);
            }
            merge(order, oriented);
        }
        Map<Integer, Integer> column = new HashMap<>();
        for (int i = 0; i < order.size(); i++) {
            column.put(order.get(i), i);
        }

        List<PlacePos> positions = new ArrayList<>();
        List<VariantPath> paths = new ArrayList<>();
        double height;
        switch (style) {
            case PER_VARIANT -> {
                for (int r = 0; r < variants.size(); r++) {
                    Map<Integer, PlacePos> rowPos = new HashMap<>();
                    for (int place : sequences.get(r)) {
                        final int row = r;
                        rowPos.computeIfAbsent(place, p -> new PlacePos(places.get(p), column.get(p), row,
                            !reversed[row], reversed[row]));
                    }
                    positions.addAll(rowPos.values());
                    paths.add(new VariantPath(variants.get(r), reversed[r],
                        sequences.get(r).stream().map(rowPos::get).toList()));
                }
                height = Math.max(0, variants.size() - 1);
            }
            case PER_DIRECTION -> {
                double base = 0;
                List<VariantPath> byIndex = new ArrayList<>(Collections.nCopies(variants.size(), null));
                for (boolean back : new boolean[] {false, true}) {
                    List<Integer> group = new ArrayList<>();
                    for (int i : processing) {
                        if (reversed[i] == back) {
                            group.add(i);
                        }
                    }
                    if (group.isEmpty()) {
                        continue;
                    }
                    double[] span = new double[2];
                    Map<Integer, PlacePos> pos = tracks(group, sequences, reversed, places, column, base, span);
                    positions.addAll(pos.values());
                    for (int i : group) {
                        byIndex.set(i, new VariantPath(variants.get(i), reversed[i],
                            sequences.get(i).stream().map(pos::get).toList()));
                    }
                    base = span[1] + 2;
                }
                byIndex.stream().filter(Objects::nonNull).forEach(paths::add);
                height = base - 2;
            }
            default -> {
                double[] span = new double[2];
                Map<Integer, PlacePos> pos = tracks(processing, sequences, reversed, places, column, 0, span);
                positions.addAll(pos.values());
                for (int i = 0; i < variants.size(); i++) {
                    paths.add(new VariantPath(variants.get(i), reversed[i],
                        sequences.get(i).stream().map(pos::get).toList()));
                }
                height = span[1] - span[0];
            }
        }
        // shift so that y starts at 0
        double minY = positions.stream().mapToDouble(PlacePos::y).min().orElse(0);
        double width = Math.max(0, order.size() - 1);
        Map<PlacePos, PlacePos> moved = new HashMap<>();
        List<PlacePos> finalPositions = new ArrayList<>();
        for (PlacePos p : positions) {
            PlacePos q = portrait ? new PlacePos(p.place(), p.y() - minY, p.x(), p.forward(), p.backward())
                : new PlacePos(p.place(), p.x(), p.y() - minY, p.forward(), p.backward());
            moved.put(p, q);
            finalPositions.add(q);
        }
        List<VariantPath> finalPaths = new ArrayList<>();
        for (VariantPath path : paths) {
            finalPaths.add(new VariantPath(path.variant(), path.reversed(),
                path.points().stream().map(moved::get).toList()));
        }
        return portrait ? new Result(style, true, finalPositions, finalPaths, height, width)
            : new Result(style, false, finalPositions, finalPaths, width, height);
    }

    /**
     * Folded tracks for a group of variants: places of the group's first variant on track {@code base}, each run of
     * further places on its own track, alternately below and above.
     *
     * @param span receives the lowest and highest track used
     */
    private static Map<Integer, PlacePos> tracks(List<Integer> group, List<List<Integer>> sequences,
            boolean[] reversed, Map<Integer, Place> places, Map<Integer, Integer> column, double base, double[] span) {
        Map<Integer, Double> track = new HashMap<>();
        Map<Integer, boolean[]> served = new HashMap<>();
        int nextTrack = 1;
        double low = 0;
        double high = 0;
        boolean first = true;
        for (int i : group) {
            List<Integer> seq = sequences.get(i);
            boolean inRun = false;
            double runTrack = 0;
            for (int place : seq) {
                served.computeIfAbsent(place, p -> new boolean[2])[reversed[i] ? 1 : 0] = true;
                if (track.containsKey(place)) {
                    inRun = false;
                    continue;
                }
                if (first) {
                    track.put(place, 0.0);
                    continue;
                }
                if (!inRun) {
                    int n = nextTrack++;
                    runTrack = n % 2 == 1 ? (n + 1) / 2 : -(n / 2);
                    inRun = true;
                }
                track.put(place, runTrack);
            }
            first = false;
        }
        for (double t : track.values()) {
            low = Math.min(low, t);
            high = Math.max(high, t);
        }
        // the group's tracks start at base
        double shift = base - low;
        span[0] = base;
        span[1] = base + high - low;
        Map<Integer, PlacePos> out = new HashMap<>();
        track.forEach((place, t) -> {
            boolean[] s = served.get(place);
            out.put(place, new PlacePos(places.get(place), column.get(place), t + shift, s[0], s[1]));
        });
        return out;
    }
}
