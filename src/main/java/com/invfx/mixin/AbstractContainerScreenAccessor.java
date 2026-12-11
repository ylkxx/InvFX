package com.invfx.mixin;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(AbstractContainerScreen.class)
public interface AbstractContainerScreenAccessor {
	@Accessor("leftPos")
	int invfx$getLeftPos();

	@Accessor("topPos")
	int invfx$getTopPos();

	@Accessor("imageWidth")
	int invfx$getImageWidth();

	@Accessor("imageHeight")
	int invfx$getImageHeight();
}
