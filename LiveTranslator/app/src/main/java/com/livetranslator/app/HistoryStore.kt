package com.livetranslator.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class CaptionRecord(val timeMillis: Long, val source: String, val translation: String)

data class HistorySession(val id: Long, val startMillis: Long, val count: Int, val preview: String)

/** Saved captions, grouped by the session in which they were heard. Call off the main thread. */
class HistoryStore private constructor(context: Context) :
    SQLiteOpenHelper(context, "history.db", null, 1) {

    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE session (id INTEGER PRIMARY KEY, start INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE caption (id INTEGER PRIMARY KEY, " +
                "session INTEGER NOT NULL REFERENCES session(id) ON DELETE CASCADE, " +
                "time INTEGER NOT NULL, source TEXT NOT NULL, translation TEXT NOT NULL)",
        )
        db.execSQL("CREATE INDEX caption_session ON caption(session)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun newSession(startMillis: Long): Long =
        writableDatabase.insertOrThrow("session", null, ContentValues().apply { put("start", startMillis) })

    fun add(session: Long, record: CaptionRecord) {
        writableDatabase.insertOrThrow(
            "caption",
            null,
            ContentValues().apply {
                put("session", session)
                put("time", record.timeMillis)
                put("source", record.source)
                put("translation", record.translation)
            },
        )
    }

    fun sessions(): List<HistorySession> = readableDatabase.rawQuery(
        "SELECT s.id, s.start, COUNT(c.id), " +
            "(SELECT translation FROM caption WHERE session = s.id ORDER BY id LIMIT 1) " +
            "FROM session s JOIN caption c ON c.session = s.id GROUP BY s.id ORDER BY s.start DESC",
        null,
    ).use { c ->
        buildList { while (c.moveToNext()) add(HistorySession(c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3))) }
    }

    fun records(session: Long): List<CaptionRecord> = readableDatabase.rawQuery(
        "SELECT time, source, translation FROM caption WHERE session = ? ORDER BY time, id",
        arrayOf(session.toString()),
    ).use { c ->
        buildList { while (c.moveToNext()) add(CaptionRecord(c.getLong(0), c.getString(1), c.getString(2))) }
    }

    fun captionCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM caption", null).use { c ->
        c.moveToFirst()
        c.getInt(0)
    }

    fun delete(session: Long) {
        writableDatabase.delete("session", "id = ?", arrayOf(session.toString()))
    }

    companion object {
        @Volatile private var instance: HistoryStore? = null

        fun get(context: Context): HistoryStore = instance ?: synchronized(this) {
            instance ?: HistoryStore(context.applicationContext).also { instance = it }
        }
    }
}
