package com.rs.frameengine;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;

/**
 * Lightweight right-side RS control drawer.
 * It deliberately avoids Minecraft's blur pass and widget re-creation while navigating.
 */
public final class EngineSettingsScreen extends Screen {
    private static final int BG = 0xF00A0D13;
    private static final int PANEL = 0xFF10151F;
    private static final int CARD = 0xFF171F2C;
    private static final int CARD_HOVER = 0xFF222D3D;
    private static final int LINE = 0xFF2A3546;
    private static final int RED = 0xFFED303B;
    private static final int TEXT = 0xFFF0F3F8;
    private static final int MUTED = 0xFF929FB2;
    private static final String[] IDS = {"overview", "generation", "primary", "secondary",
            "smoothing", "diagnostics", "interface", "about"};
    private static final String[] TITLES = {"Обзор", "Генерация", "Основной генератор",
            "Доп. генератор", "Сглаживание", "Диагностика", "FPS и HUD", "О движке"};
    private static final int[] FACTOR_TENTHS = {15, 20, 25, 30, 40, 50, 60, 80, 100};
    private static final int[] SMOOTHING_TENTHS = {15, 20, 30, 40};

    private final Screen parent;
    private int page;
    private double scroll;
    private long openedAt = System.nanoTime();
    private long closingAt;
    private boolean closing;
    private long pageTransitionAt = System.nanoTime();
    private boolean draggingPreview;
    private boolean draggingScrollbar;
    private double scrollbarDragOffset;
    private double dragOffsetX, dragOffsetY, pointerX, pointerY;
    private final ArrayList<Integer> rowTops = new ArrayList<>();
    private final ArrayList<Integer> rowBottoms = new ArrayList<>();
    private int pageContentHeight;

    public EngineSettingsScreen(Screen parent) {
        super(Component.literal("RS Frame Engine"));
        this.parent = parent;
    }

    private int panelWidth() {
        return Math.min(Math.max(280, this.width - 8), Math.min(540, Math.max(300, this.width * 52 / 100)));
    }
    private int panelLeft() { return this.width - (int) (panelWidth() * animation()); }
    private int panelTop() { return 8; }
    private int panelBottom() { return this.height - 8; }
    private int sidebarWidth() { return Math.min(126, Math.max(94, panelWidth() / 3)); }
    private int contentLeft() { return panelLeft() + sidebarWidth() + 12; }
    private int contentRight() { return this.width - 14; }
    private int contentTop() { return 91; }
    private int contentBottom() { return this.height - 20; }
    private int contentWidth() { return Math.max(120, contentRight() - contentLeft()); }

    private double animation() {
        long now = System.nanoTime();
        long start = closing ? closingAt : openedAt;
        double t = Math.min(1.0, Math.max(0.0, (now - start) / 190_000_000.0));
        double eased = 1.0 - Math.pow(1.0 - t, 3.0);
        return closing ? 1.0 - eased : eased;
    }

