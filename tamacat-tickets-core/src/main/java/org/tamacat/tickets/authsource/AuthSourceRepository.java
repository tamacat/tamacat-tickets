/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.authsource;

import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.sql.Database;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Row;
import org.tamacat.tickets.common.RedmineCiphering;

/** {@code auth_sources} (only AuthSourceLdap rows): the account password deciphered with Redmine's key. */
public final class AuthSourceRepository {

	private static final Logger LOG = LoggerFactory.getLogger(AuthSourceRepository.class);

	static final String COLUMNS = "id, name, host, port, account, account_password, base_dn, attr_login, attr_firstname, attr_lastname,"
			+ " attr_mail, onthefly_register, tls, verify_peer, filter, timeout";

	private final Database db;
	private final String cipherKey;

	/** @param cipherKey Redmine's {@code database_cipher_key}, or null */
	public AuthSourceRepository(Database db, String cipherKey) {
		this.db = db;
		this.cipherKey = cipherKey == null || cipherKey.isBlank() ? null : cipherKey;
	}

	public String cipherKey() {
		return cipherKey;
	}

	public List<AuthSource> list() {
		return db.queryList(PreparedSql.of("select " + COLUMNS + " from auth_sources where type = ? order by id", AuthSource.TYPE_LDAP),
				this::map);
	}

	public Optional<AuthSource> find(long id) {
		return db.queryOne(PreparedSql.of("select " + COLUMNS + " from auth_sources where id = ? and type = ?", id, AuthSource.TYPE_LDAP),
				this::map);
	}

	/** The sources that create unknown users ({@code AuthSource.where(:onthefly_register => true)}). */
	public List<AuthSource> onthefly() {
		return list().stream().filter(AuthSource::ontheflyRegister).toList();
	}

	/** Users that sign in with the source ({@code users.exists?}). */
	public long userCount(long id) {
		return db.queryOne(PreparedSql.of("select count(*) from users where auth_source_id = ?", id), r -> r.getLong(1)).orElse(0L);
	}

	AuthSource map(Row r) throws java.sql.SQLException {
		String stored = r.getString("account_password");
		String password = RedmineCiphering.decrypt(cipherKey, stored);
		if (password == null && stored != null) {
			LOG.error("The account password of LDAP '{}' is ciphered and cannot be read: set TTKT_DATABASE_CIPHER_KEY to Redmine's"
					+ " database_cipher_key", r.getString("name"));
		}
		Integer port = r.getNullableInt("port");
		Integer timeout = r.getNullableInt("timeout");
		return new AuthSource(r.getLong("id"), r.getString("name"), r.getString("host"), port == null ? 389 : port, r.getString("account"),
				password, r.getString("base_dn"), r.getString("attr_login"), r.getString("attr_firstname"), r.getString("attr_lastname"),
				r.getString("attr_mail"), r.getBoolean("onthefly_register"), r.getBoolean("tls"), r.getBoolean("verify_peer"),
				r.getString("filter"), timeout);
	}
}
