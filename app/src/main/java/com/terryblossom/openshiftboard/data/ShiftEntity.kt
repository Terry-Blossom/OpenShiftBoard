package com.terryblossom.openshiftboard.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "shifts",
    foreignKeys = [
        ForeignKey(
            entity = WorkplaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workplaceId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("workplaceId"), Index("dateEpochDay")],
)
data class ShiftEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val workplaceId: Long,
    val dateEpochDay: Long,
    val startMinute: Int,
    val endMinute: Int,
    val breakMinutes: Int = 0,
    val notes: String = "",
)
