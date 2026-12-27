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

    public static String apply(Minecraft client) {
        List<String> changes = new ArrayList<>();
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
            int newRender = Math.min(oldRender, 6);
            if (newRender != oldRender) {
                client.options.renderDistance().set(newRender);
                changes.add("Minecraft: дальность прорисовки " + oldRender + " → " + newRender);
            }

            int oldSimulation = client.options.simulationDistance().get();
            int newSimulation = Math.min(oldSimulation, 4);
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

            String sodium = applySodiumConfig(backupDir, stamp);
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

    private static String applySodiumConfig(Path backupDir, String stamp) throws IOException {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("sodium-options.json");
        if (!Files.isRegularFile(file)) return "";
        String source = Files.readString(file);
        JsonObject root;
        try {
            root = JsonParser.parseString(source).getAsJsonObject();
        } catch (RuntimeException exception) {
            RSFrameEngineClient.LOGGER.warn("Sodium config is not a supported JSON object; leaving it unchanged.");
            return "Sodium: конфиг неизвестного формата, пропущен";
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

        if (!modified) return "Sodium: подходящие известные параметры не найдены";
        Files.copy(file, backupDir.resolve("sodium-options-" + stamp + ".json"),
                StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(file, GSON.toJson(root));
        return "Sodium: включено " + String.join(", ", changed);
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
