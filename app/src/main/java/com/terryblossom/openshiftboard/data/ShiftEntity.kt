package com.terryblossom.openshiftboard.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.terryblossom.openshiftboard.model.ShiftLike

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
    override val workplaceId: Long,
    override val dateEpochDay: Long,
    override val startMinute: Int,
    override val endMinute: Int,
    override val breakMinutes: Int = 0,
    val notes: String = "",
) : ShiftLike
