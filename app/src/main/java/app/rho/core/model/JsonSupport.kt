package app.rho.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File

/**
 * Shared JSON configuration and null-safe element accessors for `core/model`, `core/data`, and `core/protocol`.
 */
object CoreJson {
    val Default: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = false
    }

    val Pretty: Json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parseObjectOrNull(raw: String, json: Json = Default): JsonObject? =
        runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()

    fun parseElementOrNull(raw: String, json: Json = Default): JsonElement? =
        runCatching { json.parseToJsonElement(raw) }.getOrNull()
}

fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject

fun JsonElement?.asArrayOrNull(): JsonArray? = this as? JsonArray

fun JsonElement?.asPrimitiveOrNull(): JsonPrimitive? = this as? JsonPrimitive

fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull

fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.longOrNull

fun JsonObject.double(key: String): Double? =
    (this[key] as? JsonPrimitive)?.doubleOrNull

fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull

fun JsonObject.asObjectOrNull(key: String): JsonObject? =
    this[key] as? JsonObject

fun JsonObject.asArrayOrNull(key: String): JsonArray? =
    this[key] as? JsonArray

fun parseModalitiesFromStrings(elements: JsonArray?, includePdfAlias: Boolean = false): Set<Modality> {
    val modalities = linkedSetOf(Modality.TEXT)
    elements?.forEach { elem ->
        when ((elem as? JsonPrimitive)?.contentOrNull?.lowercase()) {
            "image" -> modalities.add(Modality.IMAGE)
            "audio" -> modalities.add(Modality.AUDIO)
            "file" -> modalities.add(Modality.FILE)
            "pdf" -> if (includePdfAlias) modalities.add(Modality.FILE)
        }
    }
    return modalities
}

/**
 * Writes [content] atomically to [targetFile] using a sibling temp file, avoiding partial writes on crash.
 */
fun writeTextAtomically(targetFile: File, content: String) {
    targetFile.parentFile?.mkdirs()
    val tmp = File(targetFile.parentFile ?: File("."), "${targetFile.name}.tmp")
    tmp.writeText(content)
    if (!tmp.renameTo(targetFile)) {
        targetFile.writeText(content)
        tmp.delete()
    }
}
