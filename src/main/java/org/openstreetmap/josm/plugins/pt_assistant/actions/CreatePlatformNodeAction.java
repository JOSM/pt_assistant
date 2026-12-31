// License: GPL. For details, see LICENSE file.

package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Dimension;
import java.awt.GridBagLayout;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

import javax.swing.JCheckBox;
import javax.swing.JPanel;
import javax.swing.JScrollPane;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.TagCollection;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.routines.RegexValidator;
import org.openstreetmap.josm.gui.ExtendedDialog;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.conflict.tags.CombinePrimitiveResolverDialog;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.UserCancelException;
import org.openstreetmap.josm.tools.Utils;

/**
 * Sorts the stop positions in a PT route according to the assigned ways
 *
 * @author Polyglot
 *
 */
public class CreatePlatformNodeAction extends JosmAction {

    private JCheckBox transferDetails;

    /**
     * Creates a new PlatformAction
     */
    public CreatePlatformNodeAction() {
        super(tr("Transfer details of stop to platform node"), "icons/transfertags",
            tr("Transfer details of stop to platform node"), null, true);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        JPanel panel = new JPanel(new GridBagLayout());
        transferDetailsDialog transferDialog = new transferDetailsDialog();
        transferDialog.setPreferredSize(new Dimension(500, 300));
        transferDialog.toggleEnable("toggle-transfer-details-dialog");
        transferDialog.setButtonIcons("ok", "cancel");
        transferDetails = new JCheckBox(tr("Remove public_transport=platform from platform WAYS when transferring details to platform NODE."));
        panel.add(transferDetails);
        JScrollPane scrollPanel = new JScrollPane(panel);
        transferDialog.setContent(scrollPanel, true);
        if (transferDialog.toggleCheckState()) {
            action();
        } else {
            ExtendedDialog dialog = transferDialog.showDialog();

            if (dialog.getValue() == 1) {
                addToPreferences();
            }
        }
    }

    private void action() {
        Collection<OsmPrimitive> selection = getLayerManager().getEditDataSet().getSelected();
        Node platformNode = null;
        Node stopPositionNode = null;
        Way platformWay = null;

        for (OsmPrimitive item : selection) {
            if (item.getType() == OsmPrimitiveType.NODE) {
                if (StopUtils.isStopPosition(item)) {
                    stopPositionNode = (Node) item;
                } else {
                    platformNode = (Node) item;
                }
            } else if (item.getType() == OsmPrimitiveType.WAY && item.hasTag("public_transport", "platform")) {
                platformWay = (Way) item;
            }
        }

        if (platformNode == null) {
            return;
        }
        try {
            Command transfer = transferCommand(platformNode, stopPositionNode, platformWay,
                CombinePrimitiveResolverDialog::launchIfNecessary);
            if (transfer != null) {
                UndoRedoHandler.getInstance().add(transfer);
            }
        } catch (UserCancelException ex) {
            Logging.trace(ex); // nothing was changed yet
        }
    }

    /** Lets the mapper choose between the values of a tag, as {@link CombinePrimitiveResolverDialog} does. */
    @FunctionalInterface
    interface TagResolver {
        List<Command> resolve(TagCollection tags, Collection<? extends OsmPrimitive> primitives,
            Collection<? extends OsmPrimitive> targets) throws UserCancelException;
    }

    /**
     * Builds the one command that transfers the details. It changes nothing by itself.
     *
     * @param platformNode the node that gets the details
     * @param stopPosition the stop_position they come from; null if there is none
     * @param platformWay the platform way they come from; null if there is none
     * @param resolver asks which value to keep where both have another one
     * @return the command, or null if there is nothing to change
     * @throws UserCancelException if the mapper cancels that question
     */
    static Command transferCommand(Node platformNode, Node stopPosition, Way platformWay, TagResolver resolver)
        throws UserCancelException {
        Map<String, String> platformTags = new HashMap<>(platformNode.getKeys());
        List<Command> commands = new ArrayList<>();

        if (platformWay != null) {
            if (PTProperties.TRANSFER_PLATFORMWAY_TAG.get()) {
                addTagsOfWay(platformTags, platformWay);
                addTagChange(commands, platformWay, tagsLeftOnWay(platformWay));
            }
            // based on the user's response decide whether to transfer the relations or not
            if (PTProperties.SUBSTITUTE_PLATFORMWAY_RELATION.get()) {
                commands.addAll(updateRelations(platformNode, platformWay));
            }
        }

        if (stopPosition != null && PTProperties.TRANSFER_STOPPOSITION_TAG.get()) {
            platformTags = mergedTags(platformTags, stopPosition.getKeys(), resolver);
            addTagChange(commands, stopPosition, tagsLeftOnStopPosition(stopPosition));
        }
        addTagChange(commands, platformNode, platformTags);
        return commands.isEmpty() ? null
            : new SequenceCommand(tr("Transfer details of stop to platform node"), commands);
    }

