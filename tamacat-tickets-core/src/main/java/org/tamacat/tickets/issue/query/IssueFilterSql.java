/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.IssueQueryService.UnsupportedFilterException;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.timelog.TimeEntryService;

/**
 * The issue filters T-205 adds to T-104's (Redmine 7.0.3's {@code IssueQuery#sql_for_*_field}
 * and {@code Query#sql_for_custom_field}): the history operators ({@code ev} / {@code !ev} /
 * {@code cf}), the author's and the assignee's groups and roles, the target version's date and
 * status, description, notes, attachments, spent time, last updated by, the relations, parent and
 * subtasks, issue ids and the issue custom fields.
 */
final class IssueFilterSql {

	/** {@code IssueRelation::TYPES}: the stored type and whether it is read backwards. */
	private record Relation(String type, boolean reverse, boolean symmetric) {
	}

	static final Map<String, Relation> RELATIONS = Map.ofEntries(
			Map.entry("relates", new Relation("relates", false, true)),
			Map.entry("duplicates", new Relation("duplicates", false, false)),
			Map.entry("duplicated", new Relation("duplicates", true, false)),
			Map.entry("blocks", new Relation("blocks", false, false)),
			Map.entry("blocked", new Relation("blocks", true, false)),
			Map.entry("precedes", new Relation("precedes", false, false)),
			Map.entry("follows", new Relation("precedes", true, false)),
			Map.entry("copied_to", new Relation("copied_to", false, false)),
			Map.entry("copied_from", new Relation("copied_to", true, false)));

	/** Filters handled here (custom fields are {@code cf_<id>}). */
	static final Set<String> FIELDS = Set.of("description", "notes", "attachment", "attachment_description", "author.group",
			"author.role", "member_of_group", "assigned_to_role", "fixed_version.due_date", "fixed_version.status", "spent_time",
			"last_updated_by", "parent_id", "child_id", "issue_id", "relates", "duplicates", "duplicated", "blocks", "blocked",
			"precedes", "follows", "copied_to", "copied_from");

	/** The fields whose history operators ({@code ev}, {@code !ev}, {@code cf}) Redmine offers. */
	static final Set<String> WITH_HISTORY = Set.of("status_id", "tracker_id", "priority_id", "assigned_to_id", "fixed_version_id",
			"category_id");

	private static final Pattern CF = Pattern.compile("cf_(\\d+)");

	private final Database db;
	private final AccessControl access;
	private final QueryContext ctx;
	private final Long projectId;

	IssueFilterSql(Database db, AccessControl access, QueryContext ctx, Long projectId) {
		this.db = Objects.requireNonNull(db, "db");
		this.access = access;
		this.ctx = ctx;
		this.projectId = projectId;
	}

	static boolean handles(String field) {
		return FIELDS.contains(field) || CF.matcher(field).matches();
	}

	// ---- helpers -----------------------------------------------------------------------------

	private static String marks(int n) {
		return String.join(", ", Collections.nCopies(n, "?"));
	}

	private static SqlFragment in(String col, List<?> values) {
		if (values.isEmpty()) {
			return SqlFragment.of("1=0");
		}
		return new SqlFragment(col + " IN (" + marks(values.size()) + ")", new ArrayList<>(values));
	}

	/** Ruby's {@code value.first.to_s.scan(/\d+/).map(&:to_i)}. */
	private static List<Long> scanIds(List<String> v) {
		List<Long> ids = new ArrayList<>();
		Matcher m = Pattern.compile("\\d+").matcher(v.isEmpty() ? "" : v.get(0));
		while (m.find()) {
			try {
				ids.add(Long.parseLong(m.group()));
			} catch (NumberFormatException e) {
				// longer than a long: no issue has that id
			}
		}
		return ids;
	}

	private static List<Long> unique(List<Long> ids) {
		return new ArrayList<>(new LinkedHashSet<>(ids));
	}

	/** A list value: numbers bound as numbers (MySQL compares a string to a number column the same way). */
	private static List<Object> listValues(List<String> v) {
		List<Object> values = new ArrayList<>();
		for (String s : v) {
			values.add(s.matches("-?\\d{1,18}") ? (Object) Long.parseLong(s) : s);
		}
		return values;
	}

	/** {@code Journal.visible_notes_condition(user, skip_pre_condition: true)} on a journals table. */
	SqlFragment notesVisible(String table) {
		SqlFragment perm = access.projectCondition("view_private_notes", true);
		Long uid = access.userIdForConditions();
		List<Object> args = new ArrayList<>();
		args.add(false);
		args.add(uid == null ? -1L : uid);
		args.addAll(perm.args());
		return new SqlFragment("(" + table + ".private_notes = ? OR " + table + ".user_id = ? OR (" + perm.sql() + "))", args);
	}

