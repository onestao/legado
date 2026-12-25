package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import io.legado.app.data.entities.TtsPluginTrust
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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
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

    @Query("SELECT * FROM tts_voice_pack_speakers WHERE id = :id LIMIT 1")
    fun getSpeakerById(id: String): TtsVoicePackSpeaker?

    @Update
    fun updateSpeaker(speaker: TtsVoicePackSpeaker)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSpeakers(speakers: List<TtsVoicePackSpeaker>)

    @Query("DELETE FROM tts_voice_pack_speakers WHERE engineCode = :engineCode COLLATE NOCASE")
    fun deleteSpeakersByEngine(engineCode: String)
}
