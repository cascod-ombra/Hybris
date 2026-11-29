package com.hybris.app.data.innertube

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/*
 * Navigazione tollerante nelle risposte InnerTube con kotlinx.serialization:
 * ogni accesso restituisce null (o "") invece di lanciare se la forma non è quella attesa,
 * perché YouTube cambia spesso la struttura dei renderer.
 */

fun JsonElement?.asObj(): JsonObject? = this as? JsonObject

fun JsonObject?.obj(key: String): JsonObject? = this?.get(key) as? JsonObject

fun JsonObject?.arr(key: String): JsonArray? = this?.get(key) as? JsonArray

fun JsonObject?.str(key: String): String =
    ((this?.get(key) as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content).orEmpty()

fun JsonObject?.strOrNull(key: String): String? = str(key).takeIf { it.isNotBlank() }

fun JsonObject?.int(key: String, default: Int = 0): Int =
    (this?.get(key) as? JsonPrimitive)?.let { it.intOrNull ?: it.content.toIntOrNull() } ?: default

fun JsonObject?.long(key: String, default: Long = 0L): Long =
    (this?.get(key) as? JsonPrimitive)?.let { it.longOrNull ?: it.content.toLongOrNull() } ?: default

fun JsonObject?.bool(key: String): Boolean? = (this?.get(key) as? JsonPrimitive)?.booleanOrNull

fun JsonObject?.path(vararg keys: String): JsonObject? {
    var cur: JsonObject? = this
    for (k in keys) cur = cur.obj(k)
    return cur
}

fun JsonArray?.objAt(index: Int): JsonObject? = this?.getOrNull(index) as? JsonObject

fun JsonArray?.objects(): List<JsonObject> = this?.mapNotNull { it as? JsonObject }.orEmpty()

/** Testo di un oggetto "runs" o "simpleText". */
fun runsText(obj: JsonObject?): String =
    obj.arr("runs").objects().joinToString("") { it.str("text") }.ifBlank { obj.str("simpleText") }
