package com.shiji.app.ui.foodconfirm

import com.shiji.core.ai.api.FoodAnalysisResult
import java.math.MathContext
import java.math.RoundingMode
import java.util.UUID

/**
 * An AI-recognized food item in editable form.
 * Strings for numeric fields keep text editing natural; validated at save time.
 * Shared by camera / voice / text record flows.
 */
data class EditableFoodItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val portion: String,
    val portionUnit: String,
    val calories: String,
    val proteinGrams: Double,
    val carbsGrams: Double,
    val fatGrams: Double,
    val confidence: Float = 1f,
    private val nutritionPortion: Double? = portion.positivePortionAmount(),
    private val nutritionUnit: String = portionUnit.normalizedPortionUnit()
) {
    fun portionValue(): Double = portion.toDoubleOrNull() ?: 1.0
    fun caloriesValue(): Double = calories.toDoubleOrNull() ?: 0.0
    fun displayName(): String = name.trim().ifBlank { "未命名食物" }

    internal fun hasValidCameraInput(): Boolean =
        portion.positivePortionAmount() != null && portionUnit.isNotBlank() &&
            calories.nonNegativeAmount() != null &&
            proteinGrams.isValidNutrientAmount() && carbsGrams.isValidNutrientAmount() &&
            fatGrams.isValidNutrientAmount()

    internal fun withAdjustedPortion(value: String): EditableFoodItem {
        val next = value.positivePortionAmount() ?: return copy(portion = value)
        val previous = nutritionPortion ?: return copy(portion = value, nutritionPortion = next)
        if (next == previous) return copy(portion = value)

        val factor = next / previous
        val nextCalories = calories.nonNegativeAmount()?.times(factor)
        val nextProtein = proteinGrams * factor
        val nextCarbs = carbsGrams * factor
        val nextFat = fatGrams * factor
        if (!factor.isFinite() || factor <= 0.0 ||
            listOfNotNull(nextCalories, nextProtein, nextCarbs, nextFat).any { !it.isFinite() }
        ) return this

        return copy(
            portion = value,
            calories = nextCalories?.toPortionText() ?: calories,
            proteinGrams = nextProtein,
            carbsGrams = nextCarbs,
            fatGrams = nextFat,
            nutritionPortion = next
        )
    }

    internal fun withAdjustedPortionUnit(value: String): EditableFoodItem {
        val unit = value.normalizedPortionUnit()
        if (unit.isEmpty() || unit == nutritionUnit) return copy(portionUnit = value)
        // 份、克和毫升之间没有通用换算。下一次输入的份量作为新单位的基准。
        return copy(portionUnit = value, nutritionUnit = unit, nutritionPortion = null)
    }

    internal fun usesGrams(): Boolean = portionUnit.normalizedPortionUnit() == "g"

    internal fun measuredWeightGrams(): Double? =
        if (usesGrams() && nutritionPortion != null) portion.positivePortionAmount() else null

    companion object {
        fun from(item: FoodAnalysisResult.FoodItem): EditableFoodItem = EditableFoodItem(
            name = item.name,
            portion = if (item.portion % 1.0 == 0.0) item.portion.toInt().toString() else item.portion.toString(),
            portionUnit = item.portionUnit,
            calories = item.calories.toInt().toString(),
            proteinGrams = item.proteinGrams,
            carbsGrams = item.carbsGrams,
            fatGrams = item.fatGrams,
            confidence = item.confidence
        )
    }
}

internal fun List<EditableFoodItem>.solidWeightGrams(): Double? {
    val weights = filter(EditableFoodItem::usesGrams).map { it.measuredWeightGrams() ?: return null }
    return weights.sum().takeIf { it.isFinite() && it > 0.0 }
}

internal fun List<EditableFoodItem>.withSolidWeightGrams(totalGrams: Double): List<EditableFoodItem> {
    if (!totalGrams.isFinite() || totalGrams <= 0.0) return this
    val currentWeight = solidWeightGrams() ?: return this
    if (totalGrams == currentWeight) return this

    val solids = filter(EditableFoodItem::usesGrams)
    val largest = solids.maxBy { it.portionValue() }
    var remaining = totalGrams.toBigDecimal()
    val portions = mutableMapOf<String, String>()
    for (item in solids) {
        if (item.id == largest.id) continue
        val amount = totalGrams * (item.portionValue() / currentWeight)
        if (amount <= 0.0 || !amount.isFinite()) return this
        val exact = amount.toBigDecimal()
        val rounded = exact.setScale(2, RoundingMode.DOWN).takeIf { it.signum() > 0 } ?: exact
        portions[item.id] = rounded.stripTrailingZeros().toPlainString()
        remaining -= rounded
    }
    if (remaining.signum() <= 0) return this
    // 最大食物项吸收舍入余量，确保各项克数加起来等于输入的净重。
    portions[largest.id] = remaining.stripTrailingZeros().toPlainString()

    return map { item ->
        val portion = portions[item.id] ?: return@map item
        val adjusted = item.withAdjustedPortion(portion)
        if (adjusted.portion != portion) return this
        adjusted
    }
}

internal fun String.positivePortionAmount(): Double? = nonNegativeAmount()?.takeIf { it > 0.0 }

internal fun String.nonNegativeAmount(): Double? = toDoubleOrNull()?.takeIf { it.isValidNutrientAmount() }

internal fun Double.isValidNutrientAmount(): Boolean = isFinite() && this >= 0.0

private fun String.normalizedPortionUnit(): String = when (val unit = trim().lowercase()) {
    "克", "gram", "grams" -> "g"
    "毫升" -> "ml"
    else -> unit
}

private fun Double.toPortionText(): String =
    toBigDecimal().round(MathContext.DECIMAL64).stripTrailingZeros().toPlainString()

/** Meal suggestion from the current hour. */
fun guessMealType(): String = when (java.time.LocalTime.now().hour) {
    in 5..9 -> "BREAKFAST"
    in 10..14 -> "LUNCH"
    in 15..16 -> "SNACK"
    in 17..21 -> "DINNER"
    else -> "SNACK"
}

val MEAL_TYPE_OPTIONS = listOf(
    "BREAKFAST" to "🥣 早",
    "LUNCH" to "🍱 午",
    "DINNER" to "🍽️ 晚",
    "SNACK" to "🍎 加"
)
