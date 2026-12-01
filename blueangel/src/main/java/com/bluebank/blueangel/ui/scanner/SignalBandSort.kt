package com.bluebank.blueangel.ui.scanner

/** Sort by 5 dBm magnitude bands, retaining the input order within a band. */
internal fun <T> sortBySignalBand(items: List<T>, rssi: (T) -> Int): List<T> =
    items.sortedBy {
        val value = rssi(it)
        if (value >= 0) Int.MAX_VALUE else (-value) / 5
    }
