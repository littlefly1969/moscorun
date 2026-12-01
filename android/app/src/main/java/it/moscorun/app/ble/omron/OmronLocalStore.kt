package it.moscorun.app.ble.omron

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.Instant

internal data class LocalOmronProfile(
    val scope: String, val assignment: String, val address: String, val cuffKey: String, val userSlot: Int,
    val zone: String, val exclusive: Boolean, val automatic: Boolean, val sealedKey: String,
    val paired: Boolean = false, val confirmedAt: Instant? = null, val baselineDone: Boolean = false,
    val revoked: Boolean = false,
)

internal enum class LocalOmronStatus { REVIEW, PENDING, SYNCED, EXCLUDED, INVALID, BLOCKED }

internal data class LocalOmronRecord(
    val key: String, val memorySlot: Int, val raw: String, val localTime: String?, val measuredAt: String?,
    val receivedAt: Instant, val systolic: Int?, val diastolic: Int?, val pulse: Int?,
    val movement: Boolean, val irregular: Boolean, val status: LocalOmronStatus,
    val manual: Boolean = false, val serverId: String? = null, val detail: String? = null,
)

/** Private durable queue. Never replace a previously seen record, its explicit exclusion or its approval. */
internal class OmronLocalStore(context: Context) : SQLiteOpenHelper(context.applicationContext, "omron.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE profile (
            scope TEXT PRIMARY KEY, assignment TEXT NOT NULL, address TEXT NOT NULL, cuff_key TEXT NOT NULL,
            user_slot INTEGER NOT NULL, zone TEXT NOT NULL, exclusive INTEGER NOT NULL, automatic INTEGER NOT NULL,
            sealed_key TEXT NOT NULL, paired INTEGER NOT NULL, confirmed_at TEXT, baseline_done INTEGER NOT NULL,
            revoked INTEGER NOT NULL)""".trimIndent())
        db.execSQL("""CREATE TABLE reading (
            scope TEXT NOT NULL, assignment TEXT NOT NULL, record_key TEXT NOT NULL, memory_slot INTEGER NOT NULL,
            raw TEXT NOT NULL, local_time TEXT, measured_at TEXT, received_at TEXT NOT NULL,
            systolic INTEGER, diastolic INTEGER, pulse INTEGER, movement INTEGER NOT NULL, irregular INTEGER NOT NULL,
            status TEXT NOT NULL, manual INTEGER NOT NULL, server_id TEXT, detail TEXT,
            PRIMARY KEY(scope, assignment, record_key))""".trimIndent())
        db.execSQL("CREATE INDEX reading_queue ON reading(scope, assignment, status)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        error("Unsupported OMRON database upgrade")

    fun profile(scope: String): LocalOmronProfile? =
        readableDatabase.query("profile", null, "scope=?", arrayOf(scope), null, null, null).use {
            if (it.moveToFirst()) LocalOmronProfile(it.string("scope")!!, it.string("assignment")!!,
                it.string("address")!!, it.string("cuff_key")!!, it.int("user_slot")!!, it.string("zone")!!,
                it.flag("exclusive"), it.flag("automatic"), it.string("sealed_key")!!, it.flag("paired"),
                it.string("confirmed_at")?.let(Instant::parse), it.flag("baseline_done"), it.flag("revoked")) else null
        }

    fun saveProfile(p: LocalOmronProfile) {
        val values = ContentValues().apply {
            put("scope", p.scope); put("assignment", p.assignment); put("address", p.address)
            put("cuff_key", p.cuffKey); put("user_slot", p.userSlot); put("zone", p.zone)
            put("exclusive", p.exclusive); put("automatic", p.automatic); put("sealed_key", p.sealedKey)
            put("paired", p.paired); put("confirmed_at", p.confirmedAt?.toString())
            put("baseline_done", p.baselineDone); put("revoked", p.revoked)
        }
        check(writableDatabase.insertWithOnConflict("profile", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
    }

    fun stage(profile: LocalOmronProfile, records: List<LocalOmronRecord>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            check(this.profile(profile.scope)?.assignment == profile.assignment)
            for (record in records) {
                val values = ContentValues().apply {
                    put("scope", profile.scope); put("assignment", profile.assignment); put("record_key", record.key)
                    put("memory_slot", record.memorySlot); put("raw", record.raw); put("local_time", record.localTime)
                    put("measured_at", record.measuredAt); put("received_at", record.receivedAt.toString())
                    put("systolic", record.systolic); put("diastolic", record.diastolic); put("pulse", record.pulse)
                    put("movement", record.movement); put("irregular", record.irregular); put("status", record.status.name)
                    put("manual", record.manual); put("server_id", record.serverId); put("detail", record.detail)
                }
                val inserted = db.insertWithOnConflict("reading", null, values, SQLiteDatabase.CONFLICT_IGNORE)
                if (inserted == -1L) {
                    db.query("reading", arrayOf("raw"), "scope=? AND assignment=? AND record_key=?",
                        arrayOf(profile.scope, profile.assignment, record.key), null, null, null).use { existing ->
                        check(existing.moveToFirst() && existing.getString(0) == record.raw) { "Persistenza OMRON incompleta" }
                    }
                }
            }
            saveProfile(profile.copy(baselineDone = true))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun records(p: LocalOmronProfile, status: LocalOmronStatus? = null): List<LocalOmronRecord> {
        val where = if (status == null) "scope=? AND assignment=?" else "scope=? AND assignment=? AND status=?"
        val args = if (status == null) arrayOf(p.scope, p.assignment) else arrayOf(p.scope, p.assignment, status.name)
        return readableDatabase.query("reading", null, where, args, null, null, "local_time DESC, record_key").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(LocalOmronRecord(cursor.string("record_key")!!, cursor.int("memory_slot")!!,
                    cursor.string("raw")!!, cursor.string("local_time"), cursor.string("measured_at"),
                    Instant.parse(cursor.string("received_at")!!), cursor.int("systolic"), cursor.int("diastolic"),
                    cursor.int("pulse"), cursor.flag("movement"), cursor.flag("irregular"),
                    LocalOmronStatus.valueOf(cursor.string("status")!!), cursor.flag("manual"),
                    cursor.string("server_id"), cursor.string("detail")))
            }
        }
    }

    fun transition(p: LocalOmronProfile, key: String, from: LocalOmronStatus, to: LocalOmronStatus,
        measuredAt: String? = null, manual: Boolean? = null, serverId: String? = null, detail: String? = null): Boolean {
        val values = ContentValues().apply {
            put("status", to.name)
            if (measuredAt != null) put("measured_at", measuredAt)
            if (manual != null) put("manual", manual)
            if (serverId != null) put("server_id", serverId)
            put("detail", detail)
        }
        return writableDatabase.update("reading", values, "scope=? AND assignment=? AND record_key=? AND status=?",
            arrayOf(p.scope, p.assignment, key, from.name)) == 1
    }

    fun remove(p: LocalOmronProfile) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("reading", "scope=? AND assignment=?", arrayOf(p.scope, p.assignment))
            db.delete("profile", "scope=? AND assignment=?", arrayOf(p.scope, p.assignment))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun Cursor.string(name: String): String? = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getString(it) }
    private fun Cursor.int(name: String): Int? = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getInt(it) }
    private fun Cursor.flag(name: String) = int(name) == 1
}
