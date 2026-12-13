package com.example.data.repository

import com.example.data.local.dao.AttendanceDao
import com.example.data.local.dao.StudentDao
import com.example.data.local.entity.AttendanceRecordEntity
import com.example.data.local.entity.AttendanceSession
import com.example.data.local.entity.AttendanceStatus
import com.example.data.local.entity.StudentEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

data class MonthlyStudentAttendanceInput(
    val studentId: Long,
    val studentCode: String,
    val studentName: String,
    val totalDays: Double,
    val presentDays: Double,
    val absentDays: Double,
    val leaveDays: Double
)

data class StudentAttendanceSummary(
    val studentId: Long,
    val studentCode: String,
    val studentName: String,
    val grade: String,
    val className: String,
    val totalDays: Int,
    val presentDays: Int,
    val absentDays: Int,
    val lateDays: Int,
    val leaveDays: Int,
    val attendancePercentage: Double
)

class AttendanceRepository(
    private val attendanceDao: AttendanceDao,
    private val studentDao: StudentDao
) {

    fun getAttendanceForSession(
        academicYear: String,
        date: String,
        session: AttendanceSession,
        grade: String,
        className: String
    ): Flow<List<AttendanceRecordEntity>> {
        return attendanceDao.getAttendanceForSession(academicYear, date, session, grade, className)
    }

    fun getAttendanceForStudent(studentId: Long, academicYear: String): Flow<List<AttendanceRecordEntity>> {
        return attendanceDao.getAttendanceForStudent(studentId, academicYear)
    }

    fun getAttendanceForDate(date: String): Flow<List<AttendanceRecordEntity>> {
        return attendanceDao.getAttendanceForDate(date)
    }

    fun getAttendanceForClass(academicYear: String, grade: String, className: String): Flow<List<AttendanceRecordEntity>> {
        return attendanceDao.getAttendanceForClass(academicYear, grade, className)
    }

    fun getAllAttendanceRecords(): Flow<List<AttendanceRecordEntity>> {
        return attendanceDao.getAllAttendanceRecords()
    }

    suspend fun saveAttendanceRecords(records: List<AttendanceRecordEntity>) {
        if (records.isEmpty()) return
        val now = System.currentTimeMillis()
        val first = records.first()
        val existingList = attendanceDao.getAttendanceForSessionDirect(
            academicYear = first.academicYear,
            date = first.date,
            session = first.session,
            grade = first.grade
        )
        val existingByStudent = existingList.groupBy { it.studentId }
        val toWrite = mutableListOf<AttendanceRecordEntity>()

        for (rec in records) {
            val candidates = existingByStudent[rec.studentId].orEmpty()
            val matched = candidates.firstOrNull {
                it.className.equals(rec.className, ignoreCase = true)
            } ?: candidates.firstOrNull()

            // Skip writing & dirtying rows whose state is already identical and active in Room
            if (matched != null &&
                !matched.isDeleted &&
                matched.status == rec.status &&
                matched.className.equals(rec.className, ignoreCase = true) &&
                matched.grade.equals(rec.grade, ignoreCase = true) &&
                matched.uuid.isNotBlank()
            ) {
                continue
            }

            val resolvedId = if (rec.id > 0L) rec.id else (matched?.id ?: 0L)
            val resolvedUuid = rec.uuid.ifBlank { matched?.uuid.orEmpty() }
                .ifBlank { java.util.UUID.randomUUID().toString() }

            toWrite.add(
                rec.copy(
                    id = resolvedId,
                    uuid = resolvedUuid,
                    isDirty = true,
                    isDeleted = false,
                    updatedAt = now
                )
            )
        }

        if (toWrite.isNotEmpty()) {
            attendanceDao.insertOrUpdateAttendance(toWrite)
            triggerBackgroundSync()
        }
    }

    suspend fun resetSessionAttendance(
        academicYear: String,
        date: String,
        session: AttendanceSession,
        grade: String,
        className: String
    ) {
        attendanceDao.resetSessionAttendance(academicYear, date, session, grade, className)
        triggerBackgroundSync()
    }

    private fun triggerBackgroundSync() {
        com.example.data.sync.SyncManager.triggerTableSyncAsync("attendance_records")
    }

    suspend fun calculateStudentSummarySync(studentId: Long, academicYear: String): StudentAttendanceSummary? {
        val student = studentDao.getStudentById(studentId) ?: return null
        val records = attendanceDao.getAttendanceListForStudentSync(studentId, academicYear)
        return calculateSummary(student, records)
    }

    fun calculateSummary(
        student: StudentEntity,
        records: List<AttendanceRecordEntity>
    ): StudentAttendanceSummary {
        val studentRecords = records.filter { it.studentId == student.id && !it.isDeleted }
        val totals = summarizeRecords(studentRecords)

        val pct = totals.attendancePercentage ?: 100.0

        return StudentAttendanceSummary(
            studentId = student.id,
            studentCode = student.studentCode,
            studentName = student.name,
            grade = student.gradeName,
            className = student.className,
            totalDays = totals.totalDays.roundToInt(),
            presentDays = totals.presentDays.roundToInt(),
            absentDays = totals.absentDays.roundToInt(),
            lateDays = totals.lateDays.roundToInt(),
            leaveDays = totals.leaveDays.roundToInt(),
            attendancePercentage = pct
        )
    }

    fun getAttendanceForClassMonth(
        academicYear: String,
        grade: String,
        className: String,
        datePrefix: String
    ): Flow<List<AttendanceRecordEntity>> {
        return attendanceDao.getAttendanceForClassMonth(academicYear, grade, className, datePrefix)
    }

    suspend fun saveMonthlyAttendanceSummary(
        academicYear: String,
        grade: String,
        className: String,
        monthName: String,
        schoolDays: Int,
        inputs: List<MonthlyStudentAttendanceInput>,
        recordedBy: String
    ) {
        val prefix = getYearMonthPrefix(academicYear, monthName)
        val summaryDate = "$prefix-01"

        val existingRecords = attendanceDao.getAttendanceForClassMonthSync(academicYear, grade, className, prefix)
        val existingMonthlyByStudent = existingRecords
            .filter { com.example.data.local.entity.MonthlyAttendanceCodec.isMonthlySummary(it) }
            .sortedBy { if (it.isDeleted) 1 else 0 }
            .associateBy { it.studentId }
        val legacyDailyIds = existingRecords
            .filter { !com.example.data.local.entity.MonthlyAttendanceCodec.isMonthlySummary(it) }
            .map { it.id }

        val newRecords = mutableListOf<AttendanceRecordEntity>()
        val now = System.currentTimeMillis()
        val dSchoolDays = schoolDays.toDouble().coerceAtLeast(0.0)

        for (input in inputs) {
            val studentObj = studentDao.getStudentById(input.studentId)
            val studentClass = if (studentObj != null && studentObj.className.isNotBlank() && studentObj.className != "All") {
                studentObj.className.removePrefix("Class ").removePrefix("class ").trim().ifBlank { "A" }
            } else if (className != "All") {
                className.removePrefix("Class ").removePrefix("class ").trim().ifBlank { "A" }
            } else {
                "A"
            }

            val safePresent = input.presentDays.coerceIn(0.0, dSchoolDays)
            val safeLeave = input.leaveDays.coerceIn(0.0, (dSchoolDays - safePresent).coerceAtLeast(0.0))
            val safeAbsent = (dSchoolDays - safePresent - safeLeave).coerceAtLeast(0.0)
            val encodedValue = com.example.data.local.entity.MonthlyAttendanceCodec.encode(
                schoolDays = dSchoolDays,
                presentDays = safePresent,
                absentDays = safeAbsent,
                leaveDays = safeLeave
            )
            val summaryStatus = if (safePresent >= safeAbsent) AttendanceStatus.PRESENT else AttendanceStatus.ABSENT
            val existing = existingMonthlyByStudent[input.studentId]

            if (existing != null &&
                !existing.isDeleted &&
                existing.date == summaryDate &&
                existing.session == AttendanceSession.MONTHLY &&
                existing.value == encodedValue &&
                existing.className.equals(studentClass, ignoreCase = true) &&
                existing.grade.equals(grade, ignoreCase = true) &&
                existing.uuid.isNotBlank()
            ) {
                continue
            }

            val stableUuid = existing?.uuid?.takeIf { it.isNotBlank() }
                ?: java.util.UUID.randomUUID().toString()

            newRecords.add(
                AttendanceRecordEntity(
                    id = existing?.id ?: 0L,
                    academicYear = academicYear,
                    date = summaryDate,
                    session = AttendanceSession.MONTHLY,
                    studentId = input.studentId,
                    studentCode = input.studentCode,
                    studentName = input.studentName,
                    grade = grade,
                    className = studentClass,
                    status = summaryStatus,
                    value = encodedValue,
                    recordedBy = recordedBy,
                    recordedDateTime = now,
                    uuid = stableUuid,
                    updatedAt = now,
                    isDirty = true,
                    isDeleted = false
                )
            )
        }

        // Remove legacy 44-row daily-exploded rows for this class+month cleanly so Room stays 1 row/student/month
        if (legacyDailyIds.isNotEmpty()) {
            legacyDailyIds.chunked(500).forEach { chunk ->
                attendanceDao.deleteAttendanceRecordsByIds(chunk)
            }
        }

        if (newRecords.isNotEmpty()) {
            attendanceDao.insertOrUpdateAttendance(newRecords)
            triggerBackgroundSync()
        }
    }

    data class AttendanceSummaryTotals(
        val totalDays: Double,
        val presentDays: Double,
        val absentDays: Double,
        val leaveDays: Double,
        val lateDays: Double,
        val attendancePercentage: Double?
    )

    companion object {
        private val compactionLock = kotlinx.coroutines.sync.Mutex()

        fun summarizeRecords(records: List<AttendanceRecordEntity>): AttendanceSummaryTotals {
            val active = records.filter { !it.isDeleted }
            var total = 0.0
            var present = 0.0
            var absent = 0.0
            var late = 0.0
            var leave = 0.0

            active.groupBy { "${it.academicYear.trim().uppercase()}_${it.date.take(7)}" }
                .values
                .forEach { monthRecs ->
                    val monthlyRec = monthRecs
                        .filter { com.example.data.local.entity.MonthlyAttendanceCodec.isMonthlySummary(it) }
                        .maxByOrNull { it.updatedAt }
                    val decoded = monthlyRec?.let { com.example.data.local.entity.MonthlyAttendanceCodec.decode(it) }
                    if (decoded != null) {
                        total += decoded.schoolDays
                        present += decoded.presentDays
                        absent += decoded.absentDays
                        leave += decoded.leaveDays
                    } else {
                        val hasDual = monthRecs.groupBy { it.date }.any { it.value.size > 1 }
                        val div = if (hasDual) 2.0 else 1.0
                        total += monthRecs.size / div
                        present += monthRecs.count { it.status == AttendanceStatus.PRESENT } / div
                        absent += monthRecs.count { it.status == AttendanceStatus.ABSENT } / div
                        late += monthRecs.count { it.status == AttendanceStatus.LATE } / div
                        leave += monthRecs.count { it.status == AttendanceStatus.LEAVE } / div
                    }
                }

            val pct = if (total > 0.0) ((present + (late * 0.5)) / total) * 100.0 else null
            return AttendanceSummaryTotals(
                totalDays = total,
                presentDays = present,
                absentDays = absent,
                leaveDays = leave,
                lateDays = late,
                attendancePercentage = pct
            )
        }

        /**
         * One-time safe compaction: collapses legacy multi-row monthly attendance (>=10 daily/session rows per student-month)
         * into compact 1-row-per-student-month MONTHLY records so Room & Supabase never bloat to 20k+ rows.
         */
        suspend fun compactLegacyMonthlyAttendanceIfNeeded(db: com.example.data.local.db.AppDatabase): Int {
            return compactionLock.withLock {
                val dao = db.attendanceDao()
                if (!dao.hasLegacyExplodedMonthlyAttendance()) return@withLock 0

                val allRecords = dao.getAllAttendanceRecordsSync()
                val existingMonthlyKeys = allRecords
                    .filter { !it.isDeleted && com.example.data.local.entity.MonthlyAttendanceCodec.isMonthlySummary(it) }
                    .associateBy { "${it.studentId}_${it.academicYear.trim()}_${it.date.take(7)}" }

                val dailyActiveGroups = allRecords
                    .filter { !it.isDeleted && !com.example.data.local.entity.MonthlyAttendanceCodec.isMonthlySummary(it) && it.date.length >= 7 }
                    .groupBy { "${it.studentId}_${it.academicYear.trim()}_${it.date.take(7)}" }

                val toUpsert = mutableListOf<AttendanceRecordEntity>()
                val toDeleteIds = mutableListOf<Long>()
                val now = System.currentTimeMillis()

                for ((key, recs) in dailyActiveGroups) {
                    val hasExistingMonthly = existingMonthlyKeys.containsKey(key)
                    if (!hasExistingMonthly && recs.size < 10) {
                        continue // Keep small genuine Daily roll-call records intact
                    }

                    toDeleteIds.addAll(recs.map { it.id })
                    if (hasExistingMonthly) {
                        continue
                    }

                    val first = recs.first()
                    val yearMonth = first.date.take(7)
                    val schoolDays = recs.map { it.date }.distinct().size.toDouble().coerceAtLeast(1.0)
                    val hasDual = recs.groupBy { it.date }.any { it.value.size > 1 }
                    val div = if (hasDual) 2.0 else 1.0
                    val presentDays = (recs.count { it.status == AttendanceStatus.PRESENT } / div).coerceIn(0.0, schoolDays)
                    val leaveDays = (recs.count { it.status == AttendanceStatus.LEAVE } / div).coerceIn(0.0, (schoolDays - presentDays).coerceAtLeast(0.0))
                    val absentDays = (schoolDays - presentDays - leaveDays).coerceAtLeast(0.0)
                    val anyDirty = recs.any { it.isDirty }

                    toUpsert.add(
                        AttendanceRecordEntity(
                            id = 0L,
                            academicYear = first.academicYear,
                            date = "$yearMonth-01",
                            session = AttendanceSession.MONTHLY,
                            studentId = first.studentId,
                            studentCode = first.studentCode,
                            studentName = first.studentName,
                            grade = first.grade,
                            className = first.className,
                            status = if (presentDays >= absentDays) AttendanceStatus.PRESENT else AttendanceStatus.ABSENT,
                            value = com.example.data.local.entity.MonthlyAttendanceCodec.encode(
                                schoolDays = schoolDays,
                                presentDays = presentDays,
                                absentDays = absentDays,
                                leaveDays = leaveDays
                            ),
                            recordedBy = first.recordedBy,
                            recordedDateTime = recs.maxOfOrNull { it.recordedDateTime } ?: now,
                            uuid = java.util.UUID.randomUUID().toString(),
                            updatedAt = recs.maxOfOrNull { it.updatedAt } ?: now,
                            isDirty = anyDirty,
                            isDeleted = false
                        )
                    )
                }

                // Also prune local soft-deleted daily rows inside compacted months
                val compactedKeys = toUpsert.map { "${it.studentId}_${it.academicYear.trim()}_${it.date.take(7)}" }.toSet() + existingMonthlyKeys.keys
                allRecords.filter {
                    it.isDeleted &&
                        !com.example.data.local.entity.MonthlyAttendanceCodec.isMonthlySummary(it) &&
                        "${it.studentId}_${it.academicYear.trim()}_${it.date.take(7)}" in compactedKeys
                }.forEach { toDeleteIds.add(it.id) }

                if (toDeleteIds.isNotEmpty()) {
                    toDeleteIds.distinct().chunked(500).forEach { chunk ->
                        dao.deleteAttendanceRecordsByIds(chunk)
                    }
                }
                if (toUpsert.isNotEmpty()) {
                    dao.insertOrUpdateAttendance(toUpsert)
                }
                android.util.Log.i("AttendanceRepository", "Compacted ${toDeleteIds.size} legacy rows into ${toUpsert.size} 1-row monthly records")
                toUpsert.size
            }
        }
        fun getYearMonthPrefix(academicYear: String, monthName: String): String {
            val parts = academicYear.split("-", "/").mapNotNull { it.trim().toIntOrNull() }
            val startYear = parts.getOrNull(0) ?: java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
            val endYear = parts.getOrNull(1) ?: (startYear + 1)

            val (monthNum, isNextYear) = when (monthName.trim().lowercase()) {
                "june", "jun" -> Pair("06", false)
                "july", "jul" -> Pair("07", false)
                "august", "aug" -> Pair("08", false)
                "september", "sep" -> Pair("09", false)
                "october", "oct" -> Pair("10", false)
                "november", "nov" -> Pair("11", false)
                "december", "dec" -> Pair("12", false)
                "january", "jan" -> Pair("01", true)
                "february", "feb" -> Pair("02", true)
                "march", "mar" -> Pair("03", true)
                "april", "apr" -> Pair("04", true)
                "may" -> Pair("05", true)
                else -> Pair("06", false)
            }

            val year = if (isNextYear && parts.size >= 2) endYear else startYear
            return String.format(java.util.Locale.US, "%04d-%s", year, monthNum)
        }

        fun getWeekdaysForMonth(year: Int, monthIndex: Int, countNeeded: Int): List<String> {
            val dates = mutableListOf<String>()
            val cal = java.util.Calendar.getInstance()
            cal.set(java.util.Calendar.YEAR, year)
            cal.set(java.util.Calendar.MONTH, monthIndex - 1)
            cal.set(java.util.Calendar.DAY_OF_MONTH, 1)

            val maxDay = cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
            for (day in 1..maxDay) {
                cal.set(java.util.Calendar.DAY_OF_MONTH, day)
                val dow = cal.get(java.util.Calendar.DAY_OF_WEEK)
                if (dow != java.util.Calendar.SATURDAY && dow != java.util.Calendar.SUNDAY) {
                    dates.add(String.format(java.util.Locale.US, "%04d-%02d-%02d", year, monthIndex, day))
                }
            }

            if (dates.size >= countNeeded) {
                return dates.take(countNeeded)
            }

            for (day in 1..maxDay) {
                val candidate = String.format(java.util.Locale.US, "%04d-%02d-%02d", year, monthIndex, day)
                if (!dates.contains(candidate)) {
                    dates.add(candidate)
                    if (dates.size >= countNeeded) break
                }
            }
            return dates.take(countNeeded)
        }
    }
}