	private static SqlFragment concat(String prefix, SqlFragment a, String middle, SqlFragment b, String suffix) {
		List<Object> args = new ArrayList<>(a.args());
		args.addAll(b.args());
		return new SqlFragment(prefix + a.sql() + middle + b.sql() + suffix, args);
	}

	// ---- history operators --------------------------------------------------------------------

	/** {@code sql_for_field} with {@code ev} / {@code !ev} / {@code cf}: the journals of the attribute's old values. */
	SqlFragment history(String field, String op, List<String> v) {
		if (v.isEmpty()) {
			return SqlFragment.of("1=0");
		}
		SqlFragment notes = notesVisible("journals");
		List<Object> args = new ArrayList<>(notes.args());
		args.addAll(v);
		String sub = "SELECT 1 FROM journals INNER JOIN journal_details ON journals.id = journal_details.journal_id WHERE (" + notes.sql()
				+ " AND journals.journalized_type = 'Issue' AND journals.journalized_id = issues.id AND journal_details.property = 'attr'"
				+ " AND journal_details.prop_key = '" + field + "' AND journal_details.old_value IN (" + marks(v.size()) + "))";
		String ev = "";
		if (op.equals("ev") || op.equals("!ev")) {
			ev = " OR issues." + field + " IN (" + marks(v.size()) + ")";
			args.addAll(listValues(v));
		}
		return new SqlFragment((op.startsWith("!") ? "NOT" : "") + " (EXISTS (" + sub + ")" + ev + ")", args);
	}

	// ---- dispatch -----------------------------------------------------------------------------

	SqlFragment filter(Filter f, String op, List<String> v) {
		Matcher cf = CF.matcher(f.field());
		if (cf.matches()) {
			return customField(Long.parseLong(cf.group(1)), op, v, f);
		}
		return switch (f.field()) {
			case "description" -> IssueQueryService.textFilter("issues.description", op, v.get(0));
			case "notes" -> notes(op, v);
			case "attachment" -> attachment(op, v);
			case "attachment_description" -> attachmentDescription(op, v);
			case "author.group" -> groupMembers("issues.author_id", op, v, false);
			case "member_of_group" -> groupMembers("issues.assigned_to_id", op, v, true);
			case "author.role" -> role("issues.author_id", op, v);
			case "assigned_to_role" -> role("issues.assigned_to_id", op, v);
			case "fixed_version.status" -> versionAttribute("status", op, v, f);
			case "fixed_version.due_date" -> versionAttribute("effective_date", op, v, f);
			case "spent_time" -> spentTime(op, v);
			case "last_updated_by" -> lastUpdatedBy(op, v);
			case "parent_id" -> parent(op, v);
			case "child_id" -> child(op, v);
			case "issue_id" -> issueId(op, v, f);
			default -> relation(f.field(), op, v);
		};
	}

	// ---- texts --------------------------------------------------------------------------------

	/** {@code sql_for_notes_field}: a visible journal whose notes match ({@code !}: none matches). */
	private SqlFragment notes(String op, List<String> v) {
		String inner = op.startsWith("!") ? op.substring(1) : op;
		SqlFragment match = IssueQueryService.textFilter("journals.notes", inner, v.get(0));
		return concat((op.startsWith("!") ? "NOT EXISTS" : "EXISTS") + " (SELECT 1 FROM journals WHERE journals.journalized_type='Issue'"
				+ " AND journals.journalized_id=issues.id AND (", match, ") AND (", notesVisible("journals"), "))");
	}

	private static final String ATTACHMENTS = "SELECT 1 FROM attachments a WHERE a.container_type = 'Issue' AND a.container_id = issues.id";

	/** {@code sql_for_attachment_field}: on the file names. */
	private SqlFragment attachment(String op, List<String> v) {
		return switch (op) {
			case "*", "!*" -> SqlFragment.of((op.equals("*") ? "EXISTS" : "NOT EXISTS") + " (" + ATTACHMENTS + ")");
			case "~", "!~", "*~" -> {
				SqlFragment c = IssueQueryService.textFilter("a.filename", op.equals("*~") ? "*~" : "~", v.get(0));
				yield new SqlFragment((op.equals("!~") ? "NOT EXISTS" : "EXISTS") + " (" + ATTACHMENTS + " AND (" + c.sql() + "))", c.args());
			}
			case "^", "$" -> {
				SqlFragment c = IssueQueryService.textFilter("a.filename", op, v.get(0));
				yield new SqlFragment("EXISTS (" + ATTACHMENTS + " AND (" + c.sql() + "))", c.args());
			}
			default -> throw new UnsupportedFilterException("operator " + op + " for attachment");
		};
	}

