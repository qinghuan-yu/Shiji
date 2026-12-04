package com.shiji.core.ai.parser

import com.shiji.core.ai.api.FoodAnalysisResult
import kotlinx.serialization.json.*

/**
 * Parses AI food-analysis responses.
 * Tolerant of markdown fences, prose around the JSON, and both
 * camelCase / snake_case field names (different models emit either).
 */
object ResponseParser {

    fun parseFoodImageAnalysis(rawJson: String): Result<FoodAnalysisResult> =
        parseFoodAnalysis(rawJson, fromPhoto = true)

    fun parseFoodAnalysis(rawJson: String): Result<FoodAnalysisResult> =
        parseFoodAnalysis(rawJson, fromPhoto = false)

    private fun parseFoodAnalysis(rawJson: String, fromPhoto: Boolean): Result<FoodAnalysisResult> = runCatching {
        val cleaned = extractJson(rawJson)
        val json = Json.parseToJsonElement(cleaned).jsonObject

        val items = json["items"]?.jsonArray?.mapNotNull { element ->
            val obj = element.jsonObject
            val name = obj.str("name", "food_name", "foodName") ?: return@mapNotNull null
            val portion = obj.num("portion", "amount", "quantity")
            val unit = obj.str("portionUnit", "portion_unit", "unit") ?: "份"
            val nutrition = if (fromPhoto) obj.photoNutrition(portion, unit) else obj.nutrition()
            FoodAnalysisResult.FoodItem(
                name = name,
                portion = portion ?: 1.0,
                portionUnit = unit,
                calories = nutrition.calories ?: 0.0,
                proteinGrams = nutrition.protein ?: 0.0,
                carbsGrams = nutrition.carbs ?: 0.0,
                fatGrams = nutrition.fat ?: 0.0,
                confidence = obj.num("confidence", "score")?.toFloat() ?: 0.5f
            )
        } ?: emptyList()

        val totalCalories = if (fromPhoto) null else json.num("totalCalories", "total_calories", "total_kcal")
        FoodAnalysisResult(
            items = items,
            totalCalories = totalCalories ?: items.sumOf { it.calories },
            confidence = (json.num("confidence", "general_confidence", "overall_confidence")
                ?: 0.5).toFloat().coerceIn(0f, 1f),
            rawResponse = rawJson
        )
    }

    private fun JsonObject.photoNutrition(portion: Double?, unit: String): Nutrition {
        val per100 = this["nutritionPer100"] as? JsonObject ?: this["nutrition_per_100"] as? JsonObject
        val measuredUnit = unit.trim().lowercase() in setOf("g", "ml", "克", "毫升")
        if (per100 != null && measuredUnit && portion != null && portion.isFinite() && portion > 0.0) {
            per100.nutrition().forPhoto(portion / 100.0)?.let { return it }
        }
        // 兼容旧版模型返回的整份营养值，不重复乘以份量。
        return nutrition().forPhoto(1.0) ?: error("Missing calorie estimate for food image item")
    }

    private fun JsonObject.nutrition() = Nutrition(
        calories = num("calories", "kcal", "calorie"),
        protein = num("proteinGrams", "protein_grams", "protein"),
        carbs = num("carbsGrams", "carbs_grams", "carbs", "carbohydrates"),
        fat = num("fatGrams", "fat_grams", "fat")
    )

    private data class Nutrition(val calories: Double?, val protein: Double?, val carbs: Double?, val fat: Double?) {
        fun forPhoto(scale: Double): Nutrition? {
            val validProtein = protein.nonNegativeFinite()
            val validCarbs = carbs.nonNegativeFinite()
            val validFat = fat.nonNegativeFinite()
            val kcal = calories.nonNegativeFinite() ?: if (validProtein != null && validCarbs != null && validFat != null) {
                4 * validProtein + 4 * validCarbs + 9 * validFat
            } else {
                return null
            }
            val portionCalories = (kcal * scale).nonNegativeFinite() ?: return null
            return Nutrition(portionCalories, validProtein?.times(scale), validCarbs?.times(scale), validFat?.times(scale))
        }

        private fun Double?.nonNegativeFinite(): Double? = this?.takeIf { it.isFinite() && it >= 0.0 }
    }

    /** Extract JSON from potentially messy AI output (may contain markdown fences / prose). */
    fun extractJson(raw: String): String {
        var text = raw.trim()
        if (text.contains("```")) {
            text = text.substringAfter("```json").substringAfter("```").substringBeforeLast("```")
            if (text.isBlank()) text = raw.substringAfter("```").substringBeforeLast("```")
        }
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        return if (start >= 0 && end > start) text.substring(start, end + 1) else text
    }

    /** Quick check if AI thinks there's no food in the image. */
    fun hasNoFood(result: FoodAnalysisResult): Boolean =
        result.items.isEmpty() || result.confidence < 0.1f

    // ---- tolerant field readers ----

    private fun JsonObject.str(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { key -> this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } }

    private fun JsonObject.num(vararg keys: String): Double? =
        keys.firstNotNullOfOrNull { key ->
            (this[key] as? JsonPrimitive)?.let { p ->
                p.doubleOrNull ?: p.contentOrNull?.toDoubleOrNull()
            }
        }
}
