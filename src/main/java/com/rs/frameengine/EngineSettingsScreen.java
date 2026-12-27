package com.rs.frameengine;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** First settings screen for the RS HUD. */
public final class EngineSettingsScreen extends Screen {
    private final Screen parent;

    public EngineSettingsScreen(Screen parent) {
        super(Component.literal("RS Frame Engine"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int center = this.width / 2;
        int y = this.height / 2 - 48;
        int buttonWidth = Math.min(220, this.width - 32);
        int left = center - buttonWidth / 2;

        addRenderableWidget(Button.builder(overlayLabel(), button -> {
            EngineConfig.setOverlayEnabled(!EngineConfig.isOverlayEnabled());
            button.setMessage(overlayLabel());
        }).bounds(left, y, buttonWidth, 20).build());

        addRenderableWidget(Button.builder(scaleLabel(), button -> {
            EngineConfig.changeScale(25);
            button.setMessage(scaleLabel());
        }).bounds(left, y + 25, buttonWidth, 20).build());

        addRenderableWidget(Button.builder(positionLabel(), button -> {
            EngineConfig.nextPosition();
            button.setMessage(positionLabel());
        }).bounds(left, y + 50, buttonWidth, 20).build());

        addRenderableWidget(Button.builder(Component.literal("Готово"), button -> onClose())
                .bounds(left, y + 82, buttonWidth, 20).build());
    }

    private static Component overlayLabel() {
        return Component.literal("FPS Overlay: " + (EngineConfig.isOverlayEnabled() ? "ВКЛ" : "ВЫКЛ"));
    }

    private static Component scaleLabel() {
        return Component.literal("Размер HUD: " + EngineConfig.getScalePercent() + "%");
    }

    private static Component positionLabel() {
        return Component.literal("Позиция: " + EngineConfig.getPosition().name());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        renderBackground(graphics, mouseX, mouseY, delta);
        graphics.drawCenteredString(this.font, "RS FRAME ENGINE", this.width / 2, this.height / 2 - 78, 0xFFFF4444);
        graphics.drawCenteredString(this.font, "Настройки производительности", this.width / 2, this.height / 2 - 64, 0xFFFFFFFF);
        super.render(graphics, mouseX, mouseY, delta);
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) this.minecraft.setScreen(parent);
    }
}