	/** {@code sql_for_attachment_description_field}. */
	private SqlFragment attachmentDescription(String op, List<String> v) {
		String described = "a.description IS NOT NULL AND a.description <> ''";
		SqlFragment c = switch (op) {
			case "*" -> SqlFragment.of(described);
			case "!*" -> SqlFragment.of("NOT (" + described + ")");
			case "~", "!~", "*~" -> {
				SqlFragment like = IssueQueryService.textFilter("a.description", op, v.get(0));
				yield new SqlFragment((op.equals("~") ? "" : described + " AND ") + like.sql(), like.args());
			}
			case "^", "$" -> IssueQueryService.textFilter("a.description", op, v.get(0));
			default -> SqlFragment.of("1=0");
		};
		return new SqlFragment("EXISTS (" + ATTACHMENTS + " AND (" + c.sql() + "))", c.args());
	}

	// ---- people -------------------------------------------------------------------------------

	/**
	 * {@code sql_for_author_group_field} / {@code sql_for_member_of_group_field}: the users of the
	 * groups and the groups themselves ({@code *} / {@code !*}: all groups, for the assignee).
	 */
	private SqlFragment groupMembers(String col, String op, List<String> v, boolean assignee) {
		List<Long> groups;
		String o = op;
		if (assignee && (op.equals("*") || op.equals("!*"))) {
			groups = db.queryList(PreparedSql.of("select id from users where type = ? order by id", "Group"), r -> r.getLong(1));
			o = op.equals("*") ? "=" : "!";
		} else {
			List<Long> ids = IssueQueryService.longs(v);
			groups = ids.isEmpty() ? List.of() : db.queryList(in("id", ids).toSql("select id from users where type = 'Group' and"),
					r -> r.getLong(1));
		}
		TreeSet<Long> members = new TreeSet<>();
		for (long g : groups) {
			members.addAll(db.queryList(PreparedSql.of("select user_id from groups_users where group_id = ?", g), r -> r.getLong(1)));
			members.add(g);
		}
		// sorted as strings (Ruby's sort of the ids, then collect(&:to_s)): the order does not change the condition
		List<Object> values = new ArrayList<>(members);
		SqlFragment s = switch (o) {
			case "=" -> in(col, values);
			case "!" -> values.isEmpty() ? SqlFragment.of("1=1")
					: new SqlFragment("(" + col + " IS NULL OR " + col + " NOT IN (" + marks(values.size()) + "))", values);
			default -> throw new UnsupportedFilterException("operator " + op + " for groups");
		};
		return new SqlFragment("(" + s.sql() + ")", s.args());
	}

	/** {@code sql_for_author_role_field} / {@code sql_for_assigned_to_role_field}: a member of the project with the roles. */
	private SqlFragment role(String col, String op, List<String> v) {
		String member = "SELECT 1 FROM members WHERE issues.project_id = members.project_id AND members.user_id = " + col;
		if (col.endsWith("assigned_to_id") && (op.equals("*") || op.equals("!*"))) {
			boolean none = op.equals("!*");
			return SqlFragment.of("(" + (none ? col + " IS NULL OR" : "") + " " + (none ? "NOT" : "") + " EXISTS (" + member + "))");
		}
		if (!op.equals("=") && !op.equals("!")) {
			throw new UnsupportedFilterException("operator " + op + " for roles");
		}
		SqlFragment roles = v.isEmpty() ? SqlFragment.of("1=0") : in("member_roles.role_id", new ArrayList<>(v));
		boolean not = op.equals("!");
		return new SqlFragment("(" + (not ? col + " IS NULL OR" : "") + " " + (not ? "NOT" : "") + " EXISTS (SELECT 1 FROM members"
				+ " inner join member_roles on members.id = member_roles.member_id WHERE issues.project_id = members.project_id"
				+ " AND members.user_id = " + col + " AND " + roles.sql() + "))", roles.args());
	}

	/** {@code sql_for_last_updated_by_field}: the last visible journal is by one of the users. */
	private SqlFragment lastUpdatedBy(String op, List<String> v) {
		if (!op.equals("=") && !op.equals("!")) {
			throw new UnsupportedFilterException("operator " + op + " for last_updated_by");
		}
		SqlFragment users = in("sj.user_id", listValues(v));
		SqlFragment notes = notesVisible("journals");
		return concat((op.equals("!") ? "NOT" : "") + " EXISTS (SELECT 1 FROM journals sj WHERE sj.journalized_type='Issue'"
				+ " AND sj.journalized_id=issues.id AND (", users, ") AND sj.id IN (SELECT MAX(journals.id) FROM journals"
						+ " WHERE journals.journalized_type='Issue' AND journals.journalized_id=issues.id AND (", notes, ")))");
	}

