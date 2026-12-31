// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.TestUtils;
import org.openstreetmap.josm.actions.ExpertToggleAction;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.conflict.tags.CombinePrimitiveResolverDialog;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;
import org.openstreetmap.josm.tools.UserCancelException;

/** Unit tests of {@link CreatePlatformNodeAction}. */
@BasicPreferences
@Projection
class CreatePlatformNodeActionTest {
    private final DataSet ds = new DataSet();
    private long id = 1;

    /** Others first get an explanation in a window. */
    @BeforeEach
    void beExpert() {
        ExpertToggleAction.getInstance().setExpert(true);
    }

    @AfterEach
    void resetPreferences() {
        ExpertToggleAction.getInstance().setExpert(false);
        PTAssistantPluginPreferences.ADD_MODE_OF_TRANSPORT.put(null);
    }

    private <T extends OsmPrimitive> T add(T primitive, String tags) {
        primitive.setOsmId(id++, 1);
        primitive.setKeys(TestUtils.newNode(tags).getKeys());
        ds.addPrimitive(primitive);
        return primitive;
    }

    private Node node(String tags) {
        return add(new Node(new LatLon(50, 4 + 0.0001 * id)), tags);
    }

    private static Command transfer(Node platform, Node stop, Way way) throws UserCancelException {
        return CreatePlatformNodeAction.transferCommand(platform, stop, way, CombinePrimitiveResolverDialog::launchIfNecessary);
    }

    @Test
    void movesTheDetailsAndOneUndoBringsAllBack() throws UserCancelException {
        Node stop = node("public_transport=stop_position bus=yes name=Kerk ref=12 line=5;3");
        Node platform = node("route_ref=7");
        Map<String, String> stopTags = stop.getKeys();
        Map<String, String> platformTags = platform.getKeys();

        Command command = transfer(platform, stop, null);
        assertEquals(stopTags, stop.getKeys(), "building the command changes nothing");
        command.executeCommand();

        assertEquals(Map.of("public_transport", "stop_position", "bus", "yes"), stop.getKeys());
        assertEquals(Map.of("public_transport", "platform", "highway", "bus_stop", "bus", "yes", "name", "Kerk",
            "ref", "12", "route_ref", "3;5;7"), platform.getKeys());
        assertTrue(stop.isModified() && platform.isModified());
        assertEquals(2, ds.allPrimitives().size());

        command.undoCommand();
        assertEquals(stopTags, stop.getKeys());
        assertEquals(platformTags, platform.getKeys());
        assertFalse(stop.isModified() || platform.isModified());
    }

    @Test
    void cancellingChangesNothing() {
        Node stop = node("public_transport=stop_position bus=yes name=Kerk");
        Node platform = node("highway=bus_stop name=Church");
        Way way = add(TestUtils.newWay("", node(""), node("")), "public_transport=platform name=Platform");
        Relation route = add(new Relation(), "type=route route=bus");
        route.setMembers(List.of(new RelationMember("platform", way)));
        assertThrows(UserCancelException.class, () -> CreatePlatformNodeAction.transferCommand(platform, stop, way,
            (tags, primitives, targets) -> {
                assertEquals(Set.of("Kerk", "Platform"), tags.getValues("name").stream()
                    .filter(name -> !name.isEmpty()).collect(Collectors.toSet()));
                throw new UserCancelException();
            }));
        assertEquals(Map.of("public_transport", "stop_position", "bus", "yes", "name", "Kerk"), stop.getKeys());
        assertEquals(Map.of("highway", "bus_stop", "name", "Church"), platform.getKeys());
        assertEquals(Map.of("public_transport", "platform", "name", "Platform"), way.getKeys());
        assertEquals(List.of(new RelationMember("platform", way)), route.getMembers());
    }

    @Test
    void aTramStopPositionStaysOneForTrams() throws UserCancelException {
        Node stop = node("public_transport=stop_position tram=yes name=Kerk");
        transfer(node(""), stop, null).executeCommand();
        assertEquals(Map.of("public_transport", "stop_position", "tram", "yes"), stop.getKeys());

        Node plain = node("public_transport=stop_position name=Markt");
        transfer(node(""), plain, null).executeCommand();
        assertEquals(Map.of("public_transport", "stop_position", "bus", "yes"), plain.getKeys());

        PTAssistantPluginPreferences.ADD_MODE_OF_TRANSPORT.put(true);
        Node simple = node("public_transport=stop_position tram=yes name=Kerk");
        transfer(node(""), simple, null).executeCommand();
        assertEquals(Map.of("railway", "tram_stop"), simple.getKeys());

        // there is no tag instead of public_transport=stop_position for the other modes
        Node ferry = node("public_transport=stop_position ferry=yes bus=no name=Pier");
        transfer(node(""), ferry, null).executeCommand();
        assertEquals(Map.of("public_transport", "stop_position", "ferry", "yes", "bus", "no"), ferry.getKeys());
    }

    @Test
    void theNodeTakesThePlaceOfTheWay() throws UserCancelException {
        Node platform = node("");
        Node other = node("highway=bus_stop");
        Way way = add(TestUtils.newWay("", node(""), node("")),
            "public_transport=platform highway=platform name=Kerk wheelchair=yes");
        Relation route = add(new Relation(), "type=route route=bus");
        route.setMembers(List.of(new RelationMember("platform", way), new RelationMember("platform", other),
            new RelationMember("platform", way)));
        Relation area = add(new Relation(), "type=public_transport public_transport=stop_area");
        area.setMembers(List.of(new RelationMember("platform", way)));

        Command command = transfer(platform, null, way);
        command.executeCommand();
        assertEquals("Kerk", platform.get("name"));
        assertEquals(Map.of("public_transport", "platform", "highway", "platform", "wheelchair", "yes"), way.getKeys());
        assertEquals(List.of(platform, other, platform), route.getMembers().stream().map(RelationMember::getMember).toList());
        assertEquals(List.of(way, platform), area.getMembers().stream().map(RelationMember::getMember).toList());

        command.undoCommand();
        assertEquals(List.of(way, other, way), route.getMembers().stream().map(RelationMember::getMember).toList());
        assertFalse(platform.hasKeys());
    }
}
