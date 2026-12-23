package cz.marek.audioforge

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Knihovna, playlisty a stažené skladby. */
class Db(ctx: Context) : SQLiteOpenHelper(ctx, "knihovna.db", null, 1) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE tracks(id TEXT PRIMARY KEY, src TEXT, title TEXT, artist TEXT, album TEXT, albumArtist TEXT, duration INT,
            trackNo INT, discNo INT, year TEXT, genre TEXT, dir TEXT, size INT, mtime INT, added INT, plays INT DEFAULT 0, last INT DEFAULT 0,
            tagged INT DEFAULT 1, bare INT DEFAULT 0)""")
        db.execSQL("CREATE INDEX src ON tracks(src)")
        db.execSQL("CREATE TABLE lists(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT)")
        db.execSQL("CREATE TABLE items(list INT, pos INT, track TEXT, title TEXT, artist TEXT, album TEXT, duration INT, src TEXT)")
        db.execSQL("CREATE TABLE offline(id TEXT PRIMARY KEY, file TEXT, state INT DEFAULT 0, size INT DEFAULT 0)")     // 0 čeká, 1 hotovo, 2 chyba
    }

    override fun onUpgrade(db: SQLiteDatabase, a: Int, b: Int) {}

    private fun Cursor.track() = Track(getString(0), getString(1), getString(2), getString(3), getString(4), getString(5), getLong(6), getInt(7),
        getInt(8), getString(9), getString(10), getString(11), getLong(12), getLong(13), getLong(14), getInt(15), getLong(16), getInt(17) != 0, getInt(18) != 0)

    private fun <T> Cursor.all(f: Cursor.() -> T): List<T> = use { val l = ArrayList<T>(count); while (moveToNext()) l += f(); l }

    fun tracks(): List<Track> = readableDatabase.rawQuery("SELECT * FROM tracks ORDER BY id", null).all { track() }

    /** Uloží údaje skladeb; počet přehrání a datum přidání zůstanou. */
    fun put(l: List<Track>) = tx { db ->
        for (t in l) {
            val v = ContentValues().apply {
                put("src", t.src); put("title", t.title); put("artist", t.artist); put("album", t.album); put("albumArtist", t.albumArtist)
                put("duration", t.duration); put("trackNo", t.trackNo); put("discNo", t.discNo); put("year", t.year); put("genre", t.genre)
                put("dir", t.dir); put("size", t.size); put("mtime", t.mtime); put("tagged", if (t.tagged) 1 else 0); put("bare", if (t.bare) 1 else 0)
            }
            if (db.update("tracks", v, "id=?", arrayOf(t.id)) == 0) {
                v.put("id", t.id)
                v.put("added", if (t.added > 0) t.added else System.currentTimeMillis())
                db.insert("tracks", null, v)
            }
        }
    }

    fun remove(ids: Collection<String>) = tx { db -> ids.forEach { db.delete("tracks", "id=?", arrayOf(it)) } }

    fun removeSrc(src: String) = tx { db -> db.delete("tracks", "src=?", arrayOf(src)) }

    fun played(id: String) = writableDatabase.execSQL("UPDATE tracks SET plays=plays+1, last=? WHERE id=?", arrayOf(System.currentTimeMillis(), id))

    private inline fun tx(f: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            f(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // --- playlisty ---
    class Saved(val id: Long, val name: String, val tracks: List<Track>)

    fun lists(by: Map<String, Track>): List<Saved> {
        val items = readableDatabase.rawQuery("SELECT list,track,title,artist,album,duration,src FROM items ORDER BY list,pos", null).all {
            getLong(0) to (by[getString(1)] ?: Track(getString(1), getString(6), getString(2), getString(3), getString(4), duration = getLong(5)))
        }.groupBy({ it.first }, { it.second })
        return readableDatabase.rawQuery("SELECT id,name FROM lists", null).all { Saved(getLong(0), getString(1), items[getLong(0)].orEmpty()) }
            .sortedBy { fold(it.name) }
    }

    fun newList(name: String): Long = writableDatabase.insert("lists", null, ContentValues().apply { put("name", name) })
    fun renameList(id: Long, name: String) { writableDatabase.update("lists", ContentValues().apply { put("name", name) }, "id=?", arrayOf("$id")) }
    fun deleteList(id: Long) = tx { db -> db.delete("items", "list=?", arrayOf("$id")); db.delete("lists", "id=?", arrayOf("$id")) }

    fun setList(id: Long, l: List<Track>) = tx { db ->
        db.delete("items", "list=?", arrayOf("$id"))
        l.forEachIndexed { i, t ->
            db.insert("items", null, ContentValues().apply {
                put("list", id); put("pos", i); put("track", t.id); put("title", t.title); put("artist", t.artist); put("album", t.album)
                put("duration", t.duration); put("src", t.src)
            })
        }
    }

    // --- stažené ---
    class Off(val id: String, val file: String, val state: Int, val size: Long)

    fun offline(): List<Off> = readableDatabase.rawQuery("SELECT id,file,state,size FROM offline", null)
        .all { Off(getString(0), getString(1).orEmpty(), getInt(2), getLong(3)) }

    fun setOffline(id: String, file: String, state: Int, size: Long) {
        writableDatabase.insertWithOnConflict("offline", null, ContentValues().apply {
            put("id", id); put("file", file); put("state", state); put("size", size)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun dropOffline(id: String) { writableDatabase.delete("offline", "id=?", arrayOf(id)) }
}
