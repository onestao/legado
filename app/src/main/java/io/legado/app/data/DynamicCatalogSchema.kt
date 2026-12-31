package io.legado.app.data

import androidx.sqlite.db.SupportSQLiteDatabase

/** Local, non-exportable source evidence and durable ABA fencing. */
internal object DynamicCatalogSchema {
    fun createEvidenceTables(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS tts_dynamic_catalog_generation (
            id INTEGER NOT NULL PRIMARY KEY, revision INTEGER NOT NULL)""".trimIndent())
        db.execSQL("""CREATE TABLE IF NOT EXISTS tts_dynamic_catalog_sources (
            engineCode TEXT NOT NULL PRIMARY KEY, sourceId TEXT NOT NULL, ownerPackage TEXT NOT NULL,
            pluginId TEXT NOT NULL, certSha256 TEXT NOT NULL, versionCode INTEGER NOT NULL,
            packageLastUpdate INTEGER NOT NULL, established INTEGER NOT NULL, valid INTEGER NOT NULL,
            FOREIGN KEY(engineCode) REFERENCES tts_voice_pack_engines(engineCode) ON UPDATE NO ACTION ON DELETE CASCADE)""".trimIndent())
        db.execSQL("""CREATE TABLE IF NOT EXISTS tts_dynamic_catalog_presence (
            engineCode TEXT NOT NULL, speakerCode TEXT NOT NULL, sourceId TEXT NOT NULL,
            rowId TEXT NOT NULL, missing INTEGER NOT NULL,
            PRIMARY KEY(engineCode,speakerCode),
            FOREIGN KEY(engineCode) REFERENCES tts_dynamic_catalog_sources(engineCode) ON UPDATE NO ACTION ON DELETE CASCADE)""".trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_tts_dynamic_catalog_presence_engineCode ON tts_dynamic_catalog_presence(engineCode)")
    }

    fun installRuntimeFences(db: SupportSQLiteDatabase) {
        db.execSQL("INSERT OR IGNORE INTO tts_dynamic_catalog_generation(id,revision) VALUES(0,0)")
        // Trigger names stable and specific to v120. All writes advance the durable
        // revision even if an external writer changes A->B->A before refresh returns.
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS dyn120_engine_insert AFTER INSERT ON tts_voice_pack_engines BEGIN
            UPDATE tts_dynamic_catalog_generation SET revision=revision+1 WHERE id=0;
        END""".trimIndent())
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS dyn120_engine_delete AFTER DELETE ON tts_voice_pack_engines BEGIN
            UPDATE tts_dynamic_catalog_generation SET revision=revision+1 WHERE id=0;
        END""".trimIndent())
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS dyn120_engine_update AFTER UPDATE ON tts_voice_pack_engines BEGIN
            UPDATE tts_dynamic_catalog_generation SET revision=revision+1 WHERE id=0;
            UPDATE tts_dynamic_catalog_sources SET valid=0 WHERE engineCode=OLD.engineCode AND
                (OLD.engineCode IS NOT NEW.engineCode OR OLD.configJson IS NOT NEW.configJson OR
                 OLD.packPath IS NOT NEW.packPath OR OLD.isOffline IS NOT NEW.isOffline OR
                 OLD.sourcePluginId IS NOT NEW.sourcePluginId OR OLD.engineType IS NOT NEW.engineType);
            DELETE FROM tts_dynamic_catalog_presence WHERE engineCode=OLD.engineCode AND
                (OLD.engineCode IS NOT NEW.engineCode OR OLD.configJson IS NOT NEW.configJson OR
                 OLD.packPath IS NOT NEW.packPath OR OLD.isOffline IS NOT NEW.isOffline OR
                 OLD.sourcePluginId IS NOT NEW.sourcePluginId OR OLD.engineType IS NOT NEW.engineType);
        END""".trimIndent())
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS dyn120_speaker_insert AFTER INSERT ON tts_voice_pack_speakers BEGIN
            UPDATE tts_dynamic_catalog_generation SET revision=revision+1 WHERE id=0;
            DELETE FROM tts_dynamic_catalog_presence WHERE (engineCode=NEW.engineCode AND speakerCode=NEW.code) OR rowId=NEW.id;
        END""".trimIndent())
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS dyn120_speaker_delete AFTER DELETE ON tts_voice_pack_speakers BEGIN
            UPDATE tts_dynamic_catalog_generation SET revision=revision+1 WHERE id=0;
            DELETE FROM tts_dynamic_catalog_presence WHERE (engineCode=OLD.engineCode AND speakerCode=OLD.code) OR rowId=OLD.id;
        END""".trimIndent())
        // User tuning, UI extension, avatar, and sort changes keep existing
        // verified identity; provider descriptor/identity changes need re-proof.
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS dyn120_speaker_update AFTER UPDATE ON tts_voice_pack_speakers BEGIN
            UPDATE tts_dynamic_catalog_generation SET revision=revision+1 WHERE id=0;
            DELETE FROM tts_dynamic_catalog_presence WHERE
                ((engineCode=OLD.engineCode AND speakerCode=OLD.code) OR rowId=OLD.id OR
                 (engineCode=NEW.engineCode AND speakerCode=NEW.code) OR rowId=NEW.id) AND
                (OLD.id IS NOT NEW.id OR OLD.engineCode IS NOT NEW.engineCode OR OLD.code IS NOT NEW.code OR
                 OLD.name IS NOT NEW.name OR OLD.desc IS NOT NEW.desc OR OLD.groupName IS NOT NEW.groupName OR
                 OLD.gender IS NOT NEW.gender OR OLD.locale IS NOT NEW.locale OR OLD.sampleRate IS NOT NEW.sampleRate OR
                 OLD.param IS NOT NEW.param OR OLD.stylesJson IS NOT NEW.stylesJson OR OLD.isOnline IS NOT NEW.isOnline OR
                 OLD.tagsJson IS NOT NEW.tagsJson);
        END""".trimIndent())
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS dyn120_trust_insert AFTER INSERT ON tts_plugin_trust BEGIN
            UPDATE tts_dynamic_catalog_generation SET revision=revision+1 WHERE id=0;
            UPDATE tts_dynamic_catalog_sources SET valid=0 WHERE ownerPackage=NEW.packageName;
            DELETE FROM tts_dynamic_catalog_presence WHERE engineCode IN
                (SELECT engineCode FROM tts_dynamic_catalog_sources WHERE ownerPackage=NEW.packageName);
        END""".trimIndent())
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS dyn120_trust_update AFTER UPDATE ON tts_plugin_trust BEGIN
            UPDATE tts_dynamic_catalog_generation SET revision=revision+1 WHERE id=0;
            UPDATE tts_dynamic_catalog_sources SET valid=0 WHERE ownerPackage IN (OLD.packageName,NEW.packageName);
            DELETE FROM tts_dynamic_catalog_presence WHERE engineCode IN
                (SELECT engineCode FROM tts_dynamic_catalog_sources WHERE ownerPackage IN (OLD.packageName,NEW.packageName));
        END""".trimIndent())
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS dyn120_trust_delete AFTER DELETE ON tts_plugin_trust BEGIN
            UPDATE tts_dynamic_catalog_generation SET revision=revision+1 WHERE id=0;
            UPDATE tts_dynamic_catalog_sources SET valid=0 WHERE ownerPackage=OLD.packageName;
            DELETE FROM tts_dynamic_catalog_presence WHERE engineCode IN
                (SELECT engineCode FROM tts_dynamic_catalog_sources WHERE ownerPackage=OLD.packageName);
        END""".trimIndent())
    }
}
