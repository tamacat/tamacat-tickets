/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.authsource;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.tickets.common.LogText;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.user.UserAccount;

/**
 * Sign-in with an LDAP source (T-404), as Redmine's {@code User.try_to_login!} and
 * {@code check_password?}:
 * <ul>
 * <li>a user with {@code auth_source_id}: the password is checked by the source (never the
 * {@code hashed_password} column);</li>
 * <li>an unknown login: each source with on-the-fly registration is asked in turn (a source that
 * fails is logged and skipped); the first that knows the login and password creates the user,
 * active, with its first name, last name and mail. When those do not make a valid user (no mail,
 * mail taken, a required custom field), the registration form is filled in instead.</li>
 * </ul>
 * An LDAP server that cannot be reached is a failed sign-in (Redmine: invalid credentials).
 */
public final class LdapAuthentication {

	private static final Logger LOG = LoggerFactory.getLogger(LdapAuthentication.class);

	/** Creates the user found in a source; ValidationException when the attributes are not valid. */
	@FunctionalInterface
	public interface UserCreator {
		long create(LdapClient.UserAttributes attributes);
	}

	/** The outcome of an unknown login. */
	public sealed interface Onthefly {
		record None() implements Onthefly {
		}

		record Created(long userId) implements Onthefly {
		}

		/** Found and authenticated, but the attributes are not a valid user: the registration form. */
		record Incomplete(LdapClient.UserAttributes attributes, Map<String, String> errors) implements Onthefly {
		}
	}

	private final AuthSourceRepository sources;
	private final UserCreator creator;

	/** @param creator null: no on-the-fly registration (read-only database) */
	public LdapAuthentication(AuthSourceRepository sources, UserCreator creator) {
		this.sources = Objects.requireNonNull(sources, "sources");
		this.creator = creator;
	}

	public AuthSourceRepository sources() {
		return sources;
	}

	/** {@code check_password?} of a user with an auth source. */
	public boolean check(UserAccount user, String password) {
		if (user.authSourceId() == null) {
			return false;
		}
		Optional<AuthSource> source = sources.find(user.authSourceId());
		if (source.isEmpty()) {
			LOG.warn("User '{}' has auth source {}, which does not exist", user.login(), user.authSourceId());
			return false;
		}
		try {
			return LdapClient.authenticate(source.get(), user.login(), password).isPresent();
		} catch (AuthSourceException e) {
			LOG.error("An error occured when authenticating {}: {}", user.login(), e.getMessage());
			return false;
		}
	}

	/** {@code AuthSource.authenticate} for a login no user has. */
	public Onthefly register(String login, String password) {
		if (creator == null) {
			return new Onthefly.None();
		}
		for (AuthSource s : sources.onthefly()) {
			Optional<LdapClient.UserAttributes> attrs;
			try {
				LOG.debug("Authenticating '{}' against '{}'", LogText.of(login), s.name());
				attrs = LdapClient.authenticate(s, login, password);
			} catch (RuntimeException e) {
				LOG.error("Error during authentication: {}", e.getMessage());
				continue;
			}
			if (attrs.isPresent()) {
				try {
					long id = creator.create(attrs.get());
					LOG.info("User '{}' created from external auth source: {} - {}", LogText.of(login), AuthSource.TYPE_LDAP, s.name());
					return new Onthefly.Created(id);
				} catch (ValidationException e) {
					LOG.info("User '{}' found in {} but not valid ({}): the registration form is shown", LogText.of(login), s.name(), e.fieldErrors());
					return new Onthefly.Incomplete(attrs.get(), e.fieldErrors());
				}
			}
		}
		return new Onthefly.None();
	}
}
