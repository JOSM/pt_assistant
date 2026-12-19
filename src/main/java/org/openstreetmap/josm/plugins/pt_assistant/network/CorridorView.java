// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.awt.Color;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;

/**
 * The network seen as corridors for a network map: per way the lines that use it (one lane per line, both
 * directions together, in a fixed order), an orientation per way so that lanes keep their side along a corridor,
 * a colour per line and the places where lines join or leave a corridor.
 */
public final class CorridorView {

    /**
     * The lanes of one way.
     *
     * @param reversed whether to draw the way against its node order to keep lanes on the same side as its neighbours
     * @param lines the lines using the way, in lane order
     */
    public record WayLanes(Way way, boolean reversed, List<Line> lines) {
    }

    /**
     * A place where the set of lines changes along a trip.
     *
     * @param node where the new bundle segment starts
     * @param way the first way of that segment, in the direction of travel
     * @param lines the lines on that segment, in lane order
     */
    public record BadgeAnchor(Node node, DirectedWay way, List<Line> lines) {
    }

    private static final Map<PtNetwork, CorridorView> CACHE = new WeakHashMap<>();
    private static final Pattern LEADING_NUMBER = Pattern.compile("^(\\d+)(.*)$");

    /** Orders lines by ref, numerically where refs start with a number, then by key. */
    public static final Comparator<Line> LINE_ORDER = (a, b) -> {
        int c = compareRefs(a.info().ref(), b.info().ref());
        return c != 0 ? c : a.key().compareTo(b.key());
    };

    private final Map<Way, WayLanes> lanes;
    private final Map<Line, Color> colours;
    private final List<BadgeAnchor> anchors;

    private CorridorView(Map<Way, WayLanes> lanes, Map<Line, Color> colours, List<BadgeAnchor> anchors) {
        this.lanes = lanes;
        this.colours = colours;
        this.anchors = anchors;
    }

    /** Returns the corridor view of {@code network}, built once per network instance. */
    public static CorridorView of(PtNetwork network) {
        synchronized (CACHE) {
            return CACHE.computeIfAbsent(network, CorridorView::build);
        }
    }

    /** Returns all ways used by a line, with their lanes. */
    public Collection<WayLanes> all() {
        return Collections.unmodifiableCollection(lanes.values());
    }

    /** Returns the lanes of {@code way}, or null if no line uses it. */
    public WayLanes lanes(Way way) {
        return lanes.get(way);
    }

    /** Returns the lines of {@code shown} that use {@code way}, in lane order. */
    public List<Line> lanes(Way way, Set<Line> shown) {
        WayLanes wl = lanes.get(way);
        if (wl == null) {
            return List.of();
        }
        return wl.lines().stream().filter(shown::contains).toList();
    }

    /** Returns the lane colour of {@code line}: its tagged colour, else a distinct fallback colour. */
    public Color colour(Line line) {
        Color c = colours.get(line);
        return c != null ? c : LineColors.badgeBackground(line.info());
    }

    /** Returns the places where lines join or leave a corridor. */
    public List<BadgeAnchor> anchors() {
        return Collections.unmodifiableList(anchors);
    }

    static CorridorView build(PtNetwork network) {
        Map<Way, Set<Line>> linesByWay = new LinkedHashMap<>();
        for (Trip trip : network.trips()) {
            if (trip.line() == null) {
                continue;
            }
            for (TripWay tw : trip.ways()) {
                linesByWay.computeIfAbsent(tw.way().way(), k -> new LinkedHashSet<>()).add(trip.line());
            }
        }

        Map<Way, Boolean> reversed = orient(linesByWay.keySet());
        Map<Way, WayLanes> lanes = new LinkedHashMap<>();
        linesByWay.forEach((way, lines) -> lanes.put(way, new WayLanes(way, reversed.getOrDefault(way, false),
            lines.stream().sorted(LINE_ORDER).toList())));

        return new CorridorView(lanes, colours(network), anchors(network));
    }

    /**
     * Orients the ways so that ways joined at their ends follow each other: walks each connected group breadth-first
     * from its way with the lowest id; at junctions the first orientation found wins, ways taken in id order.
     */
    static Map<Way, Boolean> orient(Collection<Way> ways) {
        return orient(ways.stream().filter(w -> w.getNodesCount() >= 2).toList(), Way::firstNode, Way::lastNode,
            Way::getUniqueId);
    }