    private static void addTagsOfWay(Map<String, String> tagsForNode, Way platformWay) {
        tagsForNode.putAll(platformWay.getKeys());
        if (!PTAssistantPluginPreferences.ADD_MODE_OF_TRANSPORT.get()) {
            tagsForNode.replace("public_transport", "platform");
        } else {
            tagsForNode.remove("public_transport", "platform");
            useStopTags(tagsForNode);
        }

        tagsForNode.remove("amenity", "shelter");
        tagsForNode.remove("shelter_type", "public_transport");
    }

    private static Map<String, String> tagsLeftOnWay(Way platformWay) {
        Map<String, String> tagsForWay = new HashMap<>();
        if (platformWay.hasTag("highway", "platform"))
            tagsForWay.put("highway", "platform");
        if (platformWay.hasTag("railway", "platform"))
            tagsForWay.put("railway", "platform");
        if (platformWay.hasTag("tactile_paving"))
            tagsForWay.put("tactile_paving", platformWay.get("tactile_paving"));
        if (platformWay.hasTag("wheelchair"))
            tagsForWay.put("wheelchair", platformWay.get("wheelchair"));

        // if the user has wants to keep the tag
        if (!PTAssistantPluginPreferences.TRANSFER_DETAILS.get())
            tagsForWay.put("public_transport", "platform");
        return tagsForWay;
    }

    /** Returns the tags that say it is a stop_position, and of which mode; without a mode it is one for buses. */
    private static Map<String, String> tagsLeftOnStopPosition(Node stopPosition) {
        Map<String, String> tags = new HashMap<>(stopPosition.getKeys());
        tags.keySet().retainAll(RouteUtils.PT_MODES);
        if (tags.isEmpty()) {
            tags.put(stopPosition.hasTag("railway", "tram_stop") ? "tram" : "bus", "yes");
        }
        tags.put("public_transport", "stop_position");

        if (PTAssistantPluginPreferences.ADD_MODE_OF_TRANSPORT.get() && useStopTags(tags)) {
            tags.remove("public_transport");
        }
        return tags;
    }

    /**
     * Says with highway=bus_stop and railway=tram_stop that buses and trams stop there, instead of with bus=yes and
     * tram=yes. There are no such tags for the other modes.
     *
     * @return whether there is such a tag now
     */
    private static boolean useStopTags(Map<String, String> tags) {
        boolean bus = !"no".equals(tags.getOrDefault("bus", "no"));
        boolean tram = !"no".equals(tags.getOrDefault("tram", "no"));
        if (bus) {
            tags.remove("bus", "yes");
            tags.put("highway", "bus_stop");
        }
        if (tram) {
            tags.remove("tram", "yes");
            tags.put("railway", "tram_stop");
        }
        return bus || tram;
    }

    /** Returns the tags of the platform with those of the stop_position. Works on copies, so that cancelling is possible. */
    private static Map<String, String> mergedTags(Map<String, String> platform, Map<String, String> stopPosition,
        TagResolver resolver) throws UserCancelException {
        SortedSet<String> refs = new TreeSet<>();
        Node target = new Node(LatLon.ZERO);
        List<OsmPrimitive> copies = new ArrayList<>();
        copies.add(target);
        for (Map<String, String> tags : List.of(stopPosition, platform)) {
            Node copy = new Node(LatLon.ZERO);
            copy.setKeys(detailsOf(tags, refs));
            copies.add(copy);
        }
        target.put("public_transport", "platform");
        target.put("highway", "bus_stop");
        if (!refs.isEmpty()) {
            target.put("route_ref", String.join(";", refs));
        }
        DataSet apart = new DataSet(); // the question and its commands need objects of a data set
        copies.forEach(apart::addPrimitive);
        resolver.resolve(TagCollection.unionOfAllPrimitives(copies), copies, Collections.singleton(target))
            .forEach(Command::executeCommand);
        return target.getKeys();
    }

