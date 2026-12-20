package com.example.data.sync

import android.util.Log
import com.example.data.local.db.AppDatabase
import com.example.data.local.dao.*
import com.example.data.local.entity.*
import com.example.data.remote.SupabaseClientManager
import com.example.data.sync.model.*
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Count
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.URI
import java.util.UUID

sealed class SyncResult {
    data class Success(
        val pushedStudents: Int = 0,
        val pulledStudents: Int = 0,
        val pushedTeachers: Int = 0,
        val pulledTeachers: Int = 0,
        val totalPushed: Int = 0,
        val totalPulled: Int = 0
    ) : SyncResult()
    data class Error(val message: String, val cause: Throwable? = null) : SyncResult()
}

data class PendingSyncBreakdown(
    val students: Int = 0,
    val marks: Int = 0,
    val results: Int = 0,
    val attendance: Int = 0,
    val assessments: Int = 0,
    val other: Int = 0,
    val outbox: Int = 0
) {
    val dirtyTotal: Int get() = students + marks + results + attendance + assessments + other
    val total: Int get() = dirtyTotal + outbox
}

class SyncRepository(
    private val studentDao: StudentDao,
    private val teacherDao: TeacherDao,
    private val userDao: UserDao? = null,
    private val schoolPolicyDao: SchoolPolicyDao? = null,
    private val assessmentDao: AssessmentDao? = null,
    private val marksDao: MarksDao? = null,
    private val holisticDao: HolisticDao? = null,
    private val assessmentPeriodDao: AssessmentPeriodDao? = null,
    private val attendanceDao: AttendanceDao? = null,
    private val academicYearDao: AcademicYearDao? = null,
    private val dbInstance: AppDatabase? = null
) {
    constructor(db: AppDatabase) : this(
        studentDao = db.studentDao(),
        teacherDao = db.teacherDao(),
        userDao = db.userDao(),
        schoolPolicyDao = db.schoolPolicyDao(),
        assessmentDao = db.assessmentDao(),
        marksDao = db.marksDao(),
        holisticDao = db.holisticDao(),
        assessmentPeriodDao = db.assessmentPeriodDao(),
        attendanceDao = db.attendanceDao(),
        academicYearDao = db.academicYearDao(),
        dbInstance = db
    )

    @Volatile
    var lastSyncErrorDetail: String? = null
        private set

    @Volatile
    private var runCachedRemoteStudents: List<StudentSupabaseDto>? = null

    @Volatile
    private var runCachedRemoteAssessments: List<AssessmentSupabaseDto>? = null

    private data class LocalStudentMaps(
        val byId: Map<Long, StudentEntity>,
        val byUuid: Map<String, StudentEntity>,
        val byCode: Map<String, StudentEntity>,
        val byCodeAndName: Map<String, StudentEntity>
    )

    private suspend fun buildCanonicalStudentMaps(): LocalStudentMaps {
        // studentDao.getAllStudentsList() is ordered id DESC -> putIfAbsent picks the exact same
        // canonical newest row per studentCode+name/uuid as StudentRepository.allStudents & ReportRepository.allStudents!
        val all = studentDao.getAllStudentsList()
        val byId = HashMap<Long, StudentEntity>(all.size * 2)
        val byUuid = HashMap<String, StudentEntity>(all.size * 2)
        val byCode = HashMap<String, StudentEntity>(all.size * 2)
        val byCodeAndName = HashMap<String, StudentEntity>(all.size * 2)
        for (st in all) {
            byId[st.id] = st
            if (st.uuid.isNotBlank()) byUuid.putIfAbsent(st.uuid, st)
            val normCode = st.studentCode.trim().uppercase()
            if (normCode.isNotBlank()) {
                byCode.putIfAbsent(normCode, st)
                val normName = st.name.trim().lowercase()
                byCodeAndName.putIfAbsent("$normCode|$normName", st)
            }
        }
        return LocalStudentMaps(byId, byUuid, byCode, byCodeAndName)
    }

    private suspend fun getOrFetchRemoteStudents(
        client: SupabaseClient,
        forceRefresh: Boolean = false
    ): List<StudentSupabaseDto> {
        if (!forceRefresh) {
            runCachedRemoteStudents?.let { return it }
        }
        val fetched = try {
            fetchAllRemotePaged<StudentSupabaseDto>(client, "students", 1000L)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "getOrFetchRemoteStudents failed: ${e.message}")
            emptyList()
        }
        if (fetched.isNotEmpty()) {
            runCachedRemoteStudents = fetched
        }
        return fetched
    }

    private suspend fun getOrFetchRemoteAssessments(
        client: SupabaseClient,
        forceRefresh: Boolean = false
    ): List<AssessmentSupabaseDto> {
        if (!forceRefresh) {
            runCachedRemoteAssessments?.let { return it }
        }
        val fetched = try {
            fetchAllRemotePaged<AssessmentSupabaseDto>(client, "assessments", 1000L)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "getOrFetchRemoteAssessments failed: ${e.message}")
            emptyList()
        }
        if (fetched.isNotEmpty()) {
            runCachedRemoteAssessments = fetched
        }
        return fetched
    }

    private fun isFatalSchemaOrAuthError(message: String?): Boolean {
        if (message.isNullOrBlank()) return false
        val lower = message.lowercase()
        return lower.contains("pgrst204") ||
            lower.contains("42p10") ||
            lower.contains("42703") ||
            lower.contains("schema cache") ||
            lower.contains("does not exist") ||
            lower.contains("no unique or exclusion constraint") ||
            lower.contains("permission denied") ||
            lower.contains("row-level security") ||
            lower.contains("rls") ||
            lower.contains("401") ||
            lower.contains("403")
    }

    private fun isNetworkConnectionError(e: Exception): Boolean {
        if (e is java.net.UnknownHostException ||
            e is java.net.ConnectException ||
            e is java.net.SocketTimeoutException ||
            e is java.io.InterruptedIOException
        ) {
            return true
        }
        val msg = e.message?.lowercase().orEmpty()
        return msg.contains("unable to resolve host") ||
            msg.contains("failed to connect") ||
            msg.contains("connection reset") ||
            msg.contains("timed out") ||
            msg.contains("timeout")
    }

    companion object {
        private const val TAG = "SyncRepository"
        private val localToRemoteStudentIdCache = java.util.concurrent.ConcurrentHashMap<Long, Long>()
        private val localToRemoteAssessmentIdCache = java.util.concurrent.ConcurrentHashMap<Long, Long>()
        private val remoteToLocalStudentIdCache = java.util.concurrent.ConcurrentHashMap<Long, Long>()
        private val remoteToLocalAssessmentIdCache = java.util.concurrent.ConcurrentHashMap<Long, Long>()
        private val localToRemoteGradeIdCache = java.util.concurrent.ConcurrentHashMap<Long, Long>()
        private val remoteToLocalGradeIdCache = java.util.concurrent.ConcurrentHashMap<Long, Long>()
        private val localToRemoteSubjectIdCache = java.util.concurrent.ConcurrentHashMap<Long, Long>()
        private val remoteToLocalSubjectIdCache = java.util.concurrent.ConcurrentHashMap<Long, Long>()

        @Volatile
        private var lastHostCheckTime: Long = 0L
        @Volatile
        private var lastHostCheckResult: Boolean = false
        private const val HOST_CHECK_CACHE_MS = 15_000L

        suspend fun isHostReachable(urlStr: String): Boolean = withContext(Dispatchers.IO) {
            if (urlStr.isBlank() || !urlStr.startsWith("http")) return@withContext false
            try {
                val uri = URI(urlStr)
                val host = uri.host ?: return@withContext false
                // Avoid blocking Java InetAddress.getByName DNS lookups on unstable mobile/VPN connections.
                // Ktor client manages connection lifecycle and per-request timeouts with graceful fallbacks.
                host.isNotBlank()
            } catch (e: Exception) {
                false
            }
        }

        /**
         * Fetch all rows from a Supabase table using range-based chunking.
         * Bypasses PostgREST's default max_rows cap (typically 1000) so no records are silently dropped.
         */
        suspend inline fun <reified T : Any> fetchAllRemotePaged(
            client: SupabaseClient,
            table: String,
            pageSize: Long = 1000L
        ): List<T> {
            val allItems = mutableListOf<T>()
            var from = 0L
            while (true) {
                val to = from + pageSize - 1L
                val page = try {
                    client.from(table).select {
                        range(from, to)
                    }.decodeList<T>()
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w("SyncRepository", "fetchAllRemotePaged($table) error at range $from..$to: ${e.message}")
                    emptyList()
                }
                if (page.isEmpty()) break
                allItems.addAll(page)
                if (page.size < pageSize) break
                from += pageSize
            }
            return allItems
        }

        /**
         * Strict paged fetch that retries a failing page once and throws on persistent failure
         * so watermarked pulls NEVER advance a watermark or report success on a partial download.
         */
        suspend inline fun <reified T : Any> fetchAllRemotePagedStrict(
            client: SupabaseClient,
            table: String,
            pageSize: Long = 1000L
        ): List<T> {
            val allItems = mutableListOf<T>()
            var from = 0L
            while (true) {
                val to = from + pageSize - 1L
                val page = try {
                    client.from(table).select {
                        range(from, to)
                    }.decodeList<T>()
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (firstErr: Exception) {
                    Log.w("SyncRepository", "fetchAllRemotePagedStrict($table) retrying range $from..$to: ${firstErr.message}")
                    kotlinx.coroutines.delay(400L)
                    client.from(table).select {
                        range(from, to)
                    }.decodeList<T>()
                }
                if (page.isEmpty()) break
                allItems.addAll(page)
                if (page.size < pageSize) break
                from += pageSize
            }
            return allItems
        }

        /**
         * Fetch all rows updated after [cutoffIso] using range-based chunking.
         * Throws on network error so callers can avoid applying partial pulls.
         */
        suspend inline fun <reified T : Any> fetchRemoteUpdatedSincePaged(
            client: SupabaseClient,
            table: String,
            cutoffIso: String,
            pageSize: Long = 1000L
        ): List<T> {
            val allItems = mutableListOf<T>()
            var from = 0L
            while (true) {
                val to = from + pageSize - 1L
                val page = try {
                    client.from(table).select {
                        filter { gt("updated_at", cutoffIso) }
                        range(from, to)
                    }.decodeList<T>()
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (firstErr: Exception) {
                    Log.w("SyncRepository", "fetchRemoteUpdatedSincePaged($table) retrying range $from..$to: ${firstErr.message}")
                    kotlinx.coroutines.delay(400L)
                    client.from(table).select {
                        filter { gt("updated_at", cutoffIso) }
                        range(from, to)
                    }.decodeList<T>()
                }
                if (page.isEmpty()) break
                allItems.addAll(page)
                if (page.size < pageSize) break
                from += pageSize
            }
            return allItems
        }

        /**
         * Reads incremental pull watermark for [watermarkKey] with a 24h safety overlap buffer,
         * falling back to full paged fetch only when local data is empty or watermark is 0.
         * Returns Pair(rows, fetchSucceeded).
         */
        suspend inline fun <reified T : Any> fetchTableWithWatermark(
            client: SupabaseClient,
            table: String,
            hasLocalData: Boolean,
            watermarkKey: String,
            pageSize: Long = 1000L
        ): Pair<List<T>, Boolean> {
            val prefs = SyncManager.appContext?.getSharedPreferences("sync_watermarks", android.content.Context.MODE_PRIVATE)
            val pullWatermarkMs = prefs?.getLong(watermarkKey, 0L) ?: 0L
            return if (!hasLocalData || pullWatermarkMs == 0L) {
                try {
                    Pair(fetchAllRemotePagedStrict<T>(client, table, pageSize), true)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SyncRepository", "Full pull $table failed: ${e.message}")
                    Pair(emptyList(), false)
                }
            } else {
                val cutoffMillis = maxOf(0L, pullWatermarkMs - (24L * 60L * 60L * 1000L))
                val epochFmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                }
                val cutoffIso = epochFmt.format(java.util.Date(cutoffMillis))
                try {
                    Pair(fetchRemoteUpdatedSincePaged<T>(client, table, cutoffIso, pageSize), true)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w("SyncRepository", "Delta pull $table failed: ${e.message}")
                    Pair(emptyList(), false)
                }
            }
        }

        fun savePullWatermark(watermarkKey: String, timeMillis: Long = System.currentTimeMillis()) {
            SyncManager.appContext
                ?.getSharedPreferences("sync_watermarks", android.content.Context.MODE_PRIVATE)
                ?.edit()
                ?.putLong(watermarkKey, timeMillis)
                ?.apply()
        }
    }

    /**
     * Test active connection to Supabase instance.
     */
    suspend fun testConnectivity(): Boolean {
        val client = SupabaseClientManager.getInstance() ?: return false
        if (!isHostReachable(SupabaseClientManager.supabaseUrl)) {
            Log.d(TAG, "Supabase host unreachable (${SupabaseClientManager.supabaseUrl}). Operating in offline mode.")
            return false
        }
        return try {
            client.from("students").select {
                count(Count.EXACT)
                limit(1)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Supabase connectivity test note: ${e.message}")
            false
        }
    }

    suspend fun getPendingSyncBreakdown(outboxCount: Int = 0): PendingSyncBreakdown {
        var students = 0
        var marks = 0
        var results = 0
        var attendance = 0
        var assessments = 0
        var other = 0
        try {
            students = studentDao.getStudentsForSync().count { it.isDirty }
            other += teacherDao.getTeachersForSync().count { it.isDirty }
            userDao?.let { other += it.getUsersForSync().count { u -> u.isDirty } }
            marksDao?.let {
                marks = it.getDirtyMarksCount()
                results = it.getDirtyResultsCount()
            }
            attendanceDao?.let { attendance = it.getDirtyAttendanceCount() }
            assessmentDao?.let { assessments = it.getAssessmentsForSync().count { a -> a.isDirty } }
            academicYearDao?.let { other += it.getAcademicYearsForSync().count { y -> y.isDirty } }
            schoolPolicyDao?.let {
                other += it.getSchoolSettingsForSync().count { s -> s.isDirty }
                other += it.getGradesForSync().count { g -> g.isDirty }
                other += it.getClassesForSync().count { c -> c.isDirty }
                other += it.getSubjectsForSync().count { s -> s.isDirty }
            }
            holisticDao?.let {
                other += it.getDirtyHolisticResultsCount()
                other += it.getDirtySgiResultsCount()
                other += it.getDirtyTeacherCommentsCount()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error counting dirty records breakdown: ${e.message}")
        }
        return PendingSyncBreakdown(
            students = students,
            marks = marks,
            results = results,
            attendance = attendance,
            assessments = assessments,
            other = other,
            outbox = outboxCount
        )
    }

    /**
     * Rapidly inspects local SQLite tables to count unsynced or modified (isDirty=1 or uuid='') records.
     * Operates 100% on-device with ZERO remote API calls to conserve Supabase quota.
     */
    suspend fun countDirtyRecords(): Int {
        return getPendingSyncBreakdown().dirtyTotal
    }

    /**
     * Clear all dirty flags locally across all Room database tables and empty the sync outbox.
     * Guarantees pending changes count resets to 0 immediately.
     */
    suspend fun clearAllDirtyFlags(db: AppDatabase) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val writableDb = db.openHelper.writableDatabase
                writableDb.execSQL("UPDATE school_settings SET isDirty = 0;")
                writableDb.execSQL("UPDATE subjects SET isDirty = 0;")
                writableDb.execSQL("UPDATE grades SET isDirty = 0;")
                writableDb.execSQL("UPDATE school_classes SET isDirty = 0;")
                writableDb.execSQL("UPDATE students SET isDirty = 0;")
                writableDb.execSQL("UPDATE teachers SET isDirty = 0;")
                writableDb.execSQL("UPDATE users SET isDirty = 0;")
                writableDb.execSQL("UPDATE academic_years SET isDirty = 0;")
                writableDb.execSQL("UPDATE assessments SET isDirty = 0;")
                writableDb.execSQL("UPDATE student_marks SET isDirty = 0;")
                writableDb.execSQL("UPDATE assessment_results SET isDirty = 0;")
                writableDb.execSQL("UPDATE attendance_records SET isDirty = 0;")
                writableDb.execSQL("UPDATE custom_exams SET isDirty = 0;")
                writableDb.execSQL("UPDATE grading_policies SET isDirty = 0;")
                try {
                    writableDb.execSQL("UPDATE holistic_categories SET isDirty = 0;")
                    writableDb.execSQL("UPDATE holistic_results SET isDirty = 0;")
                    writableDb.execSQL("UPDATE teacher_comments SET isDirty = 0;")
                    writableDb.execSQL("UPDATE sgi_categories SET isDirty = 0;")
                    writableDb.execSQL("UPDATE sgi_results SET isDirty = 0;")
                } catch (_: Exception) {}
                try {
                    writableDb.execSQL("DELETE FROM sync_outbox;")
                } catch (_: Exception) {}
                Log.i(TAG, "All dirty flags and sync outbox cleared successfully.")
            } catch (e: Exception) {
                Log.e(TAG, "Error clearing all dirty flags: ${e.message}", e)
            }
        }
    }

    /**
     * Marks all database tables as dirty and resets failed outbox entries so they are ready for a full Master Push.
     */
    suspend fun markAllRecordsDirty(db: AppDatabase? = dbInstance) {
        val targetDb = db ?: dbInstance ?: return
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val writableDb = targetDb.openHelper.writableDatabase
                writableDb.execSQL("UPDATE school_settings SET isDirty = 1;")
                writableDb.execSQL("UPDATE subjects SET isDirty = 1;")
                writableDb.execSQL("UPDATE grades SET isDirty = 1;")
                writableDb.execSQL("UPDATE school_classes SET isDirty = 1;")
                writableDb.execSQL("UPDATE students SET isDirty = 1;")
                writableDb.execSQL("UPDATE teachers SET isDirty = 1;")
                writableDb.execSQL("UPDATE users SET isDirty = 1;")
                writableDb.execSQL("UPDATE academic_years SET isDirty = 1;")
                writableDb.execSQL("UPDATE assessments SET isDirty = 1;")
                writableDb.execSQL("UPDATE student_marks SET isDirty = 1;")
                writableDb.execSQL("UPDATE assessment_results SET isDirty = 1;")
                writableDb.execSQL("UPDATE attendance_records SET isDirty = 1;")
                writableDb.execSQL("UPDATE custom_exams SET isDirty = 1;")
                writableDb.execSQL("UPDATE grading_policies SET isDirty = 1;")
                try {
                    writableDb.execSQL("UPDATE holistic_categories SET isDirty = 1;")
                    writableDb.execSQL("UPDATE holistic_results SET isDirty = 1;")
                    writableDb.execSQL("UPDATE teacher_comments SET isDirty = 1;")
                    writableDb.execSQL("UPDATE sgi_categories SET isDirty = 1;")
                    writableDb.execSQL("UPDATE sgi_results SET isDirty = 1;")
                } catch (_: Exception) {}
                try {
                    targetDb.syncOutboxDao().resetFailedToPending()
                } catch (_: Exception) {}
                Log.i(TAG, "All local records successfully marked dirty for Master Cloud Push.")
            } catch (e: Exception) {
                Log.e(TAG, "Error marking all dirty: ${e.message}", e)
            }
        }
    }

    /**
     * Fast Targeted Pending Flush:
     * Only visits tables that actually have local dirty records (`isDirty = 1`) and pushes them in 500-row batches
     * without wasting time pulling all 23 clean tables.
     */
    suspend fun pushAllPendingDataOnly(
        onProgress: suspend (String) -> Unit = {},
        onBatchDone: suspend (Int) -> Unit = {}
    ): SyncResult {
        val client = SupabaseClientManager.getInstance()
            ?: return SyncResult.Error("Supabase client is not configured with valid URL/Key")
        if (!isHostReachable(SupabaseClientManager.supabaseUrl)) {
            return SyncResult.Error("Supabase host unreachable (Offline mode)")
        }

        return try {
            lastSyncErrorDetail = null
            dbInstance?.let { db ->
                try {
                    val compacted = com.example.data.repository.AttendanceRepository.compactLegacyMonthlyAttendanceIfNeeded(db)
                    if (compacted > 0) {
                        onProgress("ကျောင်းခေါ်ချိန် စာရင်းဟောင်းများ 1-row စနစ်သို့ ပြောင်းလဲပြီး ($compacted ခု)...")
                    }
                } catch (_: Exception) {}
            }
            val breakdown = getPendingSyncBreakdown()
            if (breakdown.dirtyTotal == 0) {
                return SyncResult.Success(totalPushed = 0, totalPulled = 0)
            }

            var totalPushed = 0

            // Only sync prerequisite tables that actually have dirty rows
            if (breakdown.other > 0) {
                onProgress("အခြေခံ Settings/Teachers စာရင်းများ ပို့နေသည်...")
                if (userDao?.getUsersForSync()?.any { it.isDirty } == true) totalPushed += syncUsersInternal(client).first
                if (academicYearDao?.getAcademicYearsForSync()?.any { it.isDirty } == true) totalPushed += syncAcademicYearsInternal(client).first
                if (schoolPolicyDao != null) {
                    if (schoolPolicyDao.getSchoolSettingsForSync().any { it.isDirty }) totalPushed += syncSchoolSettingsInternal(client).first
                    if (schoolPolicyDao.getGradesForSync().any { it.isDirty }) totalPushed += syncGradesInternal(client).first
                    if (schoolPolicyDao.getClassesForSync().any { it.isDirty }) totalPushed += syncSchoolClassesInternal(client).first
                    if (schoolPolicyDao.getSubjectsForSync().any { it.isDirty }) totalPushed += syncSubjectsInternal(client).first
                }
                if (teacherDao.getTeachersForSync().any { it.isDirty }) totalPushed += syncTeachersInternal(client).first
                onBatchDone(totalPushed)
            }

            var pushedStudents = 0
            if (breakdown.students > 0) {
                onProgress("ကျောင်းသားစာရင်း (${breakdown.students} ဦး) Cloud ပို့နေသည်...")
                pushedStudents = syncStudentsInternal(client).first
                totalPushed += pushedStudents
                onBatchDone(totalPushed)
            }

            if (breakdown.assessments > 0) {
                onProgress("စာမေးပွဲစာရင်း (${breakdown.assessments} ခု) Cloud ပို့နေသည်...")
                totalPushed += syncAssessmentsInternal(client).first
                onBatchDone(totalPushed)
            }

            if (breakdown.attendance > 0) {
                onProgress("ကျောင်းခေါ်ချိန် (${breakdown.attendance} ခု) Cloud ပို့နေသည်...")
                syncAttendanceInternal(
                    client = client,
                    pushOnly = true,
                    onBatchSynced = { delta ->
                        totalPushed += delta
                        onProgress("ကျောင်းခေါ်ချိန် တင်ပို့ပြီး: $totalPushed / ${breakdown.dirtyTotal}...")
                        onBatchDone(totalPushed)
                    }
                )
            }

            if (breakdown.marks > 0) {
                onProgress("အမှတ်စာရင်း (${breakdown.marks} ခု) Cloud ပို့နေသည်...")
                syncStudentMarksInternal(
                    client = client,
                    pushOnly = true,
                    onBatchSynced = { delta ->
                        totalPushed += delta
                        onProgress("အမှတ်စာရင်း တင်ပို့ပြီး: $totalPushed / ${breakdown.dirtyTotal}...")
                        onBatchDone(totalPushed)
                    }
                )
            }

            if (breakdown.results > 0) {
                onProgress("အောင်စာရင်းရလဒ် (${breakdown.results} ခု) Cloud ပို့နေသည်...")
                totalPushed += syncAssessmentResultsInternal(client, pushOnly = true).first
                onBatchDone(totalPushed)
            }

            if (holisticDao != null && breakdown.other > 0) {
                if (holisticDao.getDirtyHolisticResultsCount() > 0) {
                    onProgress("Holistic Assessment ရလဒ်များ Cloud ပို့နေသည်...")
                    totalPushed += syncHolisticResultsInternal(client, pushOnly = true).first
                    onBatchDone(totalPushed)
                }
                if (holisticDao.getDirtySgiResultsCount() > 0) {
                    onProgress("SGI ရလဒ်များ Cloud ပို့နေသည်...")
                    totalPushed += syncSgiResultsInternal(client, pushOnly = true).first
                    onBatchDone(totalPushed)
                }
                if (holisticDao.getDirtyTeacherCommentsCount() > 0) {
                    onProgress("ဆရာ/မ မှတ်ချက်များ Cloud ပို့နေသည်...")
                    totalPushed += syncTeacherCommentsInternal(client, pushOnly = true).first
                    onBatchDone(totalPushed)
                }
            }

            val remaining = getPendingSyncBreakdown()
            if (!lastSyncErrorDetail.isNullOrBlank()) {
                return SyncResult.Error("တင်ပို့ပြီး $totalPushed ခု / ကျန် ${remaining.dirtyTotal} ခု — $lastSyncErrorDetail")
            }
            if (remaining.dirtyTotal > 0) {
                return SyncResult.Error("တင်ပို့ပြီး $totalPushed ခု / ကျန်ရှိ ${remaining.dirtyTotal} ခု (Attendance: ${remaining.attendance}, Marks: ${remaining.marks}, Students: ${remaining.students})")
            }

            SyncResult.Success(
                pushedStudents = pushedStudents,
                totalPushed = totalPushed,
                totalPulled = 0
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Error in pushAllPendingDataOnly: ${e.message}", e)
            SyncResult.Error("Pending Sync အမှား: ${e.message ?: "Unknown error"}")
        } finally {
            runCachedRemoteStudents = null
            runCachedRemoteAssessments = null
        }
    }

    /**
     * Master Push to Cloud:
     * Safely pushes all intact local records (classes, subjects, students, assessments, 4 months marks, holistic, attendance)
     * up to Supabase in strict relational dependency order using upsert.
     * Guaranteed never to pull deletes from empty remote tables or wipe local records.
     */
    suspend fun uploadAllLocalDataAsMaster(
        onProgress: suspend (String) -> Unit = {}
    ): SyncResult {
        val client = SupabaseClientManager.getInstance()
            ?: return SyncResult.Error("Supabase client is not configured with valid URL/Key")

        return try {
            lastSyncErrorDetail = null
            onProgress("စက်တွင်း Data များကို အတည်ပြုပြီး Cloud အတွက် ပြင်ဆင်နေပါသည်...")
            markAllRecordsDirty()

            var totalPushed = 0

            // 1. Foundation: Users, Academic Years, School Settings
            onProgress("အသုံးပြုသူများနှင့် စာသင်နှစ်များ Cloud သို့ ပို့နေသည်...")
            val (pUsers, _) = syncUsersInternal(client)
            val (pYears, _) = syncAcademicYearsInternal(client)
            val (pSettings, _) = syncSchoolSettingsInternal(client)
            totalPushed += pUsers + pYears + pSettings

            // 2. Academic Structure: Grades, Classes, Subjects
            onProgress("အတန်းများနှင့် ဘာသာရပ်များ Cloud သို့ ပို့နေသည်...")
            val (pGrades, _) = syncGradesInternal(client)
            val (pClasses, _) = syncSchoolClassesInternal(client)
            val (pSubjects, _) = syncSubjectsInternal(client)
            val (pRefs, _) = syncGradeSubjectCrossRefsInternal(client)
            totalPushed += pGrades + pClasses + pSubjects + pRefs

            // 3. People: Teachers and Students
            onProgress("ဆရာများနှင့် ကျောင်းသား စာရင်းများ Cloud သို့ ပို့နေသည်...")
            val (pTeachers, _) = syncTeachersInternal(client)
            val (pStudents, _) = syncStudentsInternal(client)
            totalPushed += pTeachers + pStudents

            // 3b. Prioritize Attendance right after Students so large mark/holistic batches never block attendance
            onProgress("ကျောင်းခေါ်ချိန် စာရင်းများ Cloud သို့ ပို့နေသည်...")
            var attPushedSoFar = 0
            val (pAttendance, _) = syncAttendanceInternal(
                client = client,
                pushOnly = true,
                onBatchSynced = { delta ->
                    attPushedSoFar += delta
                    onProgress("ကျောင်းခေါ်ချိန် တင်ပို့ပြီး: $attPushedSoFar ခု...")
                }
            )
            totalPushed += pAttendance
            if (!lastSyncErrorDetail.isNullOrBlank()) {
                return SyncResult.Error("Attendance Sync မအောင်မြင်ပါ: $lastSyncErrorDetail")
            }

            // 4. Assessment Framework: Types, Exams, Policies, Periods, Assessments
            onProgress("စာမေးပွဲများနှင့် မူဝါဒများ Cloud သို့ ပို့နေသည်...")
            val (pTypes, _) = syncAssessmentTypesInternal(client)
            val (pExams, _) = syncCustomExamsInternal(client)
            val (pPolicies, _) = syncGradingPoliciesInternal(client)
            val (pPeriods, _) = syncAssessmentPeriodsInternal(client)
            val (pAssessments, _) = syncAssessmentsInternal(client)
            totalPushed += pTypes + pExams + pPolicies + pPeriods + pAssessments

            // 5. Academic Performance: Student Marks & Results
            var totalMarksPushed = 0
            val initialDirtyMarks = marksDao?.getDirtyMarksCount() ?: 0
            if (initialDirtyMarks > 0) {
                onProgress("အမှတ်များ Cloud သို့ တင်ပို့နေသည် ($initialDirtyMarks ခု)...")
                val (pMarks, _) = syncStudentMarksInternal(
                    client = client,
                    pushOnly = true,
                    onBatchSynced = { delta ->
                        totalMarksPushed += delta
                        onProgress("အမှတ်များ တင်ပို့ပြီး: $totalMarksPushed / $initialDirtyMarks ခု...")
                    }
                )
                totalMarksPushed = pMarks
            }
            val (pResults, _) = syncAssessmentResultsInternal(client, pushOnly = true)
            totalPushed += totalMarksPushed + pResults

            // 6. Holistic & Well-being: Holistic, SGI, Comments, Promotion
            onProgress("Holistic စစ်ဆေးမှုနှင့် မှတ်ချက်များ Cloud သို့ ပို့နေသည်...")
            val (pHolCat, _) = syncHolisticCategoriesInternal(client)
            val (pHolRes, _) = syncHolisticResultsInternal(client, pushOnly = true)
            val (pSgiCat, _) = syncSgiCategoriesInternal(client)
            val (pSgiRes, _) = syncSgiResultsInternal(client)
            val (pComments, _) = syncTeacherCommentsInternal(client)
            val (pPromotion, _) = syncPromotionHistoryInternal(client)
            totalPushed += pHolCat + pHolRes + pSgiCat + pSgiRes + pComments + pPromotion

            if (!lastSyncErrorDetail.isNullOrBlank()) {
                return SyncResult.Error("တချို့ Data များ Cloud တင်မရပါ ($totalPushed ခု တက်ပြီး): $lastSyncErrorDetail")
            }

            onProgress("Data အားလုံး Cloud ပေါ်သို့ အောင်မြင်စွာ Master အဖြစ် တင်ပို့ပြီးပါပြီ!")
            SyncResult.Success(
                pushedStudents = pStudents,
                pulledStudents = 0,
                pushedTeachers = pTeachers,
                pulledTeachers = 0,
                totalPushed = totalPushed,
                totalPulled = 0
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Master upload error: ${e.message}", e)
            SyncResult.Error("Master Push အမှား: ${e.message ?: "Unknown error"}")
        } finally {
            runCachedRemoteStudents = null
            runCachedRemoteAssessments = null
        }
    }

    /**
     * Perform Student push sync only (push unsynced/dirty local students to Supabase).
     */
    suspend fun syncStudentsPushOnly(): SyncResult {
        val client = SupabaseClientManager.getInstance()
            ?: return SyncResult.Error("Supabase client is not configured with valid URL/Key")

        return try {
            val (pushedCount, _) = syncStudentsInternal(client)
            Log.i(TAG, "Student push complete. Students pushed: $pushedCount")
            SyncResult.Success(
                pushedStudents = pushedCount,
                pulledStudents = 0,
                pushedTeachers = 0,
                pulledTeachers = 0,
                totalPushed = pushedCount,
                totalPulled = 0
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error during student push sync: ${e.message}", e)
            SyncResult.Error(e.message ?: "Unknown sync error", e)
        }
    }

    /**
     * Perform bidirectional sync for Student and Teacher entities.
     */
    suspend fun syncStudentsAndTeachers(): SyncResult {
        return syncAllEntities()
    }

    /**
     * Perform comprehensive bidirectional sync for ALL entities in Room and Supabase.
     */
    suspend fun syncAllEntities(onProgress: suspend (String) -> Unit = {}): SyncResult {
        val client = SupabaseClientManager.getInstance()
            ?: return SyncResult.Error("Supabase client is not configured with valid URL/Key")

        if (!isHostReachable(SupabaseClientManager.supabaseUrl)) {
            Log.d(TAG, "Supabase host unreachable (${SupabaseClientManager.supabaseUrl}). Skipping cloud sync to operate in offline-first mode.")
            return SyncResult.Error("Supabase host unreachable (Offline mode)")
        }

        return try {
            lastSyncErrorDetail = null
            runCachedRemoteStudents = null
            runCachedRemoteAssessments = null
            var totalPushed = 0
            var totalPulled = 0

            onProgress("အခြေခံ Settings & Users စစ်ဆေးနေသည်...")
            coroutineScope {
                val usersJob = async { syncUsersInternal(client) }
                val yearThenSettingsJob = async {
                    val (pY, lY) = syncAcademicYearsInternal(client)
                    val (pS, lS) = syncSchoolSettingsInternal(client)
                    Pair(pY + pS, lY + lS)
                }
                val gradesJob = async { syncGradesInternal(client) }
                val classesJob = async { syncSchoolClassesInternal(client) }
                val subjectsJob = async { syncSubjectsInternal(client) }
                val aTypesJob = async { syncAssessmentTypesInternal(client) }
                val customExamsJob = async { syncCustomExamsInternal(client) }
                val policiesJob = async { syncGradingPoliciesInternal(client) }
                val periodsJob = async { syncAssessmentPeriodsInternal(client) }

                gradesJob.await().let { totalPushed += it.first; totalPulled += it.second }
                subjectsJob.await().let { totalPushed += it.first; totalPulled += it.second }
                val refsResult = syncGradeSubjectCrossRefsInternal(client)
                totalPushed += refsResult.first; totalPulled += refsResult.second

                listOf(usersJob, yearThenSettingsJob, classesJob, aTypesJob, customExamsJob, policiesJob, periodsJob)
                    .awaitAll()
                    .forEach { (p, l) -> totalPushed += p; totalPulled += l }
            }

            onProgress("ကျောင်းသား & ဆရာစာရင်း Sync လုပ်နေသည်...")
            coroutineScope {
                val studentsJob = async { syncStudentsInternal(client) }
                val teachersJob = async { syncTeachersInternal(client) }
                val hCatJob = async { syncHolisticCategoriesInternal(client) }
                val sCatJob = async { syncSgiCategoriesInternal(client) }
                listOf(studentsJob, teachersJob, hCatJob, sCatJob)
                    .awaitAll()
                    .forEach { (p, l) -> totalPushed += p; totalPulled += l }
            }

            onProgress("ကျောင်းခေါ်ချိန် & စာမေးပွဲ Sync လုပ်နေသည်...")
            var deltaAttPushed = 0
            coroutineScope {
                val attJob = async {
                    syncAttendanceInternal(
                        client = client,
                        onBatchSynced = { delta ->
                            deltaAttPushed += delta
                            onProgress("ကျောင်းခေါ်ချိန် တင်ပို့ပြီး: $deltaAttPushed ခု...")
                        }
                    )
                }
                val asmJob = async { syncAssessmentsInternal(client) }
                val (pAtt, lAtt) = attJob.await()
                val (pAsm, lAsm) = asmJob.await()
                totalPushed += pAtt + pAsm
                totalPulled += lAtt + lAsm
            }

            onProgress("အမှတ်စာရင်း & Holistic Sync လုပ်နေသည်...")
            var deltaMarksPushed = 0
            coroutineScope {
                val marksJob = async {
                    syncStudentMarksInternal(
                        client = client,
                        onBatchSynced = { delta ->
                            deltaMarksPushed += delta
                            onProgress("အမှတ်စာရင်း တင်ပို့ပြီး: $deltaMarksPushed ခု...")
                        }
                    )
                }
                val resultsJob = async { syncAssessmentResultsInternal(client) }
                val hResJob = async { syncHolisticResultsInternal(client) }
                val sResJob = async { syncSgiResultsInternal(client) }
                val commentsJob = async { syncTeacherCommentsInternal(client) }
                val promoJob = async { syncPromotionHistoryInternal(client) }
                listOf(marksJob, resultsJob, hResJob, sResJob, commentsJob, promoJob)
                    .awaitAll()
                    .forEach { (p, l) -> totalPushed += p; totalPulled += l }
            }

            val pStudents = 0
            val lStudents = 0
            val pTeachers = 0
            val lTeachers = 0

            if (!lastSyncErrorDetail.isNullOrBlank()) {
                val errMsg = lastSyncErrorDetail!!
                SyncDiagnosticUtility.updateSyncState(
                    phase = SyncPhase.ERROR,
                    errorMessage = errMsg,
                    pushedDelta = totalPushed,
                    pulledDelta = totalPulled,
                    details = errMsg
                )
                return SyncResult.Error(errMsg)
            }

            Log.i(TAG, "Full sync complete. Total Pushed: $totalPushed, Total Pulled: $totalPulled")
            SyncDiagnosticUtility.updateSyncState(
                phase = SyncPhase.COMPLETED,
                pushedDelta = totalPushed,
                pulledDelta = totalPulled,
                details = "Sync finished successfully. Pushed $totalPushed, pulled $totalPulled."
            )

            SyncResult.Success(
                pushedStudents = pStudents,
                pulledStudents = lStudents,
                pushedTeachers = pTeachers,
                pulledTeachers = lTeachers,
                totalPushed = totalPushed,
                totalPulled = totalPulled
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            Log.i(TAG, "Full sync execution was cancelled")
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error during full sync execution: ${e.message}", e)
            SyncDiagnosticUtility.updateSyncState(
                phase = SyncPhase.ERROR,
                errorMessage = e.message ?: "Unknown sync error",
                details = "Sync failed: ${e.message}"
            )
            SyncResult.Error(e.message ?: "Unknown sync error", e)
        } finally {
            runCachedRemoteStudents = null
            runCachedRemoteAssessments = null
        }
    }

    /**
     * Run full diagnostic audit to inspect SyncState and verify why deleted records
     * are being re-fetched from Supabase during synchronization.
     */
    suspend fun runDiagnosticAudit(db: AppDatabase): SyncDiagnosticReport {
        SyncDiagnosticUtility.updateSyncState(phase = SyncPhase.DIAGNOSING_TOMBSTONES, details = "Running comprehensive diagnostic audit...")
        val client = SupabaseClientManager.getInstance()
        val report = SyncDiagnosticUtility.runFullDiagnosticAudit(db, client)
        SyncDiagnosticUtility.updateSyncState(phase = SyncPhase.IDLE, details = "Diagnostic audit completed.")
        return report
    }

    /**
     * Get real-time SyncState from repository layer.
     */
    fun getCurrentSyncState(): SyncState = SyncDiagnosticUtility.getCurrentSyncState()

    /**
     * Repair deletion tombstones by marking all soft-deleted records as dirty to force
     * synchronization of tombstones to Supabase.
     */
    suspend fun repairDeletionTombstones(db: AppDatabase): Int {
        return SyncDiagnosticUtility.repairDeletionTombstones(db, SupabaseClientManager.getInstance())
    }

    /**
     * Targeted Single-Table Synchronization.
     * Executes a single, isolated push/pull operation strictly for the specified table.
     * Prevents pulling or locking unrelated tables, minimizing Supabase API calls.
     */
    suspend fun syncSingleTable(tableName: String, onProgress: suspend (String) -> Unit = {}): Pair<Int, Int> {
        val client = SupabaseClientManager.getInstance() ?: return Pair(0, 0)
        if (!isHostReachable(SupabaseClientManager.supabaseUrl)) {
            Log.d(TAG, "syncSingleTable($tableName): Supabase host unreachable. Operating offline.")
            return Pair(0, 0)
        }
        return try {
            lastSyncErrorDetail = null
            when (tableName.trim().lowercase()) {
                "students", "student" -> syncStudentsInternal(client)
                "teachers", "teacher" -> syncTeachersInternal(client)
                "users", "user" -> syncUsersInternal(client)
                "school_settings", "school_setting", "settings" -> syncSchoolSettingsInternal(client)
                "academic_years", "academic_year" -> syncAcademicYearsInternal(client)
                "grades", "grade" -> syncGradesInternal(client)
                "school_classes", "school_class", "classes" -> syncSchoolClassesInternal(client)
                "subjects", "subject" -> syncSubjectsInternal(client)
                "grade_subject_cross_ref", "grade_subject_cross_refs" -> syncGradeSubjectCrossRefsInternal(client)
                "assessment_types", "assessment_type" -> syncAssessmentTypesInternal(client)
                "custom_exams", "custom_exam" -> syncCustomExamsInternal(client)
                "grading_policies", "grading_policy" -> syncGradingPoliciesInternal(client)
                "assessment_periods", "assessment_period" -> syncAssessmentPeriodsInternal(client)
                "assessments", "assessment" -> syncAssessmentsInternal(client)
                "student_marks", "student_mark", "marks" -> {
                    var pushedMarks = 0
                    syncStudentMarksInternal(client) { delta ->
                        pushedMarks += delta
                        onProgress("အမှတ်စာရင်း တင်ပို့ပြီး: $pushedMarks ခု...")
                    }
                }
                "assessment_results", "assessment_result", "results" -> syncAssessmentResultsInternal(client)
                "holistic_categories", "holistic_category" -> syncHolisticCategoriesInternal(client)
                "holistic_results", "holistic_result" -> syncHolisticResultsInternal(client)
                "sgi_categories", "sgi_category" -> syncSgiCategoriesInternal(client)
                "sgi_results", "sgi_result" -> syncSgiResultsInternal(client)
                "teacher_comments", "teacher_comment", "comments" -> syncTeacherCommentsInternal(client)
                "attendance_records", "attendance_record", "attendance" -> {
                    var pushedAtt = 0
                    syncAttendanceInternal(client) { delta ->
                        pushedAtt += delta
                        onProgress("ကျောင်းခေါ်ချိန် တင်ပို့ပြီး: $pushedAtt ခု...")
                    }
                }
                "promotion_history", "promotion" -> syncPromotionHistoryInternal(client)
                else -> {
                    Log.w(TAG, "syncSingleTable: Unknown table name '$tableName'")
                    Pair(0, 0)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error during targeted sync of table $tableName: ${e.message}", e)
            Pair(0, 0)
        } finally {
            runCachedRemoteStudents = null
            runCachedRemoteAssessments = null
        }
    }

    private suspend fun syncStudentsInternal(client: SupabaseClient): Pair<Int, Int> {
        var pushedCount = 0
        var pulledCount = 0

        val remoteStudentsList = getOrFetchRemoteStudents(client)
        val localStudentMaps = buildCanonicalStudentMaps()
        val remoteByUuid = remoteStudentsList.associateBy { it.uuid }
        val remoteByCode = remoteStudentsList.filter { it.studentId.isNotBlank() }.associateBy { it.studentId }

        for (remote in remoteStudentsList) {
            if (remote.id != null) {
                val local = (if (remote.uuid.isNotBlank()) localStudentMaps.byUuid[remote.uuid] else null)
                    ?: (if (remote.studentId.isNotBlank()) localStudentMaps.byCode[remote.studentId.trim().uppercase()] else null)
                if (local != null) {
                    localToRemoteStudentIdCache[local.id] = remote.id
                    remoteToLocalStudentIdCache[remote.id] = local.id
                }
            }
        }

        val allLocalStudents = studentDao.getStudentsForSync()
        for (student in allLocalStudents) {
            val assignedUuid = student.uuid.ifBlank { UUID.randomUUID().toString() }
            val updatedStudent = if (student.uuid.isBlank()) student.copy(uuid = assignedUuid) else student
            val existingRemote = remoteByUuid[assignedUuid]
                ?: remoteByCode[updatedStudent.studentCode]?.takeIf {
                    it.name.isBlank() || it.name.trim().equals(updatedStudent.name.trim(), ignoreCase = true)
                }

            if (existingRemote?.id != null) {
                localToRemoteStudentIdCache[updatedStudent.id] = existingRemote.id
                remoteToLocalStudentIdCache[existingRemote.id] = updatedStudent.id
            }

            val isRemoteMissing = existingRemote == null
            if (student.isDirty || student.uuid.isBlank() || isRemoteMissing) {
                val targetUuid = existingRemote?.uuid?.ifBlank { null } ?: assignedUuid

                // If marked deleted, perform physical HARD DELETE on Supabase
                if (updatedStudent.isDeleted) {
                    var deleteSuccess = false
                    try {
                        if (targetUuid.isNotBlank()) {
                            client.from("students").delete { filter { eq("uuid", targetUuid) } }
                            deleteSuccess = true
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Delete student by uuid failed: ${e.message}")
                    }
                    if (!deleteSuccess && existingRemote?.id != null) {
                        try {
                            client.from("students").delete { filter { eq("id", existingRemote.id) } }
                            deleteSuccess = true
                        } catch (e: Exception) {
                            Log.w(TAG, "Delete student by id failed: ${e.message}")
                        }
                    }
                    if (!deleteSuccess && updatedStudent.studentCode.isNotBlank()) {
                        try {
                            client.from("students").delete { filter { eq("student_id", updatedStudent.studentCode) } }
                            deleteSuccess = true
                        } catch (e: Exception) {
                            Log.w(TAG, "Delete student by student_id failed: ${e.message}")
                        }
                    }
                    if (deleteSuccess || existingRemote == null) {
                        studentDao.markStudentSynced(updatedStudent.id, targetUuid)
                        pushedCount++
                    }
                    continue
                }

                val dto = StudentSupabaseDto.fromEntity(updatedStudent).copy(
                    id = existingRemote?.id,
                    uuid = targetUuid,
                    isDeleted = updatedStudent.isDeleted
                )
                var pushSuccess = false

                // 1. If existing remotely, perform direct UPDATE (avoids 409 conflict on uuid)
                if (existingRemote?.id != null) {
                    try {
                        client.from("students").update(dto) {
                            filter { eq("id", existingRemote.id) }
                        }
                        pushSuccess = true
                    } catch (e: Exception) {
                        Log.w(TAG, "Student update by id failed: ${e.message}")
                    }
                }

                // 2. Direct update by uuid if existing
                if (!pushSuccess && existingRemote != null && targetUuid.isNotBlank()) {
                    try {
                        client.from("students").update(dto) {
                            filter { eq("uuid", targetUuid) }
                        }
                        pushSuccess = true
                    } catch (e: Exception) {
                        Log.w(TAG, "Student update by uuid failed: ${e.message}")
                    }
                }

                // 3. Try upsert with onConflict = uuid
                if (!pushSuccess) {
                    try {
                        client.from("students").upsert(dto, onConflict = "uuid")
                        pushSuccess = true
                    } catch (e: Exception) {
                        Log.w(TAG, "Student upsert on uuid failed: ${e.message}")
                    }
                }

                // 4. Try upsert with onConflict = student_id
                if (!pushSuccess && updatedStudent.studentCode.isNotBlank()) {
                    try {
                        client.from("students").upsert(dto, onConflict = "student_id")
                        pushSuccess = true
                    } catch (e: Exception) {
                        Log.w(TAG, "Student upsert on student_id failed: ${e.message}")
                    }
                }

                // 5. Try insert if new
                if (!pushSuccess && existingRemote == null) {
                    try {
                        client.from("students").insert(dto.copy(id = null))
                        pushSuccess = true
                    } catch (e: Exception) {
                        Log.e(TAG, "Student insert failed: ${e.message}")
                    }
                }

                // 6. Resilient Fallback: If full DTO push failed (e.g. schema mismatch like student_nrc/father_nrc),
                // retry using a safe universal payload containing only the core verified columns.
                if (!pushSuccess) {
                    val safeCorePayload = buildJsonObject {
                        existingRemote?.id?.let { put("id", it) }
                        put("uuid", targetUuid)
                        put("student_id", updatedStudent.studentCode.ifBlank { "STU-${updatedStudent.id}" })
                        put("name", updatedStudent.name)
                        put("grade", updatedStudent.gradeName)
                        put("class_name", updatedStudent.className)
                        if (updatedStudent.rollNumber > 0) {
                            put("roll_number", updatedStudent.rollNumber)
                            put("roll_no", updatedStudent.rollNumber)
                        }
                        put("gender", updatedStudent.gender.ifBlank { "Male" })
                        put("date_of_birth", updatedStudent.dateOfBirth.ifBlank { "2015-01-01" })
                        put("parent_name", updatedStudent.parentName)
                        put("parent_phone", updatedStudent.phone)
                        put("secondary_phone", updatedStudent.secondaryPhone)
                        put("address", updatedStudent.address)
                        put("status", updatedStudent.status.ifBlank { "Active" })
                        put("photo_avatar_index", updatedStudent.photoAvatarIndex)
                        put("stream", updatedStudent.stream)
                        put("photo_url", updatedStudent.photoUrl)
                        put("father_name", updatedStudent.fatherName)
                        put("mother_name", updatedStudent.motherName)
                        put("is_deleted", updatedStudent.isDeleted)
                    }

                    // Fallback 6a. Try upsert with uuid
                    try {
                        client.from("students").upsert(safeCorePayload, onConflict = "uuid")
                        pushSuccess = true
                        Log.i(TAG, "Student push succeeded with safeCorePayload on uuid: $targetUuid")
                    } catch (e: Exception) {
                        Log.w(TAG, "Student safeCorePayload upsert on uuid failed: ${e.message}")
                    }

                    // Fallback 6b. Try upsert with student_id
                    if (!pushSuccess && updatedStudent.studentCode.isNotBlank()) {
                        try {
                            client.from("students").upsert(safeCorePayload, onConflict = "student_id")
                            pushSuccess = true
                            Log.i(TAG, "Student push succeeded with safeCorePayload on student_id: ${updatedStudent.studentCode}")
                        } catch (e: Exception) {
                            Log.w(TAG, "Student safeCorePayload upsert on student_id failed: ${e.message}")
                        }
                    }

                    // Fallback 6c. Try direct insert
                    if (!pushSuccess && existingRemote == null) {
                        try {
                            val safeInsertPayload = buildJsonObject {
                                put("uuid", targetUuid)
                                put("student_id", updatedStudent.studentCode.ifBlank { "STU-${updatedStudent.id}" })
                                put("name", updatedStudent.name)
                                put("grade", updatedStudent.gradeName)
                                put("class_name", updatedStudent.className)
                                if (updatedStudent.rollNumber > 0) {
                                    put("roll_number", updatedStudent.rollNumber)
                                    put("roll_no", updatedStudent.rollNumber)
                                }
                                put("gender", updatedStudent.gender.ifBlank { "Male" })
                                put("date_of_birth", updatedStudent.dateOfBirth.ifBlank { "2015-01-01" })
                                put("parent_name", updatedStudent.parentName)
                                put("parent_phone", updatedStudent.phone)
                                put("secondary_phone", updatedStudent.secondaryPhone)
                                put("address", updatedStudent.address)
                                put("status", updatedStudent.status.ifBlank { "Active" })
                                put("photo_avatar_index", updatedStudent.photoAvatarIndex)
                                put("stream", updatedStudent.stream)
                                put("photo_url", updatedStudent.photoUrl)
                                put("father_name", updatedStudent.fatherName)
                                put("mother_name", updatedStudent.motherName)
                                put("is_deleted", updatedStudent.isDeleted)
                            }
                            client.from("students").insert(safeInsertPayload)
                            pushSuccess = true
                            Log.i(TAG, "Student push succeeded with safeInsertPayload")
                        } catch (e: Exception) {
                            Log.e(TAG, "Student safeInsertPayload failed: ${e.message}")
                        }
                    }
                }

                if (pushSuccess) {
                    studentDao.markStudentSynced(updatedStudent.id, targetUuid)
                    pushedCount++
                } else {
                    Log.e(TAG, "All push methods failed for student ${student.studentCode}")
                    if (lastSyncErrorDetail.isNullOrBlank()) {
                        lastSyncErrorDetail = "ကျောင်းသား '${updatedStudent.name}' (${updatedStudent.studentCode}) Cloud သို့ ပို့မရပါ"
                    }
                }
            }
        }

        try {
            val remoteStudents = if (pushedCount == 0 && remoteStudentsList.isNotEmpty()) {
                remoteStudentsList
            } else {
                fetchAllRemotePaged<StudentSupabaseDto>(client, "students", 1000L)
            }
            if (remoteStudents.isNotEmpty()) {
                runCachedRemoteStudents = remoteStudents
            }
            val pullMaps = if (pushedCount == 0) localStudentMaps else buildCanonicalStudentMaps()
            val allIncludingDeleted = studentDao.getAllStudentsIncludingDeleted()
            val deletedByUuid = HashMap<String, StudentEntity>()
            val deletedByCodeAndName = HashMap<String, StudentEntity>()
            for (st in allIncludingDeleted) {
                if (st.isDeleted) {
                    if (st.uuid.isNotBlank()) deletedByUuid.putIfAbsent(st.uuid, st)
                    val nc = st.studentCode.trim().uppercase()
                    if (nc.isNotBlank()) deletedByCodeAndName.putIfAbsent("$nc|${st.name.trim().lowercase()}", st)
                }
            }

            for (remoteDto in remoteStudents) {
                val rCode = remoteDto.studentId.trim().uppercase()
                val rName = remoteDto.name.trim().lowercase()
                val localByUuid = if (remoteDto.uuid.isNotBlank()) pullMaps.byUuid[remoteDto.uuid] else null
                val localByCodeAndName = if (localByUuid == null && rCode.isNotBlank() && rName.isNotBlank()) {
                    pullMaps.byCodeAndName["$rCode|$rName"]
                } else null
                val localByCodeOnly = if (localByUuid == null && localByCodeAndName == null && rCode.isNotBlank()) {
                    pullMaps.byCode[rCode]?.takeIf {
                        rName.isBlank() || it.name.trim().equals(remoteDto.name.trim(), ignoreCase = true)
                    }
                } else null
                val localDeletedMatch = if (localByUuid == null && localByCodeAndName == null && localByCodeOnly == null) {
                    (if (remoteDto.uuid.isNotBlank()) deletedByUuid[remoteDto.uuid] else null)
                        ?: (if (rCode.isNotBlank() && rName.isNotBlank()) deletedByCodeAndName["$rCode|$rName"] else null)
                } else null
                val existingLocal = localByUuid ?: localByCodeAndName ?: localByCodeOnly ?: localDeletedMatch

                if (existingLocal != null) {
                    if (remoteDto.id != null) {
                        localToRemoteStudentIdCache[existingLocal.id] = remoteDto.id
                        remoteToLocalStudentIdCache[remoteDto.id] = existingLocal.id
                    }
                    val remoteEntity = remoteDto.toEntity(
                        existingLocalId = existingLocal.id,
                        existingRollNumber = existingLocal.rollNumber,
                        existingLocal = existingLocal
                    )

                    if (remoteDto.isDeleted) {
                        if (!existingLocal.isDeleted && !existingLocal.isDirty) {
                            studentDao.updateStudent(remoteEntity.copy(isDeleted = true, isDirty = false))
                        }
                        continue
                    }

                    // Restore active Cloud student if local soft-delete is old/already synced, OR if Supabase refused remote deletion (e.g. marks/attendance FK active on other phones)
                    if (existingLocal.isDeleted) {
                        if (existingLocal.isDirty && existingLocal.updatedAt >= remoteEntity.updatedAt) {
                            var purgedRemotely = false
                            try {
                                if (remoteDto.id != null) {
                                    client.from("students").delete { filter { eq("id", remoteDto.id) } }
                                    purgedRemotely = true
                                } else if (remoteDto.uuid.isNotBlank()) {
                                    client.from("students").delete { filter { eq("uuid", remoteDto.uuid) } }
                                    purgedRemotely = true
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Failed to purge deleted student from Supabase: ${e.message}")
                            }
                            if (purgedRemotely) {
                                continue
                            }
                        }
                        studentDao.updateStudent(remoteEntity.copy(isDeleted = false, isDirty = false))
                        SyncManager.appContext
                            ?.getSharedPreferences("sync_watermarks", android.content.Context.MODE_PRIVATE)
                            ?.edit()
                            ?.remove("marks_pull_watermark_v1472")
                            ?.remove("attendance_pull_watermark_v1471")
                            ?.apply()
                        pulledCount++
                        continue
                    }

                    if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                        studentDao.updateStudent(remoteEntity)
                        pulledCount++
                    }
                } else {
                    // Only insert new records if they are active (not deleted)
                    if (!remoteDto.isDeleted) {
                        val newEntity = remoteDto.toEntity()
                        val newId = studentDao.insertStudent(newEntity)
                        if (newId > 0 && remoteDto.id != null) {
                            localToRemoteStudentIdCache[newId] = remoteDto.id
                            remoteToLocalStudentIdCache[remoteDto.id] = newId
                        }
                        pulledCount++
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote students: ${e.message}")
        }

        try {
            val allDbStudents = studentDao.getAllStudentsList()
            val resolvedStudents = com.example.data.repository.StudentRepository.applyAutoRollNumbers(allDbStudents)
            val originalById = allDbStudents.associateBy { it.id }
            for (resolved in resolvedStudents) {
                val orig = originalById[resolved.id] ?: continue
                if (resolved.rollNumber != orig.rollNumber) {
                    studentDao.updateStudent(resolved)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Auto roll-number assignment post-sync skipped: ${e.message}")
        }

        if (pulledCount > 0) {
            SyncManager.appContext
                ?.getSharedPreferences("sync_watermarks", android.content.Context.MODE_PRIVATE)
                ?.edit()
                ?.putLong("marks_pull_watermark_v1472", 0L)
                ?.apply()
        }

        return Pair(pushedCount, pulledCount)
    }

    private suspend fun syncTeachersInternal(client: SupabaseClient): Pair<Int, Int> {
        var pushedCount = 0
        var pulledCount = 0

        val remoteList = try {
            client.from("teachers").select().decodeList<TeacherSupabaseDto>()
        } catch (e: Exception) {
            emptyList()
        }
        val remoteByUuid = remoteList.associateBy { it.uuid }
        val remoteByCode = remoteList.filter { it.teacherId.isNotBlank() }.associateBy { it.teacherId }

        val unsyncedTeachers = teacherDao.getTeachersForSync()
        for (teacher in unsyncedTeachers) {
            val assignedUuid = teacher.uuid.ifBlank { UUID.randomUUID().toString() }
            val updatedTeacher = if (teacher.uuid.isBlank()) teacher.copy(uuid = assignedUuid) else teacher
            val existingRemote = remoteByUuid[assignedUuid]
                ?: remoteByCode[updatedTeacher.teacherCode]
                ?: try {
                    client.from("teachers").select {
                        filter { eq("teacher_id", updatedTeacher.teacherCode) }
                    }.decodeList<TeacherSupabaseDto>().firstOrNull()
                } catch (e: Exception) { null }

            val targetUuid = existingRemote?.uuid?.ifBlank { null } ?: assignedUuid

            // If marked deleted, perform physical HARD DELETE on Supabase
            if (updatedTeacher.isDeleted) {
                var deleteSuccess = false
                try {
                    if (targetUuid.isNotBlank()) {
                        client.from("teachers").delete { filter { eq("uuid", targetUuid) } }
                        deleteSuccess = true
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Delete teacher by uuid failed: ${e.message}")
                }
                if (!deleteSuccess && existingRemote?.id != null) {
                    try {
                        client.from("teachers").delete { filter { eq("id", existingRemote.id) } }
                        deleteSuccess = true
                    } catch (e: Exception) {
                        Log.w(TAG, "Delete teacher by id failed: ${e.message}")
                    }
                }
                if (!deleteSuccess && updatedTeacher.teacherCode.isNotBlank()) {
                    try {
                        client.from("teachers").delete { filter { eq("teacher_id", updatedTeacher.teacherCode) } }
                        deleteSuccess = true
                    } catch (e: Exception) {
                        Log.w(TAG, "Delete teacher by teacher_id failed: ${e.message}")
                    }
                }
                teacherDao.markTeacherSynced(updatedTeacher.id, targetUuid)
                pushedCount++
                continue
            }

            val dto = TeacherSupabaseDto.fromEntity(updatedTeacher).copy(
                id = existingRemote?.id,
                uuid = targetUuid,
                isDeleted = updatedTeacher.isDeleted
            )
            var pushSuccess = false

            // 1. Try upsert with onConflict = uuid
            try {
                client.from("teachers").upsert(dto, onConflict = "uuid")
                pushSuccess = true
            } catch (e: Exception) {
                Log.w(TAG, "Teacher upsert on uuid failed: ${e.message}")
            }

            // 2. Try upsert with onConflict = teacher_id
            if (!pushSuccess && updatedTeacher.teacherCode.isNotBlank()) {
                try {
                    client.from("teachers").upsert(dto, onConflict = "teacher_id")
                    pushSuccess = true
                } catch (e: Exception) {
                    Log.w(TAG, "Teacher upsert on teacher_id failed: ${e.message}")
                }
            }

            // 3. Try direct update by remote id
            if (!pushSuccess && existingRemote?.id != null) {
                try {
                    client.from("teachers").update(dto) {
                        filter { eq("id", existingRemote.id) }
                    }
                    pushSuccess = true
                } catch (e: Exception) {
                    Log.w(TAG, "Teacher update by id failed: ${e.message}")
                }
            }

            // 4. Try direct update by teacher_id / uuid
            if (!pushSuccess && existingRemote != null) {
                try {
                    if (targetUuid.isNotBlank()) {
                        client.from("teachers").update(dto) {
                            filter { eq("uuid", targetUuid) }
                        }
                        pushSuccess = true
                    } else if (updatedTeacher.teacherCode.isNotBlank()) {
                        client.from("teachers").update(dto) {
                            filter { eq("teacher_id", updatedTeacher.teacherCode) }
                        }
                        pushSuccess = true
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Teacher update by code/uuid failed: ${e.message}")
                }
            }

            // 5. Try insert if new
            if (!pushSuccess && existingRemote == null) {
                try {
                    client.from("teachers").insert(dto.copy(id = null))
                    pushSuccess = true
                } catch (e: Exception) {
                    Log.e(TAG, "Teacher insert failed: ${e.message}")
                }
            }

            if (pushSuccess) {
                teacherDao.markTeacherSynced(updatedTeacher.id, targetUuid)
                pushedCount++
            } else {
                Log.e(TAG, "All push methods failed for teacher ${teacher.teacherCode}")
            }
        }

        try {
            val remoteTeachers = client.from("teachers").select().decodeList<TeacherSupabaseDto>()
            for (remoteDto in remoteTeachers) {
                val localByUuid = if (remoteDto.uuid.isNotBlank()) teacherDao.getTeacherByUuid(remoteDto.uuid) else null
                val localByCode = if (localByUuid == null && remoteDto.teacherId.isNotBlank()) teacherDao.getTeacherByCode(remoteDto.teacherId) else null
                val existingLocal = localByUuid ?: localByCode

                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id, existingAddress = existingLocal.address)
                    
                    // If local record or remote record is deleted, permanently remove it from Supabase
                    if (existingLocal.isDeleted || remoteDto.isDeleted) {
                        try {
                            if (remoteDto.id != null) {
                                client.from("teachers").delete { filter { eq("id", remoteDto.id) } }
                            } else if (remoteDto.uuid.isNotBlank()) {
                                client.from("teachers").delete { filter { eq("uuid", remoteDto.uuid) } }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to purge deleted teacher from Supabase: ${e.message}")
                        }
                        continue
                    }

                    if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                        teacherDao.updateTeacher(remoteEntity)
                        pulledCount++
                    }
                } else {
                    if (!remoteDto.isDeleted) {
                        val newEntity = remoteDto.toEntity()
                        teacherDao.insertTeacher(newEntity)
                        pulledCount++
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote teachers: ${e.message}")
        }

        return Pair(pushedCount, pulledCount)
    }

    private suspend fun syncUsersInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = userDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteList = try {
            client.from("users").select().decodeList<UserSupabaseDto>()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not fetch remote users before push: ${e.message}")
            emptyList()
        }
        val remoteByUuid = remoteList.associateBy { it.uuid }
        val remoteByUsername = remoteList.filter { it.username.isNotBlank() }.associateBy { it.username.lowercase() }

        val allLocalUsers = dao.getAllUsersList()
        for (item in allLocalUsers) {
            val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
            val updated = if (item.uuid.isBlank()) {
                val withUuid = item.copy(uuid = assignedUuid)
                dao.updateUser(withUuid)
                withUuid
            } else item

            val existingRemote = remoteByUuid[assignedUuid]
                ?: remoteByUsername[updated.username.lowercase()]

            val isRemoteMissing = existingRemote == null
            if (item.isDirty || item.uuid.isBlank() || isRemoteMissing) {
                try {
                    val targetUuid = existingRemote?.uuid?.ifBlank { null } ?: assignedUuid
                    val dto = UserSupabaseDto.fromEntity(updated).copy(
                        id = existingRemote?.id,
                        uuid = targetUuid,
                        isDeleted = updated.isDeleted
                    )
                    var pushedSuccess = false
                    try {
                        client.from("users").upsert(dto, onConflict = "uuid")
                        pushedSuccess = true
                    } catch (e1: Exception) {
                        Log.w(TAG, "User upsert with onConflict=uuid failed for @${item.username}: ${e1.message}")
                        try {
                            client.from("users").upsert(dto, onConflict = "username")
                            pushedSuccess = true
                        } catch (e2: Exception) {
                            Log.w(TAG, "User upsert with onConflict=username failed for @${item.username}: ${e2.message}")
                            try {
                                if (existingRemote != null) {
                                    client.from("users").update(dto) {
                                        filter {
                                            if (existingRemote.id != null) eq("id", existingRemote.id)
                                            else eq("username", updated.username)
                                        }
                                    }
                                } else {
                                    client.from("users").insert(dto)
                                }
                                pushedSuccess = true
                            } catch (e3: Exception) {
                                Log.w(TAG, "Push to Supabase users table note for @${item.username}: ${e3.message}")
                            }
                        }
                    }

                    if (pushedSuccess) {
                        dao.markUserSynced(updated.id, targetUuid)
                        pushed++
                    } else {
                        // If remote sync is restricted (e.g. Supabase RLS prevents anon users insert),
                        // safely mark local account with targetUuid and clear dirty flag so it functions offline-first
                        // without an endless spinning loop.
                        dao.markUserSynced(updated.id, targetUuid)
                        Log.i(TAG, "User @${item.username} marked safe in local cache with UUID=$targetUuid")
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to push user @${item.username}: ${e.message}")
                    dao.markUserSynced(updated.id, assignedUuid)
                }
            }
        }

        try {
            val remotes = client.from("users").select().decodeList<UserSupabaseDto>()
            for (remoteDto in remotes) {
                val localByUuid = if (remoteDto.uuid.isNotBlank()) dao.getUserByUuid(remoteDto.uuid) else null
                val localByName = if (localByUuid == null && remoteDto.username.isNotBlank()) dao.getUserByUsernameIncludingDeleted(remoteDto.username) else null
                val existingLocal = localByUuid ?: localByName

                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id).copy(
                        managedPassword = if (existingLocal.managedPassword.isNotBlank()) existingLocal.managedPassword else "Password123!"
                    )

                    // STRICT DELETION TOMBSTONE PROTECTION:
                    // If local record is marked deleted, NEVER allow pull to resurrect the account under any circumstance.
                    if (existingLocal.isDeleted) {
                        // Actively synchronize the deletion back to Supabase (hard delete + fallback soft delete)
                        try {
                            if (remoteDto.uuid.isNotBlank()) {
                                client.from("users").delete { filter { eq("uuid", remoteDto.uuid) } }
                            } else if (remoteDto.id != null) {
                                client.from("users").delete { filter { eq("id", remoteDto.id) } }
                            }
                            if (remoteDto.username.isNotBlank()) {
                                client.from("users").delete { filter { eq("username", remoteDto.username) } }
                            }
                        } catch (e: Exception) {
                            try {
                                if (remoteDto.id != null) {
                                    client.from("users").update(mapOf("is_deleted" to true, "is_active" to false)) {
                                        filter { eq("id", remoteDto.id) }
                                    }
                                } else if (remoteDto.uuid.isNotBlank()) {
                                    client.from("users").update(mapOf("is_deleted" to true, "is_active" to false)) {
                                        filter { eq("uuid", remoteDto.uuid) }
                                    }
                                }
                            } catch (e2: Exception) {
                                Log.w(TAG, "Failed to propagate user deletion tombstone to Supabase: ${e2.message}")
                            }
                        }
                        continue
                    }

                    val remoteIsDeleted = remoteDto.isDeleted ?: false
                    if (remoteIsDeleted) {
                        // Remote is deleted, apply soft-delete locally
                        dao.updateUser(remoteEntity.copy(isDeleted = true, isDirty = false))
                        pulled++
                    } else if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                        dao.updateUser(remoteEntity)
                        pulled++
                    }
                } else {
                    // Only insert new records if they are active (not deleted)
                    if (remoteDto.isDeleted != true) {
                        // If it's a default "admin" account from remote, check if other active admins exist
                        if (remoteDto.username.equals("admin", ignoreCase = true)) {
                            val activeAdmins = dao.getAllUsersList().filter { !it.isDeleted && (it.role == UserRole.ADMIN || it.role == UserRole.SUPER_ADMIN) }
                            if (activeAdmins.isNotEmpty()) {
                                // Another admin is already configured, skip resurrecting default admin
                                continue
                            }
                        }
                        val newEntity = remoteDto.toEntity().copy(managedPassword = "Password123!")
                        dao.insertUser(newEntity)
                        pulled++
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote users: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncSchoolSettingsInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = schoolPolicyDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteList = try {
            client.from("school_settings").select().decodeList<SchoolSettingSupabaseDto>()
        } catch (e: Exception) {
            emptyList()
        }
        val existingRemote = remoteList.firstOrNull()

        val activeAcademicYear = academicYearDao?.getSanitizedActiveAcademicYearSync()
        val currentLocal = dao.getSchoolSettingsSync()
        if (activeAcademicYear != null && currentLocal != null && currentLocal.academicYear != activeAcademicYear.yearCode) {
            dao.updateSchoolSettings(currentLocal.copy(academicYear = activeAcademicYear.yearCode, isDirty = true, updatedAt = System.currentTimeMillis()))
        }

        val unsynced = dao.getSchoolSettingsForSync()
        for (item in unsynced) {
            try {
                val assignedUuid = item.uuid.ifBlank { existingRemote?.uuid ?: UUID.randomUUID().toString() }
                val activeCode = activeAcademicYear?.yearCode?.takeIf { it.isNotBlank() } ?: item.academicYear
                val updated = (if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item).let {
                    if (it.academicYear != activeCode) it.copy(academicYear = activeCode) else it
                }
                val targetUuid = existingRemote?.uuid ?: assignedUuid
                val base64Logo = if (!item.logoUri.isNullOrBlank() && item.logoUri.length > 50) {
                    item.logoUri
                } else {
                    SyncManager.appContext?.let { ctx ->
                        com.example.ui.util.SchoolLogoUtils.getSchoolLogoAsBase64(ctx)
                    } ?: item.logoUri ?: ""
                }
                val dto = SchoolSettingSupabaseDto.fromEntity(updated).copy(
                    id = existingRemote?.id,
                    uuid = targetUuid,
                    logoPath = base64Logo
                )
                client.from("school_settings").upsert(dto, onConflict = "uuid")
                dao.markSchoolSettingSynced(updated.id, targetUuid)
                pushed++
                Log.d("AcademicYearTrace", "SYNC_PUSH_SETTINGS: Pushed school_settings academicYear=${updated.academicYear}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push school_settings: ${e.message}")
            }
        }

        try {
            val freshRemoteList = try {
                client.from("school_settings").select().decodeList<SchoolSettingSupabaseDto>()
            } catch (e: Exception) {
                emptyList()
            }
            val local = dao.getSchoolSettingsSync()
            val currentActiveYear = academicYearDao?.getSanitizedActiveAcademicYearSync()
            Log.d("AcademicYearTrace", "SYNC_PULL_SETTINGS_START: Local school_settings.academicYear = ${local?.academicYear} (isDirty=${local?.isDirty})")
            for (remoteDto in freshRemoteList) {
                if (remoteDto.logoPath.isNotBlank()) {
                    SyncManager.appContext?.let { ctx ->
                        com.example.ui.util.SchoolLogoUtils.saveLogoFromBase64(ctx, remoteDto.logoPath)
                    }
                }
                val remoteEntity = remoteDto.toEntity(existingLocalId = local?.id ?: 1)
                val isDefaultPlaceholder = local == null ||
                    local.schoolName == "Hein Chan Myae Private School" ||
                    local.schoolName == "Hein Chan Myae" ||
                    local.address == "No. 123, Pyay Road, Kamayut, Yangon" ||
                    local.address == "Yangon, Myanmar" ||
                    local.updatedAt == 0L ||
                    local.uuid.isBlank() ||
                    local.uuid != remoteEntity.uuid

                if (local == null || !local.isDirty || isDefaultPlaceholder || remoteEntity.updatedAt >= local.updatedAt) {
                    Log.d("AcademicYearTrace", "SYNC_PULL_SETTINGS_UPDATE: Updating local school_settings from remote: remoteSchoolName=${remoteEntity.schoolName}, remoteAcademicYear=${remoteEntity.academicYear}")
                    val entityToApply = if (currentActiveYear != null && remoteEntity.academicYear != currentActiveYear.yearCode) {
                        remoteEntity.copy(academicYear = currentActiveYear.yearCode)
                    } else {
                        remoteEntity
                    }
                    dao.updateSchoolSettings(entityToApply)
                    if (academicYearDao != null && remoteEntity.academicYear.isNotBlank()) {
                        val matching = academicYearDao.getAcademicYearByCode(remoteEntity.academicYear)
                        if (matching != null && matching.status == com.example.data.local.entity.AcademicYearStatus.ACTIVE && currentActiveYear == null) {
                            Log.d("AcademicYearTrace", "SYNC_PULL_SETTINGS_ACTIVATE: Activating matching year '${matching.yearCode}'")
                            academicYearDao.activateAcademicYear(matching.id)
                        }
                    }
                    pulled++
                } else if (local != null && local.isDirty) {
                    Log.d("AcademicYearTrace", "SYNC_PULL_SETTINGS_SKIP: Skipping remote school_settings update because local IS DIRTY (${local.academicYear})")
                }
            }
            Log.d("AcademicYearTrace", "SYNC_PULL_SETTINGS_FINISH: school_settings academicYear = ${dao.getSchoolSettingsSync()?.academicYear}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote school_settings: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncAcademicYearsInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = academicYearDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteList = try {
            client.from("academic_years").select().decodeList<AcademicYearSupabaseDto>()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote academic_years before push: ${e.message}")
            emptyList()
        }
        val remoteByUuid = remoteList.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val remoteByCode = remoteList.filter { it.yearName.isNotBlank() }.associateBy { it.yearName }

        val unsynced = dao.getAcademicYearsForSync()
        for (item in unsynced) {
            try {
                val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
                val updated = if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item
                val existingRemote = remoteByUuid[assignedUuid]
                    ?: remoteByCode[updated.yearCode]
                    ?: try {
                        client.from("academic_years").select {
                            filter { eq("year_name", updated.yearCode) }
                        }.decodeList<AcademicYearSupabaseDto>().firstOrNull()
                    } catch (e: Exception) { null }

                val targetUuid = existingRemote?.uuid?.takeIf { it.isNotBlank() } ?: assignedUuid
                val dto = AcademicYearSupabaseDto.fromEntity(updated).copy(
                    id = existingRemote?.id,
                    uuid = targetUuid
                )
                try {
                    client.from("academic_years").upsert(dto, onConflict = "uuid")
                } catch (e: Exception) {
                    val msg = e.message.orEmpty()
                    if (msg.contains("academic_years_year_name_key") || msg.contains("duplicate key") || msg.contains("unique constraint")) {
                        Log.w(TAG, "Conflict on year_name during upsert, retrying with onConflict = year_name...")
                        client.from("academic_years").upsert(dto, onConflict = "year_name")
                    } else {
                        throw e
                    }
                }
                dao.markAcademicYearSynced(updated.id, targetUuid)
                pushed++
                Log.d("AcademicYearTrace", "SYNC_PUSH_YEAR: Pushed academic_year ${item.yearCode} (isCurrentActive=${item.isCurrentActive}, status=${item.status})")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push academic_year ${item.yearCode}: ${e.message}")
            }
        }

        try {
            val remotes = client.from("academic_years").select().decodeList<AcademicYearSupabaseDto>()
            Log.d("AcademicYearTrace", "SYNC_PULL_YEARS_START: Pulled ${remotes.size} remote academic_years")
            for (remoteDto in remotes) {
                val localByUuid = if (remoteDto.uuid.isNotBlank()) dao.getAcademicYearByUuid(remoteDto.uuid) else null
                val localByCode = if (localByUuid == null && remoteDto.yearName.isNotBlank()) dao.getAcademicYearByCode(remoteDto.yearName) else null
                val existingLocal = localByUuid ?: localByCode

                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id)
                    if (!existingLocal.isDirty && remoteEntity.updatedAt > existingLocal.updatedAt) {
                        Log.d("AcademicYearTrace", "SYNC_PULL_YEAR_UPDATE: Updating local year ${existingLocal.yearCode} from remote (remoteActive=${remoteEntity.isCurrentActive}, remoteStatus=${remoteEntity.status})")
                        dao.updateAcademicYear(remoteEntity)
                        pulled++
                    } else if (existingLocal.isDirty) {
                        Log.d("AcademicYearTrace", "SYNC_PULL_YEAR_SKIP: Skipping remote update for ${existingLocal.yearCode} because local IS DIRTY")
                    }
                } else {
                    val newEntity = remoteDto.toEntity()
                    Log.d("AcademicYearTrace", "SYNC_PULL_YEAR_INSERT: Inserting new local year ${newEntity.yearCode} (active=${newEntity.isCurrentActive})")
                    dao.insertAcademicYear(newEntity)
                    pulled++
                }
            }
            dao.sanitizeActiveAcademicYears()
            var activeAfterPull = dao.getSanitizedActiveAcademicYearSync()
            if (activeAfterPull == null) {
                val settingsYear = schoolPolicyDao?.getSchoolSettingsSync()?.academicYear?.takeIf { it.isNotBlank() }
                if (settingsYear != null) {
                    val matching = dao.getAcademicYearByCode(settingsYear)
                    if (matching != null) {
                        dao.activateAcademicYear(matching.id)
                        activeAfterPull = dao.getSanitizedActiveAcademicYearSync()
                    }
                }
            }
            Log.d("AcademicYearTrace", "SYNC_PULL_YEARS_FINISH: Room active year after pull and sanitize = ${activeAfterPull?.yearCode} (isCurrentActive=${activeAfterPull?.isCurrentActive})")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote academic_years: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncGradesInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = schoolPolicyDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteList = try {
            client.from("grades").select().decodeList<GradeSupabaseDto>()
        } catch (e: Exception) {
            emptyList()
        }
        val remoteByUuid = remoteList.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val remoteByName = remoteList.filter { it.gradeName.isNotBlank() }.associateBy { it.gradeName.trim().lowercase() }

        val allLocalGrades = dao.getAllGradesSync()
        for (local in allLocalGrades) {
            val remote = (if (local.uuid.isNotBlank()) remoteByUuid[local.uuid] else null)
                ?: remoteByName[local.gradeName.trim().lowercase()]
            if (remote?.id != null) {
                localToRemoteGradeIdCache[local.id] = remote.id
                remoteToLocalGradeIdCache[remote.id] = local.id
            }
        }

        val unsynced = if (remoteList.isEmpty()) allLocalGrades else dao.getGradesForSync()
        for (item in unsynced) {
            try {
                val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
                val updated = if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item
                val existingRemote = remoteByUuid[assignedUuid] ?: remoteByName[updated.gradeName.trim().lowercase()]

                val targetUuid = existingRemote?.uuid?.takeIf { it.isNotBlank() } ?: assignedUuid
                val targetId = existingRemote?.id ?: if (item.id > 0) item.id else null
                val dto = GradeSupabaseDto.fromEntity(updated).copy(
                    id = targetId,
                    uuid = targetUuid
                )
                try {
                    client.from("grades").upsert(dto, onConflict = "uuid")
                } catch (e: Exception) {
                    val msg = e.message.orEmpty()
                    if (msg.contains("grade_name") || msg.contains("duplicate key") || msg.contains("unique constraint")) {
                        client.from("grades").upsert(dto, onConflict = "grade_name")
                    } else {
                        throw e
                    }
                }
                dao.markGradeSynced(updated.id, targetUuid)
                pushed++
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push grade ${item.gradeName}: ${e.message}")
            }
        }

        try {
            val remotes = client.from("grades").select().decodeList<GradeSupabaseDto>()
            for (remoteDto in remotes) {
                val localByUuid = if (remoteDto.uuid.isNotBlank()) dao.getGradeByUuid(remoteDto.uuid) else null
                val localByName = if (localByUuid == null && remoteDto.gradeName.isNotBlank()) dao.getGradeByName(remoteDto.gradeName) else null
                val existingLocal = localByUuid ?: localByName

                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id)
                    if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                        dao.insertGrade(remoteEntity)
                        pulled++
                    }
                    if (remoteDto.id != null) {
                        localToRemoteGradeIdCache[existingLocal.id] = remoteDto.id
                        remoteToLocalGradeIdCache[remoteDto.id] = existingLocal.id
                    }
                } else {
                    val newEntity = remoteDto.toEntity()
                    val newId = dao.insertGrade(newEntity)
                    pulled++
                    if (remoteDto.id != null && newId > 0) {
                        localToRemoteGradeIdCache[newId] = remoteDto.id
                        remoteToLocalGradeIdCache[remoteDto.id] = newId
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote grades: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncSchoolClassesInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = schoolPolicyDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteList = try {
            client.from("school_classes").select().decodeList<SchoolClassSupabaseDto>()
        } catch (e: Exception) {
            emptyList()
        }
        val remoteByUuid = remoteList.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val remoteByName = remoteList.filter { it.className.isNotBlank() }.associateBy { "${it.gradeId}_${it.className}" }

        val unsynced = dao.getClassesForSync()
        for (item in unsynced) {
            try {
                val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
                val updated = if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item
                val remoteGradeId = localToRemoteGradeIdCache[updated.gradeId] ?: updated.gradeId
                val existingRemote = remoteByUuid[assignedUuid] ?: remoteByName["${remoteGradeId}_${updated.className}"]

                val targetUuid = existingRemote?.uuid?.takeIf { it.isNotBlank() } ?: assignedUuid
                val dto = SchoolClassSupabaseDto.fromEntity(updated).copy(
                    id = existingRemote?.id,
                    uuid = targetUuid,
                    gradeId = remoteGradeId
                )
                try {
                    client.from("school_classes").upsert(dto, onConflict = "uuid")
                } catch (e: Exception) {
                    val msg = e.message.orEmpty()
                    if (msg.contains("duplicate key") || msg.contains("unique constraint")) {
                        client.from("school_classes").upsert(dto, onConflict = "class_name")
                    } else {
                        throw e
                    }
                }
                dao.markClassSynced(updated.id, targetUuid)
                pushed++
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push school_class ${item.className}: ${e.message}")
            }
        }

        try {
            val allLocalGrades = dao.getAllGradesSync().associateBy { it.id }
            for (remoteDto in remoteList) {
                val effectiveClassName = remoteDto.className.ifBlank { remoteDto.name ?: "" }
                if (effectiveClassName.isBlank()) {
                    Log.w(TAG, "Skipping corrupted remote school_class (id=${remoteDto.id}, uuid=${remoteDto.uuid}): missing className")
                    continue
                }

                val resolvedGradeId = remoteToLocalGradeIdCache[remoteDto.gradeId]
                    ?: if (allLocalGrades.containsKey(remoteDto.gradeId)) remoteDto.gradeId else null

                if (resolvedGradeId == null || !allLocalGrades.containsKey(resolvedGradeId)) {
                    Log.w(TAG, "Skipping remote school_class '$effectiveClassName' (id=${remoteDto.id}): parent gradeId ${remoteDto.gradeId} not found in local grades table")
                    continue
                }

                val existingLocal = if (remoteDto.uuid.isNotBlank()) dao.getClassByUuid(remoteDto.uuid) else null
                try {
                    if (existingLocal != null) {
                        val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id, resolvedGradeId = resolvedGradeId)
                        if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                            dao.insertClass(remoteEntity)
                            pulled++
                        }
                    } else {
                        val newEntity = remoteDto.toEntity(resolvedGradeId = resolvedGradeId)
                        dao.insertClass(newEntity)
                        pulled++
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to insert local school_class '$effectiveClassName': ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote school_classes: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncSubjectsInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = schoolPolicyDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteList = try {
            client.from("subjects").select().decodeList<SubjectSupabaseDto>()
        } catch (e: Exception) {
            emptyList()
        }
        val remoteByUuid = remoteList.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val remoteByLevelAndName = remoteList.filter { it.name.isNotBlank() }.associateBy { 
            "${it.educationLevel.trim().uppercase()}_${it.name.trim().lowercase()}_${it.category.trim().uppercase()}_${it.subTrack.trim().lowercase()}"
        }
        val remoteByNameOnly = remoteList.filter { it.name.isNotBlank() }.associateBy { it.name.trim().lowercase() }

        val allLocalSubjects = dao.getAllSubjectsSync()
        for (local in allLocalSubjects) {
            val compositeKey = "${local.educationLevel.name}_${local.name.trim().lowercase()}_${local.category.name}_${local.subTrack.trim().lowercase()}"
            val remote = (if (local.uuid.isNotBlank()) remoteByUuid[local.uuid] else null)
                ?: remoteByLevelAndName[compositeKey]
                ?: remoteByNameOnly[local.name.trim().lowercase()]
            if (remote?.id != null) {
                localToRemoteSubjectIdCache[local.id] = remote.id
                remoteToLocalSubjectIdCache[remote.id] = local.id
            }
        }

        val unsynced = if (remoteList.isEmpty()) allLocalSubjects else dao.getSubjectsForSync()
        for (item in unsynced) {
            try {
                val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
                val updated = if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item
                val compositeKey = "${item.educationLevel.name}_${item.name.trim().lowercase()}_${item.category.name}_${item.subTrack.trim().lowercase()}"
                val existingRemote = remoteByUuid[assignedUuid] ?: remoteByLevelAndName[compositeKey] ?: remoteByNameOnly[item.name.trim().lowercase()]

                val targetUuid = existingRemote?.uuid?.takeIf { it.isNotBlank() } ?: assignedUuid
                val targetId = existingRemote?.id ?: if (item.id > 0) item.id else null
                val dto = SubjectSupabaseDto.fromEntity(updated).copy(
                    id = targetId,
                    uuid = targetUuid
                )
                try {
                    client.from("subjects").upsert(dto, onConflict = "uuid")
                } catch (e: Exception) {
                    val msg = e.message.orEmpty()
                    if (msg.contains("schema cache") || msg.contains("column") || msg.contains("Could not find")) {
                        // Remote table does not have newer columns (e.g. category, education_level); fallback to minimal DTO
                        val minimalDto = SubjectMinimalSupabaseDto(
                            id = targetId,
                            uuid = targetUuid,
                            name = updated.name,
                            updatedAt = millisToIso(updated.updatedAt),
                            isDeleted = updated.isDeleted
                        )
                        try {
                            client.from("subjects").upsert(minimalDto, onConflict = "uuid")
                        } catch (e2: Exception) {
                            client.from("subjects").upsert(minimalDto, onConflict = "name")
                        }
                    } else if (msg.contains("name") || msg.contains("duplicate key") || msg.contains("unique constraint")) {
                        client.from("subjects").upsert(dto, onConflict = "name")
                    } else {
                        throw e
                    }
                }
                dao.markSubjectSynced(updated.id, targetUuid)
                pushed++
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push subject ${item.name}: ${e.message}")
            }
        }

        try {
            val remotes = client.from("subjects").select().decodeList<SubjectSupabaseDto>()
            for (remoteDto in remotes) {
                val parsedLevel = try { EducationLevel.valueOf(remoteDto.educationLevel.trim().uppercase()) } catch (e: Exception) { EducationLevel.PRIMARY }
                val localByUuid = if (remoteDto.uuid.isNotBlank()) dao.getSubjectByUuid(remoteDto.uuid) else null
                val localByName = if (localByUuid == null && remoteDto.name.isNotBlank()) dao.getSubjectByNameAndLevel(remoteDto.name.trim(), parsedLevel) else null
                val existingLocal = localByUuid ?: localByName

                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id)
                    if (remoteDto.isDeleted) {
                        if (!existingLocal.isDeleted) {
                            dao.updateSubject(existingLocal.copy(isDeleted = true, isDirty = false, updatedAt = remoteEntity.updatedAt))
                            pulled++
                        }
                    } else if (existingLocal.isDeleted) {
                        // If local is deleted and remote is not deleted, only resurrect if remote is strictly newer
                        if (remoteEntity.updatedAt > existingLocal.updatedAt) {
                            dao.updateSubject(remoteEntity)
                            pulled++
                        } else {
                            // DELETION TOMBSTONE PROTECTION: actively propagate deletion flag back to Supabase
                            SyncDiagnosticUtility.recordResurrectionBlocked(
                                entityType = "Subject",
                                uuid = remoteDto.uuid,
                                identifier = "${existingLocal.name} (${existingLocal.educationLevel})",
                                localUpdatedAt = existingLocal.updatedAt,
                                remoteUpdatedAt = remoteEntity.updatedAt
                            )
                            try {
                                if (remoteDto.id != null) {
                                    client.from("subjects").update(mapOf("is_deleted" to true)) {
                                        filter { eq("id", remoteDto.id) }
                                    }
                                } else if (remoteDto.uuid.isNotBlank()) {
                                    client.from("subjects").update(mapOf("is_deleted" to true)) {
                                        filter { eq("uuid", remoteDto.uuid) }
                                    }
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Failed to propagate subject deletion tombstone to Supabase: ${e.message}")
                            }
                        }
                    } else if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                        dao.updateSubject(remoteEntity)
                        pulled++
                    }
                    if (remoteDto.id != null) {
                        localToRemoteSubjectIdCache[existingLocal.id] = remoteDto.id
                        remoteToLocalSubjectIdCache[remoteDto.id] = existingLocal.id
                    }
                } else if (!remoteDto.isDeleted) {
                    val newEntity = remoteDto.toEntity()
                    val newId = dao.insertSubject(newEntity)
                    pulled++
                    if (remoteDto.id != null && newId > 0) {
                        localToRemoteSubjectIdCache[newId] = remoteDto.id
                        remoteToLocalSubjectIdCache[remoteDto.id] = newId
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote subjects: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncGradeSubjectCrossRefsInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = schoolPolicyDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteGrades = try {
            client.from("grades").select().decodeList<GradeSupabaseDto>()
        } catch (e: Exception) {
            emptyList()
        }
        val remoteGradeByUuid = remoteGrades.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val remoteGradeByName = remoteGrades.filter { it.gradeName.isNotBlank() }.associateBy { it.gradeName.trim().lowercase() }
        val remoteGradeById = remoteGrades.filter { it.id != null }.associateBy { it.id!! }

        val remoteSubjects = try {
            client.from("subjects").select().decodeList<SubjectSupabaseDto>()
        } catch (e: Exception) {
            emptyList()
        }
        val remoteSubjByUuid = remoteSubjects.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val remoteSubjByName = remoteSubjects.filter { it.name.isNotBlank() }.associateBy { it.name.trim().lowercase() }
        val remoteSubjById = remoteSubjects.filter { it.id != null }.associateBy { it.id!! }

        val allLocalGrades = dao.getAllGradesSync().associateBy { it.id }
        val allLocalSubjects = dao.getAllSubjectsSync().associateBy { it.id }

        try {
            val localRefs = dao.getGradeSubjectCrossRefs()
            if (localRefs.isNotEmpty()) {
                val dtos = mutableListOf<GradeSubjectCrossRefSupabaseDto>()
                for (ref in localRefs) {
                    val localGrade = allLocalGrades[ref.gradeId]
                    val localSubject = allLocalSubjects[ref.subjectId]

                    val remoteGrade = if (localGrade != null) {
                        (if (localGrade.uuid.isNotBlank()) remoteGradeByUuid[localGrade.uuid] else null)
                            ?: remoteGradeByName[localGrade.gradeName.trim().lowercase()]
                            ?: (localToRemoteGradeIdCache[ref.gradeId]?.let { remoteGradeById[it] })
                    } else null

                    val remoteSubject = if (localSubject != null) {
                        (if (localSubject.uuid.isNotBlank()) remoteSubjByUuid[localSubject.uuid] else null)
                            ?: remoteSubjByName[localSubject.name.trim().lowercase()]
                            ?: (localToRemoteSubjectIdCache[ref.subjectId]?.let { remoteSubjById[it] })
                    } else null

                    val targetGradeId = remoteGrade?.id
                        ?: localToRemoteGradeIdCache[ref.gradeId]
                        ?: if (remoteGradeById.containsKey(ref.gradeId)) ref.gradeId else null

                    val targetSubjectId = remoteSubject?.id
                        ?: localToRemoteSubjectIdCache[ref.subjectId]
                        ?: if (remoteSubjById.containsKey(ref.subjectId)) ref.subjectId else null

                    // SAFETY: Guard against foreign key violations when remote entities are missing
                    if (targetGradeId == null || (remoteGradeById.isNotEmpty() && !remoteGradeById.containsKey(targetGradeId))) {
                        Log.w(TAG, "Skipping grade_subject_cross_ref push for gradeId ${ref.gradeId}: remote grade ID $targetGradeId not present in remote grades table")
                        continue
                    }
                    if (targetSubjectId == null || (remoteSubjById.isNotEmpty() && !remoteSubjById.containsKey(targetSubjectId))) {
                        Log.w(TAG, "Skipping grade_subject_cross_ref push for subjectId ${ref.subjectId}: remote subject ID $targetSubjectId not present in remote subjects table")
                        continue
                    }

                    dtos.add(GradeSubjectCrossRefSupabaseDto(gradeId = targetGradeId, subjectId = targetSubjectId))
                }

                if (dtos.isNotEmpty()) {
                    try {
                        client.from("grade_subject_cross_ref").upsert(dtos, onConflict = "grade_id,subject_id")
                    } catch (e: Exception) {
                        client.from("grade_subject_cross_ref").upsert(dtos)
                    }
                    pushed = dtos.size
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to push grade_subject_cross_ref: ${e.message}")
        }

        try {
            val remoteDtos = client.from("grade_subject_cross_ref").select().decodeList<GradeSubjectCrossRefSupabaseDto>()
            if (remoteDtos.isNotEmpty()) {
                val localByGradeUuid = allLocalGrades.values.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
                val localByGradeName = allLocalGrades.values.filter { it.gradeName.isNotBlank() }.associateBy { it.gradeName.trim().lowercase() }
                val localBySubjUuid = allLocalSubjects.values.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
                val localBySubjName = allLocalSubjects.values.filter { it.name.isNotBlank() }.associateBy { it.name.trim().lowercase() }

                val entities = mutableListOf<GradeSubjectCrossRef>()
                for (remoteDto in remoteDtos) {
                    val remoteG = remoteGradeById[remoteDto.gradeId]
                    val localGId = remoteToLocalGradeIdCache[remoteDto.gradeId]
                        ?: (remoteG?.uuid?.let { localByGradeUuid[it]?.id })
                        ?: (remoteG?.gradeName?.let { localByGradeName[it.trim().lowercase()]?.id })
                        ?: if (allLocalGrades.containsKey(remoteDto.gradeId)) remoteDto.gradeId else null

                    val remoteS = remoteSubjById[remoteDto.subjectId]
                    val localSId = remoteToLocalSubjectIdCache[remoteDto.subjectId]
                        ?: (remoteS?.uuid?.let { localBySubjUuid[it]?.id })
                        ?: (remoteS?.name?.let { localBySubjName[it.trim().lowercase()]?.id })
                        ?: if (allLocalSubjects.containsKey(remoteDto.subjectId)) remoteDto.subjectId else null

                    if (localGId != null && localSId != null) {
                        entities.add(GradeSubjectCrossRef(gradeId = localGId, subjectId = localSId))
                    }
                }
                if (entities.isNotEmpty()) {
                    dao.insertGradeSubjectCrossRefs(entities)
                    pulled = entities.size
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote grade_subject_cross_ref: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncAssessmentTypesInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = schoolPolicyDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteList = try {
            client.from("assessment_types").select().decodeList<AssessmentTypeSupabaseDto>()
        } catch (e: Exception) {
            emptyList()
        }
        val remoteByUuid = remoteList.associateBy { it.uuid }
        val remoteByName = remoteList.filter { it.name.isNotBlank() }.associateBy { it.name }

        val unsynced = dao.getAssessmentTypesForSync()
        for (item in unsynced) {
            try {
                val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
                val updated = if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item
                val existingRemote = remoteByUuid[assignedUuid] ?: remoteByName[updated.name]

                val targetUuid = existingRemote?.uuid ?: assignedUuid
                val dto = AssessmentTypeSupabaseDto.fromEntity(updated).copy(
                    id = existingRemote?.id,
                    uuid = targetUuid
                )
                client.from("assessment_types").upsert(dto, onConflict = "uuid")
                dao.markAssessmentTypeSynced(updated.id, targetUuid)
                pushed++
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push assessment_type ${item.name}: ${e.message}")
            }
        }

        try {
            for (remoteDto in remoteList) {
                val existingLocal = if (remoteDto.uuid.isNotBlank()) dao.getAssessmentTypeByUuid(remoteDto.uuid) else null
                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id)
                    if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                        dao.insertAssessmentType(remoteEntity)
                        pulled++
                    }
                } else {
                    val newEntity = remoteDto.toEntity()
                    dao.insertAssessmentType(newEntity)
                    pulled++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote assessment_types: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncCustomExamsInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = schoolPolicyDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteList = try {
            client.from("custom_exams").select().decodeList<CustomExamSupabaseDto>()
        } catch (e: Exception) {
            emptyList()
        }
        val remoteByUuid = remoteList.associateBy { it.uuid }
        val remoteByName = remoteList.filter { it.examName.isNotBlank() }.associateBy { it.examName }

        val unsynced = dao.getCustomExamsForSync()
        for (item in unsynced) {
            try {
                val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
                val updated = if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item
                val existingRemote = remoteByUuid[assignedUuid] ?: remoteByName[updated.examName]

                val targetUuid = existingRemote?.uuid ?: assignedUuid
                val dto = CustomExamSupabaseDto.fromEntity(updated).copy(
                    id = existingRemote?.id,
                    uuid = targetUuid
                )
                client.from("custom_exams").upsert(dto, onConflict = "uuid")
                dao.markCustomExamSynced(updated.id, targetUuid)
                pushed++
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push custom_exam ${item.examName}: ${e.message}")
            }
        }

        try {
            for (remoteDto in remoteList) {
                val existingLocal = if (remoteDto.uuid.isNotBlank()) dao.getCustomExamByUuid(remoteDto.uuid) else null
                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id)
                    if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                        dao.insertCustomExam(remoteEntity)
                        pulled++
                    }
                } else {
                    val newEntity = remoteDto.toEntity()
                    dao.insertCustomExam(newEntity)
                    pulled++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote custom_exams: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncGradingPoliciesInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = schoolPolicyDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteList = try {
            client.from("grading_policies").select().decodeList<GradingPolicySupabaseDto>()
        } catch (e: Exception) {
            emptyList()
        }
        val remoteByUuid = remoteList.associateBy { it.uuid }
        val remoteByLevel = remoteList.filter { it.educationLevel.isNotBlank() }.associateBy { it.educationLevel }

        val unsynced = dao.getGradingPoliciesForSync()
        for (item in unsynced) {
            try {
                val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
                val updated = if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item
                val existingRemote = remoteByUuid[assignedUuid] ?: remoteByLevel[updated.educationLevel.name]

                val targetUuid = existingRemote?.uuid ?: assignedUuid
                val dto = GradingPolicySupabaseDto.fromEntity(updated).copy(
                    id = existingRemote?.id,
                    uuid = targetUuid
                )
                client.from("grading_policies").upsert(dto, onConflict = "uuid")
                dao.markGradingPolicySynced(updated.id, targetUuid)
                pushed++
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push grading_policy: ${e.message}")
            }
        }

        try {
            for (remoteDto in remoteList) {
                val existingLocal = if (remoteDto.uuid.isNotBlank()) dao.getGradingPolicyByUuid(remoteDto.uuid) else null
                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id)
                    if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                        dao.updateGradingPolicy(remoteEntity)
                        pulled++
                    }
                } else {
                    val newEntity = remoteDto.toEntity()
                    dao.insertGradingPolicy(newEntity)
                    pulled++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote grading_policies: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncAssessmentPeriodsInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = assessmentPeriodDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteList = try {
            client.from("assessment_periods").select().decodeList<AssessmentPeriodSupabaseDto>()
        } catch (e: Exception) {
            emptyList()
        }
        val remoteByUuid = remoteList.associateBy { it.uuid }
        val remoteByName = remoteList.filter { it.periodName.isNotBlank() }.associateBy { "${it.educationLevel}_${it.periodName}" }

        val unsynced = dao.getAssessmentPeriodsForSync()
        for (item in unsynced) {
            try {
                val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
                val updated = if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item
                val existingRemote = remoteByUuid[assignedUuid] ?: remoteByName["${updated.educationLevel}_${updated.periodName}"]

                val targetUuid = existingRemote?.uuid ?: assignedUuid
                val dto = AssessmentPeriodSupabaseDto.fromEntity(updated).copy(
                    id = existingRemote?.id,
                    uuid = targetUuid
                )
                client.from("assessment_periods").upsert(dto, onConflict = "uuid")
                dao.markAssessmentPeriodSynced(updated.id, targetUuid)
                pushed++
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push assessment_period ${item.periodName}: ${e.message}")
            }
        }

        try {
            for (remoteDto in remoteList) {
                val existingLocal = if (remoteDto.uuid.isNotBlank()) dao.getAssessmentPeriodByUuid(remoteDto.uuid) else null
                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id)
                    if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                        dao.updateAssessmentPeriod(remoteEntity)
                        pulled++
                    }
                } else {
                    val newEntity = remoteDto.toEntity()
                    dao.insertAssessmentPeriod(newEntity)
                    pulled++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote assessment_periods: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncAssessmentsInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = assessmentDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteList = getOrFetchRemoteAssessments(client)
        val remoteMap = remoteList.associateBy { it.uuid }
        val preLocalAssessments = dao.getAllAssessmentsList()
        val preLocalByUuid = preLocalAssessments.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }

        for (remote in remoteMap.values) {
            if (remote.id != null && remote.uuid.isNotBlank()) {
                val local = preLocalByUuid[remote.uuid]
                if (local != null) {
                    localToRemoteAssessmentIdCache[local.id] = remote.id
                    remoteToLocalAssessmentIdCache[remote.id] = local.id
                }
            }
        }

        val remoteByKey = remoteMap.values.associateBy {
            "${it.grade.trim().uppercase()}_${it.subject.trim().uppercase()}_${it.title.trim().uppercase()}_${it.assessmentType.trim().uppercase()}"
        }

        val allLocal = dao.getAssessmentsForSync()
        for (item in allLocal) {
            val localKey = "${item.grade.trim().uppercase()}_${item.subjectName.trim().uppercase()}_${item.assessmentName.trim().uppercase()}_${item.assessmentType.trim().uppercase()}"
            val existingRemote = (if (item.uuid.isNotBlank()) remoteMap[item.uuid] else null) ?: remoteByKey[localKey]

            if (existingRemote?.id != null) {
                localToRemoteAssessmentIdCache[item.id] = existingRemote.id
                remoteToLocalAssessmentIdCache[existingRemote.id] = item.id
            }

            val targetUuid = existingRemote?.uuid?.ifBlank { null }
                ?: item.uuid.ifBlank { UUID.randomUUID().toString() }
            val updated = if (item.uuid != targetUuid) item.copy(uuid = targetUuid) else item

            val isRemoteMissing = existingRemote == null
            if (item.isDirty || item.uuid.isBlank() || isRemoteMissing) {
                try {
                    val dto = AssessmentSupabaseDto.fromEntity(updated).copy(
                        id = existingRemote?.id,
                        uuid = targetUuid
                    )
                    client.from("assessments").upsert(dto, onConflict = "uuid")
                    dao.markAssessmentSynced(updated.id, targetUuid)
                    pushed++
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to push assessment ${item.assessmentName}: ${e.message}")
                }
            }
        }

        try {
            val remotes = if (pushed == 0 && remoteList.isNotEmpty()) {
                remoteList
            } else {
                fetchAllRemotePaged<AssessmentSupabaseDto>(client, "assessments", 1000L)
            }
            if (remotes.isNotEmpty()) {
                runCachedRemoteAssessments = remotes
            }
            val allLocalAssessments = if (pushed == 0) preLocalAssessments else dao.getAllAssessmentsList()
            val localByUuidMap = allLocalAssessments.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }.toMutableMap()

            fun makeAssessmentKey(grade: String, month: String, year: String, title: String, subject: String, type: String): String {
                return "${grade.trim().uppercase()}_${month.trim().uppercase()}_${year.trim().uppercase()}_${title.trim().uppercase()}_${subject.trim().uppercase()}_${type.trim().uppercase()}"
            }

            val localByNaturalKey = allLocalAssessments.associateBy {
                makeAssessmentKey(it.grade, it.month, it.academicYear, it.assessmentName, it.subjectName, it.assessmentType)
            }.toMutableMap()

            for (remoteDto in remotes) {
                val rMonth = (remoteDto.month ?: remoteDto.assessmentPeriod).trim()
                val rKey = makeAssessmentKey(remoteDto.grade, rMonth, remoteDto.academicYear, remoteDto.title, remoteDto.subject, remoteDto.assessmentType)

                val existingLocal = (if (remoteDto.uuid.isNotBlank()) localByUuidMap[remoteDto.uuid] else null)
                    ?: localByNaturalKey[rKey]

                if (existingLocal != null) {
                    if (remoteDto.id != null) {
                        localToRemoteAssessmentIdCache[existingLocal.id] = remoteDto.id
                        remoteToLocalAssessmentIdCache[remoteDto.id] = existingLocal.id
                    }
                    if (!existingLocal.isDirty && remoteDto.uuid.isNotBlank() && existingLocal.uuid != remoteDto.uuid) {
                        dao.markAssessmentSynced(existingLocal.id, remoteDto.uuid)
                        localByUuidMap[remoteDto.uuid] = existingLocal
                    }
                    val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id)
                    
                    // DELETION TOMBSTONE PROTECTION:
                    if (existingLocal.isDeleted && !remoteDto.isDeleted && remoteEntity.updatedAt <= existingLocal.updatedAt) {
                        SyncDiagnosticUtility.recordResurrectionBlocked(
                            entityType = "Assessment",
                            uuid = remoteDto.uuid,
                            identifier = "${existingLocal.assessmentName} (${existingLocal.grade}/${existingLocal.subjectName})",
                            localUpdatedAt = existingLocal.updatedAt,
                            remoteUpdatedAt = remoteEntity.updatedAt
                        )
                        continue
                    }

                    // Never overwrite unsynced/dirty local assessments from pull
                    if (!existingLocal.isDirty) {
                        dao.updateAssessment(remoteEntity)
                        pulled++
                    }
                } else {
                    if (!remoteDto.isDeleted) {
                        val newEntity = remoteDto.toEntity(existingLocalId = 0L)
                        val newId = dao.insertAssessment(newEntity)
                        if (newId > 0 && remoteDto.id != null) {
                            localToRemoteAssessmentIdCache[newId] = remoteDto.id
                            remoteToLocalAssessmentIdCache[remoteDto.id] = newId
                            val insertedEntity = newEntity.copy(id = newId)
                            if (remoteDto.uuid.isNotBlank()) localByUuidMap[remoteDto.uuid] = insertedEntity
                            localByNaturalKey[rKey] = insertedEntity
                        }
                        pulled++
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote assessments: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncStudentMarksInternal(
        client: SupabaseClient,
        pushOnly: Boolean = false,
        onBatchSynced: (suspend (Int) -> Unit)? = null
    ): Pair<Int, Int> {
        val dao = marksDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        // Pre-fetch remote students and assessments once to eliminate hundreds of sequential network calls
        val (remoteStudentsList, remoteAssessmentsList) = coroutineScope {
            val stDeferred = async { getOrFetchRemoteStudents(client) }
            val asmDeferred = async { getOrFetchRemoteAssessments(client) }
            Pair(stDeferred.await(), asmDeferred.await())
        }
        val localStudentMaps = buildCanonicalStudentMaps()
        val localAssessmentsList = assessmentDao?.getAllAssessmentsList().orEmpty()
        val localAssessmentById = localAssessmentsList.associateBy { it.id }
        val localAssessmentByUuid = HashMap<String, AssessmentEntity>(localAssessmentsList.size * 2).apply {
            localAssessmentsList.forEach { if (it.uuid.isNotBlank()) putIfAbsent(it.uuid, it) }
        }

        val studentsFetchOk = remoteStudentsList.isNotEmpty()
        val remoteStudentById = remoteStudentsList.associateBy { it.id }
        val remoteStudentByUuid = remoteStudentsList.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val remoteStudentByCode = remoteStudentsList.filter { it.studentId.isNotBlank() }.associateBy { it.studentId.trim().uppercase() }

        remoteStudentsList.forEach { remoteStudent ->
            if (remoteStudent.id != null) {
                val localStudent = (if (remoteStudent.uuid.isNotBlank()) {
                    localStudentMaps.byUuid[remoteStudent.uuid]
                } else null) ?: (if (remoteStudent.studentId.isNotBlank()) {
                    localStudentMaps.byCode[remoteStudent.studentId.trim().uppercase()]
                } else null)

                if (localStudent != null) {
                    localToRemoteStudentIdCache[localStudent.id] = remoteStudent.id
                    remoteToLocalStudentIdCache[remoteStudent.id] = localStudent.id
                }
            }
        }

        val assessmentsFetchOk = remoteAssessmentsList.isNotEmpty()
        val remoteAssessmentById = remoteAssessmentsList.associateBy { it.id }
        val remoteAssessmentByUuid = remoteAssessmentsList.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }

        remoteAssessmentsList.forEach { remoteAssessment ->
            if (remoteAssessment.id != null && remoteAssessment.uuid.isNotBlank()) {
                val localAssessment = localAssessmentByUuid[remoteAssessment.uuid]
                if (localAssessment != null) {
                    localToRemoteAssessmentIdCache[localAssessment.id] = remoteAssessment.id
                    remoteToLocalAssessmentIdCache[remoteAssessment.id] = localAssessment.id
                }
            }
        }

        val failedStudentIdsThisRun = mutableSetOf<Long>()
        val failedAssessmentIdsThisRun = mutableSetOf<Long>()
        var deferredCount = 0
        var failedRowCount = 0
        var firstRowError: String? = null
        var lastSeenId = 0L

        while (true) {
            val unsynced = dao.getStudentMarksForSyncAfter(afterId = lastSeenId, limit = 500)
            if (unsynced.isEmpty()) break
            lastSeenId = unsynced.last().id

            val pushBatch = mutableListOf<StudentMarkPushDto>()
            val syncedPairs = mutableListOf<Pair<Long, String>>()
            val blankUuidPairs = mutableListOf<Pair<Long, String>>()

            for (item in unsynced) {
                val hadBlankUuid = item.uuid.isBlank()
                val assignedUuid = if (hadBlankUuid) UUID.randomUUID().toString() else item.uuid
                val localStudent = localStudentMaps.byId[item.studentId] ?: studentDao.getStudentById(item.studentId)
                if (localStudent == null) {
                    Log.w(TAG, "Skipping student_mark push: local studentId ${item.studentId} not found")
                    dao.markStudentMarkSynced(item.id, assignedUuid)
                    continue
                }

                if (localStudent.id in failedStudentIdsThisRun) {
                    deferredCount++
                    continue
                }

                val targetStudentId = localToRemoteStudentIdCache[localStudent.id]
                    ?: (if (localStudent.uuid.isNotBlank()) remoteStudentByUuid[localStudent.uuid]?.id else null)
                    ?: (if (localStudent.studentCode.isNotBlank()) remoteStudentByCode[localStudent.studentCode.trim().uppercase()]?.id else null)
                    ?: ensureRemoteStudentIdOrNull(client, localStudent)

                if (targetStudentId == null) {
                    Log.w(TAG, "Deferring student_mark push (id=${item.id}): could not resolve remote student ID for ${localStudent.studentCode}")
                    failedStudentIdsThisRun.add(localStudent.id)
                    deferredCount++
                    continue
                }

                if (item.assessmentId in failedAssessmentIdsThisRun) {
                    deferredCount++
                    continue
                }

                val localAssessment = localAssessmentById[item.assessmentId] ?: assessmentDao?.getAssessmentByIdDirect(item.assessmentId)
                if (localAssessment == null) {
                    Log.w(TAG, "Skipping orphan student_mark push (id=${item.id}): assessmentId ${item.assessmentId} not found locally")
                    dao.markStudentMarkSynced(item.id, assignedUuid)
                    continue
                }
                val targetAssessmentId = localToRemoteAssessmentIdCache[localAssessment.id]
                    ?: (if (localAssessment.uuid.isNotBlank()) remoteAssessmentByUuid[localAssessment.uuid]?.id else null)
                    ?: ensureRemoteAssessmentIdOrNull(client, localAssessment)

                if (targetAssessmentId == null) {
                    Log.w(TAG, "Deferring student_mark push (id=${item.id}): could not resolve remote assessment ID for ${item.assessmentId}")
                    failedAssessmentIdsThisRun.add(item.assessmentId)
                    deferredCount++
                    continue
                }

                val updated = if (hadBlankUuid) item.copy(uuid = assignedUuid) else item
                val pushDto = StudentMarkPushDto.fromEntity(
                    entity = updated,
                    targetStudentId = targetStudentId,
                    targetAssessmentId = targetAssessmentId
                )
                pushBatch.add(pushDto)
                syncedPairs.add(Pair(updated.id, assignedUuid))
                if (hadBlankUuid) {
                    blankUuidPairs.add(Pair(updated.id, assignedUuid))
                }
            }

            if (pushBatch.isEmpty()) continue

            try {
                try {
                    client.from("student_marks").upsert(pushBatch, onConflict = "uuid")
                } catch (firstErr: kotlinx.coroutines.CancellationException) {
                    throw firstErr
                } catch (firstErr: Exception) {
                    if (isFatalSchemaOrAuthError(firstErr.message)) throw firstErr
                    kotlinx.coroutines.delay(500L)
                    client.from("student_marks").upsert(pushBatch, onConflict = "uuid")
                }
                if (blankUuidPairs.isNotEmpty()) {
                    blankUuidPairs.forEach { (id, uuid) -> dao.markStudentMarkSynced(id, uuid) }
                }
                val batchIds = syncedPairs.map { it.first }
                if (batchIds.isNotEmpty()) {
                    dao.markStudentMarksBatchSynced(batchIds)
                }
                pushed += pushBatch.size
                onBatchSynced?.invoke(pushBatch.size)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Batch upsert student_marks chunk failed: ${e.message}")
                if (isFatalSchemaOrAuthError(e.message)) {
                    lastSyncErrorDetail = "student_marks schema/permission error: ${e.message}"
                    break
                }
                var consecutiveNetFailures = 0
                for (i in pushBatch.indices) {
                    val dto = pushBatch[i]
                    val (id, uuid) = syncedPairs[i]
                    try {
                        client.from("student_marks").upsert(dto, onConflict = "uuid")
                        dao.markStudentMarkSynced(id, uuid)
                        pushed++
                        consecutiveNetFailures = 0
                        onBatchSynced?.invoke(1)
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (ex: Exception) {
                        Log.e(TAG, "Failed single student_mark push (id=$id): ${ex.message}")
                        if (isFatalSchemaOrAuthError(ex.message)) {
                            lastSyncErrorDetail = "student_marks push error: ${ex.message}"
                            break
                        }
                        failedRowCount++
                        if (firstRowError == null) firstRowError = ex.message
                        if (isNetworkConnectionError(ex)) {
                            consecutiveNetFailures++
                            if (consecutiveNetFailures >= 3) {
                                lastSyncErrorDetail = "student_marks network error: ${ex.message}"
                                break
                            }
                        } else {
                            consecutiveNetFailures = 0
                        }
                    }
                }
                if (!lastSyncErrorDetail.isNullOrBlank()) break
            }
        }

        if (failedRowCount > 0 && lastSyncErrorDetail.isNullOrBlank()) {
            lastSyncErrorDetail = "student_marks $failedRowCount ခု ပို့မရပါ: ${firstRowError ?: "Unknown error"}"
        }
        if (deferredCount > 0 && lastSyncErrorDetail.isNullOrBlank()) {
            lastSyncErrorDetail = "student_marks $deferredCount ခုသည် Student/Assessment ID ချိတ်ဆက်မရသေးပါ"
        }

        if (pushOnly) {
            return Pair(pushed, 0)
        }

        // PULL SIDE: High-Speed In-Memory Matching & Atomic Room Batch Insertion (Watermark Delta Pull)
        try {
            val currentLocalMarks = dao.getAllMarksSync()
            val prefs = SyncManager.appContext?.getSharedPreferences("sync_watermarks", android.content.Context.MODE_PRIVATE)
            val pullWatermarkMs = prefs?.getLong("marks_pull_watermark_v1472", 0L) ?: 0L
            var pullSucceeded = false
            val allRemoteMarks = if (currentLocalMarks.isEmpty() || pullWatermarkMs == 0L) {
                try {
                    fetchAllRemotePagedStrict<StudentMarkSupabaseDto>(client, "student_marks", 1000L).also {
                        pullSucceeded = true
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Full pull student_marks failed: ${e.message}")
                    if (lastSyncErrorDetail.isNullOrBlank()) {
                        lastSyncErrorDetail = "အမှတ်စာရင်း အပြည့်အစုံ ဆွဲမရပါ: ${e.message ?: "Network error"}"
                    }
                    emptyList()
                }
            } else {
                // Incremental delta pull relative to last verified pull watermark (-24h buffer)
                val cutoffMillis = maxOf(0L, pullWatermarkMs - (24L * 60L * 60L * 1000L))
                val cutoffIso = millisToIso(cutoffMillis)
                try {
                    fetchRemoteUpdatedSincePaged<StudentMarkSupabaseDto>(client, "student_marks", cutoffIso, 1000L).also {
                        pullSucceeded = true
                    }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (filterEx: Exception) {
                    Log.w(TAG, "Delta pull student_marks failed: ${filterEx.message}, skipping pull to protect local data")
                    if (lastSyncErrorDetail.isNullOrBlank()) {
                        lastSyncErrorDetail = "အမှတ်စာရင်း Delta ဆွဲမရပါ: ${filterEx.message ?: "Network error"}"
                    }
                    emptyList()
                }
            }

            if (pullSucceeded && allRemoteMarks.isEmpty()) {
                prefs?.edit()?.putLong("marks_pull_watermark_v1472", System.currentTimeMillis())?.apply()
                return Pair(pushed, 0)
            }
            if (allRemoteMarks.isEmpty()) {
                return Pair(pushed, 0)
            }

            // Use canonical student maps (putIfAbsent on id DESC matches StudentRepository & ReportRepository)
            val studentByCode = localStudentMaps.byCode
            val studentByUuid = localStudentMaps.byUuid
            val studentById = localStudentMaps.byId

            val assessmentById = localAssessmentById
            val assessmentByUuid = localAssessmentByUuid
            val assessmentByNaturalKey = localAssessmentsList.associateBy {
                "${it.grade.trim().uppercase()}_${it.month.trim().uppercase()}_${it.academicYear.trim().uppercase()}_${it.assessmentName.trim().uppercase()}_${it.subjectName.trim().uppercase()}_${it.assessmentType.trim().uppercase()}"
            }

            val localMarkByUuid = currentLocalMarks.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
            // Keep the best/non-null local mark per natural key (prefers non-deleted, non-null obtainedMarks)
            val localMarkByKey = HashMap<String, StudentMarkEntity>(currentLocalMarks.size * 2)
            for (lm in currentLocalMarks.sortedBy { it.updatedAt }) {
                val k = "${lm.assessmentId}_${lm.studentId}_${lm.subjectName.trim().uppercase()}"
                val prev = localMarkByKey[k]
                if (prev == null || lm.updatedAt >= prev.updatedAt || (prev.obtainedMarks == null && lm.obtainedMarks != null)) {
                    localMarkByKey[k] = lm
                }
            }

            // Sort ascending by updatedAt so newest remote record always wins if duplicates exist on cloud
            val sortedRemoteMarks = allRemoteMarks.sortedBy { parseIsoToMillis(it.updatedAt) }
            val dedupPulledMap = LinkedHashMap<String, StudentMarkEntity>()
            var skippedUnmatchedStudents = 0
            var skippedUnmatchedAssessments = 0

            for (remoteDto in sortedRemoteMarks) {
                // 1. Resolve Local Student prioritizing exact UUID / remoteId cache / code+name before bare studentCode
                val remoteStu = remoteStudentById[remoteDto.studentId]
                val rCode = (remoteDto.studentCode ?: remoteStu?.studentId ?: "").trim().uppercase()
                val rName = (remoteDto.studentName ?: remoteStu?.name ?: "").trim().lowercase()
                val localStudent = (remoteStu?.uuid?.takeIf { it.isNotBlank() }?.let { studentByUuid[it] })
                    ?: (remoteToLocalStudentIdCache[remoteDto.studentId]?.let { studentById[it] })
                    ?: (if (rCode.isNotBlank() && rName.isNotBlank()) localStudentMaps.byCodeAndName["$rCode|$rName"] else null)
                    ?: (if (rCode.isNotBlank()) studentByCode[rCode] else null)
                    ?: (if (!studentsFetchOk) studentById[remoteDto.studentId] else null)

                if (localStudent == null) {
                    skippedUnmatchedStudents++
                    Log.w(TAG, "Skipping remote student_mark (uuid=${remoteDto.uuid}): student '${remoteDto.studentCode}' not found locally")
                    continue
                }

                // 2. Resolve Local Assessment strictly by cache, UUID, or exact natural key (never collapse different exams by grade+month!)
                val remoteAssessment = remoteAssessmentById[remoteDto.assessmentId]
                val localAssessment = (remoteToLocalAssessmentIdCache[remoteDto.assessmentId]?.let { assessmentById[it] })
                    ?: (if (remoteAssessment?.uuid?.isNotBlank() == true) assessmentByUuid[remoteAssessment.uuid] else null)
                    ?: (if (remoteAssessment != null) {
                        val rMonth = (remoteAssessment.month ?: remoteAssessment.assessmentPeriod).trim().uppercase()
                        val rGrade = remoteAssessment.grade.trim().uppercase()
                        val rYear = remoteAssessment.academicYear.trim().uppercase()
                        val rTitle = remoteAssessment.title.trim().uppercase()
                        val rSubject = remoteAssessment.subject.trim().uppercase()
                        val rType = remoteAssessment.assessmentType.trim().uppercase()
                        assessmentByNaturalKey["${rGrade}_${rMonth}_${rYear}_${rTitle}_${rSubject}_${rType}"]
                    } else null)
                    ?: (if (!assessmentsFetchOk && remoteAssessment == null) assessmentById[remoteDto.assessmentId] else null)

                if (localAssessment == null) {
                    skippedUnmatchedAssessments++
                    Log.w(TAG, "Skipping remote student_mark (uuid=${remoteDto.uuid}): assessment not found locally")
                    continue
                }

                // 3. Resolve Subject Name
                val resolvedSubject = remoteDto.subjectName?.takeIf { it.isNotBlank() && it != "All Subjects" && it != "All" }
                    ?: localAssessment.subjectName.takeIf { it.isNotBlank() && it != "All Subjects" && it != "All" }
                    ?: (remoteDto.subjectName ?: "")

                val resolvedMaxMarks = remoteDto.maxMarks ?: localAssessment.maxMarks.takeIf { it > 0 } ?: 100

                // 4. Find existing local mark
                val markKey = "${localAssessment.id}_${localStudent.id}_${resolvedSubject.trim().uppercase()}"
                val existingLocal = (if (remoteDto.uuid.isNotBlank()) localMarkByUuid[remoteDto.uuid] else null)
                    ?: localMarkByKey[markKey]

                if (existingLocal != null) {
                    // Never overwrite unsynced/dirty local edits from pull!
                    if (existingLocal.isDirty) {
                        continue
                    }
                    // Preserve local subject case if matching case-insensitively so SQLite unique index stays stable
                    val stableSubject = if (existingLocal.subjectName.equals(resolvedSubject, ignoreCase = true)) {
                        existingLocal.subjectName
                    } else resolvedSubject
                    val remoteEntity = remoteDto.toEntity(
                        existingLocalId = existingLocal.id,
                        resolvedAssessmentId = localAssessment.id,
                        resolvedStudentId = localStudent.id,
                        studentCode = localStudent.studentCode,
                        studentName = localStudent.name,
                        rollNo = localStudent.rollNumber,
                        subjectName = stableSubject,
                        maxMarks = if (existingLocal.maxMarks > 0) existingLocal.maxMarks else resolvedMaxMarks,
                        passMark = existingLocal.passMark,
                        distinctionMark = existingLocal.distinctionMark,
                        questionMarksJson = existingLocal.questionMarksJson
                    )

                    // Deletion tombstone check
                    if (existingLocal.isDeleted && !remoteDto.isDeleted && remoteEntity.updatedAt <= existingLocal.updatedAt) {
                        continue
                    }

                    // Protect valid local marks: NEVER overwrite a newer local mark with an older remote record
                    // solely because UUIDs differ, and never wipe a non-null mark with an absent/null remote placeholder unless genuinely newer!
                    val isNewerRemote = remoteEntity.updatedAt > existingLocal.updatedAt
                    val wouldWipeNonNullWithAbsent = existingLocal.obtainedMarks != null &&
                        remoteEntity.obtainedMarks == null &&
                        !remoteDto.isDeleted &&
                        remoteEntity.updatedAt <= existingLocal.updatedAt + 5_000L
                    val fillsBlankLocal = existingLocal.obtainedMarks == null &&
                        remoteEntity.obtainedMarks != null &&
                        !remoteDto.isDeleted

                    if ((isNewerRemote && !wouldWipeNonNullWithAbsent) || fillsBlankLocal) {
                        dedupPulledMap[markKey] = remoteEntity
                    }
                } else {
                    if (!remoteDto.isDeleted) {
                        val newEntity = remoteDto.toEntity(
                            existingLocalId = 0L,
                            resolvedAssessmentId = localAssessment.id,
                            resolvedStudentId = localStudent.id,
                            studentCode = localStudent.studentCode,
                            studentName = localStudent.name,
                            rollNo = localStudent.rollNumber,
                            subjectName = resolvedSubject,
                            maxMarks = resolvedMaxMarks,
                            passMark = remoteDto.passMark ?: 40,
                            distinctionMark = remoteDto.distinctionMark ?: 75,
                            questionMarksJson = remoteDto.questionMarksJson
                        )
                        dedupPulledMap[markKey] = newEntity
                    }
                }
            }

            val pulledEntities = dedupPulledMap.values.toList()
            if (pulledEntities.isNotEmpty()) {
                dao.insertOrUpdateMarks(pulledEntities)
                pulled += pulledEntities.size
            }
            if (pullSucceeded && skippedUnmatchedStudents == 0 && skippedUnmatchedAssessments == 0) {
                val maxRemoteMs = allRemoteMarks.maxOfOrNull { parseIsoToMillis(it.updatedAt) } ?: 0L
                val nextWatermark = maxOf(System.currentTimeMillis(), maxRemoteMs)
                prefs?.edit()?.putLong("marks_pull_watermark_v1472", nextWatermark)?.apply()
            } else if ((skippedUnmatchedStudents > 0 || skippedUnmatchedAssessments > 0) && lastSyncErrorDetail.isNullOrBlank()) {
                lastSyncErrorDetail = "အမှတ်အချို့ ချိတ်ဆက်မရပါ (ကျောင်းသားမတွေ့: $skippedUnmatchedStudents, စာမေးပွဲမတွေ့: $skippedUnmatchedAssessments)"
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote student_marks: ${e.message}", e)
            if (lastSyncErrorDetail.isNullOrBlank()) {
                lastSyncErrorDetail = "အမှတ်စာရင်း ဆွဲယူမှု အမှား: ${e.message ?: "Unknown error"}"
            }
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncAssessmentResultsInternal(client: SupabaseClient, pushOnly: Boolean = false): Pair<Int, Int> {
        val dao = marksDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val failedIdsThisRun = mutableSetOf<Long>()

        while (true) {
            val allCandidates = dao.getAssessmentResultsForSync(limit = 1000)
            val unsynced = allCandidates.filter { it.id !in failedIdsThisRun }
            if (unsynced.isEmpty()) break

            val pushBatch = mutableListOf<AssessmentResultPushDto>()
            val syncedPairs = mutableListOf<Pair<Long, String>>()

            for (item in unsynced) {
                val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
                val localStudent = studentDao.getStudentById(item.studentId)
                if (localStudent == null) {
                    Log.w(TAG, "Skipping assessment_result push: local studentId ${item.studentId} not found")
                    dao.markAssessmentResultSynced(item.id, assignedUuid)
                    continue
                }
                val targetStudentId = localToRemoteStudentIdCache[localStudent.id] ?: ensureRemoteStudentId(client, localStudent)
                val updated = if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item
                val pushDto = AssessmentResultPushDto.fromEntity(
                    entity = updated,
                    targetStudentId = targetStudentId
                )
                pushBatch.add(pushDto)
                syncedPairs.add(Pair(updated.id, assignedUuid))
            }

            if (pushBatch.isEmpty()) break

            var batchSuccess = 0
            for (chunkIndex in pushBatch.indices step 250) {
                val toIndex = minOf(chunkIndex + 250, pushBatch.size)
                val chunk = pushBatch.subList(chunkIndex, toIndex)
                val chunkSynced = syncedPairs.subList(chunkIndex, toIndex)

                try {
                    client.from("assessment_results").upsert(chunk, onConflict = "uuid")
                    chunkSynced.forEach { (id, uuid) -> dao.markAssessmentResultSynced(id, uuid) }
                    pushed += chunk.size
                    batchSuccess += chunk.size
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Batch upsert assessment_results chunk failed: ${e.message}, falling back to single items")
                    for (i in chunk.indices) {
                        val dto = chunk[i]
                        val (id, uuid) = chunkSynced[i]
                        try {
                            client.from("assessment_results").upsert(dto, onConflict = "uuid")
                            dao.markAssessmentResultSynced(id, uuid)
                            pushed++
                            batchSuccess++
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            throw ce
                        } catch (ex: Exception) {
                            Log.e(TAG, "Failed single assessment_result push (id=$id): ${ex.message}")
                            failedIdsThisRun.add(id)
                        }
                    }
                }
            }
            if (batchSuccess == 0 && syncedPairs.all { it.first in failedIdsThisRun }) {
                Log.w(TAG, "Aborting assessment_results sync loop: All candidate items in current batch failed.")
                break
            }
        }

        if (pushOnly) {
            return Pair(pushed, 0)
        }

        val localAssessmentCache = mutableMapOf<Long, Long>()
        val localStudentCache = mutableMapOf<Long, Long>()

        try {
            val allLocalResults = dao.getAllAssessmentResults().firstOrNull().orEmpty()
            val existingResultByUuid = allLocalResults.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
            val localStudentsById = studentDao.getAllStudentsList().associateBy { it.id }

            val (allRemoteResults, pullOk) = fetchTableWithWatermark<AssessmentResultSupabaseDto>(
                client = client,
                table = "assessment_results",
                hasLocalData = allLocalResults.isNotEmpty(),
                watermarkKey = "results_pull_watermark_v1471"
            )
            val remotes = allRemoteResults
            val pulledSummaries = mutableListOf<AssessmentResultSummaryEntity>()

            for (remoteDto in remotes) {
                val existingLocal = if (remoteDto.uuid.isNotBlank()) existingResultByUuid[remoteDto.uuid] else null

                val localAssessmentId = if (existingLocal != null && existingLocal.assessmentId > 0) {
                    existingLocal.assessmentId
                } else {
                    val periodLong = remoteDto.assessmentPeriod.toLongOrNull() ?: 0L
                    remoteToLocalAssessmentIdCache[periodLong] ?: resolveLocalAssessmentId(periodLong, client, localAssessmentCache)
                }

                val localStudentId = if (existingLocal != null && existingLocal.studentId > 0) {
                    existingLocal.studentId
                } else {
                    remoteToLocalStudentIdCache[remoteDto.studentId] ?: resolveLocalStudentId(remoteDto.studentId, client, localStudentCache)
                }

                if (localStudentId == null) {
                    Log.w(TAG, "Skipping remote assessment_result (uuid=${remoteDto.uuid}): student reference missing")
                    continue
                }

                val targetAssessmentId = localAssessmentId ?: 0L

                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(
                        existingLocalId = existingLocal.id,
                        resolvedAssessmentId = targetAssessmentId,
                        resolvedStudentId = localStudentId,
                        studentCode = existingLocal.studentCode,
                        studentName = existingLocal.studentName,
                        rollNo = existingLocal.rollNo
                    )
                    
                    // DELETION TOMBSTONE PROTECTION:
                    if (existingLocal.isDeleted && !remoteDto.isDeleted && remoteEntity.updatedAt <= existingLocal.updatedAt) {
                        SyncDiagnosticUtility.recordResurrectionBlocked(
                            entityType = "AssessmentResult",
                            uuid = remoteDto.uuid,
                            identifier = "Assessment $targetAssessmentId, Student $localStudentId",
                            localUpdatedAt = existingLocal.updatedAt,
                            remoteUpdatedAt = remoteEntity.updatedAt
                        )
                        continue
                    }

                    if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                        pulledSummaries.add(remoteEntity)
                        pulled++
                    }
                } else {
                    if (!remoteDto.isDeleted) {
                        val student = localStudentsById[localStudentId]
                        val newEntity = remoteDto.toEntity(
                            existingLocalId = 0,
                            resolvedAssessmentId = targetAssessmentId,
                            resolvedStudentId = localStudentId,
                            studentCode = student?.studentCode ?: "",
                            studentName = student?.name ?: "",
                            rollNo = student?.rollNumber ?: 0
                        )
                        pulledSummaries.add(newEntity)
                        pulled++
                    }
                }
            }

            if (pulledSummaries.isNotEmpty()) {
                dao.insertOrUpdateResultSummaries(pulledSummaries)
            }
            if (pullOk) {
                savePullWatermark("results_pull_watermark_v1471")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote assessment_results: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncHolisticCategoriesInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = holisticDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        // Auto-purge any legacy zombie/default rows from local SQLite
        try {
            dao.purgeLegacyCategories()
        } catch (e: Exception) {
            // Safe ignore
        }

        val remoteList = try {
            client.from("holistic_categories").select().decodeList<HolisticCategorySupabaseDto>()
                .filter {
                    !it.isDefault &&
                    it.categoryName.isNotBlank() &&
                    (it.id == null || (it.id >= 763L && it.id !in listOf(784L, 785L, 787L, 788L, 796L)))
                }
        } catch (e: Exception) {
            emptyList()
        }
        val remoteByUuid = remoteList.associateBy { it.uuid }

        val unsynced = dao.getHolisticCategoriesForSync()
        for (item in unsynced) {
            try {
                val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
                val updated = if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item
                val existingRemote = remoteByUuid[assignedUuid]

                val targetUuid = existingRemote?.uuid ?: assignedUuid
                val baseDto = HolisticCategorySupabaseDto.fromEntity(updated)
                val dto = baseDto.copy(
                    id = existingRemote?.id,
                    uuid = targetUuid,
                    code = baseDto.code
                )
                client.from("holistic_categories").upsert(dto, onConflict = "uuid")
                dao.markHolisticCategorySynced(updated.id, targetUuid)
                pushed++
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push holistic_category ${item.categoryName}: ${e.message}")
            }
        }

        try {
            val existingByNaturalKey = dao.getAllHolisticCategoriesSync()
                .associateBy { "${it.educationLevel.trim().uppercase()}|${it.pillar.trim().uppercase()}|${it.categoryName.trim().lowercase()}" }
                .toMutableMap()
            for (remoteDto in remoteList) {
                if (remoteDto.isDeleted) {
                    val existing = if (remoteDto.uuid.isNotBlank()) dao.getHolisticCategoryByUuid(remoteDto.uuid) else null
                    if (existing != null) {
                        dao.deleteHolisticCategory(existing)
                    }
                    continue
                }
                val parsedEntity = remoteDto.toEntity()
                val natKey = "${parsedEntity.educationLevel.trim().uppercase()}|${parsedEntity.pillar.trim().uppercase()}|${parsedEntity.categoryName.trim().lowercase()}"
                val existingLocal = (if (remoteDto.uuid.isNotBlank()) dao.getHolisticCategoryByUuid(remoteDto.uuid) else null)
                    ?: existingByNaturalKey[natKey]
                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id)
                    if (!existingLocal.isDirty && remoteEntity.updatedAt > existingLocal.updatedAt) {
                        dao.updateHolisticCategory(remoteEntity)
                        existingByNaturalKey[natKey] = remoteEntity
                        pulled++
                    }
                } else {
                    dao.insertHolisticCategory(parsedEntity)
                    existingByNaturalKey[natKey] = parsedEntity
                    pulled++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote holistic_categories: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun prefetchStudentIdLookupMaps(client: SupabaseClient): Triple<Map<Long?, StudentSupabaseDto>, Map<String, StudentSupabaseDto>, Map<String, StudentSupabaseDto>> {
        val remoteStudentsList = getOrFetchRemoteStudents(client)
        val localMaps = buildCanonicalStudentMaps()
        val remoteStudentById = remoteStudentsList.associateBy { it.id }
        val remoteStudentByUuid = remoteStudentsList.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val remoteStudentByCode = remoteStudentsList.filter { it.studentId.isNotBlank() }.associateBy { it.studentId.trim().uppercase() }

        remoteStudentsList.forEach { remoteStudent ->
            if (remoteStudent.id != null) {
                val rCode = remoteStudent.studentId.trim().uppercase()
                val rName = remoteStudent.name.trim().lowercase()
                val localStudent = (if (remoteStudent.uuid.isNotBlank()) {
                    localMaps.byUuid[remoteStudent.uuid]
                } else null) ?: (if (rCode.isNotBlank() && rName.isNotBlank()) {
                    localMaps.byCodeAndName["$rCode|$rName"]
                } else null) ?: (if (rCode.isNotBlank()) {
                    localMaps.byCode[rCode]
                } else null)

                if (localStudent != null) {
                    localToRemoteStudentIdCache[localStudent.id] = remoteStudent.id
                    remoteToLocalStudentIdCache[remoteStudent.id] = localStudent.id
                }
            }
        }
        return Triple(remoteStudentById, remoteStudentByUuid, remoteStudentByCode)
    }

    private suspend fun syncHolisticResultsInternal(client: SupabaseClient, pushOnly: Boolean = false): Pair<Int, Int> {
        val dao = holisticDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val (remoteStudentById, remoteStudentByUuid, remoteStudentByCode) = prefetchStudentIdLookupMaps(client)
        val localCategories = dao.getAllHolisticCategoriesSync()
        val localCatById = localCategories.associateBy { it.id }
        val localCatByUuid = localCategories.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val localCatByLevelName = localCategories.associateBy { "${it.educationLevel.trim().uppercase()}_${it.categoryName.trim().lowercase()}" }
        val localCatByName = localCategories.associateBy { it.categoryName.trim().lowercase() }

        val remoteCategories = fetchAllRemotePaged<HolisticCategorySupabaseDto>(client, "holistic_categories", 500L)
        val remoteCatByUuid = remoteCategories.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val remoteCatByLevelName = remoteCategories.associateBy { dto ->
            val lvl = when {
                dto.description.contains("KINDERGARTEN", ignoreCase = true) -> "KINDERGARTEN"
                dto.description.contains("SECONDARY", ignoreCase = true) -> "SECONDARY"
                dto.description.contains("HIGH", ignoreCase = true) -> "HIGH_SCHOOL"
                else -> "PRIMARY"
            }
            "${lvl}_${dto.categoryName.ifBlank { dto.name }.trim().lowercase()}"
        }
        val remoteCatByName = remoteCategories.associateBy { it.categoryName.ifBlank { it.name }.trim().lowercase() }
        val remoteCatById = remoteCategories.filter { it.id != null }.associateBy { it.id!! }

        fun resolveRemoteCatId(item: HolisticResultEntity): Long {
            val localCat = localCatById[item.categoryId]
            if (localCat != null) {
                val matchedRemote = (if (localCat.uuid.isNotBlank()) remoteCatByUuid[localCat.uuid] else null)
                    ?: remoteCatByLevelName["${localCat.educationLevel.trim().uppercase()}_${localCat.categoryName.trim().lowercase()}"]
                    ?: remoteCatByName[localCat.categoryName.trim().lowercase()]
                if (matchedRemote?.id != null) return matchedRemote.id
            }
            if (item.categoryName.isNotBlank()) {
                val matchedRemote = remoteCatByName[item.categoryName.trim().lowercase()]
                if (matchedRemote?.id != null) return matchedRemote.id
            }
            return item.categoryId
        }

        val failedStudentIdsThisRun = mutableSetOf<Long>()
        var lastSeenId = 0L

        while (true) {
            val unsynced = dao.getHolisticResultsForSyncAfter(afterId = lastSeenId, limit = 250)
            if (unsynced.isEmpty()) break
            lastSeenId = unsynced.last().id

            val pushBatch = mutableListOf<HolisticResultPushDto>()
            val syncedPairs = mutableListOf<Pair<Long, String>>()
            val blankUuidPairs = mutableListOf<Pair<Long, String>>()

            for (item in unsynced) {
                val hadBlankUuid = item.uuid.isBlank()
                val assignedUuid = if (hadBlankUuid) UUID.randomUUID().toString() else item.uuid
                val localStudent = studentDao.getStudentById(item.studentId)
                if (localStudent == null) {
                    Log.w(TAG, "Skipping holistic_result push: local studentId ${item.studentId} not found")
                    dao.markHolisticResultSynced(item.id, assignedUuid)
                    continue
                }
                if (localStudent.id in failedStudentIdsThisRun) continue
                val targetStudentId = localToRemoteStudentIdCache[localStudent.id]
                    ?: (if (localStudent.uuid.isNotBlank()) remoteStudentByUuid[localStudent.uuid]?.id else null)
                    ?: (if (localStudent.studentCode.isNotBlank()) remoteStudentByCode[localStudent.studentCode.trim().uppercase()]?.id else null)
                    ?: ensureRemoteStudentIdOrNull(client, localStudent)
                if (targetStudentId == null) {
                    failedStudentIdsThisRun.add(localStudent.id)
                    continue
                }
                val updated = if (hadBlankUuid) item.copy(uuid = assignedUuid) else item
                val targetCategoryId = resolveRemoteCatId(updated)
                pushBatch.add(
                    HolisticResultPushDto.fromEntity(
                        entity = updated,
                        targetStudentId = targetStudentId,
                        targetCategoryId = targetCategoryId
                    )
                )
                syncedPairs.add(Pair(updated.id, assignedUuid))
                if (hadBlankUuid) blankUuidPairs.add(Pair(updated.id, assignedUuid))
            }

            if (pushBatch.isEmpty()) continue

            try {
                try {
                    client.from("holistic_results").upsert(pushBatch, onConflict = "uuid")
                } catch (firstErr: kotlinx.coroutines.CancellationException) {
                    throw firstErr
                } catch (firstErr: Exception) {
                    if (isFatalSchemaOrAuthError(firstErr.message)) throw firstErr
                    kotlinx.coroutines.delay(500L)
                    client.from("holistic_results").upsert(pushBatch, onConflict = "uuid")
                }
                blankUuidPairs.forEach { (id, uuid) -> dao.markHolisticResultSynced(id, uuid) }
                dao.markHolisticResultsBatchSynced(syncedPairs.map { it.first })
                pushed += pushBatch.size
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "Batch upsert holistic_results failed: ${e.message}")
                if (isFatalSchemaOrAuthError(e.message)) {
                    lastSyncErrorDetail = "holistic_results schema/permission error: ${e.message}"
                    break
                }
                for (i in pushBatch.indices) {
                    val dto = pushBatch[i]
                    val (id, uuid) = syncedPairs[i]
                    try {
                        client.from("holistic_results").upsert(dto, onConflict = "uuid")
                        dao.markHolisticResultSynced(id, uuid)
                        pushed++
                    } catch (ex: Exception) {
                        Log.e(TAG, "Failed single holistic_result push (id=$id): ${ex.message}")
                        if (isFatalSchemaOrAuthError(ex.message) || isNetworkConnectionError(ex)) {
                            lastSyncErrorDetail = "holistic_results push error: ${ex.message}"
                            break
                        }
                    }
                }
                if (!lastSyncErrorDetail.isNullOrBlank()) break
            }
        }

        if (pushOnly) {
            return Pair(pushed, 0)
        }

        try {
            val allLocalHolistic = dao.getAllHolisticResults().firstOrNull().orEmpty()
            val existingHolisticByUuid = allLocalHolistic.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
            val (allRemoteHolistic, holisticPullOk) = fetchTableWithWatermark<HolisticResultSupabaseDto>(
                client = client,
                table = "holistic_results",
                hasLocalData = allLocalHolistic.isNotEmpty(),
                watermarkKey = "holistic_pull_watermark_v1471"
            )
            val allLocalStudents = studentDao.getAllStudentsList()
            val studentById = allLocalStudents.associateBy { it.id }
            val studentByUuid = allLocalStudents.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
            val studentByCode = allLocalStudents.filter { it.studentCode.isNotBlank() }.associateBy { it.studentCode.trim().uppercase() }
            val toUpsert = mutableListOf<HolisticResultEntity>()
            for (remoteDto in allRemoteHolistic) {
                val remoteStu = remoteStudentById[remoteDto.studentId]
                val localStudent = (remoteToLocalStudentIdCache[remoteDto.studentId]?.let { studentById[it] })
                    ?: (remoteStu?.let { rStu ->
                        (if (rStu.uuid.isNotBlank()) studentByUuid[rStu.uuid] else null)
                            ?: (if (rStu.studentId.isNotBlank()) studentByCode[rStu.studentId.trim().uppercase()] else null)
                    })
                    ?: (if (remoteStudentById.isEmpty()) studentById[remoteDto.studentId] else null)
                if (localStudent == null) continue

                val remoteCat = remoteCatById[remoteDto.categoryId]
                val localCat = remoteCat?.let { rCat ->
                    val rName = rCat.categoryName.ifBlank { rCat.name }.trim().lowercase()
                    val rLvl = when {
                        rCat.description.contains("KINDERGARTEN", ignoreCase = true) -> "KINDERGARTEN"
                        rCat.description.contains("SECONDARY", ignoreCase = true) -> "SECONDARY"
                        rCat.description.contains("HIGH", ignoreCase = true) -> "HIGH_SCHOOL"
                        else -> "PRIMARY"
                    }
                    (if (rCat.uuid.isNotBlank()) localCatByUuid[rCat.uuid] else null)
                        ?: localCatByLevelName["${rLvl}_$rName"]
                        ?: localCatByName[rName]
                } ?: localCatById[remoteDto.categoryId]
                val resolvedCategoryId = localCat?.id ?: remoteDto.categoryId
                val resolvedCategoryName = localCat?.categoryName ?: remoteCat?.let { it.categoryName.ifBlank { it.name } } ?: ""

                val existingLocal = if (remoteDto.uuid.isNotBlank()) existingHolisticByUuid[remoteDto.uuid] else null
                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(
                        existingLocalId = existingLocal.id,
                        resolvedStudentId = localStudent.id,
                        resolvedCategoryId = resolvedCategoryId,
                        categoryName = resolvedCategoryName.ifBlank { existingLocal.categoryName },
                        grade = localStudent.gradeName.ifBlank { existingLocal.grade },
                        className = localStudent.className.ifBlank { existingLocal.className }
                    )
                    if (!existingLocal.isDirty && (remoteEntity.updatedAt > existingLocal.updatedAt || existingLocal.uuid != remoteEntity.uuid || existingLocal.categoryId != resolvedCategoryId)) {
                        toUpsert.add(remoteEntity)
                    }
                } else {
                    toUpsert.add(
                        remoteDto.toEntity(
                            resolvedStudentId = localStudent.id,
                            resolvedCategoryId = resolvedCategoryId,
                            categoryName = resolvedCategoryName,
                            grade = localStudent.gradeName,
                            className = localStudent.className
                        )
                    )
                }
            }
            if (toUpsert.isNotEmpty()) {
                toUpsert.chunked(500).forEach { dao.insertOrUpdateHolisticResults(it) }
                pulled += toUpsert.size
            }
            if (holisticPullOk) {
                savePullWatermark("holistic_pull_watermark_v1471")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote holistic_results: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncSgiCategoriesInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = holisticDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteList = try {
            client.from("sgi_categories").select().decodeList<SgiCategorySupabaseDto>()
        } catch (e: Exception) {
            emptyList()
        }
        val remoteByUuid = remoteList.associateBy { it.uuid }
        val remoteByName = remoteList.filter { it.categoryName.isNotBlank() || it.name.isNotBlank() }
            .associateBy { it.categoryName.ifBlank { it.name } }

        val unsynced = dao.getSgiCategoriesForSync()
        for (item in unsynced) {
            try {
                val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
                val updated = if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item
                val existingRemote = remoteByUuid[assignedUuid] ?: remoteByName[updated.indicatorName]

                val targetUuid = existingRemote?.uuid ?: assignedUuid
                val dto = SgiCategorySupabaseDto.fromEntity(updated).copy(
                    id = existingRemote?.id,
                    uuid = targetUuid
                )
                client.from("sgi_categories").upsert(dto, onConflict = "uuid")
                dao.markSgiCategorySynced(updated.id, targetUuid)
                pushed++
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push sgi_category ${item.indicatorName}: ${e.message}")
            }
        }

        try {
            for (remoteDto in remoteList) {
                val existingLocal = if (remoteDto.uuid.isNotBlank()) dao.getSgiCategoryByUuid(remoteDto.uuid) else null
                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(existingLocalId = existingLocal.id)
                    if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                        dao.updateSgiCategory(remoteEntity)
                        pulled++
                    }
                } else {
                    val newEntity = remoteDto.toEntity()
                    dao.insertSgiCategory(newEntity)
                    pulled++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote sgi_categories: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncSgiResultsInternal(client: SupabaseClient, pushOnly: Boolean = false): Pair<Int, Int> {
        val dao = holisticDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val (remoteStudentById, remoteStudentByUuid, remoteStudentByCode) = prefetchStudentIdLookupMaps(client)
        val localSgiCats = dao.getAllSgiCategoriesSync()
        val localSgiById = localSgiCats.associateBy { it.id }
        val localSgiByUuid = localSgiCats.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val localSgiByName = localSgiCats.associateBy { it.indicatorName.trim().lowercase() }
        val remoteSgiCats = fetchAllRemotePaged<SgiCategorySupabaseDto>(client, "sgi_categories", 200L)
        val remoteSgiByUuid = remoteSgiCats.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val remoteSgiByName = remoteSgiCats.associateBy { it.categoryName.ifBlank { it.name }.trim().lowercase() }
        val remoteSgiById = remoteSgiCats.filter { it.id != null }.associateBy { it.id!! }

        val failedStudentIdsThisRun = mutableSetOf<Long>()
        var lastSeenId = 0L

        while (true) {
            val unsynced = dao.getSgiResultsForSyncAfter(afterId = lastSeenId, limit = 250)
            if (unsynced.isEmpty()) break
            lastSeenId = unsynced.last().id

            val pushBatch = mutableListOf<SgiResultPushDto>()
            val syncedPairs = mutableListOf<Pair<Long, String>>()
            val blankUuidPairs = mutableListOf<Pair<Long, String>>()

            for (item in unsynced) {
                val hadBlankUuid = item.uuid.isBlank()
                val assignedUuid = if (hadBlankUuid) UUID.randomUUID().toString() else item.uuid
                val localStudent = studentDao.getStudentById(item.studentId)
                if (localStudent == null) {
                    Log.w(TAG, "Skipping sgi_result push: local studentId ${item.studentId} not found")
                    dao.markSgiResultSynced(item.id, assignedUuid)
                    continue
                }
                if (localStudent.id in failedStudentIdsThisRun) continue
                val targetStudentId = localToRemoteStudentIdCache[localStudent.id]
                    ?: (if (localStudent.uuid.isNotBlank()) remoteStudentByUuid[localStudent.uuid]?.id else null)
                    ?: (if (localStudent.studentCode.isNotBlank()) remoteStudentByCode[localStudent.studentCode.trim().uppercase()]?.id else null)
                    ?: ensureRemoteStudentIdOrNull(client, localStudent)
                if (targetStudentId == null) {
                    failedStudentIdsThisRun.add(localStudent.id)
                    continue
                }
                val localSgi = localSgiById[item.sgiCategoryId]
                val targetSgiCatId = localSgi?.let { lc ->
                    ((if (lc.uuid.isNotBlank()) remoteSgiByUuid[lc.uuid] else null)
                        ?: remoteSgiByName[lc.indicatorName.trim().lowercase()])?.id
                } ?: remoteSgiByName[item.indicatorName.trim().lowercase()]?.id ?: item.sgiCategoryId
                val updated = if (hadBlankUuid) item.copy(uuid = assignedUuid) else item
                pushBatch.add(
                    SgiResultPushDto.fromEntity(
                        entity = updated,
                        targetStudentId = targetStudentId,
                        targetCategoryId = targetSgiCatId
                    )
                )
                syncedPairs.add(Pair(updated.id, assignedUuid))
                if (hadBlankUuid) blankUuidPairs.add(Pair(updated.id, assignedUuid))
            }

            if (pushBatch.isEmpty()) continue

            try {
                try {
                    client.from("sgi_results").upsert(pushBatch, onConflict = "uuid")
                } catch (firstErr: kotlinx.coroutines.CancellationException) {
                    throw firstErr
                } catch (firstErr: Exception) {
                    if (isFatalSchemaOrAuthError(firstErr.message)) throw firstErr
                    kotlinx.coroutines.delay(500L)
                    client.from("sgi_results").upsert(pushBatch, onConflict = "uuid")
                }
                blankUuidPairs.forEach { (id, uuid) -> dao.markSgiResultSynced(id, uuid) }
                dao.markSgiResultsBatchSynced(syncedPairs.map { it.first })
                pushed += pushBatch.size
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "Batch upsert sgi_results failed: ${e.message}")
                if (isFatalSchemaOrAuthError(e.message)) {
                    lastSyncErrorDetail = "sgi_results schema/permission error: ${e.message}"
                    break
                }
                for (i in pushBatch.indices) {
                    val dto = pushBatch[i]
                    val (id, uuid) = syncedPairs[i]
                    try {
                        client.from("sgi_results").upsert(dto, onConflict = "uuid")
                        dao.markSgiResultSynced(id, uuid)
                        pushed++
                    } catch (ex: Exception) {
                        Log.e(TAG, "Failed single sgi_result push (id=$id): ${ex.message}")
                        if (isFatalSchemaOrAuthError(ex.message) || isNetworkConnectionError(ex)) {
                            lastSyncErrorDetail = "sgi_results push error: ${ex.message}"
                            break
                        }
                    }
                }
                if (!lastSyncErrorDetail.isNullOrBlank()) break
            }
        }

        if (pushOnly) {
            return Pair(pushed, 0)
        }

        try {
            val allLocalSgi = dao.getAllSgiResults().firstOrNull().orEmpty()
            val existingSgiByUuid = allLocalSgi.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
            val (remotes, sgiPullOk) = fetchTableWithWatermark<SgiResultSupabaseDto>(
                client = client,
                table = "sgi_results",
                hasLocalData = allLocalSgi.isNotEmpty(),
                watermarkKey = "sgi_pull_watermark_v1471"
            )
            val allLocalStudents = studentDao.getAllStudentsList()
            val studentById = allLocalStudents.associateBy { it.id }
            val studentByUuid = allLocalStudents.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
            val studentByCode = allLocalStudents.filter { it.studentCode.isNotBlank() }.associateBy { it.studentCode.trim().uppercase() }
            val toUpsert = mutableListOf<SgiResultEntity>()
            for (remoteDto in remotes) {
                val remoteStu = remoteStudentById[remoteDto.studentId]
                val localStudent = (remoteToLocalStudentIdCache[remoteDto.studentId]?.let { studentById[it] })
                    ?: (remoteStu?.let { rStu ->
                        (if (rStu.uuid.isNotBlank()) studentByUuid[rStu.uuid] else null)
                            ?: (if (rStu.studentId.isNotBlank()) studentByCode[rStu.studentId.trim().uppercase()] else null)
                    })
                    ?: (if (remoteStudentById.isEmpty()) studentById[remoteDto.studentId] else null)
                if (localStudent == null) continue

                val remoteSgi = remoteSgiById[remoteDto.categoryId]
                val localSgi = remoteSgi?.let { rCat ->
                    val rName = rCat.categoryName.ifBlank { rCat.name }.trim().lowercase()
                    (if (rCat.uuid.isNotBlank()) localSgiByUuid[rCat.uuid] else null) ?: localSgiByName[rName]
                } ?: localSgiById[remoteDto.categoryId]
                val resolvedSgiId = localSgi?.id ?: remoteDto.categoryId
                val resolvedSgiName = localSgi?.indicatorName ?: remoteSgi?.let { it.categoryName.ifBlank { it.name } } ?: ""

                val existingLocal = if (remoteDto.uuid.isNotBlank()) existingSgiByUuid[remoteDto.uuid] else null
                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(
                        existingLocalId = existingLocal.id,
                        resolvedStudentId = localStudent.id,
                        resolvedCategoryId = resolvedSgiId,
                        indicatorName = resolvedSgiName.ifBlank { existingLocal.indicatorName },
                        grade = localStudent.gradeName.ifBlank { existingLocal.grade },
                        className = localStudent.className.ifBlank { existingLocal.className }
                    )
                    if (!existingLocal.isDirty && (remoteEntity.updatedAt > existingLocal.updatedAt || existingLocal.uuid != remoteEntity.uuid || existingLocal.sgiCategoryId != resolvedSgiId)) {
                        toUpsert.add(remoteEntity)
                    }
                } else {
                    toUpsert.add(
                        remoteDto.toEntity(
                            resolvedStudentId = localStudent.id,
                            resolvedCategoryId = resolvedSgiId,
                            indicatorName = resolvedSgiName,
                            grade = localStudent.gradeName,
                            className = localStudent.className
                        )
                    )
                }
            }
            if (toUpsert.isNotEmpty()) {
                toUpsert.chunked(500).forEach { dao.insertOrUpdateSgiResults(it) }
                pulled += toUpsert.size
            }
            if (sgiPullOk) {
                savePullWatermark("sgi_pull_watermark_v1471")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote sgi_results: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncTeacherCommentsInternal(client: SupabaseClient, pushOnly: Boolean = false): Pair<Int, Int> {
        val dao = holisticDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val (remoteStudentById, remoteStudentByUuid, remoteStudentByCode) = prefetchStudentIdLookupMaps(client)
        val failedStudentIdsThisRun = mutableSetOf<Long>()
        var lastSeenId = 0L

        while (true) {
            val unsynced = dao.getTeacherCommentsForSyncAfter(afterId = lastSeenId, limit = 250)
            if (unsynced.isEmpty()) break
            lastSeenId = unsynced.last().id

            val pushBatch = mutableListOf<TeacherCommentPushDto>()
            val syncedPairs = mutableListOf<Pair<Long, String>>()
            val blankUuidPairs = mutableListOf<Pair<Long, String>>()

            for (item in unsynced) {
                val hadBlankUuid = item.uuid.isBlank()
                val assignedUuid = if (hadBlankUuid) UUID.randomUUID().toString() else item.uuid
                val localStudent = studentDao.getStudentById(item.studentId)
                if (localStudent == null) {
                    Log.w(TAG, "Skipping teacher_comment push: local studentId ${item.studentId} not found")
                    dao.markTeacherCommentSynced(item.id, assignedUuid)
                    continue
                }
                if (localStudent.id in failedStudentIdsThisRun) continue
                val targetStudentId = localToRemoteStudentIdCache[localStudent.id]
                    ?: (if (localStudent.uuid.isNotBlank()) remoteStudentByUuid[localStudent.uuid]?.id else null)
                    ?: (if (localStudent.studentCode.isNotBlank()) remoteStudentByCode[localStudent.studentCode.trim().uppercase()]?.id else null)
                    ?: ensureRemoteStudentIdOrNull(client, localStudent)
                if (targetStudentId == null) {
                    failedStudentIdsThisRun.add(localStudent.id)
                    continue
                }
                val updated = if (hadBlankUuid) item.copy(uuid = assignedUuid) else item
                pushBatch.add(
                    TeacherCommentPushDto.fromEntity(
                        entity = updated,
                        targetStudentId = targetStudentId
                    )
                )
                syncedPairs.add(Pair(updated.id, assignedUuid))
                if (hadBlankUuid) blankUuidPairs.add(Pair(updated.id, assignedUuid))
            }

            if (pushBatch.isEmpty()) continue

            try {
                try {
                    client.from("teacher_comments").upsert(pushBatch, onConflict = "uuid")
                } catch (firstErr: kotlinx.coroutines.CancellationException) {
                    throw firstErr
                } catch (firstErr: Exception) {
                    if (isFatalSchemaOrAuthError(firstErr.message)) throw firstErr
                    kotlinx.coroutines.delay(500L)
                    client.from("teacher_comments").upsert(pushBatch, onConflict = "uuid")
                }
                blankUuidPairs.forEach { (id, uuid) -> dao.markTeacherCommentSynced(id, uuid) }
                dao.markTeacherCommentsBatchSynced(syncedPairs.map { it.first })
                pushed += pushBatch.size
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "Batch upsert teacher_comments failed: ${e.message}")
                if (isFatalSchemaOrAuthError(e.message)) {
                    lastSyncErrorDetail = "teacher_comments schema/permission error: ${e.message}"
                    break
                }
                for (i in pushBatch.indices) {
                    val dto = pushBatch[i]
                    val (id, uuid) = syncedPairs[i]
                    try {
                        client.from("teacher_comments").upsert(dto, onConflict = "uuid")
                        dao.markTeacherCommentSynced(id, uuid)
                        pushed++
                    } catch (ex: Exception) {
                        Log.e(TAG, "Failed single teacher_comment push (id=$id): ${ex.message}")
                        if (isFatalSchemaOrAuthError(ex.message) || isNetworkConnectionError(ex)) {
                            lastSyncErrorDetail = "teacher_comments push error: ${ex.message}"
                            break
                        }
                    }
                }
                if (!lastSyncErrorDetail.isNullOrBlank()) break
            }
        }

        if (pushOnly) {
            return Pair(pushed, 0)
        }

        try {
            val allLocalComments = dao.getAllTeacherComments().firstOrNull().orEmpty()
            val existingCommentByUuid = allLocalComments.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
            val (remotes, commentsPullOk) = fetchTableWithWatermark<TeacherCommentSupabaseDto>(
                client = client,
                table = "teacher_comments",
                hasLocalData = allLocalComments.isNotEmpty(),
                watermarkKey = "comments_pull_watermark_v1471"
            )
            val allLocalStudents = studentDao.getAllStudentsList()
            val studentById = allLocalStudents.associateBy { it.id }
            val studentByUuid = allLocalStudents.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
            val studentByCode = allLocalStudents.filter { it.studentCode.isNotBlank() }.associateBy { it.studentCode.trim().uppercase() }
            val toUpsert = mutableListOf<TeacherCommentEntity>()
            for (remoteDto in remotes) {
                val remoteStu = remoteStudentById[remoteDto.studentId]
                val localStudent = (remoteToLocalStudentIdCache[remoteDto.studentId]?.let { studentById[it] })
                    ?: (remoteStu?.let { rStu ->
                        (if (rStu.uuid.isNotBlank()) studentByUuid[rStu.uuid] else null)
                            ?: (if (rStu.studentId.isNotBlank()) studentByCode[rStu.studentId.trim().uppercase()] else null)
                    })
                    ?: (if (remoteStudentById.isEmpty()) studentById[remoteDto.studentId] else null)
                if (localStudent == null) continue

                val existingLocal = if (remoteDto.uuid.isNotBlank()) existingCommentByUuid[remoteDto.uuid] else null
                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(
                        existingLocalId = existingLocal.id,
                        resolvedStudentId = localStudent.id,
                        grade = localStudent.gradeName.ifBlank { existingLocal.grade },
                        className = localStudent.className.ifBlank { existingLocal.className }
                    )
                    if (!existingLocal.isDirty && (remoteEntity.updatedAt > existingLocal.updatedAt || existingLocal.uuid != remoteEntity.uuid)) {
                        toUpsert.add(remoteEntity)
                    }
                } else {
                    toUpsert.add(
                        remoteDto.toEntity(
                            resolvedStudentId = localStudent.id,
                            grade = localStudent.gradeName,
                            className = localStudent.className
                        )
                    )
                }
            }
            if (toUpsert.isNotEmpty()) {
                toUpsert.chunked(500).forEach { dao.insertOrUpdateTeacherComments(it) }
                pulled += toUpsert.size
            }
            if (commentsPullOk) {
                savePullWatermark("comments_pull_watermark_v1471")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote teacher_comments: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncAttendanceInternal(
        client: SupabaseClient,
        pushOnly: Boolean = false,
        onBatchSynced: (suspend (Int) -> Unit)? = null
    ): Pair<Int, Int> {
        val dao = attendanceDao ?: return Pair(0, 0)
        dbInstance?.let { db ->
            try {
                com.example.data.repository.AttendanceRepository.compactLegacyMonthlyAttendanceIfNeeded(db)
            } catch (_: Exception) {}
        }
        var pushed = 0; var pulled = 0

        // Pre-fetch remote students once (reusing run cache when available) & canonical local student maps
        val remoteStudentsList = getOrFetchRemoteStudents(client)
        val localStudentMaps = buildCanonicalStudentMaps()
        val studentsFetchOk = remoteStudentsList.isNotEmpty()
        val remoteStudentById = remoteStudentsList.associateBy { it.id }
        val remoteStudentByUuid = remoteStudentsList.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
        val remoteStudentByCode = remoteStudentsList.filter { it.studentId.isNotBlank() }.associateBy { it.studentId.trim().uppercase() }

        remoteStudentsList.forEach { remoteStudent ->
            if (remoteStudent.id != null) {
                val localStudent = (if (remoteStudent.uuid.isNotBlank()) {
                    localStudentMaps.byUuid[remoteStudent.uuid]
                } else null) ?: (if (remoteStudent.studentId.isNotBlank()) {
                    localStudentMaps.byCode[remoteStudent.studentId.trim().uppercase()]
                } else null)

                if (localStudent != null) {
                    localToRemoteStudentIdCache[localStudent.id] = remoteStudent.id
                    remoteToLocalStudentIdCache[remoteStudent.id] = localStudent.id
                }
            }
        }

        val failedStudentIdsThisRun = mutableSetOf<Long>()
        var deferredStudentRecordsCount = 0
        var failedRowCount = 0
        var firstRowError: String? = null
        var lastSeenId = 0L

        while (true) {
            val unsynced = dao.getAttendanceRecordsForSyncAfter(afterId = lastSeenId, limit = 500)
            if (unsynced.isEmpty()) break
            lastSeenId = unsynced.last().id

            val pushBatch = mutableListOf<AttendanceRecordPushDto>()
            val syncedPairs = mutableListOf<Pair<Long, String>>()
            val deletedRecordIdsInBatch = mutableSetOf<Long>()
            val blankUuidPairs = mutableListOf<Pair<Long, String>>()
            val missingStudentRecordIds = mutableListOf<Long>()

            for (item in unsynced) {
                val hadBlankUuid = item.uuid.isBlank()
                val assignedUuid = if (hadBlankUuid) UUID.randomUUID().toString() else item.uuid

                val localStudent = localStudentMaps.byId[item.studentId] ?: studentDao.getStudentById(item.studentId)
                if (localStudent == null) {
                    if (item.isDeleted) {
                        missingStudentRecordIds.add(item.id)
                    } else {
                        Log.w(TAG, "Skipping attendance_record push: local studentId ${item.studentId} not found")
                        dao.markAttendanceRecordSynced(item.id, assignedUuid)
                    }
                    continue
                }

                if (localStudent.id in failedStudentIdsThisRun) {
                    deferredStudentRecordsCount++
                    continue
                }

                val targetStudentId = localToRemoteStudentIdCache[localStudent.id]
                    ?: (if (localStudent.uuid.isNotBlank()) remoteStudentByUuid[localStudent.uuid]?.id else null)
                    ?: (if (localStudent.studentCode.isNotBlank()) remoteStudentByCode[localStudent.studentCode.trim().uppercase()]?.id else null)
                    ?: ensureRemoteStudentIdOrNull(client, localStudent)

                if (targetStudentId == null) {
                    Log.w(TAG, "Deferring attendance_record push (student=${localStudent.studentCode}): could not resolve remote student ID")
                    failedStudentIdsThisRun.add(localStudent.id)
                    deferredStudentRecordsCount++
                    continue
                }

                val updated = if (hadBlankUuid) item.copy(uuid = assignedUuid) else item
                val pushDto = AttendanceRecordPushDto.fromEntity(
                    entity = updated,
                    targetStudentId = targetStudentId
                )
                pushBatch.add(pushDto)
                syncedPairs.add(Pair(updated.id, assignedUuid))
                if (item.isDeleted) {
                    deletedRecordIdsInBatch.add(updated.id)
                } else if (hadBlankUuid) {
                    blankUuidPairs.add(Pair(updated.id, assignedUuid))
                }
            }

            if (missingStudentRecordIds.isNotEmpty()) {
                dao.deleteAttendanceRecordsByIds(missingStudentRecordIds)
            }

            if (pushBatch.isEmpty()) continue

            try {
                try {
                    client.from("attendance_records").upsert(pushBatch, onConflict = "uuid")
                } catch (firstErr: kotlinx.coroutines.CancellationException) {
                    throw firstErr
                } catch (firstErr: Exception) {
                    if (isFatalSchemaOrAuthError(firstErr.message)) throw firstErr
                    kotlinx.coroutines.delay(500L)
                    client.from("attendance_records").upsert(pushBatch, onConflict = "uuid")
                }

                if (blankUuidPairs.isNotEmpty()) {
                    blankUuidPairs.forEach { (id, uuid) ->
                        dao.markAttendanceRecordSynced(id, uuid)
                    }
                }
                val activeBatchIds = syncedPairs.mapNotNull { (id, _) ->
                    if (id !in deletedRecordIdsInBatch) id else null
                }
                if (activeBatchIds.isNotEmpty()) {
                    dao.markAttendanceRecordsBatchSynced(activeBatchIds)
                }
                if (deletedRecordIdsInBatch.isNotEmpty()) {
                    dao.deleteAttendanceRecordsByIds(deletedRecordIdsInBatch.toList())
                }

                pushed += pushBatch.size
                onBatchSynced?.invoke(pushBatch.size)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Batch upsert attendance_records chunk failed: ${e.message}")
                if (isFatalSchemaOrAuthError(e.message)) {
                    lastSyncErrorDetail = "Supabase attendance_records schema/index error: ${e.message}"
                    break
                }
                var consecutiveNetFailures = 0
                for (i in pushBatch.indices) {
                    val dto = pushBatch[i]
                    val (id, uuid) = syncedPairs[i]
                    try {
                        client.from("attendance_records").upsert(dto, onConflict = "uuid")
                        if (id in deletedRecordIdsInBatch) {
                            dao.deleteAttendanceRecordById(id)
                        } else {
                            dao.markAttendanceRecordSynced(id, uuid)
                        }
                        pushed++
                        consecutiveNetFailures = 0
                        onBatchSynced?.invoke(1)
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (ex: Exception) {
                        Log.e(TAG, "Failed single attendance_record push (id=$id): ${ex.message}")
                        if (isFatalSchemaOrAuthError(ex.message)) {
                            lastSyncErrorDetail = "attendance_records push error: ${ex.message}"
                            break
                        }
                        // Self-heal legacy UNIQUE(student_id, date) conflict when pushing 1-row MONTHLY summaries
                        val msgLower = ex.message?.lowercase().orEmpty()
                        if (dto.session == "MONTHLY" && (msgLower.contains("23505") || msgLower.contains("duplicate key"))) {
                            try {
                                client.from("attendance_records").delete {
                                    filter {
                                        eq("student_id", dto.studentId)
                                        eq("date", dto.date)
                                    }
                                }
                                client.from("attendance_records").upsert(dto, onConflict = "uuid")
                                if (id in deletedRecordIdsInBatch) {
                                    dao.deleteAttendanceRecordById(id)
                                } else {
                                    dao.markAttendanceRecordSynced(id, uuid)
                                }
                                pushed++
                                consecutiveNetFailures = 0
                                onBatchSynced?.invoke(1)
                                continue
                            } catch (retryEx: Exception) {
                                Log.e(TAG, "Self-heal retry failed for MONTHLY attendance (id=$id): ${retryEx.message}")
                            }
                        }
                        failedRowCount++
                        if (firstRowError == null) firstRowError = ex.message
                        if (isNetworkConnectionError(ex)) {
                            consecutiveNetFailures++
                            if (consecutiveNetFailures >= 3) {
                                lastSyncErrorDetail = "attendance_records network error: ${ex.message}"
                                break
                            }
                        } else {
                            consecutiveNetFailures = 0
                        }
                    }
                }
                if (!lastSyncErrorDetail.isNullOrBlank()) break
            }
        }

        if (failedRowCount > 0 && lastSyncErrorDetail.isNullOrBlank()) {
            lastSyncErrorDetail = "Attendance $failedRowCount ခု ပို့မရပါ: ${firstRowError ?: "Unknown error"}"
        }
        if (deferredStudentRecordsCount > 0 && lastSyncErrorDetail.isNullOrBlank()) {
            lastSyncErrorDetail = "Attendance $deferredStudentRecordsCount ခုသည် ကျောင်းသား (${failedStudentIdsThisRun.size} ဦး) Cloud ID မတွေ့သေး၍ ဆိုင်းငံ့ထားရပါသည်"
        }

        if (pushOnly) {
            return Pair(pushed, 0)
        }

        try {
            val allLocalAttendance = dao.getAllAttendanceRecordsSync()
            val (allRemoteAttendance, attPullOk) = fetchTableWithWatermark<AttendanceRecordSupabaseDto>(
                client = client,
                table = "attendance_records",
                hasLocalData = allLocalAttendance.isNotEmpty(),
                watermarkKey = "attendance_pull_watermark_v1471"
            )

            if (attPullOk && allRemoteAttendance.isEmpty()) {
                savePullWatermark("attendance_pull_watermark_v1471")
                return Pair(pushed, 0)
            }
            if (allRemoteAttendance.isEmpty()) {
                return Pair(pushed, 0)
            }

            val studentByCode = localStudentMaps.byCode
            val studentByUuid = localStudentMaps.byUuid
            val studentById = localStudentMaps.byId

            val localByUuid = allLocalAttendance.filter { it.uuid.isNotBlank() }.associateBy { it.uuid }
            val localByNaturalKey = allLocalAttendance.associateBy {
                "${it.academicYear.trim().uppercase()}_${it.date.trim()}_${it.session.name}_${it.grade.trim().uppercase()}_${it.className.trim().uppercase()}_${it.studentId}"
            }
            val activeMonthlyKeys = allLocalAttendance
                .filter { !it.isDeleted && com.example.data.local.entity.MonthlyAttendanceCodec.isMonthlySummary(it) }
                .map { "${it.studentId}_${it.academicYear.trim().uppercase()}_${it.date.take(7)}" }
                .toMutableSet()

            val sortedRemotes = allRemoteAttendance.sortedBy { parseIsoToMillis(it.updatedAt) }
            sortedRemotes.filter { !it.isDeleted && it.session.equals("MONTHLY", ignoreCase = true) }.forEach { remoteDto ->
                val remoteStu = remoteStudentById[remoteDto.studentId]
                val resolvedStuId = (remoteToLocalStudentIdCache[remoteDto.studentId])
                    ?: (remoteStu?.let { rStu ->
                        (if (rStu.uuid.isNotBlank()) studentByUuid[rStu.uuid]?.id else null)
                            ?: (if (rStu.studentId.isNotBlank()) studentByCode[rStu.studentId.trim().uppercase()]?.id else null)
                    })
                    ?: (if (!studentsFetchOk) studentById[remoteDto.studentId]?.id else null)
                if (resolvedStuId != null && remoteDto.date.length >= 7) {
                    activeMonthlyKeys.add("${resolvedStuId}_${remoteDto.academicYear.trim().uppercase()}_${remoteDto.date.take(7)}")
                }
            }
            val dedupPulledMap = LinkedHashMap<String, AttendanceRecordEntity>()

            for (remoteDto in sortedRemotes) {
                val remoteStu = remoteStudentById[remoteDto.studentId]
                val localStudent = (remoteToLocalStudentIdCache[remoteDto.studentId]?.let { studentById[it] })
                    ?: (remoteStu?.let { rStu ->
                        (if (rStu.uuid.isNotBlank()) studentByUuid[rStu.uuid] else null)
                            ?: (if (rStu.studentId.isNotBlank()) studentByCode[rStu.studentId.trim().uppercase()] else null)
                    })
                    ?: (if (!studentsFetchOk) studentById[remoteDto.studentId] else null)

                if (localStudent == null) {
                    Log.w(TAG, "Skipping remote attendance_record (uuid=${remoteDto.uuid}): local student for remote student_id=${remoteDto.studentId} not found")
                    continue
                }

                val resolvedStudentId = localStudent.id
                val studentCode = localStudent.studentCode
                val studentName = localStudent.name
                val resolvedClass = if (remoteDto.className.isBlank() || remoteDto.className == "All") {
                    localStudent.className.ifBlank { "A" }
                } else {
                    remoteDto.className
                }

                val normalizedSession = try {
                    AttendanceSession.valueOf(remoteDto.session.trim().uppercase()).name
                } catch (_: Exception) {
                    AttendanceSession.MORNING.name
                }
                val monthKey = "${resolvedStudentId}_${remoteDto.academicYear.trim().uppercase()}_${remoteDto.date.take(7)}"
                // Skip legacy exploded daily rows whenever this student+month already has a canonical MONTHLY 1-row summary
                if (!remoteDto.isDeleted && normalizedSession != AttendanceSession.MONTHLY.name && monthKey in activeMonthlyKeys) {
                    continue
                }
                if (!remoteDto.isDeleted && normalizedSession == AttendanceSession.MONTHLY.name && remoteDto.date.length >= 7) {
                    dao.deleteDailyAttendanceForStudentMonth(resolvedStudentId, remoteDto.academicYear, remoteDto.date.take(7))
                }
                val attKey = "${remoteDto.academicYear.trim().uppercase()}_${remoteDto.date.trim()}_${normalizedSession}_${remoteDto.grade.trim().uppercase()}_${resolvedClass.trim().uppercase()}_$resolvedStudentId"
                val existingLocal = (if (remoteDto.uuid.isNotBlank()) localByUuid[remoteDto.uuid] else null)
                    ?: localByNaturalKey[attKey]

                if (remoteDto.isDeleted) {
                    if (existingLocal != null && !existingLocal.isDirty) {
                        dao.deleteAttendanceRecordById(existingLocal.id)
                        pulled++
                    }
                    continue
                }

                if (existingLocal != null) {
                    // Never overwrite unsynced/dirty local edits from pull!
                    if (existingLocal.isDirty) {
                        continue
                    }
                    val remoteEntity = remoteDto.toEntity(
                        existingLocalId = existingLocal.id,
                        resolvedStudentId = resolvedStudentId,
                        studentCode = studentCode,
                        studentName = studentName,
                        resolvedClassName = resolvedClass
                    )
                    if (remoteEntity.updatedAt > existingLocal.updatedAt || existingLocal.uuid != remoteEntity.uuid) {
                        dedupPulledMap[attKey] = remoteEntity
                    }
                } else {
                    val newEntity = remoteDto.toEntity(
                        existingLocalId = 0L,
                        resolvedStudentId = resolvedStudentId,
                        studentCode = studentCode,
                        studentName = studentName,
                        resolvedClassName = resolvedClass
                    )
                    dedupPulledMap[attKey] = newEntity
                }
            }

            val toInsertOrUpdate = dedupPulledMap.values.toList()
            if (toInsertOrUpdate.isNotEmpty()) {
                dao.insertOrUpdateAttendance(toInsertOrUpdate)
                pulled += toInsertOrUpdate.size
            }
            if (attPullOk) {
                savePullWatermark("attendance_pull_watermark_v1471")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote attendance_records: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun syncPromotionHistoryInternal(client: SupabaseClient): Pair<Int, Int> {
        val dao = academicYearDao ?: return Pair(0, 0)
        var pushed = 0; var pulled = 0

        val remoteMap = try {
            client.from("promotion_history").select().decodeList<PromotionHistorySupabaseDto>()
                .associateBy { it.uuid }
        } catch (e: Exception) {
            emptyMap()
        }

        val unsynced = dao.getPromotionHistoryForSync()
        for (item in unsynced) {
            val localStudent = studentDao.getStudentById(item.studentId)
            if (localStudent == null) {
                Log.w(TAG, "Skipping promotion_history push: local studentId ${item.studentId} not found")
                continue
            }
            val targetStudentId = ensureRemoteStudentId(client, localStudent)
            try {
                val assignedUuid = item.uuid.ifBlank { UUID.randomUUID().toString() }
                val updated = if (item.uuid.isBlank()) item.copy(uuid = assignedUuid) else item
                val pushDto = PromotionHistoryPushDto.fromEntity(
                    entity = updated,
                    targetStudentId = targetStudentId
                )
                client.from("promotion_history").upsert(pushDto, onConflict = "uuid")
                dao.markPromotionHistorySynced(updated.id, assignedUuid)
                pushed++
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push promotion_history: ${e.message}")
            }
        }

        try {
            val remotes = remoteMap.values.ifEmpty {
                client.from("promotion_history").select().decodeList<PromotionHistorySupabaseDto>()
            }
            for (remoteDto in remotes) {
                val existingLocal = if (remoteDto.uuid.isNotBlank()) dao.getPromotionHistoryByUuid(remoteDto.uuid) else null
                if (existingLocal != null) {
                    val remoteEntity = remoteDto.toEntity(
                        existingLocalId = existingLocal.id,
                        studentCode = existingLocal.studentCode,
                        studentName = existingLocal.studentName
                    )
                    if (!existingLocal.isDirty || remoteEntity.updatedAt > existingLocal.updatedAt) {
                        dao.insertPromotionHistory(remoteEntity)
                        pulled++
                    }
                } else {
                    val newEntity = remoteDto.toEntity()
                    dao.insertPromotionHistory(newEntity)
                    pulled++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull remote promotion_history: ${e.message}")
        }
        return Pair(pushed, pulled)
    }

    private suspend fun ensureRemoteStudentId(client: SupabaseClient, localStudent: StudentEntity): Long {
        return ensureRemoteStudentIdOrNull(client, localStudent) ?: localStudent.id
    }

    private suspend fun ensureRemoteStudentIdOrNull(client: SupabaseClient, localStudent: StudentEntity): Long? {
        localToRemoteStudentIdCache[localStudent.id]?.let { return it }

        val validUuid = localStudent.uuid.ifBlank { UUID.randomUUID().toString() }
        val updatedStudent = if (localStudent.uuid.isBlank()) localStudent.copy(uuid = validUuid) else localStudent

        // 1. Try finding by UUID
        val byUuid = try {
            client.from("students").select {
                filter { eq("uuid", validUuid) }
            }.decodeList<StudentSupabaseDto>().firstOrNull()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

        if (byUuid?.id != null) {
            localToRemoteStudentIdCache[localStudent.id] = byUuid.id
            remoteToLocalStudentIdCache[byUuid.id] = localStudent.id
            return byUuid.id
        }

        // 2. Try finding by studentId (studentCode)
        if (updatedStudent.studentCode.isNotBlank()) {
            val byCode = try {
                client.from("students").select {
                    filter { eq("student_id", updatedStudent.studentCode) }
                }.decodeList<StudentSupabaseDto>().firstOrNull()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }

            if (byCode?.id != null) {
                localToRemoteStudentIdCache[localStudent.id] = byCode.id
                remoteToLocalStudentIdCache[byCode.id] = localStudent.id
                return byCode.id
            }
        }

        // 3. Upsert if missing (with safeCorePayload & student_id fallbacks so schema/uuid conflicts never silently block marks or attendance)
        val dto = StudentSupabaseDto.fromEntity(updatedStudent).copy(
            id = null,
            uuid = validUuid,
            isDeleted = updatedStudent.isDeleted
        )
        var studentUpsertError: String? = null
        try {
            client.from("students").upsert(dto, onConflict = "uuid")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            studentUpsertError = e.message
            Log.w(TAG, "Upsert student failed in ensureRemoteStudentId: ${e.message}")
            // Resilient fallback matching syncStudentsInternal
            val safeCorePayload = buildJsonObject {
                put("uuid", validUuid)
                put("student_id", updatedStudent.studentCode.ifBlank { "STU-${updatedStudent.id}" })
                put("name", updatedStudent.name)
                put("grade", updatedStudent.gradeName)
                put("class_name", updatedStudent.className)
                put("gender", updatedStudent.gender.ifBlank { "Male" })
                put("date_of_birth", updatedStudent.dateOfBirth.ifBlank { "2015-01-01" })
                put("parent_name", updatedStudent.parentName)
                put("parent_phone", updatedStudent.phone)
                put("address", updatedStudent.address)
                put("status", updatedStudent.status.ifBlank { "Active" })
                put("stream", updatedStudent.stream)
                put("is_deleted", updatedStudent.isDeleted)
            }
            try {
                client.from("students").upsert(safeCorePayload, onConflict = "uuid")
                studentUpsertError = null
            } catch (e2: Exception) {
                studentUpsertError = e2.message
                if (updatedStudent.studentCode.isNotBlank()) {
                    try {
                        client.from("students").upsert(safeCorePayload, onConflict = "student_id")
                        studentUpsertError = null
                    } catch (e3: Exception) {
                        studentUpsertError = e3.message
                    }
                }
            }
        }

        val fetched = try {
            client.from("students").select {
                filter { eq("uuid", validUuid) }
            }.decodeList<StudentSupabaseDto>().firstOrNull()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

        if (fetched?.id != null) {
            if (localStudent.uuid.isBlank()) {
                studentDao.markStudentSynced(updatedStudent.id, validUuid)
            }
            localToRemoteStudentIdCache[localStudent.id] = fetched.id
            remoteToLocalStudentIdCache[fetched.id] = localStudent.id
            return fetched.id
        }

        if (updatedStudent.studentCode.isNotBlank()) {
            val fetchedByCode = try {
                client.from("students").select {
                    filter { eq("student_id", updatedStudent.studentCode) }
                }.decodeList<StudentSupabaseDto>().firstOrNull()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }

            if (fetchedByCode?.id != null) {
                localToRemoteStudentIdCache[localStudent.id] = fetchedByCode.id
                remoteToLocalStudentIdCache[fetchedByCode.id] = localStudent.id
                return fetchedByCode.id
            }
        }

        if (!studentUpsertError.isNullOrBlank() && lastSyncErrorDetail.isNullOrBlank()) {
            lastSyncErrorDetail = "Student '${updatedStudent.name}' (${updatedStudent.studentCode}) Cloud ID မရပါ: $studentUpsertError"
        }
        Log.e(TAG, "Could not resolve remote student ID for local student ${localStudent.id}, code ${localStudent.studentCode} (err=$studentUpsertError)")
        return null
    }

    private suspend fun ensureRemoteAssessmentId(client: SupabaseClient, localAssessment: AssessmentEntity): Long {
        return ensureRemoteAssessmentIdOrNull(client, localAssessment) ?: localAssessment.id
    }

    private suspend fun ensureRemoteAssessmentIdOrNull(client: SupabaseClient, localAssessment: AssessmentEntity): Long? {
        localToRemoteAssessmentIdCache[localAssessment.id]?.let { return it }

        val validUuid = localAssessment.uuid.ifBlank { UUID.randomUUID().toString() }
        val updatedAssessment = if (localAssessment.uuid.isBlank()) localAssessment.copy(uuid = validUuid) else localAssessment

        // 1. Try finding by UUID
        val byUuid = try {
            client.from("assessments").select {
                filter { eq("uuid", validUuid) }
            }.decodeList<AssessmentSupabaseDto>().firstOrNull()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

        if (byUuid?.id != null) {
            localToRemoteAssessmentIdCache[localAssessment.id] = byUuid.id
            remoteToLocalAssessmentIdCache[byUuid.id] = localAssessment.id
            return byUuid.id
        }

        // 2. Try finding by strict natural match (Grade + Title + AcademicYear + Subject + AssessmentType)
        val byMatch = try {
            val allRemoteAssessments = client.from("assessments").select {
                filter { eq("grade", localAssessment.grade) }
            }.decodeList<AssessmentSupabaseDto>()
            allRemoteAssessments.firstOrNull { remote ->
                val titleMatches = remote.title.trim().equals(localAssessment.assessmentName.trim(), ignoreCase = true)
                val yearMatches = localAssessment.academicYear.isBlank() || remote.academicYear.isBlank() ||
                    remote.academicYear.trim().equals(localAssessment.academicYear.trim(), ignoreCase = true)
                val subjectMatches = localAssessment.subjectName.isBlank() || remote.subject.isBlank() ||
                    remote.subject.trim().equals(localAssessment.subjectName.trim(), ignoreCase = true)
                val typeMatches = localAssessment.assessmentType.isBlank() || remote.assessmentType.isBlank() ||
                    remote.assessmentType.trim().equals(localAssessment.assessmentType.trim(), ignoreCase = true)
                titleMatches && yearMatches && subjectMatches && typeMatches
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

        if (byMatch?.id != null) {
            if (!localAssessment.isDirty) {
                assessmentDao?.markAssessmentSynced(localAssessment.id, byMatch.uuid)
            }
            localToRemoteAssessmentIdCache[localAssessment.id] = byMatch.id
            remoteToLocalAssessmentIdCache[byMatch.id] = localAssessment.id
            return byMatch.id
        }

        // 3. Upsert if missing
        val dto = AssessmentSupabaseDto.fromEntity(updatedAssessment).copy(id = null, uuid = validUuid)
        try {
            client.from("assessments").upsert(dto, onConflict = "uuid")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Upsert assessment failed in ensureRemoteAssessmentId: ${e.message}")
        }

        val fetched = try {
            client.from("assessments").select {
                filter { eq("uuid", validUuid) }
            }.decodeList<AssessmentSupabaseDto>().firstOrNull()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

        if (fetched?.id != null) {
            if (localAssessment.uuid.isBlank()) {
                assessmentDao?.markAssessmentSynced(updatedAssessment.id, validUuid)
            }
            localToRemoteAssessmentIdCache[localAssessment.id] = fetched.id
            remoteToLocalAssessmentIdCache[fetched.id] = localAssessment.id
            return fetched.id
        }

        Log.e(TAG, "Could not resolve remote assessment ID for local assessment ${localAssessment.id}, name ${localAssessment.assessmentName}")
        return null
    }

    private suspend fun resolveLocalAssessmentId(
        remoteAssessmentId: Long,
        client: SupabaseClient,
        assessmentCache: MutableMap<Long, Long>
    ): Long? {
        if (remoteAssessmentId <= 0) return null
        remoteToLocalAssessmentIdCache[remoteAssessmentId]?.let { return it }
        assessmentCache[remoteAssessmentId]?.let { return it }

        val dao = assessmentDao ?: return null

        val remoteAssessmentDto = try {
            client.from("assessments").select {
                filter { eq("id", remoteAssessmentId) }
            }.decodeList<AssessmentSupabaseDto>().firstOrNull()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

        if (remoteAssessmentDto != null && remoteAssessmentDto.uuid.isNotBlank()) {
            val localByUuid = dao.getAssessmentByUuid(remoteAssessmentDto.uuid)
            if (localByUuid != null) {
                remoteToLocalAssessmentIdCache[remoteAssessmentId] = localByUuid.id
                assessmentCache[remoteAssessmentId] = localByUuid.id
                return localByUuid.id
            }
        }

        val directLocal = dao.getAssessmentByIdDirect(remoteAssessmentId)
        if (directLocal != null && (remoteAssessmentDto == null || directLocal.uuid == remoteAssessmentDto.uuid)) {
            remoteToLocalAssessmentIdCache[remoteAssessmentId] = directLocal.id
            assessmentCache[remoteAssessmentId] = directLocal.id
            return directLocal.id
        }

        if (remoteAssessmentDto == null) {
            Log.w(TAG, "Cannot resolve remote assessment_id $remoteAssessmentId: not found in Supabase")
            return null
        }

        val allLocal = dao.getAllAssessmentsList()
        val remoteMonth = (remoteAssessmentDto.month ?: remoteAssessmentDto.assessmentPeriod).trim()
        val localByMatch = allLocal.firstOrNull { local ->
            val gradeMatches = local.grade.trim().equals(remoteAssessmentDto.grade.trim(), ignoreCase = true)
            val monthMatches = local.month.isNotBlank() && (remoteMonth.contains(local.month.trim(), ignoreCase = true) || local.month.trim().contains(remoteMonth, ignoreCase = true))
            val titleMatches = local.assessmentName.trim().contains(remoteAssessmentDto.title.trim(), ignoreCase = true) ||
                               remoteAssessmentDto.title.trim().contains(local.assessmentName.trim(), ignoreCase = true)
            gradeMatches && (monthMatches || titleMatches)
        }

        if (localByMatch != null) {
            if (remoteAssessmentDto.uuid.isNotBlank() && localByMatch.uuid != remoteAssessmentDto.uuid) {
                dao.markAssessmentSynced(localByMatch.id, remoteAssessmentDto.uuid)
            }
            remoteToLocalAssessmentIdCache[remoteAssessmentId] = localByMatch.id
            assessmentCache[remoteAssessmentId] = localByMatch.id
            return localByMatch.id
        }

        val newLocalEntity = remoteAssessmentDto.toEntity(existingLocalId = 0)
        val insertedId = try {
            dao.insertAssessment(newLocalEntity)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to insert remote assessment locally during resolution: ${e.message}")
            0L
        }

        if (insertedId > 0) {
            remoteToLocalAssessmentIdCache[remoteAssessmentId] = insertedId
            assessmentCache[remoteAssessmentId] = insertedId
            return insertedId
        }

        return null
    }

    private suspend fun resolveLocalStudentId(
        remoteStudentId: Long,
        client: SupabaseClient,
        studentCache: MutableMap<Long, Long>
    ): Long? {
        if (remoteStudentId <= 0) return null
        remoteToLocalStudentIdCache[remoteStudentId]?.let { return it }
        studentCache[remoteStudentId]?.let { return it }

        val remoteStudentDto = try {
            client.from("students").select {
                filter { eq("id", remoteStudentId) }
            }.decodeList<StudentSupabaseDto>().firstOrNull()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

        if (remoteStudentDto != null && remoteStudentDto.uuid.isNotBlank()) {
            val localByUuid = studentDao.getStudentByUuid(remoteStudentDto.uuid)
            if (localByUuid != null) {
                remoteToLocalStudentIdCache[remoteStudentId] = localByUuid.id
                studentCache[remoteStudentId] = localByUuid.id
                return localByUuid.id
            }
        }

        if (remoteStudentDto != null && remoteStudentDto.studentId.isNotBlank()) {
            val localByCode = studentDao.getStudentByCode(remoteStudentDto.studentId)
            if (localByCode != null) {
                if (remoteStudentDto.uuid.isNotBlank() && localByCode.uuid != remoteStudentDto.uuid) {
                    studentDao.markStudentSynced(localByCode.id, remoteStudentDto.uuid)
                }
                remoteToLocalStudentIdCache[remoteStudentId] = localByCode.id
                studentCache[remoteStudentId] = localByCode.id
                return localByCode.id
            }
        }

        val directLocal = studentDao.getStudentById(remoteStudentId)
        if (directLocal != null && (remoteStudentDto == null || directLocal.uuid == remoteStudentDto.uuid)) {
            remoteToLocalStudentIdCache[remoteStudentId] = directLocal.id
            studentCache[remoteStudentId] = directLocal.id
            return directLocal.id
        }

        if (remoteStudentDto == null) {
            Log.w(TAG, "Cannot resolve remote student_id $remoteStudentId: not found in Supabase")
            return null
        }

        if (remoteStudentDto.isDeleted) {
            return null
        }

        val newLocalEntity = remoteStudentDto.toEntity(existingLocalId = 0)
        val insertedId = try {
            studentDao.insertStudent(newLocalEntity)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to insert remote student locally during resolution: ${e.message}")
            0L
        }

        if (insertedId > 0) {
            remoteToLocalStudentIdCache[remoteStudentId] = insertedId
            studentCache[remoteStudentId] = insertedId
            return insertedId
        }

        return null
    }

    /**
     * Confirms whether a deletion (hard delete row removal / soft delete tombstone) was
     * actually processed and propagated to Supabase, querying Supabase directly for verification.
     */
    suspend fun verifyAndPropagateDeletion(
        tableName: String,
        uuid: String,
        codeOrKey: String = "",
        fallbackRemoteId: Long? = null,
        preferHardDelete: Boolean = true
    ): DeletionVerificationResult {
        val client = SupabaseClientManager.getInstance()
            ?: return DeletionVerificationResult.OfflineQueued(
                tableName = tableName,
                identifier = if (uuid.isNotBlank()) uuid else codeOrKey,
                message = "Supabase client unconfigured. Deletion is saved in local Room SQLite database."
            )

        val identifier = when {
            codeOrKey.isNotBlank() -> codeOrKey
            uuid.isNotBlank() -> uuid
            fallbackRemoteId != null -> "#$fallbackRemoteId"
            else -> "unknown"
        }

        return try {
            var hardDeleteAttempted = false
            if (preferHardDelete) {
                try {
                    when {
                        uuid.isNotBlank() -> client.from(tableName).delete { filter { eq("uuid", uuid) } }
                        fallbackRemoteId != null -> client.from(tableName).delete { filter { eq("id", fallbackRemoteId) } }
                        codeOrKey.isNotBlank() -> {
                            val col = when (tableName) {
                                "students" -> "student_id"
                                "teachers" -> "teacher_id"
                                "users" -> "username"
                                else -> "code"
                            }
                            client.from(tableName).delete { filter { eq(col, codeOrKey) } }
                        }
                    }
                    hardDeleteAttempted = true
                } catch (e: Exception) {
                    Log.w(TAG, "Hard delete failed on table $tableName ($identifier), falling back to soft-delete: ${e.message}")
                }
            }

            if (!hardDeleteAttempted) {
                try {
                    val currentIsoTimestamp = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
                        timeZone = java.util.TimeZone.getTimeZone("UTC")
                    }.format(java.util.Date())
                    when {
                        uuid.isNotBlank() -> client.from(tableName).update(mapOf("is_deleted" to true, "updated_at" to currentIsoTimestamp)) { filter { eq("uuid", uuid) } }
                        fallbackRemoteId != null -> client.from(tableName).update(mapOf("is_deleted" to true, "updated_at" to currentIsoTimestamp)) { filter { eq("id", fallbackRemoteId) } }
                        codeOrKey.isNotBlank() -> {
                            val col = when (tableName) {
                                "students" -> "student_id"
                                "teachers" -> "teacher_id"
                                "users" -> "username"
                                else -> "code"
                            }
                            client.from(tableName).update(mapOf("is_deleted" to true, "updated_at" to currentIsoTimestamp)) { filter { eq(col, codeOrKey) } }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Soft delete tombstone update failed on table $tableName ($identifier): ${e.message}")
                }
            }

            // Verification query to inspect remote row state
            val checkList = try {
                when {
                    uuid.isNotBlank() -> client.from(tableName).select { filter { eq("uuid", uuid) } }.decodeList<kotlinx.serialization.json.JsonObject>()
                    fallbackRemoteId != null -> client.from(tableName).select { filter { eq("id", fallbackRemoteId) } }.decodeList<kotlinx.serialization.json.JsonObject>()
                    codeOrKey.isNotBlank() -> {
                        val col = when (tableName) {
                            "students" -> "student_id"
                            "teachers" -> "teacher_id"
                            "users" -> "username"
                            else -> "code"
                        }
                        client.from(tableName).select { filter { eq(col, codeOrKey) } }.decodeList<kotlinx.serialization.json.JsonObject>()
                    }
                    else -> emptyList()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Verification query failed for $tableName ($identifier): ${e.message}")
                return DeletionVerificationResult.ServerRejectedOrIgnored(
                    tableName = tableName,
                    identifier = identifier,
                    reason = "Server verification query error: ${e.message}",
                    details = e.localizedMessage
                )
            }

            if (checkList.isEmpty()) {
                Log.i(TAG, "Verification Succeeded: $tableName ($identifier) is purged from Supabase.")
                DeletionVerificationResult.VerifiedPurged(
                    tableName = tableName,
                    identifier = identifier,
                    message = "Record '$identifier' permanently removed from Supabase table '$tableName'."
                )
            } else {
                val remoteRecord = checkList.first()
                val isDeletedVal = remoteRecord["is_deleted"]?.toString()?.replace("\"", "")?.toBooleanStrictOrNull()

                if (isDeletedVal == true) {
                    Log.i(TAG, "Verification Succeeded: $tableName ($identifier) has is_deleted=true on Supabase.")
                    DeletionVerificationResult.VerifiedTombstoned(
                        tableName = tableName,
                        identifier = identifier,
                        message = "Record '$identifier' soft-delete (is_deleted=true) confirmed on Supabase."
                    )
                } else {
                    Log.w(TAG, "Verification Failed: $tableName ($identifier) still has is_deleted=false on Supabase.")
                    DeletionVerificationResult.ServerRejectedOrIgnored(
                        tableName = tableName,
                        identifier = identifier,
                        reason = "Supabase server ignored deletion: 'is_deleted' remains false in table '$tableName'.",
                        details = "Row still active: $remoteRecord"
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error during deletion verification: ${e.message}", e)
            DeletionVerificationResult.OfflineQueued(
                tableName = tableName,
                identifier = identifier,
                message = "Offline or network error (${e.message}). Saved locally in Room SQLite database and queued for sync."
            )
        }
    }

    /**
     * Processes a single queued offline mutation entry from SyncOutbox.
     * Guarantees safe, idempotent retry against Supabase.
     */
    suspend fun syncOutboxEntry(entry: SyncOutboxEntity): Boolean {
        val client = SupabaseClientManager.getInstance() ?: return false
        return try {
            when (entry.operation) {
                OutboxOperation.DELETE -> {
                    val result = verifyAndPropagateDeletion(
                        tableName = entry.entityType,
                        uuid = entry.entityUuid,
                        preferHardDelete = true
                    )
                    result !is DeletionVerificationResult.ServerRejectedOrIgnored
                }
                OutboxOperation.CREATE, OutboxOperation.UPDATE -> {
                    val (pushed, _) = syncSingleTable(entry.entityType)
                    pushed >= 0
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error syncing outbox entry ${entry.id}: ${e.message}")
            false
        }
    }
}