    /**
     * Orients ways given only their ends, as {@link #orient(Collection)}: also for ways that are not loaded, such as
     * those of the OSM cache, whose ends are their first and last points.
     *
     * @param first the end a way starts at; ends are compared with {@code equals}
     * @param last the end a way ends at
     * @param id the order in which groups are started
     * @return per way whether to draw it against its own direction; closed ways are left out
     */
    public static <W> Map<W, Boolean> orient(Collection<W> ways, Function<W, Object> first, Function<W, Object> last,
        ToLongFunction<W> id) {
        // everything in id order, so that the result does not depend on the order the ways come in
        List<W> open = new ArrayList<>(ways.stream().filter(w -> !first.apply(w).equals(last.apply(w))).toList());
        open.sort(Comparator.comparingLong(id));
        Map<Object, List<W>> byEnd = new HashMap<>();
        for (W w : open) {
            byEnd.computeIfAbsent(first.apply(w), k -> new ArrayList<>()).add(w);
            byEnd.computeIfAbsent(last.apply(w), k -> new ArrayList<>()).add(w);
        }
        Map<W, Boolean> reversed = new HashMap<>();
        Deque<W> queue = new ArrayDeque<>();
        for (W start : open) {
            if (reversed.containsKey(start)) {
                continue;
            }
            reversed.put(start, false);
            queue.add(start);
            while (!queue.isEmpty()) {
                W w = queue.poll();
                boolean rev = reversed.get(w);
                Object tail = rev ? last.apply(w) : first.apply(w);
                Object head = rev ? first.apply(w) : last.apply(w);
                for (W v : byEnd.getOrDefault(head, List.of())) {
                    if (v != w && !reversed.containsKey(v)) {
                        // v should start where w ends
                        reversed.put(v, last.apply(v).equals(head));
                        queue.add(v);
                    }
                }
                for (W v : byEnd.getOrDefault(tail, List.of())) {
                    if (v != w && !reversed.containsKey(v)) {
                        // v should end where w starts
                        reversed.put(v, first.apply(v).equals(tail));
                        queue.add(v);
                    }
                }
            }
        }
        return reversed;
    }

    private static Map<Line, Color> colours(PtNetwork network) {
        List<Line> lines = network.lines().stream().sorted(LINE_ORDER).toList();
        Set<Color> used = new LinkedHashSet<>();
        for (Line line : lines) {
            if (line.info().colour() != null) {
                used.add(line.info().colour());
            }
        }
        Map<Line, Color> colours = new HashMap<>();
        Map<String, Color> byRef = new HashMap<>();
        int fallback = 0;
        for (Line line : lines) {
            if (line.info().colour() != null) {
                colours.put(line, line.info().colour());
                continue;
            }
            String ref = line.info().ref();
            Color c = ref != null && !ref.isBlank() ? byRef.get(ref) : null;
            if (c == null) {
                c = LineColors.distinctFallback(fallback++, used);
                used.add(c);
                if (ref != null && !ref.isBlank()) {
                    byRef.put(ref, c);
                }
            }
            colours.put(line, c);
        }
        return colours;
    }

    private static List<BadgeAnchor> anchors(PtNetwork network) {
        List<BadgeAnchor> anchors = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Trip trip : network.trips()) {
            BundleSegment previous = null;
            List<Line> previousLines = List.of();
            for (TripWay tw : trip.ways()) {
                BundleSegment segment = tw.segment();
                if (segment == null || (segment == previous && tw.linkedToPrevious())) {
                    continue;
                }
                List<Line> lines = linesOf(network, segment);
                boolean changed = !lines.equals(previousLines) || !tw.linkedToPrevious();
                previous = segment;
                previousLines = lines;
                Node node = tw.way().entry();
                if (!changed || node == null || lines.isEmpty()) {
                    continue;
                }
                StringBuilder key = new StringBuilder().append(node.getUniqueId());
                lines.forEach(l -> key.append('|').append(l.key()));
                if (seen.add(key.toString())) {
                    anchors.add(new BadgeAnchor(node, tw.way(), lines));
                }
            }
        }
        return anchors;
    }

    private static List<Line> linesOf(PtNetwork network, BundleSegment segment) {
        Set<Line> lines = new LinkedHashSet<>();
        for (Relation route : segment.routes()) {
            Trip t = network.trip(route);
            if (t != null && t.line() != null) {
                lines.add(t.line());
            }
        }
        return lines.stream().sorted(LINE_ORDER).toList();
    }

    /** Returns the order of two line refs: numerically where both start with a number; empty refs first. */
    public static int compareRefs(String a, String b) {
        boolean aEmpty = a == null || a.isEmpty();
        boolean bEmpty = b == null || b.isEmpty();
        if (aEmpty || bEmpty) {
            return (aEmpty ? -1 : 0) + (bEmpty ? 1 : 0);
        }
        Matcher ma = LEADING_NUMBER.matcher(a);
        Matcher mb = LEADING_NUMBER.matcher(b);
        if (ma.matches() && mb.matches()) {
            int c = new java.math.BigInteger(ma.group(1)).compareTo(new java.math.BigInteger(mb.group(1)));
            if (c != 0) {
                return c;
            }
            return ma.group(2).compareTo(mb.group(2));
        }
        if (ma.matches() != mb.matches()) {
            return ma.matches() ? -1 : 1;
        }
        return a.compareTo(b);
    }
}
