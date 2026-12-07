/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.attachment;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.tickets.attachment.AttachmentService.Attachment;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.storage.AttachmentStorage;

/**
 * Thumbnails of image attachments (T-211), as Redmine 7.0.3's {@code Attachment#thumbnail} and
 * {@code Redmine::Thumbnail}: the size is rounded up to 50 px (at most 800, the
 * {@code thumbnails_size} setting when none is asked for), the image is only shrunk to fit
 * ({@code convert -auto-orient -thumbnail NxN>}) and kept in the source format, and the file is
 * cached as {@code {digest}_{filesize}_{size}.thumb}.
 * <p>
 * Made with Java's ImageIO instead of ImageMagick: PNG, JPEG (with its EXIF orientation), GIF
 * (the first frame) and BMP. A WebP or AVIF image, which ImageIO cannot read, is its own
 * thumbnail (the browser scales it); a PDF gets none.
 */
public final class Thumbnails {

	private static final Logger LOG = LoggerFactory.getLogger(Thumbnails.class);

	/** A thumbnail file and the type it is sent with (AttachmentsController#detect_content_type). */
	public record Thumbnail(Path file, String contentType, int size) {
	}

	private final SettingsRepository settings;
	private final AttachmentStorage storage;
	private final Path dir;

	public Thumbnails(SettingsRepository settings, AttachmentStorage storage, Path dir) {
		this.settings = Objects.requireNonNull(settings, "settings");
		this.storage = Objects.requireNonNull(storage, "storage");
		this.dir = Objects.requireNonNull(dir, "dir");
	}

	/** {@code thumbnails_enabled}: thumbnails are shown in the attachment lists (default on). */
	public boolean enabled() {
		return settings.raw("thumbnails_enabled").map(String::strip).orElse("1").equals("1");
	}

	/** {@code thumbnails_size} (default 100). */
	public int defaultSize() {
		int s = settings.getInt("thumbnails_size", 100);
		return s > 0 ? s : 100;
	}

	/** Attachment#thumbnailable? (without PDF, which needs Ghostscript). */
	public static boolean thumbnailable(String filename) {
		return AttachmentKinds.image(filename);
	}

	/** The size of Attachment#thumbnail(size:): up to 50 px steps, at most 800, else the setting. */
	public int size(String requested) {
		int size = toI(requested);
		if (size > 0) {
			size = (int) Math.ceil(size / 50.0) * 50;
			if (size > 800) {
				size = 800;
			}
		} else {
			size = defaultSize();
		}
		return size > 0 ? size : 100;
	}

	/** Ruby's String#to_i: the leading digits, 0 when none. */
	private static int toI(String s) {
		if (s == null) {
			return 0;
		}
		String t = s.stripLeading();
		int i = 0;
		boolean neg = false;
		if (i < t.length() && (t.charAt(i) == '-' || t.charAt(i) == '+')) {
			neg = t.charAt(i) == '-';
			i++;
		}
		long v = 0;
		while (i < t.length() && Character.isDigit(t.charAt(i)) && v < Integer.MAX_VALUE) {
			v = v * 10 + (t.charAt(i++) - '0');
		}
		return (int) Math.min(Integer.MAX_VALUE, neg ? -v : v);
	}

	/** Attachment#thumbnail_path. */
	Path path(Attachment a, int size) {
		return dir.resolve(a.digest() + "_" + a.filesize() + "_" + size + ".thumb");
	}

	/**
	 * The thumbnail of an attachment (made when missing), or empty when the attachment is no image,
	 * its file is gone or cannot be read as an image.
	 */
	public Optional<Thumbnail> thumbnail(Attachment a, String requestedSize) {
		if (!thumbnailable(a.filename()) || a.diskFilename() == null || a.diskFilename().isEmpty()
				|| !storage.exists(a.diskDirectory(), a.diskFilename())) {
			return Optional.empty();
		}
		int size = size(requestedSize);
		Path target = path(a, size);
		try {
			if (!Files.exists(target) && !generate(a, target, size)) {
				return Optional.empty();
			}
		} catch (IOException | RuntimeException e) {
			LOG.error("An error occured while generating thumbnail for {} to {}: {}", a.diskFilename(), target, e.toString());
			return Optional.empty();
		}
		return Optional.of(new Thumbnail(target, contentType(a), size));
	}

