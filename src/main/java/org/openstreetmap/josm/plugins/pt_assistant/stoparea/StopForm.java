// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.WaySegment;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.actions.AddStopPositionAction;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.tools.Geometry;

/**
 * What the form for one stop shows, and what it changes. A stop is a platform with its stop_position, or one of these.
 * Only what the mapper changes in the form is written: a tag that the stop does not have, or has with a value that the
 * form does not know, stays as it is.
 */
final class StopForm {

    /** The tags with a text. They can be on the platform, the stop_position and the stop_area. */
    static final List<String> TEXTS = List.of("name", "name:en", "local_ref", "operator", "network");
    /** The tags with yes or no, which are about the platform. */
    static final List<String> DETAILS = List.of("shelter", "bench", "bin", "lit", "tactile_paving", "covered", "wheelchair");
    /** The kinds of vehicle that can stop there. */
    static final List<String> MODES = List.of("bus", "trolleybus", "coach", "share_taxi", "tram", "light_rail", "subway",
        "train", "ferry");

    private static final Set<String> ROAD_MODES = Set.of("bus", "trolleybus", "coach", "share_taxi");
    private static final String PUBLIC_TRANSPORT = "public_transport";
    private static final String HIGHWAY = "highway";
    private static final String RAILWAY = "railway";
    /** How far the road of a new stop_position may be from the platform, in metres. */
    private static final double ROAD_METRES = 30;
    /** A node of the road this close to the place of a new stop_position is used for it, in metres. */
    private static final double SAME_PLACE_METRES = 1;

    /**
     * What is in the form.
     *
     * @param tags the values of {@link #TEXTS} and {@link #DETAILS}, without the ones that are empty or not known
     * @param modes the kinds of vehicle
     * @param version2 whether the platform gets the tag of PTv2
     * @param position whether a stop_position is added
     */
    record Values(Map<String, String> tags, Set<String> modes, boolean version2, boolean position) {
    }

    private final DataSet ds;
    /** What the platform is about to be, or null if there is only a stop_position. */
    private final OsmPrimitive platform;
    private final List<OsmPrimitive> platforms;
    /** The stop_positions of this stop alone. */
    private final List<Node> positions;
    /** The stop_positions that are for another platform too. */
    private final List<Node> shared;
    private final List<Relation> areas;
    private final boolean isNew;
    private final MappingArea area;
    private final GtfsOperatorProfile profile;
    /** What the form showed at first. */
    private final Values shown;

    /** Whether a new bus stop gets highway=bus_stop alone here: so says its profile, or that of every feed here. */
    private final boolean busStopTagOnly;

    private StopForm(DataSet ds, OsmPrimitive selected, StopAreas.Stop stop, boolean isNew, Values shown) {
        this.ds = ds;
        this.isNew = isNew;
        this.platforms = stop.platforms();
        this.platform = platforms.contains(selected) || platforms.isEmpty() ? platforms.isEmpty() ? null : selected
            : platforms.get(0);
        this.positions = stop.positions().stream().filter(p -> !stop.shared().contains(p)).toList();
        this.shared = stop.positions().stream().filter(stop.shared()::contains).toList();
        this.areas = Stream.concat(platforms.stream(), positions.stream()).flatMap(StopForm::areasOf).distinct().toList();
        Map<String, GtfsOperatorProfile> profiles = MappingAreas.all().isEmpty() ? Map.of()
            : GtfsOperatorProfile.loadAllProfiles().stream()
                .collect(Collectors.toMap(GtfsOperatorProfile::getId, p -> p, (a, b) -> b));
        this.area = MappingAreas.of(selected, profiles);
        this.profile = area == null ? null : profileOf(selected, area, profiles);
        this.busStopTagOnly = area != null && (profile != null ? profile.hasBusStopTagOnly()
            : !area.feeds().isEmpty() && area.feeds().stream().map(profiles::get)
                .allMatch(p -> p != null && p.hasBusStopTagOnly()));
        this.shown = shown == null ? initialValues() : shown;
    }