	// ---- versions -----------------------------------------------------------------------------

	/**
	 * {@code sql_for_fixed_version_status_field} / {@code ..._due_date_field}: the ids of the
	 * project's shared versions (or the visible ones) matching the condition.
	 */
	private SqlFragment versionAttribute(String column, String op, List<String> v, Filter f) {
		String col = "versions." + column;
		SqlFragment where = column.equals("status")
				? switch (op) {
					case "=" -> in(col, new ArrayList<>(v));
					case "!" -> v.isEmpty() ? SqlFragment.of("1=1")
							: new SqlFragment("(" + col + " IS NULL OR " + col + " NOT IN (" + marks(v.size()) + "))", new ArrayList<>(v));
					default -> throw new UnsupportedFilterException("operator " + op + " for " + f.field());
				}
				: IssueQueryService.dateFilter(col, op, v, ctx, f);
		if (where == null) {
			where = SqlFragment.of("1=1");
		}
		SqlFragment scope;
		if (projectId != null) {
			scope = sharedVersionsCondition(projectId);
		} else {
			scope = access.projectCondition("view_issues");
		}
		List<Object> args = new ArrayList<>(scope.args());
		args.addAll(where.args());
		List<Long> ids = db.queryList(new SqlFragment("(" + scope.sql() + ") AND (" + where.sql() + ")", args)
				.toSql("select versions.id from versions join projects on projects.id = versions.project_id where"), r -> r.getLong(1));
		SqlFragment s = in("issues.fixed_version_id", new ArrayList<>(ids));
		String nl = (column.equals("status") ? op.equals("!") : op.equals("!*")) ? "issues.fixed_version_id IS NULL OR" : "";
		return new SqlFragment("(" + nl + " " + s.sql() + ")", s.args());
	}

	/** {@code project.shared_versions} as a condition on versions joined with projects. */
	private SqlFragment sharedVersionsCondition(long id) {
		Project p = new ProjectRepository(db).findById(id).orElseThrow();
		Project root = db.queryOne(PreparedSql.of("select id from projects where parent_id is null and lft <= ? and rgt >= ? order by lft",
				p.lft(), p.rgt()), r -> r.getLong(1)).flatMap(rid -> new ProjectRepository(db).findById(rid)).orElse(p);
		return SqlFragment.of("projects.id = ? OR (projects.status <> ? AND (versions.sharing = 'system'"
				+ " OR (projects.lft >= ? AND projects.rgt <= ? AND versions.sharing = 'tree')"
				+ " OR (projects.lft < ? AND projects.rgt > ? AND versions.sharing IN ('hierarchy', 'descendants'))"
				+ " OR (projects.lft > ? AND projects.rgt < ? AND versions.sharing = 'hierarchy')))", p.id(), AccessControl.PROJECT_ARCHIVED,
				root.lft(), root.rgt(), p.lft(), p.rgt(), p.lft(), p.rgt());
	}

	// ---- time ---------------------------------------------------------------------------------

	/** {@code sql_for_spent_time_field}: the issue's own time entries (all of them), rounded to 2 decimals. */
	private SqlFragment spentTime(String op, List<String> v) {
		Double first = TimeEntryService.toHours(v.isEmpty() ? "" : v.get(0));
		Double second = TimeEntryService.toHours(v.size() > 1 ? v.get(1) : "");
		String sum = "COALESCE((SELECT ROUND(CAST(SUM(hours) AS DECIMAL(30,3)), 2) FROM time_entries WHERE issue_id = issues.id), 0) ";
		return switch (op) {
			case "=", ">=", "<=" -> {
				if (first == null) {
					throw new UnsupportedFilterException("spent_time value"); // Redmine's SQL is invalid then
				}
				yield SqlFragment.of(sum + op + " ?", BigDecimal.valueOf(first));
			}
			case "><" -> {
				if (first == null || second == null) {
					throw new UnsupportedFilterException("spent_time value");
				}
				yield SqlFragment.of(sum + "BETWEEN ? AND ?", BigDecimal.valueOf(first), BigDecimal.valueOf(second));
			}
			case "*" -> SqlFragment.of(sum + "> 0");
			case "!*" -> SqlFragment.of(sum + "= 0");
			default -> null;
		};
	}

	// ---- the issue tree, ids and relations ----------------------------------------------------

