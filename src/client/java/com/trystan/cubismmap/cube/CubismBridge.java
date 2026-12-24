package com.trystan.cubismmap.cube;

import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Optional reflection bridge to Cubism's {@code dev.cubism.cube.SeamLayout}.
 * Works cleanly even if Cubism is not present or updates minor versions.
 */
public final class CubismBridge {
	/** Cubism's face storage order: UP(0), EAST(1), DOWN(2), WEST(3), SOUTH(4), NORTH(5). */
	public static final Direction[] FACES = {
		Direction.UP, Direction.EAST, Direction.DOWN, Direction.WEST, Direction.SOUTH, Direction.NORTH
	};

	/** Row-major 3x3 rotation matrices turning UP into each face, matching SeamLayout.rotation(Direction). */
	private static final int[][] FACE_ROTATIONS = {
		{ 1,  0,  0,   0,  1,  0,   0,  0,  1}, // UP
		{ 0,  1,  0,  -1,  0,  0,   0,  0,  1}, // EAST
		{-1,  0,  0,   0, -1,  0,   0,  0,  1}, // DOWN
		{ 0, -1,  0,   1,  0,  0,   0,  0,  1}, // WEST
		{ 1,  0,  0,   0,  0, -1,   0,  1,  0}, // SOUTH
		{ 1,  0,  0,   0,  0,  1,   0, -1,  0}, // NORTH
	};

	private static boolean lookupAttempted;
	private static @Nullable Method seamLayoutOfLevel;
	private static @Nullable Method seamLayoutStorageToCube;
	private static @Nullable Field fieldRadius;
	private static @Nullable Field fieldCenterY;
	private static @Nullable Field fieldSurfaceY;
	private static @Nullable Field fieldSpacing;
	private static @Nullable Field fieldNether;

	private CubismBridge() {}

	public record CubeInfo(int radius, int centerY, int surfaceY, int spacing, boolean nether) {
		public int offsetX(int faceIndex) {
			return faceIndex * this.spacing;
		}

		public int faceIndexAt(int storageX) {
			int index = Math.floorDiv(storageX + this.spacing / 2, this.spacing);
			return Math.clamp(index, 0, FACES.length - 1);
		}

		public boolean inFaceSurface(int faceIndex, int storageX, int storageZ) {
			int u = storageX - this.offsetX(faceIndex);
			return Math.abs(u) <= this.radius && Math.abs(storageZ) <= this.radius;
		}

		/** Converts normalized face coordinates (nu, nv) in [-1, 1]^2 on {@code faceIndex} to a 3D point on the unit cube [-1, 1]^3. */
		public static Vector3f faceUvToCube(int faceIndex, float nu, float nv) {
			int[] m = FACE_ROTATIONS[faceIndex];
			return new Vector3f(
				m[0] * nu + m[1] * 1.0F + m[2] * nv,
				m[3] * nu + m[4] * 1.0F + m[5] * nv,
				m[6] * nu + m[7] * 1.0F + m[8] * nv
			);
		}

		/** Outward unit normal of {@code faceIndex} in 3D cube space. */
		public static Vector3f faceNormal(int faceIndex) {
			int[] m = FACE_ROTATIONS[faceIndex];
			return new Vector3f(m[1], m[4], m[7]);
		}

		/** Local +U (east/right on face) unit vector in 3D cube space. */
		public static Vector3f faceRight(int faceIndex) {
			int[] m = FACE_ROTATIONS[faceIndex];
			return new Vector3f(m[0], m[3], m[6]);
		}

		/** Local +V (south/down on face) unit vector in 3D cube space. */
		public static Vector3f faceDown(int faceIndex) {
			int[] m = FACE_ROTATIONS[faceIndex];
			return new Vector3f(m[2], m[5], m[8]);
		}

		public static String faceDisplayName(int faceIndex) {
			return switch (faceIndex) {
				case 0 -> "Top (UP)";
				case 1 -> "East";
				case 2 -> "Bottom (DOWN)";
				case 3 -> "West";
				case 4 -> "South";
				case 5 -> "North";
				default -> "Unknown";
			};
		}

		public static String faceShortLabel(int faceIndex) {
			return switch (faceIndex) {
				case 0 -> "UP";
				case 1 -> "EAST";
				case 2 -> "DOWN";
				case 3 -> "WEST";
				case 4 -> "SOUTH";
				case 5 -> "NORTH";
				default -> "?";
			};
		}

		/** Maps a 3D point on the unit cube back to the closest face's (faceIndex, nu, nv) in [-1, 1]^2. */
		public static FaceHit cubePointToFaceUv(Vector3f p) {
			float ax = Math.abs(p.x);
			float ay = Math.abs(p.y);
			float az = Math.abs(p.z);
			int faceIndex;
			if (ay >= ax && ay >= az) {
				faceIndex = p.y >= 0 ? 0 : 2;
			} else if (ax >= az) {
				faceIndex = p.x >= 0 ? 1 : 3;
			} else {
				faceIndex = p.z >= 0 ? 4 : 5;
			}
			// Transpose of FACE_ROTATIONS[faceIndex] * p
			int[] m = FACE_ROTATIONS[faceIndex];
			float nu = Math.clamp(m[0] * p.x + m[3] * p.y + m[6] * p.z, -1.0F, 1.0F);
			float nv = Math.clamp(m[2] * p.x + m[5] * p.y + m[8] * p.z, -1.0F, 1.0F);
			return new FaceHit(faceIndex, nu, nv);
		}
	}

	public record FaceHit(int faceIndex, float nu, float nv) {}

	public static @Nullable CubeInfo getCubeInfo(@Nullable Level level) {
		if (level == null) {
			return null;
		}
		initReflection();
		if (seamLayoutOfLevel == null) {
			return null;
		}
		try {
			Object layout = seamLayoutOfLevel.invoke(null, level);
			if (layout == null) {
				return null;
			}
			int radius = fieldRadius.getInt(layout);
			int centerY = fieldCenterY.getInt(layout);
			int surfaceY = fieldSurfaceY.getInt(layout);
			int spacing = fieldSpacing.getInt(layout);
			boolean nether = fieldNether.getBoolean(layout);
			return new CubeInfo(radius, centerY, surfaceY, spacing, nether);
		} catch (Throwable ignored) {
			return null;
		}
	}

	public static Vec3 storageToCube(@Nullable Level level, int faceIndex, double sx, double sy, double sz) {
		if (level != null) {
			initReflection();
			if (seamLayoutOfLevel != null && seamLayoutStorageToCube != null) {
				try {
					Object layout = seamLayoutOfLevel.invoke(null, level);
					if (layout != null) {
						return (Vec3) seamLayoutStorageToCube.invoke(layout, faceIndex, sx, sy, sz);
					}
				} catch (Throwable ignored) {
				}
			}
		}
		return new Vec3(sx, sy, sz);
	}

	private static void initReflection() {
		if (lookupAttempted) {
			return;
		}
		lookupAttempted = true;
		try {
			Class<?> cls = Class.forName("dev.cubism.cube.SeamLayout");
			seamLayoutOfLevel = cls.getMethod("of", Level.class);
			seamLayoutStorageToCube = cls.getMethod("storageToCube", int.class, double.class, double.class, double.class);
			fieldRadius = cls.getField("radius");
			fieldCenterY = cls.getField("centerY");
			fieldSurfaceY = cls.getField("surfaceY");
			fieldSpacing = cls.getField("spacing");
			fieldNether = cls.getField("nether");
		} catch (Throwable ignored) {
			seamLayoutOfLevel = null;
		}
	}
}
