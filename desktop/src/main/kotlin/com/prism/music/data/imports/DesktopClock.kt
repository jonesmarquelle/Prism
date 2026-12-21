package com.prism.music.data.imports

import androidx.room.RoomRawQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.prism.music.data.db.CountedPlayDao
import com.prism.music.data.db.DayTotal
import com.prism.music.data.db.HourTotal
import com.prism.music.data.db.PlayEventDao
import com.prism.music.data.db.SongPlays

// The shared PlayStats asks the listening clock's SQL (LocalClock, the phone's own) through @RawQuery calls that take a
// SupportSQLiteQuery. Room on the JVM takes a RoomRawQuery instead: these run the same SQL with the same values there.

internal fun SupportSQLiteQuery.toRoom(): RoomRawQuery = RoomRawQuery(sql) { s ->
    args.forEachIndexed { i, v ->
        val at = i + 1
        when (v) {
            null -> s.bindNull(at)
            is Int -> s.bindLong(at, v.toLong())
            is Long -> s.bindLong(at, v)
            is Number -> s.bindDouble(at, v.toDouble())
            is Boolean -> s.bindLong(at, if (v) 1 else 0)
            else -> s.bindText(at, v.toString())
        }
    }
}

internal suspend fun PlayEventDao.clockHours(q: SupportSQLiteQuery): List<HourTotal> = clockHoursRaw(q.toRoom())
internal suspend fun PlayEventDao.clockDays(q: SupportSQLiteQuery): List<DayTotal> = clockDaysRaw(q.toRoom())
internal suspend fun PlayEventDao.clockSongs(q: SupportSQLiteQuery): List<SongPlays> = clockSongsRaw(q.toRoom())

internal suspend fun CountedPlayDao.clockHours(q: SupportSQLiteQuery): List<HourTotal> = clockHoursRaw(q.toRoom())
internal suspend fun CountedPlayDao.clockDays(q: SupportSQLiteQuery): List<DayTotal> = clockDaysRaw(q.toRoom())
internal suspend fun CountedPlayDao.clockSongs(q: SupportSQLiteQuery): List<SongPlays> = clockSongsRaw(q.toRoom())
