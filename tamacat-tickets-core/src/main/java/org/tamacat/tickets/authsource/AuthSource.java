/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.authsource;

/**
 * A row of {@code auth_sources} ({@code AuthSourceLdap}, the only type Redmine has). The account
 * password is deciphered ({@code database_cipher_key}); null when it cannot be.
 *
 * @param account         the DN to search with, blank for an anonymous search, or a DN with
 *                        {@code $login} to search as the user signing in
 * @param ontheflyRegister unknown logins are looked up here and created as users
 * @param tls             LDAPS ({@code ldap_mode} ldaps_verify_none / ldaps_verify_peer)
 * @param verifyPeer      check the server certificate (only with tls)
 * @param timeout         seconds, null: 20
 */
public record AuthSource(long id, String name, String host, int port, String account, String accountPassword, String baseDn,
		String attrLogin, String attrFirstname, String attrLastname, String attrMail, boolean ontheflyRegister, boolean tls,
		boolean verifyPeer, String filter, Integer timeout) {

	public static final String TYPE_LDAP = "AuthSourceLdap";

	/** Redmine's ldap_mode. */
	public String ldapMode() {
		return tls ? verifyPeer ? "ldaps_verify_peer" : "ldaps_verify_none" : "ldap";
	}

	/** The account searches as the user signing in ({@code $login}): no search for other users. */
	public boolean searchesAsUser() {
		return account != null && account.contains("$login");
	}

	/** {@code searchable?}: users can be looked up (an account of its own and all four attributes). */
	public boolean searchable() {
		return !searchesAsUser() && present(attrLogin) && present(attrFirstname) && present(attrLastname) && present(attrMail);
	}

	/** Seconds the LDAP server is given ({@code with_timeout}: 20 unless positive). */
	public int timeoutSeconds() {
		return timeout != null && timeout > 0 ? timeout : 20;
	}

	static boolean present(String s) {
		return s != null && !s.isBlank();
	}
}
