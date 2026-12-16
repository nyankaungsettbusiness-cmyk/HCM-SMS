package com.example.data.repository

import android.content.Context
import com.example.data.local.dao.StudentDao
import com.example.data.local.entity.StudentEntity
import com.example.data.sync.DeletionVerificationResult
import com.example.data.sync.SyncManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class StudentRepository(
    private val studentDao: StudentDao,
    private val context: Context? = null
) {

    val allStudents: Flow<List<StudentEntity>> = studentDao.getAllStudents().map { list ->
        val deduped = deduplicateCanonicalStudents(list)
        applyAutoRollNumbers(deduped)
    }

    fun getStudentsByGradeAndClass(gradeName: String, className: String): Flow<List<StudentEntity>> {
        return if (gradeName.isEmpty() || gradeName == "All") {
            studentDao.getAllStudents()
        } else if (className.isEmpty() || className == "All") {
            studentDao.getStudentsByGrade(gradeName)
        } else {
            studentDao.getStudentsByGradeAndClass(gradeName, className)
        }
    }

    fun searchStudents(query: String): Flow<List<StudentEntity>> {
        return studentDao.searchStudents(query)
    }

    suspend fun resolveRollNumberForSave(student: StudentEntity): Int {
        if (student.rollNumber > 0) return student.rollNumber
        val existingAll = studentDao.getAllStudentsList()
        val withPending = if (student.id > 0L) {
            existingAll.map { if (it.id == student.id) student else it }
        } else {
            existingAll + student
        }
        val autoAssigned = applyAutoRollNumbers(withPending)
        val matched = if (student.id > 0L) {
            autoAssigned.find { it.id == student.id }
        } else {
            autoAssigned.lastOrNull()
        }
        return matched?.rollNumber?.takeIf { it > 0 } ?: 1
    }

    suspend fun saveStudent(student: StudentEntity): Long {
        val resolvedRoll = resolveRollNumberForSave(student)
        val studentToSave = student.copy(
            rollNumber = resolvedRoll,
            isDirty = true,
            updatedAt = System.currentTimeMillis()
        )
        val id = if (studentToSave.id == 0L) {
            studentDao.insertStudent(studentToSave)
        } else {
            studentDao.updateStudent(studentToSave)
            studentToSave.id
        }
        triggerBackgroundSync()
        return id
    }

    companion object {
        private val CODE_DIGITS_REGEX = Regex("\\d+")

        /**
         * Deduplicates true duplicate local/remote rows of the SAME student while NEVER
         * collapsing two different students who happened to receive the same studentCode.
         */
        fun deduplicateCanonicalStudents(students: List<StudentEntity>): List<StudentEntity> {
            return students.distinctBy { s ->
                val normCode = s.studentCode.trim().uppercase()
                val normName = s.name.trim().lowercase()
                val normGrade = s.gradeName.trim().uppercase()
                when {
                    normCode.isNotBlank() -> "$normCode|$normName|$normGrade"
                    s.uuid.isNotBlank() -> "UUID:${s.uuid}"
                    else -> "NAME:$normName|$normGrade|${s.className.trim().uppercase()}|${s.id}"
                }
            }
        }

        private fun studentCodeSortKey(code: String): Pair<String, Long> {
            val trimmed = code.trim().uppercase()
            val numMatch = CODE_DIGITS_REGEX.findAll(trimmed).lastOrNull()
            val numVal = numMatch?.value?.toLongOrNull() ?: Long.MAX_VALUE
            val prefix = if (numMatch != null) trimmed.substring(0, numMatch.range.first) else trimmed
            return prefix to numVal
        }

        private fun normalizeCohortClass(className: String): String {
            val c = className.trim().uppercase()
            return if (c.isBlank() || c == "NONE" || c == "-" || c == "ALL" || c == "ALL CLASSES") "A" else c
        }

        /**
         * Auto-generates sequential Roll Numbers (1, 2, 3...) ordered by Student ID (studentCode)
         * within each (grade, class) cohort for any student whose rollNumber is undefined (<= 0)
         * or collides with other students (e.g., all defaulted to 1).
         * Uniquely defined manual roll numbers (> 0 and unique within the cohort) are preserved.
         */
        fun applyAutoRollNumbers(students: List<StudentEntity>): List<StudentEntity> {
            if (students.isEmpty()) return students

            val resolvedById = HashMap<Long, Int>(students.size)
            val resolvedByKey = HashMap<String, Int>(students.size)

            fun fallbackKey(s: StudentEntity): String =
                "${s.id}_${s.studentCode}_${s.name}_${s.gradeName}_${s.className}"

            students
                .filter { !it.isDeleted }
                .groupBy { s ->
                    s.gradeName.trim().uppercase() to normalizeCohortClass(s.className)
                }
                .values
                .forEach { cohort ->
                    val sorted = cohort.sortedWith(
                        compareBy<StudentEntity>(
                            { studentCodeSortKey(it.studentCode).first },
                            { studentCodeSortKey(it.studentCode).second },
                            { it.studentCode.trim().uppercase() },
                            { it.name.trim().lowercase() },
                            { it.id }
                        )
                    )

                    val rollCounts = sorted.filter { it.rollNumber > 0 }.groupingBy { it.rollNumber }.eachCount()
                    val usedRolls = HashSet<Int>(sorted.size * 2)
                    val needsAuto = ArrayList<StudentEntity>()

                    for (st in sorted) {
                        val r = st.rollNumber
                        if (r > 0 && rollCounts[r] == 1) {
                            usedRolls.add(r)
                            if (st.id > 0L) resolvedById[st.id] = r else resolvedByKey[fallbackKey(st)] = r
                        } else {
                            needsAuto.add(st)
                        }
                    }

                    var nextCandidate = 1
                    for (st in needsAuto) {
                        while (nextCandidate in usedRolls) {
                            nextCandidate++
                        }
                        usedRolls.add(nextCandidate)
                        if (st.id > 0L) resolvedById[st.id] = nextCandidate else resolvedByKey[fallbackKey(st)] = nextCandidate
                        nextCandidate++
                    }
                }

            return students.map { st ->
                val assigned = if (st.id > 0L) resolvedById[st.id] else resolvedByKey[fallbackKey(st)]
                if (assigned != null && assigned != st.rollNumber) st.copy(rollNumber = assigned) else st
            }
        }
    }

    suspend fun deleteStudent(
        studentId: Long,
        onVerificationResult: ((DeletionVerificationResult) -> Unit)? = null
    ): DeletionVerificationResult {
        val student = studentDao.getStudentById(studentId)
        val uuid = student?.uuid ?: ""
        val code = student?.studentCode ?: ""

        if (student != null) {
            val deletedStudent = student.copy(
                isDeleted = true,
                isDirty = true,
                updatedAt = System.currentTimeMillis()
            )
            studentDao.updateStudent(deletedStudent)
        } else {
            studentDao.deleteStudent(studentId)
        }
        triggerBackgroundSync()

        val verification = SyncManager.verifyAndPropagateDeletion(
            context = context,
            tableName = "students",
            uuid = uuid,
            codeOrKey = code,
            fallbackRemoteId = studentId,
            preferHardDelete = true
        )
        onVerificationResult?.invoke(verification)
        return verification
    }

    suspend fun importMockStudents(students: List<StudentEntity>) {
        val dirtyStudents = students.map {
            it.copy(isDirty = true, updatedAt = System.currentTimeMillis())
        }
        studentDao.insertStudents(dirtyStudents)
        triggerBackgroundSync()
    }

    suspend fun clearAll(
        onVerificationResult: ((DeletionVerificationResult) -> Unit)? = null
    ): DeletionVerificationResult {
        val now = System.currentTimeMillis()
        studentDao.softDeleteAllStudents(now)
        triggerBackgroundSync()

        val verification = SyncManager.verifyAndPropagateDeletion(
            context = context,
            tableName = "students",
            uuid = "",
            codeOrKey = "ALL_STUDENTS",
            preferHardDelete = true
        )
        onVerificationResult?.invoke(verification)
        return verification
    }

    private fun triggerBackgroundSync() {
        SyncManager.triggerTableSyncAsync("students", context)
    }
}
