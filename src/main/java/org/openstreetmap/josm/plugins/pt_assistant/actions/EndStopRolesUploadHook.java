// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import org.openstreetmap.josm.actions.upload.UploadHook;
import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.APIDataSet;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.data.EndStopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * Gives the first and last stop of the routes that are about to be uploaded the roles for getting on or off only, if
 * the GTFS profile of their operator says so. These routes were changed for another reason, by
 * whatever tool, so no route is uploaded just for its roles.
 */
public final class EndStopRolesUploadHook implements UploadHook {

    @Override
    public boolean checkUpload(APIDataSet apiDataSet) {
        List<OsmPrimitive> changed = new ArrayList<>(apiDataSet.getPrimitivesToAdd());
        changed.addAll(apiDataSet.getPrimitivesToUpdate());
        List<Command> commands = commands(changed, GtfsOperatorProfile.wantsEndStopRoles());
        if (!commands.isEmpty()) {
            int n = commands.size();
            GuiHelper.runInEDTAndWait(() -> {
                UndoRedoHandler.getInstance().add(new SequenceCommand(trn(
                    "Set the roles of the first and last stop of {0} route",
                    "Set the roles of the first and last stop of {0} routes", n, n), commands));
                new Notification(trn(
                    "PT Assistant set the roles of the first and last stop of {0} route that you are uploading.",
                    "PT Assistant set the roles of the first and last stop of {0} routes that you are uploading.",
                    n, n)).show();
            });
        }
        return true;
    }

    /** Returns a command for each PTv2 route that is to have the roles and whose first or last stop has another one. */
    static List<Command> commands(List<OsmPrimitive> primitives, Predicate<Relation> wanted) {
        List<Command> commands = new ArrayList<>();
        for (OsmPrimitive p : primitives) {
            if (p instanceof Relation route && route.isUsable() && RouteUtils.isVersionTwoPTRoute(route)
                    && wanted.test(route)) {
                List<RelationMember> members = EndStopRoles.assign(route.getMembers());
                if (!members.equals(route.getMembers())) {
                    commands.add(new ChangeMembersCommand(route, members));
                }
            }
        }
        return commands;
    }
}
