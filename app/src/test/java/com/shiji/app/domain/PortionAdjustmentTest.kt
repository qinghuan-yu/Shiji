package com.shiji.app.domain

import com.shiji.app.ui.foodconfirm.EditableFoodItem
import com.shiji.app.ui.foodconfirm.solidWeightGrams
import com.shiji.app.ui.foodconfirm.withSolidWeightGrams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PortionAdjustmentTest {
    @Test
    fun `adjusting the portion scales calories and macronutrients`() {
        val adjusted = food().withAdjustedPortion("150")

        assertEquals(150.0, adjusted.portionValue(), 0.001)
        assertEquals(300.0, adjusted.caloriesValue(), 0.001)
        assertEquals(15.0, adjusted.proteinGrams, 0.001)
        assertEquals(30.0, adjusted.carbsGrams, 0.001)
        assertEquals(7.5, adjusted.fatGrams, 0.001)
    }

    @Test
    fun `clearing the portion preserves the last valid nutrition until entry is complete`() {
        val cleared = food().withAdjustedPortion("")
        assertFalse(cleared.hasValidCameraInput())
        assertEquals(200.0, cleared.caloriesValue(), 0.001)
        assertFalse(cleared.withAdjustedPortion("0").hasValidCameraInput())

        val edited = cleared.withAdjustedPortion("2").withAdjustedPortion("20").withAdjustedPortion("200")
        assertTrue(edited.hasValidCameraInput())
        assertEquals(400.0, edited.caloriesValue(), 0.001)
    }

    @Test
    fun `manually corrected calories are used for later portion changes`() {
        val edited = food().copy(calories = "280").withAdjustedPortion("50")

        assertEquals(140.0, edited.caloriesValue(), 0.001)
        assertEquals(5.0, edited.proteinGrams, 0.001)
        assertFalse(edited.copy(calories = "").hasValidCameraInput())
        assertFalse(edited.copy(proteinGrams = Double.NaN).hasValidCameraInput())
        assertTrue(edited.copy(calories = "0").hasValidCameraInput())
    }

    @Test
    fun `switching from a serving to grams establishes a new basis`() {
        val item = food(portion = "1", unit = "份").withAdjustedPortionUnit("克")
        assertNull(listOf(item).solidWeightGrams())

        val weighed = item.withAdjustedPortion("200")
        assertEquals(200.0, weighed.caloriesValue(), 0.001)
        assertEquals(200.0, listOf(weighed).solidWeightGrams()!!, 0.001)

        val reweighed = weighed.withAdjustedPortionUnit("").withAdjustedPortionUnit("g")
            .withAdjustedPortion("300")
        assertEquals(300.0, reweighed.caloriesValue(), 0.001)
    }

    @Test
    fun `whole plate correction reallocates grams and keeps drinks and counted items`() {
        val drink = food(portion = "250", unit = "ml")
        val counted = food(portion = "1", unit = "个")
        val items = listOf(food(portion = "80"), food(portion = "20", unit = "克"), drink, counted)

        val adjusted = items.withSolidWeightGrams(350.0)

        assertEquals(350.0, adjusted.solidWeightGrams()!!, 0.001)
        assertEquals(280.0, adjusted[0].portionValue(), 0.001)
        assertEquals(70.0, adjusted[1].portionValue(), 0.001)
        assertEquals(700.0, adjusted[0].caloriesValue(), 0.001)
        assertEquals(35.0, adjusted[1].proteinGrams, 0.001)
        assertSame(drink, adjusted[2])
        assertSame(counted, adjusted[3])
    }

    @Test
    fun `whole plate portions add up to the requested weight after rounding`() {
        val items = List(3) { food() }

        val adjusted = items.withSolidWeightGrams(100.0)

        assertEquals(listOf("33.34", "33.33", "33.33"), adjusted.map { it.portion })
        assertEquals(100.0, adjusted.solidWeightGrams()!!, 0.001)
    }

    @Test
    fun `whole plate correction requires valid grams and a positive finite target`() {
        val incomplete = listOf(food(), food().withAdjustedPortion(""))
        assertNull(incomplete.solidWeightGrams())
        assertSame(incomplete, incomplete.withSolidWeightGrams(250.0))

        val items = listOf(food())
        assertSame(items, items.withSolidWeightGrams(0.0))
        assertSame(items, items.withSolidWeightGrams(Double.POSITIVE_INFINITY))
        assertSame(items, items.withSolidWeightGrams(Double.NaN))
    }

    private fun food(portion: String = "100", unit: String = "g") = EditableFoodItem(
        name = "米饭",
        portion = portion,
        portionUnit = unit,
        calories = "200",
        proteinGrams = 10.0,
        carbsGrams = 20.0,
        fatGrams = 5.0
    )
}
