package app.skydive.companion

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.util.concurrent.Executors

/** Session-scoped state. Each commit and its deduplication key are atomic. */
internal class SessionMemory {
    private var database: SQLiteDatabase? = null
    private val worker = Executors.newSingleThreadExecutor()

    private fun open(): SQLiteDatabase {
        database?.let { return it }
        val db = SQLiteDatabase.create(null)
        database = db
        db.execSQL("CREATE TABLE changes (uid TEXT PRIMARY KEY, revision INTEGER UNIQUE, body TEXT NOT NULL)")
        db.execSQL("CREATE TABLE records (kind TEXT, key_id TEXT, body TEXT NOT NULL, PRIMARY KEY(kind,key_id))")
        return db
    }

    private fun commit(update: JSONObject): Long {
        val uid = update.getString("update_id")
        val base = update.getLong("base_revision")
        require(uid.isNotBlank() && uid != "null" && base >= 0)
        val db = open()
        db.beginTransaction()
        try {
            db.rawQuery("SELECT revision, body FROM changes WHERE uid=?", arrayOf(uid)).use {
                if (it.moveToFirst()) {
                    check(it.getString(1) == update.toString())
                    db.setTransactionSuccessful()
                    return it.getLong(0)
                }
            }
            val revision = db.rawQuery("SELECT COALESCE(MAX(revision),0) FROM changes", null).use {
                it.moveToFirst()
                it.getLong(0)
            }
            check(revision == base) { "revision mismatch: local=$revision base=$base" }
            for (kind in listOf("task", "file", "item")) {
                val deletes = update.optJSONArray("delete_${kind}_ids")
                if (deletes != null) for (i in 0 until deletes.length()) {
                    db.delete("records", "kind=? AND key_id=?", arrayOf(kind, deletes.getString(i)))
                }
                val entries = update.optJSONArray("upsert_${kind}s")
                if (entries != null) for (i in 0 until entries.length()) {
                    val record = entries.getJSONObject(i)
                    db.execSQL("INSERT OR REPLACE INTO records VALUES(?,?,?)",
                        arrayOf(kind, record.getString("id"), record.toString()))
                }
            }
            db.execSQL("INSERT INTO changes VALUES(?,?,?)", arrayOf(uid, revision + 1, update.toString()))
            db.setTransactionSuccessful()
            return revision + 1
        } finally {
            db.endTransaction()
        }
    }

    fun applyUpdate(update: JSONObject, done: (Result<Long>) -> Unit) {
        worker.execute { done(runCatching { commit(update) }) }
    }

    fun close() {
        worker.execute {
            database?.close()
            database = null
        }
        worker.shutdown()
    }
}
