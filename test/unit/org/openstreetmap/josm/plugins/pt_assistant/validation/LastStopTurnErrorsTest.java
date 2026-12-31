// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.io.OsmReader;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** The last stop of line 100 is on the other side of the road; the bus goes around the loop past it first. */
@BasicPreferences
@Projection
class LastStopTurnErrorsTest {
    private DataSet ds;
    private Relation route;
    /** From the stop_position to the loop, around it, and back. */
    private List<Way> turn;

    @BeforeEach
    void load() throws Exception {
        try (InputStream in = Files.newInputStream(Path.of("test/data/routing-helper-ultuna-park.osm"))) {
            ds = OsmReader.parseDataSet(in, null);
        }
        route = (Relation) ds.getPrimitiveById(2824111, OsmPrimitiveType.RELATION);
        // a new way, so its id is another one each time it is read
        Way stick = ds.getWays().stream().filter(w -> w.isNew() && w.hasKey("highway")).findFirst().orElseThrow();
        turn = List.of(stick, way(9414133), way(1598941467), stick);
    }

    private Way way(long id) {
        return (Way) ds.getPrimitiveById(id, OsmPrimitiveType.WAY);
    }

    private List<TestError> validate() {
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        test.startTest(NullProgressMonitor.INSTANCE);
        test.visit(route);
        test.endTest();
        return test.getErrors();
    }

    private List<TestError> turnErrors() {
        return validate().stream().filter(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_LAST_STOP_TURN).toList();
    }

    /** The other ways of the route are not loaded, and it is tagged for both versions, as in the data. */
    @Test
    void reportedUntilTheBusHasTurnedAround() {
        for (Way way : turn) {
            assertEquals(1, turnErrors().size(), "before " + way.getUniqueId());
            route.addMember(new RelationMember("", way));
        }
        assertEquals(List.of(), turnErrors());
    }

    @Test
    void theFixAddsTheWaysAndCanBeUndone() {
        route.addMember(new RelationMember("", turn.get(0)));
        List<RelationMember> before = route.getMembers();
        TestError error = turnErrors().get(0);
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        assertTrue(test.isFixable(error));
        Command fix = test.fixError(error);
        fix.executeCommand();
        List<Way> ways = route.getMembers().stream().filter(RelationMember::isWay).map(RelationMember::getWay).toList();
        assertEquals(turn, ways.subList(ways.size() - 4, ways.size()));
        assertEquals(before.size() + 3, route.getMembersCount());
        assertEquals(List.of(), turnErrors());
        fix.undoCommand();
        assertEquals(before, route.getMembers());
    }

    @Test
    void aVersionTwoRouteThatTurnsHasNoOtherErrors() {
        route.setMembers(route.getMembers().stream().filter(m -> !m.getMember().isIncomplete()).toList());
        route.put("public_transport:version", "2");
        route.put("from", "Ultuna Park");
        route.put("to", "Ultuna Park");
        for (Way way : turn) {
            route.addMember(new RelationMember("", way));
        }
        List<Integer> codes = List.of(PTAssistantValidatorTest.ERROR_CODE_SORTING, PTAssistantValidatorTest.ERROR_CODE_PARTIAL_SORTING,
            PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX, PTAssistantValidatorTest.ERROR_CODE_STUB_GAP,
            PTAssistantValidatorTest.ERROR_CODE_STOP_BY_STOP, PTAssistantValidatorTest.ERROR_CODE_END_STOP,
            PTAssistantValidatorTest.ERROR_CODE_END_STOP_WAY, PTAssistantValidatorTest.ERROR_CODE_LAST_STOP_TURN);
        assertEquals(List.of(), validate().stream().filter(e -> codes.contains(e.getCode())).map(TestError::getMessage).toList());
    }

    @Test
    void aVersionOneRouteIsNotChecked() {
        route.remove("public_transport:version");
        assertEquals(List.of(), turnErrors());
    }
}
