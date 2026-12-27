package com.rs.frameengine;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

/**
 * Conservative optimization transaction.
 * The original values are journaled before any setting is changed, so a crash
 * during Benchmark can be recovered on the next client launch.
 */
public final class OptimizationManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final Path CONFIG_DIR = FabricLoader.getInstance().getConfigDir();
    private static final Path BACKUP_DIR = CONFIG_DIR.resolve("rs-frame-engine").resolve("backups");
    private static final Path PENDING_FILE = CONFIG_DIR.resolve("rs-frame-engine")
            .resolve("pending-rollback.properties");
    private static final Path SODIUM_FILE = CONFIG_DIR.resolve("sodium-options.json");

    private static int originalRenderDistance;
    private static int originalSimulationDistance;
    private static double originalEntityDistance;
    private static boolean originalCompactHud;
    private static int appliedRenderDistance;
    private static int appliedSimulationDistance;
    private static double appliedEntityDistance;
    private static boolean appliedCompactHud = true;
    private static boolean snapshotAvailable;
    private static boolean sodiumConfigExisted;
    private static boolean sodiumModified;
    private static boolean transactionPending;
    private static boolean startupRecoveryInProgress;
    private static String sodiumBackupName = "";
    private static final List<RuntimeBooleanSnapshot> RUNTIME_SODIUM_SNAPSHOT = new ArrayList<>();
    private static Object sodiumOptionsObject;

    private record RuntimeBooleanSnapshot(
            Object target, Field field, String group, String fieldName, boolean value) {}

    private OptimizationManager() {}

    public static String apply(Minecraft client) {
        List<String> changes = new ArrayList<>();
        originalRenderDistance = client.options.renderDistance().get();
        originalSimulationDistance = client.options.simulationDistance().get();
        originalEntityDistance = client.options.entityDistanceScaling().get();
        originalCompactHud = EngineConfig.isCompactHud();
        appliedRenderDistance = Math.min(originalRenderDistance, 5);
        appliedSimulationDistance = Math.min(originalSimulationDistance, 5);
        appliedEntityDistance = Math.min(originalEntityDistance, 0.75);
        appliedCompactHud = true;
        snapshotAvailable = true;
        sodiumConfigExisted = Files.isRegularFile(SODIUM_FILE);
        sodiumModified = false;
        transactionPending = false;
        sodiumBackupName = "";
        RUNTIME_SODIUM_SNAPSHOT.clear();
        sodiumOptionsObject = null;
        String stamp = LocalDateTime.now().format(STAMP);

        try {
            if (Files.exists(PENDING_FILE)) {
                return "Найдена незавершённая транзакция. Сначала требуется восстановление исходных настроек.";
            }
            Files.createDirectories(BACKUP_DIR);

            Path engineConfig = CONFIG_DIR.resolve("rs-frame-engine.properties");
            if (Files.exists(engineConfig)) {
                Files.copy(engineConfig, BACKUP_DIR.resolve("rs-frame-engine-" + stamp + ".properties"),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            Path vanillaOptions = FabricLoader.getInstance().getGameDir().resolve("options.txt");
            if (Files.exists(vanillaOptions)) {
                Files.copy(vanillaOptions, BACKUP_DIR.resolve("options-" + stamp + ".txt"),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            if (sodiumConfigExisted) {
                sodiumBackupName = "sodium-options-" + stamp + ".json";
                Files.copy(SODIUM_FILE, BACKUP_DIR.resolve(sodiumBackupName),
                        StandardCopyOption.REPLACE_EXISTING);
            }

            // This durable journal must exist before the first live setting is changed.
            writePendingJournal();
            transactionPending = true;

            if (!EngineConfig.isCompactHud()) {
                EngineConfig.setCompactHud(true);
                changes.add("RS Frame Engine: включён компактный HUD");
            }

            if (appliedRenderDistance != originalRenderDistance) {
                client.options.renderDistance().set(appliedRenderDistance);
                changes.add("Minecraft: дальность прорисовки " + originalRenderDistance + " → " + appliedRenderDistance);
            }

            if (appliedSimulationDistance != originalSimulationDistance) {
                client.options.simulationDistance().set(appliedSimulationDistance);
                changes.add("Minecraft: дальность симуляции " + originalSimulationDistance + " → " + appliedSimulationDistance);
            }

            if (appliedEntityDistance < originalEntityDistance) {
                client.options.entityDistanceScaling().set(appliedEntityDistance);
                changes.add("Minecraft: дистанция сущностей " + Math.round(originalEntityDistance * 100)
                        + "% → " + Math.round(appliedEntityDistance * 100) + "%");
            }
            client.options.save();

            String sodium = applySodiumConfig(client);
            if (!sodium.isEmpty()) changes.add(sodium);
        } catch (Exception exception) {
            RSFrameEngineClient.LOGGER.warn("Automatic optimization transaction failed", exception);
            String rollbackResult = transactionPending
                    ? rollback(client)
                    : "Откат не требовался: изменения ещё не начинались";
            changes.add("Ошибка оптимизации: " + exception.getClass().getSimpleName()
                    + "; " + rollbackResult);
        }

        if (changes.isEmpty()) {
            return "Подходящие параметры уже оптимальны или Sodium не найден; неизвестные моды не изменялись.";
        }
        return String.join("; ", changes);
    }

    /**
     * Restore values changed by this optimizer. The source can be the current
     * process snapshot or the durable journal left by an interrupted session.
     */
    public static String rollback(Minecraft client) {
        if (!snapshotAvailable && !Files.isRegularFile(PENDING_FILE)) {
            return "Откат недоступен: активная транзакция не найдена";
        }

        List<String> restored = new ArrayList<>();
        Properties journal = new Properties();
        try {
            if (Files.isRegularFile(PENDING_FILE)) {
                try (InputStream input = Files.newInputStream(PENDING_FILE)) {
                    journal.load(input);
                }
            }

            int render = snapshotAvailable ? originalRenderDistance
                    : Integer.parseInt(required(journal, "minecraft.renderDistance"));
            int simulation = snapshotAvailable ? originalSimulationDistance
                    : Integer.parseInt(required(journal, "minecraft.simulationDistance"));
            double entity = snapshotAvailable ? originalEntityDistance
                    : Double.parseDouble(required(journal, "minecraft.entityDistance"));
            boolean compact = snapshotAvailable ? originalCompactHud
                    : Boolean.parseBoolean(required(journal, "rs.compactHud"));
            int appliedRender = snapshotAvailable ? appliedRenderDistance
                    : Integer.parseInt(journal.getProperty("minecraft.appliedRenderDistance", Integer.toString(Math.min(render, 5))));
            int appliedSimulation = snapshotAvailable ? appliedSimulationDistance
                    : Integer.parseInt(journal.getProperty("minecraft.appliedSimulationDistance", Integer.toString(Math.min(simulation, 5))));
            double appliedEntity = snapshotAvailable ? appliedEntityDistance
                    : Double.parseDouble(journal.getProperty("minecraft.appliedEntityDistance", Double.toString(Math.min(entity, 0.75))));
            boolean appliedCompact = snapshotAvailable ? appliedCompactHud
                    : Boolean.parseBoolean(journal.getProperty("rs.appliedCompactHud", "true"));

            int currentRender = client.options.renderDistance().get();
            if (currentRender == appliedRender && currentRender != render) {
                client.options.renderDistance().set(render);
                restored.add("дальность прорисовки");
            } else if (currentRender != render) {
                restored.add("дальность прорисовки изменена пользователем; сохранено текущее значение");
            }
            int currentSimulation = client.options.simulationDistance().get();
            if (currentSimulation == appliedSimulation && currentSimulation != simulation) {
                client.options.simulationDistance().set(simulation);
                restored.add("дальность симуляции");
            } else if (currentSimulation != simulation) {
                restored.add("дальность симуляции изменена пользователем; сохранено текущее значение");
            }
            double currentEntity = client.options.entityDistanceScaling().get();
            if (Double.compare(currentEntity, appliedEntity) == 0
                    && Double.compare(currentEntity, entity) != 0) {
                client.options.entityDistanceScaling().set(entity);
                restored.add("дистанция сущностей");
            } else if (Double.compare(currentEntity, entity) != 0) {
                restored.add("дистанция сущностей изменена пользователем; сохранено текущее значение");
            }
            boolean currentCompact = EngineConfig.isCompactHud();
            if (currentCompact == appliedCompact && currentCompact != compact) {
                EngineConfig.setCompactHud(compact);
                restored.add("HUD");
            } else if (currentCompact != compact) {
                restored.add("HUD изменён пользователем; сохранено текущее значение");
            }
            client.options.save();

            boolean reloadWasScheduled = startupRecoveryInProgress
                    && Boolean.parseBoolean(journal.getProperty("sodium.reloadRequired", "false"));
            boolean runtimeRestored = reloadWasScheduled || restoreRuntimeSodium(journal);
            boolean configExisted = snapshotAvailable
                    ? sodiumConfigExisted
                    : Boolean.parseBoolean(journal.getProperty("sodium.configExisted", "false"));
            boolean configModified = sodiumModified
                    || Boolean.parseBoolean(journal.getProperty("sodium.modified", "false"));
            boolean hasRuntimeSnapshot = journal.stringPropertyNames().stream()
                    .anyMatch(key -> key.startsWith("sodium.runtime."));
            Path sodiumBackup = safeSodiumBackupPath(
                    journal.getProperty("sodium.backup", snapshotAvailable ? sodiumBackupName : ""));

            if (configExisted && configModified) {
                if (!reloadWasScheduled && (sodiumBackup == null || !Files.isRegularFile(sodiumBackup))) {
                    throw new IOException("Оригинальная резервная копия Sodium не найдена");
                }
                if (hasRuntimeSnapshot && runtimeRestored) {
                    // The runtime adapter saved only the booleans it changed; keep unrelated user edits.
                    restored.add(reloadWasScheduled
                            ? "исходные параметры Sodium загружены при повторном запуске"
                            : "изменённые параметры Sodium восстановлены");
                } else if (hasRuntimeSnapshot) {
                    // Runtime fields could not be restored in this process. Merge only the
                    // known RS-modified keys back into the config and keep the journal for restart.
                    restoreSodiumJsonBackup(sodiumBackup);
                    restored.add("изменённые параметры Sodium восстановлены в конфиге");
                } else {
                    // JSON fallback: merge back only keys RS changed, preserving unrelated edits.
                    restoreSodiumJsonBackup(sodiumBackup);
                    restored.add("изменённые параметры конфига Sodium восстановлены");
                }
            } else if (!configExisted && configModified && !reloadWasScheduled) {
                Files.deleteIfExists(SODIUM_FILE);
                restored.add("новый конфиг Sodium удалён");
            }
            if (runtimeRestored && !reloadWasScheduled) restored.add("активные параметры Sodium");

            boolean runtimeNeedsRestart = hasRuntimeSnapshot && !runtimeRestored;
            if (runtimeNeedsRestart && startupRecoveryInProgress) {
                // Sodium was initialized before this mod's client entrypoint. The config
                // is restored on disk, but live options need one more launch to reload it.
                journal.setProperty("sodium.reloadRequired", "true");
                writePropertiesAtomically(PENDING_FILE, journal);
                return "Откат не завершён полностью: исходный конфиг восстановлен на диске; "
                        + "перезапусти игру ещё раз для загрузки исходных параметров. Журнал сохранён.";
            }
            if (runtimeNeedsRestart && !startupRecoveryInProgress) {
                // The live fields could not be restored, but the disk config has been
                // restored (or an intentional user deletion preserved). Let Sodium load
                // that final on-disk state on the next process launch before clearing the journal.
                journal.setProperty("sodium.reloadRequired", "true");
                writePropertiesAtomically(PENDING_FILE, journal);
                return "Откат не завершён полностью: конфигурация подготовлена; перезапусти игру "
                        + "для загрузки исходных параметров Sodium. Журнал сохранён.";
            }

            // During next-launch recovery, the original Sodium config was loaded before
            // this callback. If reflection is unavailable, that newly loaded state is authoritative.
            if (runtimeNeedsRestart) {
                restored.add("исходные параметры Sodium загружены из восстановленной конфигурации");
            }

            Files.deleteIfExists(PENDING_FILE);
            clearMemorySnapshot();
            return restored.isEmpty() ? "Откат выполнен: исходные значения уже были установлены"
                    : "Откат выполнен: " + String.join(", ", restored);
        } catch (Exception exception) {
            RSFrameEngineClient.LOGGER.warn("Optimization rollback/recovery was incomplete", exception);
            return "Откат не завершён; журнал сохранён для повторного восстановления: "
                    + exception.getClass().getSimpleName();
        }
    }

    /** Recover an optimization left pending by a crash, force-stop or device reboot. */
    public static String recoverPendingRollback(Minecraft client) {
        if (!Files.isRegularFile(PENDING_FILE)) return "";
        snapshotAvailable = false;
        sodiumModified = false;
        sodiumConfigExisted = false;
        RUNTIME_SODIUM_SNAPSHOT.clear();
        sodiumOptionsObject = null;
        startupRecoveryInProgress = true;
        try {
            RSFrameEngineClient.LOGGER.warn("Found an unfinished RS Frame Engine optimization transaction; restoring it.");
            return rollback(client);
        } finally {
            startupRecoveryInProgress = false;
        }
    }

    public static boolean hasPendingRollback() {
        return Files.isRegularFile(PENDING_FILE);
    }

    /** Mark the matched before/after pass as accepted and discard the recovery journal. */
    public static String commit() {
        try {
            Files.deleteIfExists(PENDING_FILE);
            clearMemorySnapshot();
            return "Транзакция оптимизации подтверждена";
        } catch (IOException exception) {
            RSFrameEngineClient.LOGGER.warn("Could not finalize RS Frame Engine optimization transaction", exception);
            return "Не удалось удалить журнал; при следующем запуске настройки могут быть восстановлены";
        }
    }

    private static void clearMemorySnapshot() {
        snapshotAvailable = false;
        transactionPending = false;
        sodiumModified = false;
        sodiumConfigExisted = false;
        sodiumBackupName = "";
        sodiumOptionsObject = null;
        RUNTIME_SODIUM_SNAPSHOT.clear();
    }

    private static void restoreSodiumJsonBackup(Path backup) throws IOException {
        if (startupRecoveryInProgress) {
            // No user edits can occur between a process crash and this startup recovery.
            writeBytesAtomically(SODIUM_FILE, Files.readAllBytes(backup));
            return;
        }
        if (!Files.isRegularFile(SODIUM_FILE)) {
            // Preserve an intentional deletion made while the Benchmark was running.
            return;
        }

        JsonObject original;
        JsonObject current;
        try {
            original = JsonParser.parseString(Files.readString(backup)).getAsJsonObject();
            current = JsonParser.parseString(Files.readString(SODIUM_FILE)).getAsJsonObject();
        } catch (RuntimeException exception) {
            throw new IOException("Не удалось безопасно объединить текущий конфиг Sodium с резервной копией", exception);
        }

        boolean modified = false;
        modified |= restoreFalseBoolean(original, current, "performance", "use_entity_culling");
        modified |= restoreFalseBoolean(original, current, "performance", "animate_only_visible_textures");
        modified |= restoreFalseBoolean(original, current, "performance", "use_block_face_culling");
        modified |= restoreFalseBoolean(original, current, "performance", "use_fog_occlusion");
        modified |= restoreFalseBoolean(original, current, "quality", "hidden_fluid_culling");
        modified |= restoreFalseBoolean(original, current, "quality", "use_closest_point_entity_sort");
        if (modified) writeStringAtomically(SODIUM_FILE, GSON.toJson(current));
    }

    private static boolean restoreFalseBoolean(JsonObject original, JsonObject current,
                                               String section, String key) {
        JsonObject originalSection = childObject(original, section);
        JsonObject currentSection = childObject(current, section);
        if (originalSection == null || currentSection == null
                || !originalSection.has(key) || !currentSection.has(key)
                || !originalSection.get(key).isJsonPrimitive()
                || !currentSection.get(key).isJsonPrimitive()
                || !originalSection.getAsJsonPrimitive(key).isBoolean()
                || !currentSection.getAsJsonPrimitive(key).isBoolean()) return false;

        boolean originalValue = originalSection.get(key).getAsBoolean();
        boolean currentValue = currentSection.get(key).getAsBoolean();
        if (!originalValue && currentValue) {
            currentSection.addProperty(key, false);
            return true;
        }
        return false;
    }

    private static String applySodiumConfig(Minecraft client) throws IOException {
        if (!Files.isRegularFile(SODIUM_FILE)) return "";

        String runtimeResult = tryApplyLoadedSodiumOptions(client);
        if (runtimeResult != null) return runtimeResult;

        String source = Files.readString(SODIUM_FILE);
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
        sodiumModified = true;
        writePendingJournal();
        writeStringAtomically(SODIUM_FILE, GSON.toJson(root));
        return "Sodium: конфиг сохранён (" + String.join(", ", changed)
                + "); если игра не подхватит изменения, потребуется перезапуск";
    }

    /**
     * Uses Sodium's runtime options object without a compile-time Sodium dependency.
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

            setRuntimeBoolean(performance, "performance", "useEntityCulling", changed, recognized, "отсечение сущностей");
            setRuntimeBoolean(performance, "performance", "animateOnlyVisibleTextures", changed, recognized, "анимация видимых текстур");
            setRuntimeBoolean(performance, "performance", "useBlockFaceCulling", changed, recognized, "отсечение невидимых граней");
            setRuntimeBoolean(performance, "performance", "useFogOcclusion", changed, recognized, "отсечение тумана");
            setRuntimeBoolean(quality, "quality", "hiddenFluidCulling", changed, recognized, "отсечение скрытой жидкости");
            setRuntimeBoolean(quality, "quality", "useClosestPointEntitySort", changed, recognized, "сортировка сущностей");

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
            return "Sodium: применено в памяти и сохранено (" + String.join(", ", changed) + ")"
                    + (rendererReloaded ? "; рендерер обновлён" : "; отдельным параметрам может понадобиться перезапуск");
        } catch (ReflectiveOperationException | LinkageError exception) {
            if (!RUNTIME_SODIUM_SNAPSHOT.isEmpty()) {
                RSFrameEngineClient.LOGGER.warn("Sodium runtime options were partially changed; refusing the config-file fallback.", exception);
                return "Ошибка оптимизации Sodium runtime: " + exception.getClass().getSimpleName();
            }
            RSFrameEngineClient.LOGGER.info("Loaded Sodium runtime API unavailable; trying guarded config-file adapter.");
            return null;
        }
    }

    private static void setRuntimeBoolean(Object target, String group, String fieldName, List<String> changed,
                                          boolean[] recognized, String label) throws ReflectiveOperationException {
        try {
            Field field = target.getClass().getField(fieldName);
            if (field.getType() != boolean.class) return;
            recognized[0] = true;
            boolean previous = field.getBoolean(target);
            if (!previous) {
                RUNTIME_SODIUM_SNAPSHOT.add(new RuntimeBooleanSnapshot(target, field, group, fieldName, previous));
                sodiumModified = true;
                try {
                    writePendingJournal();
                } catch (IOException exception) {
                    RUNTIME_SODIUM_SNAPSHOT.remove(RUNTIME_SODIUM_SNAPSHOT.size() - 1);
                    sodiumModified = !RUNTIME_SODIUM_SNAPSHOT.isEmpty();
                    throw new ReflectiveOperationException("Could not persist Sodium rollback journal", exception);
                }
                field.setBoolean(target, true);
                changed.add(label);
            }
        } catch (NoSuchFieldException ignored) {
            // Field not present in this Sodium release; leave it untouched.
        }
    }

    private static boolean restoreRuntimeSodium(Properties journal) {
        List<RuntimeBooleanSnapshot> snapshots = new ArrayList<>(RUNTIME_SODIUM_SNAPSHOT);
        if (snapshots.isEmpty()) {
            for (String key : journal.stringPropertyNames()) {
                if (!key.startsWith("sodium.runtime.")) continue;
                String name = key.substring("sodium.runtime.".length());
                String group = "";
                String fieldName = name;
                int separator = name.indexOf('.');
                if (separator > 0) {
                    String prefix = name.substring(0, separator);
                    if ("performance".equals(prefix) || "quality".equals(prefix)) {
                        group = prefix;
                        fieldName = name.substring(separator + 1);
                    }
                }
                snapshots.add(new RuntimeBooleanSnapshot(null, null, group, fieldName,
                        Boolean.parseBoolean(journal.getProperty(key))));
            }
        }
        if (snapshots.isEmpty()) return false;

        try {
            Object options = sodiumOptionsObject;
            if (options == null) {
                Class<?> sodiumClientClass = Class.forName("net.caffeinemc.mods.sodium.client.SodiumClientMod");
                options = sodiumClientClass.getMethod("options").invoke(null);
                sodiumOptionsObject = options;
            }
            Object performance = options.getClass().getField("performance").get(options);
            Object quality = options.getClass().getField("quality").get(options);
            for (RuntimeBooleanSnapshot item : snapshots) {
                Field field = item.field();
                Object target = item.target();
                if (field == null) {
                    if ("quality".equals(item.group())) {
                        target = target != null ? target : quality;
                        field = target.getClass().getField(item.fieldName());
                    } else if ("performance".equals(item.group())) {
                        target = target != null ? target : performance;
                        field = target.getClass().getField(item.fieldName());
                    } else {
                        try {
                            field = performance.getClass().getField(item.fieldName());
                            target = target != null ? target : performance;
                        } catch (NoSuchFieldException ignored) {
                            field = quality.getClass().getField(item.fieldName());
                            target = target != null ? target : quality;
                        }
                    }
                }
                if (target == null) {
                    target = "quality".equals(item.group()) ? quality : performance;
                }
                // Only undo the exact value written by RS. Preserve a user's later change.
                if (field.getBoolean(target)) {
                    field.setBoolean(target, item.value());
                }
            }
            Class<?> optionsClass = Class.forName("net.caffeinemc.mods.sodium.client.gui.SodiumOptions");
            optionsClass.getMethod("writeToDisk", optionsClass).invoke(null, options);
            return true;
        } catch (ReflectiveOperationException | LinkageError exception) {
            RSFrameEngineClient.LOGGER.warn("Could not restore Sodium's live runtime options; the original config file will still be restored.", exception);
            return false;
        }
    }

    private static void writePendingJournal() throws IOException {
        Properties properties = new Properties();
        properties.setProperty("schema", "2");
        properties.setProperty("created", LocalDateTime.now().toString());
        properties.setProperty("minecraft.renderDistance", Integer.toString(originalRenderDistance));
        properties.setProperty("minecraft.simulationDistance", Integer.toString(originalSimulationDistance));
        properties.setProperty("minecraft.entityDistance", Double.toString(originalEntityDistance));
        properties.setProperty("minecraft.appliedRenderDistance", Integer.toString(appliedRenderDistance));
        properties.setProperty("minecraft.appliedSimulationDistance", Integer.toString(appliedSimulationDistance));
        properties.setProperty("minecraft.appliedEntityDistance", Double.toString(appliedEntityDistance));
        properties.setProperty("rs.compactHud", Boolean.toString(originalCompactHud));
        properties.setProperty("rs.appliedCompactHud", Boolean.toString(appliedCompactHud));
        properties.setProperty("sodium.configExisted", Boolean.toString(sodiumConfigExisted));
        properties.setProperty("sodium.modified", Boolean.toString(sodiumModified));
        properties.setProperty("sodium.backup", sodiumBackupName);
        for (RuntimeBooleanSnapshot snapshot : RUNTIME_SODIUM_SNAPSHOT) {
            properties.setProperty("sodium.runtime." + snapshot.group() + "." + snapshot.fieldName(),
                    Boolean.toString(snapshot.value()));
        }
        writePropertiesAtomically(PENDING_FILE, properties);
    }

    private static void writeStringAtomically(Path target, String content) throws IOException {
        writeBytesAtomically(target, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytesAtomically(Path target, byte[] content) throws IOException {
        Files.createDirectories(target.getParent());
        Path temporary = target.resolveSibling(target.getFileName().toString() + ".rsfe.tmp");
        try {
            Files.write(temporary, content);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException exception) {
            try { Files.deleteIfExists(temporary); }
            catch (IOException cleanupError) { exception.addSuppressed(cleanupError); }
            throw exception;
        }
    }

    private static void writePropertiesAtomically(Path target, Properties properties) throws IOException {
        Files.createDirectories(target.getParent());
        Path temporary = target.resolveSibling(target.getFileName().toString() + ".tmp");
        try (OutputStream output = Files.newOutputStream(temporary)) {
            properties.store(output, "RS Frame Engine pending optimization rollback");
        }
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Path safeSodiumBackupPath(String name) {
        if (name == null || name.isBlank() || !Path.of(name).getFileName().toString().equals(name)
                || !name.startsWith("sodium-options-") || !name.endsWith(".json")) return null;
        return BACKUP_DIR.resolve(name);
    }

    private static String required(Properties properties, String key) throws IOException {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) throw new IOException("В журнале отсутствует поле " + key);
        return value;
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
