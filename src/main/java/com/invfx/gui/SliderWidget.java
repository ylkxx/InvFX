package com.invfx.gui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import java.util.function.DoubleSupplier;

/** Simple horizontal slider: click or drag to set a value between min and max (snapped to step). */
public class SliderWidget extends AbstractWidget {
	private final double min, max, step;
	private final DoubleSupplier getter;
	private final DoubleConsumer setter;
	private final DoubleFunction<Component> label;
	private boolean dragging;

	public SliderWidget(int x, int y, int width, int height, double min, double max, double step,
						DoubleSupplier getter, DoubleConsumer setter, DoubleFunction<Component> label) {
		super(x, y, width, height, Component.empty());
		this.min = min;
		this.max = max;
		this.step = step;
		this.getter = getter;
		this.setter = setter;
		this.label = label;
		refreshMessage();
	}

	private void refreshMessage() {
		setMessage(label.apply(getter.getAsDouble()));
	}

	private void setFromMouse(double mouseX) {
		double t = (mouseX - (getX() + 4)) / (double) (width - 8);
		t = Math.max(0, Math.min(1, t));
		double v = min + (max - min) * t;
		if (step > 0) {
			v = Math.round(v / step) * step;
		}
		v = Math.max(min, Math.min(max, v));
		setter.accept(v);
		refreshMessage();
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (!this.active || !this.visible || event.button() != InputConstants.MOUSE_BUTTON_LEFT || !isMouseOver(event.x(), event.y())) {
			return false;
		}
		dragging = true;
		setFromMouse(event.x());
		return true;
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
		if (dragging) {
			setFromMouse(event.x());
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		boolean was = dragging;
		dragging = false;
		return was;
	}

	@Override
	protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		int x = getX(), y = getY(), w = width, h = height;
		boolean hot = isHovered() || dragging;
		g.fill(x, y, x + w, y + h, 0xC0101018);
		int border = hot ? 0xFFFFFFFF : 0xFF707080;
		g.fill(x, y, x + w, y + 1, border);
		g.fill(x, y + h - 1, x + w, y + h, border);
		g.fill(x, y, x + 1, y + h, border);
		g.fill(x + w - 1, y, x + w, y + h, border);

		double t = (getter.getAsDouble() - min) / (max - min);
		t = Math.max(0, Math.min(1, t));
		int fillW = (int) Math.round((w - 2) * t);
		g.fillGradient(x + 1, y + 1, x + 1 + fillW, y + h - 1, 0x803A8DFF, 0x80225099);
		int hx = x + 1 + fillW;
		g.fill(Math.max(x + 1, hx - 2), y + 1, Math.min(x + w - 1, hx + 2), y + h - 1, hot ? 0xFFFFFFFF : 0xFFC8D0E0);

		g.centeredText(Minecraft.getInstance().font, getMessage(), x + w / 2, y + (h - 8) / 2, 0xFFFFFFFF);
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		output.add(NarratedElementType.TITLE, getMessage());
	}
}