    /** Returns the profile that knows the stop, else the one that the mapper chose for the area. */
    private static GtfsOperatorProfile profileOf(OsmPrimitive stop, MappingArea area,
            Map<String, GtfsOperatorProfile> profiles) {
        return area.feeds().stream().map(profiles::get).filter(p -> p != null && p.knows(stop)).findFirst()
            .orElseGet(() -> profiles.get(area.profile().isEmpty() && area.feeds().size() == 1 ? area.feeds().get(0)
                : area.profile()));
    }

    /**
     * Returns the form for what is selected.
     *
     * @param selection objects of one stop, or one object without tags that is to be a stop
     * @return the form, or null if something else is selected
     */
    static StopForm of(Collection<? extends OsmPrimitive> selection) {
        if (!isPossible(selection)) {
            return null;
        }
        List<OsmPrimitive> selected = List.copyOf(selection);
        OsmPrimitive first = selected.stream().filter(p -> kindOf(p) == StopRoles.Kind.PLATFORM).findFirst()
            .orElse(selected.get(0));
        DataSet ds = first.getDataSet();
        if (kindOf(first) == null) {
            boolean onRoad = first instanceof Node n && !n.getParentWays().isEmpty();
            return new StopForm(ds, first, new StopAreas.Stop(onRoad ? List.of() : List.of(first),
                onRoad ? List.of((Node) first) : List.of(), Set.of()), true, null);
        }
        StopAreas.Stop stop = StopAreas.stopOf(ds, first);
        boolean isOne = selection.stream().allMatch(p -> stop.platforms().contains(p) || stop.positions().contains(p));
        return isOne ? new StopForm(ds, first, stop, false, null) : null;
    }

    /**
     * Returns the same form for the data as it is now, for when more was downloaded: that can have a stop_position or
     * a stop_area that was not known before. What the mapper changed is still told from what the form showed at first.
     */
    StopForm refreshed() {
        OsmPrimitive p = platform == null ? objects().get(0) : platform;
        return new StopForm(ds, p, isNew ? new StopAreas.Stop(platforms, positions, Set.of()) : StopAreas.stopOf(ds, p),
            isNew, shown);
    }

    /** Returns whether there may be a form for the selection. This does not look at what is around it. */
    static boolean isPossible(Collection<? extends OsmPrimitive> selection) {
        if (selection == null || selection.isEmpty() || selection.size() > 4
                || selection.stream().anyMatch(p -> !p.isUsable() || GeometryUtils.primitiveCenter(p) == null)) {
            return false;
        }
        return selection.stream().allMatch(p -> kindOf(p) != null) || (selection.size() == 1 && canBecomeStop(selection.iterator().next()));
    }

    /** Returns whether it has no tags, so that it can be a platform, or a stop_position if it is a node of a road. */
    private static boolean canBecomeStop(OsmPrimitive p) {
        return !p.isTagged() && ((p instanceof Way w && w.getNodesCount() > 1 && areasOrOutlines(w).isEmpty())
            || (p instanceof Node n && n.getParentWays().stream()
                .allMatch(w -> MODES.stream().anyMatch(m -> StopWayFinder.isWaySuitableForMode(m, w)))));
    }

    /** Returns the multipolygons and the like that an untagged way is a part of. */
    private static List<OsmPrimitive> areasOrOutlines(Way way) {
        return way.getReferrers().stream().filter(r -> r instanceof Relation && !r.isDeleted()).toList();
    }

    private static StopRoles.Kind kindOf(OsmPrimitive p) {
        return StopRoles.kindOf(new RelationMember("", p));
    }

    private static Stream<Relation> areasOf(OsmPrimitive p) {
        return p.getReferrers().stream().filter(Relation.class::isInstance).map(Relation.class::cast)
            .filter(r -> r.isUsable() && StopUtils.isStopArea(r));
    }

    // ------------------------------------------------------------------ what the form shows

    /** Returns the platform, or null if there is only a stop_position. */
    OsmPrimitive platform() {
        return platform;
    }

    /** Returns the objects of the stop: the platforms and then the stop_positions. */
    List<OsmPrimitive> objects() {
        return Stream.of(platforms, positions, shared).flatMap(List::stream).map(OsmPrimitive.class::cast).toList();
    }

    /** Returns whether the object was no stop before. */
    boolean isNew() {
        return isNew;
    }

