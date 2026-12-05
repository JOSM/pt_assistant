// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.transportmode;

import java.util.List;
import java.util.stream.Stream;

import com.drew.lang.annotations.NotNull;
import org.openstreetmap.josm.data.osm.IRelation;
import org.openstreetmap.josm.data.osm.IWay;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.WayTraversalDirection;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTIcons;
import org.openstreetmap.josm.tools.I18n;
import org.openstreetmap.josm.tools.ImageProvider;

public class PedestrianTransportMode extends AbstractTransportMode {

    private static final List<String> suitableHighwaysForPedestrians = Stream.concat(
        // This list is ordered from most suitable to least suitable
        Stream.of(
            "pedestrian", "footway", "path", "track", "living_street", "residential",
            "unclassified", "cyclestreet", "service", "cycleway", "bridleway"
        ),
        Stream.of("tertiary", "secondary", "primary", "trunk").flatMap(it -> Stream.of(it, it + "_link"))
    ).toList();

    protected PedestrianTransportMode() {
        // should only be instantiable in `ITransportMode`
        modeOfTransport = "foot";
        additionalTypesForTurnRestriction = new String[]{"foot"};
        turnRestrictionExceptionsFor = new String[]{"foot"};
        oneWayExceptionsFor = new String[]{"foot"};
    }

    @Override
    public boolean canTraverseWay(@NotNull final IWay<?> way, @NotNull final WayTraversalDirection direction) {
        return !way.hasTag("foot", "no")
            && (way.hasTag("highway", suitableHighwaysForPedestrians) || way.hasTag("foot", "yes"))
            && ("no".equals(way.get("foot:backward")) || super.canTraverseWay(way, direction));
    }

    @Override
    public boolean canBeUsedForRelation(@NotNull final IRelation<?> relation) {
        return relation.hasTag("route", "foot", "walking", "hiking") && super.canBeUsedForRelation(relation);
    }

    @Override
    public ImageProvider getIcon() {
        return PTIcons.PEDESTRIAN;
    }

    @Override
    public String getName() {
        return I18n.marktr("pedestrian");
    }
}
