package com.trystan.cubismmap.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.trystan.cubismmap.CubismMapClient;
import com.trystan.cubismmap.cube.CubismBridge;
import com.trystan.cubismmap.map.FaceMapStorage;
import com.trystan.cubismmap.map.Waypoint;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Interactive Cubism planet map screen:
 * - Opens in a top-down 2D view of the player's current face.
 * - Left-click & drag anywhere (or on the sides) to rotate the 3D cube planet and see all 6 faces.
 * - Right-click & drag to pan; scroll wheel to zoom; double-click a face to snap flat 2D onto it.
 */
public final class CubeMapScreen extends Screen {
	private static final int GRID_DIVS = 24;
	private static final float EYE_DISTANCE = 6.0F;
	private static final float DRAG_ROTATE_SPEED = 0.0085F;
	private static final float SNAP_DURATION_MS = 220.0F;
	private static final Vector3f LIGHT_DIR = new Vector3f(-0.35F, 0.55F, 0.75F).normalize();
	private static final int[] WAYPOINT_PALETTE = {0xFFFFD83A, 0xFF4AEDD9, 0xFFFF5555, 0xFF7BFF6B, 0xFFE073FF};

	private static @Nullable Quaternionf savedOrientation;
	private static float savedZoom = 1.0F;
	private static float savedPanX = 0.0F;
	private static float savedPanY = 0.0F;
	private static boolean savedShowDayNight = false;

	private final FaceMapStorage storage;
	private final CubismBridge.CubeInfo cubeInfo;

	private final Quaternionf orientation = new Quaternionf();
	private @Nullable Quaternionf snapStart;
	private @Nullable Quaternionf snapTarget;
	private long snapStartMs;

	private float zoom = 1.0F;
	private float panX = 0.0F;
	private float panY = 0.0F;
	private int activeFace = 0;

	private boolean draggingRotate;
	private boolean rolling;
	private boolean draggingPan;
	private double rightPressX;
	private double rightPressY;
	private boolean rightDragMoved;
	private int waypointColorIdx;

	private @Nullable HoverResult currentHover;
	private int editingWaypointIndex = -1;
	private @Nullable EditBox waypointNameBox;
	private @Nullable EditBox waypointUBox;
	private @Nullable EditBox waypointVBox;
	private @Nullable Button editorFaceBtn;
	private Button @Nullable [] editorButtons;
	private int editorColorIdx;
	private int editorFaceIdx;

	// Right-click context menu
	private boolean contextMenuOpen;
	private int contextMenuX;
	private int contextMenuY;
	private int contextFace;
	private int contextU;
	private int contextV;
	private @Nullable Button ctxMakeWpBtn;
	private @Nullable Button ctxCopyLocBtn;
	private @Nullable Button ctxTeleportBtn;
	private @Nullable Button dayNightToggleBtn;
	private boolean showDayNight = false;
	private @Nullable String statusToast;
	private long statusToastUntilMs;

	private record HoverResult(int faceIndex, float nu, float nv, int u, int v) {}

	public CubeMapScreen(FaceMapStorage storage, CubismBridge.CubeInfo cubeInfo) {
		super(Component.literal("Cubism Planet Map"));
		this.storage = storage;
		this.cubeInfo = cubeInfo;

		if (savedOrientation != null) {
			this.orientation.set(savedOrientation);
			this.zoom = savedZoom;
			this.panX = savedPanX;
			this.panY = savedPanY;
			this.showDayNight = savedShowDayNight;
		} else {
			LocalPlayer player = Minecraft.getInstance().player;
			if (player != null) {
				int sx = Mth.floor(player.getX());
				this.activeFace = cubeInfo.faceIndexAt(sx);
			}
			this.orientation.set(faceSnapOrientation(this.activeFace));
		}
	}

	@Override
	public void removed() {
		savedOrientation = new Quaternionf(this.orientation);
		savedZoom = this.zoom;
		savedPanX = this.panX;
		savedPanY = this.panY;
		savedShowDayNight = this.showDayNight;
		super.removed();
	}

	@Override
	protected void init() {
		int btnY = this.height - 26;
		int x = 8;
		for (int f = 0; f < 6; f++) {
			final int faceIdx = f;
			String label = CubismBridge.CubeInfo.faceShortLabel(f);
			int w = Math.max(36, this.font.width(label) + 12);
			this.addRenderableWidget(Button.builder(Component.literal(label), btn -> snapToFace(faceIdx))
				.bounds(x, btnY, w, 20)
				.build());
			x += w + 4;
		}

		int rightX = this.width - 8;
		int wpW = 80;
		rightX -= wpW;
		this.addRenderableWidget(Button.builder(Component.literal("+ Waypoint"), btn -> addWaypointAtHoverOrPlayer())
			.bounds(rightX, btnY, wpW, 20)
			.build());

		rightX -= 92;
		this.addRenderableWidget(Button.builder(Component.literal("Center Player"), btn -> centerOnPlayer())
			.bounds(rightX, btnY, 88, 20)
			.build());

		rightX -= 92;
		this.dayNightToggleBtn = Button.builder(Component.literal(dayNightButtonText()), btn -> {
			this.showDayNight = !this.showDayNight;
			btn.setMessage(Component.literal(dayNightButtonText()));
		}).bounds(rightX, btnY, 88, 20).build();
		this.addRenderableWidget(this.dayNightToggleBtn);

		// Right-click context menu buttons (hidden until right-click)
		this.ctxMakeWpBtn = Button.builder(Component.literal("Make Waypoint"), btn -> contextMakeWaypoint())
			.bounds(0, 0, 108, 18).build();
		this.ctxCopyLocBtn = Button.builder(Component.literal("Copy Location"), btn -> contextCopyLocation())
			.bounds(0, 0, 108, 18).build();
		this.ctxTeleportBtn = Button.builder(Component.literal("Teleport Here"), btn -> contextTeleportHere())
			.bounds(0, 0, 108, 18).build();
		this.addRenderableWidget(this.ctxMakeWpBtn);
		this.addRenderableWidget(this.ctxCopyLocBtn);
		this.addRenderableWidget(this.ctxTeleportBtn);
		closeContextMenu();

		// Inline Waypoint Editor widgets (hidden unless editingWaypointIndex >= 0)
		int edX = 14;
		int edY = this.height - 122;
		this.waypointNameBox = new EditBox(this.font, edX, edY, 148, 18, Component.literal("Waypoint Name"));
		this.waypointNameBox.setMaxLength(32);
		this.addRenderableWidget(this.waypointNameBox);

		Button colorBtn = Button.builder(Component.literal("Color"), btn -> cycleEditorColor())
			.bounds(edX + 152, edY - 1, 46, 20).build();

		this.waypointUBox = new EditBox(this.font, edX + 16, edY + 23, 52, 18, Component.literal("U"));
		this.waypointUBox.setMaxLength(7);
		this.addRenderableWidget(this.waypointUBox);

		this.waypointVBox = new EditBox(this.font, edX + 86, edY + 23, 52, 18, Component.literal("V"));
		this.waypointVBox.setMaxLength(7);
		this.addRenderableWidget(this.waypointVBox);

		this.editorFaceBtn = Button.builder(Component.literal("UP"), btn -> cycleEditorFace())
			.bounds(edX + 142, edY + 22, 56, 20).build();

		Button saveBtn = Button.builder(Component.literal("Save"), btn -> saveEditingWaypoint())
			.bounds(edX, edY + 46, 58, 20).build();
		Button deleteBtn = Button.builder(Component.literal("Delete"), btn -> deleteEditingWaypoint())
			.bounds(edX + 62, edY + 46, 62, 20).build();
		Button cancelBtn = Button.builder(Component.literal("Close"), btn -> closeWaypointEditor())
			.bounds(edX + 128, edY + 46, 58, 20).build();

		this.addRenderableWidget(colorBtn);
		this.addRenderableWidget(this.editorFaceBtn);
		this.addRenderableWidget(saveBtn);
		this.addRenderableWidget(deleteBtn);
		this.addRenderableWidget(cancelBtn);
		this.editorButtons = new Button[] {colorBtn, this.editorFaceBtn, saveBtn, deleteBtn, cancelBtn};
		updateEditorVisibility();
	}

