// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.PlatformInName;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;

/**
 * Works out the stop_area relations of some stops: which stop_position, platform, shelter, bench and waste basket
 * belong together. What is not certain is kept apart, so that the mapper can be asked. Relations that exist keep
 * their members, and get the ones they lack.
 */
final class StopAreas {

    /** How far a stop_position may be from its platform, in metres. */
    private static final double PAIR_METRES = 30;
    /** The same, if they have the same name. */
    private static final double NAMED_PAIR_METRES = 60;
    /** Two distances that differ less than this do not tell which one is meant, in metres. */
    private static final double CLOSE_CALL_METRES = 5;
    /** How far a shelter, bench or waste basket may be from the platform, in metres. */
    static final double FURNITURE_METRES = 15;
    /** Farther than this it may belong to something else, in metres. */
    private static final double CERTAIN_FURNITURE_METRES = 8;
    /** A node and an outline this close are the same platform, in metres. */
    private static final double SAME_PLATFORM_METRES = 15;
    /** How far the stops of both directions may be apart, in metres. */
    private static final double TOGETHER_METRES = 100;
    /** Farther than this the mapper is asked, in metres. */
    private static final double CERTAIN_TOGETHER_METRES = 60;
    /** How far a stop of the same name around the corner may be from the next one, in metres. */
    static final double GROUP_METRES = 200;

    private static final List<String> MODES = List.of("bus", "trolleybus", "coach", "share_taxi", "tram", "light_rail",
        "subway", "train", "monorail", "ferry");

    /** A member that may not belong in the relation. */
    record Doubt(Area area, OsmPrimitive member, String reason) {
    }

    /** One stop_area: a new one, or one that lacks members. */
    static final class Area {
        final Relation existing;
        final String name;
        private final Map<OsmPrimitive, String> toAdd = new LinkedHashMap<>();
        /** Whether it is made for one member too, as there is a group to put it in. */
        private boolean inGroup;

        private Area(Relation existing, String name) {
            this.existing = existing;
            this.name = name;
        }

        /** Returns the name of the stop, for the user. */
        String label() {
            return name == null ? tr("(no name)") : name;
        }

        /** Returns the platforms and stop_positions that are to be added. */
        List<OsmPrimitive> stops() {
            return toAdd.keySet().stream().filter(p -> kindOf(p) != null).toList();
        }

        private List<RelationMember> members(Set<Doubt> excluded) {
            List<RelationMember> out = new ArrayList<>(existing == null ? List.of() : existing.getMembers());
            toAdd.forEach((p, role) -> {
                if (excluded.stream().noneMatch(d -> d.area() == this && d.member() == p)) {
                    out.add(new RelationMember(role, p));
                }
            });
            return out;
        }
    }

    /** The areas of one name, and the relation that holds them if there is one. */
    private record Group(Relation existing, String name, List<Area> areas) {
    }

    /** The things of one stop: what one needs to get on in one direction. */
    private static final class Unit {
        final List<OsmPrimitive> platforms = new ArrayList<>();
        final Set<Node> positions = new LinkedHashSet<>();
        final Map<OsmPrimitive, String> doubts = new HashMap<>();
        Area area;

        List<OsmPrimitive> all() {
            List<OsmPrimitive> out = new ArrayList<>(positions);
            out.addAll(platforms);
            return out;
        }

        String name() {
            return all().stream().map(OsmPrimitive::getName).filter(n -> n != null && !n.isBlank())
                .map(StopAreas::withoutPlatform).findFirst().orElse(null);
        }
    }

    /** A stop_position that can go with a unit. */
    private record Pair(Unit unit, Node position, boolean certain, double metres) {
    }

    private final DataSet ds;
    private final StopAreaStyle style;
    private final Set<OsmPrimitive> seeds;
    private final Set<OsmPrimitive> nearby = new LinkedHashSet<>();
    private final List<Way> roads = new ArrayList<>();
    private final List<Unit> units = new ArrayList<>();
    private final Set<Area> areas = new LinkedHashSet<>();
    private final List<Group> groups = new ArrayList<>();
    private final List<Doubt> doubts = new ArrayList<>();

