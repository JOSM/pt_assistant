// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.util.Collection;
import java.util.Objects;
import java.util.Optional;

import com.drew.lang.annotations.NotNull;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.Way;

public final class BoundsUtils {
    private BoundsUtils() {
        // Private constructor to avoid instantiation
    }

    /**
     * Calculates the minimal bounds in which the given ways fit.
     * @param ways the ways that should fit inside the resulting bounds
     * @param paddingFactor the bounds will be padded in each cardinal direction by {@code paddingFactor} times the
     *     width/height of the {@link Bounds} without padding
     * @return the resulting bounds with the requested padding in an Optional.
     *     If the given collection is null or empty, the Optional will be empty.
     */
    public static Optional<Bounds> createBoundsWithPadding(final Collection<Way> ways, final double paddingFactor) {
        return createBoundsWithPadding(Optional.ofNullable(ways).map(it ->
            it.stream().map(Way::getBBox).filter(Objects::nonNull).reduce(null, (a, b) -> {
                if (a == null) {
                    return new BBox(b);
                } else {
                    a.add(b);
                    return a;
                }
            })
        ).orElse(null), paddingFactor);
    }

    /**
     * Converts {@link BBox} to {@link Bounds} and adds padding in each direction
     * @param bbox the bounding box to convert
     * @param paddingFactor this factor is multiplied with the width/height of the bbox and then added
     *     as padding to the edges of the {@link Bounds}.
     * @return the resulting {@link Bounds} with padding
     */
    public static Optional<Bounds> createBoundsWithPadding(final BBox bbox, final double paddingFactor) {
        return Optional.ofNullable(bbox).map(it -> {
            final double xPadding = it.width() * paddingFactor;
            final double yPadding = it.height() * paddingFactor;
            return new Bounds(
                it.getBottomRightLat() - yPadding,
                it.getTopLeftLon() - xPadding,
                it.getTopLeftLat() + yPadding,
                it.getBottomRightLon() + xPadding
            );
        });
    }

    /**
     * Converts the given {@link BBox} to {@link Bounds}
     * @param bbox the bbox to convert
     * @return the bounds equivalent to the passed bbox
     */
    public static Bounds fromBBox(@NotNull final BBox bbox) {
        return new Bounds(bbox.getBottomRightLat(), bbox.getTopLeftLon(), bbox.getTopLeftLat(), bbox.getBottomRightLon());
    }
}