	private String dayNightButtonText() {
		return this.showDayNight ? "Day/Night: ON" : "Day/Night: OFF";
	}

	// Matches dev.cubism.time.CubeTime: sun orbits in the plane normal to (1, 1, 1)
	private static final float[] SUN_U = {
		(float) (-1.0 / Math.sqrt(6.0)),
		(float) (2.0 / Math.sqrt(6.0)),
		(float) (-1.0 / Math.sqrt(6.0))
	};
	private static final float[] SUN_V = {
		(float) (-1.0 / Math.sqrt(2.0)),
		0.0F,
		(float) (1.0 / Math.sqrt(2.0))
	};

	private Vector3f computeSunDirection() {
		var level = Minecraft.getInstance().level;
		long ticks = 6000L;
		if (level != null) {
			ticks = level.dimensionType().defaultClock()
				.map(clock -> level.clockManager().getInstance(clock).totalTicks())
				.orElse(level.getOverworldClockTime());
		}
		double angle = ((ticks - 6000.0) / 24000.0) * (2.0 * Math.PI);
		float c = (float) Math.cos(angle);
		float s = (float) Math.sin(angle);
		return new Vector3f(
			c * SUN_U[0] + s * SUN_V[0],
			c * SUN_U[1] + s * SUN_V[1],
			c * SUN_U[2] + s * SUN_V[2]
		).normalize();
	}

	private static int computeDayNightVertexTint(int faceIndex, float nu, float nv, Vector3f sunDir) {
		Vector3f p = CubismBridge.CubeInfo.faceUvToCube(faceIndex, nu, nv).normalize();
		float dot = p.dot(sunDir);
		if (dot > 0.18F) {
			float boost = Math.min(1.0F, 0.90F + dot * 0.12F);
			return ARGB(255, Math.round(255 * boost), Math.round(252 * boost), Math.round(240 * boost));
		} else if (dot >= -0.18F) {
			// Smooth twilight terminator gradient (night -> warm amber sunset/sunrise -> daylight)
			float t = (dot + 0.18F) / 0.36F;
			if (t < 0.5F) {
				float k = t * 2.0F;
				int r = Math.round(Mth.lerp(k, 72, 235));
				int g = Math.round(Mth.lerp(k, 82, 145));
				int b = Math.round(Mth.lerp(k, 145, 110));
				return ARGB(255, r, g, b);
			} else {
				float k = (t - 0.5F) * 2.0F;
				int r = Math.round(Mth.lerp(k, 235, 255));
				int g = Math.round(Mth.lerp(k, 145, 245));
				int b = Math.round(Mth.lerp(k, 110, 225));
				return ARGB(255, r, g, b);
			}
		} else {
			float depth = Math.min(1.0F, (-dot - 0.18F) / 0.65F);
			int r = Math.round(Mth.lerp(depth, 72, 42));
			int g = Math.round(Mth.lerp(depth, 82, 50));
			int b = Math.round(Mth.lerp(depth, 145, 105));
			return ARGB(255, r, g, b);
		}
	}

	private void drawCelestialBody(GuiGraphicsExtractor graphics, Matrix3f view, Vector3f dir, float cx, float cy, float halfScale, boolean isSun) {
		Vector3f p = view.transform(new Vector3f(dir).mul(2.35F));
		float persp = EYE_DISTANCE / (EYE_DISTANCE - p.z);
		if (persp <= 0.0F) {
			return;
		}
		int sx = Math.round(cx + p.x * halfScale * persp);
		int sy = Math.round(cy - p.y * halfScale * persp);
		int size = Math.max(7, Math.round(13.5F * persp * Math.min(1.4F, this.zoom)));
		if (isSun) {
			graphics.fill(sx - size - 6, sy - size - 6, sx + size + 6, sy + size + 6, 0x28FFD54F);
			graphics.fill(sx - size - 3, sy - size - 3, sx + size + 3, sy + size + 3, 0x55FFE066);
			graphics.fill(sx - size, sy - size, sx + size, sy + size, 0xFFFFE066);
			graphics.fill(sx - size + 3, sy - size + 3, sx + size - 3, sy + size - 3, 0xFFFFF7B2);
		} else {
			graphics.fill(sx - size - 5, sy - size - 5, sx + size + 5, sy + size + 5, 0x24A8C8FF);
			graphics.fill(sx - size - 2, sy - size - 2, sx + size + 2, sy + size + 2, 0x44C8DCFF);
			graphics.fill(sx - size, sy - size, sx + size, sy + size, 0xFFD8E8FF);
			graphics.fill(sx - size + 3, sy - size + 3, sx + size - 3, sy + size - 3, 0xFFF2F7FF);
		}
	}

	private boolean canPlayerTeleport() {
		LocalPlayer player = Minecraft.getInstance().player;
		return player != null && player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
	}