    private StopAreas(DataSet ds, Collection<? extends OsmPrimitive> stops, StopAreaStyle style) {
        this.ds = ds;
        this.style = style;
        this.seeds = new LinkedHashSet<>(stops);
        collect();
        makeUnits();
        pairPositions();
        if (style != StopAreaStyle.NONE) {
            makeAreas();
            addFurniture();
        }
    }

    /**
     * Works out what the stops need.
     *
     * @param ds the data they are in, with what is around them
     * @param stops platforms and stop_positions
     * @param style which relations are wanted
     * @return what is to be made and what is to be asked
     */
    static StopAreas of(DataSet ds, Collection<? extends OsmPrimitive> stops, StopAreaStyle style) {
        return new StopAreas(ds, stops, style);
    }

    /**
     * One stop: what one needs to get on in one direction.
     *
     * @param platforms its platforms: an outline, a node or both
     * @param positions its stop_positions
     * @param shared the ones of these that another platform has too
     */
    record Stop(List<OsmPrimitive> platforms, List<Node> positions, Set<Node> shared) {
    }

    /**
     * Returns the stop that a platform or a stop_position belongs to.
     *
     * @param ds the data it is in
     * @param p the platform or stop_position
     * @return the stop; only the stop_position if it is for more than one platform
     */
    static Stop stopOf(DataSet ds, OsmPrimitive p) {
        List<Unit> all = of(ds, List.of(p), StopAreaStyle.NONE).units;
        List<Unit> found = all.stream().filter(u -> u.all().contains(p)).toList();
        if (found.size() != 1) {
            return isPosition(p) ? new Stop(List.of(), List.of((Node) p), Set.of()) : new Stop(List.of(p), List.of(), Set.of());
        }
        Unit unit = found.get(0);
        return new Stop(List.copyOf(unit.platforms), List.copyOf(unit.positions), unit.positions.stream()
            .filter(n -> all.stream().anyMatch(u -> u != unit && u.positions.contains(n))).collect(Collectors.toSet()));
    }

    /** Returns what the mapper is to be asked about. */
    List<Doubt> doubts() {
        return List.copyOf(doubts);
    }

    /** What is to be done. The commands are to be executed in this order. */
    record Outcome(List<Command> commands, int created, int completed, int grouped, List<Relation> relations) {
    }

    /**
     * Returns what is to be done.
     *
     * @param excluded what the mapper said does not belong in the relation
     * @return the commands, which are not executed yet
     */
    Outcome outcome(Collection<Doubt> excluded) {
        Set<Doubt> out = new HashSet<>(excluded);
        List<Command> commands = new ArrayList<>();
        List<Relation> relations = new ArrayList<>();
        IdentityHashMap<Area, Relation> made = new IdentityHashMap<>();
        int created = 0;
        int completed = 0;
        int grouped = 0;
        for (Area area : areas) {
            List<RelationMember> members = area.members(out);
            if (area.existing != null) {
                made.put(area, area.existing);
                if (members.size() > area.existing.getMembersCount()) {
                    commands.add(new ChangeMembersCommand(area.existing, members));
                    relations.add(area.existing);
                    completed++;
                }
            } else if (members.size() > (area.inGroup ? 0 : 1)) {
                Relation r = relation("stop_area", area.name, members);
                commands.add(new AddCommand(ds, r));
                made.put(area, r);
                relations.add(r);
                created++;
            }
        }
        for (Group group : groups) {
            List<RelationMember> members = new ArrayList<>(group.existing() == null ? List.of() : group.existing().getMembers());
            int before = members.size();
            for (Area area : group.areas()) {
                Relation r = made.get(area);
                if (r != null && members.stream().noneMatch(m -> m.getMember() == r)) {
                    members.add(new RelationMember("", r));
                }
            }
            if (members.size() == before || members.size() < 2) {
                continue;
            }
            if (group.existing() == null) {
                Relation r = relation("stop_area_group", group.name(), members);
                commands.add(new AddCommand(ds, r));
                relations.add(r);
            } else {
                commands.add(new ChangeMembersCommand(group.existing(), members));
                relations.add(group.existing());
            }
            grouped++;
        }
        return new Outcome(commands, created, completed, grouped, relations);
    }

