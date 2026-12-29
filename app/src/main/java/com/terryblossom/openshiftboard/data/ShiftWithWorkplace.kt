package com.terryblossom.openshiftboard.data

import androidx.room.Embedded
import androidx.room.Relation

data class ShiftWithWorkplace(
    @Embedded val shift: ShiftEntity,
    @Relation(parentColumn = "workplaceId", entityColumn = "id")
    val workplace: WorkplaceEntity,
)
