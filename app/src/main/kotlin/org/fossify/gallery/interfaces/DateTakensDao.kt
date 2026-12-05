package org.fossify.gallery.interfaces

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.fossify.gallery.models.DateTaken

@Dao
interface DateTakensDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertAll(dateTakens: List<DateTaken>)

    @Query("SELECT full_path, filename, parent_path, date_taken, last_fixed, last_modified FROM date_takens WHERE parent_path = :path COLLATE NOCASE")
    fun getDateTakensFromPath(path: String): List<DateTaken>

    @Query("SELECT full_path, filename, parent_path, date_taken, last_fixed, last_modified FROM date_takens")
    fun getAllDateTakens(): List<DateTaken>

    // Azu 相簿：App 記的拍攝日期（改名、搬移時要跟著新路徑走；媒體庫有變動時讀它，不用「現在」）
    @Query("SELECT full_path, filename, parent_path, date_taken, last_fixed, last_modified FROM date_takens WHERE full_path = :path COLLATE NOCASE LIMIT 1")
    fun getDateTakenOf(path: String): DateTaken?

    @Query("UPDATE OR REPLACE date_takens SET full_path = :newFullPath, filename = :newFilename, parent_path = :newParentPath WHERE full_path = :oldPath COLLATE NOCASE")
    fun movePath(oldPath: String, newFullPath: String, newFilename: String, newParentPath: String)
}
