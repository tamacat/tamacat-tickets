/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends the queued mails in the background (Redmine's {@code deliver_later}): every
 * {@code interval} and when asked ({@link #trigger()}), one mail at a time; a failed send is tried
 * again later ({@link MailQueue#retryDelay}).
 */
public final class MailWorker implements AutoCloseable {

	private static final Logger LOG = LoggerFactory.getLogger(MailWorker.class);
	private static final int BATCH = 20;
	private static final Duration PURGE_EVERY = Duration.ofHours(1);

	private final MailQueue queue;
	private final MailSender sender;
	private final Clock clock;
	private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "ttkt-mail");
		t.setDaemon(true);
		return t;
	});
	private Instant lastPurge = Instant.EPOCH;

	public MailWorker(MailQueue queue, MailSender sender, Clock clock) {
		this.queue = Objects.requireNonNull(queue, "queue");
		this.sender = Objects.requireNonNull(sender, "sender");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	public void start(Duration interval) {
		executor.scheduleWithFixedDelay(this::runSafely, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
	}

	/** Sends the due mails soon (after new mails were queued). */
	public void trigger() {
		if (!executor.isShutdown()) {
			executor.execute(this::runSafely);
		}
	}

	private void runSafely() {
		try {
			run();
		} catch (RuntimeException e) {
			LOG.error("Mail queue failed", e);
		}
	}

	/** Sends the mails due now; returns how many were sent. */
	public synchronized int run() {
		int sent = 0;
		List<MailQueue.Entry> due;
		do {
			Instant now = clock.instant();
			due = queue.due(now, BATCH);
			for (MailQueue.Entry e : due) {
				try {
					sender.send(e.message(), now);
					queue.sent(e.id(), clock.instant());
					sent++;
				} catch (Exception ex) {
					LOG.warn("Mail {} to {} failed (attempt {}): {}", e.id(), e.message().to(), e.attempts() + 1, ex.toString());
					queue.failed(e.id(), ex.toString(), clock.instant());
				}
			}
		} while (due.size() == BATCH);
		Instant now = clock.instant();
		if (Duration.between(lastPurge, now).compareTo(PURGE_EVERY) >= 0) {
			queue.purge(now);
			lastPurge = now;
		}
		return sent;
	}

	@Override
	public void close() {
		executor.shutdown();
		try {
			if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
				executor.shutdownNow();
			}
		} catch (InterruptedException e) {
			executor.shutdownNow();
			Thread.currentThread().interrupt();
		}
	}
}
