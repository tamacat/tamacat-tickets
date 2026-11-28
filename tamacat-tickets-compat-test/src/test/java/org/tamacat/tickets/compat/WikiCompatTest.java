/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.storage.LocalAttachmentStorage;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;
import org.tamacat.tickets.wiki.WikiEditService;
import org.tamacat.tickets.wiki.WikiService;

/**
 * T-201 wiki against Redmine 7.0.3 (golden master): new pages and versions (the lock on the
 * version, unchanged text, validation), parents, the start page, a protected page, renaming with
 * and without redirects, moving to another project's wiki, deleting a version, deleting a page
 * (children kept, deleted, reassigned), attachments, versions deflated with
 * {@code wiki_compression = gzip}, and what is read back: a page (through a redirect), a version,
 * the history, the diff and the page list.
 */
class WikiCompatTest {

	static final String HELPERS = """
			require "active_support/testing/time_helpers"
			include ActiveSupport::Testing::TimeHelpers
			def q(s) = s.nil? ? "nil" : "[" + s.to_s.gsub("\\n", "~") + "]"
			def tt_user(login) = (User.current = login ? User.find_by_login(login) : User.anonymous)
			def tt_errors(*objs) = "errors " + (objs.flat_map { |o| o.errors.attribute_names.map(&:to_s) }.uniq - ["content"]).sort.join(",")
			def tt_upload(login, filename, content)
			  u = tt_user(login); a = Attachment.new(file: content); a.author = u; a.filename = filename; a.save!; a.token
			end
			def tt_save(login, project, title, params)
			  u = tt_user(login); p = Project.find(project); wiki = p.wiki
			  return "notfound" unless wiki
			  return "forbidden" unless u.allowed_to?(:edit_wiki_pages, p)
			  page = wiki.find_or_new_page(title)
			  return "forbidden" unless page.editable_by?(u)
			  page.safe_attributes = params["wiki_page"] || {}
			  content = page.content || WikiContent.new(page: page)
			  content.comments = params["comments"]
			  content.version = params["version"] if params["version"]
			  content.text = params["text"]
			  content.author = u
			  if page.save_with_content(content)
			    r = Attachment.attach_files(page, params["uploads"])
			    "saved #{page.title} #{page.content.reload.version}" + (r[:unsaved].empty? ? "" : " failed #{r[:unsaved].size}")
			  else
			    tt_errors(content, page)
			  end
			rescue ActiveRecord::StaleObjectError
			  "conflict"
			end
			def tt_rename(login, project, title, attrs)
			  u = tt_user(login); p = Project.find(project); page = p.wiki.find_page(title)
			  return "notfound" unless page
			  return "forbidden" unless u.allowed_to?({controller: "wiki", action: "rename"}, p) && page.editable_by?(u)
			  page.redirect_existing_links = true
			  page.safe_attributes = attrs
			  page.save ? "saved #{page.title}" : tt_errors(page)
			end
			def tt_protect(login, project, title, flag)
			  u = tt_user(login); p = Project.find(project); page = p.wiki.find_page(title)
			  return "notfound" unless page
			  return "forbidden" unless u.allowed_to?(:protect_wiki_pages, p)
			  page.update_attribute :protected, flag; "ok"
			end
			def tt_destroy(login, project, title, todo, reassign)
			  u = tt_user(login); p = Project.find(project); wiki = p.wiki; page = wiki.find_page(title)
			  return "notfound" unless page
			  return "forbidden" unless u.allowed_to?(:delete_wiki_pages, p) && page.editable_by?(u)
			  if page.descendants.size > 0
			    case todo
			    when "nullify"
			    when "destroy" then page.descendants.each(&:destroy)
			    when "reassign"
			      to = wiki.pages.find_by_id(reassign.to_i)
			      return "errors reassign_to_id" unless to
			      page.children.each { |c| c.update_attribute(:parent, to) }
			    else return "children #{page.descendants.size}"
			    end
			  end
			  page.destroy; "ok"
			end
			def tt_destroy_version(login, project, title, version)
			  u = tt_user(login); p = Project.find(project); page = p.wiki.find_page(title)
			  return "notfound" unless page
			  return "forbidden" unless u.allowed_to?(:delete_wiki_pages, p) && page.editable_by?(u)
			  v = page.content.versions.find_by_version(version)
			  return "notfound" unless v
			  v.destroy; "ok"
			end
			def tt_delete_attachment(login, id)
			  u = tt_user(login); a = Attachment.find_by(id: id)
			  return "notfound" unless a
			  return "forbidden" unless a.visible?(u) && a.deletable?(u)
			  a.container.attachments.delete(a); "ok"
			end
			def tt_show(login, project, title, version)
			  u = tt_user(login); p = Project.find(project); wiki = p.wiki
			  return "forbidden" unless u.allowed_to?(:view_wiki_pages, p)
			  page = wiki.find_page(title)
			  return "notfound" unless page
			  return "forbidden" if version && !u.allowed_to?(:view_wiki_edits, p)
			  c = page.content_for_version(version)
			  return "notfound" unless c
			  "#{page.title} redirected=#{wiki.page_found_with_redirect?} v#{c.version} #{c.author&.name} #{q(c.comments)} #{q(c.text)}" \\
			    " parent=#{page.parent&.title} protected=#{page.protected?} files=#{page.attachments.map(&:filename).sort.join(",")}"
			end
			def tt_history(login, project, title)
			  u = tt_user(login); p = Project.find(project); page = p.wiki.find_page(title)
			  return "forbidden" unless u.allowed_to?(:view_wiki_edits, p)
			  page.content.versions.reorder("version DESC").map { |v| "#{v.version}:#{v.author&.name}:#{q(v.comments)}" }.join(" ")
			end
			def tt_diff(project, title, v, from)
			  d = Project.find(project).wiki.find_page(title).diff(v, from); d ? d.to_html.to_s : "notfound"
			end
			def tt_render(login, project, title, version)
			  tt_user(login); ::I18n.locale = :en
			  ctrl = WikiController.new; ctrl.request = ActionDispatch::Request.new(Rack::MockRequest.env_for("http://localhost/"))
			  h = ctrl.view_context
			  p = Project.find(project); page = p.wiki.find_page(title); c = page.content_for_version(version)
			  h.textilizable(c, :text, attachments: page.attachments, project: p).to_s
			end
			def tt_index(project) =Project.find(project).wiki.pages.map { |pg| "#{pg.title}<#{pg.parent&.title}>" }.join(" ") + " start=" + Project.find(project).wiki.start_page
			""";