    private static Relation relation(String kind, String name, List<RelationMember> members) {
        Relation r = new Relation();
        r.put("type", "public_transport");
        r.put("public_transport", kind);
        if (name != null) {
            r.put("name", name);
        }
        r.setMembers(members);
        return r;
    }

    // ------------------------------------------------------------------ what there is

    private void collect() {
        for (OsmPrimitive seed : seeds) {
            LatLon at = GeometryUtils.primitiveCenter(seed);
            if (at == null) {
                continue;
            }
            BBox box = GeometryUtils.bboxAround(at, GROUP_METRES * 2);
            nearby.addAll(ds.searchNodes(box));
            nearby.addAll(ds.searchWays(box));
            nearby.addAll(ds.searchRelations(box));
        }
        nearby.addAll(seeds);
        nearby.removeIf(p -> !p.isUsable());
        for (OsmPrimitive p : nearby) {
            if (p instanceof Way w && w.getNodesCount() > 1 && !w.hasTag("highway", "platform")
                    && !w.hasTag("public_transport", "platform")
                    && (StopWayFinder.isWaySuitableForMode("bus", w) || w.hasTag("railway", "tram", "light_rail", "rail"))) {
                roads.add(w);
            }
        }
    }

    private static StopRoles.Kind kindOf(OsmPrimitive p) {
        return StopRoles.kindOf(new RelationMember("", p));
    }

    private static boolean isPosition(OsmPrimitive p) {
        return p instanceof Node && kindOf(p) == StopRoles.Kind.STOP_POSITION;
    }

    private void makeUnits() {
        List<OsmPrimitive> platforms = nearby.stream().filter(p -> kindOf(p) == StopRoles.Kind.PLATFORM
            && !(p.hasTag("amenity", "bus_station") && !p.hasTag("public_transport", "platform"))).toList();
        // the outlines first, so that a bus_stop node finds the one it stands on
        for (OsmPrimitive p : platforms) {
            if (!(p instanceof Node)) {
                Unit unit = new Unit();
                unit.platforms.add(p);
                units.add(unit);
            }
        }
        for (OsmPrimitive p : platforms) {
            if (p instanceof Node n && n.isLatLonKnown()) {
                Unit same = units.stream().filter(u -> u.platforms.size() == 1 && !(u.platforms.get(0) instanceof Node))
                    .filter(u -> isSamePlatform(n, u.platforms.get(0)))
                    .min(Comparator.comparingDouble(u -> metres(u.platforms.get(0), n))).orElse(null);
                if (same == null) {
                    same = new Unit();
                    units.add(same);
                }
                same.platforms.add(n);
            }
        }
    }

    private boolean isSamePlatform(Node node, OsmPrimitive outline) {
        String a = node.getName();
        String b = outline.getName();
        return metres(outline, node) <= SAME_PLATFORM_METRES && fitModes(node, outline)
            && (a == null || b == null || withoutPlatform(a).equalsIgnoreCase(withoutPlatform(b)))
            && !isAcrossRoad(outline, node);
    }

