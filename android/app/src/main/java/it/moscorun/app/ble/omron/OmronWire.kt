package it.moscorun.app.ble.omron

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.Instant
import java.time.OffsetDateTime

/** Explicit JSON names: no reflection, no pairing key or unapproved data in the HTTP contract. */
object OmronWire {
    data class Profile(val id: String, val cuffKey: String, val slot: Int, val confirmedAt: Instant,
        val exclusive: Boolean, val revoked: Boolean)
    data class RemoteReading(val id: String, val measuredAt: String, val systolic: Int, val diastolic: Int,
        val pulse: Int, val phase: String, val movement: Boolean, val irregular: Boolean)
    data class RemotePage(val asOf: String, val items: List<RemoteReading>, val hasMore: Boolean)

    fun binding(id: String, cuff: String, slot: Int, exclusive: Boolean) = JsonObject().apply {
        addProperty("assignmentId", id)
        addProperty("cuffKey", cuff)
        addProperty("userSlot", slot)
        addProperty("exclusiveUse", exclusive)
    }.toString()

    fun reading(id: String, slot: Int, nativeHex: String, time: String, manual: Boolean) = JsonObject().apply {
        addProperty("assignmentId", id)
        addProperty("memorySlot", slot)
        addProperty("nativeHex", nativeHex)
        addProperty("measuredAt", time)
        addProperty("manuallyConfirmed", manual)
    }.toString()

    fun profile(json: String) = profile(JsonParser.parseString(json).asJsonObject)
    fun profiles(json: String) = JsonParser.parseString(json).asJsonArray.map { profile(it.asJsonObject) }

    private fun profile(o: JsonObject) = Profile(o["id"].asString, o["cuffKey"].asString,
        o["userSlot"].asInt, OffsetDateTime.parse(o["confirmedAt"].asString).toInstant(),
        o["exclusiveUse"].asBoolean, o["revokedAt"]?.isJsonNull == false)

    fun readings(json: String): List<RemoteReading> = page(json).items

    fun page(json: String): RemotePage {
        val root = JsonParser.parseString(json).asJsonObject
        val items = root.getAsJsonArray("items").map { item ->
            val o = item.asJsonObject
            RemoteReading(o["id"].asString, o["measuredAt"].asString, o["systolic"].asInt, o["diastolic"].asInt,
                o["pulse"].asInt, o.getAsJsonObject("context")["phase"].asString,
                o["movement"].asBoolean, o["irregularHeartbeat"].asBoolean)
        }
        return RemotePage(root["asOf"].asString, items, root["hasMore"].asBoolean)
    }

    fun phaseLabel(phase: String): String = when (phase) {
        "Before" -> "Pre-allenamento"
        "During" -> "Durante allenamento"
        "ImmediateRecovery" -> "Recupero immediato"
        "EarlyRecovery" -> "Recupero precoce"
        "IntermediateRecovery" -> "Recupero intermedio"
        "LateRecovery" -> "Recupero tardivo"
        "Ambiguous" -> "Associazione ambigua"
        else -> "Generale"
    }
}