	private Compat compat;
	private Compat.Pair pair;
	private Path files;
	private final List<String> differences = new ArrayList<>();

	private record Ours(RedmineDatabase db, WikiService wiki, WikiEditService edit, AttachmentService attachments, UserRepository users) {

		UserAccount user(String login) {
			return login == null ? null : users.findByLogin(login).orElseThrow();
		}

		AccessControl access(String login) {
			return login == null ? AccessControl.anonymous(db.database()) : AccessControl.forUser(db.database(), user(login));
		}
	}

	private interface Op {
		String run(Ours o) throws IOException;
	}

	private String step(String name, String rubyCall, Op ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "travel_to(Time.now.change(usec: 0)) { puts \"OUT:\" + (" + rubyCall
				+ ").to_s.gsub(\"\\r\", \"\\\\r\").gsub(\"\\n\", \"\\\\n\") }\n"); // one OUT line: line breaks escaped as esc() does
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> {
			SettingsRepository settings = new SettingsRepository(db.database());
			AttachmentService attachments = new AttachmentService(db.database(), settings, new LocalAttachmentStorage(files), Clock.systemUTC());
			Ours o = new Ours(db, new WikiService(db.database()), new WikiEditService(db.database(), settings, Clock.systemUTC(), attachments),
					attachments, new UserRepository(db.database()));
			try {
				result[0] = ours.run(o);
			} catch (ValidationException e) {
				result[0] = "errors " + String.join(",", new TreeSet<>(e.fieldErrors().keySet()));
			} catch (ForbiddenException e) {
				result[0] = "forbidden";
			} catch (NotFoundException e) {
				result[0] = "notfound";
			} catch (ConflictException e) {
				result[0] = "conflict";
			} catch (WikiEditService.ChildrenException e) {
				result[0] = "children " + e.descendants();
			} catch (IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		});
		result[0] = esc(result[0]);
		if (!redmineOut.equals(result[0])) {
			differences.add(name + " result\n    redmine: " + redmineOut + "\n    tickets: " + result[0]);
		}
		if (!byRedmine.diff().equals(byTickets)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", byRedmine.diff())
					+ "\n    tickets: " + String.join("\n             ", byTickets));
		}
		return redmineOut;
	}

	private static String esc(String s) {
		return s == null ? null : s.replace("\n", "\\n").replace("\r", "\\r");
	}

	private static String rb(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private static Map<String, Object> attrs(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	/** Redmine's params: wiki_page[parent_id] etc. go under "wiki_page". */
	private static Map<String, Object> rubyParams(Map<String, Object> ours) {
		Map<String, Object> r = new LinkedHashMap<>();
		Map<String, Object> page = new LinkedHashMap<>();
		ours.forEach((k, v) -> {
			if (k.equals("parent_id") || k.equals("is_start_page") || k.equals("deleted_attachment_ids")) {
				page.put(k, v);
			} else {
				r.put(k, v);
			}
		});
		if (!page.isEmpty()) {
			r.put("wiki_page", page);
		}
		return r;
	}

	private String save(String name, String login, String project, String title, Map<String, Object> params) {
		return step(name, "tt_save(" + rb(login) + ", " + rb(project) + ", " + rb(title) + ", " + rb(rubyParams(params)) + ")", o -> {
			WikiEditService.Saved s = o.edit().save(project, title, o.user(login), new LinkedHashMap<>(params));
			return "saved " + s.title() + " " + s.version() + (s.failedUploads() == 0 ? "" : " failed " + s.failedUploads());
		});
	}

	private String rename(String name, String login, String project, String title, Map<String, Object> params) {
		return step(name, "tt_rename(" + rb(login) + ", " + rb(project) + ", " + rb(title) + ", " + rb(params) + ")",
				o -> "saved " + o.edit().rename(project, title, o.user(login), new LinkedHashMap<>(params)).title());
	}

	private void show(String name, String login, String project, String title, Integer version) {
		step(name, "tt_show(" + rb(login) + ", " + rb(project) + ", " + rb(title) + ", " + (version == null ? "nil" : version) + ")", o -> {
			AccessControl access = o.access(login);
			long pid = o.wiki().project(project, access).id();
			if (!access.allowedTo("view_wiki_pages", pid)) {
				return "forbidden";
			}
			WikiService.Wiki w = o.wiki().wiki(pid).orElseThrow();
			var found = o.wiki().find(w, title, true);
			if (found.isEmpty()) {
				return "notfound";
			}
			if (version != null && !access.allowedTo("view_wiki_edits", pid)) {
				return "forbidden";
			}
			WikiService.Page page = found.get().page();
			var v = o.wiki().version(page, version);
			if (v.isEmpty()) {
				return "notfound";
			}
			String parent = page.parentId() == null ? "" : o.wiki().page(page.parentId()).map(WikiService.Page::title).orElse("");
			String files = o.db().database().queryList(org.tamacat.dao.PreparedSql.of("select filename from attachments where container_type ="
					+ " 'WikiPage' and container_id = ?", page.id()), r -> r.getString(1)).stream().sorted().collect(Collectors.joining(","));
			return page.title() + " redirected=" + found.get().redirected() + " v" + v.get().version() + " " + (v.get().authorName() == null ? ""
					: v.get().authorName()) + " " + q(v.get().comments()) + " " + q(v.get().text()) + " parent=" + parent + " protected="
					+ page.isProtected() + " files=" + files;
		});
	}

	private static String q(String s) {
		return s == null ? "nil" : "[" + s.replace("\n", "~") + "]";
	}

	private WikiService.Page page(Ours o, String project, String title) {
		long pid = o.wiki().project(project, o.access(null)).id();
		return o.wiki().find(o.wiki().wiki(pid).orElseThrow(), title, true).orElseThrow().page();
	}

	private void history(String name, String login, String project, String title) {
		step(name, "tt_history(" + rb(login) + ", " + rb(project) + ", " + rb(title) + ")", o -> {
			WikiService.Page p = page(o, project, title);
			if (!o.access(login).allowedTo("view_wiki_edits", o.wiki().wikiById(p.wikiId()).orElseThrow().projectId())) {
				return "forbidden";
			}
			return o.wiki().history(p, 0, 1000).stream().map(h -> h.version() + ":" + (h.authorName() == null ? "" : h.authorName()) + ":"
					+ q(h.comments())).collect(Collectors.joining(" "));
		});
	}

	private void diff(String name, String project, String title, Integer v, Integer from) {
		step(name, "tt_diff(" + rb(project) + ", " + rb(title) + ", " + (v == null ? "nil" : v) + ", " + (from == null ? "nil" : from) + ")",
				o -> o.wiki().diff(page(o, project, title), v, from).map(WikiService.Diff::html).orElse("notfound"));
	}

	private void render(String name, String login, String project, String title, Integer version) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "puts \"OUT:\" + tt_render(" + rb(login) + ", " + rb(project) + ", "
				+ rb(title) + ", " + (version == null ? "nil" : version) + ").gsub(\"\\n\", \"\\\\n\")\n");
		String redmine = TextFormatCompatTest.normalize(byRedmine.out().get(byRedmine.out().size() - 1).replace("\\n", "\n"));
		String[] ours = new String[1];
		compat.tickets(pair, db -> {
			UserAccount user = new UserRepository(db.database()).findByLogin(login).orElseThrow();
			AccessControl access = AccessControl.forUser(db.database(), user);
			WikiService wiki = new WikiService(db.database());
			long pid = wiki.project(project, access).id();
			WikiService.Page page = wiki.find(wiki.wiki(pid).orElseThrow(), title, true).orElseThrow().page();
			WikiService.Version v = wiki.version(page, version).orElseThrow();
			boolean current = version == null || v.version() == page.version();
			ours[0] = TextFormatCompatTest.normalize(new org.tamacat.tickets.format.TextFormatter(db.database(), new SettingsRepository(db.database()))
					.toHtml(v.text(), new org.tamacat.tickets.format.FormatContext(access, user, pid, List.of(), "",
							new org.tamacat.tickets.format.FormatContext.WikiPageRef(page.id(), page.title(), current))));
		});
		if (!redmine.equals(ours[0])) {
			differences.add(name + "\n    redmine: " + esc(redmine) + "\n    tickets: " + esc(ours[0]));
		}
	}

	private void index(String name, String project) {
		step(name, "tt_index(" + rb(project) + ")", o -> {
			long pid = o.wiki().project(project, o.access(null)).id();
			WikiService.Wiki w = o.wiki().wiki(pid).orElseThrow();
			List<WikiService.Page> pages = o.wiki().pages(w.id());
			Map<Long, String> titles = pages.stream().collect(Collectors.toMap(WikiService.Page::id, WikiService.Page::title));
			return pages.stream().map(p -> p.title() + "<" + (p.parentId() == null ? "" : titles.getOrDefault(p.parentId(), "")) + ">")
					.collect(Collectors.joining(" ")) + " start=" + o.wiki().wikiById(w.id()).orElseThrow().startPage();
		});
	}

	private String upload(String login, String filename, String content) {
		return step("upload " + filename, "tt_upload(" + rb(login) + ", " + rb(filename) + ", " + rb(content) + ")",
				o -> o.attachments().upload(o.user(login), filename, null, new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)))
						.token());
	}

	@Test
	void sameWikiAsRedmine() throws IOException {
		compat = Compat.require();
		pair = compat.pair("wiki");
		files = Files.createTempDirectory("ttkt-wiki");
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			compat.runner.run(db, "Setting.notified_events = []\nputs 'OUT:ok'");
		}
		// reading what Redmine wrote (docs/reference/sample-data.rb: demo / Wiki, 2 versions)
		show("sample page", "admin", "demo", "wiki", null);
		show("sample version 1", "admin", "demo", "Wiki", 1);
		history("sample history", "admin", "demo", "Wiki");
		diff("sample diff", "demo", "Wiki", null, null);

		// new pages and versions
		save("new start page", "carol", "pub", "Wiki", attrs("text", "# Wiki\n\nThe first text.", "comments", "first"));
		save("new page, titleized", "carol", "pub", "design notes", attrs("text", "# Design\n\nline one\nline two", "parent_id",
				pageId("pub", "Wiki")));
		String created = save("child page", "carol", "pub", "Child page", attrs("text", "child", "parent_id", pageId("pub", "Design_notes")));
		save("second version", "carol", "pub", "Design_notes", attrs("text", "# Design\n\nline one changed\nline two\nline three",
				"comments", "more", "version", "1"));
		save("stale version", "carol", "pub", "Design_notes", attrs("text", "conflicting", "version", "1"));
		save("text unchanged, parent changed", "carol", "pub", "Design_notes", attrs("text",
				"# Design\n\nline one changed\nline two\nline three", "parent_id", ""));
		save("blank text", "carol", "pub", "Design_notes", attrs("text", "", "version", "2"));
		save("comments too long", "carol", "pub", "Other", attrs("text", "x", "comments", "c".repeat(1025)));
		save("circular parent", "carol", "pub", "Design_notes", attrs("text", "# Design\n\nline one changed\nline two\nline three",
				"parent_id", pageId("pub", "Child_page")));
		save("start page set", "carol", "pub", "Design_notes", attrs("text", "# Design\n\nstart", "is_start_page", "1"));
		save("not a member with edit rights", "bob", "pub", "Bob page", attrs("text", "bob"));
		save("no permission", "dave", "pub", "Dave page", attrs("text", "dave"));
		save("developer in a private project", "alice", "priv", "Alice page", attrs("text", "alice"));
		save("Sidebar is protected", "carol", "pub", "Sidebar", attrs("text", "* [[Wiki]]"));
		assertTrue(created.startsWith("saved"), created);

		// protection
		step("protect without permission", "tt_protect(\"alice\", \"priv\", \"Alice_page\", true)",
				o -> run(() -> o.edit().protect("priv", "Alice_page", o.user("alice"), true)));
		step("protect", "tt_protect(\"admin\", \"priv\", \"Alice_page\", true)",
				o -> run(() -> o.edit().protect("priv", "Alice_page", o.user("admin"), true)));
		save("edit a protected page", "alice", "priv", "Alice_page", attrs("text", "changed"));

		// gzip versions
		compat.sqlOnBoth(pair, "delete from settings where name = 'wiki_compression'",
				"insert into settings (name, value, updated_on) values ('wiki_compression', 'gzip', now())");
		save("deflated version", "carol", "pub", "Design_notes", attrs("text", "# Design\n\n" + "deflated text ".repeat(40), "version", "3"));
		show("deflated version read", "carol", "pub", "Design_notes", 4);
		diff("diff with a deflated version", "pub", "Design_notes", 4, 2);

		// attachments
		String t1 = upload("carol", "spec.txt", "the spec");
		String t2 = upload("carol", "image.png", "png");
		save("version with uploads", "carol", "pub", "Child_page", attrs("text", "child with files", "uploads",
				List.of(attrs("token", t1, "description", "the spec"), attrs("token", t2, "filename", "bad/name?.png"))));
		long specId = Long.parseLong(t1.substring(0, t1.indexOf('.')));
		long imageId = Long.parseLong(t2.substring(0, t2.indexOf('.')));
		step("delete an attachment without permission", "tt_delete_attachment(\"bob\", " + specId + ")",
				o -> run(() -> o.edit().deleteAttachment(specId, o.user("bob"))));
		save("delete an attachment while saving", "carol", "pub", "Child_page", attrs("text", "child with one file",
				"deleted_attachment_ids", List.of(String.valueOf(imageId))));
		show("page with a file", "carol", "pub", "Child_page", null);

		// rename, redirects, move
		rename("rename", "carol", "pub", "Design_notes", attrs("title", "Design", "parent_id", ""));
		show("old title redirects", "carol", "pub", "design_notes", null);
		save("saving through a redirect", "carol", "pub", "Design_notes", attrs("text", "# Design\n\nthrough the redirect", "version", "4"));
		rename("rename back without redirect", "carol", "pub", "Design", attrs("title", "Design notes", "redirect_existing_links", "0"));
		rename("rename to a taken title", "carol", "pub", "Child_page", attrs("title", "wiki"));
		rename("rename without permission", "bob", "pub", "Child_page", attrs("title", "Bobs"));
		long overrideWiki = wikiId("override");
		rename("move to another project", "admin", "pub", "Child_page", attrs("wiki_id", String.valueOf(overrideWiki)));
		show("moved page", "admin", "override", "Child_page", null);
		index("pages of pub", "pub");
		index("pages of override", "override");

		// a page rendered as Redmine's wiki shows it: links to missing pages get ?parent= (current version only),
		// links to the page's own sections are anchors
		String links = "# Intro\n\n[[Missing page]] [[Links#Intro]] [[Design notes]] [[Wiki|start]] [[override:Child page]]"
				+ " [[override:Nothing]] [[Design_notes#Part]]";
		save("links page", "carol", "pub", "Links", attrs("text", links));
		save("links page v2", "carol", "pub", "Links", attrs("text", links + "\n\nmore", "version", "1"));
		render("rendered current version", "carol", "pub", "Links", null);
		render("rendered old version", "carol", "pub", "Links", 1);

		// versions and pages deleted
		save("third page", "carol", "pub", "Grandchild", attrs("text", "gc", "parent_id", pageId("pub", "Design_notes")));
		save("leaf of the first page", "carol", "pub", "Leaf", attrs("text", "leaf", "parent_id", pageId("pub", "Wiki")));
		history("history", "carol", "pub", "Design_notes");
		step("delete a middle version", "tt_destroy_version(\"carol\", \"pub\", \"Design_notes\", 2)",
				o -> run(() -> o.edit().destroyVersion("pub", "Design_notes", o.user("carol"), 2)));
		step("delete the latest version", "tt_destroy_version(\"carol\", \"pub\", \"Design_notes\", 5)",
				o -> run(() -> o.edit().destroyVersion("pub", "Design_notes", o.user("carol"), 5)));
		show("after the latest version went", "carol", "pub", "Design_notes", null);
		step("delete the only version", "tt_destroy_version(\"carol\", \"pub\", \"Grandchild\", 1)",
				o -> run(() -> o.edit().destroyVersion("pub", "Grandchild", o.user("carol"), 1)));
		save("page with children", "carol", "pub", "Parent", attrs("text", "p"));
		save("child 1", "carol", "pub", "Kid one", attrs("text", "k1", "parent_id", pageId("pub", "Parent")));
		save("child 2", "carol", "pub", "Kid two", attrs("text", "k2", "parent_id", pageId("pub", "Kid_one")));
		step("delete without a decision", "tt_destroy(\"carol\", \"pub\", \"Parent\", nil, nil)",
				o -> run(() -> o.edit().destroy("pub", "Parent", o.user("carol"), null, null)));
		step("delete, children reassigned", "tt_destroy(\"carol\", \"pub\", \"Parent\", \"reassign\", " + pageId("pub", "Wiki") + ")",
				o -> run(() -> o.edit().destroy("pub", "Parent", o.user("carol"), WikiEditService.Todo.REASSIGN, Long.valueOf(pageId("pub", "Wiki")))));
		step("delete with the children", "tt_destroy(\"carol\", \"pub\", \"Kid_one\", \"destroy\", nil)",
				o -> run(() -> o.edit().destroy("pub", "Kid_one", o.user("carol"), WikiEditService.Todo.DESTROY, null)));
		step("delete, children kept", "tt_destroy(\"carol\", \"pub\", \"Wiki\", \"nullify\", nil)",
				o -> run(() -> o.edit().destroy("pub", "Wiki", o.user("carol"), WikiEditService.Todo.NULLIFY, null)));
		index("pages left", "pub");
		assertEquals(List.of(), differences, differences.size() + " differences");
	}

	private interface Action {
		void run();
	}

	private static String run(Action a) {
		a.run();
		return "ok";
	}

	private long wikiId(String project) {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = db.database().queryOne(org.tamacat.dao.PreparedSql.of("select w.id from wikis w join projects p"
				+ " on p.id = w.project_id where p.identifier = ?", project), r -> r.getLong(1)).orElseThrow());
		return id[0];
	}

	private String pageId(String project, String title) {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = db.database().queryOne(org.tamacat.dao.PreparedSql.of("select wp.id from wiki_pages wp join wikis w"
				+ " on w.id = wp.wiki_id join projects p on p.id = w.project_id where p.identifier = ? and wp.title = ?", project, title),
				r -> r.getLong(1)).orElse(0L));
		return String.valueOf(id[0]);
	}
}
