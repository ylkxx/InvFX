package com.invfx;

import com.invfx.audio.AudioEngine;
import com.invfx.config.InvFxConfig;
import com.invfx.gui.InvFxConfigScreen;
import com.invfx.media.MediaManager;
import com.invfx.render.InventoryRenderer;
import com.invfx.render.WindowGlass;
import com.invfx.spotify.NowPlayingPanel;
import com.invfx.spotify.SpotifyBridge;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class InvFxClient implements ClientModInitializer {
	public static final String MOD_ID = "invfx";
	public static final Logger LOGGER = LoggerFactory.getLogger("InvFX");

	private static KeyMapping openConfigKey;

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}

	@Override
	public void onInitializeClient() {
		InvFxConfig.load();

		KeyMapping.Category category = KeyMapping.Category.register(id("main"));
		openConfigKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.invfx.open_config",
				InputConstants.Type.KEYBOARD,
				InputConstants.KEY_K,
				category
		));

		// In-world key press (no screen open)
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (openConfigKey.consumeClick()) {
				if (client.gui.screen() == null) {
					client.gui.setScreen(new InvFxConfigScreen(null));
				}
			}
			MediaManager.tick();
			AudioEngine.tick();
			SpotifyBridge.tick();
			com.invfx.spotify.SpotifyCanvas.tick();
		});

		ScreenEvents.AFTER_INIT.register(InvFxClient::afterScreenInit);

		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			AudioEngine.shutdown();
			MediaManager.shutdown();
			SpotifyBridge.shutdown();
			com.invfx.spotify.SpotifyCanvas.shutdown();
		});

		MediaManager.reload();
		LOGGER.info("InvFX initialized");
	}

	private static void afterScreenInit(Minecraft client, Screen screen, int width, int height) {
		if (!(screen instanceof AbstractContainerScreen<?> container)) {
			return;
		}

		// Frame state reset (in case something threw mid-frame) + slot frames after the vanilla background
		ScreenEvents.beforeExtract(screen).register((s, g, mx, my, d) -> WindowGlass.deactivate());
		ScreenEvents.afterBackground(screen).register((s, g, mx, my, d) -> {
			InventoryRenderer.onAfterBackground(s, g);
		});

		// Config hotkey inside container screens (vanilla key mappings don't fire while a screen is open)
		ScreenKeyboardEvents.afterKeyPress(screen).register((s, event) -> {
			if (openConfigKey.matches(event) && !(s.getFocused() instanceof EditBox)) {
				client.gui.setScreen(new InvFxConfigScreen(s));
			}
		});

		if (!InventoryRenderer.applies(screen)) {
			return;
		}
		InventoryRenderer.onOpened(screen);
		AudioEngine.touch();

		if (NowPlayingPanel.enabled()) {
			SpotifyBridge.touch();
			NowPlayingPanel.Buttons sp = NowPlayingPanel.createButtons();
			Screens.getWidgets(screen).add(sp.prev());
			Screens.getWidgets(screen).add(sp.play());
			Screens.getWidgets(screen).add(sp.next());
			// follow the window (recipe book) and hide while Spotify has nothing to show
			ScreenEvents.beforeExtract(screen).register((s, g, mx, my, d) ->
					sp.place(NowPlayingPanel.rect(s, InventoryRenderer.windowRect(container)), NowPlayingPanel.visible()));
		}

		if (InvFxConfig.get().showGearButton) {
			int[] win = InventoryRenderer.windowRect(container);
			Button gear = Button.builder(Component.literal("⚙"), b -> client.gui.setScreen(new InvFxConfigScreen(screen)))
					.bounds(win[2] + 2, win[1], 14, 14)
					.build();
			gear.setTooltip(Tooltip.create(Component.translatable("invfx.gear.tooltip")));
			Screens.getWidgets(screen).add(gear);
			// Recipe book can move the window: keep the button glued to its top-right corner.
			ScreenEvents.beforeExtract(screen).register((s, g, mx, my, d) -> {
				int[] w = InventoryRenderer.windowRect(container);
				gear.setX(w[2] + 2);
				gear.setY(w[1]);
			});
		}
	}
}
