// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import java.util.ArrayList;
import java.util.List;

import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;

/**
 * A part of the world and how the mapper maps there. There can be any number of GTFS feeds for it, or none.
 *
 * @param name its name, which no other area has
 * @param bounds where it is
 * @param stopAreas which stop_area relations stops get; null if the mapper was not asked yet
 * @param feeds the ids of the profiles of the GTFS feeds that are used there
 * @param profile the id of the profile for the routes that none of the feeds knows; empty for the generic one
 */
public record MappingArea(String name, BBox bounds, StopAreaStyle stopAreas, List<String> feeds, String profile) {

    /** Copies the list, so that nobody changes it. */
    public MappingArea {
        feeds = List.copyOf(feeds);
        profile = profile == null ? "" : profile;
    }

    /** Returns whether the point is in this area. */
    public boolean contains(ILatLon p) {
        return p.lat() >= bounds.minLat() && p.lat() <= bounds.maxLat()
            && p.lon() >= bounds.minLon() && p.lon() <= bounds.maxLon();
    }

    /** Returns something to compare the sizes of areas by. */
    double size() {
        return (bounds.maxLat() - bounds.minLat()) * (bounds.maxLon() - bounds.minLon());
    }

    /** Returns a copy with this choice of stop_area relations. */
    public MappingArea withStopAreas(StopAreaStyle style) {
        return new MappingArea(name, bounds, style, feeds, profile);
    }

    /** Returns a copy with everything that is different between the other two: the rest stays as it is here. */
    MappingArea withChange(MappingArea before, MappingArea after) {
        List<String> all = new ArrayList<>(feeds);
        all.removeIf(f -> before.feeds.contains(f) && !after.feeds.contains(f));
        after.feeds.stream().filter(f -> !before.feeds.contains(f) && !all.contains(f)).forEach(all::add);
        return new MappingArea(after.name.equals(before.name) ? name : after.name,
            after.bounds.equals(before.bounds) ? bounds : after.bounds,
            after.stopAreas == before.stopAreas ? stopAreas : after.stopAreas, all,
            after.profile.equals(before.profile) ? profile : after.profile);
    }

    /** Returns a copy for which the feed with this profile is used too. */
    public MappingArea withFeed(String profileId) {
        if (feeds.contains(profileId)) {
            return this;
        }
        List<String> all = new ArrayList<>(feeds);
        all.add(profileId);
        return new MappingArea(name, bounds, stopAreas, all, profile);
    }
}