	private void openContextMenu(int mx, int my, int face, int u, int v) {
		this.contextMenuOpen = true;
		this.contextFace = face;
		this.contextU = u;
		this.contextV = v;
		boolean canTp = canPlayerTeleport();
		int menuW = 112;
		int menuH = canTp ? 60 : 40;
		this.contextMenuX = Math.clamp(mx, 4, Math.max(4, this.width - menuW - 4));
		this.contextMenuY = Math.clamp(my, 24, Math.max(24, this.height - 36 - menuH));

		int bx = this.contextMenuX + 2;
		int by = this.contextMenuY + 2;
		if (this.ctxMakeWpBtn != null) {
			this.ctxMakeWpBtn.setPosition(bx, by);
			this.ctxMakeWpBtn.setVisible(true);
			this.ctxMakeWpBtn.active = true;
		}
		if (this.ctxCopyLocBtn != null) {
			this.ctxCopyLocBtn.setPosition(bx, by + 19);
			this.ctxCopyLocBtn.setVisible(true);
			this.ctxCopyLocBtn.active = true;
		}
		if (this.ctxTeleportBtn != null) {
			this.ctxTeleportBtn.setPosition(bx, by + 38);
			this.ctxTeleportBtn.setVisible(canTp);
			this.ctxTeleportBtn.active = canTp;
		}
	}

	private void closeContextMenu() {
		this.contextMenuOpen = false;
		if (this.ctxMakeWpBtn != null) {
			this.ctxMakeWpBtn.setVisible(false);
			this.ctxMakeWpBtn.active = false;
		}
		if (this.ctxCopyLocBtn != null) {
			this.ctxCopyLocBtn.setVisible(false);
			this.ctxCopyLocBtn.active = false;
		}
		if (this.ctxTeleportBtn != null) {
			this.ctxTeleportBtn.setVisible(false);
			this.ctxTeleportBtn.active = false;
		}
	}

	private void contextMakeWaypoint() {
		int color = WAYPOINT_PALETTE[this.waypointColorIdx++ % WAYPOINT_PALETTE.length];
		String name = CubismBridge.CubeInfo.faceShortLabel(this.contextFace) + " (" + this.contextU + ", " + this.contextV + ")";
		this.storage.addWaypoint(new Waypoint(this.contextFace, this.contextU, this.contextV, name, color));
		openWaypointEditor(this.storage.waypoints().size() - 1);
		closeContextMenu();
	}

	private int resolveSafeSurfaceY(int face, int u, int v, int extraOffset) {
		short h = this.storage.getHeightAt(face, u, v);
		int minSafe = this.cubeInfo.surfaceY() - 16;
		int maxSafe = this.cubeInfo.surfaceY() + 256;
		if (h != Short.MIN_VALUE && h >= minSafe && h <= maxSafe) {
			return h + extraOffset;
		}
		return this.cubeInfo.surfaceY() + 4;
	}

	private void contextCopyLocation() {
		int sx = this.cubeInfo.offsetX(this.contextFace) + this.contextU;
		int sz = this.contextV;
		int sy = resolveSafeSurfaceY(this.contextFace, this.contextU, this.contextV, 1);
		Vec3 cube = CubismBridge.storageToCube(Minecraft.getInstance().level, this.contextFace, sx + 0.5, sy, sz + 0.5);
		int cx = Math.round((float) cube.x);
		int cy = Math.round((float) cube.y);
		int cz = Math.round((float) cube.z);
		String coords = cx + " " + cy + " " + cz;
		Minecraft.getInstance().keyboardHandler.setClipboard(coords);
		this.statusToast = "Copied: " + CubismBridge.CubeInfo.faceShortLabel(this.contextFace) + " -> " + coords;
		this.statusToastUntilMs = Util.getMillis() + 2500L;
		closeContextMenu();
	}

	private void contextTeleportHere() {
		LocalPlayer player = Minecraft.getInstance().player;
		if (player != null && canPlayerTeleport()) {
			int sx = this.cubeInfo.offsetX(this.contextFace) + this.contextU;
			int sz = this.contextV;
			int sy = resolveSafeSurfaceY(this.contextFace, this.contextU, this.contextV, 2);
			Vec3 cube = CubismBridge.storageToCube(Minecraft.getInstance().level, this.contextFace, sx + 0.5, sy, sz + 0.5);
			int cx = Math.round((float) cube.x);
			int cy = Math.round((float) cube.y);
			int cz = Math.round((float) cube.z);
			player.connection.sendCommand("tp @s " + cx + " " + cy + " " + cz);
			closeContextMenu();
			this.onClose();
			return;
		}
		closeContextMenu();
	}

	private void updateEditorVisibility() {
		boolean visible = this.editingWaypointIndex >= 0 && this.editingWaypointIndex < this.storage.waypoints().size();
		if (this.waypointNameBox != null) {
			this.waypointNameBox.setVisible(visible);
			this.waypointNameBox.setEditable(visible);
		}
		if (this.waypointUBox != null) {
			this.waypointUBox.setVisible(visible);
			this.waypointUBox.setEditable(visible);
		}
		if (this.waypointVBox != null) {
			this.waypointVBox.setVisible(visible);
			this.waypointVBox.setEditable(visible);
		}
		if (this.editorButtons != null) {
			for (Button b : this.editorButtons) {
				b.setVisible(visible);
				b.active = visible;
			}
		}
	}

	private void openWaypointEditor(int index) {
		if (index < 0 || index >= this.storage.waypoints().size()) {
			return;
		}
		this.editingWaypointIndex = index;
		Waypoint wp = this.storage.waypoints().get(index);
		this.editorFaceIdx = wp.faceIndex();
		if (this.waypointNameBox != null) {
			this.waypointNameBox.setValue(wp.name());
			this.setFocused(this.waypointNameBox);
		}
		if (this.waypointUBox != null) {
			this.waypointUBox.setValue(Integer.toString(wp.u()));
		}
		if (this.waypointVBox != null) {
			this.waypointVBox.setValue(Integer.toString(wp.v()));
		}
		if (this.editorFaceBtn != null) {
			this.editorFaceBtn.setMessage(Component.literal(CubismBridge.CubeInfo.faceShortLabel(this.editorFaceIdx)));
		}
		this.editorColorIdx = 0;
		for (int i = 0; i < WAYPOINT_PALETTE.length; i++) {
			if (WAYPOINT_PALETTE[i] == wp.color()) {
				this.editorColorIdx = i;
				break;
			}
		}
		updateEditorVisibility();
	}

	private void cycleEditorFace() {
		this.editorFaceIdx = (this.editorFaceIdx + 1) % 6;
		if (this.editorFaceBtn != null) {
			this.editorFaceBtn.setMessage(Component.literal(CubismBridge.CubeInfo.faceShortLabel(this.editorFaceIdx)));
		}
	}

	private void cycleEditorColor() {
		this.editorColorIdx = (this.editorColorIdx + 1) % WAYPOINT_PALETTE.length;
		if (this.editingWaypointIndex >= 0 && this.editingWaypointIndex < this.storage.waypoints().size()) {
			Waypoint wp = this.storage.waypoints().get(this.editingWaypointIndex);
			this.storage.updateWaypoint(this.editingWaypointIndex, buildEditedWaypoint(wp));
		}
	}

