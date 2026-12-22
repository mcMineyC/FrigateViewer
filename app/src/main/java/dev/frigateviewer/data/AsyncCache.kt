package dev.frigateviewer.data

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Observable cache for data that is requested repeatedly while scrubbing. Main thread only.
 * [request] never blocks and never starts the same load twice. A failed load is retried after a pause.
 */
class AsyncCache<K : Any, V : Any>(
    private val scope: CoroutineScope,
    private val maxEntries: Int = 400,
    private val lifetimeMs: (K) -> Long,
    private val load: suspend (K) -> V,
) {
    private val values = mutableStateMapOf<K, V>()
    private val nextLoad = HashMap<K, Long>()
    private val loading = HashSet<K>()

    fun peek(key: K): V? = values[key]

    fun request(key: K): V? {
        val now = System.currentTimeMillis()
        if (key !in loading && now >= (nextLoad[key] ?: 0)) {
            loading += key
            scope.launch {
                try {
                    val value = load(key)
                    if (values.size >= maxEntries) values.keys.firstOrNull { it != key }?.let(::remove)
                    values[key] = value
                    val lifetime = lifetimeMs(key)
                    nextLoad[key] = if (lifetime == FOREVER) FOREVER else System.currentTimeMillis() + lifetime
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    nextLoad[key] = System.currentTimeMillis() + 5_000
                } finally {
                    loading -= key
                }
            }
        }
        return values[key]
    }

    fun clear() {
        values.clear()
        nextLoad.clear()
    }

    private fun remove(key: K) {
        values.remove(key)
        nextLoad.remove(key)
    }

    companion object {
        const val FOREVER = Long.MAX_VALUE
    }
}
