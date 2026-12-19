// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.util.List;

import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;

/**
 * Which members of a public transport route are the itinerary (the ways it drives over), and where they go in the
 * member list: after all the stops and platforms, whatever those are mapped as. Some platforms are mapped as ways;
 * they are stops, not itinerary.
 */
public final class RouteMembers {

    private RouteMembers() {
    }

    /** Returns whether the member is a stop or a platform: by its role, its tags, or both. */
    public static boolean isStopOrPlatform(RelationMember member) {
        if (member == null) {
            return false;
        }
        return member.hasRole("platform", "platform_entry_only", "platform_exit_only", "stop", "stop_entry_only",
            "stop_exit_only") || PTStop.isPTStop(member);
    }

    /** Returns whether the member is a way of the itinerary: a way that is no stop or platform. */
    public static boolean isItineraryWay(RelationMember member) {
        if (member == null || !member.isWay()) {
            return false;
        }
        return !isStopOrPlatform(member) && RouteUtils.isPTWay(member);
    }

    /** Returns the index after the last stop or platform of the members, 0 if there is none. */
    public static int indexAfterStops(List<RelationMember> members) {
        int after = 0;
        for (int i = 0; i < members.size(); i++) {
            if (isStopOrPlatform(members.get(i))) {
                after = i + 1;
            }
        }
        return after;
    }

    /** Returns the index of the first way of the itinerary, or -1. */
    public static int firstItineraryWay(List<RelationMember> members) {
        for (int i = 0; i < members.size(); i++) {
            if (isItineraryWay(members.get(i))) {
                return i;
            }
        }
        return -1;
    }

    /** Returns the index of the last way of the itinerary, or -1. */
    public static int lastItineraryWay(List<RelationMember> members) {
        for (int i = members.size() - 1; i >= 0; i--) {
            if (isItineraryWay(members.get(i))) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Returns the index at which a way of the itinerary is to be put in the members.
     *
     * @param wanted where a way of the itinerary is to be put
     * @return that index, but not before the end of the stops and platforms: itinerary ways come after all of them
     */
    public static int itineraryInsertionIndex(List<RelationMember> members, int wanted) {
        return Math.max(wanted, indexAfterStops(members));
    }
}
