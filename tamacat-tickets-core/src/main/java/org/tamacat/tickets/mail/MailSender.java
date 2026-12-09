/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import java.io.UnsupportedEncodingException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.tickets.config.AppConfig;

import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.internet.MimeUtility;

/**
 * Sends a {@link MailMessage}: over SMTP (Jakarta Mail / Angus Mail, ISSUES.md Q-06), to the log
 * (development), or nowhere. The settings ({@code mail.*}, env {@code TTKT_MAIL_*}) correspond
 * to Redmine's {@code config/configuration.yml} {@code email_delivery}.
 */
public interface MailSender {

	void send(MailMessage message, Instant now) throws MessagingException;

	/** How mails are delivered: {@code smtp}, {@code log} or {@code none}. */
	String delivery();

	/**
	 * The SMTP settings.
	 *
	 * @param security {@code auto} (STARTTLS when the server offers it, as Rails'
	 *                 {@code enable_starttls_auto}), {@code starttls} (required), {@code ssl}
	 *                 (SMTPS) or {@code none}
	 * @param domain   the name given in HELO / EHLO, or null for the local host name
	 */
	record SmtpConfig(String host, int port, String username, String password, String security, String domain, Duration timeout) {

		public SmtpConfig {
			Objects.requireNonNull(host, "host");
			security = security == null ? "auto" : security.toLowerCase(Locale.ROOT);
			if (!java.util.Set.of("auto", "starttls", "ssl", "none").contains(security)) {
				throw new IllegalStateException("mail.smtp.security must be auto, starttls, ssl or none: " + security);
			}
		}

		@Override
		public String toString() {
			return "SmtpConfig[" + host + ":" + port + ", user=" + (username == null ? "-" : username) + ", security=" + security + "]";
		}
	}

	/**
	 * The sender from the configuration: {@code mail.delivery} ({@code smtp}, {@code log},
	 * {@code none}; default {@code smtp} when {@code mail.smtp.host} is set, else {@code none}),
	 * {@code mail.smtp.host}, {@code .port} (25, or 465 for ssl), {@code .username},
	 * {@code .password} (or {@code .password.file}), {@code .security}, {@code .domain},
	 * {@code .timeout} (seconds, 30).
	 */
	static MailSender from(AppConfig config) {
		String delivery = config.get("mail.delivery", config.get("mail.smtp.host").isPresent() ? "smtp" : "none").toLowerCase(Locale.ROOT);
		return switch (delivery) {
		case "smtp" -> {
			String security = config.get("mail.smtp.security", "auto");
			yield new Smtp(new SmtpConfig(config.required("mail.smtp.host"),
					config.getInt("mail.smtp.port", "ssl".equalsIgnoreCase(security) ? 465 : 25), config.get("mail.smtp.username").orElse(null),
					config.secret("mail.smtp.password").orElse(null), security, config.get("mail.smtp.domain").orElse(null),
					config.getSeconds("mail.smtp.timeout", Duration.ofSeconds(30))));
		}
		case "log" -> new Log();
		case "none" -> new None();
		default -> throw new IllegalStateException("mail.delivery must be smtp, log or none: " + delivery);
		};
	}

	/** Over SMTP. */
	final class Smtp implements MailSender {
		private final SmtpConfig config;
		private final Session session;

		public Smtp(SmtpConfig config) {
			this.config = Objects.requireNonNull(config, "config");
			Properties p = new Properties();
			String proto = config.security().equals("ssl") ? "smtps" : "smtp";
			p.put("mail.transport.protocol", proto);
			p.put("mail." + proto + ".host", config.host());
			p.put("mail." + proto + ".port", String.valueOf(config.port()));
			long ms = config.timeout().toMillis();
			p.put("mail." + proto + ".connectiontimeout", String.valueOf(ms));
			p.put("mail." + proto + ".timeout", String.valueOf(ms));
			p.put("mail." + proto + ".writetimeout", String.valueOf(ms));
			if (config.username() != null) {
				p.put("mail." + proto + ".auth", "true");
			}
			if (config.domain() != null) {
				p.put("mail." + proto + ".localhost", config.domain());
			}
			switch (config.security()) {
			case "auto" -> p.put("mail.smtp.starttls.enable", "true");
			case "starttls" -> {
				p.put("mail.smtp.starttls.enable", "true");
				p.put("mail.smtp.starttls.required", "true");
			}
			case "ssl" -> p.put("mail.smtps.ssl.checkserveridentity", "true");
			default -> {
			}
			}
			if (!config.security().equals("none")) {
				p.put("mail." + proto + ".ssl.checkserveridentity", "true");
			}
			this.session = Session.getInstance(p);
		}

