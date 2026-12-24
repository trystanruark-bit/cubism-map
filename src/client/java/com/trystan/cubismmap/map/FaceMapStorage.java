package com.trystan.cubismmap.map;

import com.mojang.blaze3d.platform.NativeImage;
import com.trystan.cubismmap.CubismMapClient;
import com.trystan.cubismmap.cube.CubismBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.util.Mth;
import org.jspecify.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Stores explored surface colors and elevations for all 6 faces of a Cubism planet,
 * manages GPU textures for each face, and persists explored tiles + waypoints to disk.
 */
public final class FaceMapStorage implements AutoCloseable {
	private static final int MAGIC = 0x434D4150; // "CMAP"
	private static final int VERSION = 4;

	private final String worldId;
	private final String dimensionId;
	private final int radius;
	private final int texSize;
	private final int[][] pixels;
	private final short[][] heights;
	private final boolean[][] explored;
	private final boolean[] dirty = new boolean[6];
	private final @Nullable TextureResources[] textures = new TextureResources[6];
	private final List<Waypoint> waypoints = new ArrayList<>();
	private boolean waypointsDirty;

	public FaceMapStorage(String worldId, String dimensionId, int radius) {
		this.worldId = sanitize(worldId);
		this.dimensionId = sanitize(dimensionId);
		this.radius = Math.max(1, radius);
		this.texSize = Math.min(1024, Math.max(128, 2 * this.radius + 1));
		int len = this.texSize * this.texSize;
		this.pixels = new int[6][len];
		this.heights = new short[6][len];
		this.explored = new boolean[6][len];
		for (int f = 0; f < 6; f++) {
			fillUnexploredBackground(f);
			this.dirty[f] = true;
		}
		loadFromDisk();
	}

	private void fillUnexploredBackground(int faceIndex) {
		int[] buf = this.pixels[faceIndex];
		short[] h = this.heights[faceIndex];
		Arrays.fill(h, Short.MIN_VALUE);
		for (int py = 0; py < this.texSize; py++) {
			for (int px = 0; px < this.texSize; px++) {
				boolean checker = ((px >> 4) + (py >> 4)) % 2 == 0;
				buf[py * this.texSize + px] = checker ? 0xFF141926 : 0xFF181E2E;
			}
		}
	}

	public boolean matches(String worldId, String dimensionId, int radius) {
		return this.worldId.equals(sanitize(worldId))
			&& this.dimensionId.equals(sanitize(dimensionId))
			&& this.radius == Math.max(1, radius);
	}

	public int radius() {
		return this.radius;
	}

	/** Maps local face coordinate u or v in [-radius, +radius] to pixel index [0, texSize]. */
	public int localToPixelEdge(int coord) {
		double t = (coord + this.radius) / (2.0 * this.radius + 1.0);
		return Math.clamp((int) Math.floor(t * this.texSize), 0, this.texSize);
	}

	/** Maps local face coordinate u or v in [-radius, +radius] to pixel index [0, texSize - 1]. */
	public int localToPixel(int coord) {
		return Math.min(localToPixelEdge(coord), this.texSize - 1);
	}

	/** Maps pixel index [0, texSize - 1] back to approximate local face coordinate in [-radius, +radius]. */
	public int pixelToLocal(int px) {
		double t = (px + 0.5) / this.texSize;
		return Math.clamp((int) Math.round(t * (2.0 * this.radius + 1.0) - this.radius), -this.radius, this.radius);
	}

	public void setSample(int faceIndex, int u, int v, int argb, short height) {
		if (faceIndex < 0 || faceIndex >= 6 || Math.abs(u) > this.radius || Math.abs(v) > this.radius) {
			return;
		}
		int px0 = localToPixel(u);
		int py0 = localToPixel(v);
		int px1 = Math.max(px0 + 1, localToPixelEdge(u + 1));
		int py1 = Math.max(py0 + 1, localToPixelEdge(v + 1));
		for (int py = py0; py < py1; py++) {
			int row = py * this.texSize;
			for (int px = px0; px < px1; px++) {
				int idx = row + px;
				if (!this.explored[faceIndex][idx] || this.pixels[faceIndex][idx] != argb || this.heights[faceIndex][idx] != height) {
					this.pixels[faceIndex][idx] = argb;
					this.heights[faceIndex][idx] = height;
					this.explored[faceIndex][idx] = true;
					this.dirty[faceIndex] = true;
				}
			}
		}
	}

	public void updateWaypoint(int index, Waypoint updated) {
		if (index >= 0 && index < this.waypoints.size()) {
			this.waypoints.set(index, updated);
			this.waypointsDirty = true;
			saveWaypoints();
		}
	}

	public boolean isExplored(int faceIndex, int u, int v) {
		if (faceIndex < 0 || faceIndex >= 6) {
			return false;
		}
		int px = localToPixel(u);
		int py = localToPixel(v);
		return this.explored[faceIndex][py * this.texSize + px];
	}

	public short getHeightAt(int faceIndex, int u, int v) {
		if (faceIndex < 0 || faceIndex >= 6) {
			return Short.MIN_VALUE;
		}
		int px = localToPixel(u);
		int py = localToPixel(v);
		return this.heights[faceIndex][py * this.texSize + px];
	}

