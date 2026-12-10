/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.authsource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;

import javax.net.SocketFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * LDAPS without checking the server certificate: Redmine's {@code ldaps_verify_none}
 * (OpenSSL VERIFY_NONE), for a self-signed directory server. JNDI finds it by class name
 * ({@code java.naming.ldap.factory.socket}) and calls {@link #getDefault()}. An extended trust
 * manager, so that the host name is not checked either.
 */
public final class TrustAllSocketFactory extends SSLSocketFactory {

	private static final SSLSocketFactory DELEGATE;

	static {
		try {
			SSLContext ctx = SSLContext.getInstance("TLS");
			ctx.init(null, new TrustManager[] { new TrustAll() }, new SecureRandom());
			DELEGATE = ctx.getSocketFactory();
		} catch (GeneralSecurityException e) {
			throw new ExceptionInInitializerError(e);
		}
	}

	public static SocketFactory getDefault() {
		return new TrustAllSocketFactory();
	}

	@Override
	public String[] getDefaultCipherSuites() {
		return DELEGATE.getDefaultCipherSuites();
	}

	@Override
	public String[] getSupportedCipherSuites() {
		return DELEGATE.getSupportedCipherSuites();
	}

	@Override
	public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
		return DELEGATE.createSocket(s, host, port, autoClose);
	}

	@Override
	public Socket createSocket() throws IOException {
		return DELEGATE.createSocket();
	}

	@Override
	public Socket createSocket(String host, int port) throws IOException {
		return DELEGATE.createSocket(host, port);
	}

	@Override
	public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
		return DELEGATE.createSocket(host, port, localHost, localPort);
	}

	@Override
	public Socket createSocket(InetAddress host, int port) throws IOException {
		return DELEGATE.createSocket(host, port);
	}

	@Override
	public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
		return DELEGATE.createSocket(address, port, localAddress, localPort);
	}

	private static final class TrustAll extends X509ExtendedTrustManager {
		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType) {
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType) {
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
		}

		@Override
		public X509Certificate[] getAcceptedIssuers() {
			return new X509Certificate[0];
		}
	}
}