    /** Returns the tags with yes or no that the form is to ask for. */
    List<String> details() {
        List<String> details = new ArrayList<>(platform == null ? List.of() : DETAILS);
        if (platform instanceof Way w && w.isClosed()) {
            details.add("area");
        }
        return details;
    }

    /** Returns whether the platform lacks the tag of PTv2, so that the form is to ask about it. */
    boolean lacksVersion2() {
        return !isNew && platform != null && !platform.hasKey(PUBLIC_TRANSPORT) && !isOnRoad(platform);
    }

    /** Returns whether there is no stop_position, and a road where it can be for these vehicles. */
    boolean canAddPosition(Set<String> modes) {
        return positions.isEmpty() && shared.isEmpty() && platform != null && !isOnRoad(platform) && road(modes) != null;
    }

    /**
     * Returns the stop_area relations that the mapper wants here, or null if none, if the stop is in one
     * already, or if there is only a stop_position.
     */
    StopAreaStyle missingArea() {
        return platform == null || area == null || area.stopAreas() == StopAreaStyle.NONE || !areas.isEmpty() ? null : area.stopAreas();
    }

    /** Returns what the form shows at first. */
    Values values() {
        return shown;
    }

    private Values initialValues() {
        Map<String, String> tags = new LinkedHashMap<>();
        Stream.of(TEXTS, details()).flatMap(List::stream).forEach(key -> {
            String value = valueOf(key);
            if (value != null) {
                tags.put(key, value);
            }
        });
        Set<String> modes = new LinkedHashSet<>();
        if (isNew) {
            defaults().forEach((key, value) -> {
                if (TEXTS.contains(key)) {
                    tags.put(key, value);
                } else if (MODES.contains(key) && "yes".equals(value)) {
                    modes.add(key);
                }
            });
            if (modes.isEmpty()) {
                modes.add("bus");
            }
        } else {
            objects().forEach(p -> modes.addAll(modesOf(p)));
        }
        boolean position = profile != null && profile.getStopMembers() != GtfsOperatorProfile.StopMembers.PLATFORMS
            && canAddPosition(modes);
        return new Values(tags, modes, false, position);
    }

    private Map<String, String> defaults() {
        return profile == null || platform == null ? Map.of() : profile.getStopDefaultTags();
    }

    private String valueOf(String key) {
        List<OsmPrimitive> from = new ArrayList<>(platforms);
        if (platform != null) {
            from.add(0, platform);
        } else {
            from.addAll(positions);
        }
        return from.stream().map(p -> p.get(key)).filter(Objects::nonNull).findFirst().orElse(null);
    }

    static Set<String> modesOf(OsmPrimitive p) {
        Set<String> modes = MODES.stream().filter(m -> p.hasTag(m, "yes", "designated"))
            .collect(Collectors.toCollection(LinkedHashSet::new));
        if (p.hasTag(HIGHWAY, "bus_stop") && !p.hasTag("bus", "no") && modes.stream().noneMatch(ROAD_MODES::contains)) {
            modes.add("bus");
        }
        if (p.hasTag(RAILWAY, "tram_stop")) {
            modes.add("tram");
        }
        return modes;
    }

    // ------------------------------------------------------------------ what it changes

    /**
     * Returns the command that writes what was changed in the form.
     *
     * @param now what is in the form
     * @return the command, not executed; null if nothing was changed
     */
    Command command(Values now) {
        Map<OsmPrimitive, Map<String, String>> edits = new LinkedHashMap<>();
        Values before = shown;
        if (isNew) {
            makeStop(edits, now);
        } else {
            Stream.of(TEXTS, details()).flatMap(List::stream)
                .filter(key -> !Objects.equals(before.tags().get(key), now.tags().get(key)))
                .forEach(key -> change(edits, key, before.tags().get(key), now.tags().get(key)));
            MODES.stream().filter(m -> now.modes().contains(m) && !before.modes().contains(m)).forEach(m -> addMode(edits, m));
            Set<String> gone = new LinkedHashSet<>(before.modes());
            gone.removeAll(now.modes());
            if (!gone.isEmpty()) {
                removeModes(edits, gone, now.modes());
            }
            if (now.version2() && lacksVersion2()) {
                edit(edits, platform, PUBLIC_TRANSPORT, "platform");
            }
        }
        List<Command> commands = new ArrayList<>();
        edits.forEach((p, tags) -> {
            Map<String, String> changed = new HashMap<>(tags);
            changed.entrySet().removeIf(t -> Objects.equals(t.getValue(), p.get(t.getKey())));
            if (!changed.isEmpty()) {
                commands.add(new ChangePropertyCommand(List.of(p), changed));
            }
        });
        if (now.position() && canAddPosition(now.modes())) {
            commands.addAll(addPosition(now));
        }
        return commands.isEmpty() ? null : new SequenceCommand(ds, tr("Customize stop"), commands, false);
    }

