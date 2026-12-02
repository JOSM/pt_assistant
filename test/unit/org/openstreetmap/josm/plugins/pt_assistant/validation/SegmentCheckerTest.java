// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTWay;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWayAssigner;

class SegmentCheckerTest {
    @Test
    void replacesOnlyTheMatchingTraversalOfARepeatedWay() {
        RelationMember repeated = new RelationMember("", new Way());
        RelationMember healthy = new RelationMember("forward", new Way());
        RelationMember broken = new RelationMember("", new Way());
        RelationMember repaired = new RelationMember("", new Way());
        RelationMember trailing = new RelationMember("", new Way());
        Relation route = new Relation();
        route.setMembers(List.of(repeated, healthy, repeated, broken, trailing));

        assertEquals(List.of(repeated, healthy, repeated, repaired, trailing),
                SegmentChecker.getModifiedRelationMembers(route,
                        List.of(new PTWay(repeated), new PTWay(broken)),
                        List.of(new PTWay(repeated), new PTWay(repaired))).orElseThrow());
        assertEquals(List.of(repeated, healthy, repeated, broken, trailing), route.getMembers());
    }

    @Test
    void refusesToReplaceMissingOrAmbiguousSegments() {
        RelationMember repeated = new RelationMember("", new Way());
        RelationMember next = new RelationMember("", new Way());
        Relation route = new Relation();
        route.setMembers(List.of(repeated, next, repeated, next));
        List<PTWay> original = List.of(new PTWay(repeated), new PTWay(next));
        List<PTWay> fix = List.of(new PTWay(repeated));

        assertTrue(SegmentChecker.getModifiedRelationMembers(route, original, fix).isEmpty());
        route.setMembers(List.of(repeated));
        assertTrue(SegmentChecker.getModifiedRelationMembers(route, original, fix).isEmpty());
    }

    @Test
    void testBasics() {
        DataSet ds = TestFiles.importOsmFile(TestFiles.SEGMENT_TEST(), "testLayer");
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();

        Relation route = null;

        for (Relation r: ds.getRelations()) {
            if (RouteUtils.isVersionTwoPTRoute(r)) {
                route = r;
                break;
            }
        }

        SegmentChecker segmentChecker = new SegmentChecker(route, test);
        PTRouteDataManager manager = new PTRouteDataManager(route);
        segmentChecker.setManager(manager);
        segmentChecker.setAssigner(new StopToWayAssigner(manager.getPTWays()));
        segmentChecker.performStopByStopTest();
        //since 33425 storing correct segments only of continuous routes
        test.storeCorrectRouteSegments(route,
                segmentChecker.getManager(), segmentChecker.getAssigner());
        assertEquals(27, SegmentChecker.getCorrectSegmentCount());
        assertEquals(0, segmentChecker.getErrors().size());
    }
}
