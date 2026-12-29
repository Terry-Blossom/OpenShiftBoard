package com.terryblossom.openshiftboard.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "workplaces")
data class WorkplaceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val colorArgb: Int,
    val baseHourlyRate: Int,
    val nightPremiumPercent: Int = 25,
    val transportAllowance: Int = 0,
    /** 1..31。31 は月末締めとして扱う。 */
    val payPeriodCloseDay: Int = 31,
    val sortOrder: Int = 0,
)
