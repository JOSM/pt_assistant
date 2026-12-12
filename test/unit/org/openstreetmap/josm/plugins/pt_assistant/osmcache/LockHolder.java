// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

/**
 * Stands in for a second JOSM instance in {@link OsmCacheSharingTest}: opens a DuckDB file (which locks it), says
 * "locked", keeps it open for the given number of milliseconds and exits.
 */
public final class LockHolder {

    private LockHolder() {
    }

    public static void main(String[] args) throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        try (Connection c = DriverManager.getConnection("jdbc:duckdb:" + args[0]);
             Statement st = c.createStatement()) {
            st.execute("SELECT count(*) FROM cache_meta");
            System.out.println("locked");
            System.out.flush();
            Thread.sleep(Long.parseLong(args[1]));
        }
    }
}
