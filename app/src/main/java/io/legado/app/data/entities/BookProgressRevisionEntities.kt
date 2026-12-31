package io.legado.app.data.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/** Local-only, database-owned progress publication evidence. Do not archive or sync. */
@Entity(tableName = "book_progress_generation")
data class BookProgressGeneration(
    @PrimaryKey val id: Int,
    val databaseNonce: String,
    val revision: Long,
    val enabled: Boolean,
)

@Entity(
    tableName = "book_progress_row_versions",
    foreignKeys = [ForeignKey(
        entity = Book::class,
        parentColumns = ["bookUrl"],
        childColumns = ["bookUrl"],
        onUpdate = ForeignKey.CASCADE,
        onDelete = ForeignKey.CASCADE,
    )],
)
data class BookProgressRowVersion(
    @PrimaryKey val bookUrl: String,
    val revision: Long,
)
