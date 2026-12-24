package com.trystan.cubismmap;

import com.mojang.blaze3d.platform.InputConstants;
import com.trystan.cubismmap.cube.CubismBridge;
import com.trystan.cubismmap.gui.CubeMapScreen;
import com.trystan.cubismmap.map.FaceMapStorage;
import com.trystan.cubismmap.map.MapScanner;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CubismMapClient implements ClientModInitializer {
	public static final String MOD_ID = "cubism_map";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	public static final KeyMapping.Category KEY_CATEGORY = KeyMapping.Category.register(
		Identifier.fromNamespaceAndPath(MOD_ID, "general")
	);

	public static final KeyMapping OPEN_MAP_KEY = KeyMappingHelper.registerKeyMapping(new KeyMapping(
		"key.cubism_map.open_map",
		InputConstants.KEY_M,
		KEY_CATEGORY
	));

	private static final MapScanner SCANNER = new MapScanner();
	private int saveTickCounter;

	@Override
	public void onInitializeClient() {
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			SCANNER.onTick(client);

			if (++this.saveTickCounter >= 600) {
				this.saveTickCounter = 0;
				SCANNER.saveIfPresent();
			}

			while (OPEN_MAP_KEY.consumeClick()) {
				toggleMapScreen(client);
			}
		});

		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> SCANNER.closeStorage());

		LOGGER.info("Cubism Planet Map initialized");
	}

	private static void toggleMapScreen(Minecraft client) {
		if (client.level == null || client.player == null) {
			return;
		}
		CubismBridge.CubeInfo info = CubismBridge.getCubeInfo(client.level);
		FaceMapStorage storage = SCANNER.getStorage();
		if (info == null || storage == null) {
			client.player.sendOverlayMessage(
				Component.literal("Cubism Planet Map: Current dimension is not a Cubism cube world.")
			);
			return;
		}
		client.setScreenAndShow(new CubeMapScreen(storage, info));
	}
}