    private static void edit(Map<OsmPrimitive, Map<String, String>> edits, OsmPrimitive p, String key, String value) {
        edits.computeIfAbsent(p, k -> new LinkedHashMap<>()).put(key, value);
    }

    /** Changes a tag wherever this stop has the old value. If it has none, only the platform gets it. */
    private void change(Map<OsmPrimitive, Map<String, String>> edits, String key, String old, String now) {
        if (old == null) {
            edit(edits, platform == null ? positions.isEmpty() ? shared.get(0) : positions.get(0) : platform, key, now);
            if (key.startsWith("name")) {
                Stream.concat(positions.stream(), ownAreas()).filter(p -> !p.hasKey(key)).forEach(p -> edit(edits, p, key, now));
            }
            return;
        }
        List<OsmPrimitive> having = new ArrayList<>(platforms);
        if (TEXTS.contains(key)) {
            having.addAll(positions);
            ownAreas().forEach(having::add);
        }
        having.stream().filter(p -> old.equals(p.get(key))).forEach(p -> edit(edits, p, key, now));
    }

    /** Returns the stop_area relations of this stop alone: one can be for the platforms on both sides of the road. */
    private Stream<Relation> ownAreas() {
        return areas.stream().filter(r -> r.getMemberPrimitivesList().stream()
            .allMatch(p -> kindOf(p) != StopRoles.Kind.PLATFORM || platforms.contains(p)));
    }

    private void addMode(Map<OsmPrimitive, Map<String, String>> edits, String mode) {
        Stream.concat(positions.stream(), shared.stream()).forEach(p -> edit(edits, p, mode, "yes"));
        if (platform != null) {
            edit(edits, platform, mode, "yes");
            if (ROAD_MODES.contains(mode) && platform instanceof Node && !platform.hasKey(HIGHWAY)) {
                edit(edits, platform, HIGHWAY, "bus_stop");
            }
            if (ROAD_MODES.contains(mode) && !"bus".equals(mode) && platform.hasTag(HIGHWAY, "bus_stop")
                    && modesOf(platform).contains("bus")) {
                // highway=bus_stop does not tell that anymore if there is another vehicle
                edit(edits, platform, "bus", "yes");
            }
        }
    }

    private void removeModes(Map<OsmPrimitive, Map<String, String>> edits, Set<String> gone, Set<String> left) {
        List<OsmPrimitive> own = new ArrayList<>(platforms);
        own.addAll(positions);
        for (OsmPrimitive p : own) {
            gone.stream().filter(p::hasKey).forEach(m -> edit(edits, p, m, null));
            if (p.hasTag(HIGHWAY, "bus_stop") && gone.stream().anyMatch(ROAD_MODES::contains)
                    && left.stream().noneMatch(ROAD_MODES::contains)) {
                edit(edits, p, HIGHWAY, null);
                // without that it would be no stop anymore
                if (!p.hasKey(PUBLIC_TRANSPORT)) {
                    edit(edits, p, PUBLIC_TRANSPORT, "platform");
                }
            }
            if (p.hasTag(RAILWAY, "tram_stop") && gone.contains("tram")) {
                edit(edits, p, RAILWAY, null);
            }
        }
    }

