package com.invfx.mixin;

import com.invfx.render.WindowGlass;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Makes the vanilla container window texture translucent / tinted while
 * {@link WindowGlass} is active (only between the base background and the end of the
 * container's background pass). Sprites (progress arrows, flames, tabs) use blitSprite and
 * the player model is not a blit, so they stay fully opaque — the slot grid stays recognizable.
 */
@Mixin(GuiGraphicsExtractor.class)
public abstract class GuiGraphicsExtractorMixin {
	private static boolean invfx$reentry;

	@Inject(
			method = "blit(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIFFIIII)V",
			at = @At("HEAD"),
			cancellable = true,
			require = 0
	)
	private void invfx$glassWindow(RenderPipeline pipeline, Identifier texture, int x, int y, float u, float v,
								   int width, int height, int textureWidth, int textureHeight, CallbackInfo ci) {
		if (invfx$reentry || pipeline != RenderPipelines.GUI_TEXTURED || !WindowGlass.covers(x, y, width, height)) {
			return;
		}
		ci.cancel();
		int color = WindowGlass.color();
		if ((color >>> 24) == 0) {
			return; // fully transparent window
		}
		invfx$reentry = true;
		try {
			((GuiGraphicsExtractor) (Object) this).blit(pipeline, texture, x, y, u, v, width, height, textureWidth, textureHeight, color);
		} finally {
			invfx$reentry = false;
		}
	}
}
