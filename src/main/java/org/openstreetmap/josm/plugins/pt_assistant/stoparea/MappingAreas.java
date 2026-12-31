// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.utils.JsonFactories;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;

import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.json.JsonString;
import jakarta.json.JsonWriter;

/**
 * The areas for which the mapper chose how to map, in a file next to the GTFS profiles. What goes for a place rather
 * than for an operator is kept here, as several feeds can share the stops of a place, and some places have no feed.
 */
public final class MappingAreas {

    /** An area belongs to a feed if this part of its stops is in it. */
    private static final double MOST_STOPS = 0.8;
    /** The part of the stops at each side of a feed that does not count for its area, such as one far abroad. */
    private static final double OUTLIERS = 0.01;
    private static final double MARGIN_DEG = 0.02;

    private static List<MappingArea> areas;

    private MappingAreas() {
    }

    /** Returns all areas. */
    public static synchronized List<MappingArea> all() {
        if (areas == null) {
            areas = load();
        }
        return List.copyOf(areas);
    }

    /** Takes over what another JOSM saved, before the mapper gets to see or change an area. */
    public static synchronized void reload() {
        areas = null;
    }

    /**
     * Keeps an area. Where another JOSM changed it in the meantime, only what is different from {@code before} changes.
     *
     * @param before the area as it was when the change began; null for a new one
     * @param after the area as it is to be
     * @throws IOException if the file cannot be written, if what it has cannot be read, or if it has another area with
     * this name
     */
    public static synchronized void save(MappingArea before, MappingArea after) throws IOException {
        List<MappingArea> changed = readForChange();
        String oldName = before == null ? null : before.name();
        MappingArea now = changed.stream().filter(a -> a.name().equals(oldName)).findFirst().orElse(null);
        changed.remove(now);
        if (changed.stream().anyMatch(a -> a.name().equals(after.name()))) {
            throw new IOException(nameTaken(after.name()));
        }
        changed.add(now == null ? after : now.withChange(before, after));
        store(changed);
    }

    static String nameTaken(String name) {
        return tr("There is an area with the name ''{0}'' already.", name);
    }

    /**
     * Forgets an area.
     *
     * @param name its name
     * @throws IOException if the file cannot be written, or if what it has cannot be read
     */
    public static synchronized void remove(String name) throws IOException {
        List<MappingArea> changed = readForChange();
        changed.removeIf(a -> a.name().equals(name));
        store(changed);
    }

    /** Uses these areas until JOSM is closed, for tests. */
    static synchronized void use(List<MappingArea> list) {
        areas = list == null ? null : new ArrayList<>(list);
    }

    /** Returns the areas that the point is in, the smallest first. */
    public static List<MappingArea> at(ILatLon point) {
        return all().stream().filter(a -> a.contains(point)).sorted(Comparator.comparingDouble(MappingArea::size)).toList();
    }

    /**
     * Returns a test for which area a stop belongs to. Where areas overlap, the one with a feed that knows the stop
     * goes first, then the smallest one.
     *
     * @param stop a stop
     * @param profiles all profiles, by id
     * @return the area; null if the stop is in none
     */
    static MappingArea of(OsmPrimitive stop, Map<String, GtfsOperatorProfile> profiles) {
        LatLon at = GeometryUtils.primitiveCenter(stop);
        if (at == null) {
            return null;
        }
        List<MappingArea> here = at(at);
        Predicate<String> knows = id -> profiles.containsKey(id) && profiles.get(id).knows(stop);
        return here.stream().filter(a -> a.feeds().stream().anyMatch(knows)).findFirst()
            .orElse(here.isEmpty() ? null : here.get(0));
    }

    /** Returns the id of the profile that the mapper chose for the area of a route; empty if there is none. */
    public static String profileOf(Relation route) {
        if (all().stream().allMatch(a -> a.profile().isEmpty())) {
            return "";
        }
        for (RelationMember m : route.getMembers()) {
            if (!m.isRelation() && m.getMember().isUsable()) {
                LatLon at = GeometryUtils.primitiveCenter(m.getMember());
                if (at != null) {
                    return at(at).stream().map(MappingArea::profile).filter(p -> !p.isEmpty()).findFirst().orElse("");
                }
            }
        }
        return "";
    }

    /**
     * Returns the area of a feed: the one that the feed is used for already, else the smallest one that has most of
     * its stops, else a new one around them.
     *
     * @param profileId the id of the profile of the feed
     * @param name the name for a new area
     * @param stops where the stops of the feed are
     * @return the area; null if the feed has no stops with coordinates
     */
    public static MappingArea ofFeed(String profileId, String name, Collection<? extends ILatLon> stops) {
        if (stops.isEmpty()) {
            return null;
        }
        List<MappingArea> fitting = all().stream()
            .filter(a -> stops.stream().filter(a::contains).count() >= MOST_STOPS * stops.size())
            .sorted(Comparator.comparingDouble(MappingArea::size)).toList();
        return fitting.stream().filter(a -> a.feeds().contains(profileId)).findFirst()
            .or(() -> fitting.stream().findFirst())
            .orElseGet(() -> new MappingArea(freeName(name), around(stops), null, List.of(profileId), ""));
    }

