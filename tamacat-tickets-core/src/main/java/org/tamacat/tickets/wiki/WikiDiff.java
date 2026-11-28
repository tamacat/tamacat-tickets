/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.wiki;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The word diff of two wiki texts as Redmine shows it ({@code Redmine::Helpers::Diff#to_html} on
 * {@code Redmine::StringArrayDiff::Diff}): words added are in {@code <span class="diff_in">},
 * words removed in {@code <span class="diff_out">}. The LCS is ported as it is, quirks included
 * (the first pruning loop compares with the end of the old text; {@code replacenextlarger}
 * returns its {@code high} argument after an append), so the output is the same.
 */
public final class WikiDiff {

	private static final Pattern SPACES = Pattern.compile("\\s+");

	private WikiDiff() {
	}

	/** {@code text.split(/(\s+)/)} without the single spaces. */
	static List<String> words(String text) {
		List<String> out = new ArrayList<>();
		if (text == null || text.isEmpty()) {
			return out;
		}
		Matcher m = SPACES.matcher(text);
		int last = 0;
		while (m.find()) {
			out.add(text.substring(last, m.start()));
			out.add(m.group());
			last = m.end();
		}
		out.add(text.substring(last));
		// Ruby drops trailing empty fields
		while (!out.isEmpty() && out.get(out.size() - 1).isEmpty()) {
			out.remove(out.size() - 1);
		}
		out.removeIf(w -> w.equals(" "));
		return out;
	}

	/** One change: {@code '+'} or {@code '-'}, the position and the word. */
	record Change(char op, int pos, String word) {
	}

	/** Diff#diffs: groups of changes between matches. */
	static List<List<Change>> diffs(List<String> a, List<String> b) {
		Integer[] mvector = lcs(a, b);
		List<List<Change>> diffs = new ArrayList<>();
		List<Change> cur = new ArrayList<>();
		int ai = 0;
		int bi = 0;
		while (ai < mvector.length) {
			Integer bline = mvector[ai];
			if (bline != null) {
				while (bi < bline) {
					cur.add(new Change('+', bi, b.get(bi)));
					bi++;
				}
				if (!cur.isEmpty()) {
					diffs.add(cur);
				}
				cur = new ArrayList<>();
				bi++;
			} else {
				cur.add(new Change('-', ai, a.get(ai)));
			}
			ai++;
		}
		while (ai < a.size()) {
			cur.add(new Change('-', ai, a.get(ai)));
			ai++;
		}
		while (bi < b.size()) {
			cur.add(new Change('+', bi, b.get(bi)));
			bi++;
		}
		if (!cur.isEmpty()) {
			diffs.add(cur);
		}
		return diffs;
	}

	/** Diff.lcs: the index in b matched by each index of a (null: no match). */
	static Integer[] lcs(List<String> a, List<String> b) {
		int astart = 0;
		int bstart = 0;
		int afinish = a.size() - 1;
		int bfinish = b.size() - 1;
		Map<Integer, Integer> mvector = new HashMap<>();
		// sic: "bstart <= afinish", as in Redmine
		while (astart <= afinish && bstart <= afinish && bstart < b.size() && a.get(astart).equals(b.get(bstart))) {
			mvector.put(astart, bstart);
			astart++;
			bstart++;
		}
		while (astart <= afinish && bstart <= bfinish && a.get(afinish).equals(b.get(bfinish))) {
			mvector.put(afinish, bfinish);
			afinish--;
			bfinish--;
		}
		Map<String, List<Integer>> bmatches = new HashMap<>();
		for (int i = bstart; i <= bfinish; i++) {
			bmatches.computeIfAbsent(b.get(i), k -> new ArrayList<>()).add(i);
		}
		List<Integer> thresh = new ArrayList<>();
		List<Object[]> links = new ArrayList<>(); // [previous link, aindex, bindex]
		for (int aindex = astart; aindex <= afinish; aindex++) {
			List<Integer> found = bmatches.get(a.get(aindex));
			if (found == null) {
				continue;
			}
			Integer k = null;
			for (int j = found.size() - 1; j >= 0; j--) {
				int bindex = found.get(j);
				if (k != null && at(thresh, k) != null && at(thresh, k) > bindex && at(thresh, k - 1) != null
						&& at(thresh, k - 1) < bindex) {
					thresh.set(k, bindex);
				} else {
					k = replaceNextLarger(thresh, bindex, k);
				}
				if (k != null) {
					Object[] link = { k == 0 ? null : get(links, k - 1), aindex, bindex };
					while (links.size() <= k) {
						links.add(null);
					}
					links.set(k, link);
				}
			}
		}
		if (!thresh.isEmpty()) {
			Object[] link = get(links, thresh.size() - 1);
			while (link != null) {
				mvector.put((Integer) link[1], (Integer) link[2]);
				link = (Object[]) link[0];
			}
		}
		int length = mvector.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1) + 1;
		Integer[] out = new Integer[length];
		mvector.forEach((i, v) -> out[i] = v);
		return out;
	}

	/** Ruby's array[index]: negative from the end, nil outside. */
	private static Integer at(List<Integer> list, int index) {
		int i = index < 0 ? list.size() + index : index;
		return i >= 0 && i < list.size() ? list.get(i) : null;
	}

	private static Object[] get(List<Object[]> list, int index) {
		int i = index < 0 ? list.size() + index : index;
		return i >= 0 && i < list.size() ? list.get(i) : null;
	}

	/** Diffable#replacenextlarger. */
	private static Integer replaceNextLarger(List<Integer> self, int value, Integer highArg) {
		int high = highArg == null ? self.size() : highArg;
		if (self.isEmpty() || value > self.get(self.size() - 1)) {
			self.add(value);
			return high;
		}
		int low = 0;
		while (low < high) {
			int index = (high + low) / 2;
			Integer found = at(self, index);
			if (found != null && value == found) {
				return null;
			}
			if (found != null && value > found) {
				low = index + 1;
			} else {
				high = index;
			}
		}
		while (self.size() <= low) {
			self.add(null);
		}
		self.set(low, value);
		return low;
	}

	/** {@code WikiDiff.new(content_to, content_from).to_html}. */
	public static String toHtml(String textTo, String textFrom) {
		List<String> wordsTo = words(textTo);
		List<String> wordsFrom = words(textFrom);
		List<List<Change>> diffs = diffs(wordsFrom, wordsTo);
		List<String> words = new ArrayList<>(wordsTo.stream().map(WikiDiff::h).toList());
		int wordsAdd = 0;
		int wordsDel = 0;
		int dels = 0;
		int delOff = 0;
		for (List<Change> diff : diffs) {
			Integer addAt = null;
			Integer addTo = null;
			Integer delAt = null;
			StringBuilder deleted = new StringBuilder();
			for (Change change : diff) {
				int pos = change.pos();
				if (change.op() == '+') {
					if (addAt == null) {
						addAt = pos + dels;
					}
					addTo = pos + dels;
					wordsAdd++;
				} else {
					if (delAt == null) {
						delAt = pos;
					}
					if (!deleted.isEmpty()) {
						deleted.append(' ');
					}
					deleted.append(change.word());
					wordsDel++;
				}
			}
			if (addAt != null) {
				set(words, addAt, "<span class=\"diff_in\">" + nz(wordAt(words, addAt)));
				set(words, addTo, nz(wordAt(words, addTo)) + "</span>");
			}
			if (delAt != null) {
				int at = delAt - delOff + dels + wordsAdd;
				String span = "<span class=\"diff_out\">" + h(deleted.toString()) + "</span>";
				if (at > words.size()) {
					while (words.size() < at) {
						words.add(null);
					}
				}
				words.add(at, span);
				dels++;
				delOff += wordsDel;
				wordsDel = 0;
			}
		}
		StringBuilder out = new StringBuilder();
		for (int i = 0; i < words.size(); i++) {
			if (i > 0) {
				out.append(' ');
			}
			out.append(nz(words.get(i)));
		}
		return out.toString();
	}

	private static String wordAt(List<String> list, int index) {
		int i = index < 0 ? list.size() + index : index;
		return i >= 0 && i < list.size() ? list.get(i) : null;
	}

	private static void set(List<String> list, int index, String value) {
		int i = index < 0 ? list.size() + index : index;
		while (list.size() <= i) {
			list.add(null);
		}
		list.set(i, value);
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

	/** ERB::Util.html_escape. */
	static String h(String s) {
		StringBuilder b = new StringBuilder(s.length());
		for (char c : s.toCharArray()) {
			switch (c) {
			case '&' -> b.append("&amp;");
			case '<' -> b.append("&lt;");
			case '>' -> b.append("&gt;");
			case '"' -> b.append("&quot;");
			case '\'' -> b.append("&#39;");
			default -> b.append(c);
			}
		}
		return b.toString();
	}
}
