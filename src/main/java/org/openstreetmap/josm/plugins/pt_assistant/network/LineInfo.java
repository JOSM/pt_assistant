// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.awt.Color;

import org.openstreetmap.josm.data.osm.Relation;

/**
 * Attributes of a line (route_master), as shown on shared segments: public number, colours and identifiers.
 *
 * @param routeMaster the route_master, or null if the routes are grouped without one
 * @param ref the public line number, e.g. "538"
 * @param colour the line colour, or null if not tagged
 * @param textColour the {@code colour:text}, or null
 * @param gtfsRouteId {@code gtfs:route_id}, or null
 * @param operatorRefKey the operator's reference key, e.g. {@code ref:De_Lijn}, or null
 * @param operatorRef its value, or null
 */
public record LineInfo(Relation routeMaster, String ref, String name, String operator, String network, Color colour,
    Color textColour, String gtfsRouteId, String operatorRefKey, String operatorRef) {
}
