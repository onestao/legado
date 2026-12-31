package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import io.legado.app.data.entities.TtsPluginTrust
import io.legado.app.data.entities.TtsDynamicCatalogGeneration
import io.legado.app.data.entities.TtsDynamicCatalogSource
import io.legado.app.data.entities.TtsDynamicCatalogPresence
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import kotlinx.coroutines.flow.Flow

@Dao
interface TtsPluginDao {

    @Query("SELECT * FROM tts_plugin_trust ORDER BY packageName")
    fun allTrust(): List<TtsPluginTrust>

    @Query("SELECT * FROM tts_plugin_trust WHERE packageName = :packageName")
    fun getTrust(packageName: String): TtsPluginTrust?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertTrust(trust: TtsPluginTrust)

    @Query("DELETE FROM tts_plugin_trust WHERE packageName = :packageName")
    fun deleteTrust(packageName: String)

    @Query("SELECT * FROM tts_voice_pack_engines ORDER BY name COLLATE NOCASE, engineCode")
    fun allEngines(): List<TtsVoicePackEngine>

    @Query("SELECT * FROM tts_voice_pack_engines ORDER BY name COLLATE NOCASE, engineCode")
    fun flowAllEngines(): Flow<List<TtsVoicePackEngine>>

    @Query("SELECT * FROM tts_voice_pack_engines WHERE engineCode = :engineCode COLLATE NOCASE")
    fun getEngine(engineCode: String): TtsVoicePackEngine?

    // UPDATE on conflict, never SQLite REPLACE (would cascade-delete speakers/proof).
    @Upsert
    fun upsertEngine(engine: TtsVoicePackEngine)

    // Restore must not REPLACE a parent row: SQLite would cascade-delete speakers.
    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertRestoredEngine(engine: TtsVoicePackEngine)

    @Update
    fun updateRestoredEngine(engine: TtsVoicePackEngine)

    @Query("UPDATE tts_voice_pack_engines SET configJson = :configJson, updatedAt = :updatedAt WHERE engineCode = :engineCode COLLATE NOCASE")
    fun updateEngineConfig(engineCode: String, configJson: String, updatedAt: Long)

    @Query("UPDATE tts_voice_pack_engines SET name = :name, updatedAt = :updatedAt WHERE engineCode = :engineCode COLLATE NOCASE")
    fun updateEngineName(engineCode: String, name: String, updatedAt: Long)

    @Query("DELETE FROM tts_voice_pack_engines WHERE engineCode = :engineCode COLLATE NOCASE")
    fun deleteEngine(engineCode: String)

    @Query("SELECT * FROM tts_voice_pack_speakers ORDER BY engineCode, sortOrder, name")
    fun allSpeakers(): List<TtsVoicePackSpeaker>

    @Query("SELECT * FROM tts_voice_pack_speakers ORDER BY engineCode, sortOrder, name")
    fun flowAllSpeakers(): Flow<List<TtsVoicePackSpeaker>>

    @Query("SELECT * FROM tts_voice_pack_speakers WHERE engineCode = :engineCode COLLATE NOCASE ORDER BY sortOrder, name")
    fun speakersByEngine(engineCode: String): List<TtsVoicePackSpeaker>

    @Query("SELECT * FROM tts_voice_pack_speakers WHERE engineCode = :engineCode COLLATE NOCASE AND code = :code LIMIT 1")
    fun getSpeaker(engineCode: String, code: String): TtsVoicePackSpeaker?

    @Query("SELECT * FROM tts_voice_pack_speakers WHERE engineCode = :engineCode COLLATE NOCASE AND code = :code")
    fun matchingDynamicSpeakerRows(engineCode: String, code: String): List<TtsVoicePackSpeaker>

    @Query("SELECT * FROM tts_voice_pack_speakers WHERE id = :id LIMIT 1")
    fun getSpeakerById(id: String): TtsVoicePackSpeaker?

    @Update
    fun updateSpeaker(speaker: TtsVoicePackSpeaker)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSpeakers(speakers: List<TtsVoicePackSpeaker>)

    @Query("DELETE FROM tts_voice_pack_speakers WHERE engineCode = :engineCode COLLATE NOCASE")
    fun deleteSpeakersByEngine(engineCode: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertDynamicSpeaker(speaker: TtsVoicePackSpeaker)

    @Query("SELECT revision FROM tts_dynamic_catalog_generation WHERE id = 0")
    fun dynamicGeneration(): Long?

    @Query("UPDATE tts_dynamic_catalog_generation SET revision = revision + 1 WHERE id = 0")
    fun advanceDynamicGeneration(): Int

    @Query("SELECT * FROM tts_dynamic_catalog_sources WHERE engineCode = :engineCode")
    fun dynamicSource(engineCode: String): TtsDynamicCatalogSource?

    @Query("SELECT * FROM tts_dynamic_catalog_sources WHERE engineCode = :engineCode COLLATE NOCASE")
    fun matchingDynamicSources(engineCode: String): List<TtsDynamicCatalogSource>

    @Query("SELECT * FROM tts_voice_pack_engines WHERE engineCode = :engineCode COLLATE NOCASE")
    fun matchingDynamicEngineRows(engineCode: String): List<TtsVoicePackEngine>

    @Query("SELECT * FROM tts_dynamic_catalog_sources")
    fun allDynamicSources(): List<TtsDynamicCatalogSource>

    @Upsert
    fun upsertDynamicSource(source: TtsDynamicCatalogSource)

    @Query("SELECT * FROM tts_dynamic_catalog_presence WHERE engineCode = :engineCode")
    fun dynamicPresence(engineCode: String): List<TtsDynamicCatalogPresence>

    @Query("SELECT * FROM tts_dynamic_catalog_presence")
    fun allDynamicPresence(): List<TtsDynamicCatalogPresence>

    @Query("SELECT * FROM tts_dynamic_catalog_presence WHERE engineCode = :engineCode AND speakerCode = :speakerCode")
    fun dynamicPresence(engineCode: String, speakerCode: String): TtsDynamicCatalogPresence?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertDynamicPresence(rows: List<TtsDynamicCatalogPresence>)

    @Query("DELETE FROM tts_dynamic_catalog_presence WHERE engineCode = :engineCode")
    fun clearDynamicPresence(engineCode: String)

    @Query("DELETE FROM tts_dynamic_catalog_presence")
    fun clearAllDynamicPresence()

    @Query("UPDATE tts_dynamic_catalog_sources SET valid = 0")
    fun invalidateAllDynamicSources()
}
