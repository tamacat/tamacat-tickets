/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.sql.Types;
import java.util.List;
import java.util.Map;

import org.tamacat.dao.BindValue;
import org.tamacat.sql.Database;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.authsource.AuthSource;
import org.tamacat.tickets.authsource.AuthSourceRepository;
import org.tamacat.tickets.authsource.LdapFilter;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.RedmineCiphering;
import org.tamacat.tickets.common.ValidationException;

/**
 * Redmine's AuthSourcesController (Administration → LDAP authentication, T-404): LDAP sources
 * with the validations of AuthSource / AuthSourceLdap. The account password is ciphered with
 * Redmine's {@code database_cipher_key} as Redmine does, kept when not given (the form sends it
 * only when changed), and never returned.
 */
public final class AuthSourceAdmin {

	/** The attributes of the form ({@code safe_attributes}) besides ldap_mode. */
	private static final List<String> FIELDS = List.of("name", "host", "port", "account", "account_password", "base_dn", "attr_login",
			"attr_firstname", "attr_lastname", "attr_mail", "onthefly_register", "filter", "timeout", "ldap_mode");

	private final Database db;
	private final AuthSourceRepository sources;

	public AuthSourceAdmin(Database db, AuthSourceRepository sources) {
		this.db = db;
		this.sources = sources;
	}

	public AuthSource find(long id) {
		return sources.find(id).orElseThrow(() -> new NotFoundException("auth source " + id));
	}

	public long create(Map<String, ?> params) {
		State s = new State();
		s.port = "389";
		s.ldapMode = "ldap";
		assign(s, new Attrs(params));
		validate(s, null);
		return db.insertAndGetKey(PreparedSql.of("insert into auth_sources (type, name, host, port, account, account_password, base_dn,"
				+ " attr_login, attr_firstname, attr_lastname, attr_mail, onthefly_register, tls, filter, timeout, verify_peer)"
				+ " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", values(s, true)));
	}

	public void update(long id, Map<String, ?> params) {
		AuthSource old = find(id);
		State s = State.of(old);
		assign(s, new Attrs(params));
		validate(s, id);
		Object[] v = values(s, s.passwordChanged);
		if (s.passwordChanged) {
			db.update(PreparedSql.of("update auth_sources set type = ?, name = ?, host = ?, port = ?, account = ?, account_password = ?,"
					+ " base_dn = ?, attr_login = ?, attr_firstname = ?, attr_lastname = ?, attr_mail = ?, onthefly_register = ?, tls = ?,"
					+ " filter = ?, timeout = ?, verify_peer = ? where id = ?", append(v, id)));
		} else {
			Object[] w = new Object[v.length - 1];
			System.arraycopy(v, 0, w, 0, 5);
			System.arraycopy(v, 6, w, 5, v.length - 6);
			db.update(PreparedSql.of("update auth_sources set type = ?, name = ?, host = ?, port = ?, account = ?,"
					+ " base_dn = ?, attr_login = ?, attr_firstname = ?, attr_lastname = ?, attr_mail = ?, onthefly_register = ?, tls = ?,"
					+ " filter = ?, timeout = ?, verify_peer = ? where id = ?", append(w, id)));
		}
	}

	/** Only a source no user signs in with ({@code error_can_not_delete_auth_source}). */
	public void delete(long id) {
		find(id);
		if (sources.userCount(id) > 0) {
			throw new ConflictException("error.authSource.inUse");
		}
		db.update(PreparedSql.of("delete from auth_sources where id = ?", id));
	}

	// ---- parts ----

	private static final class State {
		String name;
		String host;
		String port;
		String account;
		String accountPassword;
		boolean passwordChanged;
		String baseDn;
		String attrLogin;
		String attrFirstname;
		String attrLastname;
		String attrMail;
		boolean onthefly;
		String filter;
		String timeout;
		String ldapMode;

		static State of(AuthSource a) {
			State s = new State();
			s.name = a.name();
			s.host = a.host();
			s.port = String.valueOf(a.port());
			s.account = a.account();
			s.accountPassword = a.accountPassword();
			s.baseDn = a.baseDn();
			s.attrLogin = a.attrLogin();
			s.attrFirstname = a.attrFirstname();
			s.attrLastname = a.attrLastname();
			s.attrMail = a.attrMail();
			s.onthefly = a.ontheflyRegister();
			s.filter = a.filter();
			s.timeout = a.timeout() == null ? null : String.valueOf(a.timeout());
			s.ldapMode = a.ldapMode();
			return s;
		}
	}

