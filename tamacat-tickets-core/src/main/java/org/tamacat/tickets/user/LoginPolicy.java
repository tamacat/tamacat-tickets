/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.time.Duration;

import org.tamacat.tickets.config.AppConfig;

/**
 * Sign-in lockout (an extension; Redmine has none, DESIGN.md 5.7): {@code maxFailures}
 * consecutive wrong passwords lock the account for {@code lockDuration}. Independently, a client
 * address with {@code ipMaxFailures} failures within {@code ipWindow} is refused (password
 * spraying over many accounts); 0 turns either off.
 */
public record LoginPolicy(int maxFailures, Duration lockDuration, int ipMaxFailures, Duration ipWindow) {

	public static final LoginPolicy DEFAULT = new LoginPolicy(5, Duration.ofMinutes(15), 20, Duration.ofMinutes(15));

	/**
	 * {@code security.max-login-failures} (5), {@code security.lock-seconds} (900),
	 * {@code security.max-login-failures-per-ip} (20), {@code security.ip-window-seconds} (900).
	 */
	public static LoginPolicy fromConfig(AppConfig config) {
		return new LoginPolicy(config.getInt("security.max-login-failures", DEFAULT.maxFailures()),
				config.getSeconds("security.lock-seconds", DEFAULT.lockDuration()),
				config.getInt("security.max-login-failures-per-ip", DEFAULT.ipMaxFailures()),
				config.getSeconds("security.ip-window-seconds", DEFAULT.ipWindow()));
	}
}
