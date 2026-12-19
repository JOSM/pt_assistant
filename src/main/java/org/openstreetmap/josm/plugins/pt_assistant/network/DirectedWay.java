// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.util.List;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;

/**
 * A way as travelled by a route: its nodes in the direction of travel (for a roundabout only the travelled arc).
 * The nodes are empty when the direction could not be determined (e.g. the way does not connect to its neighbours).
 */
public record DirectedWay(Way way, List<Node> nodes) {

    public DirectedWay {
        nodes = List.copyOf(nodes);
    }

    /** Returns whether the direction of travel is known. */
    public boolean known() {
        return nodes.size() >= 2;
    }

    /** Returns the node where the route enters the way, or null if the direction is unknown. */
    public Node entry() {
        return known() ? nodes.get(0) : null;
    }

    /** Returns the node where the route leaves the way, or null if the direction is unknown. */
    public Node exit() {
        return known() ? nodes.get(nodes.size() - 1) : null;
    }

    /** Returns whether the route travels in the way's own node order. */
    public boolean forward() {
        if (!known()) {
            return true;
        }
        List<Node> own = way.getNodes();
        int a = own.indexOf(nodes.get(0));
        int b = own.indexOf(nodes.get(1));
        if (a < 0 || b < 0) {
            return true;
        }
        return (way.isClosed() && a == own.size() - 2 && b == 0) || b == a + 1;
    }
}
