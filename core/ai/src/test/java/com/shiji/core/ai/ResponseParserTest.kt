package com.shiji.core.ai.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponseParserTest {

    @Test
    fun `parses clean camelCase json`() {
        val raw = """
        {
          "items": [
            {"name": "宫保鸡丁盖饭", "portion": 1, "portionUnit": "份",
             "calories": 650, "proteinGrams": 25, "carbsGrams": 70, "fatGrams": 20,
             "confidence": 0.9}
          ],
          "totalCalories": 650,
          "confidence": 0.9
        }
        """.trimIndent()
        val result = ResponseParser.parseFoodAnalysis(raw).getOrThrow()
        assertEquals(1, result.items.size)
        assertEquals("宫保鸡丁盖饭", result.items[0].name)
        assertEquals(650.0, result.totalCalories, 0.01)
        assertEquals(25.0, result.items[0].proteinGrams, 0.01)
    }

    @Test
    fun `parses snake_case json inside markdown fences`() {
        val raw = """
        好的，这是分析结果：
        ```json
        {
          "items": [
            {"name": "珍珠奶茶", "portion": 1, "portion_unit": "杯",
             "calories": 350, "protein_grams": 2, "carbs_grams": 60, "fat_grams": 10,
             "confidence": 0.85}
          ],
          "total_calories": 350,
          "general_confidence": 0.8
        }
        ```
        """.trimIndent()
        val result = ResponseParser.parseFoodAnalysis(raw).getOrThrow()
        assertEquals(1, result.items.size)
        assertEquals("珍珠奶茶", result.items[0].name)
        assertEquals("杯", result.items[0].portionUnit)
        assertEquals(60.0, result.items[0].carbsGrams, 0.01)
        assertEquals(0.8f, result.confidence, 0.01f)
    }

    @Test
    fun `empty items means no food detected`() {
        val raw = """{"items": [], "totalCalories": 0, "confidence": 0}"""
        val result = ResponseParser.parseFoodAnalysis(raw).getOrThrow()
        assertTrue(ResponseParser.hasNoFood(result))
    }

    @Test
    fun `garbage input returns failure`() {
        assertTrue(ResponseParser.parseFoodAnalysis("not json at all").isFailure)
    }

    @Test
    fun `missing fields fall back to defaults`() {
        val raw = """{"items": [{"name": "苹果"}]}"""
        val result = ResponseParser.parseFoodAnalysis(raw).getOrThrow()
        assertEquals("苹果", result.items[0].name)
        assertEquals(1.0, result.items[0].portion, 0.01)
        assertEquals("份", result.items[0].portionUnit)
    }

    @Test
    fun `photo nutrition is scaled to the visible portions and summed locally`() {
        val raw = """
        {
          "items": [
            {"name": "炒面", "portion": 250, "portionUnit": "g",
             "nutritionPer100": {"calories": 200, "proteinGrams": 7, "carbsGrams": 23, "fatGrams": 9}},
            {"name": "奶茶", "portion": "350", "portion_unit": "ml",
             "nutrition_per_100": {"kcal": 60, "protein_grams": 1, "carbs_grams": 10, "fat_grams": 2}}
          ],
          "totalCalories": 260
        }
        """.trimIndent()
        val result = ResponseParser.parseFoodImageAnalysis(raw).getOrThrow()

        val noodles = result.items[0]
        assertEquals(500.0, noodles.calories, 0.01)
        assertEquals(17.5, noodles.proteinGrams, 0.01)
        assertEquals(57.5, noodles.carbsGrams, 0.01)
        assertEquals(22.5, noodles.fatGrams, 0.01)
        assertEquals(210.0, result.items[1].calories, 0.01)
        assertEquals(710.0, result.totalCalories, 0.01)
    }

    @Test
    fun `legacy photo totals are not scaled twice`() {
        val raw = """{"items": [{"name": "炒饭", "portion": 220, "portionUnit": "g", "calories": 430}]}"""
        val result = ResponseParser.parseFoodImageAnalysis(raw).getOrThrow()
        assertEquals(430.0, result.totalCalories, 0.01)
    }

    @Test
    fun `missing photo calories are estimated from all three macros`() {
        val raw = """
        {"items": [{"name": "炒菜", "portion": 200, "portionUnit": "g",
          "nutritionPer100": {"protein": 10, "carbs": 12, "fat": 8}}]}
        """.trimIndent()
        val result = ResponseParser.parseFoodImageAnalysis(raw).getOrThrow()
        assertEquals(320.0, result.totalCalories, 0.01)
    }

    @Test
    fun `photo nutrition density requires a measured portion`() {
        val raw = """
        {"items": [{"name": "米饭", "portion": 1, "portionUnit": "碗", "nutritionPer100": {"calories": 116}}]}
        """.trimIndent()
        assertTrue(ResponseParser.parseFoodImageAnalysis(raw).isFailure)
    }

    @Test
    fun `missing photo nutrition fails instead of recording zero calories`() {
        val raw = """{"items": [{"name": "苹果", "proteinGrams": 0.3}]}"""
        assertTrue(ResponseParser.parseFoodImageAnalysis(raw).isFailure)
    }

    @Test
    fun `explicit zero-calorie photo items are allowed`() {
        val raw = """{"items": [{"name": "清水", "portion": 350, "portionUnit": "ml", "calories": 0}]}"""
        val result = ResponseParser.parseFoodImageAnalysis(raw).getOrThrow()
        assertEquals(0.0, result.totalCalories, 0.01)
        assertEquals(1, result.items.size)
    }

    @Test
    fun `photo converts metric units before applying per hundred nutrition`() {
        val raw = """
        {"items": [
          {"name": "米饭", "portion": 0.25, "portionUnit": "kg", "nutritionPer100": {"calories": 116}},
          {"name": "牛奶", "amount": 0.3, "unit": "升", "nutritionPer100": {"calories": 60}},
          {"name": "鸡蛋", "portion": 100, "portionUnit": "grams", "nutritionPer100": {"calories": 140}}
        ]}
        """.trimIndent()
        val result = ResponseParser.parseFoodImageAnalysis(raw).getOrThrow()
        assertEquals(listOf("g", "ml", "g"), result.items.map { it.portionUnit })
        assertEquals(listOf(250.0, 300.0, 100.0), result.items.map { it.portion })
        assertEquals(610.0, result.totalCalories, 0.001)
    }

    @Test
    fun `legacy whole portion calories stay unchanged after unit conversion`() {
        val raw = """{"items": [{"name": "炒饭", "portion": 0.22, "unit": "公斤", "calories": 430}]}"""
        val result = ResponseParser.parseFoodImageAnalysis(raw).getOrThrow()
        assertEquals("g", result.items.single().portionUnit)
        assertEquals(220.0, result.items.single().portion, 0.001)
        assertEquals(430.0, result.totalCalories, 0.001)
    }

    @Test
    fun `missing or invalid photo measurements are never guessed as one gram`() {
        val invalid = listOf("", ""","portion":0""", ""","portion":-1""", ""","portion":"NaN"""", ""","portion":"未知"""")
        for (quantity in invalid) {
            val raw = """{"items":[{"name":"炒饭","portionUnit":"g","calories":430$quantity}]}"""
            assertTrue(raw, ResponseParser.parseFoodImageAnalysis(raw).isFailure)
        }
    }

    @Test
    fun `incomplete photo responses do not silently drop foods or masquerade as no food`() {
        assertTrue(ResponseParser.parseFoodImageAnalysis("""{"confidence":0}""").isFailure)
        val mixed = """{"items":[{"name":"米饭","calories":230},{"name":" ","calories":300}]}"""
        assertTrue(ResponseParser.parseFoodImageAnalysis(mixed).isFailure)
        val noFood = ResponseParser.parseFoodImageAnalysis("""{"items":[],"confidence":0}""").getOrThrow()
        assertTrue(ResponseParser.hasNoFood(noFood))
    }

    @Test
    fun `low confidence photo estimates remain reviewable and are flagged per item`() {
        val raw = """{"items":[{"name":"炒菜","calories":230,"confidence":0.9}],"confidence":0.05}"""
        val result = ResponseParser.parseFoodImageAnalysis(raw).getOrThrow()
        assertTrue(!ResponseParser.hasNoFood(result))
        assertEquals(0.05f, result.items.single().confidence, 0.001f)
        assertEquals(230.0, result.totalCalories, 0.001)
    }
}
