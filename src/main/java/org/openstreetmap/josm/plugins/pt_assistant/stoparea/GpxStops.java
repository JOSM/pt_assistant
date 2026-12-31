// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.gpx.GpxConstants;
import org.openstreetmap.josm.data.gpx.GpxData;
import org.openstreetmap.josm.data.gpx.IGpxTrackSegment;
import org.openstreetmap.josm.data.gpx.WayPoint;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.plugins.pt_assistant.utils.TrafficSide;

/**
 * The stops among the waypoints of recordings, such as those that OSMTracker makes when a button is pressed on the bus.
 * Next to the stops there are waypoints for other things: how full the bus is, a photo, a speed limit.
 */
final class GpxStops {

    /** What people call a stop, as the first words of the name of a waypoint. */
    private static final Pattern LABEL = Pattern.compile("^(?:"
        + "(?:bus[ -]?stop|arr[êe]t(?: d[e'’] ?(?:auto)?bus| bus)?|(?:bus)?haltestelle|(?:bus)?halte"
        + "|parada(?: de (?:auto)?b[uú]s| de colectivo)?|paragem(?: de autocarro)?|ponto de [ôo]nibus"
        + "|fermata(?: (?:dell'|del )?(?:auto)?bus)?|przystanek(?: autobusowy)?|(?:автобусная )?остановка"
        + ")(?![\\p{L}\\p{N}])\\s*[:：-]?|(?:stop|arr)\\s*(?:[:：]|$))\\s*(.*)$",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    /** What OSMTracker adds to the name if it is set to do so: how accurate the place is. */
    private static final Pattern ACCURACY = Pattern.compile("\\s*\\(\\d+(?:[.,]\\d+)?\\s*(?:m|ft)\\)$");
    private static final Pattern NO_NAME = Pattern.compile("(?:sans (?:indication|nom)|no name|unnamed|sin nombre|sem nome)",
        Pattern.CASE_INSENSITIVE);
    /** The ends of a trip of the GTFS browser, which are waypoints too. */
    private static final Pattern GTFS_END = Pattern.compile("(?:START|END): .*");
    /** The symbol or the type that some apps give to a waypoint for a stop. */
    private static final Pattern SYMBOL = Pattern.compile(".*(?:bus|tram)[ _-]?stop.*", Pattern.CASE_INSENSITIVE);

    /** Two waypoints with the same name this close to each other are for the same stop. */
    private static final double SAME_NAME_METRES = 30;
    /** Two waypoints of which one has no name are for the same stop if they are this close to each other. */
    private static final double NO_NAME_METRES = 15;
    /** How far from a waypoint a stop is looked for that is mapped already. */
    static final double MAPPED_METRES = 40;
    /** How far from the road a waypoint can be. */
    private static final double ROAD_METRES = 20;
    /** How far from the line of the road the platform is put. */
    static final double BESIDE_METRES = 5;
    /** The direction of travel is that from this far before the waypoint to this far after it. */
    private static final double HEADING_METRES = 15;
    /** How far from the track a waypoint can be to have its direction. */
    private static final double TRACK_METRES = 50;

    /** A direction on the ground, as a vector: of length 1 for the direction of travel, in metres for a piece of road. */
    record Heading(double east, double north) {
        /** Returns how far one gets in this direction with the other vector; less than 0 if that leads back. */
        private double along(Heading other) {
            return east * other.east + north * other.north;
        }
    }

    /**
     * A place where one or more waypoints are.
     *
     * @param at where it is, the middle if there are more
     * @param recorded the name as it was recorded
     * @param name the name that the stop would get; empty if none was recorded
     * @param heading the direction of travel, or null if it is not known
     * @param stop whether it was recorded as a stop
     * @param times how many waypoints it has
     */
    record Place(LatLon at, String recorded, String name, Heading heading, boolean stop, int times) {

        /** Returns whether both are the same, seen from vehicles that go the same way. */
        private boolean isSame(Place other) {
            double limit = !name.isEmpty() && name.equalsIgnoreCase(other.name) ? SAME_NAME_METRES
                : stop && other.stop && (name.isEmpty() || other.name.isEmpty()) ? NO_NAME_METRES : 0;
            // the first test is there because it is quick
            return limit > 0 && Math.abs(at.lat() - other.at.lat()) <= GeometryUtils.latDeltaDegrees(limit)
                && at.greatCircleDistance(other.at) <= limit
                && (heading == null || other.heading == null || heading.along(other.heading) > 0);
        }

        private Place with(Place other) {
            int all = times + other.times;
            LatLon middle = new LatLon((at.lat() * times + other.at.lat() * other.times) / all,
                (at.lon() * times + other.at.lon() * other.times) / all);
            Place named = name.isEmpty() ? other : this;
            return new Place(middle, named.recorded, named.name, heading == null ? other.heading : heading,
                stop || other.stop, all);
        }
    }

    /**
     * A stop that is mapped already.
     *
     * @param stop the platform or stop_position
     * @param metres how far it is from the waypoint
     * @param otherSide whether it is on the side of the road for the other direction
     */
    record Mapped(OsmPrimitive stop, double metres, boolean otherSide) {
    }

    private GpxStops() {
    }

    // ------------------------------------------------------------------ what was recorded

    /** Returns whether there are any waypoints. */
    static boolean hasWaypoints(GpxData data) {
        return !data.getWaypoints().isEmpty();
    }

    /** Returns the places of all the waypoints that have a name, or that are stops, in the order they were recorded. */
    static List<Place> read(Collection<GpxData> recordings) {
        List<Place> places = new ArrayList<>();
        for (GpxData data : recordings) {
            List<List<WayPoint>> track = data.getTracks().stream().flatMap(t -> t.getSegments().stream())
                .map(IGpxTrackSegment::getWayPoints).<List<WayPoint>>map(ArrayList::new).toList();
            for (WayPoint w : data.getWaypoints()) {
                Place place = placeOf(w, track);
                if (place == null) {
                    continue;
                }
                int same = -1;
                for (int i = 0; i < places.size() && same < 0; i++) {
                    same = places.get(i).isSame(place) ? i : -1;
                }
                if (same < 0) {
                    places.add(place);
                } else {
                    places.set(same, places.get(same).with(place));
                }
            }
        }
        return places;
    }

    private static Place placeOf(WayPoint w, List<List<WayPoint>> track) {
        String recorded = Stream.of(GpxConstants.GPX_NAME, GpxConstants.GPX_DESC, GpxConstants.GPX_CMT).map(w::getString)
            .filter(s -> s != null && !s.isBlank()).findFirst().orElse("").strip();
        String name = ACCURACY.matcher(recorded).replaceFirst("");
        boolean stop = Stream.of("sym", "type").map(w::getString).filter(Objects::nonNull)
            .anyMatch(s -> SYMBOL.matcher(s).matches());
        // "arrêt : arrêt" is what one gets when the name was not filled in
        for (Matcher m = LABEL.matcher(name); m.matches(); m = LABEL.matcher(name)) {
            stop = true;
            name = m.group(1).strip();
        }
        if (NO_NAME.matcher(name).matches()) {
            name = "";
        }
        return !w.isLatLonKnown() || (!stop && (name.isEmpty() || GTFS_END.matcher(name).matches())) ? null
            : new Place(w.getCoor(), recorded, name, heading(w, track), stop, 1);
    }

    /** Returns the direction of travel at a waypoint: at the time it was made, or else where the track is closest. */
    static Heading heading(WayPoint w, List<List<WayPoint>> track) {
        List<WayPoint> segment = null;
        int at = -1;
        double best = Double.MAX_VALUE;
        boolean timed = w.hasDate() && track.stream().flatMap(List::stream).anyMatch(WayPoint::hasDate);
        for (List<WayPoint> points : track) {
            for (int i = 0; i < points.size(); i++) {
                WayPoint p = points.get(i);
                if ((timed && !p.hasDate()) || metres(w, p) > TRACK_METRES) {
                    continue;
                }
                double off = timed ? Math.abs(p.getInstant().toEpochMilli() - w.getInstant().toEpochMilli()) : metres(w, p);
                if (off < best) {
                    best = off;
                    segment = points;
                    at = i;
                }
            }
        }
        Heading heading = segment == null ? null : headingAt(segment, at);
        if (timed || heading == null) {
            return heading;
        }
        // without the time it is not known which of two passes it was
        for (List<WayPoint> points : track) {
            for (int i = 0; i < points.size(); i++) {
                if (metres(w, points.get(i)) <= SAME_NAME_METRES) {
                    Heading other = headingAt(points, i);
                    if (other != null && heading.along(other) < 0) {
                        return null;
                    }
                }
            }
        }
        return heading;
    }

    private static Heading headingAt(List<WayPoint> points, int at) {
        int from = at;
        while (from > 0 && metres(points.get(from), points.get(at)) < HEADING_METRES) {
            from--;
        }
        int to = at;
        while (to < points.size() - 1 && metres(points.get(to), points.get(at)) < HEADING_METRES) {
            to++;
        }
        double[] v = GeometryUtils.eastNorthMetres(points.get(from), points.get(to));
        double length = Math.hypot(v[0], v[1]);
        // hardly any distance: the vehicle stood still, or it turned back
        return length < HEADING_METRES / 2 ? null : new Heading(v[0] / length, v[1] / length);
    }

    private static double metres(WayPoint a, WayPoint b) {
        double[] v = GeometryUtils.eastNorthMetres(a, b);
        return Math.hypot(v[0], v[1]);
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1];
    }

