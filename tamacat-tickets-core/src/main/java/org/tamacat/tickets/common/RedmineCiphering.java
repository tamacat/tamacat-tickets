/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.common;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Redmine::Ciphering: the values Redmine ciphers with {@code database_cipher_key} (two-factor
 * keys, LDAP account passwords) as {@code aes-256-cbc:<data>--<iv>}. Without a key the text is
 * stored as is, as Redmine does.
 */
public final class RedmineCiphering {

	private static final Pattern CIPHERED = Pattern.compile("\\Aaes-256-cbc:(.+)\\z", Pattern.DOTALL);
	private static final SecureRandom RANDOM = new SecureRandom();

	private RedmineCiphering() {
	}

	public static boolean isCiphered(String text) {
		return text != null && CIPHERED.matcher(text).matches();
	}

	/** encrypt_text: as is without a cipher key (null or blank) or for an empty text. */
	public static String encrypt(String cipherKey, String text) {
		if (cipherKey == null || cipherKey.isBlank() || text == null || text.isEmpty()) {
			return text;
		}
		try {
			byte[] iv = new byte[16];
			RANDOM.nextBytes(iv);
			Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
			c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyBytes(cipherKey), "AES"), new IvParameterSpec(iv));
			byte[] e = c.doFinal(text.getBytes(StandardCharsets.UTF_8));
			return "aes-256-cbc:" + Base64.getEncoder().encodeToString(e) + "--" + Base64.getEncoder().encodeToString(iv);
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * decrypt_text: a text that is not ciphered as is; a ciphered one deciphered, or null when it
	 * cannot be (no key, wrong key, damaged).
	 */
	public static String decrypt(String cipherKey, String text) {
		if (text == null) {
			return null;
		}
		Matcher m = CIPHERED.matcher(text);
		if (!m.matches()) {
			return text;
		}
		if (cipherKey == null || cipherKey.isBlank()) {
			return null;
		}
		try {
			String[] parts = m.group(1).split("--");
			byte[] data = Base64.getMimeDecoder().decode(parts[0]);
			byte[] iv = Base64.getMimeDecoder().decode(parts[1]);
			Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
			c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes(cipherKey), "AES"), new IvParameterSpec(iv));
			return new String(c.doFinal(data), StandardCharsets.UTF_8);
		} catch (GeneralSecurityException | RuntimeException e) {
			return null;
		}
	}

	/** Digest::SHA256.hexdigest(key)[0..31]: the first 32 hex characters as the key bytes. */
	private static byte[] keyBytes(String cipherKey) throws GeneralSecurityException {
		String hex = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cipherKey.getBytes(StandardCharsets.UTF_8)));
		return hex.substring(0, 32).getBytes(StandardCharsets.US_ASCII);
	}
}
