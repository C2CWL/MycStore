package com.c2cwl.mycstore

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class VersionState(
    val key: String = "", val checked: Long = 0, val signer: String = "", val variant: String? = null,
    val list: VersionList? = null, val error: String? = null
) {
    fun matches(source: Source) = key == source.key && checked == source.checked &&
        signer == source.signer && variant == source.boundVariant()
}

// Keep only the current detail list. A successful manual check changes Source.checked,
// including when WorkManager finishes after the user has left the page.
internal class VersionCache {
    private val current = MutableStateFlow(VersionState())
    val state = current.asStateFlow()

    fun forget(key: String) {
        val previous = current.value
        if (previous.key == key) current.compareAndSet(previous, VersionState())
    }

    suspend fun load(context: Context, source: Source, retry: Boolean) {
        val previous = current.value
        if (previous.matches(source) && (!retry || previous.error == null)) return
        val loading = VersionState(source.key, source.checked, source.signer, source.boundVariant())
        if (!current.compareAndSet(previous, loading)) return
        val result = try {
            loading.copy(list = Catalog.versions(context, source.key))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { loading.copy(error = e.reason()) }
        current.compareAndSet(loading, result)
    }

    fun contains(source: Source, release: Release, file: Asset): Boolean {
        val cached = current.value
        return cached.matches(source) && cached.list?.entries?.any {
            it.release == release && it.fileFor(source) == file
        } == true
    }
}
