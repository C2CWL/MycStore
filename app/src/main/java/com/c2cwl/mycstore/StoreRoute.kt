package com.c2cwl.mycstore

internal data class StoreRoute(val tab: Int, val detailKey: String = "", val origin: Int = 0) {
    val showingDetail get() = tab == 2 && detailKey.isNotEmpty()
    val visualKey get() = if (showingDetail) "detail:$detailKey" else "tab:$tab"

    fun openDetail(key: String) = StoreRoute(2, key, if (showingDetail) origin else tab)
    fun downloadsFromDetail() = if (showingDetail) copy(tab = 4) else StoreRoute(4)

    fun back() = when {
        showingDetail -> StoreRoute(origin)
        tab == 4 && detailKey.isNotEmpty() -> copy(tab = 2)
        else -> StoreRoute(0)
    }
}
