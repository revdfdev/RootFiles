package com.rootfiles.app.viewer

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import com.rootfiles.app.App
import com.rootfiles.app.fs.Fs
import com.rootfiles.app.fs.Paths
import java.io.File
import java.io.IOException

/**
 * Read-only access to a SQLite file. It is always opened from a private copy, so viewing can't
 * change or lock the original.
 */
object Database {
    const val MAX_RECORDS = 5_000
    private const val CELL = 500

    data class Table(val name: String, val view: Boolean)

    class Rows(val columns: List<String>, val rows: List<List<String>>, val truncated: Boolean)

    @Throws(IOException::class)
    fun copy(path: String): File {
        val fs = Fs.of(path)
        val entry = fs.stat(path) ?: throw IOException("The database was not found")
        val folder = File(App.instance.cacheDir, "open/db-${(path + entry.modified + entry.size).hashCode()}")
        folder.deleteRecursively()
        folder.mkdirs()
        val target = File(folder, "copy.db")
        fs.read(path).use { from -> target.outputStream().use { from.copyTo(it) } }
        // recent changes may still be in the write-ahead log or journal
        for (suffix in listOf("-wal", "-journal")) {
            val side = path + suffix
            if (!Paths.isArchive(path) && fs.stat(side) != null) {
                fs.read(side).use { from -> File(folder, "copy.db$suffix").outputStream().use { from.copyTo(it) } }
            }
        }
        return target
    }

    private fun <T> open(file: File, work: (SQLiteDatabase) -> T): T = try {
        // the copy may be opened for writing so SQLite can replay its log
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE) { }.use(work)
    } catch (e: SQLiteException) {
        throw IOException("An error occurred while reading the database.\n\n${e.message}")
    }

    private fun name(value: String) = "\"" + value.replace("\"", "\"\"") + "\""

    fun tables(file: File): List<Table> = open(file) { db ->
        db.rawQuery(
            "SELECT name, type FROM sqlite_master WHERE type IN ('table','view') ORDER BY name COLLATE NOCASE", null,
        ).use { c ->
            buildList { while (c.moveToNext()) add(Table(c.getString(0), c.getString(1) == "view")) }
        }
    }

    /** [column] null means every column. */
    fun rows(file: File, table: String, sort: String?, descending: Boolean, column: String?, value: String): Rows =
        open(file) { db ->
            val columns = db.rawQuery("SELECT * FROM ${name(table)} LIMIT 0", null).use { it.columnNames.toList() }
            val query = StringBuilder("SELECT * FROM ${name(table)}")
            val args = ArrayList<String>()
            if (value.isNotEmpty()) {
                val like = "%" + value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
                val searched = if (column == null) columns else listOf(column)
                query.append(" WHERE ")
                query.append(searched.joinToString(" OR ") { "CAST(${name(it)} AS TEXT) LIKE ? ESCAPE '\\'" })
                searched.forEach { _ -> args.add(like) }
            }
            if (sort != null) query.append(" ORDER BY ${name(sort)}").append(if (descending) " DESC" else " ASC")
            query.append(" LIMIT ").append(MAX_RECORDS + 1)
            db.rawQuery(query.toString(), args.toTypedArray()).use { c ->
                val rows = ArrayList<List<String>>()
                while (rows.size < MAX_RECORDS && c.moveToNext()) {
                    rows.add(List(c.columnCount) { cell(c, it) })
                }
                Rows(columns, rows, truncated = c.moveToNext())
            }
        }

    private fun cell(c: Cursor, i: Int): String = when (c.getType(i)) {
        Cursor.FIELD_TYPE_NULL -> "NULL"
        Cursor.FIELD_TYPE_BLOB -> "[blob, ${c.getBlob(i).size} bytes]"
        else -> c.getString(i).orEmpty().let { if (it.length > CELL) it.take(CELL) + "…" else it }
    }
}
