// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.gui.tagging.TagEditorModel;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsFeedTags.Style;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.Feed;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.LineMatch;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.Variant;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/** Tests the button that writes the GTFS tags in the relation editor. */
@BasicPreferences
class GtfsAddTagsTest {
    private static final GtfsRoute ROUTE = new GtfsRoute("r1", "448C", "", 3, "");
    private static final GtfsLine LINE = new GtfsLine("448C", "SL", "448C", "", "bus", List.of(ROUTE));
    private static final Variant VARIANT = new Variant(ROUTE,
        new GtfsVariant("r1", List.of("a", "b"), 2, "s1", "B", List.of("t2", "t1")), "B", null);

    private static Map<String, String> after(GtfsFeedTags feedTags, boolean master, Map<String, String> before) {
        LineMatch match = new LineMatch(
            new Feed(null, "feed", "feed.zip", GtfsOperatorProfile.GENERIC.withFeedTags(feedTags), List.of(LINE)), LINE, List.of());
        TagEditorModel model = new TagEditorModel();
        model.initFromTags(before);
        GtfsReferenceLookup.apply(model, GtfsReferenceLookup.tagEdits(model.getTags(), master, match, List.of(VARIANT)));
        assertTrue(GtfsReferenceLookup.tagEdits(model.getTags(), master, match, List.of(VARIANT)).isEmpty());
        return model.getTags();
    }

    @Test
    void aRouteGetsOnlyItsGtfsTags() {
        assertEquals(Map.of("type", "route", "ref", "448C", "gtfs:route_id", "r1", "gtfs:shape_id", "s1"),
            after(GtfsFeedTags.DEFAULT, false, Map.of("type", "route", "ref", "448C", "gtfs:shape_id", "old")));
        // the plain keys go when the feed is behind them
        assertEquals(Map.of("type", "route", "gtfs:route_id:SE-Samtrafiken", "r1", "gtfs:shape_id:SE-Samtrafiken", "s1",
            "gtfs:trip_id:sample:SE-Samtrafiken", "t1"),
            after(new GtfsFeedTags(Style.SUFFIX, "SE-Samtrafiken"), false, Map.of("type", "route", "gtfs:route_id", "r1")));
    }

    @Test
    void aRouteMasterGetsTagsIfTheFeedHasACode() {
        Map<String, String> master = Map.of("type", "route_master");
        assertEquals(master, after(GtfsFeedTags.DEFAULT, true, master));
        assertEquals(Map.of("type", "route_master", "gtfs:feed", "SE-Samtrafiken", "gtfs:route_id", "r1"),
            after(new GtfsFeedTags(Style.FEED_TAG, "SE-Samtrafiken"), true, master));
    }
}
