package org.endeavourhealth.messagingapi.framework;

import com.mysql.cj.jdbc.AbandonedConnectionCleanupThread;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import org.endeavourhealth.common.config.ConfigManager;
import org.endeavourhealth.common.config.ConfigManagerException;
import org.endeavourhealth.common.utility.MetricsHelper;
import org.endeavourhealth.core.database.dal.usermanager.caching.CacheManager;
import org.endeavourhealth.core.database.dal.usermanager.caching.OrganisationCache;
import org.endeavourhealth.core.database.rdbms.ConnectionManager;
import org.endeavourhealth.messagingapi.datasteward.DataStewardClient;
import org.endeavourhealth.messagingapi.datasteward.DataStewardConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URL;
import java.security.CodeSource;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Enumeration;

/**
 * Jakarta port of {@code org.endeavourhealth.coreui.framework.StartupConfig} (common/api), plus the
 * DataSteward client set-up used for DPA checks.
 */
public final class StartupConfig implements ServletContextListener {
    private static final Logger LOG = LoggerFactory.getLogger(StartupConfig.class);

    @Override
    public void contextInitialized(ServletContextEvent contextEvent) {
        LOG.trace("Attempt to get config id from context");
        String configId = contextEvent.getServletContext().getInitParameter("app_id");
        if (configId == null || configId.isEmpty()) {
            LOG.warn("Application id (app_id) not set in context file (web.xml), reverting to 'default'");
            configId = "default";
        }

        LOG.trace("Initializing configuration manager for app ID [" + configId + "]");
        try {
            ConfigManager.Initialize(configId);
        } catch (ConfigManagerException e) {
            LOG.error(e.getMessage());
        }
        LOG.trace("Configuration manager initialized");

        //now we've set our app name, we can start our heartbeat reporting to Graphite
        MetricsHelper.startHeartbeat();
        LOG.trace("Heartbeat metric started");

        initialiseDataSteward();
        checkOrganisationCacheOverride();
    }

    /**
     * DPA checks are answered by the vhp-datasteward API. A missing or bad config does not stop the app
     * starting (endpoints that don't need a DPA check keep working), but every DPA check will fail with a
     * clear error until it is fixed.
     */
    private static void initialiseDataSteward() {
        try {
            DataStewardConfig config = DataStewardConfig.fromConfigManager();
            DataStewardClient.initialise(DataStewardClient.create(config));
            LOG.info("DataSteward DPA checks enabled: {}", config);
        } catch (Exception ex) {
            LOG.error("Failed to initialise DataSteward client - DPA checks will fail until the 'datasteward' config is fixed", ex);
        }
    }

    /**
     * The DataSteward DPA check relies on this webapp's OrganisationCache (WEB-INF/classes) shadowing the
     * one in the common core jar. Make it obvious in the log if the container ever loads the jar's copy.
     */
    private static void checkOrganisationCacheOverride() {
        CodeSource source = OrganisationCache.class.getProtectionDomain().getCodeSource();
        URL location = source == null ? null : source.getLocation();
        String where = location == null ? "unknown" : location.toString();
        if (where.endsWith(".jar") || where.contains(".jar!")) {
            LOG.error("OrganisationCache was loaded from {} instead of WEB-INF/classes - DPA checks will NOT use DataSteward", where);
        } else {
            LOG.info("OrganisationCache override active (loaded from {})", where);
        }
    }

    @Override
    public void contextDestroyed(ServletContextEvent contextEvent) {
        LOG.trace("Shutting down...");

        DataStewardClient.shutdown();
        cleanupConnectionManager();
        cleanupJDBCDrivers();
        cleanupCacheService();

        // Cleanup logback last
        cleanupConfigManagerLogback();

        // Only use console from this point
        System.out.println("...Shutdown done.");
    }

    private void cleanupConnectionManager() {
        LOG.trace("Shutting down connection manager...");
        ConnectionManager.shutdown();
        LOG.trace("Connection manager shutdown done...");
    }

    private void cleanupCacheService() {
        LOG.trace("Shutting down cache service...");
        CacheManager.stopScheduler();
        LOG.trace("cache service shutdown done...");
    }

    private void cleanupJDBCDrivers() {
        LOG.trace("Cleaning up JDBC drivers...");

        LOG.info("Calling MySQL AbandonedConnectionCleanupThread shutdown");
        AbandonedConnectionCleanupThread.checkedShutdown();

        ClassLoader cl = Thread.currentThread().getContextClassLoader();

        Enumeration<Driver> drivers = DriverManager.getDrivers();
        while (drivers.hasMoreElements()) {
            Driver driver = drivers.nextElement();

            if (driver.getClass().getClassLoader() == cl) {

                try {
                    LOG.info("Deregistering JDBC driver {}", driver);
                    DriverManager.deregisterDriver(driver);

                } catch (SQLException ex) {
                    LOG.error("Error deregistering JDBC driver {}", driver, ex);
                }

            } else {
                LOG.trace("Not deregistering JDBC driver {} as it does not belong to this webapp's ClassLoader", driver);
            }
        }
    }

    private void cleanupConfigManagerLogback() {
        System.out.println("Cleaning up ConfigManager/Logback...");
        ConfigManager.shutdownLogback();
        System.out.println("ConfigManager/Logback cleanup done.");
    }
}
