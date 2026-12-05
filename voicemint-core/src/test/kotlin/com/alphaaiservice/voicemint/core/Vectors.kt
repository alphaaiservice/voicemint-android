package com.alphaaiservice.voicemint.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/** Loads protocol/test-vectors (path from the `vectors.dir` system property set by Gradle). */
object Vectors {
    private val dir: File by lazy {
        val prop = System.getProperty("vectors.dir")
        val candidates = listOfNotNull(prop?.let(::File), File("../protocol/test-vectors"), File("protocol/test-vectors"))
        candidates.firstOrNull { File(it, "scenarios.json").isFile }
            ?: error("protocol/test-vectors not found (vectors.dir=$prop)")
    }

    fun load(name: String): JsonObject = Json.parseToJsonElement(File(dir, name).readText(Charsets.UTF_8)) as JsonObject

    fun hex(value: String): ByteArray = ByteArray(value.length / 2) { i -> value.substring(2 * i, 2 * i + 2).toInt(16).toByte() }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

val JsonElement.str: String? get() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
val JsonElement.isNullJson: Boolean get() = this is JsonNull
