package com.kryptos.android.signal

import android.database.DatabaseErrorHandler
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.os.ParcelFileDescriptor
import com.kryptos.android.core.randomBytes
import com.kryptos.android.store.SecureStore
import java.io.File
import java.io.IOException
import java.util.TreeMap
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

internal class HistoryStore private constructor(
    private val rows: Rows,
    val log: HistoryLog,
    private val salvaged: Boolean,
) {
    val complete: Boolean get() = !salvaged && log.complete

    fun close() {
        rows.close()
    }

    private class Rows(
        private val profile: String,
        private val path: File,
        private val key: SecretKey,
        private var db: SQLiteDatabase,
    ) : HistoryRows {
        fun close() {
            runCatching { db.close() }
        }

        override fun forEach(block: (seq: Long, body: ByteArray) -> Unit) {
            damaged { read(db, "ORDER BY seq", emptyArray()) { seq, body -> if (body != null) block(seq, body) } }
        }

        override fun apply(
            inserts: List<(seq: Long) -> ByteArray>,
            updates: List<Pair<Long, ByteArray>>,
            deletes: List<Long>,
            clearThrough: Long?,
        ): List<Long> = damaged {
            db.beginTransaction()
            try {
                if (clearThrough != null) {
                    db.compileStatement("DELETE FROM message WHERE seq <= ?").use { statement ->
                        statement.bindLong(1, clearThrough)
                        statement.executeUpdateDelete()
                    }
                }
                if (deletes.isNotEmpty()) {
                    db.compileStatement("DELETE FROM message WHERE seq = ?").use { statement ->
                        for (seq in deletes) {
                            statement.bindLong(1, seq)
                            statement.executeUpdateDelete()
                        }
                    }
                }
                if (updates.isNotEmpty()) {
                    db.compileStatement("UPDATE message SET body = ? WHERE seq = ?").use { statement ->
                        for ((seq, body) in updates) {
                            statement.bindBlob(1, body)
                            statement.bindLong(2, seq)
                            statement.executeUpdateDelete()
                        }
                    }
                }
                val seqs = ArrayList<Long>(inserts.size)
                if (inserts.isNotEmpty()) {
                    var next = db.compileStatement(
                        "SELECT max(coalesce((SELECT seq FROM sqlite_sequence WHERE name = 'message'), 0), " +
                            "coalesce((SELECT max(seq) FROM message), 0)) + 1",
                    ).use { it.simpleQueryForLong() }
                    db.compileStatement("INSERT INTO message(seq, body) VALUES(?, ?)").use { statement ->
                        for (seal in inserts) {
                            val seq = next++
                            statement.bindLong(1, seq)
                            statement.bindBlob(2, seal(seq))
                            statement.executeInsert()
                            seqs.add(seq)
                        }
                    }
                }
                db.setTransactionSuccessful()
                seqs
            } finally {
                db.endTransaction()
            }
        }

        override fun repair() {
            close()
            try {
                salvage(profile, path, key)
            } finally {
                db = writable(path)
            }
        }
    }

    companion object {
        private const val DIR = "kryptos-history"
        private const val SUFFIX = ".db"
        private const val REPAIR = ".repair"
        private const val KEY_LENGTH = 32
        private const val INLINE_LIMIT = 1_000_000
        private const val RESCUE_BATCH = 256
        private const val SCHEMA = 2
        private const val TABLE = "(seq INTEGER PRIMARY KEY AUTOINCREMENT, body BLOB NOT NULL)"
        private val COMPANIONS = listOf("-journal", "-wal", "-shm")

        private val keepOnCorruption = DatabaseErrorHandler { }

        private fun keyName(profile: String) = "history.$profile"

        private fun dir(): File = File(SecureStore.appContext().filesDir, DIR)

        private fun file(profile: String): File {
            require(profile.isNotEmpty() && profile.none { it == '/' || it == '\\' } && profile != "." && profile != "..") {
                "bad profile id"
            }
            return File(dir(), profile + SUFFIX)
        }

        private fun repairFile(path: File) = File(path.path + REPAIR)

        fun exists(profile: String): Boolean = file(profile).exists()

        fun open(profile: String): Pair<HistoryStore, Map<String, List<ChatMessage>>> {
            val path = file(profile)
            val stored = SecureStore.readStrict(keyName(profile))
            val raw = when {
                stored != null && stored.size == KEY_LENGTH -> stored
                else -> {
                    stored?.fill(0)
                    deleteFiles(path)
                    randomBytes(KEY_LENGTH).also { SecureStore.write(keyName(profile), it) }
                }
            }
            val key = SecretKeySpec(raw, "AES")
            raw.fill(0)
            dir().mkdirs()
            deleteFiles(repairFile(path))
            var salvaged = false
            val db = try {
                writable(path)
            } catch (e: SQLiteDatabaseCorruptException) {
                salvaged = true
                salvage(profile, path, key)
                writable(path)
            }
            val rows = Rows(profile, path, key, db)
            try {
                val log = HistoryLog(profile, key, rows)
                val loaded = log.load()
                return HistoryStore(rows, log, salvaged) to loaded
            } catch (e: Exception) {
                rows.close()
                throw e
            }
        }

        private inline fun <T> damaged(block: () -> T): T =
            try {
                block()
            } catch (e: SQLiteDatabaseCorruptException) {
                throw HistoryDamagedException(e)
            }

        private fun writable(path: File): SQLiteDatabase {
            val db = SQLiteDatabase.openDatabase(
                path.path, null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                keepOnCorruption,
            )
            try {
                db.disableWriteAheadLogging()
                pragma(db, "journal_mode = DELETE")
                pragma(db, "secure_delete = ON")
                pragma(db, "synchronous = FULL")
                when (db.version) {
                    0 -> {
                        pragma(db, "auto_vacuum = FULL")
                        db.execSQL("CREATE TABLE IF NOT EXISTS message $TABLE")
                        db.version = SCHEMA
                    }
                    1 -> upgrade(db)
                }
                if (DatabaseUtils.longForQuery(db, "PRAGMA auto_vacuum", null) == 0L) {
                    runCatching {
                        pragma(db, "auto_vacuum = FULL")
                        db.execSQL("VACUUM")
                    }
                }
                return db
            } catch (e: Exception) {
                db.close()
                throw e
            }
        }

        private fun upgrade(db: SQLiteDatabase) {
            db.beginTransaction()
            try {
                db.execSQL("CREATE TABLE message_v2 $TABLE")
                db.execSQL("INSERT INTO message_v2(seq, body) SELECT seq, body FROM message ORDER BY seq")
                db.execSQL("DROP TABLE message")
                db.execSQL("ALTER TABLE message_v2 RENAME TO message")
                db.version = SCHEMA
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        private fun salvage(profile: String, path: File, key: SecretKey) {
            val rescued = TreeMap<Long, ByteArray>()
            runCatching {
                val damaged = SQLiteDatabase.openDatabase(
                    path.path, null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                    keepOnCorruption,
                )
                try {
                    rescue(damaged) { seq, body ->
                        if (HistoryCodec.open(key, profile, seq, body) != null) rescued[seq] = body
                    }
                } finally {
                    damaged.close()
                }
            }
            val repaired = repairFile(path)
            deleteFiles(repaired)
            val db = writable(repaired)
            try {
                restore(db, rescued)
            } finally {
                db.close()
            }
            deleteCompanions(path)
            if (!repaired.renameTo(path)) throw IOException("history repair cannot replace ${path.name}")
        }

        private fun read(
            db: SQLiteDatabase,
            tail: String,
            args: Array<String>,
            block: (seq: Long, body: ByteArray?) -> Unit,
        ): Int {
            var count = 0
            db.rawQuery(
                "SELECT seq, CASE WHEN length(body) <= $INLINE_LIMIT THEN body END FROM message $tail",
                args,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val seq = cursor.getLong(0)
                    count++
                    block(seq, if (cursor.isNull(1)) largeBody(db, seq) else cursor.getBlob(1))
                }
            }
            return count
        }

        private fun largeBody(db: SQLiteDatabase, seq: Long): ByteArray? =
            db.compileStatement("SELECT body FROM message WHERE seq = ?").use { statement ->
                statement.bindLong(1, seq)
                statement.simpleQueryForBlobFileDescriptor()?.let { descriptor ->
                    ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
                }
            }

        private fun rescue(db: SQLiteDatabase, block: (seq: Long, body: ByteArray) -> Unit) {
            var low = 0L
            walk(db, { "WHERE seq > $low ORDER BY seq LIMIT $it" }) { seq, body ->
                low = seq
                if (body != null) block(seq, body)
            }
            var high = Long.MAX_VALUE
            walk(db, { "WHERE seq < $high AND seq > $low ORDER BY seq DESC LIMIT $it" }) { seq, body ->
                high = seq
                if (body != null) block(seq, body)
            }
        }

        private fun walk(db: SQLiteDatabase, query: (limit: Int) -> String, block: (seq: Long, body: ByteArray?) -> Unit) {
            var limit = RESCUE_BATCH
            while (true) {
                val read = try {
                    read(db, query(limit), emptyArray(), block)
                } catch (e: Exception) {
                    if (limit == 1) return
                    limit = 1
                    continue
                }
                if (read == 0) return
            }
        }

        private fun restore(db: SQLiteDatabase, rescued: Map<Long, ByteArray>) {
            db.beginTransaction()
            try {
                db.compileStatement("INSERT INTO message(seq, body) VALUES(?, ?)").use { statement ->
                    for ((seq, body) in rescued) {
                        statement.bindLong(1, seq)
                        statement.bindBlob(2, body)
                        statement.executeInsert()
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        fun read(profile: String): Map<String, List<ChatMessage>> {
            if (!exists(profile)) return emptyMap()
            val (store, loaded) = open(profile)
            store.close()
            return loaded
        }

        fun delete(profile: String) {
            val path = file(profile)
            deleteFiles(path)
            deleteFiles(repairFile(path))
            SecureStore.delete(keyName(profile))
        }

        fun deleteAll() {
            dir().listFiles()?.forEach { it.delete() }
            dir().delete()
        }

        private fun deleteCompanions(path: File) {
            for (suffix in COMPANIONS) File(path.path + suffix).delete()
        }

        private fun deleteFiles(path: File) {
            deleteCompanions(path)
            path.delete()
        }

        private fun pragma(db: SQLiteDatabase, statement: String) {
            db.rawQuery("PRAGMA $statement", null).use { it.moveToFirst() }
        }
    }
}