    private void makeStop(Map<OsmPrimitive, Map<String, String>> edits, Values now) {
        OsmPrimitive p = platform == null ? positions.get(0) : platform;
        // what the profile has more than the form
        defaults().forEach((key, value) -> {
            if (!TEXTS.contains(key) && !MODES.contains(key) && !HIGHWAY.equals(key)) {
                edit(edits, p, key, value);
            }
        });
        now.tags().forEach((key, value) -> edit(edits, p, key, value));
        now.modes().forEach(m -> edit(edits, p, m, "yes"));
        edit(edits, p, PUBLIC_TRANSPORT, platform == null ? "stop_position" : "platform");
        if (platform != null && now.modes().stream().anyMatch(ROAD_MODES::contains)) {
            edit(edits, p, HIGHWAY, p instanceof Node ? "bus_stop" : "platform");
        } else if (platform instanceof Way && !now.modes().isEmpty() && !now.modes().equals(Set.of("ferry"))) {
            edit(edits, p, RAILWAY, "platform");
        }
        if (busStopTagOnly && platform instanceof Node && now.modes().equals(Set.of("bus"))) {
            edits.get(p).keySet().removeAll(List.of(PUBLIC_TRANSPORT, "bus"));
        }
    }

    // ------------------------------------------------------------------ the stop_position

    private static boolean isOnRoad(OsmPrimitive p) {
        return p instanceof Node n && n.getParentWays().stream()
            .anyMatch(w -> w.isUsable() && MODES.stream().anyMatch(m -> StopWayFinder.isWaySuitableForMode(m, w)));
    }

    /** Returns the part of a road or track closest to the platform where these vehicles can go, or null. */
    private WaySegment road(Set<String> modes) {
        LatLon at = GeometryUtils.primitiveCenter(platform);
        record Near(WaySegment segment, double metres) {
        }
        return ds.searchWays(GeometryUtils.bboxAround(at, ROAD_METRES)).stream()
            .filter(w -> w.isUsable() && !w.hasIncompleteNodes() && kindOf(w) == null
                && modes.stream().anyMatch(m -> StopWayFinder.isWaySuitableForMode(m, w)))
            .flatMap(w -> java.util.stream.IntStream.range(0, w.getNodesCount() - 1).mapToObj(i -> new Near(new WaySegment(w, i),
                GeometryUtils.segmentMetres(at, w.getNode(i).getCoor(), w.getNode(i + 1).getCoor()))))
            .filter(n -> n.metres() <= ROAD_METRES).min(Comparator.comparingDouble(Near::metres)).map(Near::segment).orElse(null);
    }

    /** Adds the stop_position like the map mode for these does, and puts it in the stop_area if there is one. */
    private List<Command> addPosition(Values now) {
        Set<String> modes = now.modes();
        WaySegment segment = road(modes);
        EastNorth at = Geometry.closestPointToSegment(segment.getFirstNode().getEastNorth(),
            segment.getSecondNode().getEastNorth(), new Node(GeometryUtils.primitiveCenter(platform)).getEastNorth());
        LatLon place = new Node(at).getCoor();
        Node existing = Stream.of(segment.getFirstNode(), segment.getSecondNode())
            .filter(n -> n.getCoor().greatCircleDistance(place) <= SAME_PLACE_METRES && !n.hasKey(PUBLIC_TRANSPORT)).findFirst()
            .orElse(null);
        AddStopPositionAction.StopPositionEdit edit = AddStopPositionAction.addStopPosition(ds, existing, at, List.of(segment),
            true, PTAssistantPluginPreferences.SPLITWAY_2.get());
        List<Command> commands = new ArrayList<>(List.of(edit.command()));
        Map<String, String> tags = new HashMap<>();
        modes.stream().filter(m -> StopWayFinder.isWaySuitableForMode(m, segment.getWay())).forEach(m -> tags.put(m, "yes"));
        now.tags().forEach((key, value) -> {
            if (key.startsWith("name")) {
                tags.put(key, value);
            }
        });
        commands.add(new ChangePropertyCommand(ds, List.of(edit.stopPosition()), tags));
        if (areas.size() == 1) {
            List<RelationMember> members = new ArrayList<>(areas.get(0).getMembers());
            members.add(new RelationMember("stop", edit.stopPosition()));
            commands.add(new ChangeMembersCommand(areas.get(0), members));
        }
        return commands;
    }
}