	/** detect_content_type(attachment, true): the attachment's type, image/png when it is no image type. */
	static String contentType(Attachment a) {
		String type = a.contentType();
		if (type == null || type.isBlank() || type.equals("application/octet-stream")) {
			type = Optional.ofNullable(MimeTypes.of(a.filename())).orElse("application/octet-stream");
		}
		return type.startsWith("image/") ? type : "image/png";
	}

	/** Deletes the thumbnails of a file (Attachment#delete_from_disk!). */
	public void delete(Attachment a) {
		if (!Files.isDirectory(dir)) {
			return;
		}
		try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, a.digest() + "_" + a.filesize() + "_*.thumb")) {
			for (Path p : ds) {
				Files.deleteIfExists(p);
			}
		} catch (IOException e) {
			LOG.warn("Cannot delete the thumbnails of {}: {}", a.diskFilename(), e.getMessage());
		}
	}

	private boolean generate(Attachment a, Path target, int size) throws IOException {
		byte[] src;
		try (InputStream in = storage.open(a.diskDirectory(), a.diskFilename())) {
			src = in.readAllBytes();
		}
		byte[] out = make(src, size);
		if (out == null) {
			return false;
		}
		Files.createDirectories(dir);
		// a temporary file first, so that concurrent requests never send a partly written thumbnail
		byte[] r = new byte[8];
		new SecureRandom().nextBytes(r);
		Path tmp = dir.resolve(target.getFileName().toString().replaceFirst("\\.thumb$", "") + "." + HexFormat.of().formatHex(r)
				+ ".tmp.thumb");
		try {
			Files.write(tmp, out);
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			Files.deleteIfExists(tmp);
		}
		return true;
	}

	/**
	 * The thumbnail of an image: {@code -auto-orient -thumbnail NxN>} in the source format; the
	 * source itself for WebP and AVIF; null when the bytes are no image of an allowed type.
	 */
	public static byte[] make(byte[] src, int size) throws IOException {
		String magic = magic(src);
		if (magic == null) {
			return null; // Redmine::Thumbnail::ALLOWED_TYPES (by content)
		}
		if (magic.equals("webp") || magic.equals("avif")) {
			return src;
		}
		BufferedImage img;
		String format;
		try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(src))) {
			Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
			if (!readers.hasNext()) {
				return null;
			}
			ImageReader reader = readers.next();
			try {
				reader.setInput(iis, true, true);
				img = reader.read(0);
				format = reader.getFormatName().toLowerCase(Locale.ROOT);
			} finally {
				reader.dispose();
			}
		}
		int orientation = 1;
		if (format.equals("jpg") || format.equals("jpeg")) {
			format = "jpeg";
			orientation = exifOrientation(src);
		}
		boolean swap = orientation >= 5 && orientation <= 8;
		// the size of the turned image (-auto-orient comes first)
		int w = swap ? img.getHeight() : img.getWidth();
		int h = swap ? img.getWidth() : img.getHeight();
		if (w > size || h > size) {
			// ImageMagick's ParseMetaGeometry for "NxN>": the smaller scale, rounded to the nearest pixel
			double scale = Math.min((double) size / w, (double) size / h);
			int nw = (int) Math.max(Math.floor(scale * w + 0.5), 1);
			int nh = (int) Math.max(Math.floor(scale * h + 0.5), 1);
			img = swap ? scale(img, nh, nw) : scale(img, nw, nh);
		}
		img = orient(img, orientation);
		boolean alpha = img.getColorModel().hasAlpha() && (format.equals("png") || format.equals("gif"));
		BufferedImage out = new BufferedImage(img.getWidth(), img.getHeight(), alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
		Graphics2D g = out.createGraphics();
		try {
			if (!alpha) {
				g.setColor(java.awt.Color.WHITE);
				g.fillRect(0, 0, out.getWidth(), out.getHeight());
			}
			g.drawImage(img, 0, 0, null);
		} finally {
			g.dispose();
		}
		java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
		try (OutputStream os = bytes) {
			if (!ImageIO.write(out, format, os)) {
				return null;
			}
		}
		return bytes.toByteArray();
	}

	/** The type of the bytes among Redmine::Thumbnail::ALLOWED_TYPES (images only), or null. */
	static String magic(byte[] b) {
		if (starts(b, 0, 0x89, 'P', 'N', 'G')) {
			return "png";
		}
		if (starts(b, 0, 0xFF, 0xD8, 0xFF)) {
			return "jpeg";
		}
		if (starts(b, 0, 'G', 'I', 'F', '8')) {
			return "gif";
		}
		if (starts(b, 0, 'B', 'M')) {
			return "bmp";
		}
		if (starts(b, 0, 'R', 'I', 'F', 'F') && starts(b, 8, 'W', 'E', 'B', 'P')) {
			return "webp";
		}
		if (starts(b, 4, 'f', 't', 'y', 'p') && (starts(b, 8, 'a', 'v', 'i', 'f') || starts(b, 8, 'a', 'v', 'i', 's'))) {
			return "avif";
		}
		return null;
	}

	private static boolean starts(byte[] b, int off, int... sig) {
		if (b.length < off + sig.length) {
			return false;
		}
		for (int i = 0; i < sig.length; i++) {
			if ((b[off + i] & 0xFF) != sig[i]) {
				return false;
			}
		}
		return true;
	}

	/** Downscales in halving steps (bilinear) for a smooth result. */
	private static BufferedImage scale(BufferedImage img, int w, int h) {
		BufferedImage cur = img;
		int cw = img.getWidth();
		int ch = img.getHeight();
		int type = img.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
		do {
			cw = Math.max(w, cw / 2 < w ? w : cw / 2);
			ch = Math.max(h, ch / 2 < h ? h : ch / 2);
			BufferedImage next = new BufferedImage(cw, ch, type);
			Graphics2D g = next.createGraphics();
			try {
				g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
				g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
				g.drawImage(cur, 0, 0, cw, ch, null);
			} finally {
				g.dispose();
			}
			cur = next;
		} while (cw != w || ch != h);
		return cur;
	}

	/** {@code -auto-orient}: turns the image as its EXIF orientation (1-8) says. */
	static BufferedImage orient(BufferedImage img, int orientation) {
		if (orientation <= 1 || orientation > 8) {
			return img;
		}
		int w = img.getWidth();
		int h = img.getHeight();
		boolean swap = orientation >= 5;
		int ow = swap ? h : w;
		int oh = swap ? w : h;
		BufferedImage out = new BufferedImage(ow, oh, img.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < oh; y++) {
			for (int x = 0; x < ow; x++) {
				int sx;
				int sy;
				switch (orientation) {
				case 2 -> { sx = w - 1 - x; sy = y; } // flipped horizontally
				case 3 -> { sx = w - 1 - x; sy = h - 1 - y; } // turned 180
				case 4 -> { sx = x; sy = h - 1 - y; } // flipped vertically
				case 5 -> { sx = y; sy = x; } // transposed
				case 6 -> { sx = y; sy = h - 1 - x; } // turned 90 clockwise
				case 7 -> { sx = w - 1 - y; sy = h - 1 - x; } // transversed
				default -> { sx = w - 1 - y; sy = x; } // 8: turned 90 counterclockwise
				}
				out.setRGB(x, y, img.getRGB(sx, sy));
			}
		}
		return out;
	}

	/** The EXIF orientation of a JPEG (tag 0x0112 of IFD0 in the APP1 "Exif" segment), 1 when none. */
	static int exifOrientation(byte[] b) {
		int i = 2;
		while (i + 4 <= b.length && (b[i] & 0xFF) == 0xFF) {
			int marker = b[i + 1] & 0xFF;
			int len = ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
			if (marker == 0xDA || len < 2) {
				break;
			}
			int seg = i + 4;
			if (marker == 0xE1 && seg + 14 <= b.length && b[seg] == 'E' && b[seg + 1] == 'x' && b[seg + 2] == 'i' && b[seg + 3] == 'f') {
				int tiff = seg + 6;
				boolean le = b[tiff] == 'I';
				int ifd = tiff + read(b, tiff + 4, 4, le);
				if (ifd + 2 > b.length) {
					return 1;
				}
				int n = read(b, ifd, 2, le);
				for (int e = 0; e < n; e++) {
					int entry = ifd + 2 + e * 12;
					if (entry + 12 > b.length) {
						break;
					}
					if (read(b, entry, 2, le) == 0x0112) {
						return read(b, entry + 8, 2, le);
					}
				}
				return 1;
			}
			i += 2 + len;
		}
		return 1;
	}

	private static int read(byte[] b, int off, int n, boolean le) {
		int v = 0;
		for (int k = 0; k < n; k++) {
			int x = b[off + (le ? n - 1 - k : k)] & 0xFF;
			v = (v << 8) | x;
		}
		return v;
	}
}
