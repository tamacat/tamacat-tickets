/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.edit;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** Redmine::Utils::DateCalculation (working days, {@code non_working_week_days}: 1 = Monday .. 7 = Sunday). */
final class DateCalc {

	private final List<Integer> nonWorking;

	DateCalc(List<Integer> nonWorking) {
		this.nonWorking = nonWorking;
	}

	int workingDays(LocalDate from, LocalDate to) {
		int days = (int) ChronoUnit.DAYS.between(from, to);
		if (days <= 0) {
			return 0;
		}
		int weeks = days / 7;
		int result = weeks * (7 - nonWorking.size());
		int daysLeft = days - weeks * 7;
		int startCwday = from.getDayOfWeek().getValue();
		for (int i = 0; i < daysLeft; i++) {
			if (!nonWorking.contains(((startCwday + i - 1) % 7) + 1)) {
				result++;
			}
		}
		return result;
	}

	LocalDate addWorkingDays(LocalDate date, int workingDays) {
		if (workingDays <= 0) {
			return date;
		}
		int perWeek = 7 - nonWorking.size();
		int weeks = workingDays / perWeek;
		int result = weeks * 7;
		int daysLeft = workingDays - weeks * perWeek;
		int cwday = date.getDayOfWeek().getValue();
		while (daysLeft > 0) {
			cwday++;
			if (!nonWorking.contains(((cwday - 1) % 7) + 1)) {
				daysLeft--;
			}
			result++;
		}
		return nextWorkingDate(date.plusDays(result));
	}

	LocalDate nextWorkingDate(LocalDate date) {
		int cwday = date.getDayOfWeek().getValue();
		int days = 0;
		while (nonWorking.contains(((cwday + days - 1) % 7) + 1)) {
			days++;
		}
		return date.plusDays(days);
	}
}
