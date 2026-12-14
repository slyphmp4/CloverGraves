package com.slyph.clovergraves.storage;

import com.slyph.clovergraves.utils.CloverLogger;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class StorageMigration {

    private StorageMigration() {
    }

    public static void migrateIfNeeded(@NotNull File dataFolder, @NotNull GraveStorage target) {
        File legacy = new File(dataFolder, "data.json");
        if (!legacy.exists()) return;

        Path backup = legacy.toPath().resolveSibling("data.json.migrated");
        if (Files.exists(backup) || (target instanceof SqlGraveStorage sql ? sql.hasGraveData() : !target.loadAll().isEmpty())) {
            CloverLogger.warn("existing grave data or a prior migration was found, leaving data.json untouched");
            return;
        }

        JsonGraveStorage source = new JsonGraveStorage(dataFolder);
        List<GraveRecord> records = source.loadAll();
        if (records.isEmpty()) return;

        try {
            List<Long> ids = target.saveAll(records.stream().map(record -> record.withId(-1)).toList());
            if (ids.size() != records.size() || ids.stream().anyMatch(id -> id == null || id <= 0)) {
                throw new IllegalStateException("storage did not confirm every migrated grave");
            }
        } catch (RuntimeException ex) {
            throw new IllegalStateException("grave migration failed; data.json was left untouched", ex);
        }

        CloverLogger.info("migrated {} grave(s) from data.json into the database", records.size());

        try {
            Files.move(legacy.toPath(), backup);
        } catch (IOException ex) {
            throw new IllegalStateException("grave migration completed but data.json could not be archived", ex);
        }
    }
}