	public @Nullable TextureResources getOrUploadTexture(int faceIndex) {
		if (faceIndex < 0 || faceIndex >= 6) {
			return null;
		}
		if (this.dirty[faceIndex] || this.textures[faceIndex] == null) {
			uploadTexture(faceIndex);
		}
		return this.textures[faceIndex];
	}

	private void uploadTexture(int faceIndex) {
		TextureResources old = this.textures[faceIndex];
		NativeImage image = new NativeImage(this.texSize, this.texSize, false);
		int[] buf = this.pixels[faceIndex];
		for (int y = 0; y < this.texSize; y++) {
			int row = y * this.texSize;
			for (int x = 0; x < this.texSize; x++) {
				image.setPixel(x, y, buf[row + x]);
			}
		}
		this.textures[faceIndex] = TextureResources.from2dImage(
			() -> "cubism_map_face_" + CubismBridge.CubeInfo.faceShortLabel(faceIndex),
			image
		);
		image.close();
		if (old != null) {
			old.close();
		}
		this.dirty[faceIndex] = false;
	}

	public List<Waypoint> waypoints() {
		return this.waypoints;
	}

	public void addWaypoint(Waypoint wp) {
		this.waypoints.add(wp);
		this.waypointsDirty = true;
		saveWaypoints();
	}

	public void removeWaypoint(int index) {
		if (index >= 0 && index < this.waypoints.size()) {
			this.waypoints.remove(index);
			this.waypointsDirty = true;
			saveWaypoints();
		}
	}

	private Path storageDir() {
		return Minecraft.getInstance().gameDirectory.toPath()
			.resolve("cubism-map")
			.resolve(this.worldId)
			.resolve(this.dimensionId);
	}

	public void saveToDisk() {
		Path dir = storageDir();
		try {
			Files.createDirectories(dir);
		} catch (IOException e) {
			CubismMapClient.LOGGER.warn("Failed to create map cache directory {}", dir, e);
			return;
		}
		for (int f = 0; f < 6; f++) {
			Path file = dir.resolve("face_" + f + ".dat");
			try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(file))))) {
				out.writeInt(MAGIC);
				out.writeInt(VERSION);
				out.writeInt(this.texSize);
				out.writeInt(this.radius);
				int[] buf = this.pixels[f];
				short[] h = this.heights[f];
				boolean[] exp = this.explored[f];
				for (int i = 0; i < buf.length; i++) {
					out.writeBoolean(exp[i]);
					out.writeInt(buf[i]);
					out.writeShort(h[i]);
				}
			} catch (IOException e) {
				CubismMapClient.LOGGER.warn("Failed to save face {} map data", f, e);
			}
		}
		if (this.waypointsDirty) {
			saveWaypoints();
		}
	}

	private void loadFromDisk() {
		Path dir = storageDir();
		if (!Files.isDirectory(dir)) {
			return;
		}
		for (int f = 0; f < 6; f++) {
			Path file = dir.resolve("face_" + f + ".dat");
			if (!Files.isRegularFile(file)) {
				continue;
			}
			try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file))))) {
				int magic = in.readInt();
				int version = in.readInt();
				int size = in.readInt();
				int savedRadius = in.readInt();
				if (magic != MAGIC || version != VERSION || size != this.texSize || savedRadius != this.radius) {
					continue;
				}
				int[] buf = this.pixels[f];
				short[] h = this.heights[f];
				boolean[] exp = this.explored[f];
				for (int i = 0; i < buf.length; i++) {
					boolean isExp = in.readBoolean();
					int argb = in.readInt();
					short ht = in.readShort();
					if (isExp) {
						exp[i] = true;
						buf[i] = argb;
						h[i] = ht;
					}
				}
				this.dirty[f] = true;
			} catch (IOException e) {
				CubismMapClient.LOGGER.warn("Failed to load face {} map data", f, e);
			}
		}
		loadWaypoints();
	}

	private void saveWaypoints() {
		Path dir = storageDir();
		try {
			Files.createDirectories(dir);
			List<String> lines = new ArrayList<>();
			for (Waypoint wp : this.waypoints) {
				lines.add(wp.faceIndex() + "\t" + wp.u() + "\t" + wp.v() + "\t" + wp.color() + "\t" + wp.name().replace('\t', ' ').replace('\n', ' '));
			}
			Files.write(dir.resolve("waypoints.tsv"), lines, StandardCharsets.UTF_8);
			this.waypointsDirty = false;
		} catch (IOException e) {
			CubismMapClient.LOGGER.warn("Failed to save waypoints", e);
		}
	}

	private void loadWaypoints() {
		Path file = storageDir().resolve("waypoints.tsv");
		if (!Files.isRegularFile(file)) {
			return;
		}
		try {
			for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
				String[] parts = line.split("\t", 5);
				if (parts.length == 5) {
					this.waypoints.add(new Waypoint(
						Integer.parseInt(parts[0]),
						Integer.parseInt(parts[1]),
						Integer.parseInt(parts[2]),
						parts[4],
						Integer.parseInt(parts[3])
					));
				}
			}
		} catch (Exception e) {
			CubismMapClient.LOGGER.warn("Failed to load waypoints", e);
		}
	}

	private static String sanitize(String s) {
		return s.replaceAll("[^a-zA-Z0-9._-]", "_");
	}

	@Override
	public void close() {
		saveToDisk();
		for (int f = 0; f < 6; f++) {
			if (this.textures[f] != null) {
				this.textures[f].close();
				this.textures[f] = null;
			}
		}
	}
}
