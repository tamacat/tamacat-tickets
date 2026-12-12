/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.authsource;

import org.tamacat.tickets.common.LogText;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.Optional;

import javax.naming.AuthenticationException;
import javax.naming.CommunicationException;
import javax.naming.Context;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.ServiceUnavailableException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.InitialDirContext;
import javax.naming.directory.SearchControls;
import javax.naming.directory.SearchResult;
import javax.naming.ldap.Rdn;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Redmine's AuthSourceLdap with the JDK's JNDI (no library): find the user's DN with the
 * source's account (or as the user, {@code $login}), then bind as that DN with the password.
 * <p>
 * As Redmine: a blank login or password never signs in (an LDAP simple bind with an empty password
 * is an anonymous bind and would succeed); the login is escaped in the filter and in the DN; no
 * referrals are followed; network failures and timeouts are {@link AuthSourceException}, a wrong
 * password or a refused search is no user.
 */
public final class LdapClient {

	private static final Logger LOG = LoggerFactory.getLogger(LdapClient.class);

	/** The user's attributes for on-the-fly creation (only those configured; null otherwise). */
	public record UserAttributes(String login, String firstname, String lastname, String mail, long authSourceId) {
	}

	private LdapClient() {
	}

	/** {@code authenticate}: the attributes when the password is right (empty: unknown user or wrong password). */
	public static Optional<UserAttributes> authenticate(AuthSource s, String login, String password) {
		if (login == null || login.isBlank() || password == null || password.isEmpty()) {
			return Optional.empty();
		}
		try {
			Found found = findUser(s, login, password);
			if (found == null) {
				LOG.debug("LDAP {}: no entry for '{}'", s.name(), LogText.of(login));
				return Optional.empty();
			}
			if (!bind(s, found.dn(), password)) {
				return Optional.empty();
			}
			LOG.debug("Authentication successful for '{}' with LDAP {}", LogText.of(login), s.name());
			return Optional.of(found.attributes());
		} catch (NamingException e) {
			throw network(s, e);
		}
	}

	/**
	 * {@code test_connection}: connects with the account; a plain account (not {@code $login})
	 * with a password must also bind. Throws AuthSourceException with the reason.
	 */
	public static void testConnection(AuthSource s) {
		try {
			boolean asUser = s.searchesAsUser();
			close(new InitialDirContext(env(s, null, null)));
			if (AuthSource.present(s.account()) && !asUser && AuthSource.present(s.accountPassword())
					&& !bind(s, s.account(), s.accountPassword())) {
				throw new AuthSourceException("error.authSource.bindCredentials");
			}
		} catch (NamingException e) {
			throw network(s, e);
		}
	}

	/** {@code search}: up to 10 users whose login starts with {@code q} (searchable sources only). */
	public static List<UserAttributes> search(AuthSource s, String q) {
		String query = q == null ? "" : q.strip();
		if (!s.searchable() || query.isEmpty()) {
			return List.of();
		}
		List<UserAttributes> out = new ArrayList<>();
		InitialDirContext ctx = null;
		try {
			ctx = new InitialDirContext(env(s, s.account(), s.accountPassword()));
			SearchControls c = controls(s, new String[] { s.attrLogin(), s.attrFirstname(), s.attrLastname(), s.attrMail() });
			c.setCountLimit(10);
			NamingEnumeration<SearchResult> r = ctx.search(nullToEmpty(s.baseDn()), filter(s, "(" + s.attrLogin() + "={0}*)"),
					new Object[] { query }, c);
			try {
				while (r.hasMore()) {
					SearchResult e = r.next();
					Attributes a = e.getAttributes();
					out.add(new UserAttributes(value(a, s.attrLogin()), value(a, s.attrFirstname()), value(a, s.attrLastname()),
							value(a, s.attrMail()), s.id()));
				}
			} catch (javax.naming.SizeLimitExceededException e) {
				// 10 found
			}
		} catch (NamingException e) {
			throw network(s, e);
		} finally {
			close(ctx);
		}
		return out;
	}

	private record Found(String dn, UserAttributes attributes) {
	}

