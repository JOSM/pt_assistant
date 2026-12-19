// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteSegment;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTWay;

/** A correct segment is listed once, also when an end way gets its server id in between. */
class SegmentCheckerCorrectSegmentTest {
    @BeforeEach
    @AfterEach
    void clean() {
        SegmentChecker.reset();
    }

    private static PTRouteSegment segment(Way... ways) {
        return new PTRouteSegment(null, null, java.util.Arrays.stream(ways)
            .map(w -> new PTWay(new RelationMember("", w))).toList(), new Relation());
    }

    @Test
    void anEqualSegmentIsListedOnce() {
        Way first = new Way(100, 1);
        Way last = new Way(101, 1);
        SegmentChecker.addCorrectSegment(segment(first, last));
        SegmentChecker.addCorrectSegment(segment(first, last));
        assertEquals(1, SegmentChecker.getCorrectSegmentCount());
        SegmentChecker.addCorrectSegment(segment(last, first));
        assertEquals(2, SegmentChecker.getCorrectSegmentCount(), "another order is another segment");
    }

    @Test
    void anEqualSegmentIsListedOnceAlsoWhenAnEndWayGetsItsServerIdMeanwhile() {
        Way first = new Way();
        Way last = new Way(101, 1);
        SegmentChecker.addCorrectSegment(segment(first, last));
        // the upload gives the new way its id
        first.setOsmId(555, 1);
        SegmentChecker.addCorrectSegment(segment(first, last));
        assertEquals(1, SegmentChecker.getCorrectSegmentCount());
    }
}
