package com.c2cwl.mycstore

import org.junit.Assert.*
import org.junit.Test

class FdroidDiscoveryPolicyTest {
    private val pin = "ab:".repeat(31) + "ab"

    @Test fun reviewedRepoPreservesEndpointAndCanonicalizesPin() {
        val result = reviewFdroidRepo("  Example  ", " https://repo.example.org/fdroid/repo ", pin)
        assertEquals(FdroidRepoInput("Example", "https://repo.example.org/fdroid/repo", "AB".repeat(32)), result)
    }

    @Test fun rejectsWrongTransportEmbeddedSecretsAndIncompletePin() {
        for (url in listOf("http://example.org", "https://user:pass@example.org/repo",
            "https://example.org/repo?token=query", "https://example.org/repo#fragment", "/repo")) {
            assertNull(url, reviewFdroidRepo("Example", url, pin))
        }
        assertNull(reviewFdroidRepo("Example", "https://example.org/repo", "aabb"))
    }

    @Test fun offlineSearchRequiresEveryTermButCanMatchAcrossFields() {
        val fields = listOf("细节笔记", "org.example.notes", "Editor")
        assertTrue(matchesFdroidTerms(fields, fdroidSearchTerms("NOTES  editor")))
        assertTrue(matchesFdroidTerms(fields, fdroidSearchTerms("细节 笔记")))
        assertFalse(matchesFdroidTerms(fields, fdroidSearchTerms("notes sync")))
    }

    @Test fun paginatesWithoutDroppingAOneItemLastPage() {
        assertEquals(1, fdroidPageCount(0, 12))
        assertEquals(1, fdroidPageCount(12, 12))
        assertEquals(2, fdroidPageCount(13, 12))
    }
}
