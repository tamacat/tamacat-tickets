/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * The client address for the audit log and the per-address sign-in limit.
 * <p>
 * tamacat-httpd replaces {@code X-Forwarded-For} with the address that connected to it (the
 * <i>peer</i>) before passing a request to the embedded Tomcat on the loopback interface, so a client
 * cannot forge it. Behind a load balancer the peer is the load balancer; its {@code X-Forwarded-For}
 * chain is kept by tamacat-httpd's RewriteXFFHeaderFilter in {@value #CHAIN_HEADER}.
 * <p>
 * The chain is used only when the peer is one of {@code security.trusted-proxies} (addresses or CIDR
 * ranges, comma separated; empty by default). Then the client is the rightmost address of the chain
 * that is not a trusted proxy, the usual rule: entries left of it were written by the client and can
 * be forged. Without trusted proxies the peer is the client, as before.
 */
public final class ClientAddress {

	/** Header with the X-Forwarded-For chain as tamacat-httpd received it. */
	public static final String CHAIN_HEADER = "X-Reverse-Forwarded-For";

	private record Range(byte[] network, int prefix) {
		boolean contains(byte[] address) {
			if (address.length != network.length) {
				return false;
			}
			int full = prefix / 8;
			for (int i = 0; i < full; i++) {
				if (address[i] != network[i]) {
					return false;
				}
			}
			int rest = prefix % 8;
			if (rest == 0) {
				return true;
			}
			int mask = 0xff << (8 - rest) & 0xff;
			return (address[full] & mask) == (network[full] & mask);
		}
	}

	private final List<Range> trusted;

	private ClientAddress(List<Range> trusted) {
		this.trusted = trusted;
	}

	/** Trusted proxies from a comma-separated list of addresses or CIDR ranges ("10.0.0.0/8, 192.0.2.10"). */
	public static ClientAddress of(String trustedProxies) {
		List<Range> ranges = new ArrayList<>();
		if (trustedProxies != null) {
			for (String part : trustedProxies.split(",")) {
				String p = part.strip();
				if (p.isEmpty()) {
					continue;
				}
				int slash = p.indexOf('/');
				byte[] net = literal(slash < 0 ? p : p.substring(0, slash));
				if (net == null) {
					throw new IllegalArgumentException("security.trusted-proxies: not an IP address or CIDR range: " + p);
				}
				int prefix;
				try {
					prefix = slash < 0 ? net.length * 8 : Integer.parseInt(p.substring(slash + 1));
				} catch (NumberFormatException e) {
					prefix = -1;
				}
				if (prefix < 0 || prefix > net.length * 8) {
					throw new IllegalArgumentException("security.trusted-proxies: bad prefix length: " + p);
				}
				ranges.add(new Range(net, prefix));
			}
		}
		return new ClientAddress(List.copyOf(ranges));
	}

	public boolean hasTrustedProxies() {
		return !trusted.isEmpty();
	}

	/**
	 * The client address.
	 * @param remoteAddr the address that connected to Tomcat (tamacat-httpd on the loopback interface)
	 * @param forwardedFor {@code X-Forwarded-For} as tamacat-httpd set it (its peer)
	 * @param chain {@value #CHAIN_HEADER}, the X-Forwarded-For that tamacat-httpd received, or null
	 */
	public String resolve(String remoteAddr, String forwardedFor, String chain) {
		if (!isLoopback(remoteAddr)) {
			return remoteAddr; // not through tamacat-httpd: no header can be trusted
		}
		String peer = lastEntry(forwardedFor);
		if (peer == null) {
			return remoteAddr;
		}
		if (!isTrusted(peer) || chain == null || chain.isBlank()) {
			return peer;
		}
		String client = peer;
		String[] hops = chain.split(",");
		for (int i = hops.length - 1; i >= 0; i--) {
			String hop = hops[i].strip();
			if (literal(hop) == null) {
				break; // garbage: stop at the last address we could check
			}
			client = hop;
			if (!isTrusted(hop)) {
				break;
			}
		}
		return client;
	}

	boolean isTrusted(String address) {
		byte[] a = literal(address);
		return a != null && trusted.stream().anyMatch(r -> r.contains(a));
	}

	private static boolean isLoopback(String remote) {
		return remote != null && (remote.equals("127.0.0.1") || remote.equals("::1") || remote.equals("0:0:0:0:0:0:0:1"));
	}

	private static String lastEntry(String header) {
		if (header == null || header.isBlank()) {
			return null;
		}
		String[] hops = header.split(",");
		String last = hops[hops.length - 1].strip();
		return literal(last) == null ? null : last;
	}

	/** The bytes of an IPv4 / IPv6 literal, or null. Never a DNS lookup: only literals are parsed. */
	static byte[] literal(String s) {
		if (s == null || s.isEmpty() || s.length() > 45 || !s.matches("[0-9A-Fa-f:.]+") || (s.indexOf(':') < 0 && !s.matches("\\d{1,3}(\\.\\d{1,3}){3}"))) {
			return null;
		}
		if (s.indexOf(':') < 0) {
			for (String octet : s.split("\\.")) {
				if (Integer.parseInt(octet) > 255) {
					return null; // otherwise InetAddress would treat it as a host name
				}
			}
		}
		try {
			return InetAddress.getByName(s).getAddress();
		} catch (UnknownHostException | SecurityException e) {
			return null;
		}
	}
}