	private static void assign(State s, Attrs p) {
		for (String k : FIELDS) {
			if (!p.has(k)) {
				continue;
			}
			String v = p.string(k);
			switch (k) {
				case "name" -> s.name = v;
				case "host" -> s.host = v;
				case "port" -> s.port = v;
				case "account" -> s.account = v;
				case "account_password" -> {
					s.accountPassword = v;
					s.passwordChanged = true;
				}
				case "base_dn" -> s.baseDn = v;
				case "attr_login" -> s.attrLogin = strip(v);
				case "attr_firstname" -> s.attrFirstname = strip(v);
				case "attr_lastname" -> s.attrLastname = strip(v);
				case "attr_mail" -> s.attrMail = strip(v);
				case "onthefly_register" -> s.onthefly = Boolean.TRUE.equals(Attrs.asBool(p.raw(k)));
				case "filter" -> s.filter = v;
				case "timeout" -> s.timeout = v;
				case "ldap_mode" -> s.ldapMode = v;
				default -> {
				}
			}
		}
	}

	private void validate(State s, Long id) {
		ValidationException.Collector c = new ValidationException.Collector();
		if (blank(s.name)) {
			c.add("name", "error.blank");
		} else if (s.name.length() > 60) {
			c.add("name", "error.tooLong");
		} else if (db.queryOne(PreparedSql.of("select id from auth_sources where name = ?" + (id == null ? "" : " and id <> " + id), s.name),
				r -> r.getLong(1)).filter(x -> s.name.equals(nameOf(x))).isPresent()) {
			c.add("name", "error.taken");
		}
		if (blank(s.host)) {
			c.add("host", "error.blank");
		} else if (s.host.length() > 60) {
			c.add("host", "error.tooLong");
		}
		if (blank(s.port)) {
			c.add("port", "error.blank");
		} else if (!s.port.strip().matches("[+-]?\\d+") || port(s) < 1 || port(s) > 65535) {
			c.add("port", "error.notANumber");
		}
		if (blank(s.attrLogin)) {
			c.add("attr_login", "error.blank");
		}
		check(c, "attr_login", s.attrLogin, 30);
		check(c, "attr_firstname", s.attrFirstname, 30);
		check(c, "attr_lastname", s.attrLastname, 30);
		check(c, "attr_mail", s.attrMail, 30);
		check(c, "account", s.account, 255);
		check(c, "account_password", s.accountPassword, 255);
		check(c, "base_dn", s.baseDn, 255);
		if (!blank(s.timeout) && !s.timeout.strip().matches("[+-]?\\d+")) {
			c.add("timeout", "error.notANumber");
		}
		if (!blank(s.filter) && LdapFilter.normalize(s.filter) == null) {
			c.add("filter", "error.invalid");
		}
		c.throwIfAny();
	}

	/** Uniqueness is case sensitive in Redmine; the database collation is not: compare here. */
	private String nameOf(long id) {
		return db.queryOne(PreparedSql.of("select name from auth_sources where id = ?", id), r -> r.getString(1)).orElse(null);
	}

	private static int port(State s) {
		try {
			return Integer.parseInt(s.port.strip().replace("+", ""));
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	private static void check(ValidationException.Collector c, String field, String v, int max) {
		if (v != null && v.length() > max) {
			c.add(field, "error.tooLong");
		}
	}

	private Object[] values(State s, boolean withPassword) {
		boolean tls = "ldaps_verify_none".equals(s.ldapMode) || "ldaps_verify_peer".equals(s.ldapMode);
		boolean verifyPeer = "ldaps_verify_peer".equals(s.ldapMode);
		String password = s.accountPassword == null ? "" : RedmineCiphering.encrypt(sources.cipherKey(), s.accountPassword);
		return new Object[] { AuthSource.TYPE_LDAP, s.name, s.host, port(s), nullable(s.account), withPassword ? password : "", nullable(s.baseDn),
				nullable(s.attrLogin), nullable(s.attrFirstname), nullable(s.attrLastname), nullable(s.attrMail), s.onthefly, tls,
				nullable(s.filter), blank(s.timeout) ? BindValue.ofNull(Types.INTEGER) : Integer.valueOf(s.timeout.strip().replace("+", "")),
				verifyPeer };
	}

	private static Object[] append(Object[] a, Object v) {
		Object[] b = java.util.Arrays.copyOf(a, a.length + 1);
		b[a.length] = v;
		return b;
	}

	private static Object nullable(String s) {
		return s == null ? BindValue.ofNull(Types.VARCHAR) : s;
	}

	private static String strip(String s) {
		return s == null ? null : s.strip();
	}

	private static boolean blank(String s) {
		return s == null || s.isBlank();
	}
}
