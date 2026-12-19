// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteSegment;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTWay;
import org.openstreetmap.josm.spi.preferences.Config;

/** "Repeat last fix" repairs every range with the same first and last way, also several in one relation. */
class SegmentCheckerRepeatFixTest {
    private final DataSet ds = new DataSet();
    private long id = 1;

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @AfterEach
    void clean() {
        SegmentChecker.wrongSegments.clear();
    }

    private Way way() {
        Node a = new Node(id++, 1);
        a.setCoor(new LatLon(51, 4 + id / 1000.0));
        Node b = new Node(id++, 1);
        b.setCoor(new LatLon(51.001, 4 + id / 1000.0));
        ds.addPrimitive(a);
        ds.addPrimitive(b);
        Way w = new Way(id++, 1);
        w.setNodes(List.of(a, b));
        ds.addPrimitive(w);
        return w;
    }

    private PTRouteSegment segment(Relation route, Way... ways) {
        return new PTRouteSegment(null, null, java.util.Arrays.stream(ways)
            .map(w -> new PTWay(new RelationMember("", w))).toList(), route);
    }

    @Test
    void twoRangesOfOneRelationAreBothRepaired() {
        Way a = way();
        Way x = way();
        Way b = way();
        Way c = way();
        Way y = way();
        Way z = way();
        Relation route = new Relation(id++, 1);
        route.put("type", "route");
        for (Way w : List.of(a, x, b, c, a, y, b)) {
            route.addMember(new RelationMember("", w));
        }
        ds.addPrimitive(route);
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        for (PTRouteSegment wrong : List.of(segment(route, a, x, b), segment(route, a, y, b))) {
            TestError error = TestError.builder(test, Severity.WARNING, 3799)
                .message("wrong").primitives(route).build();
            SegmentChecker.wrongSegments.put(error, wrong);
        }

        SegmentChecker.carryOutRepeatLastFix(segment(route, a, z, b));

        assertEquals(List.of(a, z, b, c, a, z, b), route.getMembers().stream().map(RelationMember::getWay).toList());
        assertTrue(SegmentChecker.wrongSegments.isEmpty(), "both errors are done");
        UndoRedoHandler.getInstance().undo(1);
        assertEquals(List.of(a, x, b, c, a, y, b), route.getMembers().stream().map(RelationMember::getWay).toList(),
            "one undo step restores both");
    }
}
