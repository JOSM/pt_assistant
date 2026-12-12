// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;

import org.openstreetmap.josm.plugins.PluginHandler;

/**
 * Bridges {@code pt_assistant} to the standalone {@code duckdb-geoparquet} JOSM plugin
 * without requiring a hard compile-time or {@code Plugin-Requires} dependency.
 *
 * <p>When running inside JOSM, locates the loaded {@code duckdb-geoparquet} plugin via
 * {@link PluginHandler} and opens a managed {@link Connection} through its {@code DuckDBService}.
 * In headless unit tests, falls back to {@code DuckDBService} or {@code DuckDBDriver} on the classpath.
 */
public final class DuckDbBridge {

    private static final String PLUGIN_NAME = "duckdb-geoparquet";
    private static final String SERVICE_CLASS =
        "org.openstreetmap.josm.plugins.duckdbgeoparquet.DuckDBService";
    private static final String DRIVER_CLASS = "org.duckdb.DuckDBDriver";

    private DuckDbBridge() {
    }

    /**
     * Returns {@code true} if DuckDB JDBC is available via the {@code duckdb-geoparquet} plugin
     * or directly on the classpath.
     */
    public static boolean isAvailable() {
        if (findPluginClassLoader() != null) {
            return true;
        }
        return canLoad(SERVICE_CLASS, DuckDbBridge.class.getClassLoader())
            || canLoad(DRIVER_CLASS, DuckDbBridge.class.getClassLoader());
    }

    /**
     * Opens a new in-memory DuckDB JDBC connection.
     */
    public static Connection openConnection() throws SQLException {
        ClassLoader pluginCl = findPluginClassLoader();
        if (pluginCl != null) {
            return openViaService(pluginCl);
        }
        ClassLoader localCl = DuckDbBridge.class.getClassLoader();
        if (canLoad(SERVICE_CLASS, localCl)) {
            return openViaService(localCl);
        }
        if (canLoad(DRIVER_CLASS, localCl)) {
            return openViaDriver(localCl);
        }
        throw new SQLException(
            "DuckDB is not available. Please install and enable the 'duckdb-geoparquet' JOSM plugin.");
    }

    private static ClassLoader findPluginClassLoader() {
        try {
            Object plugin = PluginHandler.getPlugin(PLUGIN_NAME);
            if (plugin != null) {
                return plugin.getClass().getClassLoader();
            }
        } catch (Throwable ignored) {
            // PluginHandler may not be initialized in unit tests.
        }
        return null;
    }

    private static boolean canLoad(String className, ClassLoader cl) {
        try {
            Class.forName(className, false, cl);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Connection openViaService(ClassLoader cl) throws SQLException {
        try {
            Class<?> serviceClass = Class.forName(SERVICE_CLASS, true, cl);
            Method getInstance = serviceClass.getMethod("getInstance");
            Object service = getInstance.invoke(null);
            Method openInMemory = serviceClass.getMethod("openInMemory");
            return (Connection) openInMemory.invoke(service);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (cause instanceof SQLException sqlEx) {
                throw sqlEx;
            }
            throw new SQLException("Failed to open DuckDB connection via duckdb-geoparquet plugin", cause);
        }
    }

    private static Connection openViaDriver(ClassLoader cl) throws SQLException {
        try {
            Class<?> driverClass = Class.forName(DRIVER_CLASS, true, cl);
            Driver driver = (Driver) driverClass.getDeclaredConstructor().newInstance();
            Connection conn = driver.connect("jdbc:duckdb:", new Properties());
            if (conn == null) {
                throw new SQLException("DuckDBDriver returned null for jdbc:duckdb:");
            }
            return conn;
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (cause instanceof SQLException sqlEx) {
                throw sqlEx;
            }
            throw new SQLException("Failed to open DuckDB connection via DuckDBDriver", cause);
        }
    }

    /**
     * Opens a connection to a persistent DuckDB database file (created if missing).
     */
    public static Connection openFileConnection(java.nio.file.Path file) throws SQLException {
        ClassLoader cl = findPluginClassLoader();
        if (cl == null && canLoad(SERVICE_CLASS, DuckDbBridge.class.getClassLoader())) {
            cl = DuckDbBridge.class.getClassLoader();
        }
        if (cl != null) {
            try {
                Class<?> serviceClass = Class.forName(SERVICE_CLASS, true, cl);
                Object service = serviceClass.getMethod("getInstance").invoke(null);
                return (Connection) serviceClass.getMethod("openFile", java.nio.file.Path.class)
                    .invoke(service, file);
            } catch (Exception e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                if (cause instanceof SQLException sqlEx) {
                    throw sqlEx;
                }
                throw new SQLException("Failed to open DuckDB file " + file, cause);
            }
        }
        ClassLoader localCl = DuckDbBridge.class.getClassLoader();
        if (canLoad(DRIVER_CLASS, localCl)) {
            try {
                Class<?> driverClass = Class.forName(DRIVER_CLASS, true, localCl);
                Driver driver = (Driver) driverClass.getDeclaredConstructor().newInstance();
                Connection conn = driver.connect("jdbc:duckdb:" + file.toAbsolutePath(), new Properties());
                if (conn != null) {
                    return conn;
                }
            } catch (Exception e) {
                throw new SQLException("Failed to open DuckDB file " + file, e);
            }
        }
        throw new SQLException(
            "DuckDB is not available. Please install and enable the 'duckdb-geoparquet' JOSM plugin.");
    }

    public static String escapeSqlString(String value) {
        return value.replace("'", "''");
    }
}
