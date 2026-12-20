// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.nio.file.Path;

/** Gives tests in other packages the test hooks of {@link OsmCacheDb}. */
public final class OsmCacheTestAccess {

    private OsmCacheTestAccess() {
    }

    /** Makes {@link OsmCacheDb} use another database file and forget all session state. */
    public static void useDatabase(Path file) {
        OsmCacheDb.useDatabase(file);
    }
}