	private Waypoint buildEditedWaypoint(Waypoint fallback) {
		String name = this.waypointNameBox != null ? this.waypointNameBox.getValue().trim() : fallback.name();
		if (name.isEmpty()) {
			name = fallback.name();
		}
		int r = this.cubeInfo.radius();
		int u = parseClamped(this.waypointUBox != null ? this.waypointUBox.getValue() : "", fallback.u(), -r, r);
		int v = parseClamped(this.waypointVBox != null ? this.waypointVBox.getValue() : "", fallback.v(), -r, r);
		return new Waypoint(this.editorFaceIdx, u, v, name, WAYPOINT_PALETTE[this.editorColorIdx]);
	}

	private static int parseClamped(String text, int fallback, int min, int max) {
		try {
			return Math.clamp(Integer.parseInt(text.trim()), min, max);
		} catch (NumberFormatException ignored) {
			return fallback;
		}
	}

	private void saveEditingWaypoint() {
		if (this.editingWaypointIndex >= 0 && this.editingWaypointIndex < this.storage.waypoints().size()) {
			Waypoint wp = this.storage.waypoints().get(this.editingWaypointIndex);
			this.storage.updateWaypoint(this.editingWaypointIndex, buildEditedWaypoint(wp));
		}
		closeWaypointEditor();
	}

	private void deleteEditingWaypoint() {
		if (this.editingWaypointIndex >= 0 && this.editingWaypointIndex < this.storage.waypoints().size()) {
			this.storage.removeWaypoint(this.editingWaypointIndex);
		}
		closeWaypointEditor();
	}

	private void closeWaypointEditor() {
		this.editingWaypointIndex = -1;
		updateEditorVisibility();
	}

	private void centerOnPlayer() {
		LocalPlayer player = Minecraft.getInstance().player;
		if (player != null) {
			int face = this.cubeInfo.faceIndexAt(Mth.floor(player.getX()));
			snapToFace(face);
		}
		this.panX = 0.0F;
		this.panY = 0.0F;
		this.zoom = 1.0F;
	}

	private void snapToFace(int faceIndex) {
		this.activeFace = faceIndex;
		this.snapStart = new Quaternionf(this.orientation);
		this.snapTarget = faceSnapOrientation(faceIndex);
		this.snapStartMs = Util.getMillis();
		this.panX = 0.0F;
		this.panY = 0.0F;
	}

	private static Quaternionf faceSnapOrientation(int faceIndex) {
		Vector3f right = CubismBridge.CubeInfo.faceRight(faceIndex);
		Vector3f down = CubismBridge.CubeInfo.faceDown(faceIndex);
		Vector3f normal = CubismBridge.CubeInfo.faceNormal(faceIndex);
		Matrix3f m = new Matrix3f()
			.setRow(0, right)
			.setRow(1, new Vector3f(down).negate())
			.setRow(2, normal);
		return new Quaternionf().setFromNormalized(m);
	}

	private void addWaypointAtHoverOrPlayer() {
		int face;
		int u;
		int v;
		if (this.currentHover != null) {
			face = this.currentHover.faceIndex();
			u = this.currentHover.u();
			v = this.currentHover.v();
		} else {
			LocalPlayer player = Minecraft.getInstance().player;
			if (player == null) {
				return;
			}
			int sx = Mth.floor(player.getX());
			int sz = Mth.floor(player.getZ());
			face = this.cubeInfo.faceIndexAt(sx);
			u = Math.clamp(sx - this.cubeInfo.offsetX(face), -this.cubeInfo.radius(), this.cubeInfo.radius());
			v = Math.clamp(sz, -this.cubeInfo.radius(), this.cubeInfo.radius());
		}
		int color = WAYPOINT_PALETTE[this.waypointColorIdx++ % WAYPOINT_PALETTE.length];
		String name = CubismBridge.CubeInfo.faceShortLabel(face) + " (" + u + ", " + v + ")";
		this.storage.addWaypoint(new Waypoint(face, u, v, name, color));
		openWaypointEditor(this.storage.waypoints().size() - 1);
	}

	private float baseCubeHalfSize() {
		return Math.min(this.width, this.height - 56) * 0.36F * this.zoom;
	}

	private float centerX() {
		return this.width * 0.5F + this.panX;
	}

	private float centerY() {
		return (this.height - 28) * 0.5F + this.panY;
	}

