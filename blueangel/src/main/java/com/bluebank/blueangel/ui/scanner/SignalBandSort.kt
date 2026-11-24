package com.bluebank.blueangel.ui.scanner

/** Sort by 5 dBm magnitude bands, retaining the input order within a band. */
internal fun <T> sortBySignalBand(items: List<T>, rssi: (T) -> Int): List<T> =
    items.sortedBy { kotlin.math.abs(rssi(it)) / 5 }