    // ------------------------------------------------------------------ what is mapped

    /** Returns the closest stop that is mapped near the place, on the right side of the road if there is one; or null. */
    static Mapped mapped(DataSet ds, Place place) {
        return ds.searchPrimitives(GeometryUtils.bboxAround(place.at(), MAPPED_METRES)).stream()
            .filter(p -> p.isUsable() && StopRoles.kindOf(new RelationMember("", p)) != null)
            .map(p -> mapped(p, place)).filter(m -> m != null && m.metres() <= MAPPED_METRES)
            .min(Comparator.comparing(Mapped::otherSide).thenComparingDouble(Mapped::metres)).orElse(null);
    }

    private static Mapped mapped(OsmPrimitive p, Place place) {
        LatLon center = GeometryUtils.primitiveCenter(p);
        if (center == null) {
            return null;
        }
        double metres = p instanceof Way w && !w.hasIncompleteNodes() ? StopWayFinder.distanceMetres(place.at(), w)
            : center.greatCircleDistance(place.at());
        boolean otherSide = place.heading() != null
            && TrafficSide.of(place.at(), moved(place.at(), place.heading().east(), place.heading().north()), center,
                TrafficSide.isRightHand(place.at())) < 0;
        return new Mapped(p, metres, otherSide);
    }

