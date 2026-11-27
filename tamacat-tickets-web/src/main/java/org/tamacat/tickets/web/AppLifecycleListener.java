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
 * mode, extension tables; {@link RedmineDatabase#open}) and the session cookie. Startup fails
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
		configureSessionCookie(sc, config);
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
	 * Session cookie {@code TTKTSESSION} (DESIGN.md 1.5, 5.7): HttpOnly, SameSite=Lax (a link in a
	 * notification mail opens with the session; state changes need the CSRF token), Secure unless
	 * {@code session.cookie-secure=false} (plain-HTTP development only). It is not Redmine's
	 * session: each application signs in on its own (DESIGN.md 4.6).
	 */
	static void configureSessionCookie(ServletContext sc, AppConfig config) {
		SessionCookieConfig cookie = sc.getSessionCookieConfig();
		cookie.setName("TTKTSESSION");
		cookie.setHttpOnly(true);
		cookie.setSecure(config.getBoolean("session.cookie-secure", true));
		cookie.setAttribute("SameSite", "Lax");
		sc.setSessionTimeout(config.getInt("session.timeout-minutes", 30));
	}
}
