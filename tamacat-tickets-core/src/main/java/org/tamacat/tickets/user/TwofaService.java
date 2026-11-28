/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.setting.SettingsRepository;

/**
 * Two-factor authentication of users who set it up in Redmine (T-112): the second step of the
 * sign-in, as Redmine's {@code Redmine::Twofa::Totp#verify!}. Setting it up comes later (P3).
 * <ul>
 * <li>TOTP (RFC 6238: SHA-1, 6 digits, 30 seconds) with the key in {@code users.twofa_totp_key},
 * the current and the previous period accepted (ROTP's {@code drift_behind: 30}), never a period
 * used before ({@code twofa_totp_last_used_at}, which is then updated).</li>
 * <li>or one of the user's backup codes ({@code tokens}, action {@code twofa_backup_code}),
 * deleted once used.</li>
 * <li>a key ciphered by Redmine ({@code aes-256-cbc:data--iv}, {@code database_cipher_key})
 * is read with the same key ({@code database.cipher-key}, env {@code TTKT_DATABASE_CIPHER_KEY}).</li>
 * </ul>
 */
public final class TwofaService {

	private static final Logger LOG = LoggerFactory.getLogger(TwofaService.class);
	private static final int PERIOD = 30;
	private static final int DRIFT_BEHIND = 30;
	private static final Pattern CIPHERED = Pattern.compile("\\Aaes-256-cbc:(.+)\\z", Pattern.DOTALL);

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;
	private final String cipherKey;