	private void updateSnap() {
		if (this.snapStart != null && this.snapTarget != null) {
			float t = (Util.getMillis() - this.snapStartMs) / SNAP_DURATION_MS;
			if (t >= 1.0F) {
				this.orientation.set(this.snapTarget);
				this.snapStart = null;
				this.snapTarget = null;
			} else {
				float smooth = t * t * (3.0F - 2.0F * t);
				this.orientation.set(this.snapStart).slerp(this.snapTarget, smooth);
			}
		}
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		int mouseX = graphics.mouseX();
		int mouseY = graphics.mouseY();
		updateSnap();

		// Deep space backdrop
		graphics.fill(0, 0, this.width, this.height, 0xFF070A12);
		drawStars(graphics);

		Matrix3f view = new Matrix3f().set(this.orientation);
		float halfScale = baseCubeHalfSize();
		float cx = centerX();
		float cy = centerY();

		// Collect visible faces (back-face culled in perspective)
		List<Integer> visibleFaces = new ArrayList<>(6);
		for (int f = 0; f < 6; f++) {
			Vector3f n = view.transform(CubismBridge.CubeInfo.faceNormal(f), new Vector3f());
			if (n.z * EYE_DISTANCE > 1.0F) {
				visibleFaces.add(f);
			}
		}
		// Painter's sort: furthest face first
		visibleFaces.sort((f1, f2) -> {
			float z1 = view.transform(CubismBridge.CubeInfo.faceNormal(f1), new Vector3f()).z;
			float z2 = view.transform(CubismBridge.CubeInfo.faceNormal(f2), new Vector3f()).z;
			return Float.compare(z1, z2);
		});

		Matrix3x2f pose = new Matrix3x2f(graphics.pose());
		ScreenRectangle bounds = new ScreenRectangle(0, 0, this.width, this.height);
		Vector3f sunDir = this.showDayNight ? computeSunDirection() : null;
		Vector3f moonDir = sunDir != null ? new Vector3f(sunDir).negate() : null;

		// Draw Sun/Moon behind the cube if their view Z < 0
		if (sunDir != null) {
			if (view.transform(sunDir, new Vector3f()).z < 0.0F) {
				drawCelestialBody(graphics, view, sunDir, cx, cy, halfScale, true);
			}
			if (view.transform(moonDir, new Vector3f()).z < 0.0F) {
				drawCelestialBody(graphics, view, moonDir, cx, cy, halfScale, false);
			}
		}

		// Render each visible face with a 24x24 textured grid with per-vertex lighting
		for (int f : visibleFaces) {
			TextureResources tex = this.storage.getOrUploadTexture(f);
			if (tex == null) {
				continue;
			}
			Vector3f n = view.transform(CubismBridge.CubeInfo.faceNormal(f), new Vector3f());
			float light = Math.clamp(0.76F + 0.24F * Math.max(0.0F, n.dot(LIGHT_DIR)), 0.65F, 1.0F);
			int baseTint = ARGB(255, Math.round(255 * light), Math.round(255 * light), Math.round(255 * light));

			float[] quads = new float[GRID_DIVS * GRID_DIVS * 8];
			float[] uvs = new float[GRID_DIVS * GRID_DIVS * 8];
			int[] vertColors = new int[GRID_DIVS * GRID_DIVS * 4];
			int qIdx = 0;

			for (int gy = 0; gy < GRID_DIVS; gy++) {
				float v0 = -1.0F + 2.0F * gy / GRID_DIVS;
				float v1 = -1.0F + 2.0F * (gy + 1) / GRID_DIVS;
				float tv0 = (float) gy / GRID_DIVS;
				float tv1 = (float) (gy + 1) / GRID_DIVS;
				for (int gx = 0; gx < GRID_DIVS; gx++) {
					float u0 = -1.0F + 2.0F * gx / GRID_DIVS;
					float u1 = -1.0F + 2.0F * (gx + 1) / GRID_DIVS;
					float tu0 = (float) gx / GRID_DIVS;
					float tu1 = (float) (gx + 1) / GRID_DIVS;

					projectFacePoint(view, f, u0, v0, cx, cy, halfScale, quads, qIdx * 8);
					projectFacePoint(view, f, u0, v1, cx, cy, halfScale, quads, qIdx * 8 + 2);
					projectFacePoint(view, f, u1, v1, cx, cy, halfScale, quads, qIdx * 8 + 4);
					projectFacePoint(view, f, u1, v0, cx, cy, halfScale, quads, qIdx * 8 + 6);

					uvs[qIdx * 8] = tu0;     uvs[qIdx * 8 + 1] = tv0;
					uvs[qIdx * 8 + 2] = tu0; uvs[qIdx * 8 + 3] = tv1;
					uvs[qIdx * 8 + 4] = tu1; uvs[qIdx * 8 + 5] = tv1;
					uvs[qIdx * 8 + 6] = tu1; uvs[qIdx * 8 + 7] = tv0;

					if (sunDir != null) {
						vertColors[qIdx * 4]     = computeDayNightVertexTint(f, u0, v0, sunDir);
						vertColors[qIdx * 4 + 1] = computeDayNightVertexTint(f, u0, v1, sunDir);
						vertColors[qIdx * 4 + 2] = computeDayNightVertexTint(f, u1, v1, sunDir);
						vertColors[qIdx * 4 + 3] = computeDayNightVertexTint(f, u1, v0, sunDir);
					} else {
						vertColors[qIdx * 4]     = baseTint;
						vertColors[qIdx * 4 + 1] = baseTint;
						vertColors[qIdx * 4 + 2] = baseTint;
						vertColors[qIdx * 4 + 3] = baseTint;
					}
					qIdx++;
				}
			}

			graphics.guiRenderState.addGuiElement(new TexturedQuadsRenderState(
				pose, quads, uvs, vertColors, TextureSetup.singleTexture(tex.textureView(), tex.sampler()), bounds
			));

			// Subtle face border highlight
			drawFaceBorder(graphics, pose, view, f, cx, cy, halfScale, bounds);
		}

		// Draw Sun/Moon in front of the cube if their view Z >= 0
		if (sunDir != null) {
			if (view.transform(sunDir, new Vector3f()).z >= 0.0F) {
				drawCelestialBody(graphics, view, sunDir, cx, cy, halfScale, true);
			}
			if (view.transform(moonDir, new Vector3f()).z >= 0.0F) {
				drawCelestialBody(graphics, view, moonDir, cx, cy, halfScale, false);
			}
		}

		// Face labels
		for (int f : visibleFaces) {
			Vector3f n = view.transform(CubismBridge.CubeInfo.faceNormal(f), new Vector3f());
			if (n.z > 0.28F) {
				float[] p = new float[2];
				projectFacePoint(view, f, 0.0F, -0.88F, cx, cy, halfScale, p, 0);
				int alpha = Math.clamp(Math.round((n.z - 0.28F) / 0.45F * 220.0F), 0, 220);
				int col = (alpha << 24) | 0xD8E4FF;
				graphics.centeredText(this.font, CubismBridge.CubeInfo.faceShortLabel(f), Math.round(p[0]), Math.round(p[1]) - 4, col);
			}
		}

		// Waypoints on visible faces
		List<Waypoint> waypoints = this.storage.waypoints();
		for (int i = 0; i < waypoints.size(); i++) {
			Waypoint wp = waypoints.get(i);
			if (!visibleFaces.contains(wp.faceIndex())) {
				continue;
			}
			float nu = (float) wp.u() / this.cubeInfo.radius();
			float nv = (float) wp.v() / this.cubeInfo.radius();
			float[] p = new float[2];
			projectFacePoint(view, wp.faceIndex(), nu, nv, cx, cy, halfScale, p, 0);
			int px = Math.round(p[0]);
			int py = Math.round(p[1]);
			boolean selected = i == this.editingWaypointIndex;
			int borderCol = selected ? 0xFFFFFFFF : 0xFF000000;
			graphics.fill(px - 5, py - 5, px + 6, py + 6, borderCol);
			graphics.fill(px - 3, py - 3, px + 4, py + 4, wp.color());
			if (selected || Math.hypot(mouseX - px, mouseY - py) < 12) {
				graphics.text(this.font, wp.name(), px + 8, py - 4, 0xFFFFFFFF, true);
			}
		}

		// Live player marker
		LocalPlayer player = Minecraft.getInstance().player;
		if (player != null) {
			int sx = Mth.floor(player.getX());
			int sz = Mth.floor(player.getZ());
			int pFace = this.cubeInfo.faceIndexAt(sx);
			if (visibleFaces.contains(pFace)) {
				float u = (float) (player.getX() - this.cubeInfo.offsetX(pFace));
				float v = (float) player.getZ();
				float nu = Math.clamp(u / this.cubeInfo.radius(), -1.0F, 1.0F);
				float nv = Math.clamp(v / this.cubeInfo.radius(), -1.0F, 1.0F);
				float[] p = new float[2];
				projectFacePoint(view, pFace, nu, nv, cx, cy, halfScale, p, 0);

				// Compute forward direction projected onto screen
				float yawRad = (float) Math.toRadians(player.getYRot());
				float fwdU = -Mth.sin(yawRad);
				float fwdV = Mth.cos(yawRad);
				Vector3f fwd3 = new Vector3f(CubismBridge.CubeInfo.faceRight(pFace)).mul(fwdU)
					.add(new Vector3f(CubismBridge.CubeInfo.faceDown(pFace)).mul(fwdV));
				view.transform(fwd3);
				float dirX = fwd3.x;
				float dirY = -fwd3.y;
				float len = (float) Math.hypot(dirX, dirY);
				if (len > 1.0e-4F) {
					dirX /= len;
					dirY /= len;
				} else {
					dirX = 0.0F;
					dirY = -1.0F;
				}
				drawPlayerArrow(graphics, pose, p[0], p[1], dirX, dirY, bounds);
			}
		}

		// Hover raycast
		this.currentHover = pickFaceAt(view, visibleFaces, mouseX, mouseY, cx, cy, halfScale);

		// Top HUD bar
		graphics.fill(0, 0, this.width, 22, 0xA00A0E18);
		String hint = "Drag: Rotate 3D  |  Right-Click: Add Waypoint  |  Right-Drag: Pan  |  Scroll: Zoom";
		graphics.text(this.font, hint, 8, 7, 0xFF9FB3D9, true);

		if (this.currentHover != null) {
			String hoverText = String.format("%s  |  Local (%d, %d)",
				CubismBridge.CubeInfo.faceDisplayName(this.currentHover.faceIndex()),
				this.currentHover.u(),
				this.currentHover.v()
			);
			int hw = this.font.width(hoverText);
			graphics.text(this.font, hoverText, this.width - hw - 8, 7, 0xFFFFE57F, true);
		}

		// Bottom toolbar backdrop
		graphics.fill(0, this.height - 32, this.width, this.height, 0xB00A0E18);

		// Brief status toast (e.g. Copied Location)
		if (this.statusToast != null && Util.getMillis() < this.statusToastUntilMs) {
			int tw = this.font.width(this.statusToast) + 12;
			int tx = (this.width - tw) / 2;
			graphics.fill(tx, 28, tx + tw, 44, 0xD0101828);
			graphics.centeredText(this.font, this.statusToast, this.width / 2, 32, 0xFF7BFF9E);
		}

		// Right-click context menu backdrop
		if (this.contextMenuOpen) {
			int menuW = 112;
			int menuH = canPlayerTeleport() ? 60 : 40;
			graphics.fill(this.contextMenuX, this.contextMenuY, this.contextMenuX + menuW, this.contextMenuY + menuH, 0xEA0D1320);
			graphics.fill(this.contextMenuX, this.contextMenuY, this.contextMenuX + menuW, this.contextMenuY + 1, 0xFF5A7AB0);
			graphics.fill(this.contextMenuX, this.contextMenuY + menuH - 1, this.contextMenuX + menuW, this.contextMenuY + menuH, 0xFF5A7AB0);
			graphics.fill(this.contextMenuX, this.contextMenuY, this.contextMenuX + 1, this.contextMenuY + menuH, 0xFF5A7AB0);
			graphics.fill(this.contextMenuX + menuW - 1, this.contextMenuY, this.contextMenuX + menuW, this.contextMenuY + menuH, 0xFF5A7AB0);
		}

		// Waypoint editor panel backdrop
		if (this.editingWaypointIndex >= 0 && this.editingWaypointIndex < this.storage.waypoints().size()) {
			int edX = 8;
			int edY = this.height - 142;
			graphics.fill(edX, edY, edX + 212, edY + 102, 0xDC0E1422);
			graphics.fill(edX, edY, edX + 212, edY + 1, 0xFF4A6491);
			graphics.text(this.font, "Edit Waypoint", edX + 6, edY + 5, 0xFFFFE57F, true);
			graphics.text(this.font, "X:", edX + 6, edY + 48, 0xFFB0C4E8, true);
			graphics.text(this.font, "Z:", edX + 76, edY + 48, 0xFFB0C4E8, true);
			Waypoint editing = this.storage.waypoints().get(this.editingWaypointIndex);
			graphics.fill(edX + 194, edY + 4, edX + 204, edY + 14, editing.color());
		}

		super.extractRenderState(graphics);
	}

