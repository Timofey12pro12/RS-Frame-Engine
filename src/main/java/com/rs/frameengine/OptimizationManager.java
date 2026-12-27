package com.rs.frameengine;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

/**
 * Conservative, reversible optimization pass.
 * Unknown mod configs are deliberately left untouched.
 */
public final class OptimizationManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private OptimizationManager() {}

    private static int originalRenderDistance;
    private static int originalSimulationDistance;
    private static double originalEntityDistance;
    private static boolean originalCompactHud;
    private static boolean snapshotAvailable;
    private static final List<RuntimeBooleanSnapshot> RUNTIME_SODIUM_SNAPSHOT = new ArrayList<>();
    private static Object sodiumOptionsObject;
    private static byte[] sodiumConfigBytes;
    private static Path sodiumConfigPath;

    private record RuntimeBooleanSnapshot(Object target, java.lang.reflect.Field field, boolean value) {}

    public static String apply(Minecraft client) {
        List<String> changes = new ArrayList<>();
        originalRenderDistance = client.options.renderDistance().get();
        originalSimulationDistance = client.options.simulationDistance().get();
        originalEntityDistance = client.options.entityDistanceScaling().get();
        originalCompactHud = EngineConfig.isCompactHud();
        snapshotAvailable = true;
        RUNTIME_SODIUM_SNAPSHOT.clear();
        sodiumOptionsObject = null;
        sodiumConfigBytes = null;
        sodiumConfigPath = FabricLoader.getInstance().getConfigDir().resolve("sodium-options.json");
        if (Files.isRegularFile(sodiumConfigPath)) {
            try { sodiumConfigBytes = Files.readAllBytes(sodiumConfigPath); }
            catch (IOException exception) {
                RSFrameEngineClient.LOGGER.warn("Could not snapshot Sodium config for rollback", exception);
            }
        }
        Path backupDir = FabricLoader.getInstance().getConfigDir()
                .resolve("rs-frame-engine").resolve("backups");
        String stamp = LocalDateTime.now().format(STAMP);

        try {
            Files.createDirectories(backupDir);
            Path engineConfig = FabricLoader.getInstance().getConfigDir().resolve("rs-frame-engine.properties");
            if (Files.exists(engineConfig)) {
                Files.copy(engineConfig, backupDir.resolve("rs-frame-engine-" + stamp + ".properties"),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            if (!EngineConfig.isCompactHud()) {
                EngineConfig.setCompactHud(true);
                changes.add("RS Frame Engine: включён компактный HUD");
            }
            Path vanillaOptions = FabricLoader.getInstance().getGameDir().resolve("options.txt");
            if (Files.exists(vanillaOptions)) {
                Files.copy(vanillaOptions, backupDir.resolve("options-" + stamp + ".txt"),
                        StandardCopyOption.REPLACE_EXISTING);
            }

            int oldRender = client.options.renderDistance().get();
            int newRender = Math.min(oldRender, 5);
            if (newRender != oldRender) {
                client.options.renderDistance().set(newRender);
                changes.add("Minecraft: дальность прорисовки " + oldRender + " → " + newRender);
            }

            int oldSimulation = client.options.simulationDistance().get();
            int newSimulation = Math.min(oldSimulation, 5);
            if (newSimulation != oldSimulation) {
                client.options.simulationDistance().set(newSimulation);
                changes.add("Minecraft: дальность симуляции " + oldSimulation + " → " + newSimulation);
            }

            double oldEntity = client.options.entityDistanceScaling().get();
            double newEntity = Math.min(oldEntity, 0.75);
            if (newEntity < oldEntity) {
                client.options.entityDistanceScaling().set(newEntity);
                changes.add("Minecraft: дистанция сущностей " + Math.round(oldEntity * 100) + "% → "
                        + Math.round(newEntity * 100) + "%");
            }
            client.options.save();

            String sodium = applySodiumConfig(client, backupDir, stamp);
            if (!sodium.isEmpty()) changes.add(sodium);
        } catch (Exception exception) {
            RSFrameEngineClient.LOGGER.warn("Automatic optimization pass was partially applied", exception);
            changes.add("Часть настроек не удалось применить: " + exception.getClass().getSimpleName());
        }

        if (changes.isEmpty()) {
            return "Подходящие параметры уже оптимальны или Sodium не найден; неизвестные моды не изменялись.";
        }
        return String.join("; ", changes);
    }

    /**
     * Restores only values this optimizer changed. Unknown mod settings are never touched.
     * Called automatically when the matched verification pass regresses materially.
     */
    public static String rollback(Minecraft client) {
        if (!snapshotAvailable) return "Откат недоступен: снимок исходных настроек отсутствует";
        List<String> restored = new ArrayList<>();
        try {
            if (client.options.renderDistance().get() != originalRenderDistance) {
                client.options.renderDistance().set(originalRenderDistance);
                restored.add("дальность прорисовки");
            }
            if (client.options.simulationDistance().get() != originalSimulationDistance) {
                client.options.simulationDistance().set(originalSimulationDistance);
                restored.add("дальность симуляции");
            }
            if (Double.compare(client.options.entityDistanceScaling().get(), originalEntityDistance) != 0) {
                client.options.entityDistanceScaling().set(originalEntityDistance);
                restored.add("дистанция сущностей");
            }
            if (EngineConfig.isCompactHud() != originalCompactHud) {
                EngineConfig.setCompactHud(originalCompactHud);
                restored.add("HUD");
            }
            client.options.save();

            if (sodiumConfigBytes != null && sodiumConfigPath != null) {
                Files.write(sodiumConfigPath, sodiumConfigBytes);
                restored.add("конфиг Sodium");
            }
            if (sodiumOptionsObject != null && !RUNTIME_SODIUM_SNAPSHOT.isEmpty()) {
                for (RuntimeBooleanSnapshot item : RUNTIME_SODIUM_SNAPSHOT) {
                    item.field().setBoolean(item.target(), item.value());
                }
                Class<?> optionsClass = Class.forName("net.caffeinemc.mods.sodium.client.gui.SodiumOptions");
                optionsClass.getMethod("writeToDisk", optionsClass).invoke(null, sodiumOptionsObject);
                if (client.levelRenderer != null) {
                    try { client.levelRenderer.getClass().getMethod("allChanged").invoke(client.levelRenderer); }
                    catch (ReflectiveOperationException ignored) { }
                }
                restored.add("активные параметры Sodium");
            }
            snapshotAvailable = false;
            return restored.isEmpty() ? "Откат: изменённых значений не найдено"
                    : "Откат выполнен: " + String.join(", ", restored);
        } catch (Exception exception) {
            RSFrameEngineClient.LOGGER.warn("Automatic optimization rollback was incomplete", exception);
            return "Откат выполнен частично; ошибка: " + exception.getClass().getSimpleName();
        }
    }

    private static String applySodiumConfig(Minecraft client, Path backupDir, String stamp) throws IOException {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("sodium-options.json");
        if (!Files.isRegularFile(file)) return "";

        Files.copy(file, backupDir.resolve("sodium-options-" + stamp + ".json"),
                StandardCopyOption.REPLACE_EXISTING);

        String runtimeResult = tryApplyLoadedSodiumOptions(client);
        if (runtimeResult != null) return runtimeResult;

        String source = Files.readString(file);
        JsonObject root;
        try {
            root = JsonParser.parseString(source).getAsJsonObject();
        } catch (RuntimeException exception) {
            RSFrameEngineClient.LOGGER.warn("Sodium config is not a supported JSON object; leaving it unchanged.");
            return "Sodium: формат конфига не распознан";
        }

        JsonObject performance = childObject(root, "performance");
        JsonObject quality = childObject(root, "quality");
        List<String> changed = new ArrayList<>();
        boolean modified = false;

        modified |= setTrueIfPresent(performance, "use_entity_culling", changed, "отсечение сущностей");
        modified |= setTrueIfPresent(performance, "animate_only_visible_textures", changed, "анимация видимых текстур");
        modified |= setTrueIfPresent(performance, "use_block_face_culling", changed, "отсечение невидимых граней");
        modified |= setTrueIfPresent(performance, "use_fog_occlusion", changed, "отсечение тумана");
        modified |= setTrueIfPresent(quality, "hidden_fluid_culling", changed, "отсечение скрытой жидкости");
        modified |= setTrueIfPresent(quality, "use_closest_point_entity_sort", changed, "сортировка сущностей");

        if (!modified) return "Sodium: подходящие известные параметры уже включены или отсутствуют";
        Files.writeString(file, GSON.toJson(root));
        return "Sodium: конфиг сохранён (" + String.join(", ", changed)
                + "); если игра не подхватит изменения, потребуется перезапуск";
    }

    /**
     * Uses Sodium's public runtime options object without a compile-time Sodium dependency.
     * Returns null when this Sodium version does not expose the expected API.
     */
    private static String tryApplyLoadedSodiumOptions(Minecraft client) {
        try {
            Class<?> sodiumClientClass = Class.forName("net.caffeinemc.mods.sodium.client.SodiumClientMod");
            Object options = sodiumClientClass.getMethod("options").invoke(null);
            sodiumOptionsObject = options;
            Object performance = options.getClass().getField("performance").get(options);
            Object quality = options.getClass().getField("quality").get(options);
            List<String> changed = new ArrayList<>();
            boolean[] recognized = { false };

            setRuntimeBoolean(performance, "useEntityCulling", changed, recognized, "отсечение сущностей");
            setRuntimeBoolean(performance, "animateOnlyVisibleTextures", changed, recognized, "анимация видимых текстур");
            setRuntimeBoolean(performance, "useBlockFaceCulling", changed, recognized, "отсечение невидимых граней");
            setRuntimeBoolean(performance, "useFogOcclusion", changed, recognized, "отсечение тумана");
            setRuntimeBoolean(quality, "hiddenFluidCulling", changed, recognized, "отсечение скрытой жидкости");
            setRuntimeBoolean(quality, "useClosestPointEntitySort", changed, recognized, "сортировка сущностей");

            if (!recognized[0]) return null;
            if (changed.isEmpty()) return "Sodium: известные параметры уже включены";

            Class<?> optionsClass = Class.forName("net.caffeinemc.mods.sodium.client.gui.SodiumOptions");
            optionsClass.getMethod("writeToDisk", optionsClass).invoke(null, options);
            boolean rendererReloaded = false;
            if (client.levelRenderer != null) {
                try {
                    client.levelRenderer.getClass().getMethod("allChanged").invoke(client.levelRenderer);
                    rendererReloaded = true;
                } catch (ReflectiveOperationException ignored) {
                    // Some Sodium settings take effect only after a restart on this version.
                }
            }
            return "Sodium: применено в памяти и сохранено (" + String.join(", ") + ")"
                    + (rendererReloaded ? "; рендерер обновлён" : "; отдельным параметрам может понадобиться перезапуск");
        } catch (ReflectiveOperationException | LinkageError exception) {
            RSFrameEngineClient.LOGGER.info("Loaded Sodium runtime API unavailable; trying guarded config-file adapter.");
            return null;
        }
    }

    private static void setRuntimeBoolean(Object target, String fieldName, List<String> changed,
                                          boolean[] recognized, String label) throws ReflectiveOperationException {
        try {
            java.lang.reflect.Field field = target.getClass().getField(fieldName);
            if (field.getType() != boolean.class) return;
            recognized[0] = true;
            boolean previous = field.getBoolean(target);
            if (!previous) {
                RUNTIME_SODIUM_SNAPSHOT.add(new RuntimeBooleanSnapshot(target, field, previous));
                field.setBoolean(target, true);
                changed.add(label);
            }
        } catch (NoSuchFieldException ignored) {
            // Field not present in this Sodium release; leave it untouched.
        }
    }

    private static JsonObject childObject(JsonObject root, String name) {
        if (root == null || !root.has(name) || !root.get(name).isJsonObject()) return null;
        return root.getAsJsonObject(name);
    }

    private static boolean setTrueIfPresent(JsonObject object, String key,
                                            List<String> changed, String label) {
        if (object == null || !object.has(key) || !object.get(key).isJsonPrimitive()
                || !object.getAsJsonPrimitive(key).isBoolean()) return false;
        if (object.get(key).getAsBoolean()) return false;
        object.addProperty(key, true);
        changed.add(label);
        return true;
    }
}