    private void pairPositions() {
        List<Node> positions = nearby.stream().filter(p -> isPosition(p))
            .map(Node.class::cast).filter(Node::isLatLonKnown).toList();
        List<Pair> pairs = new ArrayList<>();
        for (Node position : positions) {
            for (Unit unit : units) {
                double metres = metres(unit, position);
                boolean certain = unit.platforms.stream().anyMatch(p -> shareArea(p, position) || isPairInRoute(position, p));
                boolean named = position.getName() != null && unit.name() != null;
                boolean sameName = named && withoutPlatform(position.getName()).equalsIgnoreCase(unit.name());
                if ((certain && metres <= TOGETHER_METRES) || (unit.platforms.stream().anyMatch(p -> fitModes(position, p))
                        && metres <= (sameName ? NAMED_PAIR_METRES : PAIR_METRES))) {
                    pairs.add(new Pair(unit, position, certain, metres));
                }
            }
        }
        pairs.sort(Comparator.comparing((Pair p) -> !p.certain()).thenComparingDouble(Pair::metres));
        Set<Node> taken = new HashSet<>();
        for (Pair p : pairs) {
            // a tram and a bus can each have their own stop_position at one platform
            if (p.certain() || (p.unit().positions.isEmpty() && !taken.contains(p.position()))) {
                p.unit().positions.add(p.position());
                taken.add(p.position());
                noteDoubt(p, pairs);
            }
        }
        for (Pair p : pairs) {
            // one stop_position can be for the platforms on both sides of the road
            if (p.unit().positions.isEmpty()) {
                p.unit().positions.add(p.position());
                noteDoubt(p, pairs);
                String name = p.position().getName();
                if (name == null || !withoutPlatform(name).equalsIgnoreCase(p.unit().name())) {
                    p.unit().doubts.putIfAbsent(p.position(), tr("it is the stop position of another platform too"));
                }
            }
        }
        for (Node position : positions) {
            if (!taken.contains(position)) {
                Unit alone = new Unit();
                alone.positions.add(position);
                units.add(alone);
            }
        }
    }

    private void noteDoubt(Pair p, List<Pair> pairs) {
        if (p.certain()) {
            return;
        }
        String name = p.position().getName();
        String reason = null;
        if (p.metres() > PAIR_METRES) {
            reason = tr("{0} m from the platform", Math.round(p.metres()));
        } else if (name != null && p.unit().name() != null && !withoutPlatform(name).equalsIgnoreCase(p.unit().name())) {
            reason = tr("its name is ''{0}''", name);
        } else if (pairs.stream().anyMatch(o -> o.unit() == p.unit() && o.position() != p.position() && isCloseCall(o, p))) {
            reason = tr("another stop position is about as close to the platform");
        }
        if (reason != null) {
            p.unit().doubts.put(p.position(), reason);
        }
    }

    private static boolean isCloseCall(Pair a, Pair b) {
        return Math.abs(a.metres() - b.metres()) < CLOSE_CALL_METRES;
    }

