package com.terryblossom.openshiftboard.model

/**
 * 給与計算に必要なシフトの共通ビュー。
 * Android の Room エンティティとデスクトップのデータクラスの双方が実装する。
 */
interface ShiftLike {
    val workplaceId: Long
    val dateEpochDay: Long
    val startMinute: Int
    val endMinute: Int
    val breakMinutes: Int
}

/** 給与計算に必要な職場の共通ビュー。 */
interface WorkplaceLike {
    val id: Long
    val name: String
    val colorArgb: Int
    val baseHourlyRate: Int
    val nightPremiumPercent: Int
    val transportAllowance: Int
}

/** プラットフォーム非依存のシフト表現（デスクトップ版・共有テストで使用）。 */
data class ShiftRecord(
    val id: Long = 0L,
    override val workplaceId: Long,
    override val dateEpochDay: Long,
    override val startMinute: Int,
    override val endMinute: Int,
    override val breakMinutes: Int = 0,
    val notes: String = "",
) : ShiftLike

/** プラットフォーム非依存の職場表現（デスクトップ版・共有テストで使用）。 */
data class WorkplaceRecord(
    override val id: Long = 0L,
    override val name: String,
    override val colorArgb: Int,
    override val baseHourlyRate: Int,
    override val nightPremiumPercent: Int = 25,
    override val transportAllowance: Int = 0,
    val payPeriodCloseDay: Int = 31,
    val sortOrder: Int = 0,
) : WorkplaceLike
