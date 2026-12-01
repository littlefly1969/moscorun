package it.moscorun.app.scale

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import it.moscorun.app.AppGraph
import it.moscorun.app.settings.TokenState
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

/** Scope includes the exact credential, not just the URL: a replacement token never sends another owner's data. */
internal fun scaleScope(url: String, token: String): String =
    MessageDigest.getInstance("SHA-256").digest("$url\n$token".toByteArray())
        .joinToString("") { "%02x".format(it) }

internal data class ScaleTarget(val scope: String, val url: String, val token: String) {
    companion object {
        fun current(context: Context): ScaleTarget? {
            val graph = AppGraph.of(context)
            val url = graph.settings.serverUrl ?: return null
            val token = (graph.settings.tokenState() as? TokenState.Available)?.token ?: return null
            return ScaleTarget(scaleScope(url, token), url, token)
        }
    }
}

internal data class ScaleEvent(val id: String, val measuredAt: String, val reading: ScaleReading, val state: String) {
    fun json(): String = JSONObject().put("sourceEventId", id).put("measuredAt", measuredAt)
        .put("weightKg", reading.weightKg).put("impedanceOhm", reading.impedanceOhm ?: JSONObject.NULL).toString()
}

internal class ScaleQueue(context: Context) : SQLiteOpenHelper(context.applicationContext, "moscorun-scale.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE scale_events (scope TEXT NOT NULL, id TEXT NOT NULL, measured_at TEXT NOT NULL, kg REAL NOT NULL, ohm INTEGER, state TEXT NOT NULL, PRIMARY KEY(scope,id))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun add(scope: String, reading: ScaleReading, at: Instant, eventId: String? = null): ScaleEvent {
        val event = ScaleEvent(eventId ?: ("xiaomi-ble:" + UUID.randomUUID()), at.toString(), reading, "pending")
        writableDatabase.insertWithOnConflict("scale_events", null, ContentValues().apply {
            put("scope", scope); put("id", event.id); put("measured_at", event.measuredAt)
            put("kg", reading.weightKg)
            reading.impedanceOhm?.let { put("ohm", it) } ?: putNull("ohm")
            put("state", event.state)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        // Replay preserves the original timestamp and payload, including after a worker crash.
        return readableDatabase.query("scale_events", arrayOf("id","measured_at","kg","ohm","state"),
            "scope=? AND id=?", arrayOf(scope,event.id), null, null, null).use { cursor ->
            check(cursor.moveToFirst()) { "Pesata non salvata" }
            ScaleEvent(cursor.getString(0), cursor.getString(1),
                ScaleReading(cursor.getDouble(2), if (cursor.isNull(3)) null else cursor.getInt(3)), cursor.getString(4))
        }
    }

    fun list(scope: String, pending: Boolean = false): List<ScaleEvent> {
        val filter = if (pending) "scope=? AND state='pending'" else "scope=?"
        return readableDatabase.query("scale_events", arrayOf("id","measured_at","kg","ohm","state"),
            filter, arrayOf(scope), null, null, if (pending) "measured_at ASC" else "measured_at DESC",
            if (pending) "25" else "100").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(ScaleEvent(cursor.getString(0), cursor.getString(1),
                    ScaleReading(cursor.getDouble(2), if (cursor.isNull(3)) null else cursor.getInt(3)), cursor.getString(4)))
            }
        }
    }

    fun clearAll() { writableDatabase.delete("scale_events", null, null) }

    fun mark(scope: String, id: String, state: String) {
        writableDatabase.update("scale_events", ContentValues().apply { put("state", state) }, "scope=? AND id=?", arrayOf(scope,id))
    }
}
