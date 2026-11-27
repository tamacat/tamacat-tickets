/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs Ruby code with Redmine 7.0.3 ({@code bin/rails runner}) against one test database, in the
 * verification container. Redmine's models do the work, so the rows they write are the answer
 * the comparison expects. Each call boots Rails (a few seconds).
 */
final class RedmineRunner {

	/** Any value boots Rails; nothing is signed with it here. */
	private static final String SECRET_KEY_BASE = "compat-test-secret-key-base-compat-test-secret-key-base";

	private final CompatEnv env;

	RedmineRunner(CompatEnv env) {
		this.env = env;
	}

	/**
	 * Runs {@code ruby} on {@code database}. Lines the code prints with an {@code OUT:} prefix are
	 * returned without it, so tests can read values amid Rails' warnings.
	 */
	List<String> run(String database, String ruby) {
		String url = "mysql2://" + enc(env.user()) + ":" + enc(env.password()) + "@" + env.redmineDbHost() + "/"
				+ MysqlServer.checkName(database);
		// TTKT_COMPAT_REDMINE is "<exec command...> <container>": options go before the container
		List<String> base = env.redmineCommand();
		List<String> cmd = new ArrayList<>(base.subList(0, base.size() - 1));
		// the code goes through stdin: Windows mangles quotes and line breaks in command-line arguments
		cmd.addAll(List.of("-i", "-e", "RAILS_ENV=production", "-e", "SECRET_KEY_BASE=" + SECRET_KEY_BASE,
				"-e", "DATABASE_URL=" + url));
		cmd.add(base.get(base.size() - 1));
		cmd.addAll(List.of("bin/rails", "runner", "/dev/stdin"));
		try {
			Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
			try (var in = p.getOutputStream()) {
				in.write(ruby.getBytes(StandardCharsets.UTF_8));
			}
			byte[] out = p.getInputStream().readAllBytes();
			if (!p.waitFor(5, TimeUnit.MINUTES)) {
				p.destroyForcibly();
				throw new IllegalStateException("Redmine runner timed out");
			}
			String text = new String(out, StandardCharsets.UTF_8);
			if (p.exitValue() != 0) {
				throw new IllegalStateException("Redmine runner failed (" + p.exitValue() + "):\n" + text);
			}
			List<String> result = new ArrayList<>();
			for (String line : text.split("\r?\n")) {
				if (line.startsWith("OUT:")) {
					result.add(line.substring(4));
				}
			}
			return result;
		} catch (IOException e) {
			throw new IllegalStateException("Cannot run " + cmd.get(0), e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		}
	}

	private static String enc(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8);
	}
}