    /**
     * Returns where the platform goes. The waypoint was made in the vehicle, so on the road: the platform goes beside
     * it, on the side where one gets on. If the direction of travel is not known it stays where the waypoint is.
     */
    static LatLon platformPlace(DataSet ds, Place place) {
        Heading h = place.heading();
        LatLon at = place.at();
        if (h == null) {
            return at;
        }
        int side = TrafficSide.isRightHand(at) ? 1 : -1;
        double[] line = nearestLine(ds, at, h);
        if (line != null) {
            // how far the waypoint is from the road, to the side where one gets on
            double beside = -side * (line[0] * h.north() - line[1] * h.east());
            double out = beside >= BESIDE_METRES ? 0 : BESIDE_METRES - beside;
            return moved(at, side * h.north() * out, -side * h.east() * out);
        }
        return moved(at, side * h.north() * BESIDE_METRES, -side * h.east() * BESIDE_METRES);
    }

    private static LatLon moved(LatLon at, double east, double north) {
        return new LatLon(at.lat() + GeometryUtils.latDeltaDegrees(north), at.lon() + GeometryUtils.lonDeltaDegrees(east, at.lat()));
    }

    /** Returns the vector in metres from the waypoint to the closest road that goes the same way, or null. */
    private static double[] nearestLine(DataSet ds, LatLon at, Heading heading) {
        double[] best = null;
        for (Way w : ds.searchWays(GeometryUtils.bboxAround(at, ROAD_METRES))) {
            if (!w.isUsable() || w.hasIncompleteNodes() || !StopWayFinder.isWaySuitableForMode("bus", w)) {
                continue;
            }
            for (int i = 0; i + 1 < w.getNodesCount(); i++) {
                double[] a = GeometryUtils.eastNorthMetres(at, w.getNode(i));
                double[] b = GeometryUtils.eastNorthMetres(at, w.getNode(i + 1));
                double[] d = {b[0] - a[0], b[1] - a[1]};
                double length = Math.hypot(d[0], d[1]);
                if (length == 0 || Math.abs(heading.along(new Heading(d[0], d[1]))) < 0.7 * length) {
                    continue;
                }
                double t = Math.max(0, Math.min(1, -dot(a, d) / (length * length)));
                double[] to = {a[0] + t * d[0], a[1] + t * d[1]};
                if (Math.hypot(to[0], to[1]) <= ROAD_METRES
                        && (best == null || Math.hypot(to[0], to[1]) < Math.hypot(best[0], best[1]))) {
                    best = to;
                }
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ the new stops

    /**
     * Returns the command that adds the stops, with the tags that the settings for the area ask for.
     *
     * @param ds the data to add them to
     * @param stops the places, with the name that the stop gets
     * @param added gets the new nodes
     * @return the command, not executed; null if there is nothing to add
     */
    static Command command(DataSet ds, List<Place> stops, List<OsmPrimitive> added) {
        List<Command> commands = new ArrayList<>();
        try {
            for (Place place : stops) {
                Node node = new Node(platformPlace(ds, place));
                Command add = new AddCommand(ds, node);
                add.executeCommand();
                commands.add(add);
                added.add(node);
                StopForm form = StopForm.of(List.of(node));
                Map<String, String> tags = new LinkedHashMap<>(form.values().tags());
                if (!place.name().isBlank()) {
                    tags.put("name", place.name().strip());
                }
                Command tag = form.command(new StopForm.Values(tags, form.values().modes(), false, false));
                tag.executeCommand();
                commands.add(tag);
            }
        } finally {
            List<Command> done = new ArrayList<>(commands);
            Collections.reverse(done);
            done.forEach(Command::undoCommand);
        }
        return commands.isEmpty() ? null : new SequenceCommand(ds, trn("Add {0} stop from a GPX recording",
            "Add {0} stops from GPX recordings", stops.size(), stops.size()), commands, false);
    }

    /** Returns how to write a distance. */
    static String metres(double metres) {
        return String.format(Locale.ROOT, "%.0f m", metres);
    }
}