	/** @param cipherKey Redmine's {@code database_cipher_key}, or null when Redmine has none */
	public TwofaService(Database db, SettingsRepository settings, Clock clock, String cipherKey) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.cipherKey = cipherKey == null || cipherKey.isBlank() ? null : cipherKey;
	}

	/**
	 * User#must_activate_twofa?: no scheme yet but the {@code twofa} setting requires one (for
	 * everyone, for administrators, or for a group of the user).
	 */
	public boolean mustActivate(UserAccount user) {
		if (user.twofaActive()) {
			return false;
		}
		String twofa = settings.raw("twofa").map(String::strip).orElse("1");
		if (twofa.equals("2")) {
			return true;
		}
		if (twofa.equals("3") && user.admin()) {
			return true;
		}
		return (twofa.equals("1") || twofa.equals("3")) && db.queryOne(PreparedSql.of("select count(*) from groups_users gu join users g"
				+ " on g.id = gu.group_id where gu.user_id = ? and g.twofa_required = ?", user.id(), true), r -> r.getLong(1)).orElse(0L) > 0;
	}

	/** {@code verify!}: a TOTP code, else a backup code. */
	public boolean verify(long userId, String code) {
		return verifyOtp(userId, code) || verifyBackupCode(userId, code);
	}

	/** Redmine::Twofa::Totp#verify_otp! (white space ignored). */
	boolean verifyOtp(long userId, String code) {
		String c = code == null ? "" : code.replaceAll("\\s", "");
		record T(String scheme, String key, Long lastUsed) {
		}
		Optional<T> t = db.queryOne(PreparedSql.of("select twofa_scheme, twofa_totp_key, twofa_totp_last_used_at from users where id = ?",
				userId), r -> new T(r.getString(1), r.getString(2), r.getNullableLong("twofa_totp_last_used_at")));
		if (t.isEmpty() || !"totp".equals(t.get().scheme()) || t.get().key() == null) {
			return false;
		}
		String key = decrypt(t.get().key());
		if (key == null) {
			return false;
		}
		byte[] secret = base32(key);
		long now = clock.instant().getEpochSecond();
		long from = (now - DRIFT_BEHIND) / PERIOD;
		long to = now / PERIOD;
		Long verifiedAt = null;
		for (long tc = from; tc <= to; tc++) {
			if (t.get().lastUsed() != null && tc <= t.get().lastUsed() / PERIOD) {
				continue; // ROTP: only periods after the last used one
			}
			if (MessageDigest.isEqual(otp(secret, tc).getBytes(StandardCharsets.US_ASCII), c.getBytes(StandardCharsets.US_ASCII))) {
				verifiedAt = tc * PERIOD;
			}
		}
		if (verifiedAt == null) {
			return false;
		}
		// @user.update!(twofa_totp_last_used_at: ...): updated_on moves too
		db.update(PreparedSql.of("update users set twofa_totp_last_used_at = ?, updated_on = ? where id = ?", verifiedAt,
				clock.instant().truncatedTo(ChronoUnit.SECONDS), userId));
		return true;
	}

	/** Redmine::Twofa::Base#verify_backup_code! (white space ignored, lower case). */
	boolean verifyBackupCode(long userId, String code) {
		String c = code == null ? "" : code.replaceAll("\\s", "").toLowerCase(Locale.ROOT);
		if (!c.matches("[a-z0-9]+")) {
			return false;
		}
		record Tok(long id, long userId, Instant updatedOn, int status) {
		}
		Optional<Tok> tok = db.queryOne(PreparedSql.of("select t.id, t.user_id, t.updated_on, u.status from tokens t join users u"
				+ " on u.id = t.user_id where t.action = ? and t.`value` = ? order by t.id", "twofa_backup_code", c),
				r -> new Tok(r.getLong(1), r.getLong(2), r.getInstant("updated_on"), r.getInt(4)));
		if (tok.isEmpty()) {
			return false;
		}
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		// Token.find_active_user touches the token of an active user
		if (tok.get().status() == UserAccount.STATUS_ACTIVE
				&& (tok.get().updatedOn() == null || !tok.get().updatedOn().isAfter(now.minusSeconds(60)))) {
			db.update(PreparedSql.of("update tokens set updated_on = ? where id = ?", now, tok.get().id()));
		}
		if (tok.get().userId() != userId) {
			return false;
		}
		db.update(PreparedSql.of("delete from tokens where id = ?", tok.get().id()));
		return tok.get().status() == UserAccount.STATUS_ACTIVE;
	}

	// ---- TOTP and ciphering ---------------------------------------------------------------------

	/** The TOTP code of a Base32 key at a time (tests, tools). */
	public static String totp(String base32Key, long epochSecond) {
		return otp(base32(base32Key), epochSecond / PERIOD);
	}

	/** HOTP (RFC 4226) with SHA-1, 6 digits. */
	static String otp(byte[] secret, long counter) {
		try {
			Mac mac = Mac.getInstance("HmacSHA1");
			mac.init(new SecretKeySpec(secret, "HmacSHA1"));
			byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array());
			int off = h[h.length - 1] & 0x0f;
			int bin = ((h[off] & 0x7f) << 24) | ((h[off + 1] & 0xff) << 16) | ((h[off + 2] & 0xff) << 8) | (h[off + 3] & 0xff);
			return String.format("%06d", bin % 1_000_000);
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Base32 (RFC 4648) as ROTP decodes keys: case-insensitive, padding ignored. */
	static byte[] base32(String s) {
		String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
		String in = s.toUpperCase(Locale.ROOT).replace("=", "").replaceAll("\\s", "");
		ByteBuffer out = ByteBuffer.allocate(in.length() * 5 / 8 + 1);
		int buffer = 0;
		int bits = 0;
		for (char ch : in.toCharArray()) {
			int v = alphabet.indexOf(ch);
			if (v < 0) {
				throw new IllegalArgumentException("not base32");
			}
			buffer = (buffer << 5) | v;
			bits += 5;
			if (bits >= 8) {
				out.put((byte) (buffer >> (bits - 8)));
				bits -= 8;
			}
		}
		byte[] r = new byte[out.position()];
		out.flip();
		out.get(r);
		return r;
	}

	/** Redmine::Ciphering.decrypt_text; null when a ciphered key cannot be read. */
	String decrypt(String text) {
		Matcher m = CIPHERED.matcher(text);
		if (!m.matches()) {
			return text;
		}
		if (cipherKey == null) {
			LOG.error("A two-factor key is ciphered but no database cipher key is configured (TTKT_DATABASE_CIPHER_KEY)");
			return null;
		}
		try {
			String[] parts = m.group(1).split("--");
			byte[] data = Base64.getMimeDecoder().decode(parts[0]);
			byte[] iv = Base64.getMimeDecoder().decode(parts[1]);
			// Digest::SHA256.hexdigest(key)[0..31]: the first 32 hex characters as the key bytes
			String hex = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cipherKey.getBytes(StandardCharsets.UTF_8)));
			byte[] key = hex.substring(0, 32).getBytes(StandardCharsets.US_ASCII);
			Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
			c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
			return new String(c.doFinal(data), StandardCharsets.UTF_8);
		} catch (GeneralSecurityException | RuntimeException e) {
			LOG.error("A two-factor key cannot be deciphered: {}", e.getMessage());
			return null;
		}
	}

	/** Kept for the list of schemes this service knows. */
	public static final List<String> SCHEMES = List.of("totp");
}
