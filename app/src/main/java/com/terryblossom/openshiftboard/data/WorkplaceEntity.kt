package com.terryblossom.openshiftboard.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.terryblossom.openshiftboard.model.WorkplaceLike

@Entity(tableName = "workplaces")
data class WorkplaceEntity(
    @PrimaryKey(autoGenerate = true) override val id: Long = 0L,
    override val name: String,
    override val colorArgb: Int,
    override val baseHourlyRate: Int,
    override val nightPremiumPercent: Int = 25,
    override val transportAllowance: Int = 0,
    /** 1..31。31 は月末締めとして扱う。 */
    val payPeriodCloseDay: Int = 31,
    val sortOrder: Int = 0,
) : WorkplaceLike