    private void beginClose() {
        if (!closing) {
            closing = true;
            closingAt = System.nanoTime();
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        RendererProbe.captureIfNeeded();
        g.fill(0, 0, width, height, 0x70000000);
        int left = panelLeft();
        int right = width - 5;
        int top = panelTop();
        int bottom = panelBottom();
        g.fill(left, top, right, bottom, PANEL);
        g.fill(left, top, left + 3, bottom, RED);
        g.fill(left, top, right, top + 58, 0xFF0C111A);
        g.fill(left + 3, top + 57, right, top + 58, LINE);

        // RS mark is fully contained by its rounded-square visual boundary.
        int logoX = left + 15;
        g.fill(logoX, top + 12, logoX + 34, top + 46, 0xFF050609);
        g.fill(logoX, top + 12, logoX + 34, top + 13, 0xFF303A4A);
        g.drawString(font, "R", logoX + 7, top + 21, RED, true);
        g.drawString(font, "S", logoX + 17, top + 21, 0xFFFFFFFF, true);
        g.drawString(font, "RS FRAME ENGINE", logoX + 43, top + 15, TEXT, true);
        g.drawString(font, "PERFORMANCE CONTROL", logoX + 43, top + 29, MUTED, false);
        drawButton(g, right - 29, top + 16, 20, 20, "×", false, mouseX, mouseY);
        g.drawString(font, TITLES[page], contentLeft(), top + 70, TEXT, true);
        g.drawString(font, "CLIENT  •  " + RendererProbe.getDisplayName(),
                contentLeft(), top + 82, MUTED, false);

        int navX = left + 12;
        int navY = top + 76;
        for (int i = 0; i < IDS.length; i++) {
            int y = navY + i * 29;
            boolean active = page == i;
            if (active) {
                g.fill(navX, y, left + sidebarWidth() - 7, y + 25, 0xFF351B24);
                g.fill(navX, y, navX + 2, y + 25, RED);
            }
            String label = switch (i) {
                case 0 -> "Обзор";
                case 1 -> "Генерация";
                case 2 -> "Основной";
                case 3 -> "Доп.";
                case 4 -> "Сглаживание";
                case 5 -> "Диагностика";
                case 6 -> "FPS / HUD";
                default -> "О движке";
            };
            g.drawString(font, label, navX + 8, y + 8, active ? TEXT : MUTED, active);
        }

        int dividerX = left + sidebarWidth();
        g.fill(dividerX, top + 66, dividerX + 1, bottom - 12, LINE);
        int viewportTop = contentTop();
        int viewportBottom = contentBottom();
        g.fill(contentLeft(), viewportTop - 8, contentRight(), viewportTop - 7, LINE);
        double transition = Math.min(1.0, Math.max(0.0, (System.nanoTime() - pageTransitionAt) / 150_000_000.0));
        double slide = (1.0 - (1.0 - Math.pow(1.0 - transition, 3.0))) * 7.0;
        rowTops.clear();
        rowBottoms.clear();
        g.enableScissor(contentLeft(), viewportTop, contentRight(), viewportBottom);
        g.pose().pushMatrix();
        g.pose().translate((float) slide, 0.0f);
        drawPage(g, mouseX, mouseY, viewportTop, viewportBottom);
        g.pose().popMatrix();
        g.disableScissor();
        g.drawString(font, "F9 / ESC  •  закрыть", left + 13, bottom - 15, MUTED, false);

        if (closing && animation() <= 0.001 && minecraft != null) {
            minecraft.setScreen(parent);
        }
    }

    private void drawPage(GuiGraphics g, int mouseX, int mouseY, int top, int bottom) {
        int y = top + 4 - (int) scroll;
        int w = contentWidth();
        switch (page) {
            case 0 -> {
                section(g, y, "Состояние движка", "Текущие показатели Minecraft");
                y += 34;
                y = row(g, y, bottom, "Обычные FPS", FrameTelemetry.getRealFps() + " FPS", "Исходные кадры Minecraft", mouseX, mouseY);
                y = row(g, y, bottom, "Сгенерированные FPS", FrameTelemetry.getGeneratedFps() + " FPS", "Успешные синтетические слоты", mouseX, mouseY);
                y = row(g, y, bottom, "Общий FPS", FrameTelemetry.getTotalFps() + " FPS", "Обычные + сгенерированные callbacks", mouseX, mouseY);
                y = row(g, y, bottom, "Frame time", fmt(FrameTelemetry.getAverageFrameTimeMs()) + " ms", "Средний интервал общего потока", mouseX, mouseY);
                y = row(g, y, bottom, "GPU", RendererProbe.getGpuFamily(), "Определённый графический профиль", mouseX, mouseY);
                y = row(g, y, bottom, "Генерация кадров", onOff(FrameGenerationController.isEnabled()), "Нажми, чтобы переключить", mouseX, mouseY);
                y = row(g, y, bottom, "Коэффициент", factorLabel(), "Выбрать в разделе «Генерация»", mouseX, mouseY);
                y += 8;
                section(g, y, "Быстрые действия", "Тестирование и сбор данных");
                y += 34;
                y = row(g, y, bottom, "Benchmark", BenchmarkRecorder.isActive() ? "ВЫПОЛНЯЕТСЯ" : "Запустить", "Откроется помощник оптимизации", mouseX, mouseY);
                y = row(g, y, bottom, "GPU Readback", onOff(EngineConfig.isFrameCaptureEnabled()), "Захват кадров для анализа", mouseX, mouseY);
                y = row(g, y, bottom, "Native Analysis", onOff(FrameAnalysisWorker.isEnabled()), FrameAnalysisWorker.getStatus(), mouseX, mouseY);
            }
            case 1 -> {
                section(g, y, "Генерация кадров", "Настройка частоты вывода промежуточных кадров");
                y += 34;
                y = row(g, y, bottom, "Генерация", onOff(FrameGenerationController.isEnabled()), "Переключить движок (F6)", mouseX, mouseY);
                y += 8;
                section(g, y, "Коэффициент вывода", "Выбери конкретное значение от 1.5× до 10×");
                y += 34;
                for (int factor : FACTOR_TENTHS) {
                    double value = factor / 10.0;
                    String label = "x" + (factor % 10 == 0 ? Integer.toString(factor / 10) : String.format(java.util.Locale.ROOT, "%.1f", value));
                    boolean selected = EngineConfig.getOutputFactor() == value;
                    y = row(g, y, bottom, label, selected ? "ВЫБРАНО" : "Выбрать",
                            selected ? "Текущий коэффициент" : "Установить коэффициент", mouseX, mouseY);
                }
                y += 8;
                section(g, y, "Планировщик", "Текущий статус");
                y += 34;
                y = row(g, y, bottom, "Состояние", FrameGenerationController.getStatus(), "Состояние GPU-конвейера", mouseX, mouseY);
                y = row(g, y, bottom, "Создано слотов", Long.toString(FrameGenerationController.getGeneratedFrames()), "Не равно физически показанным кадрам", mouseX, mouseY);
                y = row(g, y, bottom, "Пропуски", Long.toString(FrameGenerationController.getSkippedSlots()), "Пропущенные промежуточные слоты", mouseX, mouseY);
            }
            case 2 -> {
                section(g, y, "Аппаратный профиль", "Автоопределение или ручной выбор");
                y += 34;
                y = row(g, y, bottom, "Профиль GPU", profileLabel(), "Нажми, чтобы переключить AUTO / Mali / Adreno", mouseX, mouseY);
                y += 8;
                section(g, y, "Доступные реализации", "Недоступные режимы не маскируются под рабочие");
                y += 34;
                y = row(g, y, bottom, "GPU Color Blend", "РАБОТАЕТ", "Текущий лёгкий путь смешивания кадров", mouseX, mouseY);
                y = row(g, y, bottom, "Rust Motion", "ЭКСПЕРИМЕНТ", "Нативный анализ есть, но не полноценный вывод кадров", mouseX, mouseY);
                y = row(g, y, bottom, "AI / RIFE", "ОТКЛЮЧЁН", "LiteRT удалён из рабочего пути; готовится native ncnn + Vulkan", mouseX, mouseY);
                y = row(g, y, bottom, "ncnn + Vulkan", "В РАЗРАБОТКЕ", "Нужны Android ARM64 JNI-библиотека и RIFE-модель ncnn", mouseX, mouseY);
            }
            case 3 -> {
                section(g, y, "Дополнительный генератор", "Планируемый native RIFE через ncnn + Vulkan");
                y += 34;
                y = row(g, y, bottom, "RIFE AI", "НЕДОСТУПЕН",
                        "LiteRT backend отключён: на Android он не запускается в текущей сборке", mouseX, mouseY);
                y = row(g, y, bottom, "Состояние AI", "ОЖИДАЕТ ncnn",
                        "Нейросетевой inference пока не подключён к рендеру", mouseX, mouseY);
                y = row(g, y, bottom, "Native runtime", "ncnn / Vulkan · ARM64",
                        "Нужны JNI .so, Vulkan backend и совместимые веса RIFE", mouseX, mouseY);
                y = row(g, y, bottom, "Rust Motion", "АНАЛИЗ • НЕ ГЕНЕРАЦИЯ",
                        "Сбор анализа движения не подменяет генератор кадров", mouseX, mouseY);
            }
            case 4 -> {
                section(g, y, "Сглаживание", "Лёгкий пространственный фильтр GPU, не motion blur");
                y += 34;
                y = row(g, y, bottom, "Сглаживание", onOff(EngineConfig.isFrameSmoothingEnabled()), "Включить или отключить фильтр", mouseX, mouseY);
                y = row(g, y, bottom, "Сила фильтра", EngineConfig.getSmoothingStrength() + "%", "Нажми: 0 → 25 → 50 → 75 → 100 → 0", mouseX, mouseY);
                y += 8;
                section(g, y, "Коэффициент сглаживания", "Выбери радиус edge-aware фильтра");
                y += 34;
                for (int factor : SMOOTHING_TENTHS) {
                    double value = factor / 10.0;
                    String label = "x" + String.format(java.util.Locale.ROOT, "%.1f", value);
                    boolean selected = EngineConfig.getSmoothingFactor() == value;
                    y = row(g, y, bottom, label, selected ? "ВЫБРАНО" : "Выбрать",
                            selected ? "Текущий коэффициент" : "Радиус фильтра в пикселях", mouseX, mouseY);
                }
                y = row(g, y, bottom, "Motion blur", "Не подключён", "Для настоящего размытия нужны векторы движения; фильтр ниже — пространственный", mouseX, mouseY);
            }
            case 5 -> {
                section(g, y, "Диагностика", "Измерения в реальном времени");
                y += 34;
                y = row(g, y, bottom, "Benchmark", BenchmarkRecorder.isActive() ? "ВЫПОЛНЯЕТСЯ" : "ЗАПУСТИТЬ", BenchmarkRecorder.getLastResult(), mouseX, mouseY);
                y = row(g, y, bottom, "GPU timer query", RendererProbe.getGpuTimerQueryStatus(), "Асинхронный таймер GPU; зависит от драйвера", mouseX, mouseY);
                y = row(g, y, bottom, "RS GPU pass", GpuTimerQueryRing.getGeneratedPassStatus(),
                        "Последнее / среднее время GPU-прохода интерполяции; результат читается позже", mouseX, mouseY);
                String submitTiming = FrameGenerationProfiler.hasSamples()
                        ? fmt(FrameGenerationProfiler.getLastCpuSubmitMs()) + " / "
                                + fmt(FrameGenerationProfiler.getAverageCpuSubmitMs()) + " / "
                                + fmt(FrameGenerationProfiler.getMaxCpuSubmitMs()) + " ms"
                        : "—";
                y = row(g, y, bottom, "RS CPU submit", submitTiming,
                        "Последнее / среднее / максимум; CPU отправка команд, не время GPU", mouseX, mouseY);
                y = row(g, y, bottom, "Capture", FrameCaptureReadback.getStatus(), "Размер " + FrameCaptureDiagnostics.getTargetWidth() + "×" + FrameCaptureDiagnostics.getTargetHeight(), mouseX, mouseY);
                y = row(g, y, bottom, "Readback", FrameCaptureReadback.getCompletedFrames() + " готово / " + FrameCaptureReadback.getDroppedFrames() + " пропусков", "Ошибок: " + FrameCaptureReadback.getFailedFrames(), mouseX, mouseY);
                y = row(g, y, bottom, "Анализ", FrameAnalysisWorker.getStatus(), "Обработано " + FrameAnalysisWorker.getCompleted() + " / " + FrameAnalysisWorker.getSubmitted(), mouseX, mouseY);
                y = row(g, y, bottom, "RIFE", rifeLabel(), "Время: " + fmt(RifeFramePipeline.getInferenceMs()) + " ms", mouseX, mouseY);
                y = row(g, y, bottom, "Движение камеры",
                        fmt(FrameGenerationController.getCameraMotionDegreesPerFrame()) + "° / кадр",
                        "При быстром повороте генератор отдаёт приоритет реальному кадру", mouseX, mouseY);
                y = row(g, y, bottom, "Сбросить прокрутку", "В начало", "Прокрутка этой страницы", mouseX, mouseY);
            }
            case 6 -> {
                section(g, y, "HUD поверх Minecraft", "Настройка панели производительности");
                y += 34;
                y = row(g, y, bottom, "Показывать HUD", onOff(EngineConfig.isOverlayEnabled()), "Полностью включить / выключить панель", mouseX, mouseY);
                y = row(g, y, bottom, "Обычные FPS", onOff(EngineConfig.isShowRealFps()), "Частота исходных кадров Minecraft", mouseX, mouseY);
                y = row(g, y, bottom, "Сгенерированные FPS", onOff(EngineConfig.isShowGeneratedFps()), "Частота успешно показанных слотов", mouseX, mouseY);
                y = row(g, y, bottom, "Общий FPS", onOff(EngineConfig.isShowTotalFps()), "Сумма обычных и сгенерированных callbacks", mouseX, mouseY);
                y = row(g, y, bottom, "Компактный режим", onOff(EngineConfig.isCompactHud()), "Скрыть дополнительные показатели", mouseX, mouseY);
                y = row(g, y, bottom, "Размер", EngineConfig.getScalePercent() + "%", "Нажми, чтобы увеличить; цикл 75–150%", mouseX, mouseY);
                y = row(g, y, bottom, "Прозрачность", EngineConfig.getOpacityPercent() + "%", "Нажми, чтобы увеличить; цикл 30–100%", mouseX, mouseY);
                y = row(g, y, bottom, "Позиция", EngineConfig.getPositionX() + " / " + EngineConfig.getPositionY(), "Следующий пресет размещения", mouseX, mouseY);
                y = row(g, y, bottom, "Центрировать", "Выполнить", "Вернуть HUD в центр", mouseX, mouseY);
                y = row(g, y, bottom, "Свободное перемещение HUD", "В разработке", "Сейчас доступны пресеты позиции и центрирование", mouseX, mouseY);
            }
            default -> {
                section(g, y, "RS Frame Engine", "Minecraft Java • Fabric • Android");
                y += 34;
                y = row(g, y, bottom, "Проект", "RS Frame Engine", "Мобильный движок генерации кадров", mouseX, mouseY);
                y = row(g, y, bottom, "Текущий генератор", "GPU Color Blend", "Не является motion-compensated AI", mouseX, mouseY);
                y = row(g, y, bottom, "AI runtime", RifeRuntimeProbe.inspect(getClass().getClassLoader()).describe(), "Статус окружения RIFE", mouseX, mouseY);
                y = row(g, y, bottom, "Версия Minecraft", "1.21.11", "Целевая версия проекта", mouseX, mouseY);
            }
        }
        pageContentHeight = Math.max(0, y + (int) scroll - (top + 4));
        int total = pageContentHeight;
        int viewportHeight = Math.max(1, bottom - top);
        if (total > viewportHeight) {
            int trackLeft = contentRight() - 10;
            int trackRight = contentRight() - 3;
            int trackTop = top;
            int trackBottom = bottom;
            int thumbHeight = scrollbarThumbHeight(total, viewportHeight);
            int thumbTop = scrollbarThumbTop(total, viewportHeight);
            g.fill(trackLeft + 2, trackTop, trackRight - 2, trackBottom, LINE);
            // Larger end zones are easy to hit on a touchscreen; the thumb stays visible.
            g.fill(trackLeft, trackTop, trackRight, trackTop + 5, 0xFF293444);
            g.fill(trackLeft, trackBottom - 5, trackRight, trackBottom, 0xFF293444);
            g.fill(trackLeft, thumbTop, trackRight, thumbTop + thumbHeight, RED);
            g.fill(trackLeft + 1, thumbTop + 2, trackRight - 1, thumbTop + thumbHeight - 2, 0xFFFF6570);
        }
    }

    private void section(GuiGraphics g, int y, String title, String subtitle) {
        if (y < contentTop() - 26 || y > contentBottom()) return;
        g.drawString(font, fit(title, contentWidth() - 8), contentLeft(), y, TEXT, true);
        g.drawString(font, fit(subtitle, contentWidth() - 8), contentLeft(), y + 14, MUTED, false);
    }

    private int row(GuiGraphics g, int y, int bottom, String title, String value, String hint,
                    int mouseX, int mouseY) {
        int h = 39;
        rowTops.add(y);
        rowBottoms.add(y + h - 3);
        if (y + h >= contentTop() && y <= bottom) {
            int x = contentLeft();
            int right = contentRight() - 7;
            boolean hover = mouseX >= x && mouseX <= right && mouseY >= y && mouseY <= y + h;
            g.fill(x, y, right, y + h - 3, hover ? CARD_HOVER : CARD);
            g.fill(x, y + h - 3, right, y + h - 2, LINE);
            g.drawString(font, fit(title, contentWidth() - 22), x + 8, y + 5, TEXT, true);
            g.drawString(font, fit(value, contentWidth() - 22), x + 8, y + 19, RED, true);
            if (contentWidth() > 230) {
                int hintWidth = font.width(hint);
                if (hintWidth < contentWidth() - 20) g.drawString(font, hint, x + contentWidth() - hintWidth - 14, y + 7, MUTED, false);
            }
        }
        return y + h;
    }

    private String fit(String value, int maxWidth) {
        if (font.width(value) <= maxWidth) return value;
        String shortened = value;
        while (shortened.length() > 1 && font.width(shortened + "…") > maxWidth) {
            shortened = shortened.substring(0, shortened.length() - 1);
        }
        return shortened + "…";
    }

    private void drawButton(GuiGraphics g, int x, int y, int w, int h, String label,
                            boolean active, int mouseX, int mouseY) {
        boolean hover = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
        g.fill(x, y, x + w, y + h, active ? 0xFF48212A : hover ? CARD_HOVER : CARD);
        g.drawCenteredString(font, label, x + w / 2, y + 6, TEXT);
    }

    private String onOff(boolean v) { return v ? "ВКЛ" : "ВЫКЛ"; }
    private String fmt(double v) { return Double.isFinite(v) ? String.format(java.util.Locale.ROOT, "%.1f", v) : "—"; }
    private String factorLabel() { return "x" + EngineConfig.getOutputFactor(); }
    private String profileLabel() {
        return switch (EngineConfig.getRenderProfile()) {
            case AUTO -> "AUTO · " + RendererProbe.getGpuFamily();
            case HELIO_MALI -> "MediaTek / Mali";
            case ADRENO -> "Snapdragon / Adreno";
        };
    }
    private String rifeLabel() { return RifeFramePipeline.isRequested() ? RifeFramePipeline.getStatus() : "ВЫКЛ"; }

    @Override
    public boolean mouseClicked(MouseButtonEvent click, boolean doubled) {
        if (click.button() != GLFW.GLFW_MOUSE_BUTTON_1) return super.mouseClicked(click, doubled);
        int mx = (int) click.x(), my = (int) click.y();
        int left = panelLeft();
        if (mx < left) { beginClose(); return true; }
        if (mx >= width - 42 && my <= panelTop() + 52) { beginClose(); return true; }

        int navX = left + 12;
        int navY = panelTop() + 76;
        for (int i = 0; i < IDS.length; i++) {
            int y = navY + i * 29;
            if (mx >= navX && mx <= left + sidebarWidth() - 7 && my >= y && my <= y + 25) {
                page = i;
                scroll = 0;
                pageTransitionAt = System.nanoTime();
                return true;
            }
        }

        int top = contentTop();
        int bottom = contentBottom();
        int viewportHeight = bottom - top;
        if (hasScrollableContent() && mx >= contentRight() - 18 && mx <= contentRight() + 2
                && my >= top && my <= bottom) {
            int thumbTop = scrollbarThumbTop(pageContentHeight, viewportHeight);
            int thumbHeight = scrollbarThumbHeight(pageContentHeight, viewportHeight);
            if (my >= thumbTop && my <= thumbTop + thumbHeight) {
                draggingScrollbar = true;
                scrollbarDragOffset = my - thumbTop;
            } else if (my < thumbTop) {
                scroll = Math.max(0, scroll - Math.max(48, viewportHeight * 0.85));
            } else {
                scroll = Math.min(maxScroll(), scroll + Math.max(48, viewportHeight * 0.85));
            }
            return true;
        }
        if (mx >= contentLeft() && mx <= contentRight() && my >= top && my <= bottom) {
            for (int i = 0; i < rowTops.size(); i++) {
                int rowTop = rowTops.get(i);
                int rowBottom = rowBottoms.get(i);
                if (my >= rowTop && my <= rowBottom) {
                    activateRow(i);
                    return true;
                }
            }
            return true;
        }
        return true;
    }

    private void activateRow(int index) {
        switch (page) {
            case 0 -> {
                switch (index) {
                    case 5 -> FrameGenerationController.toggle();
                    case 7 -> BenchmarkRecorder.start();
                    case 8 -> EngineConfig.setFrameCaptureEnabled(!EngineConfig.isFrameCaptureEnabled());
                    case 9 -> FrameAnalysisWorker.setEnabled(!FrameAnalysisWorker.isEnabled());
                    case 6 -> { page = 1; scroll = 0; }
                }
            }
            case 1 -> {
                if (index == 0) {
                    FrameGenerationController.toggle();
                } else if (index >= 1 && index <= FACTOR_TENTHS.length) {
                    EngineConfig.setOutputFactorTenths(FACTOR_TENTHS[index - 1]);
                }
            }
            case 2 -> {
                if (index == 0) EngineConfig.nextRenderProfile();
            }
            case 3 -> {
                if (index == 0) { /* RIFE is intentionally disabled until the ncnn backend is real. */ }
            }
            case 4 -> {
                if (index == 0) {
                    EngineConfig.setFrameSmoothingEnabled(!EngineConfig.isFrameSmoothingEnabled());
                } else if (index == 1) {
                    EngineConfig.cycleSmoothingStrength();
                } else if (index >= 2 && index < 2 + SMOOTHING_TENTHS.length) {
                    EngineConfig.setSmoothingFactorTenths(SMOOTHING_TENTHS[index - 2]);
                }
            }
            case 5 -> {
                if (index == 0) BenchmarkRecorder.start();
                if (index == 9) scroll = 0;
            }
            case 6 -> {
                switch (index) {
                    case 0 -> EngineConfig.setOverlayEnabled(!EngineConfig.isOverlayEnabled());
                    case 1 -> EngineConfig.setShowRealFps(!EngineConfig.isShowRealFps());
                    case 2 -> EngineConfig.setShowGeneratedFps(!EngineConfig.isShowGeneratedFps());
                    case 3 -> EngineConfig.setShowTotalFps(!EngineConfig.isShowTotalFps());
                    case 4 -> EngineConfig.setCompactHud(!EngineConfig.isCompactHud());
                    case 5 -> EngineConfig.changeScale(25);
                    case 6 -> EngineConfig.changeOpacity(10);
                    case 7 -> EngineConfig.nextPosition();
                    case 8 -> EngineConfig.centerPosition();
                }
            }
            default -> { }
        }
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (draggingScrollbar) {
            int top = contentTop();
            int viewportHeight = contentBottom() - top;
            int thumbHeight = scrollbarThumbHeight(pageContentHeight, viewportHeight);
            int trackTravel = Math.max(1, viewportHeight - thumbHeight);
            double thumbTop = dragY - scrollbarDragOffset;
            double progress = Math.max(0.0, Math.min(1.0, (thumbTop - top) / trackTravel));
            scroll = progress * maxScroll();
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingScrollbar) {
            draggingScrollbar = false;
            return true;
        }
        return super.mouseReleased(event);
    }

    private boolean hasScrollableContent() {
        return pageContentHeight > contentBottom() - contentTop();
    }

    private int scrollbarThumbHeight(int total, int viewportHeight) {
        if (total <= 0) return viewportHeight;
        return Math.min(viewportHeight, Math.max(28, viewportHeight * viewportHeight / total));
    }

    private int scrollbarThumbTop(int total, int viewportHeight) {
        int thumbHeight = scrollbarThumbHeight(total, viewportHeight);
        int travel = Math.max(0, viewportHeight - thumbHeight);
        double range = Math.max(1.0, total - viewportHeight);
        return contentTop() + (int) (travel * Math.max(0.0, Math.min(1.0, scroll / range)));
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (mouseX < panelLeft() || mouseY < contentTop() || mouseY > contentBottom()) return false;
        scroll = Math.max(0, Math.min(maxScroll(), scroll - verticalAmount * 28));
        return true;
    }

    private double maxScroll() {
        return Math.max(0, pageContentHeight - (contentBottom() - contentTop()));
    }

    @Override
    public void onClose() {
        beginClose();
    }
}
