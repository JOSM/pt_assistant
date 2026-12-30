// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.OffPoint;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;

/**
 * The areas where the mapper said that GPX tracks are imprecise, so that a route that runs beside them there is right.
 * An area is for one track, or for all tracks of a GTFS feed, and goes up to the deviation that the mapper saw.
 */
public final class GpxImpreciseAreas {

    static final String PREF = "pt_assistant.gpx.imprecise_areas";
    /** The areas of older versions: for one track, with one box around all ways and no limit to the deviation. */
    static final String OLD_PREF = "pt_assistant.gpx.false_positive_bboxes";

    /** An older area with a longer side than this is dropped: it hid more than the mapper looked at. */
    private static final double OLD_MAX_SIDE_METRES = 1000;
    /** The points of a stretch are put in areas with sides up to this length, before the margin. */
    private static final double MAX_SIDE_METRES = 500;
    /** The margin around the points: other routes can have their nodes elsewhere on the same roads. */
    private static final double AROUND_METRES = 50;
    /** What is accepted on top of the deviation that was seen. */
    private static final double DEVIATION_MARGIN_METRES = 20;
    private static final double METRES_PER_DEGREE = 111_320;
    private static final String FEED = "feed";
    private static final String TRACK = "track";

    private GpxImpreciseAreas() {
    }

    /**
     * An area where tracks are imprecise.
     *
     * @param wholeFeed whether it is for all tracks of a feed, or for one track
     * @param name the id of the operator profile of the feed, or the name of the track
     * @param box where it is
     * @param metres up to which deviation it counts; infinite if there is no limit
     */
    public record Area(boolean wholeFeed, String name, Bounds box, double metres) {

        /** Returns whether this area says that the track is imprecise at the point. */
        public boolean covers(TrackEntry track, OffPoint point) {
            return name.equals(wholeFeed ? track.feed() : track.name().trim()) && point.metres() <= metres
                && box.contains(point.at());
        }
    }

    /** Returns all areas. */
    public static synchronized List<Area> list() {
        migrate();
        return read();
    }

    /**
     * Adds areas around the points that are off a track.
     *
     * @param track the track
     * @param wholeFeed whether they are for all tracks of the feed of the track, or for this one
     * @param points the points of one stretch, in the order of the route
     */
    public static synchronized void add(TrackEntry track, boolean wholeFeed, List<OffPoint> points) {
        String name = Objects.requireNonNull(wholeFeed ? track.feed() : track.name().trim());
        List<Area> areas = new ArrayList<>(list());
        for (Area area : around(wholeFeed, name, points)) {
            if (!areas.contains(area)) {
                areas.add(area);
            }
        }
        write(areas);
    }

    /** Removes areas. */
    public static synchronized void remove(Collection<Area> areas) {
        List<Area> left = new ArrayList<>(list());
        left.removeAll(areas);
        write(left);
    }

    private static List<Area> around(boolean wholeFeed, String name, List<OffPoint> points) {
        List<Area> areas = new ArrayList<>();
        Bounds box = null;
        double metres = 0;
        for (OffPoint point : points) {
            Bounds larger = box == null ? new Bounds(point.at(), point.at()) : new Bounds(box);
            larger.extend(point.at());
            if (box != null && longestSide(larger) > MAX_SIDE_METRES) {
                areas.add(area(wholeFeed, name, box, metres));
                larger = new Bounds(point.at(), point.at());
                metres = 0;
            }
            box = larger;
            metres = Math.max(metres, point.metres());
        }
        if (box != null) {
            areas.add(area(wholeFeed, name, box, metres));
        }
        return areas;
    }

    private static Area area(boolean wholeFeed, String name, Bounds box, double metres) {
        // as it is read again, so that equal areas are equal
        return parse(toEntry(new Area(wholeFeed, name, grow(box, AROUND_METRES),
            Math.ceil(metres + DEVIATION_MARGIN_METRES))));
    }

    /** Returns the box with this many metres added on each side. */
    public static Bounds grow(Bounds box, double metres) {
        double lat = metres / METRES_PER_DEGREE;
        double lon = lat / Math.max(0.01, Math.cos(Math.toRadians(box.getCenter().lat())));
        return new Bounds(box.getMinLat() - lat, box.getMinLon() - lon, box.getMaxLat() + lat, box.getMaxLon() + lon);
    }

    /** Returns the length of the longest side of the box in metres. */
    public static double longestSide(Bounds box) {
        LatLon corner = box.getMin();
        return Math.max(corner.greatCircleDistance(new LatLon(box.getMaxLat(), box.getMinLon())),
            corner.greatCircleDistance(new LatLon(box.getMinLat(), box.getMaxLon())));
    }

    private static List<Area> read() {
        return Config.getPref().getListOfLists(PREF).stream().map(GpxImpreciseAreas::parse).filter(Objects::nonNull)
            .toList();
    }

    private static void write(List<Area> areas) {
        List<List<String>> entries = new ArrayList<>();
        areas.forEach(area -> entries.add(toEntry(area)));
        Config.getPref().putListOfLists(PREF, entries);
    }

    /** Takes over the areas of older versions once, without the ones that are too large. */
    private static void migrate() {
        List<String> old = Config.getPref().getList(OLD_PREF);
        if (old.isEmpty()) {
            return;
        }
        List<Area> areas = new ArrayList<>(read());
        int before = areas.size();
        for (String entry : old) {
            int bar = entry.lastIndexOf('|');
            // JOSM looks for null in the lists, which those of List.of do not allow
            Area area = bar < 0 ? null : parse(new ArrayList<>(List.of(TRACK, entry.substring(0, bar),
                entry.substring(bar + 1), "")));
            if (area != null && longestSide(area.box()) <= OLD_MAX_SIDE_METRES && !areas.contains(area)) {
                areas.add(area);
            }
        }
        write(areas);
        Config.getPref().putList(OLD_PREF, null);
        Logging.info("pt_assistant: kept {0} of {1} areas where a GPX track is imprecise; the others were too large",
            areas.size() - before, old.size());
    }

    private static List<String> toEntry(Area area) {
        Bounds box = area.box();
        return new ArrayList<>(List.of(area.wholeFeed() ? FEED : TRACK, area.name(),
            String.format(Locale.ROOT, "%.6f,%.6f,%.6f,%.6f", box.getMinLat(), box.getMinLon(), box.getMaxLat(),
                box.getMaxLon()),
            Double.isInfinite(area.metres()) ? "" : String.format(Locale.ROOT, "%.0f", area.metres())));
    }

    private static Area parse(List<String> entry) {
        if (entry.size() != 4) {
            return null;
        }
        String[] box = entry.get(2).split(",");
        if (box.length != 4) {
            return null;
        }
        try {
            return new Area(FEED.equals(entry.get(0)), entry.get(1).trim(),
                new Bounds(Double.parseDouble(box[0]), Double.parseDouble(box[1]), Double.parseDouble(box[2]),
                    Double.parseDouble(box[3])),
                entry.get(3).isEmpty() ? Double.POSITIVE_INFINITY : Double.parseDouble(entry.get(3)));
        } catch (IllegalArgumentException e) {
            Logging.warn(e);
            return null;
        }
    }
}
