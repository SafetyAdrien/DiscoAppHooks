package app.discoapphooks

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** Read-only accessors over the document snapshot coming from Rust. */
val EmptyObj = JsonObject(emptyMap())

fun JsonElement?.obj(): JsonObject = this as? JsonObject ?: EmptyObj
fun JsonElement?.child(key: String): JsonObject? = (this as? JsonObject)?.get(key) as? JsonObject
fun JsonElement?.has(key: String): Boolean = (this as? JsonObject)?.get(key).let { it != null && it !is JsonNull }

fun JsonElement?.str(key: String): String? =
    ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

fun JsonElement?.long(key: String): Long? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.longOrNull
    ?: ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.doubleOrNull?.toLong()

fun JsonElement?.int(key: String): Int? = long(key)?.toInt()
fun JsonElement?.bool(key: String): Boolean? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.booleanOrNull

fun JsonElement?.arr(key: String): List<JsonObject> =
    ((this as? JsonObject)?.get(key) as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

/** Value at a JSON Pointer ("/messages/0/data/embeds/1"), or null. */
fun JsonElement?.at(pointer: String): JsonElement? {
    var cur: JsonElement? = this
    for (raw in pointer.split('/').drop(1)) {
        val seg = raw.replace("~1", "/").replace("~0", "~")
        cur = when (cur) {
            is JsonObject -> cur[seg]
            is JsonArray -> seg.toIntOrNull()?.let { cur.getOrNull(it) }
            else -> null
        } ?: return null
    }
    return cur
}

/** The element's editor name (pencil › Renommer), else [default]. Never sent to Discord. */
fun JsonObject.named(default: String): String = str("_name")?.takeIf { it.isNotBlank() } ?: default

/** Stable editor key (`_key`, or `_id` for messages). */
val JsonObject.key: String get() = str("_key") ?: str("_id") ?: hashCode().toString()

fun JsonObject.with(vararg pairs: Pair<String, JsonElement?>): JsonObject {
    val m = toMutableMap()
    for ((k, v) in pairs) if (v == null) m.remove(k) else m[k] = v
    return JsonObject(m)
}

fun JsonObject.without(vararg keys: String): JsonObject = JsonObject(toMutableMap().apply { keys.forEach { remove(it) } })

fun jstr(s: String) = JsonPrimitive(s)
fun jnum(n: Number) = JsonPrimitive(n)
fun jbool(b: Boolean) = JsonPrimitive(b)

/** JSON-encodes a string literal for `Engine.setJson`. */
fun quote(s: String): String = JsonPrimitive(s).toString()

val Lenient = Json { ignoreUnknownKeys = true; isLenient = true }

object Flags {
    const val SUPPRESS_EMBEDS = 1L shl 2
    const val SUPPRESS_NOTIFICATIONS = 1L shl 12
    const val COMPONENTS_V2 = 1L shl 15
}

object CT {
    const val ACTION_ROW = 1
    const val BUTTON = 2
    const val STRING_SELECT = 3
    const val USER_SELECT = 5
    const val ROLE_SELECT = 6
    const val MENTIONABLE_SELECT = 7
    const val CHANNEL_SELECT = 8
    const val SECTION = 9
    const val TEXT_DISPLAY = 10
    const val THUMBNAIL = 11
    const val MEDIA_GALLERY = 12
    const val FILE = 13
    const val SEPARATOR = 14
    const val CONTAINER = 17
    /** Foldable groups of components (Bot UI Kit). */
    const val COLLAPSIBLE = 24
    /** Section with an image in front of the text and/or an accessory after it (Bot UI Kit). */
    const val SECTION_V2 = 29

    fun isSection(t: Int?) = t == SECTION || t == SECTION_V2

    fun isSelect(t: Int?) = t in listOf(STRING_SELECT, USER_SELECT, ROLE_SELECT, MENTIONABLE_SELECT, CHANNEL_SELECT)
}

object BS {
    const val PRIMARY = 1
    const val SECONDARY = 2
    const val SUCCESS = 3
    const val DANGER = 4
    const val LINK = 5
    const val PREMIUM = 6
}

fun JsonObject.isV2(): Boolean = ((long("flags") ?: 0L) and Flags.COMPONENTS_V2) != 0L
