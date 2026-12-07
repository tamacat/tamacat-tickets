/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.attachment;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

class ThumbnailsTest {

	private static byte[] png(int w, int h) throws IOException {
		BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				img.setRGB(x, y, x < w / 2 && y < h / 2 ? Color.RED.getRGB() : Color.WHITE.getRGB());
			}
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(img, "png", out);
		return out.toByteArray();
	}

	private static BufferedImage read(byte[] b) throws IOException {
		return ImageIO.read(new ByteArrayInputStream(b));
	}

	@Test
	void shrinksToFitAndKeepsSmallImages() throws IOException {
		BufferedImage t = read(Thumbnails.make(png(333, 222), 100));
		assertEquals(100, t.getWidth());
		assertEquals(67, t.getHeight());
		BufferedImage small = read(Thumbnails.make(png(50, 40), 100));
		assertEquals(50, small.getWidth());
		assertEquals(40, small.getHeight());
		assertEquals(1, read(Thumbnails.make(png(2000, 10), 100)).getHeight());
	}

	@Test
	void notAnImage() throws IOException {
		assertNull(Thumbnails.make("not an image".getBytes(StandardCharsets.UTF_8), 100));
		byte[] webp = { 'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P', 1, 2 };
		assertArrayEquals(webp, Thumbnails.make(webp, 100), "WebP is its own thumbnail");
	}

	@Test
	void orientation() throws IOException {
		BufferedImage img = read(png(40, 20));
		// 6: turned 90 clockwise, so the red top left goes to the top right
		BufferedImage turned = Thumbnails.orient(img, 6);
		assertEquals(20, turned.getWidth());
		assertEquals(40, turned.getHeight());
		assertEquals(Color.RED.getRGB(), turned.getRGB(19, 0));
		assertEquals(Color.WHITE.getRGB(), turned.getRGB(0, 0));
		assertEquals(Color.RED.getRGB(), Thumbnails.orient(img, 3).getRGB(39, 19));
	}

	@Test
	void thumbnailable() {
		assertTrue(Thumbnails.thumbnailable("a.PNG"));
		assertTrue(Thumbnails.thumbnailable("photo.jpe"));
		assertFalse(Thumbnails.thumbnailable("a.svg"));
		assertFalse(Thumbnails.thumbnailable("a.pdf"));
	}
}
