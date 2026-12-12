package com.example.data.local.dao

import androidx.room.*
import com.example.data.local.entity.AttendanceRecordEntity
import com.example.data.local.entity.AttendanceSession
import kotlinx.coroutines.flow.Flow

@Dao
interface AttendanceDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateAttendance(records: List<AttendanceRecordEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateRecord(record: AttendanceRecordEntity): Long

    @Query("SELECT * FROM attendance_records WHERE isDirty = 1 LIMIT :limit")
    suspend fun getAttendanceRecordsForSync(limit: Int = 300): List<AttendanceRecordEntity>

    @Query("SELECT * FROM attendance_records WHERE isDirty = 1 AND id > :afterId ORDER BY id ASC LIMIT :limit")
    suspend fun getAttendanceRecordsForSyncAfter(afterId: Long, limit: Int = 500): List<AttendanceRecordEntity>

    @Query("SELECT COUNT(*) FROM attendance_records WHERE isDirty = 1")
    suspend fun getDirtyAttendanceCount(): Int

    @Query("UPDATE attendance_records SET isDirty = 0 WHERE id IN (:ids)")
    suspend fun markAttendanceRecordsBatchSynced(ids: List<Long>)

    @Query("DELETE FROM attendance_records WHERE id IN (:ids)")
    suspend fun deleteAttendanceRecordsByIds(ids: List<Long>)

    @Query("SELECT * FROM attendance_records WHERE academicYear = :academicYear AND date = :date AND session = :session AND grade = :grade")
    suspend fun getAttendanceForSessionDirect(
        academicYear: String,
        date: String,
        session: AttendanceSession,
        grade: String
    ): List<AttendanceRecordEntity>

    @Query("SELECT * FROM attendance_records WHERE uuid = :uuid LIMIT 1")
    suspend fun getAttendanceRecordByUuid(uuid: String): AttendanceRecordEntity?

    @Query("UPDATE attendance_records SET isDirty = 0, uuid = :uuid WHERE id = :id")
    suspend fun markAttendanceRecordSynced(id: Long, uuid: String)

    @Query("SELECT * FROM attendance_records WHERE isDeleted = 0 AND academicYear = :academicYear AND date = :date AND session = :session AND grade = :grade AND (:className = 'All' OR className = :className)")
    fun getAttendanceForSession(
        academicYear: String,
        date: String,
        session: AttendanceSession,
        grade: String,
        className: String
    ): Flow<List<AttendanceRecordEntity>>

    @Query("SELECT * FROM attendance_records WHERE isDeleted = 0 AND studentId = :studentId AND academicYear = :academicYear")
    fun getAttendanceForStudent(studentId: Long, academicYear: String): Flow<List<AttendanceRecordEntity>>

    @Query("SELECT * FROM attendance_records WHERE isDeleted = 0 AND studentId = :studentId AND academicYear = :academicYear")
    suspend fun getAttendanceListForStudentSync(studentId: Long, academicYear: String): List<AttendanceRecordEntity>

    @Query("SELECT * FROM attendance_records WHERE isDeleted = 0 AND date = :date ORDER BY recordedDateTime DESC")
    fun getAttendanceForDate(date: String): Flow<List<AttendanceRecordEntity>>

    @Query("SELECT * FROM attendance_records WHERE isDeleted = 0 AND academicYear = :academicYear AND grade = :grade AND (:className = 'All' OR className = :className)")
    fun getAttendanceForClass(academicYear: String, grade: String, className: String): Flow<List<AttendanceRecordEntity>>

    @Query("SELECT * FROM attendance_records WHERE isDeleted = 0 AND academicYear = :academicYear AND grade = :grade AND (:className = 'All' OR className = :className) AND date LIKE :datePrefix || '%'")
    fun getAttendanceForClassMonth(academicYear: String, grade: String, className: String, datePrefix: String): Flow<List<AttendanceRecordEntity>>

    @Query("SELECT * FROM attendance_records WHERE academicYear = :academicYear AND grade = :grade AND (:className = 'All' OR className = :className) AND date LIKE :datePrefix || '%'")
    suspend fun getAttendanceForClassMonthSync(academicYear: String, grade: String, className: String, datePrefix: String): List<AttendanceRecordEntity>

    @Query("DELETE FROM attendance_records WHERE academicYear = :academicYear AND grade = :grade AND (:className = 'All' OR className = :className) AND date LIKE :datePrefix || '%'")
    suspend fun deleteAttendanceForClassMonth(academicYear: String, grade: String, className: String, datePrefix: String)

    @Query("DELETE FROM attendance_records WHERE studentId = :studentId AND academicYear = :academicYear AND date LIKE :datePrefix || '%' AND session != 'MONTHLY'")
    suspend fun deleteDailyAttendanceForStudentMonth(studentId: Long, academicYear: String, datePrefix: String)

    @Query("DELETE FROM attendance_records WHERE academicYear = :academicYear AND grade = :grade AND (:className = 'All' OR className = :className) AND date LIKE :datePrefix || '%' AND session != 'MONTHLY'")
    suspend fun deleteDailyAttendanceForClassMonth(academicYear: String, grade: String, className: String, datePrefix: String)

    @Query("SELECT EXISTS(SELECT 1 FROM attendance_records WHERE session != 'MONTHLY' AND isDeleted = 0 GROUP BY studentId, academicYear, substr(date, 1, 7) HAVING COUNT(*) >= 10 LIMIT 1)")
    suspend fun hasLegacyExplodedMonthlyAttendance(): Boolean

    @Query("SELECT * FROM attendance_records WHERE session != 'MONTHLY' AND isDeleted = 0 ORDER BY studentId ASC, date ASC")
    suspend fun getNonMonthlyActiveAttendance(): List<AttendanceRecordEntity>

    @Query("DELETE FROM attendance_records WHERE id = :id")
    suspend fun deleteAttendanceRecordById(id: Long)

    @Query("UPDATE attendance_records SET isDeleted = 1, isDirty = 1, updatedAt = :updatedAt WHERE academicYear = :academicYear AND date = :date AND session = :session AND grade = :grade AND (:className = 'All' OR className = :className)")
    suspend fun resetSessionAttendance(
        academicYear: String,
        date: String,
        session: AttendanceSession,
        grade: String,
        className: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("SELECT * FROM attendance_records WHERE isDeleted = 0 ORDER BY recordedDateTime DESC")
    fun getAllAttendanceRecords(): Flow<List<AttendanceRecordEntity>>

    @Query("SELECT * FROM attendance_records ORDER BY recordedDateTime DESC")
    suspend fun getAllAttendanceRecordsSync(): List<AttendanceRecordEntity>

    @Query("UPDATE attendance_records SET isDirty = 1")
    suspend fun markAllAttendanceDirty()

    @Query("DELETE FROM attendance_records")
    suspend fun deleteAll()
}