    /** Adds the command that gives the object these tags instead of its own, if they differ. */
    private static void addTagChange(List<Command> commands, OsmPrimitive primitive, Map<String, String> tags) {
        Map<String, String> change = new HashMap<>(tags);
        primitive.getKeys().forEach((key, value) -> {
            if (!tags.containsKey(key)) {
                change.put(key, null);
            } else if (value.equals(tags.get(key))) {
                change.remove(key);
            }
        });
        if (!change.isEmpty()) {
            commands.add(new ChangePropertyCommand(Collections.singleton(primitive), change));
        }
    }

    /** Returns the tags that go to the platform as they are; the lines in the other ones are added to {@code refs}. */
    private static Map<String, String> detailsOf(Map<String, String> tags, Set<String> refs) {
        Map<String, String> details = new HashMap<>(tags);
        details.keySet().removeAll(Set.of("public_transport", "highway", "source"));
        for (String key : List.of("note", "line", "lines", "route_ref")) {
            String value = details.remove(key);
            if (value != null) {
                refs.addAll(addRefs(value));
            }
        }
        return details;
    }

    private static List<String> addRefs(String value) {
        List<String> refs = new ArrayList<>();
        if (new RegexValidator("\\w+([,;].+)*").isValid(value)) {
            for (String ref : value.split("[,;]")) {
                refs.add(ref.trim());
            }
        }
        return refs;
    }

    private static Map<Relation, List<Integer>> getSavedPositions(Way way) {

        Map<Relation, List<Integer>> savedPositions = new HashMap<>();
        List<Relation> referrers = new ArrayList<>(Utils.filteredCollection(way.getReferrers(), Relation.class));

        for (Relation curr : referrers) {
            for (int j = 0; j < curr.getMembersCount(); j++) {
                if (curr.getMember(j).getUniqueId() == way.getUniqueId()) {
                    if (!savedPositions.containsKey(curr))
                        savedPositions.put(curr, new ArrayList<>());
                    List<Integer> positions = savedPositions.get(curr);
                    positions.add(j - positions.size());
                }
            }
        }
        return savedPositions;
    }

    /** Returns the commands that put the platform node in the place of the way in its relations. */
    private static List<Command> updateRelations(Node platformNode, Way platformWay) {
        Map<Relation, Relation> changingRelation = new HashMap<>();
        Map<Relation, Integer> memberOffset = new HashMap<>();
        List<Relation> referrers = new ArrayList<>(Utils.filteredCollection(platformNode.getReferrers(), Relation.class));

        getSavedPositions(platformWay).forEach((r, positions) -> positions.forEach(i -> {
            Relation c = changingRelation.computeIfAbsent(r, relation -> {
                Relation withoutWay = new Relation(relation);
                withoutWay.removeMembersFor(platformWay);
                return withoutWay;
            });

            if (!memberOffset.containsKey(r))
                memberOffset.put(r, 0);
            int offset = memberOffset.get(r);

            // keep the platformWay in the stop area relation with platform role
            if (StopUtils.isStopArea(r) && offset == 0)
                c.addMember(i + offset++, new RelationMember("platform", platformWay));

            if (referrers.contains(r)) {
                for (int j = 0; j < c.getMembers().size(); j++) {
                    if (platformNode.getUniqueId() == c.getMember(j).getUniqueId()) {
                        c.removeMember(j);
                        c.addMember(j, new RelationMember("platform", platformNode));
                    }
                }
            } else {
                c.addMember(i + offset++, new RelationMember("platform", platformNode));
            }

            memberOffset.put(r, offset);
        }));

        List<Command> commands = new ArrayList<>();
        changingRelation.forEach((oldR, newR) -> commands.add(new ChangeCommand(oldR, newR)));

        return commands;
    }

    @Override
    protected void updateEnabledState() {
        super.updateEnabledState();
        updateEnabledStateOnCurrentSelection();
    }

    @Override
    protected void updateEnabledState(final Collection<? extends OsmPrimitive> selection) {
        setEnabled(selection != null && selection.size() > 1);
    }

    private void addToPreferences() {
        PTAssistantPluginPreferences.TRANSFER_DETAILS.put(this.transferDetails.isSelected());
        action();
    }

    private static class transferDetailsDialog extends ExtendedDialog {

        transferDetailsDialog() {
            super(MainApplication.getMainFrame(), tr("Transferring details to platform NODE."), new String[] {tr("Ok"), tr("Cancel") },
                    true);
        }

        @Override
        protected void buttonAction(int buttonIndex, ActionEvent evt) {
            super.buttonAction(buttonIndex, evt);
        }
    }
}
