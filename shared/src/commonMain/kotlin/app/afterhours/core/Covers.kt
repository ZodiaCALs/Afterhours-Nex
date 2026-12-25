package app.afterhours.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Cover art for the shows Discover suggests: looked up in Apple's directory as their cards appear, then remembered. */
object Covers {
    private val known = MutableStateFlow<Map<String, String>>(emptyMap())
    private var storage: Storage? = null

    fun attach(s: Storage) {
        storage = s
        val saved = runCatching { Json.parseToJsonElement(s.read("covers.json") ?: "{}").jsonObject.mapValues { it.value.jsonPrimitive.content } }.getOrNull() ?: return
        known.update { saved + it }
    }

    fun cached(key: String): String = known.value[key].orEmpty()

    suspend fun find(p: Pick): String {
        known.value[p.key]?.let { return it }
        val hit = runCatching { Apple.search(p.term.ifBlank { p.title }, p.countries.firstOrNull() ?: "us", 5).firstOrNull { related(it.title, p.title) } }.getOrNull()
        val art = hit?.artwork.orEmpty()
        if (art.isNotBlank()) {
            known.update { it + (p.key to art) }
            storage?.write("covers.json") { JsonObject(known.value.mapValues { JsonPrimitive(it.value) }).toString() }
        }
        return art
    }
}
