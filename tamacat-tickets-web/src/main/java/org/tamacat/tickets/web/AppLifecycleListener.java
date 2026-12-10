/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web;

import java.time.Clock;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import jakarta.servlet.SessionCookieConfig;
import jakarta.servlet.annotation.WebListener;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.store.schema.RedmineDatabase;

/**
 * Starts and stops the application: configuration, the Redmine database (schema check, read-only
 * mode, extension tables; {@link RedmineDatabase#open}). Sessions are signed cookies (T-407,
 * {@link org.tamacat.tickets.web.session.SessionTokens}), not the container's HttpSession. Startup fails
 * (the context does not start) when the database is unreachable, its schema is not Redmine 7.0.3
 * (older, or empty) or a migration fails.
 */
@WebListener
public class AppLifecycleListener implements ServletContextListener {

	private static final Logger LOG = LoggerFactory.getLogger(AppLifecycleListener.class);

	/** ServletContext attribute holding the {@link AppContext}. */
	public static final String APP_CONTEXT = AppContext.class.getName();

	@Override
	public void contextInitialized(ServletContextEvent sce) {
		ServletContext sc = sce.getServletContext();
		JdbcDriverCleanup.beforeStart();
		AppConfig config = AppConfig.load();
		configureContainerSessions(sc);
		RedmineDatabase redmine = null;
		try {
			redmine = RedmineDatabase.open(config);
			String implementation = AppLifecycleListener.class.getPackage().getImplementationVersion();
			String version = config.get("app.version",
					implementation != null ? implementation : String.valueOf(System.currentTimeMillis()));
			sc.setAttribute(APP_CONTEXT, new AppContext(config, redmine, Clock.systemUTC(), version));
		} catch (RuntimeException e) {
			if (redmine != null) {
				redmine.close();
			}
			JdbcDriverCleanup.afterStop(AppLifecycleListener.class.getClassLoader());
			LOG.error("Startup failed: {}", e.getMessage());
			throw e;
		}
		LOG.info("tamacat-tickets started (context path '{}', {}, extensions {})", sc.getContextPath(),
				redmine.schemaStatus().mode(), redmine.extensions());
	}

	@Override
	public void contextDestroyed(ServletContextEvent sce) {
		Object ctx = sce.getServletContext().getAttribute(APP_CONTEXT);
		if (ctx instanceof AppContext app) {
			app.close();
		}
		JdbcDriverCleanup.afterStop(AppLifecycleListener.class.getClassLoader());
		LOG.info("tamacat-tickets stopped");
	}

	/**
	 * Sessions are stateless (signed cookies, T-407): the container's HttpSession is not used.
	 * Should something create one anyway, its cookie gets a name of its own and a short lifetime,
	 * and it carries no state of the application.
	 */
	static void configureContainerSessions(ServletContext sc) {
		SessionCookieConfig cookie = sc.getSessionCookieConfig();
		cookie.setName("TTKT_UNUSED_HTTPSESSION");
		cookie.setHttpOnly(true);
		cookie.setSecure(true);
		cookie.setAttribute("SameSite", "Strict");
		sc.setSessionTimeout(1);
	}
}