	private void drawStars(GuiGraphicsExtractor graphics) {
		long seed = 918273L;
		for (int i = 0; i < 64; i++) {
			seed = seed * 6364136223846793005L + 1442695040888963407L;
			int sx = (int) (Math.abs(seed >> 16) % Math.max(1, this.width));
			int sy = (int) (Math.abs(seed >> 32) % Math.max(1, this.height));
			int alpha = 60 + (int) (Math.abs(seed >> 8) % 120);
			graphics.fill(sx, sy, sx + 1, sy + 1, (alpha << 24) | 0xD0E0FF);
		}
	}

	private void drawFaceBorder(GuiGraphicsExtractor graphics, Matrix3x2fc pose, Matrix3f view, int faceIndex, float cx, float cy, float halfScale, ScreenRectangle bounds) {
		float[] c0 = new float[2];
		float[] c1 = new float[2];
		float[] c2 = new float[2];
		float[] c3 = new float[2];
		projectFacePoint(view, faceIndex, -1.0F, -1.0F, cx, cy, halfScale, c0, 0);
		projectFacePoint(view, faceIndex, -1.0F,  1.0F, cx, cy, halfScale, c1, 0);
		projectFacePoint(view, faceIndex,  1.0F,  1.0F, cx, cy, halfScale, c2, 0);
		projectFacePoint(view, faceIndex,  1.0F, -1.0F, cx, cy, halfScale, c3, 0);

		float[] quads = new float[4 * 8];
		addLineQuad(quads, 0, c0[0], c0[1], c1[0], c1[1], 1.1F);
		addLineQuad(quads, 8, c1[0], c1[1], c2[0], c2[1], 1.1F);
		addLineQuad(quads, 16, c2[0], c2[1], c3[0], c3[1], 1.1F);
		addLineQuad(quads, 24, c3[0], c3[1], c0[0], c0[1], 1.1F);
		graphics.guiRenderState.addGuiElement(new ColoredQuadsRenderState(pose, quads, 0x705878B0, 4, bounds));
	}