	private SqlFragment parent(String op, List<String> v) {
		return switch (op) {
			case "=" -> {
				List<Long> ids = unique(scanIds(v));
				yield ids.isEmpty() ? SqlFragment.of("1=0") : in("issues.parent_id", new ArrayList<>(ids));
			}
			case "~" -> {
				List<String> parts = new ArrayList<>();
				List<Object> args = new ArrayList<>();
				for (long id : unique(scanIds(v))) {
					db.queryOne(PreparedSql.of("select root_id, lft, rgt from issues where id = ?", id),
							r -> new Long[] { r.getNullableLong(1), r.getNullableLong(2), r.getNullableLong(3) })
							.filter(x -> x[0] != null && x[1] != null && x[2] != null).ifPresent(x -> {
								parts.add("(issues.root_id = ? AND issues.lft > ? AND issues.rgt < ?)");
								args.addAll(List.of(x[0], x[1], x[2]));
							});
				}
				yield parts.isEmpty() ? SqlFragment.of("1=0") : new SqlFragment("(" + String.join(" OR ", parts) + ")", args);
			}
			case "!*" -> SqlFragment.of("issues.parent_id IS NULL");
			case "*" -> SqlFragment.of("issues.parent_id IS NOT NULL");
			default -> null;
		};
	}

	private SqlFragment child(String op, List<String> v) {
		return switch (op) {
			case "=" -> {
				List<Long> children = unique(scanIds(v));
				List<Long> ids = children.isEmpty() ? List.of()
						: unique(db.queryList(in("id", new ArrayList<>(children)).toSql("select parent_id from issues where")
								.append("and parent_id is not null"), r -> r.getLong(1)));
				yield ids.isEmpty() ? SqlFragment.of("1=0") : in("issues.id", new ArrayList<>(ids));
			}
			case "~" -> {
				long id = IssueQueryService.longs(v.isEmpty() ? List.of("") : List.of(v.get(0))).get(0);
				yield db.queryOne(PreparedSql.of("select root_id, lft, rgt from issues where id = ?", id),
						r -> new Long[] { r.getNullableLong(1), r.getNullableLong(2), r.getNullableLong(3) })
						.filter(x -> x[0] != null && x[1] != null && x[2] != null)
						.map(x -> SqlFragment.of("issues.root_id = ? AND issues.lft < ? AND issues.rgt > ?", x[0], x[1], x[2]))
						.orElse(SqlFragment.of("1=0"));
			}
			case "!*" -> SqlFragment.of("issues.rgt - issues.lft = 1");
			case "*" -> SqlFragment.of("issues.rgt - issues.lft > 1");
			default -> null;
		};
	}

	private SqlFragment issueId(String op, List<String> v, Filter f) {
		if (op.equals("=")) {
			List<Long> ids = scanIds(v);
			return ids.isEmpty() ? SqlFragment.of("1=0") : in("issues.id", new ArrayList<>(ids));
		}
		return IssueQueryService.numberFilter("issues.id", op, v, IssueQueryService.Type.INTEGER, f);
	}

	/** {@code sql_for_relations}: issues with relations of the type (both directions for {@code relates}). */
	private SqlFragment relation(String field, String op, List<String> v) {
		Relation rel = RELATIONS.get(field);
		SqlFragment s = relation(rel, op, v, rel.reverse());
		if (s == null) {
			return null;
		}
		if (rel.symmetric()) {
			SqlFragment back = relation(rel, op, v, true);
			boolean and = List.of("!", "!*", "!p", "!o").contains(op);
			s = concat("", s, and ? " AND " : " OR ", back, "");
		}
		return new SqlFragment("(" + s.sql() + ")", s.args());
	}

	private SqlFragment relation(Relation rel, String op, List<String> v, boolean reverse) {
		String join = reverse ? "issue_to_id" : "issue_from_id";
		String target = reverse ? "issue_from_id" : "issue_to_id";
		String base = " (SELECT DISTINCT issue_relations." + join + " FROM issue_relations";
		String type = "issue_relations.relation_type = '" + rel.type() + "'";
		return switch (op) {
			case "*", "!*" -> SqlFragment.of("issues.id " + (op.equals("*") ? "IN" : "NOT IN") + base + " WHERE " + type + ")");
			case "=", "!" -> {
				List<Long> ids = unique(scanIds(v));
				if (ids.isEmpty()) {
					yield SqlFragment.of("1=0");
				}
				SqlFragment targets = in("issue_relations." + target, new ArrayList<>(ids));
				yield new SqlFragment("issues.id " + (op.equals("=") ? "IN" : "NOT IN") + base + " WHERE " + type + " AND " + targets.sql()
						+ ")", targets.args());
			}
			case "=p", "=!p", "!p" -> SqlFragment.of("issues.id " + (op.equals("!p") ? "NOT IN" : "IN") + base + ", issues relissues WHERE "
					+ type + " AND issue_relations." + target + " = relissues.id AND relissues.project_id " + (op.equals("=!p") ? "<>" : "=")
					+ " ?)", IssueQueryService.longs(v.isEmpty() ? List.of("") : List.of(v.get(0))).get(0));
			case "*o", "!o" -> SqlFragment.of("issues.id " + (op.equals("!o") ? "NOT IN" : "IN") + base + ", issues relissues WHERE " + type
					+ " AND issue_relations." + target + " = relissues.id AND relissues.status_id IN (SELECT id FROM issue_statuses"
					+ "  WHERE is_closed = ?))", false);
			default -> null;
		};
	}