		@Override
		public String delivery() {
			return "smtp";
		}

		@Override
		public void send(MailMessage message, Instant now) throws MessagingException {
			MimeMessage mime = mime(session, message, now);
			try (Transport t = session.getTransport()) {
				t.connect(config.host(), config.port(), config.username(), config.password());
				t.sendMessage(mime, mime.getAllRecipients());
			}
		}

		@Override
		public String toString() {
			return config.toString();
		}
	}

	/** To the log (development): the recipients and the subject. */
	final class Log implements MailSender {
		private static final Logger LOG = LoggerFactory.getLogger(MailSender.class);

		@Override
		public String delivery() {
			return "log";
		}

		@Override
		public void send(MailMessage message, Instant now) {
			LOG.info("Mail ({}) to {}: {}", message.event(), message.to(), message.subject());
		}
	}

	/** Nowhere: mail delivery is off. */
	final class None implements MailSender {
		@Override
		public String delivery() {
			return "none";
		}

		@Override
		public void send(MailMessage message, Instant now) throws MessagingException {
			throw new MessagingException("Mail delivery is not configured (mail.smtp.host)");
		}
	}

	/** The MIME message: UTF-8, a text/plain and text/html alternative (or the text alone), our Message-ID. */
	static MimeMessage mime(Session session, MailMessage m, Instant now) throws MessagingException {
		String messageId = m.header("Message-ID");
		MimeMessage mime = new MimeMessage(session) {
			@Override
			protected void updateMessageID() throws MessagingException {
				if (messageId != null) {
					setHeader("Message-ID", messageId);
				} else {
					super.updateMessageID();
				}
			}
		};
		mime.setFrom(address(m.from()));
		InternetAddress[] to = new InternetAddress[m.to().size()];
		for (int i = 0; i < to.length; i++) {
			to[i] = new InternetAddress(m.to().get(i));
		}
		mime.setRecipients(Message.RecipientType.TO, to);
		mime.setSubject(m.subject(), "UTF-8");
		mime.setSentDate(Date.from(now));
		for (Map.Entry<String, String> h : m.headers().entrySet()) {
			if (h.getKey().equalsIgnoreCase("Message-ID")) {
				continue;
			}
			try {
				mime.setHeader(h.getKey(), MimeUtility.fold(h.getKey().length() + 2, MimeUtility.encodeText(h.getValue(), "UTF-8", null)));
			} catch (UnsupportedEncodingException e) {
				throw new MessagingException("UTF-8", e);
			}
		}
		if (m.html() == null) {
			mime.setText(m.text(), "UTF-8");
		} else {
			MimeMultipart alt = new MimeMultipart("alternative");
			MimeBodyPart text = new MimeBodyPart();
			text.setText(m.text(), "UTF-8");
			MimeBodyPart html = new MimeBodyPart();
			html.setText(m.html(), "UTF-8", "html");
			alt.addBodyPart(text);
			alt.addBodyPart(html);
			mime.setContent(alt);
		}
		mime.saveChanges();
		return mime;
	}

	/** {@code "Name" <address>}, {@code Name <address>}, {@code address (comment)} or a bare address. */
	static InternetAddress address(String from) throws AddressException {
		Matcher m = Pattern.compile("\\A\\s*(.*?)\\s*<([^<>]+)>\\s*\\z", Pattern.DOTALL).matcher(from);
		if (m.matches()) {
			String name = m.group(1);
			if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
				name = name.substring(1, name.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
			}
			try {
				return new InternetAddress(m.group(2).strip(), name.isEmpty() ? null : name, "UTF-8");
			} catch (UnsupportedEncodingException e) {
				throw new AddressException(e.getMessage());
			}
		}
		InternetAddress[] parsed = InternetAddress.parse(from, false);
		if (parsed.length != 1) {
			throw new AddressException("Not one address: " + from);
		}
		return parsed[0];
	}
}