	/** Classic Minecraft map player marker: rotated white/cream rounded pin with pointed tip and 1px black outline. */
	private void drawPlayerArrow(GuiGraphicsExtractor graphics, Matrix3x2fc pose, float px, float py, float dx, float dy, ScreenRectangle bounds) {
		float nx = -dy;
		float ny = dx;

		// Black outline (pointed tip + rectangular body)
		float[] tipOuter = {
			px + dx * 7.5F, py + dy * 7.5F,
			px + dx * 3.2F + nx * 3.8F, py + dy * 3.2F + ny * 3.8F,
			px + dx * 1.5F, py + dy * 1.5F,
			px + dx * 3.2F - nx * 3.8F, py + dy * 3.2F - ny * 3.8F
		};
		float[] bodyOuter = {
			px + dx * 4.0F + nx * 3.6F, py + dy * 4.0F + ny * 3.6F,
			px - dx * 5.0F + nx * 3.6F, py - dy * 5.0F + ny * 3.6F,
			px - dx * 5.0F - nx * 3.6F, py - dy * 5.0F - ny * 3.6F,
			px + dx * 4.0F - nx * 3.6F, py + dy * 4.0F - ny * 3.6F
		};
		graphics.guiRenderState.addGuiElement(new ColoredQuadsRenderState(pose, bodyOuter, 0xFF101010, 1, bounds));
		graphics.guiRenderState.addGuiElement(new ColoredQuadsRenderState(pose, tipOuter, 0xFF101010, 1, bounds));

		// Cream/white inner body + tip
		float[] tipInner = {
			px + dx * 5.8F, py + dy * 5.8F,
			px + dx * 2.5F + nx * 2.4F, py + dy * 2.5F + ny * 2.4F,
			px + dx * 1.0F, py + dy * 1.0F,
			px + dx * 2.5F - nx * 2.4F, py + dy * 2.5F - ny * 2.4F
		};
		float[] bodyInner = {
			px + dx * 3.0F + nx * 2.3F, py + dy * 3.0F + ny * 2.3F,
			px - dx * 3.7F + nx * 2.3F, py - dy * 3.7F + ny * 2.3F,
			px - dx * 3.7F - nx * 2.3F, py - dy * 3.7F - ny * 2.3F,
			px + dx * 3.0F - nx * 2.3F, py + dy * 3.0F - ny * 2.3F
		};
		graphics.guiRenderState.addGuiElement(new ColoredQuadsRenderState(pose, bodyInner, 0xFFF5EFE0, 1, bounds));
		graphics.guiRenderState.addGuiElement(new ColoredQuadsRenderState(pose, tipInner, 0xFFF5EFE0, 1, bounds));
	}

	private static void addLineQuad(float[] out, int offset, float x0, float y0, float x1, float y1, float halfWidth) {
		float dx = x1 - x0;
		float dy = y1 - y0;
		float len = (float) Math.hypot(dx, dy);
		if (len < 1.0e-4F) {
			return;
		}
		float nx = -dy / len * halfWidth;
		float ny = dx / len * halfWidth;
		out[offset]     = x0 + nx; out[offset + 1] = y0 + ny;
		out[offset + 2] = x0 - nx; out[offset + 3] = y0 - ny;
		out[offset + 4] = x1 - nx; out[offset + 5] = y1 - ny;
		out[offset + 6] = x1 + nx; out[offset + 7] = y1 + ny;
	}

	private static void projectFacePoint(Matrix3f view, int faceIndex, float nu, float nv, float cx, float cy, float halfScale, float[] out, int offset) {
		Vector3f p = CubismBridge.CubeInfo.faceUvToCube(faceIndex, nu, nv);
		view.transform(p);
		float persp = EYE_DISTANCE / (EYE_DISTANCE - p.z);
		out[offset] = cx + p.x * halfScale * persp;
		out[offset + 1] = cy - p.y * halfScale * persp;
	}

