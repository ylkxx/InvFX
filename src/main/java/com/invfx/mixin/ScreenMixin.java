package com.invfx.mixin;

import com.invfx.render.InventoryRenderer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Container screens override extractBackground, call super first (dim/blur of the world)
 * and then blit their window texture. Injecting at the TAIL of the base Screen implementation
 * lets us draw between the dimmed world and the container window.
 */
@Mixin(Screen.class)
public abstract class ScreenMixin {
	@Inject(method = "extractBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V", at = @At("TAIL"))
	private void invfx$afterBaseBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta, CallbackInfo ci) {
		if ((Object) this instanceof AbstractContainerScreen<?> screen) {
			InventoryRenderer.onBaseBackground(screen, graphics, mouseX, mouseY, delta);
		}
	}
}