    /** Returns the name, with a number after it if there is an area with that name. */
    public static String freeName(String name) {
        String free = name;
        for (int i = 2; isTaken(free); i++) {
            free = name + " " + i;
        }
        return free;
    }

    static boolean isTaken(String name) {
        return all().stream().anyMatch(a -> a.name().equals(name));
    }

    private static BBox around(Collection<? extends ILatLon> stops) {
        double[] lat = stops.stream().mapToDouble(ILatLon::lat).sorted().toArray();
        double[] lon = stops.stream().mapToDouble(ILatLon::lon).sorted().toArray();
        int cut = (int) (lat.length * OUTLIERS);
        return new BBox(lat[cut], lon[cut], lat[lat.length - 1 - cut], lon[lon.length - 1 - cut]).grow(MARGIN_DEG);
    }

    // ------------------------------------------------------------------ the file

    private static Path file() {
        return Config.getDirs().getUserDataDirectory(false).toPath()
            .resolve("plugins").resolve("pt_assistant").resolve("mapping-areas.json");
    }

    private static List<MappingArea> load() {
        try {
            return read();
        } catch (IOException | RuntimeException e) {
            // there is no such directory in some tests; a file that cannot be read must not stop the plugin
            Logging.warn("Cannot read the settings of the mapping areas: " + e.getMessage());
            return new ArrayList<>();
        }
    }

    private static List<MappingArea> read() throws IOException {
        Path file = file();
        return Files.exists(file) ? fromJson(Files.readString(file, StandardCharsets.UTF_8)) : new ArrayList<>();
    }

    /** Reads the file again: another JOSM may have changed it. One that cannot be read must not be written over. */
    private static List<MappingArea> readForChange() throws IOException {
        try {
            return read();
        } catch (IOException | RuntimeException e) {
            throw new IOException(tr("The file {0} with the settings of all areas cannot be read, so it was left as it is. "
                + "Repair the file, or move it away to start again without areas.", file()), e);
        }
    }

    private static void store(List<MappingArea> changed) throws IOException {
        Path file = file();
        Files.createDirectories(file.getParent());
        // not straight into the file: if that is broken off, all areas are lost
        Path written = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(written, toJson(changed) + "\n", StandardCharsets.UTF_8);
        Files.move(written, file, StandardCopyOption.REPLACE_EXISTING);
        areas = changed;
    }

    static String toJson(List<MappingArea> list) {
        JsonArrayBuilder all = JsonFactories.BUILDER.createArrayBuilder();
        for (MappingArea a : list) {
            JsonArrayBuilder feeds = JsonFactories.BUILDER.createArrayBuilder();
            a.feeds().forEach(feeds::add);
            all.add(JsonFactories.BUILDER.createObjectBuilder().add("name", a.name())
                .add("bounds", JsonFactories.BUILDER.createArrayBuilder().add(a.bounds().minLat()).add(a.bounds().minLon())
                    .add(a.bounds().maxLat()).add(a.bounds().maxLon()))
                .add("stopAreas", a.stopAreas() == null ? "" : a.stopAreas().key())
                .add("feeds", feeds).add("profile", a.profile()));
        }
        StringWriter out = new StringWriter();
        try (JsonWriter writer = JsonFactories.PRETTY_WRITER.createWriter(out)) {
            writer.writeObject(JsonFactories.BUILDER.createObjectBuilder().add("areas", all).build());
        }
        return out.toString().trim();
    }

    static List<MappingArea> fromJson(String json) {
        List<MappingArea> out = new ArrayList<>();
        try (JsonReader reader = JsonFactories.READER.createReader(new StringReader(json))) {
            for (JsonObject a : reader.readObject().getJsonArray("areas").getValuesAs(JsonObject.class)) {
                List<Double> b = a.getJsonArray("bounds").getValuesAs(JsonNumber::doubleValue);
                JsonArray feeds = a.getJsonArray("feeds");
                out.add(new MappingArea(a.getString("name"), new BBox(b.get(0), b.get(1), b.get(2), b.get(3)),
                    StopAreaStyle.fromKey(a.getString("stopAreas", "")),
                    feeds == null ? List.of() : feeds.getValuesAs(JsonString::getString), a.getString("profile", "")));
            }
        }
        return out;
    }
}
