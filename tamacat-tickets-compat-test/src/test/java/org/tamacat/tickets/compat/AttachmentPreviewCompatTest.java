/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.attachment.AttachmentKinds;
import org.tamacat.tickets.attachment.AttachmentPreviewService;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.attachment.Thumbnails;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.storage.AttachmentStorage;
import org.tamacat.tickets.storage.LocalAttachmentStorage;
import org.tamacat.tickets.storage.StoredFile;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-211 against Redmine 7.0.3: thumbnails ({@code Attachment#thumbnail} with ImageMagick: the
 * size steps, the file name, the type, the format, the width and height, and which way up the
 * image is, also for a JPEG with an EXIF orientation), the view the preview page picks for a file
 * name, the text it shows (with {@code repositories_encodings}), and the preview page of attached
 * files (container, the other attachments in order, the author, who may see it).
 */
class AttachmentPreviewCompatTest {

	static final String HELPERS = """
			def tt_user(login) = (User.current = login ? User.find_by_login(login) : User.anonymous)
			def tt_view(a)
			  if a.is_diff? then "diff" elsif a.is_image? then "image" elsif a.is_pdf? then "pdf"
			  elsif a.is_text? && a.filesize <= Setting.file_max_size_displayed.to_i.kilobyte then "text"
			  elsif a.is_video? then "video" elsif a.is_audio? then "audio" else "other" end
			end
			def tt_views(names, size) = names.map { |n| tt_view(Attachment.new(filename: n, filesize: size)) }.join(",")
			def tt_thumbnailable(names) = names.map { |n| Attachment.new(filename: n).image? ? "1" : "0" }.join(",")
			def tt_thumb(name, content64, size)
			  a = Attachment.new(file: content64.unpack1("m0"), filename: name, author: User.find(1))
			  a.save!
			  t = a.thumbnail(size: size)
			  out = t ? "#{File.basename(t)} #{AttachmentsController.new.send(:detect_content_type, a, true)} #{[File.binread(t)].pack("m0")}" : "nil"
			  a.destroy
			  out
			end
			def tt_utf8(content64) = [Redmine::CodesetUtil.to_utf8_by_setting(content64.unpack1("m0"))].pack("m0")
			def tt_show(login, id)
			  tt_user(login)
			  a = Attachment.find_by(id: id)
			  return "notfound" unless a && a.readable?
			  return "forbidden" unless a.visible?
			  v = tt_view(a)
			  text = v == "text" ? [Redmine::CodesetUtil.to_utf8_by_setting(File.read(a.diskfile, mode: "rb"))].pack("m0") : ""
			  label = a.container.is_a?(Issue) ? "#{a.container.tracker.name} ##{a.container.id}" : a.container.pretty_title
			  [v, label, a.container.attachments.map(&:id).join(","), a.author.name, text].join("|")
			end
			""";

	/** Files attached on both sides: name, content. */
	static final Map<String, byte[]> FILES = new LinkedHashMap<>();

	static {
		FILES.put("notes.txt", "hello\nworld\n".getBytes(StandardCharsets.UTF_8));
		FILES.put("sjis.txt", "日本語のテキスト\r\n".getBytes(Charset.forName("windows-31j")));
		FILES.put("fix.patch", "--- a\n+++ b\n@@ -1 +1 @@\n-x\n+y\n".getBytes(StandardCharsets.UTF_8));
		FILES.put("photo.png", new byte[] { (byte) 0x89, 'P', 'N', 'G' });
		FILES.put("doc.pdf", "%PDF-1.4\n".getBytes(StandardCharsets.UTF_8));
		FILES.put("data.bin", new byte[] { 0, 1, 2 });
	}

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private String ruby(String call) {
		List<String> out = compat.runner.run(pair.redmineDb(), HELPERS + "puts \"OUT:\" + " + call + "\n");
		return out.isEmpty() ? "(nothing)" : out.get(out.size() - 1);
	}

	private static String rb(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private void same(String name, String redmine, String tickets) {
		if (!redmine.equals(tickets)) {
			differences.add(name + "\n    redmine: " + redmine + "\n    tickets: " + tickets);
		}
	}

	// ---- images ------------------------------------------------------------------------------

	/** Quadrants red (top left), green (top right), blue (bottom left) and white (bottom right). */
	static BufferedImage quadrants(int w, int h, boolean alpha) {
		BufferedImage img = new BufferedImage(w, h, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
		Graphics2D g = img.createGraphics();
		g.setColor(Color.RED);
		g.fillRect(0, 0, w / 2, h / 2);
		g.setColor(Color.GREEN);
		g.fillRect(w / 2, 0, w - w / 2, h / 2);
		g.setColor(Color.BLUE);
		g.fillRect(0, h / 2, w / 2, h - h / 2);
		g.setColor(Color.WHITE);
		g.fillRect(w / 2, h / 2, w - w / 2, h - h / 2);
		g.dispose();
		return img;
	}

	static byte[] encode(BufferedImage img, String format) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		assertTrue(ImageIO.write(img, format, out), format);
		return out.toByteArray();
	}

	/** A JPEG with an APP1 Exif segment holding only the orientation. */
	static byte[] jpegWithOrientation(BufferedImage img, int orientation) throws IOException {
		byte[] jpeg = encode(img, "jpeg");
		byte[] tiff = { 'M', 'M', 0, 42, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) orientation, 0, 0, 0, 0, 0, 0 };
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.write(jpeg, 0, 2);
		int len = 2 + 6 + tiff.length;
		out.write(new byte[] { (byte) 0xFF, (byte) 0xE1, (byte) (len >> 8), (byte) len, 'E', 'x', 'i', 'f', 0, 0 });
		out.write(tiff);
		out.write(jpeg, 2, jpeg.length - 2);
		return out.toByteArray();
	}

	/** "format WxH corners" of an image. */
	static String describe(byte[] b) throws IOException {
		try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(b))) {
			Iterator<ImageReader> it = ImageIO.getImageReaders(iis);
			if (!it.hasNext()) {
				return "unreadable";
			}
			ImageReader r = it.next();
			r.setInput(iis);
			BufferedImage img = r.read(0);
			String format = r.getFormatName().toLowerCase(Locale.ROOT).replace("jpg", "jpeg");
			String corners = img.getWidth() < 6 || img.getHeight() < 6 ? ""
					: " " + color(img.getRGB(2, 2)) + color(img.getRGB(img.getWidth() - 3, 2)) + color(img.getRGB(2, img.getHeight() - 3))
							+ color(img.getRGB(img.getWidth() - 3, img.getHeight() - 3));
			return format + " " + img.getWidth() + "x" + img.getHeight() + corners;
		}
	}

	private static String color(int rgb) {
		int r = (rgb >> 16) & 0xFF;
		int g = (rgb >> 8) & 0xFF;
		int b = rgb & 0xFF;
		if (r > 160 && g > 160 && b > 160) {
			return "W";
		}
		return r >= g && r >= b ? "R" : g >= b ? "G" : "B";
	}

	private Path thumbDir;
	private AttachmentStorage storage;

	private void thumbnail(String name, byte[] content, String size) throws IOException {
		String redmine = ruby("tt_thumb(" + rb(name) + ", " + rb(Base64.getEncoder().encodeToString(content)) + ", " + rb(size) + ")");
		StoredFile stored = storage.store(name, LocalDateTime.now(), new ByteArrayInputStream(content));
		AttachmentService.Attachment a = new AttachmentService.Attachment(1, 1L, "Issue", name, stored.diskFilename(), stored.size(), null,
				stored.sha256(), 1, Instant.now(), "", stored.diskDirectory());
		String[] out = new String[1];
		compat.tickets(pair, db -> {
			var t = new Thumbnails(new SettingsRepository(db.database()), storage, thumbDir).thumbnail(a, size);
			try {
				out[0] = t.isEmpty() ? "nil"
						: t.get().file().getFileName() + " " + t.get().contentType() + " " + describe(Files.readAllBytes(t.get().file()));
			} catch (IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		});
		String tickets = out[0];
		if (!redmine.equals("nil")) {
			String[] p = redmine.split(" ", 3);
			redmine = p[0] + " " + p[1] + " " + describe(Base64.getDecoder().decode(p[2]));
		}
		same("thumbnail " + name + " size " + size, redmine, tickets);
	}

	// ---- the test ----------------------------------------------------------------------------

	@Test
	void sameThumbnailsAndPreviewsAsRedmine() throws IOException {
		compat = Compat.require();
		pair = compat.pair("preview");
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
		}
		Path dir = Files.createTempDirectory("ttkt-thumbs");
		thumbDir = dir;
		storage = new LocalAttachmentStorage(Files.createTempDirectory("ttkt-files"));

		// thumbnails: sizes, formats, orientation
		byte[] png = encode(quadrants(640, 480, true), "png");
		for (String size : new String[] { null, "", "0", "100", "101", "149", "200", "333", "800", "1000", "full", "-5", "120abc" }) {
			thumbnail("wide.png", png, size);
		}
		thumbnail("odd.png", encode(quadrants(333, 222, false), "png"), "100");
		thumbnail("tall.png", encode(quadrants(77, 301, false), "png"), "200");
		thumbnail("thin.png", encode(quadrants(2000, 10, false), "png"), "100");
		thumbnail("small.png", encode(quadrants(50, 40, false), "png"), "100");
		thumbnail("photo.jpg", encode(quadrants(400, 300, false), "jpeg"), "100");
		for (int o = 1; o <= 8; o++) {
			thumbnail("exif" + o + ".jpg", jpegWithOrientation(quadrants(400, 300, false), o), "150");
		}
		thumbnail("anim.gif", encode(quadrants(120, 90, false), "gif"), "100");
		thumbnail("bitmap.bmp", encode(quadrants(300, 200, false), "bmp"), "100");
		thumbnail("upper.PNG", png, "100");
		thumbnail("png-named.jpg", png, "100");
		thumbnail("fake.png", "not an image".getBytes(StandardCharsets.UTF_8), "100");
		thumbnail("image.txt", png, "100");
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			compat.runner.run(db, "Setting.thumbnails_size = 150\nputs 'OUT:ok'");
		}
		thumbnail("wide.png", png, null);
		thumbnail("wide.png", png, "90");

		// which files are thumbnailed, and the view of the preview page by name and size
		List<String> names = List.of("a.png", "a.PNG", "a.jpe", "a.webp", "a.avif", "a.bmp", "a.svg", "a.tif", "a.pdf", "a.txt", "a.TXT",
				"a.rb", "a.py", "a.java", "a.go", "a.tsx", "a.ts", "a.vue", "a.kt", "a.rs", "a.swift", "a.csv", "a.md", "a.markdown", "a.textile",
				"a.json", "a.yml", "a.xml", "a.html", "a.sh", "a.sql", "a.log", "a.c", "a.h", "a.cpp", "a.patch", "a.DIFF", "Makefile",
				"Dockerfile", "Gemfile", "Rakefile", "CMakeLists.txt", ".gitignore", ".bashrc", "nginx.conf", "a.conf", "a.ini", "a.properties",
				"a.toml", "a.gradle", "pom.xml", "a.mp4", "a.webm", "a.mov", "a.mp3", "a.wav", "a.ogg", "a.m4a", "a.docx", "a.xlsx", "a.zip",
				"a.unknownext", "noext", "a.", "a.tar.gz", "a.php5", "a.lasso9", "Message12", "日本語.txt", "dir/a.rb");
		String list = "[" + names.stream().map(AttachmentPreviewCompatTest::rb).collect(Collectors.joining(", ")) + "]";
		same("thumbnailable", ruby("tt_thumbnailable(" + list + ")"),
				names.stream().map(n -> Thumbnails.thumbnailable(n) ? "1" : "0").collect(Collectors.joining(",")));
		for (long size : new long[] { 10, 512 * 1024, 512 * 1024 + 1 }) {
			same("views of size " + size, ruby("tt_views(" + list + ", " + size + ")"),
					names.stream().map(n -> AttachmentKinds.view(n, size, 512).id()).collect(Collectors.joining(",")));
		}

		// text conversion (repositories_encodings)
		Map<String, byte[]> texts = new LinkedHashMap<>();
		texts.put("ascii", "plain\r\n".getBytes(StandardCharsets.US_ASCII));
		texts.put("utf-8", "日本語 😀".getBytes(StandardCharsets.UTF_8));
		texts.put("cp932", "日本語①".getBytes(Charset.forName("windows-31j")));
		texts.put("euc-jp", "日本語".getBytes(Charset.forName("EUC-JP")));
		texts.put("invalid", new byte[] { 'a', (byte) 0xFF, 'b', (byte) 0xFE });
		for (String enc : new String[] { "", "CP932", "EUC-JP,CP932", "ISO-8859-1" }) {
			for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
				compat.runner.run(db, "Setting.repositories_encodings = " + rb(enc) + "\nputs 'OUT:ok'");
			}
			texts.forEach((k, v) -> {
				String expected = new String(Base64.getDecoder().decode(ruby("tt_utf8(" + rb(Base64.getEncoder().encodeToString(v)) + ")")),
						StandardCharsets.UTF_8);
				same("to_utf8 " + k + " with \"" + enc + "\"", expected, AttachmentPreviewService.toUtf8BySetting(v, enc));
			});
		}
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			compat.runner.run(db, "Setting.repositories_encodings = 'CP932'\nputs 'OUT:ok'");
		}

		// the preview page of attached files
		StringBuilder setup = new StringBuilder("""
				User.current = User.find(1)
				Setting.notified_events = []
				carol = User.find_by_login("carol")
				i = Issue.create!(project: Project.find_by_identifier("pub"), tracker: Tracker.order(:id).first, subject: "files", author: carol)
				j = Issue.create!(project: Project.find_by_identifier("priv"), tracker: Tracker.order(:id).first, subject: "secret", author: carol)
				w = Project.find_by_identifier("pub").wiki || Wiki.create!(project: Project.find_by_identifier("pub"), start_page: "Wiki")
				pg = WikiPage.create!(wiki: w, title: "Some_page", content: WikiContent.new(text: "x", author: carol))
				ids = []
				""");
		int n = 0;
		for (var e : FILES.entrySet()) {
			// the same creation time for two files: the order falls back to the id
			setup.append("a = Attachment.create!(file: ").append(rb(Base64.getEncoder().encodeToString(e.getValue()))).append(".unpack1('m0'), filename: ")
					.append(rb(e.getKey())).append(", author: carol, container: i)\n");
			setup.append("a.update_column(:created_on, Time.utc(2026, 12, 1, 10, ").append(n == 1 ? 0 : 5 - n).append(", 0)); ids << a.id\n");
			n++;
		}
		setup.append("ids << Attachment.create!(file: 'secret', filename: 'secret.txt', author: carol, container: j).id\n");
		setup.append("ids << Attachment.create!(file: 'wiki', filename: 'page.md', author: User.find_by_login('alice'), container: pg).id\n");
		setup.append("puts \"OUT:\" + ids.join(',')\n");
		// the ids differ: the thumbnails above made (and deleted) attachments on Redmine's side only
		List<Long> redmineIds = java.util.Arrays.stream(compat.runner.run(pair.redmineDb(), setup.toString()).get(0).split(","))
				.map(Long::parseLong).toList();
		List<Long> ticketsIds = java.util.Arrays.stream(compat.runner.run(pair.ticketsDb(), setup.toString()).get(0).split(","))
				.map(Long::parseLong).toList();
		Map<String, byte[]> contents = new HashMap<>(FILES);
		contents.put("secret.txt", "secret".getBytes(StandardCharsets.UTF_8));
		contents.put("page.md", "wiki".getBytes(StandardCharsets.UTF_8));
		for (String login : new String[] { "carol", "dave", null }) {
			for (int k = 0; k < redmineIds.size(); k++) {
				long id = ticketsIds.get(k);
				String redmine = ruby("tt_show(" + rb(login) + ", " + redmineIds.get(k) + ")");
				for (int m = 0; m < redmineIds.size(); m++) {
					redmine = redmine.replaceAll("(?<=[|,])" + redmineIds.get(m) + "(?=[|,])", "#" + m);
				}
				String[] tickets = new String[1];
				compat.tickets(pair, db -> {
					Map<String, byte[]> byDisk = new HashMap<>();
					db.database().queryList(PreparedSql.of("select filename, disk_filename from attachments"), r -> {
						byDisk.put(r.getString(2), contents.get(r.getString(1)));
						return null;
					});
					SettingsRepository settings = new SettingsRepository(db.database());
					AttachmentService attachments = new AttachmentService(db.database(), settings, new MapStorage(byDisk), Clock.systemUTC(), dir);
					UserAccount u = login == null ? null : new UserRepository(db.database()).findByLogin(login).orElseThrow();
					try {
						var p = new AttachmentPreviewService(db.database(), settings, attachments).preview(id, u);
						String text = p.view() == AttachmentKinds.View.TEXT
								? Base64.getEncoder().encodeToString(p.text().getBytes(StandardCharsets.UTF_8)) : "";
						tickets[0] = String.join("|", p.view().id(), p.container().label(),
								p.siblings().stream().map(s -> String.valueOf(s.id())).collect(Collectors.joining(",")), p.authorName(), text);
					} catch (NotFoundException e) {
						tickets[0] = "notfound";
					} catch (ForbiddenException e) {
						tickets[0] = "forbidden";
					}
				});
				String ours = tickets[0];
				for (int m = 0; m < ticketsIds.size(); m++) {
					ours = ours.replaceAll("(?<=[|,])" + ticketsIds.get(m) + "(?=[|,])", "#" + m);
				}
				same("show " + k + " as " + login, redmine, ours);
			}
		}
		assertEquals(List.of(), differences, differences.size() + " differences");
	}

	/** Files by disk file name (the rows were made by Redmine's own code on the tickets side too). */
	private record MapStorage(Map<String, byte[]> files) implements AttachmentStorage {
		@Override
		public String id() {
			return "map";
		}

		@Override
		public StoredFile store(String filename, LocalDateTime localNow, InputStream in) {
			throw new UnsupportedOperationException();
		}

		@Override
		public InputStream open(String diskDirectory, String diskFilename) {
			return new ByteArrayInputStream(files.get(diskFilename));
		}

		@Override
		public void delete(String diskDirectory, String diskFilename) {
			throw new UnsupportedOperationException();
		}

		@Override
		public boolean exists(String diskDirectory, String diskFilename) {
			return files.get(diskFilename) != null;
		}
	}
}