	// ---- custom fields ------------------------------------------------------------------------

	/** The issue custom fields a query may filter on ({@code issue_custom_fields.visible.where(is_filter: true)}). */
	List<CustomField> filterableCustomFields() {
		return visibleCustomFields().stream().filter(CustomField::isFilter).toList();
	}

	/** {@code issue_custom_fields.visible}: of the project (and its subprojects), or all. */
	List<CustomField> visibleCustomFields() {
		MasterRepository m = new MasterRepository(db);
		List<CustomField> all;
		if (projectId == null) {
			all = m.customFields("IssueCustomField");
		} else {
			Project p = new ProjectRepository(db).findById(projectId).orElseThrow();
			boolean leaf = p.rgt() - p.lft() == 1;
			List<Long> ids = leaf
					? db.queryList(PreparedSql.of("select cf.id from custom_fields cf where cf.type = 'IssueCustomField' and (cf.is_for_all = ?"
							+ " or cf.id in (select cfp.custom_field_id from custom_fields_projects cfp where cfp.project_id = ?))", true, p.id()),
							r -> r.getLong(1))
					: db.queryList(PreparedSql.of("select cf.id from custom_fields cf where cf.type = 'IssueCustomField' and (cf.is_for_all = ?"
							+ " or exists (select 1 from custom_fields_projects cfp join projects p on p.id = cfp.project_id"
							+ " where cfp.custom_field_id = cf.id and p.lft >= ? and p.rgt <= ?))", true, p.lft(), p.rgt()), r -> r.getLong(1));
			all = m.customFields("IssueCustomField").stream().filter(c -> ids.contains(c.id())).toList();
		}
		List<Long> roleFields = access.admin() ? List.of()
				: access.userIdForConditions() == null ? List.of()
						: db.queryList(PreparedSql.of("select distinct cfr.custom_field_id from members m inner join member_roles mr"
								+ " on mr.member_id = m.id inner join custom_fields_roles cfr on cfr.role_id = mr.role_id where m.user_id = ?",
								access.userIdForConditions()), r -> r.getLong(1));
		return all.stream().filter(c -> access.admin() || c.visible() || roleFields.contains(c.id())).toList();
	}

	/** The filter type of a custom field format ({@code query_filter_options}). */
	static String filterType(CustomField cf) {
		return switch (cf.fieldFormat()) {
			case "text" -> "text";
			case "int", "progressbar" -> "integer";
			case "float" -> "float";
			case "date" -> "date";
			case "list", "bool", "user", "version", "enumeration" -> "list_optional";
			default -> "string";
		};
	}

	/** {@code IssueCustomField#visibility_by_project_condition}. */
	private SqlFragment cfVisibility(CustomField cf) {
		SqlFragment base;
		Long uid = access.userIdForConditions();
		if (cf.visible() || access.admin()) {
			base = SqlFragment.of("1=1");
		} else if (uid == null || ctx.userId() == null) {
			base = SqlFragment.of("1=0");
		} else {
			base = SqlFragment.of("issues.project_id IN (SELECT DISTINCT m.project_id FROM members m INNER JOIN member_roles mr"
					+ " ON mr.member_id = m.id INNER JOIN custom_fields_roles cfr ON cfr.role_id = mr.role_id WHERE m.user_id = ?"
					+ " AND cfr.custom_field_id = ?)", uid, cf.id());
		}
		SqlFragment visible = access.issueVisibleCondition();
		List<Object> args = new ArrayList<>(base.args());
		args.add(cf.id());
		args.add(true);
		args.add(cf.id());
		args.add(cf.id());
		args.addAll(visible.args());
		return new SqlFragment("((" + base.sql() + ") AND (issues.tracker_id IN (SELECT tracker_id FROM custom_fields_trackers"
				+ " WHERE custom_field_id = ?)) AND (EXISTS (SELECT 1 FROM custom_fields ifa WHERE ifa.is_for_all = ? AND ifa.id = ?)"
				+ " OR issues.project_id IN (SELECT project_id FROM custom_fields_projects WHERE custom_field_id = ?)) AND (" + visible.sql()
				+ "))", args);
	}

