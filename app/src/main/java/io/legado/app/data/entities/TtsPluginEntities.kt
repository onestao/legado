package io.legado.app.data.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "tts_plugin_trust")
data class TtsPluginTrust(
    @PrimaryKey
    val packageName: String,
    val enabled: Boolean = false,
    val pinnedCertSha256: String = "",
    val displayName: String = "",
    val versionCode: Long = 0L,
    val updatedAt: Long = 0L
)

@Entity(tableName = "tts_voice_pack_engines")
data class TtsVoicePackEngine(
    @PrimaryKey
    val engineCode: String,
    val name: String = "",
    val engineType: String = "inner",
    val note: String = "",
    val packPath: String = "",
    val isOffline: Boolean = false,
    val configJson: String = "{}",
    val sourcePluginId: String = "",
    val updatedAt: Long = 0L
)

@Entity(
    tableName = "tts_voice_pack_speakers",
    indices = [Index("engineCode")],
    foreignKeys = [
        ForeignKey(
            entity = TtsVoicePackEngine::class,
            parentColumns = ["engineCode"],
            childColumns = ["engineCode"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class TtsVoicePackSpeaker(
    @PrimaryKey
    val id: String,
    val engineCode: String,
    val code: String,
    val name: String,
    val desc: String = "",
    val groupName: String = "",
    val gender: Int = 0,
    val locale: String = "zh-CN",
    val sampleRate: Int = 24000,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val volume: Float = 1.0f,
    val param: String = "",
    val extendUiJson: String = "",
    val stylesJson: String = "[]",
    val avatarPath: String = "",
    val isOnline: Boolean = true,
    val tagsJson: String = "[]",
    val sortOrder: Int = 0
)
