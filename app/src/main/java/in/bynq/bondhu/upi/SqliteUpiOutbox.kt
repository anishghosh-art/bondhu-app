package `in`.bynq.bondhu.upi

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * SQLite-backed retry queue (app-private database, excluded from backups via allowBackup=false).
 * A UNIQUE local_key stops the same notification from being queued twice.
 */
class SqliteUpiOutbox(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "upi_outbox.db", null, 1), UpiOutboxStore {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE outbox (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                local_key TEXT NOT NULL UNIQUE,
                payload TEXT NOT NULL,
                attempts INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    override fun insert(localKey: String, payloadJson: String): Boolean {
        val db = writableDatabase
        // Safety cap: never let the queue grow without limit while the server is unreachable.
        if (count() >= MAX_ROWS) {
            db.execSQL("DELETE FROM outbox WHERE id IN (SELECT id FROM outbox ORDER BY id ASC LIMIT 1)")
        }
        val values = ContentValues().apply {
            put("local_key", localKey)
            put("payload", payloadJson)
            put("attempts", 0)
            put("created_at", System.currentTimeMillis())
        }
        return db.insertWithOnConflict("outbox", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    @Synchronized
    override fun pending(limit: Int): List<OutboxItem> {
        val out = ArrayList<OutboxItem>()
        val c = readableDatabase.rawQuery(
            "SELECT id, local_key, payload, attempts FROM outbox ORDER BY id ASC LIMIT ?",
            arrayOf(limit.toString())
        )
        try {
            while (c.moveToNext()) out.add(OutboxItem(c.getLong(0), c.getString(1), c.getString(2), c.getInt(3)))
        } finally {
            c.close()
        }
        return out
    }

    @Synchronized
    override fun delete(id: Long) {
        writableDatabase.delete("outbox", "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    override fun markAttempt(id: Long) {
        writableDatabase.execSQL("UPDATE outbox SET attempts = attempts + 1 WHERE id = ?", arrayOf<Any>(id))
    }

    @Synchronized
    override fun count(): Int = DatabaseUtils.queryNumEntries(readableDatabase, "outbox").toInt()

    private companion object {
        const val MAX_ROWS = 2000
    }
}
