package com.bluebank.blueangel.ui.scanner

import org.junit.Assert.assertEquals
import org.junit.Test

class SignalBandSortTest {
    @Test
    fun `sorts stronger bands first and preserves order within each band`() {
        val readings = listOf(-76, -74, -75, -77, -70, -80)
        assertEquals(listOf(-74, -70, -76, -75, -77, -80), sortBySignalBand(readings) { it })
    }

    @Test
    fun `crossing a boundary changes band while same band retains order`() {
        data class Device(val id: String, val rssi: Int)
        val before = listOf(Device("a", -76), Device("b", -75), Device("c", -80))
        val sameBand = listOf(Device("a", -77), Device("b", -75), Device("c", -80))
        assertEquals(before.map { it.id }, sortBySignalBand(sameBand) { it.rssi }.map { it.id })
        val crossed = listOf(Device("a", -74), Device("b", -75), Device("c", -80))
        assertEquals(listOf("a", "b", "c"), sortBySignalBand(crossed) { it.rssi }.map { it.id })
        val movesUp = listOf(Device("a", -76), Device("b", -74), Device("c", -80))
        assertEquals(listOf("b", "a", "c"), sortBySignalBand(movesUp) { it.rssi }.map { it.id })
    }

    @Test
    fun `invalid non-negative rssi values sort to the end`() {
        val readings = listOf(0, -85, 127, -60)
        assertEquals(listOf(-60, -85, 0, 127), sortBySignalBand(readings) { it })
    }
}
