package io.legado.app.data.entities

import androidx.annotation.Keep
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Stable data-only metadata; never stores TTS credentials or executable source configuration. */
@Keep
@Entity(tableName = "knowledge_records", indices = [Index(value = ["kind", "scope"])])
data class KnowledgeRecord(
    @PrimaryKey val id: String,
    val kind: String,
    val scope: String,
    val payload: String,
    val updatedAt: Long
)
