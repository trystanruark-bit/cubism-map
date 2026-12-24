package com.trystan.cubismmap.map;

import com.mojang.blaze3d.platform.NativeImage;
import com.trystan.cubismmap.cube.CubismBridge;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Incrementally scans loaded chunks around the player and records JourneyMap-style
 * sprite-sampled surface colors, translucent water depth, and NW slope shading into {@link FaceMapStorage}.
 */
public final class MapScanner {
	private static final int SCAN_RADIUS_CHUNKS = 10;
	private static final int CHUNKS_PER_TICK = 6;
	private static final int NEAR_RESCAN_TICKS = 5;
	private static final long OUTER_RESCAN_INTERVAL_MS = 20000L;

	private @Nullable FaceMapStorage storage;
	private final Long2LongOpenHashMap lastScannedMs = new Long2LongOpenHashMap();
	private final Map<BlockState, Integer> spriteColorCache = new IdentityHashMap<>();
	private int scanCursor;
	private int nearTickCounter;

	public @Nullable FaceMapStorage getStorage() {
		return this.storage;
	}

	public void onTick(Minecraft client) {
		ClientLevel level = client.level;
		LocalPlayer player = client.player;
		if (level == null || player == null) {
			closeStorage();
			return;
		}
		CubismBridge.CubeInfo info = CubismBridge.getCubeInfo(level);
		if (info == null) {
			return;
		}

		String worldId = resolveWorldId(client);
		String dimId = level.dimension().identifier().toString();
		if (this.storage == null || !this.storage.matches(worldId, dimId, info.radius())) {
			closeStorage();
			this.storage = new FaceMapStorage(worldId, dimId, info.radius());
			this.lastScannedMs.clear();
		}

		int centerCx = Mth.floor(player.getX()) >> 4;
		int centerCz = Mth.floor(player.getZ()) >> 4;
		long now = System.currentTimeMillis();

		if (++this.nearTickCounter >= NEAR_RESCAN_TICKS) {
			this.nearTickCounter = 0;
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					int cx = centerCx + dx;
					int cz = centerCz + dz;
					LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
					if (chunk != null) {
						scanChunk(level, chunk, info, this.storage);
						this.lastScannedMs.put(ChunkPos.pack(cx, cz), now);
					}
				}
			}
		}

		int side = SCAN_RADIUS_CHUNKS * 2 + 1;
		int total = side * side;
		int scanned = 0;

		for (int attempt = 0; attempt < total && scanned < CHUNKS_PER_TICK; attempt++) {
			int idx = (this.scanCursor + attempt) % total;
			int dx = (idx % side) - SCAN_RADIUS_CHUNKS;
			int dz = (idx / side) - SCAN_RADIUS_CHUNKS;
			int cx = centerCx + dx;
			int cz = centerCz + dz;
			long key = ChunkPos.pack(cx, cz);
			if (now - this.lastScannedMs.getOrDefault(key, 0L) < OUTER_RESCAN_INTERVAL_MS) {
				continue;
			}
			LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
			if (chunk != null) {
				scanChunk(level, chunk, info, this.storage);
				this.lastScannedMs.put(key, now);
				scanned++;
			}
		}
		this.scanCursor = (this.scanCursor + Math.max(1, scanned)) % total;
	}

	private void scanChunk(ClientLevel level, LevelChunk chunk, CubismBridge.CubeInfo info, FaceMapStorage storage) {
		ChunkPos cpos = chunk.getPos();
		int minX = cpos.getMinBlockX();
		int minZ = cpos.getMinBlockZ();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int minBuildY = level.getMinY();

		for (int lz = 0; lz < 16; lz++) {
			int sz = minZ + lz;
			if (Math.abs(sz) > info.radius()) {
				continue;
			}
			for (int lx = 0; lx < 16; lx++) {
				int sx = minX + lx;
				int face = info.faceIndexAt(sx);
				int u = sx - info.offsetX(face);
				if (Math.abs(u) > info.radius()) {
					continue;
				}
				int topY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz);
				if (topY <= minBuildY) {
					continue;
				}
				pos.set(sx, topY, sz);
				BlockState state = chunk.getBlockState(pos);
				while (pos.getY() > minBuildY && (state.isAir() || state.is(Blocks.LEAF_LITTER) || state.getMapColor(level, pos) == MapColor.NONE)) {
					pos.setY(pos.getY() - 1);
					state = chunk.getBlockState(pos);
				}
				if (state.isAir()) {
					continue;
				}

				int rgb = resolveBlockColor(level, chunk, pos, state);

				// JourneyMap-style NW slope shading
				short h = (short) Math.clamp(pos.getY(), Short.MIN_VALUE + 1, Short.MAX_VALUE);
				short hNorth = storage.getHeightAt(face, u, sz - 1);
				short hWest = storage.getHeightAt(face, u - 1, sz);
				int diff = 0;
				if (hNorth != Short.MIN_VALUE) {
					diff += Math.clamp(h - hNorth, -3, 3);
				}
				if (hWest != Short.MIN_VALUE) {
					diff += Math.clamp(h - hWest, -3, 3);
				}
				float shade = 1.0F + Math.clamp(diff * 0.045F, -0.22F, 0.18F);

				int r = Math.clamp(Math.round(((rgb >> 16) & 0xFF) * shade), 0, 255);
				int g = Math.clamp(Math.round(((rgb >> 8) & 0xFF) * shade), 0, 255);
				int b = Math.clamp(Math.round((rgb & 0xFF) * shade), 0, 255);
				int argb = 0xFF000000 | (r << 16) | (g << 8) | b;
				storage.setSample(face, u, sz, argb, h);
			}
		}
	}

	private int resolveBlockColor(ClientLevel level, LevelChunk chunk, BlockPos.MutableBlockPos pos, BlockState state) {
		if (state.is(Blocks.WATER)) {
			int waterTint = BiomeColors.getAverageWaterColor(level, pos);
			int depth = 0;
			int y = pos.getY() - 1;
			BlockPos.MutableBlockPos below = new BlockPos.MutableBlockPos(pos.getX(), y, pos.getZ());
			BlockState floorState = Blocks.SAND.defaultBlockState();
			while (y > level.getMinY() && depth < 16) {
				BlockState bs = chunk.getBlockState(below);
				if (!bs.is(Blocks.WATER)) {
					floorState = bs;
					break;
				}
				depth++;
				y--;
				below.setY(y);
			}
			int floorRgb = getTintedSpriteColor(level, below, floorState);
			// Blend water over seafloor based on depth (shallow = clear seafloor, deep = rich ocean blue)
			float waterAlpha = Math.clamp(0.45F + depth * 0.032F, 0.45F, 0.88F);
			int wr = (waterTint >> 16) & 0xFF;
			int wg = (waterTint >> 8) & 0xFF;
			int wb = waterTint & 0xFF;
			int fr = (floorRgb >> 16) & 0xFF;
			int fg = (floorRgb >> 8) & 0xFF;
			int fb = floorRgb & 0xFF;
			int r = Math.round(wr * waterAlpha + fr * (1.0F - waterAlpha));
			int g = Math.round(wg * waterAlpha + fg * (1.0F - waterAlpha));
			int b = Math.round(wb * waterAlpha + fb * (1.0F - waterAlpha));
			return (Math.clamp(r, 0, 255) << 16) | (Math.clamp(g, 0, 255) << 8) | Math.clamp(b, 0, 255);
		}
		return getTintedSpriteColor(level, pos, state);
	}

	private int getTintedSpriteColor(ClientLevel level, BlockPos pos, BlockState state) {
		// Grass blocks use dirt as their particle sprite, so sample biome grass color directly
		if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS)
			|| state.is(Blocks.FERN) || state.is(Blocks.LARGE_FERN) || state.is(Blocks.SUGAR_CANE) || state.is(Blocks.VINE)) {
			return scaleRgb(BiomeColors.getAverageGrassColor(level, pos), 0.92F);
		}
		if (state.is(BlockTags.LEAVES)) {
			if (state.is(Blocks.SPRUCE_LEAVES)) {
				return 0x4E7D4E;
			}
			if (state.is(Blocks.BIRCH_LEAVES)) {
				return 0x6F9448;
			}
			if (state.is(Blocks.CHERRY_LEAVES)) {
				return 0xEE9EBC;
			}
			if (state.is(Blocks.AZALEA_LEAVES) || state.is(Blocks.FLOWERING_AZALEA_LEAVES)) {
				return 0x638636;
			}
			return scaleRgb(BiomeColors.getAverageFoliageColor(level, pos), 0.84F);
		}
		if (state.is(Blocks.SNOW) || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.POWDER_SNOW)) {
			return 0xEFF5FA;
		}
		return getBaseSpriteColor(level, pos, state);
	}

	private static int scaleRgb(int rgb, float factor) {
		int r = Math.clamp(Math.round(((rgb >> 16) & 0xFF) * factor), 0, 255);
		int g = Math.clamp(Math.round(((rgb >> 8) & 0xFF) * factor), 0, 255);
		int b = Math.clamp(Math.round((rgb & 0xFF) * factor), 0, 255);
		return (r << 16) | (g << 8) | b;
	}

	private int getBaseSpriteColor(ClientLevel level, BlockPos pos, BlockState state) {
		Integer cached = this.spriteColorCache.get(state);
		if (cached != null) {
			return cached;
		}
		int rgb = computeSpriteAverageRgb(state);
		if (rgb < 0) {
			rgb = state.getMapColor(level, pos).col;
		}
		this.spriteColorCache.put(state, rgb);
		return rgb;
	}

	private static int computeSpriteAverageRgb(BlockState state) {
		try {
			TextureAtlasSprite sprite = Minecraft.getInstance().getModelManager()
				.getBlockStateModelSet()
				.getParticleMaterial(state)
				.sprite();
			NativeImage img = sprite.contents().originalImage;
			if (img == null) {
				return -1;
			}
			int w = Math.min(img.getWidth(), 16);
			int h = Math.min(img.getHeight(), 16);
			long sumR = 0;
			long sumG = 0;
			long sumB = 0;
			long count = 0;
			for (int y = 0; y < h; y++) {
				for (int x = 0; x < w; x++) {
					int argb = img.getPixel(x, y);
					int a = (argb >>> 24) & 0xFF;
					if (a > 32) {
						sumR += (argb >> 16) & 0xFF;
						sumG += (argb >> 8) & 0xFF;
						sumB += argb & 0xFF;
						count++;
					}
				}
			}
			if (count == 0) {
				return -1;
			}
			int r = (int) (sumR / count);
			int g = (int) (sumG / count);
			int b = (int) (sumB / count);
			return (r << 16) | (g << 8) | b;
		} catch (Throwable ignored) {
			return -1;
		}
	}

	private static String resolveWorldId(Minecraft client) {
		if (client.getSingleplayerServer() != null) {
			var server = client.getSingleplayerServer();
			String folder = server.getWorldPath(LevelResource.ROOT).getParent().getFileName().toString();
			long seed = server.overworld().getSeed();
			return "sp_" + folder + "_" + Long.toHexString(seed);
		}
		if (client.getCurrentServer() != null) {
			return "mp_" + client.getCurrentServer().ip + "_" + client.getCurrentServer().name;
		}
		return "unknown";
	}

	public void saveIfPresent() {
		if (this.storage != null) {
			this.storage.saveToDisk();
		}
	}

	public void closeStorage() {
		if (this.storage != null) {
			this.storage.close();
			this.storage = null;
		}
		this.lastScannedMs.clear();
		this.spriteColorCache.clear();
	}
}