    /** Whether a route lists the stop_position right before the platform. */
    private static boolean isPairInRoute(Node position, OsmPrimitive platform) {
        for (OsmPrimitive referrer : position.getReferrers()) {
            if (referrer instanceof Relation r && r.isUsable() && r.hasTag("type", "route")) {
                List<RelationMember> members = r.getMembers();
                for (int i = 0; i + 1 < members.size(); i++) {
                    if (members.get(i).getMember() == position && members.get(i + 1).getMember() == platform) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ the relations

    private void makeAreas() {
        Set<Unit> done = new HashSet<>();
        for (Unit unit : List.copyOf(units)) {
            if (done.contains(unit) || unit.area != null || unit.all().stream().noneMatch(seeds::contains)) {
                continue;
            }
            List<Unit> together = switch (style) {
                case GROUPED -> ofSameName(unit, GROUP_METRES);
                case TOGETHER -> ofSameName(unit, TOGETHER_METRES);
                default -> List.of(unit);
            };
            done.addAll(together);
            if (style == StopAreaStyle.TOGETHER) {
                makeOne(together);
            } else if (style != StopAreaStyle.WHERE_UNCLEAR || isUnclear(unit)) {
                together.forEach(u -> fill(u, areaFor(u)));
                if (style == StopAreaStyle.GROUPED) {
                    makeGroup(together);
                }
            }
        }
    }

    private List<Unit> ofSameName(Unit unit, double limit) {
        List<Unit> found = new ArrayList<>(List.of(unit));
        String name = unit.name();
        for (int i = 0; name != null && i < found.size(); i++) {
            for (Unit other : units) {
                if (!found.contains(other) && other.area == null && isDownloaded(other) && name.equalsIgnoreCase(other.name()) && metres(found.get(i), other) <= limit) {
                    found.add(other);
                }
            }
        }
        return found;
    }

    /** Whether what is around the unit was downloaded: farther away, a relation that exists may not be known. */
    private boolean isDownloaded(Unit unit) {
        return unit.all().stream().anyMatch(p -> {
            LatLon at = GeometryUtils.primitiveCenter(p);
            return at != null && seeds.stream().map(GeometryUtils::primitiveCenter)
                .anyMatch(s -> s != null && s.greatCircleDistance(at) <= GROUP_METRES);
        });
    }

    /** Puts the stops of both directions in one relation. Relations that exist for a part of them stay apart. */
    private void makeOne(List<Unit> together) {
        Relation existing = together.stream().map(this::existingArea).filter(r -> r != null).findFirst().orElse(null);
        Area shared = new Area(existing, existing != null && existing.getName() != null ? existing.getName()
            : together.get(0).name());
        for (Unit unit : together) {
            Relation own = existingArea(unit);
            if (own != null && own != existing) {
                fill(unit, areaFor(unit));
                continue;
            }
            double metres = metres(together.get(0), unit);
            if (own == null && metres > CERTAIN_TOGETHER_METRES) {
                unit.all().forEach(p -> unit.doubts.putIfAbsent(p, tr("{0} m from the other stop", Math.round(metres))));
            }
            fill(unit, shared);
        }
    }

    private void makeGroup(List<Unit> together) {
        List<Area> found = new ArrayList<>(together.stream().map(u -> u.area).distinct().toList());
        if (found.size() < 2) {
            return;
        }
        Relation existing = null;
        for (Area area : found) {
            area.inGroup = true;
            if (area.existing != null && existing == null) {
                existing = area.existing.getReferrers().stream().filter(Relation.class::isInstance).map(Relation.class::cast)
                    .filter(r -> r.isUsable() && r.hasTag("public_transport", "stop_area_group")).findFirst().orElse(null);
            }
        }
        groups.add(new Group(existing, together.get(0).name(), found));
    }

    private Area areaFor(Unit unit) {
        Relation existing = existingArea(unit);
        if (existing != null) {
            for (Area area : areas) {
                if (area.existing == existing) {
                    return area;
                }
            }
        }
        return new Area(existing, existing != null && existing.getName() != null ? existing.getName() : unit.name());
    }

    private Relation existingArea(Unit unit) {
        List<OsmPrimitive> members = new ArrayList<>(unit.platforms);
        members.addAll(unit.positions);
        return members.stream().flatMap(p -> areasOf(p).stream()).findFirst().orElse(null);
    }

    private void fill(Unit unit, Area area) {
        unit.area = area;
        areas.add(area);
        unit.positions.forEach(p -> add(area, p, "stop", unit.doubts.get(p)));
        unit.platforms.forEach(p -> add(area, p, "platform", unit.doubts.get(p)));
    }

    private void add(Area area, OsmPrimitive p, String role, String doubt) {
        // a stop_position for both directions can be in two relations, but nothing is taken from the ones that exist
        if ((area.existing != null && area.existing.getMemberPrimitives().contains(p)) || !areasOf(p).isEmpty()
                || area.toAdd.putIfAbsent(p, role) != null) {
            return;
        }
        if (doubt != null) {
            doubts.add(new Doubt(area, p, doubt));
        }
    }

    /** Whether the distance alone would pair the platform with the wrong stop_position, or could do so. */
    private boolean isUnclear(Unit unit) {
        if (unit.platforms.isEmpty() || unit.positions.isEmpty()) {
            return false;
        }
        record Near(Node position, double metres) {
        }
        List<Near> near = nearby.stream().filter(p -> isPosition(p)).map(Node.class::cast)
            .filter(n -> unit.platforms.stream().anyMatch(p -> fitModes(n, p)))
            .map(n -> new Near(n, metres(unit, n))).filter(n -> n.metres() <= PAIR_METRES)
            .sorted(Comparator.comparingDouble(Near::metres)).toList();
        return near.isEmpty() || !unit.positions.contains(near.get(0).position())
            || near.stream().skip(1).anyMatch(n -> !unit.positions.contains(n.position())
                && n.metres() - near.get(0).metres() < CLOSE_CALL_METRES);
    }

    // ------------------------------------------------------------------ shelters, benches and waste baskets

    static boolean isFurniture(OsmPrimitive p) {
        return p.hasTag("amenity", "bench", "waste_basket")
            || (p.hasTag("amenity", "shelter") && (!p.hasKey("shelter_type") || p.hasTag("shelter_type", "public_transport")));
    }

    private void addFurniture() {
        record Near(Unit unit, double metres) {
        }
        for (OsmPrimitive p : nearby) {
            LatLon at = GeometryUtils.primitiveCenter(p);
            if (!isFurniture(p) || kindOf(p) != null || at == null || !areasOf(p).isEmpty()) {
                continue;
            }
            // also the stops that get no relation count, as it can be theirs
            List<Near> near = units.stream().filter(u -> !u.platforms.isEmpty())
                .map(u -> new Near(u, u.platforms.stream().mapToDouble(q -> metresTo(q, p, at)).min().orElse(Double.MAX_VALUE)))
                .filter(n -> n.metres() <= FURNITURE_METRES).sorted(Comparator.comparingDouble(Near::metres)).toList();
            Near best = near.stream().filter(n -> n.unit().area != null).findFirst().orElse(null);
            // it belongs to a stop that gets no relation
            if (best == null || best.metres() - near.get(0).metres() >= CLOSE_CALL_METRES) {
                continue;
            }
            String doubt = null;
            if (near.stream().anyMatch(n -> n.unit().area != best.unit().area
                    && n.metres() - best.metres() < CLOSE_CALL_METRES)) {
                doubt = tr("another stop is about as close");
            } else if (best.metres() > CERTAIN_FURNITURE_METRES) {
                doubt = tr("{0} m from the platform", Math.round(best.metres()));
            }
            add(best.unit().area, p, "", doubt);
        }
    }

    private double metresTo(OsmPrimitive platform, OsmPrimitive p, LatLon at) {
        Point nearest = nearest(platform, at);
        double metres = nearest.metres();
        if (p instanceof Way w) {
            for (Node n : w.getNodes()) {
                if (n.isLatLonKnown()) {
                    metres = Math.min(metres, nearest(platform, n.getCoor()).metres());
                }
            }
        }
        return metres <= FURNITURE_METRES && crossesRoad(nearest.at(), at) ? Double.MAX_VALUE : metres;
    }

    // ------------------------------------------------------------------ names, modes and geometry

    static String withoutPlatform(String name) {
        PlatformInName.Split split = PlatformInName.DEFAULT.split(name);
        return split == null ? name : split.name();
    }

    private static boolean fitModes(OsmPrimitive a, OsmPrimitive b) {
        Set<String> modes = modes(a);
        Set<String> others = modes(b);
        return modes.isEmpty() || others.isEmpty() || modes.stream().anyMatch(others::contains);
    }

    private static Set<String> modes(OsmPrimitive p) {
        Set<String> found = new HashSet<>();
        MODES.stream().filter(m -> p.hasTag(m, "yes", "designated")).forEach(found::add);
        if (p.hasTag("highway", "bus_stop")) {
            found.add("bus");
        }
        if (p.hasTag("railway", "tram_stop")) {
            found.add("tram");
        }
        return found;
    }

    private static List<Relation> areasOf(OsmPrimitive p) {
        return p.getReferrers().stream().filter(Relation.class::isInstance).map(Relation.class::cast)
            .filter(r -> r.isUsable() && StopUtils.isStopArea(r)).toList();
    }

    private static boolean shareArea(OsmPrimitive a, OsmPrimitive b) {
        List<Relation> others = areasOf(b);
        return areasOf(a).stream().anyMatch(others::contains);
    }

    /** The point of an object that is nearest to another point. */
    private record Point(LatLon at, double metres) {
    }

    private static Point nearest(OsmPrimitive p, LatLon to) {
        if (!(p instanceof Way w) || w.getNodesCount() < 2) {
            LatLon at = GeometryUtils.primitiveCenter(p);
            return new Point(at, at == null ? Double.MAX_VALUE : at.greatCircleDistance(to));
        }
        Point best = new Point(null, Double.MAX_VALUE);
        double scale = Math.cos(Math.toRadians(to.lat()));
        for (int i = 0; i + 1 < w.getNodesCount(); i++) {
            Node a = w.getNode(i);
            Node b = w.getNode(i + 1);
            if (!a.isLatLonKnown() || !b.isLatLonKnown()) {
                continue;
            }
            double dx = (b.lon() - a.lon()) * scale;
            double dy = b.lat() - a.lat();
            double length = dx * dx + dy * dy;
            double t = length == 0 ? 0 : Math.max(0, Math.min(1,
                ((to.lon() - a.lon()) * scale * dx + (to.lat() - a.lat()) * dy) / length));
            LatLon at = new LatLon(a.lat() + t * dy, a.lon() + t * (b.lon() - a.lon()));
            double metres = at.greatCircleDistance(to);
            if (metres < best.metres()) {
                best = new Point(at, metres);
            }
        }
        return best;
    }

    private static double metres(OsmPrimitive p, Node to) {
        return nearest(p, to.getCoor()).metres();
    }

    private static double metres(Unit unit, Node to) {
        return unit.all().stream().filter(p -> unit.platforms.isEmpty() || unit.platforms.contains(p))
            .mapToDouble(p -> metres(p, to)).min().orElse(Double.MAX_VALUE);
    }

    private static double metres(Unit a, Unit b) {
        double best = Double.MAX_VALUE;
        for (OsmPrimitive p : a.platforms.isEmpty() ? a.all() : a.platforms) {
            LatLon at = GeometryUtils.primitiveCenter(p);
            for (OsmPrimitive q : b.platforms.isEmpty() ? b.all() : b.platforms) {
                best = at == null ? best : Math.min(best, nearest(q, at).metres());
            }
        }
        return best;
    }

    private boolean isAcrossRoad(OsmPrimitive p, Node node) {
        return crossesRoad(nearest(p, node.getCoor()).at(), node.getCoor());
    }

    private boolean crossesRoad(LatLon p, LatLon q) {
        if (p == null || p.equals(q)) {
            return false;
        }
        for (Way road : roads) {
            for (int i = 0; i + 1 < road.getNodesCount(); i++) {
                Node a = road.getNode(i);
                Node b = road.getNode(i + 1);
                if (a.isLatLonKnown() && b.isLatLonKnown() && side(p, q, a.getCoor()) * side(p, q, b.getCoor()) < 0
                        && side(a.getCoor(), b.getCoor(), p) * side(a.getCoor(), b.getCoor(), q) < 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static double side(LatLon a, LatLon b, LatLon p) {
        return Math.signum((b.lon() - a.lon()) * (p.lat() - a.lat()) - (b.lat() - a.lat()) * (p.lon() - a.lon()));
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "StopAreas[%s, %d areas, %d groups, %d doubts]", style, areas.size(),
            groups.size(), doubts.size());
    }
}
