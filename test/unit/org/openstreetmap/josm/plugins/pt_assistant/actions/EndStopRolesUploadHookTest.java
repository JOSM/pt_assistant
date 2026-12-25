// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.spi.preferences.Config;

class EndStopRolesUploadHookTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private static Relation route(DataSet ds, String version) {
        Relation r = new Relation();
        r.put("type", "route");
        r.put("route", "bus");
        r.put("public_transport:version", version);
        for (int i = 0; i < 3; i++) {
            Node n = new Node(new LatLon(51, 4 + i * 0.01));
            n.put("public_transport", "platform");
            n.put("highway", "bus_stop");
            ds.addPrimitive(n);
            r.addMember(new RelationMember("platform", n));
        }
        ds.addPrimitive(r);
        return r;
    }

    @Test
    void onlyPtv2RoutesWithOtherRolesGetACommand() {
        DataSet ds = new DataSet();
        Relation r = route(ds, "2");
        Relation old = route(ds, "1");
        List<Command> commands = EndStopRolesUploadHook.commands(List.of(r, old, r.getMember(0).getMember()), route -> true);
        assertEquals(1, commands.size());
        assertTrue(EndStopRolesUploadHook.commands(List.of(r, old), route -> false).isEmpty());
        commands.get(0).executeCommand();
        assertEquals(List.of("platform_entry_only", "platform", "platform_exit_only"),
            r.getMembers().stream().map(RelationMember::getRole).toList());
        assertTrue(EndStopRolesUploadHook.commands(List.of(r, old), route -> true).isEmpty());
        commands.get(0).undoCommand();
        assertEquals("platform", r.getMember(0).getRole());
    }
}
