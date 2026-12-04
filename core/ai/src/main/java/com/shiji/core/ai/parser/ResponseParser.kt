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

        val suppliedConfidence = json.num("confidence", "general_confidence", "overall_confidence")
        val photoConfidence = suppliedConfidence?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)?.toFloat()
        val sourceItems = json["items"]?.jsonArray
        require(!fromPhoto || sourceItems != null) { "Missing items in food image response" }
        val items = sourceItems?.mapNotNull { element ->
            val obj = element.jsonObject
            val name = obj.str("name", "food_name", "foodName")
            if (name == null) {
                require(!fromPhoto) { "Missing food name in food image response" }
                return@mapNotNull null
            }
            val rawPortion = obj.num("portion", "amount", "quantity")
            val rawUnit = obj.str("portionUnit", "portion_unit", "unit") ?: "份"
            val photoUnit = if (fromPhoto) PhotoUnit.from(rawUnit) else null
            val portion = if (fromPhoto) obj.photoPortion(rawPortion, photoUnit) else rawPortion ?: 1.0
            val nutrition = if (fromPhoto) obj.photoNutrition(portion, photoUnit != null) else obj.nutrition()
            val itemConfidence = obj.num("confidence", "score")?.toFloat() ?: 0.5f
            FoodAnalysisResult.FoodItem(
                name = name,
                portion = portion,
                portionUnit = photoUnit?.canonical ?: rawUnit,
                calories = nutrition.calories ?: 0.0,
                proteinGrams = nutrition.protein ?: 0.0,
                carbsGrams = nutrition.carbs ?: 0.0,
                fatGrams = nutrition.fat ?: 0.0,
                confidence = if (fromPhoto) {
                    minOf(itemConfidence.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f, photoConfidence ?: 1f)
                } else {
                    itemConfidence
                }
            )
        } ?: emptyList()

        val totalCalories = if (fromPhoto) null else json.num("totalCalories", "total_calories", "total_kcal")
        val total = totalCalories ?: items.sumOf { it.calories }
        require(!fromPhoto || total.isFinite()) { "Food image calorie total is out of range" }
        FoodAnalysisResult(
            items = items,
            totalCalories = total,
            confidence = if (fromPhoto) photoConfidence ?: 0.5f else (suppliedConfidence ?: 0.5).toFloat().coerceIn(0f, 1f),
            rawResponse = rawJson
        )
    }

    private data class PhotoUnit(val canonical: String, val multiplier: Double = 1.0) {
        companion object {
            fun from(unit: String): PhotoUnit? = when (unit.trim().lowercase()) {
                "g", "克", "gram", "grams" -> PhotoUnit("g")
                "kg", "千克", "公斤", "kilogram", "kilograms" -> PhotoUnit("g", 1000.0)
                "ml", "毫升", "milliliter", "milliliters", "millilitre", "millilitres" -> PhotoUnit("ml")
                "l", "升", "liter", "liters", "litre", "litres" -> PhotoUnit("ml", 1000.0)
                else -> null
            }
        }
    }

    private fun JsonObject.photoPortion(rawPortion: Double?, unit: PhotoUnit?): Double {
        // Legacy per-serving output may omit its count, but a measured quantity must never default to 1 g/ml.
        val hasQuantityField = listOf("portion", "amount", "quantity").any { containsKey(it) }
        val portion = if (!hasQuantityField && unit == null) 1.0 else rawPortion
        val normalized = portion?.times(unit?.multiplier ?: 1.0)
        require(normalized != null && normalized.isFinite() && normalized > 0.0) {
            "Missing or invalid portion for food image item"
        }
        return normalized
    }

    private fun JsonObject.photoNutrition(portion: Double, hasMeasuredUnit: Boolean): Nutrition {
        val per100 = this["nutritionPer100"] as? JsonObject ?: this["nutrition_per_100"] as? JsonObject
        if (per100 != null && hasMeasuredUnit) {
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
            val scaled = listOf(validProtein, validCarbs, validFat).map { it?.times(scale) }
            if (scaled.any { it != null && !it.isFinite() }) return null
            return Nutrition(portionCalories, scaled[0], scaled[1], scaled[2])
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

    /** Low confidence is uncertainty, not evidence that the plate is empty. */
    fun hasNoFood(result: FoodAnalysisResult): Boolean = result.items.isEmpty()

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