	/** {@code sql_for_custom_field}: a custom value of the issue matches ({@code !}: none of them). */
	private SqlFragment customField(long id, String op, List<String> v, Filter f) {
		CustomField cf = filterableCustomFields().stream().filter(c -> c.id() == id).findFirst().orElse(null);
		if (cf == null) {
			return null; // not an available filter: Redmine leaves it out
		}
		List<String> values = new ArrayList<>(v);
		if (cf.fieldFormat().equals("user") && values.remove("me")) {
			// User.current.id: the anonymous user's row for a visitor
			Long me = ctx.userId() != null ? ctx.userId() : access.userIdForConditions();
			values.add(String.valueOf(me == null ? 0 : me));
		}
		String notIn = "";
		String o = op;
		if (op.equals("!")) {
			o = "=";
			notIn = "NOT";
		}
		String type = filterType(cf);
		SqlFragment where = customWhere(type, o, values, f);
		if (where == null) {
			where = SqlFragment.of("");
		}
		if (o.contains("<") || o.contains(">")) {
			where = new SqlFragment("(" + where.sql() + ") AND custom_values.value <> ''", where.args());
		}
		SqlFragment vis = cfVisibility(cf);
		List<Object> args = new ArrayList<>();
		args.add(cf.id());
		args.addAll(where.args());
		args.addAll(vis.args());
		return new SqlFragment(notIn + " EXISTS (SELECT ct.id FROM issues ct LEFT OUTER JOIN custom_values ON custom_values.customized_type='Issue'"
				+ " AND custom_values.customized_id=ct.id AND custom_values.custom_field_id=? WHERE issues.id = ct.id AND  (" + where.sql()
				+ ") AND (" + vis.sql() + "))", args);
	}

	private static final String CAST = "CAST(CASE custom_values.value WHEN '' THEN '0' ELSE custom_values.value END AS decimal(30,3))";
	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	/** {@code sql_for_field(..., is_custom_filter = true)} on {@code custom_values.value}. */
	private SqlFragment customWhere(String type, String op, List<String> v, Filter f) {
		String col = "custom_values.value";
		boolean date = type.equals("date");
		boolean numeric = type.equals("integer") || type.equals("float");
		switch (op) {
			case "=" -> {
				if (v.isEmpty()) {
					return SqlFragment.of("1=0");
				}
				if (date) {
					return customDate(parseDate(v.get(0)), parseDate(v.get(0)));
				}
				if (type.equals("integer")) {
					List<Object> ints = new ArrayList<>();
					Matcher m = Pattern.compile("[+-]?\\d+").matcher(v.get(0));
					while (m.find()) {
						ints.add(new BigDecimal(m.group()));
					}
					if (ints.isEmpty()) {
						return SqlFragment.of("1=0");
					}
					return new SqlFragment("(" + col + " <> '' AND " + CAST + " IN (" + marks(ints.size()) + "))", ints);
				}
				if (type.equals("float")) {
					double d = IssueQueryService.toF(v.get(0));
					return SqlFragment.of("(" + col + " <> '' AND " + CAST + " BETWEEN ? AND ?)", BigDecimal.valueOf(d - 1e-5),
							BigDecimal.valueOf(d + 1e-5));
				}
				return in(col, new ArrayList<>(v));
			}
			case "!*" -> {
				return SqlFragment.of(col + " IS NULL OR " + col + " = ''");
			}
			case "*" -> {
				return SqlFragment.of(col + " IS NOT NULL AND " + col + " <> ''");
			}
			case ">=", "<=" -> {
				if (date) {
					return op.equals(">=") ? customDate(parseDate(v.get(0)), null) : customDate(null, parseDate(v.get(0)));
				}
				return SqlFragment.of("(" + col + " <> '' AND " + CAST + " " + op + " ?)", BigDecimal.valueOf(IssueQueryService.toF(v.get(0))));
			}
			case "><" -> {
				if (date) {
					return customDate(parseDate(v.get(0)), v.size() > 1 ? parseDate(v.get(1)) : null);
				}
				return SqlFragment.of("(" + col + " <> '' AND " + CAST + " BETWEEN ? AND ?)", BigDecimal.valueOf(IssueQueryService.toF(v.get(0))),
						BigDecimal.valueOf(IssueQueryService.toF(v.size() > 1 ? v.get(1) : "")));
			}
			case "~", "*~", "^", "$" -> {
				return IssueQueryService.textFilter(col, op, v.get(0));
			}
			case "!~" -> {
				SqlFragment s = IssueQueryService.textFilter(col, "!~", v.get(0));
				return new SqlFragment(s.sql() + " OR " + col + " IS NULL", s.args());
			}
			default -> {
				if (date) {
					LocalDate[] range = relativeRange(op, v);
					if (range != null) {
						return customDate(range[0], range[1]);
					}
				}
				throw new UnsupportedFilterException("operator " + op + " for " + f.field());
			}
		}
	}

