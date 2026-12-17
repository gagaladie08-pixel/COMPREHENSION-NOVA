package com.gagmusic.app

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.gagmusic.app.data.GagDatabase
import com.gagmusic.app.data.ListenEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28], application = Application::class)
class ListenSnapshotStorageTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun newValidatedListensKeepMetadataAndOldHistoryMigratesWithoutLoss() {
        val name = "listen-snapshot-${UUID.randomUUID()}.db"
        context.deleteDatabase(name)
        val legacy = object : SQLiteOpenHelper(context, name, null, 5) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE listens (id INTEGER PRIMARY KEY AUTOINCREMENT, track TEXT NOT NULL, at INTEGER NOT NULL, zone TEXT NOT NULL, local_date TEXT NOT NULL, local_hour INTEGER NOT NULL)")
            }
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Not used")
        }
        try {
            legacy.writableDatabase.execSQL("INSERT INTO listens(track,at,zone,local_date,local_hour) VALUES ('old-track',123,'UTC','1970-01-01',0)")
            legacy.close()
            val upgraded = GagDatabase(context, name)
            try {
                val old = upgraded.readableDatabase.rawQuery("SELECT title,artist,album,duration_ms,album_artist FROM listens WHERE track='old-track'", null).use { c ->
                    assertTrue(c.moveToFirst())
                    listOf(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getString(4))
                }
                assertEquals(listOf("", "", null, 0L, null), old)
                upgraded.addEvent(ListenEvent(0, "new-track", 456, "UTC", "1970-01-01", 0,
                    title = "A song", artist = "An artist", album = "An album", durationMs = 180_000, albumArtist = "Album artist"))
                val saved = upgraded.readableDatabase.rawQuery("SELECT title,artist,album,duration_ms,album_artist FROM listens WHERE track='new-track'", null).use { c ->
                    assertTrue(c.moveToFirst())
                    listOf(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getString(4))
                }
                assertEquals(listOf("A song", "An artist", "An album", 180_000L, "Album artist"), saved)
                assertEquals(6, upgraded.readableDatabase.version)
            } finally {
                upgraded.close()
            }
        } finally {
            legacy.close()
            context.deleteDatabase(name)
        }
    }
}
