/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.ArrayList;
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
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.setting.SettingsRepository;

/**
 * Two-factor authentication (T-112, T-305): the second step of the sign-in, as Redmine's
 * {@code Redmine::Twofa::Totp#verify!}, and setting it up, removing it and the backup codes, as
 * Redmine's {@code TwofaController} and {@code TwofaBackupCodesController} (each with the same
 * security notification mail).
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
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final String BACKUP_CODE = "twofa_backup_code";
	/** Redmine::Twofa::Base#init_backup_codes! makes 10 */
	private static final int BACKUP_CODES = 10;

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

	/** {@code Setting.twofa?}: two-factor authentication is not disabled ({@code twofa} is not 0). */
	public boolean enabled() {
		String v = settings.raw("twofa").map(String::strip).orElse("1");
		return INT_PREFIX.matcher(v).lookingAt() && Long.parseLong(digits(v)) > 0;
	}

	private static final Pattern INT_PREFIX = Pattern.compile("\\A[+-]?\\d+");

	private static String digits(String v) {
		Matcher m = INT_PREFIX.matcher(v);
		return m.lookingAt() ? m.group() : "0";
	}

	/** {@code verify!}: a TOTP code, else a backup code (signing in: no current user yet). */
	public boolean verify(long userId, String code) {
		return verify(userId, code, null, null);
	}

	/**
	 * {@code verify!}: a TOTP code, else a backup code; a backup code used sends the security
	 * notification ({@code senderId} is Redmine's {@code User.current}, null when signing in).
	 */
	public boolean verify(long userId, String code, Long senderId, String remoteIp) {
		return verifyOtp(userId, code) || verifyBackupCode(userId, code, senderId, remoteIp);
	}

	// ---- setting it up (TwofaController) --------------------------------------------------------

	/** The key and the {@code otpauth://} URI to show (the QR code) while setting it up. */
	public record Pairing(String key, String uri) {
	}

	/**
	 * {@code activate_init}: a new TOTP key for a user without two-factor authentication
	 * ({@code Totp#init_pairing!}); empty when the user has it already ({@code twofa_already_setup}).
	 */
	public Optional<Pairing> initPairing(long userId) {
		return db.inTransaction(tx -> {
			Optional<Row> u = row(tx, userId);
			if (u.isEmpty() || u.get().scheme() != null) {
				return Optional.<Pairing>empty();
			}
			String key = randomBase32();
			tx.update(PreparedSql.of("update users set twofa_totp_key = ?, updated_on = ? where id = ?", encrypt(key), now(), userId));
			return Optional.of(new Pairing(key, provisioningUri(key, u.get().login())));
		});
	}

	/** {@code activate_confirm}: the pairing being set up (the key made by {@link #initPairing}). */
	public Optional<Pairing> pairing(long userId) {
		Optional<Row> u = row(db, userId);
		if (u.isEmpty() || u.get().scheme() != null || u.get().key() == null) {
			return Optional.empty();
		}
		String key = decrypt(u.get().key());
		return key == null ? Optional.empty() : Optional.of(new Pairing(key, provisioningUri(key, u.get().login())));
	}

	/**
	 * {@code activate} ({@code Base#confirm_pairing!}): a TOTP code (not a backup code) of the new
	 * key turns it on; the user's sign-in tokens go (as Redmine's {@code destroy_tokens}).
	 */
	public boolean confirmPairing(long userId, String code, String remoteIp) {
		Optional<Row> u = row(db, userId);
		if (u.isEmpty() || u.get().scheme() != null || u.get().key() == null) {
			return false;
		}
		if (!verifyOtp(userId, code, true)) {
			return false;
		}
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("update users set twofa_scheme = ?, updated_on = ? where id = ?", "totp", now(), userId));
			tx.update(PreparedSql.of("delete from tokens where user_id = ? and action in (?, ?, ?)", userId, "recovery", "autologin", "session"));
			notify(tx, userId, userId, MailEvents.Twofa.PAIRED, remoteIp);
			return null;
		});
		return true;
	}

	/** {@code deactivate} ({@code Base#destroy_pairing!}): a TOTP or a backup code turns it off. */
	public boolean deactivate(long userId, String code, String remoteIp) {
		Optional<Row> u = row(db, userId);
		if (u.isEmpty() || !"totp".equals(u.get().scheme())) {
			return false;
		}
		if (!verify(userId, code, userId, remoteIp)) {
			return false;
		}
		db.inTransaction(tx -> {
			destroyPairing(tx, userId, userId, remoteIp);
			return null;
		});
		return true;
	}

	/**
	 * {@code admin_deactivate}: an administrator turns off another user's two-factor
	 * authentication (not the own one: 403); false when the user has none.
	 */
	public boolean adminDeactivate(long adminId, long userId, String remoteIp) {
		if (adminId == userId) {
			throw new ForbiddenException();
		}
		Optional<Row> u = row(db, userId);
		if (u.isEmpty() || u.get().scheme() == null) {
			return false;
		}
		db.inTransaction(tx -> {
			destroyPairing(tx, userId, adminId, remoteIp);
			return null;
		});
		return true;
	}

	/**
	 * {@code destroy_pairing_without_verify!}: the key, its last use, the scheme and the backup
	 * codes go; the user gets the security notification ({@code senderId}: who did it).
	 */
	public void destroyPairing(SqlOperations tx, long userId, Long senderId, String remoteIp) {
		tx.update(PreparedSql.of("update users set twofa_scheme = NULL, twofa_totp_key = NULL, twofa_totp_last_used_at = NULL, updated_on = ?"
				+ " where id = ?", now(), userId));
		tx.update(PreparedSql.of("delete from tokens where user_id = ? and action = ?", userId, BACKUP_CODE));
		notify(tx, userId, senderId, MailEvents.Twofa.UNPAIRED, remoteIp);
	}

	/** The security notification (sent after the work is done). */
	private static void notify(SqlOperations tx, long userId, Long senderId, String kind, String remoteIp) {
		MailEvents.add(new MailEvents.Twofa(userId, senderId, kind, remoteIp));
	}

	// ---- backup codes (TwofaBackupCodesController) ----------------------------------------------

	/** New backup codes, and when the ones they replace were made (null: there were none). */
	public record BackupCodes(List<String> codes, Instant previous) {
	}

	/** Whether the user has backup codes (the page asks before replacing them). */
	public boolean hasBackupCodes(long userId) {
		return db.queryOne(PreparedSql.of("select count(*) from tokens where user_id = ? and action = ?", userId, BACKUP_CODE),
				r -> r.getLong(1)).orElse(0L) > 0;
	}

	/**
	 * {@code create}: with a TOTP or a backup code, 10 new backup codes (12 hexadecimal digits)
	 * replace the old ones; empty when the code is wrong or the user has no two-factor authentication.
	 */
	public Optional<BackupCodes> generateBackupCodes(long userId, String code, String remoteIp) {
		Optional<Row> u = row(db, userId);
		if (u.isEmpty() || !"totp".equals(u.get().scheme()) || !verify(userId, code, userId, remoteIp)) {
			return Optional.empty();
		}
		return Optional.of(db.inTransaction(tx -> {
			Instant previous = tx.queryOne(PreparedSql.of("select max(created_on) m from tokens where user_id = ? and action = ?", userId,
					BACKUP_CODE), r -> r.getInstant("m")).orElse(null);
			tx.update(PreparedSql.of("delete from tokens where user_id = ? and action = ?", userId, BACKUP_CODE));
			Instant now = now();
			List<String> codes = new ArrayList<>();
			for (int i = 0; i < BACKUP_CODES; i++) {
				byte[] b = new byte[6];
				RANDOM.nextBytes(b);
				String value = HexFormat.of().formatHex(b); // Redmine::Utils.random_hex(6)
				tx.insertAndGetKey(PreparedSql.of("insert into tokens (user_id, action, `value`, created_on, updated_on) values (?, ?, ?, ?, ?)",
						userId, BACKUP_CODE, value, now, now));
				codes.add(value);
			}
			notify(tx, userId, userId, MailEvents.Twofa.BACKUP_CODES_GENERATED, remoteIp);
			return new BackupCodes(List.copyOf(codes), previous);
		}));
	}

	private record Row(String login, String scheme, String key) {
	}

	private static Optional<Row> row(SqlOperations q, long userId) {
		return q.queryOne(PreparedSql.of("select login, twofa_scheme, twofa_totp_key from users where id = ? and type = 'User'", userId),
				r -> new Row(r.getString("login"), emptyToNull(r.getString("twofa_scheme")), emptyToNull(r.getString("twofa_totp_key"))));
	}

	private static String emptyToNull(String s) {
		return s == null || s.isEmpty() ? null : s;
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.SECONDS);
	}

	/** ROTP::Base32.random: 20 random bytes, 32 characters. */
	static String randomBase32() {
		byte[] b = new byte[20];
		RANDOM.nextBytes(b);
		return base32Encode(b);
	}

	/** ROTP's provisioning URI with the issuer {@code Setting.host_name}. */
	public String provisioningUri(String key, String login) {
		String issuer = settings.raw("host_name").orElse("localhost:3000");
		issuer = issuer == null ? null : issuer.strip().replace(':', '_');
		String label = (issuer == null ? "" : urlEncode(issuer) + ":") + urlEncode(login.stripTrailing().replace(':', '_'));
		return "otpauth://totp/" + label + "?secret=" + urlEncode(key) + (issuer == null ? "" : "&issuer=" + urlEncode(issuer));
	}

	/** ERB::Util.url_encode: everything but unreserved characters is %-encoded. */
	static String urlEncode(String s) {
		StringBuilder b = new StringBuilder();
		for (byte x : s.getBytes(StandardCharsets.UTF_8)) {
			int c = x & 0xff;
			if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '_' || c == '~') {
				b.append((char) c);
			} else {
				b.append('%').append(String.format("%02X", c));
			}
		}
		return b.toString();
	}

	/** Redmine::Twofa::Totp#verify_otp! (white space ignored). */
	boolean verifyOtp(long userId, String code) {
		return verifyOtp(userId, code, false);
	}

	/** @param pairing the key is being set up ({@code twofa_scheme} not set yet) */
	private boolean verifyOtp(long userId, String code, boolean pairing) {
		String c = code == null ? "" : code.replaceAll("\\s", "");
		record T(String scheme, String key, Long lastUsed) {
		}
		Optional<T> t = db.queryOne(PreparedSql.of("select twofa_scheme, twofa_totp_key, twofa_totp_last_used_at from users where id = ?",
				userId), r -> new T(r.getString(1), r.getString(2), r.getNullableLong("twofa_totp_last_used_at")));
		if (t.isEmpty() || !(pairing ? t.get().scheme() == null || t.get().scheme().isEmpty() : "totp".equals(t.get().scheme()))
				|| t.get().key() == null) {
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
		return verifyBackupCode(userId, code, null, null);
	}

	private boolean verifyBackupCode(long userId, String code, Long senderId, String remoteIp) {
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
		if (tok.get().status() != UserAccount.STATUS_ACTIVE) {
			return false;
		}
		db.inTransaction(tx -> {
			notify(tx, userId, senderId, MailEvents.Twofa.BACKUP_CODE_USED, remoteIp);
			return null;
		});
		return true;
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

	/** Base32 (RFC 4648) without padding, as ROTP::Base32.encode. */
	static String base32Encode(byte[] data) {
		String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
		StringBuilder out = new StringBuilder();
		int buffer = 0;
		int bits = 0;
		for (byte x : data) {
			buffer = (buffer << 8) | (x & 0xff);
			bits += 8;
			while (bits >= 5) {
				out.append(alphabet.charAt((buffer >> (bits - 5)) & 31));
				bits -= 5;
			}
		}
		if (bits > 0) {
			out.append(alphabet.charAt((buffer << (5 - bits)) & 31));
		}
		return out.toString();
	}

	/** Redmine::Ciphering.encrypt_text: as is without a cipher key. */
	String encrypt(String text) {
		if (cipherKey == null || text == null || text.isEmpty()) {
			return text;
		}
		try {
			byte[] iv = new byte[16];
			RANDOM.nextBytes(iv);
			Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
			c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cipherKeyBytes(), "AES"), new IvParameterSpec(iv));
			byte[] e = c.doFinal(text.getBytes(StandardCharsets.UTF_8));
			return "aes-256-cbc:" + Base64.getEncoder().encodeToString(e) + "--" + Base64.getEncoder().encodeToString(iv);
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Digest::SHA256.hexdigest(key)[0..31]: the first 32 hex characters as the key bytes. */
	private byte[] cipherKeyBytes() throws GeneralSecurityException {
		String hex = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cipherKey.getBytes(StandardCharsets.UTF_8)));
		return hex.substring(0, 32).getBytes(StandardCharsets.US_ASCII);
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
			byte[] key = cipherKeyBytes();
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