	/** The days of a relative date operator ({@code relative_date_clause}, this week / month / year), or null. */
	private LocalDate[] relativeRange(String op, List<String> v) {
		LocalDate today = ctx.today();
		int n = IssueQueryService.longs(v.isEmpty() ? List.of("") : List.of(v.get(0))).get(0).intValue();
		int dow = today.getDayOfWeek().getValue();
		int first = ctx.firstDayOfWeek();
		int ago = dow >= first ? dow - first : dow + 7 - first;
		return switch (op) {
			case "><t-" -> new LocalDate[] { today.minusDays(n), today };
			case ">t-" -> new LocalDate[] { today.minusDays(n), null };
			case "<t-" -> new LocalDate[] { null, today.minusDays(n) };
			case "t-" -> new LocalDate[] { today.minusDays(n), today.minusDays(n) };
			case "><t+" -> new LocalDate[] { today, today.plusDays(n) };
			case ">t+" -> new LocalDate[] { today.plusDays(n), null };
			case "<t+" -> new LocalDate[] { null, today.plusDays(n) };
			case "t+" -> new LocalDate[] { today.plusDays(n), today.plusDays(n) };
			case "t" -> new LocalDate[] { today, today };
			case "ld" -> new LocalDate[] { today.minusDays(1), today.minusDays(1) };
			case "nd" -> new LocalDate[] { today.plusDays(1), today.plusDays(1) };
			case "w" -> new LocalDate[] { today.minusDays(ago), today.minusDays(ago).plusDays(6) };
			case "lw" -> new LocalDate[] { today.minusDays(ago + 7), today.minusDays(ago + 1) };
			case "l2w" -> new LocalDate[] { today.minusDays(ago + 14), today.minusDays(ago + 1) };
			case "nw" -> new LocalDate[] { today.minusDays(ago).plusDays(7), today.minusDays(ago).plusDays(13) };
			case "m" -> new LocalDate[] { today.withDayOfMonth(1), today.withDayOfMonth(today.lengthOfMonth()) };
			case "lm" -> {
				LocalDate d = today.minusMonths(1);
				yield new LocalDate[] { d.withDayOfMonth(1), d.withDayOfMonth(d.lengthOfMonth()) };
			}
			case "nm" -> {
				LocalDate d = today.plusMonths(1);
				yield new LocalDate[] { d.withDayOfMonth(1), d.withDayOfMonth(d.lengthOfMonth()) };
			}
			case "y" -> new LocalDate[] { today.withDayOfYear(1), today.withDayOfYear(today.lengthOfYear()) };
			default -> null;
		};
	}

	private static Object parseDate(String s) {
		String x = s == null ? "" : s.strip();
		try {
			if (x.matches("\\d{4}-\\d{2}-\\d{2}T.*")) {
				return java.time.OffsetDateTime.parse(x).toInstant();
			}
			if (x.matches("\\d{4}-\\d{1,2}-\\d{1,2}")) {
				return LocalDate.parse(x, DateTimeFormatter.ofPattern("yyyy-M-d"));
			}
		} catch (java.time.format.DateTimeParseException e) {
			return null;
		}
		return null;
	}

	/** {@code date_clause} for a custom value: compared as the text "yyyy-MM-dd HH:mm:ss" in UTC. */
	private SqlFragment customDate(Object from, Object to) {
		List<String> sql = new ArrayList<>();
		List<Object> args = new ArrayList<>();
		if (from != null) {
			Instant f = from instanceof LocalDate d ? d.minusDays(1).atTime(23, 59, 59).atZone(ctx.zone()).toInstant()
					: ((Instant) from).minusSeconds(1);
			sql.add("custom_values.value > ?");
			args.add(LocalDateTime.ofInstant(f, ZoneOffset.UTC).format(STAMP));
		}
		if (to != null) {
			Instant t = to instanceof LocalDate d ? d.atTime(23, 59, 59).atZone(ctx.zone()).toInstant() : (Instant) to;
			sql.add("custom_values.value <= ?");
			args.add(LocalDateTime.ofInstant(t, ZoneOffset.UTC).format(STAMP));
		}
		return sql.isEmpty() ? SqlFragment.of("") : new SqlFragment(String.join(" AND ", sql), args);
	}
}