	private @Nullable HoverResult pickFaceAt(Matrix3f view, List<Integer> visibleFaces, double mouseX, double mouseY, float cx, float cy, float halfScale) {
		// Ray from eye (0, 0, EYE_DISTANCE) through screen point on z = 0 plane
		float rx = (float) ((mouseX - cx) / halfScale);
		float ry = (float) (-(mouseY - cy) / halfScale);
		Vector3f rayOrigin = new Vector3f(0.0F, 0.0F, EYE_DISTANCE);
		Vector3f rayDir = new Vector3f(rx, ry, -EYE_DISTANCE).normalize();

		float bestT = Float.MAX_VALUE;
		HoverResult best = null;

		for (int f : visibleFaces) {
			Vector3f normal = view.transform(CubismBridge.CubeInfo.faceNormal(f), new Vector3f());
			float denom = normal.dot(rayDir);
			if (Math.abs(denom) < 1.0e-5F) {
				continue;
			}
			// Plane passes through normal (unit cube face at distance 1)
			float t = (normal.dot(normal) - normal.dot(rayOrigin)) / denom;
			if (t <= 0.0F || t >= bestT) {
				continue;
			}
			Vector3f hitView = new Vector3f(rayOrigin).fma(t, rayDir);
			Vector3f hitLocal = new Matrix3f(view).transpose().transform(hitView);
			Vector3f right = CubismBridge.CubeInfo.faceRight(f);
			Vector3f down = CubismBridge.CubeInfo.faceDown(f);
			float nu = hitLocal.dot(right);
			float nv = hitLocal.dot(down);
			if (Math.abs(nu) <= 1.001F && Math.abs(nv) <= 1.001F) {
				bestT = t;
				nu = Math.clamp(nu, -1.0F, 1.0F);
				nv = Math.clamp(nv, -1.0F, 1.0F);
				int u = Math.round(nu * this.cubeInfo.radius());
				int v = Math.round(nv * this.cubeInfo.radius());
				best = new HoverResult(f, nu, nv, u, v);
			}
		}
		return best;
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) {
			return true;
		}
		if (this.contextMenuOpen) {
			closeContextMenu();
		}
		if (event.y() >= this.height - 32) {
			return false;
		}
		if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
			// Check if clicking an existing waypoint pin to edit it
			int hitWp = findWaypointAtScreen(event.x(), event.y());
			if (hitWp >= 0) {
				openWaypointEditor(hitWp);
				return true;
			}
			if (doubleClick && this.currentHover != null) {
				snapToFace(this.currentHover.faceIndex());
				return true;
			}
			this.snapStart = null;
			this.snapTarget = null;
			this.draggingRotate = true;
			this.rolling = this.currentHover == null;
			return true;
		}
		if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT || event.button() == InputConstants.MOUSE_BUTTON_MIDDLE) {
			this.draggingPan = true;
			this.rightPressX = event.x();
			this.rightPressY = event.y();
			this.rightDragMoved = false;
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		if (this.draggingRotate) {
			if (this.rolling) {
				float cx = centerX();
				float cy = centerY();
				float x1 = (float) (event.x() - cx);
				float y1 = -(float) (event.y() - cy);
				float x0 = x1 - (float) dx;
				float y0 = y1 + (float) dy;
				float angle = (float) Math.atan2(x0 * y1 - y0 * x1, x0 * x1 + y0 * y1);
				if (Math.abs(angle) > 1.0e-5F) {
					this.orientation.premul(new Quaternionf().fromAxisAngleRad(0.0F, 0.0F, 1.0F, angle)).normalize();
				}
			} else {
				float ax = (float) dy * DRAG_ROTATE_SPEED;
				float ay = (float) dx * DRAG_ROTATE_SPEED;
				float angle = (float) Math.hypot(ax, ay);
				if (angle > 1.0e-5F) {
					this.orientation.premul(new Quaternionf().fromAxisAngleRad(ax / angle, ay / angle, 0.0F, angle)).normalize();
				}
			}
			return true;
		}
		if (this.draggingPan) {
			if (Math.hypot(event.x() - this.rightPressX, event.y() - this.rightPressY) > 4.0) {
				this.rightDragMoved = true;
			}
			this.panX += (float) dx;
			this.panY += (float) dy;
			return true;
		}
		return super.mouseDragged(event, dx, dy);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
			this.draggingRotate = false;
		}
		if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT || event.button() == InputConstants.MOUSE_BUTTON_MIDDLE) {
			if (this.draggingPan && event.button() == InputConstants.MOUSE_BUTTON_RIGHT && !this.rightDragMoved && this.currentHover != null) {
				openContextMenu(
					(int) Math.round(event.x()),
					(int) Math.round(event.y()),
					this.currentHover.faceIndex(),
					this.currentHover.u(),
					this.currentHover.v()
				);
			}
			this.draggingPan = false;
		}
		return super.mouseReleased(event);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
		float factor = verticalAmount > 0 ? 1.15F : 1.0F / 1.15F;
		this.zoom = Math.clamp(this.zoom * factor, 0.45F, 6.0F);
		return true;
	}

	private int findWaypointAtScreen(double mouseX, double mouseY) {
		Matrix3f view = new Matrix3f().set(this.orientation);
		float halfScale = baseCubeHalfSize();
		float cx = centerX();
		float cy = centerY();
		List<Waypoint> waypoints = this.storage.waypoints();
		for (int i = waypoints.size() - 1; i >= 0; i--) {
			Waypoint wp = waypoints.get(i);
			Vector3f n = view.transform(CubismBridge.CubeInfo.faceNormal(wp.faceIndex()), new Vector3f());
			if (n.z * EYE_DISTANCE <= 1.0F) {
				continue;
			}
			float nu = (float) wp.u() / this.cubeInfo.radius();
			float nv = (float) wp.v() / this.cubeInfo.radius();
			float[] p = new float[2];
			projectFacePoint(view, wp.faceIndex(), nu, nv, cx, cy, halfScale, p, 0);
			if (Math.hypot(mouseX - p[0], mouseY - p[1]) <= 9.0) {
				return i;
			}
		}
		return -1;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		boolean anyEditorFocused = (this.waypointNameBox != null && this.waypointNameBox.isVisible() && this.waypointNameBox.isFocused())
			|| (this.waypointUBox != null && this.waypointUBox.isVisible() && this.waypointUBox.isFocused())
			|| (this.waypointVBox != null && this.waypointVBox.isVisible() && this.waypointVBox.isFocused());
		if (anyEditorFocused) {
			if (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER) {
				saveEditingWaypoint();
				return true;
			}
			if (event.key() == InputConstants.KEY_ESCAPE) {
				closeWaypointEditor();
				return true;
			}
			return super.keyPressed(event);
		}
		if (this.contextMenuOpen && event.key() == InputConstants.KEY_ESCAPE) {
			closeContextMenu();
			return true;
		}
		if (CubismMapClient.OPEN_MAP_KEY.matches(event)) {
			this.onClose();
			return true;
		}
		if (event.key() == InputConstants.KEY_R) {
			centerOnPlayer();
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	private static int ARGB(int a, int r, int g, int b) {
		return ((a & 0xFF) << 24) | ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
	}

	private record TexturedQuadsRenderState(
		Matrix3x2fc pose, float[] quads, float[] uvs, int[] vertColors, TextureSetup textureSetup, @Nullable ScreenRectangle bounds
	) implements GuiElementRenderState {
		@Override
		public void buildVertices(VertexConsumer vertexConsumer) {
			for (int q = 0; q < this.quads.length / 8; q++) {
				int base = q * 8;
				int cbase = q * 4;
				float area = 0.0F;
				for (int i = 0; i < 4; i++) {
					int n = (i + 1) % 4;
					area += this.quads[base + 2 * i] * this.quads[base + 2 * n + 1] - this.quads[base + 2 * n] * this.quads[base + 2 * i + 1];
				}
				for (int k = 0; k < 4; k++) {
					int i = area < 0.0F ? k : 3 - k;
					vertexConsumer.addVertexWith2DPose(this.pose, this.quads[base + 2 * i], this.quads[base + 2 * i + 1])
						.setUv(this.uvs[base + 2 * i], this.uvs[base + 2 * i + 1])
						.setColor(this.vertColors[cbase + i]);
				}
			}
		}

		@Override
		public GuiPipeline pipeline() {
			return GuiPipeline.TEXTURED;
		}

		@Override
		public @Nullable ScreenRectangle scissorArea() {
			return null;
		}
	}

	private record ColoredQuadsRenderState(
		Matrix3x2fc pose, float[] quads, int color, int count, @Nullable ScreenRectangle bounds
	) implements GuiElementRenderState {
		@Override
		public void buildVertices(VertexConsumer vertexConsumer) {
			for (int q = 0; q < this.count; q++) {
				int base = q * 8;
				float area = 0.0F;
				for (int i = 0; i < 4; i++) {
					int n = (i + 1) % 4;
					area += this.quads[base + 2 * i] * this.quads[base + 2 * n + 1] - this.quads[base + 2 * n] * this.quads[base + 2 * i + 1];
				}
				for (int k = 0; k < 4; k++) {
					int i = area < 0.0F ? k : 3 - k;
					vertexConsumer.addVertexWith2DPose(this.pose, this.quads[base + 2 * i], this.quads[base + 2 * i + 1])
						.setColor(this.color);
				}
			}
		}

		@Override
		public GuiPipeline pipeline() {
			return GuiPipeline.DEFAULT;
		}

		@Override
		public TextureSetup textureSetup() {
			return TextureSetup.noTexture();
		}

		@Override
		public @Nullable ScreenRectangle scissorArea() {
			return null;
		}
	}
}
