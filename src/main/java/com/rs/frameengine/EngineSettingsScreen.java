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
        int buttonWidth = Math.min(220, this.width - 24);
        int left = center - buttonWidth / 2;
        int half = (buttonWidth - 6) / 2;
        int y = Math.max(22, this.height / 2 - 104);

        addRenderableWidget(Button.builder(overlayLabel(), button -> {
            EngineConfig.setOverlayEnabled(!EngineConfig.isOverlayEnabled());
            button.setMessage(overlayLabel());
        }).bounds(left, y, buttonWidth, 20).build());

        addRenderableWidget(Button.builder(Component.literal("−  Размер"), button -> {
            EngineConfig.changeScale(-25);
            refreshScreen();
        }).bounds(left, y + 25, half, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Размер  +"), button -> {
            EngineConfig.changeScale(25);
            refreshScreen();
        }).bounds(left + half + 6, y + 25, half, 20).build());

        addRenderableWidget(Button.builder(Component.literal("−  Прозрачность"), button -> {
            EngineConfig.changeOpacity(-10);
            refreshScreen();
        }).bounds(left, y + 50, half, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Прозрачность  +"), button -> {
            EngineConfig.changeOpacity(10);
            refreshScreen();
        }).bounds(left + half + 6, y + 50, half, 20).build());

        addRenderableWidget(Button.builder(Component.literal("←"), button -> EngineConfig.movePosition(-5, 0))
                .bounds(center - 48, y + 78, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal("↑"), button -> EngineConfig.movePosition(0, -5))
                .bounds(center - 14, y + 78, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal("↓"), button -> EngineConfig.movePosition(0, 5))
                .bounds(center + 20, y + 78, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal("→"), button -> EngineConfig.movePosition(5, 0))
                .bounds(center + 54, y + 78, 28, 20).build());

        addRenderableWidget(Button.builder(Component.literal("По центру"), button -> EngineConfig.centerPosition())
                .bounds(left, y + 104, half, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Следующий пресет"), button -> {
            EngineConfig.nextPosition();
            refreshScreen();
        }).bounds(left + half + 6, y + 104, half, 20).build());

        addDoneButton(left, buttonWidth, y + 132);
    }

    private void addDoneButton(int left, int width, int y) {
        addRenderableWidget(Button.builder(Component.literal("Готово"), button -> onClose())
                .bounds(left, y, width, 20).build());
    }

    private void refreshScreen() {
        if (this.minecraft != null) this.minecraft.setScreen(new EngineSettingsScreen(parent));
    }

    private static Component overlayLabel() {
        return Component.literal("FPS Overlay: " + (EngineConfig.isOverlayEnabled() ? "ВКЛ" : "ВЫКЛ"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        renderBackground(graphics, mouseX, mouseY, delta);
        int center = this.width / 2;
        int y = Math.max(22, this.height / 2 - 104);
        graphics.drawCenteredString(this.font, "RS FRAME ENGINE", center, y - 18, 0xFFFF4444);
        graphics.drawCenteredString(this.font,
                "Размер: " + EngineConfig.getScalePercent() + "%  •  Прозрачность: " + EngineConfig.getOpacityPercent() + "%",
                center, y + 72, 0xFFFFFFFF);
        graphics.drawCenteredString(this.font,
                "Позиция X: " + EngineConfig.getPositionX() + "%  Y: " + EngineConfig.getPositionY() + "%",
                center, y + 124, 0xFFCCCCCC);
        super.render(graphics, mouseX, mouseY, delta);
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) this.minecraft.setScreen(parent);
    }
}