	/** {@code get_user_dn}: the last entry found (as Redmine), or null. */
	private static Found findUser(AuthSource s, String login, String password) throws NamingException {
		InitialDirContext ctx;
		try {
			ctx = s.searchesAsUser()
					? new InitialDirContext(env(s, s.account().replaceFirst("\\$login", java.util.regex.Matcher.quoteReplacement(Rdn.escapeValue(login))),
							password))
					: new InitialDirContext(env(s, s.account(), s.accountPassword()));
		} catch (AuthenticationException e) {
			// the account (or the user, $login) cannot bind: Net::LDAP#search returns nothing
			LOG.warn("LDAP {}: bind for the search failed: {}", s.name(), e.getMessage());
			return null;
		}
		try {
			String[] attrs = s.ontheflyRegister() ? present(s.attrFirstname(), s.attrLastname(), s.attrMail()) : new String[0];
			NamingEnumeration<SearchResult> r = ctx.search(nullToEmpty(s.baseDn()), filter(s, "(" + s.attrLogin() + "={0})"),
					new Object[] { login }, controls(s, attrs));
			Found found = null;
			int n = 0;
			while (r.hasMore()) {
				SearchResult e = r.next();
				n++;
				Attributes a = e.getAttributes();
				found = new Found(e.getNameInNamespace(), s.ontheflyRegister()
						? new UserAttributes(login, value(a, s.attrFirstname()), value(a, s.attrLastname()), value(a, s.attrMail()), s.id())
						: new UserAttributes(login, null, null, null, s.id()));
			}
			if (n > 1) {
				LOG.warn("LDAP {}: {} entries for '{}'; the last one is used (as Redmine)", s.name(), n, LogText.of(login));
			}
			return found;
		} catch (NamingException e) {
			if (isNetwork(e)) {
				throw e;
			}
			LOG.warn("LDAP {}: search for '{}' failed: {}", s.name(), LogText.of(login), LogText.of(e.getMessage()));
			return null;
		} finally {
			close(ctx);
		}
	}

	/** {@code authenticate_dn}: true when the DN binds with the password. */
	private static boolean bind(AuthSource s, String dn, String password) throws NamingException {
		if (dn == null || dn.isBlank() || password == null || password.isEmpty()) {
			return false;
		}
		try {
			close(new InitialDirContext(env(s, dn, password)));
			return true;
		} catch (NamingException e) {
			if (isNetwork(e)) {
				throw e;
			}
			LOG.debug("LDAP {}: bind as {} failed: {}", s.name(), dn, e.getMessage());
			return false;
		}
	}

	/** (&(objectClass=*) filter item): the source's filter checked when it was saved. */
	private static String filter(AuthSource s, String item) {
		String extra = LdapFilter.normalize(s.filter());
		return "(&(objectClass=*)" + (extra == null ? "" : extra) + item + ")";
	}

	private static SearchControls controls(AuthSource s, String[] attrs) {
		SearchControls c = new SearchControls();
		c.setSearchScope(SearchControls.SUBTREE_SCOPE);
		c.setReturningAttributes(attrs);
		c.setTimeLimit(s.timeoutSeconds() * 1000);
		return c;
	}

	private static Hashtable<String, Object> env(AuthSource s, String principal, String credentials) {
		Hashtable<String, Object> env = new Hashtable<>();
		env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
		String host = s.host().strip();
		if (host.indexOf(':') >= 0 && !host.startsWith("[")) {
			host = "[" + host + "]";
		}
		env.put(Context.PROVIDER_URL, (s.tls() ? "ldaps://" : "ldap://") + host + ":" + s.port());
		if (s.tls() && !s.verifyPeer()) {
			env.put("java.naming.ldap.factory.socket", TrustAllSocketFactory.class.getName());
		}
		if (AuthSource.present(principal) || (credentials != null && !credentials.isEmpty())) {
			env.put(Context.SECURITY_AUTHENTICATION, "simple");
			env.put(Context.SECURITY_PRINCIPAL, nullToEmpty(principal));
			env.put(Context.SECURITY_CREDENTIALS, nullToEmpty(credentials));
		} else {
			env.put(Context.SECURITY_AUTHENTICATION, "none");
		}
		env.put(Context.REFERRAL, "ignore");
		String ms = String.valueOf(s.timeoutSeconds() * 1000L);
		env.put("com.sun.jndi.ldap.connect.timeout", ms);
		env.put("com.sun.jndi.ldap.read.timeout", ms);
		env.put("com.sun.jndi.ldap.connect.pool", "false");
		return env;
	}

	private static boolean isNetwork(NamingException e) {
		return e instanceof CommunicationException || e instanceof ServiceUnavailableException
				|| (e.getMessage() != null && e.getMessage().contains("timed out"));
	}

	private static AuthSourceException network(AuthSource s, NamingException e) {
		if (isNetwork(e)) {
			Throwable root = e.getRootCause() != null ? e.getRootCause() : e;
			return new AuthSourceException("LDAP: " + (root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage()), e);
		}
		return new AuthSourceException("LDAP: " + e.getMessage(), e);
	}

	private static String[] present(String... attrs) {
		return java.util.Arrays.stream(attrs).filter(AuthSource::present).toArray(String[]::new);
	}

	/** {@code get_attr}: the first value as UTF-8 text; null without the attribute name. */
	private static String value(Attributes a, String name) throws NamingException {
		if (!AuthSource.present(name)) {
			return null;
		}
		Attribute attr = a.get(name);
		Object v = attr == null ? null : attr.get();
		if (v instanceof byte[] b) {
			return new String(b, StandardCharsets.UTF_8);
		}
		return v == null ? "" : v.toString();
	}

	private static String nullToEmpty(String s) {
		return s == null ? "" : s;
	}

	private static void close(InitialDirContext ctx) {
		if (ctx != null) {
			try {
				ctx.close();
			} catch (NamingException e) {
				// closing
			}
		}
	}
}
