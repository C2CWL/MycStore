package com.c2cwl.mycstore

import org.junit.Assert.*
import org.junit.Test

class StoreRouteTest {
    @Test fun detailReturnsToTheTabThatOpenedIt() {
        for (tab in 0..2) {
            val root = StoreRoute(tab)
            val detail = root.openDetail("GitHub|0|owner/app")
            assertTrue(detail.showingDetail)
            assertEquals(2, detail.tab)
            assertEquals(root, detail.back())
            assertNotEquals(root.visualKey, detail.visualKey)
        }
    }

    @Test fun downloadsFromDetailKeepsOneReturnTarget() {
        val detail = StoreRoute(1).openDetail("GitHub|0|owner/app")
        val downloads = detail.downloadsFromDetail()
        assertEquals("tab:4", downloads.visualKey)
        assertFalse(downloads.showingDetail)
        assertEquals(detail, downloads.back())
        assertEquals(StoreRoute(1), downloads.back().back())
        assertEquals(StoreRoute(0), StoreRoute(4).back())
    }

    @Test fun replacingDetailsDoesNotAddABackStackLayer() {
        val original = StoreRoute(1).openDetail("first")
        val replacement = original.openDetail("second")
        assertNotEquals(original.visualKey, replacement.visualKey)
        assertEquals(StoreRoute(1), replacement.back())
    }
}
