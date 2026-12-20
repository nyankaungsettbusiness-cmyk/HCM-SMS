package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.dao.AcademicYearDao
import com.example.data.local.dao.AssessmentDao
import com.example.data.local.dao.MarksDao
import com.example.data.local.dao.StudentDao
import com.example.data.local.entity.AssessmentEntity
import com.example.data.local.entity.StudentEntity
import com.example.data.local.entity.StudentMarkEntity
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

enum class MarkScoreType { NORMAL, DISTINCTION, FAIL, EMPTY }

data class StudentRankingItem(
    val rank: Int,
    val studentId: Long,
    val studentCode: String,
    val studentName: String,
    val displayName: String,
    val rollNo: Int,
    val stream: String,
    val subjectMarks: Map<String, Double?>,
    val totalObtained: Double,
    val totalMax: Int,
    val distinctionCount: Int,
    val distinctionText: String,
    val isPassed: Boolean,
    val resultStatus: String,
    val subjectScoreTypes: Map<String, MarkScoreType> = emptyMap()
)

data class RankingResultData(
    val academicYear: String,
    val grade: String,
    val assessment: AssessmentEntity?,
    val subjects: List<String>,
    val rankingItems: List<StudentRankingItem>
)

data class FilterParams(
    val year: String,
    val grade: String,
    val asmId: Long?,
    val subject: String
)

class ExamRankingViewModel(
    private val assessmentDao: AssessmentDao,
    private val marksDao: MarksDao,
    private val studentDao: StudentDao,
    private val academicYearDao: AcademicYearDao
) : ViewModel() {

    val selectedAcademicYear = MutableStateFlow("2026-2027")

    init {
        viewModelScope.launch {
            val activeYear = academicYearDao.getActiveAcademicYear().firstOrNull()?.yearCode
            if (!activeYear.isNullOrBlank()) {
                selectedAcademicYear.value = activeYear
            }
        }
    }

    val selectedGrade = MutableStateFlow("G1")
    val selectedAssessmentId = MutableStateFlow<Long?>(null)
    val selectedSubject = MutableStateFlow("ALL")

    val availableAcademicYears: StateFlow<List<String>> = academicYearDao.getAllAcademicYears()
        .map { list ->
            val yearCodes = list.map { it.yearCode }
            val defaultYears = listOf("2026-2027", "2027-2028", "2028-2029")
            (yearCodes + defaultYears)
                .filterNot { it == "2024-2025" }
                .distinct()
                .sortedDescending()
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), listOf("2026-2027", "2027-2028"))

    val availableGrades = listOf(
        "KG", "G1", "G2", "G3", "G4", "G5", "G6", "G7", "G8", "G9", "G10", "G11", "G12"
    )

    // Flow of assessments matching selected academic year and grade
    val availableAssessments: StateFlow<List<AssessmentEntity>> = combine(
        assessmentDao.getAllAssessments(),
        selectedAcademicYear,
        selectedGrade
    ) { allAsm, year, grade ->
        allAsm.filter { asm ->
            val matchYear = asm.academicYear.isBlank() ||
                    year.isBlank() ||
                    asm.academicYear.equals(year, ignoreCase = true) ||
                    (year == "2026-2027" && asm.academicYear == "2025-2026")
            val matchGrade = isGradeMatch(asm.grade, grade)
            matchYear && matchGrade
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Virtual aggregate assessment options (e.g. ALL MONTHLY TESTS, ALL PILOT TESTS, ALL WEEKLY TESTS)
    val aggregateAssessments: StateFlow<List<AssessmentEntity>> = combine(
        availableAssessments,
        selectedGrade,
        selectedAcademicYear
    ) { asms, grade, year ->
        val presentCats = asms
            .filter { !it.isDeleted }
            .map { com.example.data.report.engine.DynamicExaminationEngine.classifyAssessmentCategory(it) }
            .toSet()
        listOf("MONTHLY", "PILOT", "WEEKLY", "CET", "UNIT")
            .filter { it in presentCats }
            .map { catKey ->
                val count = asms.count { !it.isDeleted && com.example.data.report.engine.DynamicExaminationEngine.classifyAssessmentCategory(it) == catKey }
                AssessmentEntity(
                    id = aggregateIdForCategory(catKey),
                    assessmentName = aggregateLabelForCategory(catKey),
                    grade = grade,
                    className = "All",
                    subjectName = "All Subjects",
                    assessmentType = "ALL TESTS ($count)",
                    academicYear = year,
                    month = "All Months",
                    assessmentDate = "",
                    maxMarks = 0
                )
            }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val filterParams: Flow<FilterParams> = combine(
        selectedAcademicYear,
        selectedGrade,
        selectedAssessmentId,
        selectedSubject
    ) { year, grade, asmId, subject ->
        FilterParams(year, grade, asmId, subject)
    }

    val rankingData: StateFlow<RankingResultData?> = combine(
        filterParams,
        availableAssessments,
        studentDao.getAllStudents(),
        academicYearDao.getAllStudentAcademicHistories(),
        marksDao.getAllMarks()
    ) { params, assessments, students, histories, allMarks ->
        val year = params.year
        val grade = params.grade
        val asmId = params.asmId
        val filterSub = params.subject

        val aggCategoryKey = categoryKeyForAggregateId(asmId)
        val currentAsm = if (aggCategoryKey != null) {
            val catAsms = assessments.filter {
                !it.isDeleted && com.example.data.report.engine.DynamicExaminationEngine.classifyAssessmentCategory(it) == aggCategoryKey
            }
            AssessmentEntity(
                id = asmId!!,
                assessmentName = aggregateLabelForCategory(aggCategoryKey),
                grade = grade,
                className = "All",
                subjectName = "All Subjects",
                assessmentType = "ALL $aggCategoryKey TESTS (${catAsms.size})",
                academicYear = year,
                month = "All Months",
                assessmentDate = "",
                maxMarks = 0
            )
        } else if (asmId != null) {
            assessments.find { it.id == asmId } ?: assessments.firstOrNull()
        } else {
            // Pick first assessment that has marks for this grade, or fallback to first
            assessments.firstOrNull { asm -> allMarks.any { it.assessmentId == asm.id && it.obtainedMarks != null } }
                ?: assessments.firstOrNull()
        }

        if (currentAsm == null) {
            return@combine RankingResultData(
                academicYear = year,
                grade = grade,
                assessment = null,
                subjects = emptyList(),
                rankingItems = emptyList()
            )
        }

        val historiesByStudent = histories.groupBy { it.studentId }
        val targetGradeKey = normalizeGradeKey(grade)

        val projectedStudents = students.map { student ->
            val studentHistories = historiesByStudent[student.id] ?: emptyList()
            val yearHistory = studentHistories.firstOrNull { it.academicYear.equals(year, ignoreCase = true) }
                ?: studentHistories.firstOrNull { it.academicYear.equals("2025-2026", ignoreCase = true) }
                ?: studentHistories.maxByOrNull { it.academicYear }

            if (yearHistory != null) {
                student.copy(
                    gradeName = yearHistory.gradeName.ifBlank { student.gradeName },
                    className = yearHistory.className.ifBlank { student.className },
                    rollNumber = if (yearHistory.rollNumber > 0) yearHistory.rollNumber else student.rollNumber,
                    status = yearHistory.status.ifBlank { student.status }
                )
            } else {
                student
            }
        }
        val yearStudents = com.example.data.repository.StudentRepository.applyAutoRollNumbers(projectedStudents)

        val allGradeRows = yearStudents.filter { std ->
            normalizeGradeKey(std.gradeName) == targetGradeKey
        }
        val siblingIdsByKey = allGradeRows.groupBy { std ->
            val code = std.studentCode.trim().uppercase()
            val name = std.name.trim().lowercase()
            if (code.isNotBlank()) "$code|$name"
            else "${name}_${std.gradeName}_${std.className}_${std.id}"
        }.mapValues { (_, list) -> list.map { it.id }.toSet() }

        val gradeStudents = com.example.data.repository.StudentRepository
            .deduplicateCanonicalStudents(allGradeRows)
            .sortedBy { it.rollNumber }

        if (aggCategoryKey != null) {
            val catAsms = assessments.filter {
                !it.isDeleted && com.example.data.report.engine.DynamicExaminationEngine.classifyAssessmentCategory(it) == aggCategoryKey
            }.sortedWith(
                compareBy<AssessmentEntity>(
                    { com.example.data.report.engine.DynamicExaminationEngine.monthOrderIndex(it.month).let { idx -> if (idx >= 0) idx else 99 } },
                    { it.id }
                )
            )
            val catAsmIds = catAsms.map { it.id }.toSet()
            val coreOnlyAgg = aggCategoryKey in setOf("MONTHLY", "PILOT", "CET")
            val cleanedByStudent = com.example.data.report.engine.DynamicExaminationEngine.normalizeCohortMarksForRanking(
                studentMarks = allMarks,
                allStudents = yearStudents,
                assessmentIds = catAsmIds,
                gradeName = grade,
                coreOnly = coreOnlyAgg
            )
            val isHighSchoolAgg = targetGradeKey in listOf("G10", "G11", "G12")
            val examTitles = catAsms.map { it.assessmentName }.distinct()

            val aggItems = gradeStudents.map { student ->
                val rawStuMarks = cleanedByStudent[student.id].orEmpty()
                val stuMarks = if (filterSub != "ALL" && filterSub.isNotBlank()) {
                    val targetCanonical = com.example.data.report.engine.DynamicExaminationEngine
                        .canonicalCoreSubjectForGrade(grade, student.stream, filterSub) ?: filterSub.trim()
                    rawStuMarks.filter { m ->
                        val mCan = com.example.data.report.engine.DynamicExaminationEngine
                            .canonicalCoreSubjectForGrade(grade, student.stream, m.subjectName) ?: m.subjectName.trim()
                        mCan.equals(targetCanonical, ignoreCase = true) || m.subjectName.equals(filterSub, ignoreCase = true)
                    }
                } else rawStuMarks

                val isSteams2 = isHighSchoolAgg && (
                    student.stream.trim().uppercase().contains("2") ||
                    student.stream.trim().uppercase().contains("ECON")
                )
                val displayName = if (isHighSchoolAgg && isSteams2) "${student.name} (Eco)" else student.name

                val marksMap = mutableMapOf<String, Double?>()
                val scoreTypes = mutableMapOf<String, MarkScoreType>()
                var totalObtained = 0.0
                var totalMax = 0
                var distinctionCount = 0
                var isPassed = true
                var hasAnyMark = false

                catAsms.forEach { asm ->
                    val asmStuMarks = stuMarks.filter { it.assessmentId == asm.id && it.obtainedMarks != null }
                    if (asmStuMarks.isNotEmpty()) {
                        hasAnyMark = true
                        val asmObt = asmStuMarks.sumOf { it.obtainedMarks ?: 0.0 }
                        val asmMax = asmStuMarks.sumOf { it.maxMarks }
                        marksMap[asm.assessmentName] = (asmObt * 10.0).let { kotlin.math.round(it) / 10.0 }
                        totalObtained += asmObt
                        totalMax += asmMax
                        var asmHasFail = false
                        var asmHasDist = false
                        asmStuMarks.forEach { m ->
                            val s = m.obtainedMarks ?: 0.0
                            if (s < m.passMark) {
                                isPassed = false
                                asmHasFail = true
                            } else if (s >= m.distinctionMark) {
                                distinctionCount++
                                asmHasDist = true
                            }
                        }
                        scoreTypes[asm.assessmentName] = when {
                            asmHasFail -> MarkScoreType.FAIL
                            asmHasDist -> MarkScoreType.DISTINCTION
                            else -> MarkScoreType.NORMAL
                        }
                    } else {
                        marksMap.putIfAbsent(asm.assessmentName, null)
                        scoreTypes.putIfAbsent(asm.assessmentName, MarkScoreType.EMPTY)
                    }
                }
                if (!hasAnyMark) isPassed = false

                StudentRankingItem(
                    rank = 0,
                    studentId = student.id,
                    studentCode = student.studentCode,
                    studentName = student.name,
                    displayName = displayName,
                    rollNo = student.rollNumber,
                    stream = student.stream,
                    subjectMarks = marksMap,
                    totalObtained = kotlin.math.round(totalObtained * 10.0) / 10.0,
                    totalMax = totalMax,
                    distinctionCount = distinctionCount,
                    distinctionText = "${distinctionCount}D",
                    isPassed = isPassed,
                    resultStatus = if (!hasAnyMark) "Pending" else if (isPassed) "Pass" else "Fail",
                    subjectScoreTypes = scoreTypes
                )
            }

            val sortedAgg = aggItems.sortedWith(
                compareByDescending<StudentRankingItem> { it.totalMax > 0 }
                    .thenByDescending { it.isPassed }
                    .thenByDescending { it.totalObtained }
                    .thenByDescending { it.distinctionCount }
                    .thenBy { it.rollNo }
            )
            val rankedAgg = mutableListOf<StudentRankingItem>()
            var currRank = 1
            for (i in sortedAgg.indices) {
                if (i > 0) {
                    val prev = sortedAgg[i - 1]
                    val curr = sortedAgg[i]
                    if (curr.isPassed != prev.isPassed || curr.totalObtained < prev.totalObtained) {
                        currRank = i + 1
                    }
                }
                rankedAgg.add(sortedAgg[i].copy(rank = currRank))
            }

            return@combine RankingResultData(
                academicYear = year,
                grade = grade,
                assessment = currentAsm,
                subjects = examTitles,
                rankingItems = rankedAgg
            )
        }

        val rawAsmMarks = allMarks.filter { it.assessmentId == currentAsm.id }

        // Self-heal generic "All Subjects" marks (e.g. in G1 where Myanmar was saved as "All Subjects")
        val hasMyanmarAlready = rawAsmMarks.any { it.subjectName.equals("Myanmar", ignoreCase = true) }
        val asmMarks = rawAsmMarks.map { mark ->
            val isGeneric = mark.subjectName.equals("All Subjects", ignoreCase = true) ||
                    mark.subjectName.equals("All", ignoreCase = true) ||
                    mark.subjectName.isBlank()
            if (isGeneric && !hasMyanmarAlready) {
                mark.copy(subjectName = "Myanmar")
            } else {
                mark
            }
        }.filter {
            !it.subjectName.equals("All Subjects", ignoreCase = true) &&
                    !it.subjectName.equals("All", ignoreCase = true) &&
                    it.subjectName.isNotBlank()
        }

        // Collect all distinct valid subject names for this assessment
        val subjectsForAsm = asmMarks.map { it.subjectName }.distinct().filter {
            !it.equals("All Subjects", ignoreCase = true) && !it.equals("All", ignoreCase = true) && it.isNotBlank()
        }
        val sortedSubjects = sortSubjectsLogically(subjectsForAsm)

        val isHighSchool = targetGradeKey in listOf("G10", "G11", "G12")

        val displaySubjects = if (filterSub != "ALL" && filterSub.isNotBlank()) {
            sortedSubjects.filter { it.equals(filterSub, ignoreCase = true) }
        } else {
            sortedSubjects
        }

        val items = gradeStudents.map { student ->
            val stuCodeKey = if (student.studentCode.isNotBlank()) student.studentCode.trim().uppercase() else null
            val stuGroupKey = if (stuCodeKey != null) "${stuCodeKey}|${student.name.trim().lowercase()}" else "${student.name.trim().lowercase()}_${student.gradeName}_${student.className}_${student.id}"
            val siblingIds = siblingIdsByKey[stuGroupKey] ?: setOf(student.id)
            val studentMarks = asmMarks.filter { m ->
                m.studentId in siblingIds ||
                    (stuCodeKey != null && m.studentCode.trim().uppercase() == stuCodeKey &&
                        (m.studentName.isBlank() || m.studentName.trim().equals(student.name.trim(), ignoreCase = true)))
            }
            val marksMap = studentMarks
                .sortedWith(compareBy<StudentMarkEntity>({ it.obtainedMarks != null }, { it.updatedAt }))
                .associate { it.subjectName to it.obtainedMarks }

            val isSteams2 = isHighSchool && (
                student.stream.trim().uppercase().contains("2") ||
                student.stream.trim().uppercase().contains("ECON")
            )

            val displayName = if (isHighSchool && isSteams2) {
                "${student.name} (Eco)"
            } else {
                student.name
            }

            var totalObtained = 0.0
            var totalMax = 0
            var distinctionCount = 0
            var isPassed = true
            var hasAnyMark = false

            // Subjects relevant to student
            val relevantSubjects = (if (filterSub != "ALL" && filterSub.isNotBlank()) displaySubjects else sortedSubjects).filter { sub ->
                if (isHighSchool) {
                    if (isSteams2 && sub.equals("Biology", ignoreCase = true)) false
                    else if (!isSteams2 && sub.equals("Economics", ignoreCase = true)) false
                    else true
                } else true
            }

            val scoreTypes = mutableMapOf<String, MarkScoreType>()
            for (sub in relevantSubjects) {
                val markEntity = studentMarks.find { it.subjectName.equals(sub, ignoreCase = true) }
                if (markEntity != null && markEntity.obtainedMarks != null) {
                    hasAnyMark = true
                    val score = markEntity.obtainedMarks
                    totalObtained += score
                    totalMax += markEntity.maxMarks

                    val passM = markEntity.passMark
                    val distM = markEntity.distinctionMark

                    when {
                        score < passM -> {
                            isPassed = false
                            scoreTypes[sub] = MarkScoreType.FAIL
                        }
                        score >= distM -> {
                            distinctionCount++
                            scoreTypes[sub] = MarkScoreType.DISTINCTION
                        }
                        else -> {
                            scoreTypes[sub] = MarkScoreType.NORMAL
                        }
                    }
                } else {
                    isPassed = false
                    scoreTypes[sub] = MarkScoreType.EMPTY
                }
            }

            if (!hasAnyMark) {
                isPassed = false
            }

            StudentRankingItem(
                rank = 0,
                studentId = student.id,
                studentCode = student.studentCode,
                studentName = student.name,
                displayName = displayName,
                rollNo = student.rollNumber,
                stream = student.stream,
                subjectMarks = marksMap,
                totalObtained = totalObtained,
                totalMax = totalMax,
                distinctionCount = distinctionCount,
                distinctionText = "${distinctionCount}D",
                isPassed = isPassed,
                resultStatus = if (!hasAnyMark) "Pending" else if (isPassed) "Pass" else "Fail",
                subjectScoreTypes = scoreTypes
            )
        }

        // Sort: Pass students first by totalObtained desc, then distinctionCount desc, then rollNo asc.
        // Followed by Fail students by totalObtained desc, then distinctionCount desc, then rollNo asc.
        val sortedItems = items.sortedWith(
            compareByDescending<StudentRankingItem> { it.isPassed }
                .thenByDescending { it.totalObtained }
                .thenByDescending { it.distinctionCount }
                .thenBy { it.rollNo }
        )

        // Assign ranking (1, 2, 3... continuing for fail students 21, 22, 23...)
        val rankedItems = mutableListOf<StudentRankingItem>()
        var currentRank = 1
        for (i in sortedItems.indices) {
            if (i > 0) {
                val prev = sortedItems[i - 1]
                val curr = sortedItems[i]
                if (curr.isPassed != prev.isPassed || curr.totalObtained < prev.totalObtained) {
                    currentRank = i + 1
                }
            }
            rankedItems.add(sortedItems[i].copy(rank = currentRank))
        }

        RankingResultData(
            academicYear = year,
            grade = grade,
            assessment = currentAsm,
            subjects = displaySubjects.ifEmpty { sortedSubjects },
            rankingItems = rankedItems
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val availableSubjects: StateFlow<List<String>> = combine(
        rankingData,
        availableAssessments,
        marksDao.getAllMarks()
    ) { currentRanking, assessments, allMarks ->
        val asm = currentRanking?.assessment
        val aggCatKey = categoryKeyForAggregateId(asm?.id)
        if (asm != null && aggCatKey != null) {
            val catAsmIds = assessments
                .filter { !it.isDeleted && com.example.data.report.engine.DynamicExaminationEngine.classifyAssessmentCategory(it) == aggCatKey }
                .map { it.id }
                .toSet()
            val catSubjects = allMarks
                .filter { !it.isDeleted && it.assessmentId in catAsmIds && it.obtainedMarks != null }
                .map { m ->
                    if (aggCatKey in setOf("MONTHLY", "PILOT", "CET")) {
                        com.example.data.report.engine.DynamicExaminationEngine
                            .canonicalCoreSubjectForGrade(asm.grade, "", m.subjectName) ?: m.subjectName
                    } else m.subjectName
                }
                .distinct()
            (listOf("ALL") + sortSubjectsLogically(catSubjects)).distinct()
        } else if (asm != null) {
            val asmMarks = allMarks.filter { it.assessmentId == asm.id }
            val subs = sortSubjectsLogically(asmMarks.map { it.subjectName }.distinct())
            (listOf("ALL") + subs).distinct()
        } else {
            val asmIds = assessments.map { it.id }
            val subs = sortSubjectsLogically(allMarks.filter { it.assessmentId in asmIds }.map { it.subjectName }.distinct())
            val defaults = listOf("Myanmar", "English", "Mathematics", "Science", "Physics", "Chemistry", "Biology", "Economics")
            (listOf("ALL") + subs + defaults).distinct()
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), listOf("ALL", "Myanmar", "English", "Mathematics", "Science", "Physics", "Chemistry", "Biology", "Economics"))

    fun setAcademicYear(year: String) {
        selectedAcademicYear.value = year
        selectedAssessmentId.value = null
    }

    fun setGrade(grade: String) {
        selectedGrade.value = grade
        selectedAssessmentId.value = null
    }

    fun setAssessmentId(id: Long) {
        selectedAssessmentId.value = id
    }

    fun setSubject(subject: String) {
        selectedSubject.value = subject
    }

    private fun sortSubjectsLogically(subjects: List<String>): List<String> {
        val filtered = subjects.filter {
            !it.equals("All Subjects", ignoreCase = true) &&
                    !it.equals("All", ignoreCase = true) &&
                    !it.equals("ALL", ignoreCase = true) &&
                    it.isNotBlank()
        }
        val priorityMap = mapOf(
            "Myanmar" to 1,
            "English" to 2,
            "English (Language)" to 3,
            "English (Phonics)" to 4,
            "Mathematics" to 5,
            "Science" to 6,
            "Physics" to 7,
            "Chemistry" to 8,
            "Biology" to 9,
            "Economics" to 10,
            "Geography" to 11,
            "History" to 12,
            "Social Studies" to 13,
            "English (International)" to 14
        )
        return filtered.sortedWith(compareBy({ priorityMap[it] ?: 99 }, { it }))
    }

    companion object {
        const val AGG_MONTHLY_ID = -101L
        const val AGG_PILOT_ID = -102L
        const val AGG_WEEKLY_ID = -103L
        const val AGG_CET_ID = -104L
        const val AGG_UNIT_ID = -105L

        fun categoryKeyForAggregateId(id: Long?): String? = when (id) {
            AGG_MONTHLY_ID -> "MONTHLY"
            AGG_PILOT_ID -> "PILOT"
            AGG_WEEKLY_ID -> "WEEKLY"
            AGG_CET_ID -> "CET"
            AGG_UNIT_ID -> "UNIT"
            else -> null
        }

        fun aggregateIdForCategory(categoryKey: String): Long = when (categoryKey) {
            "MONTHLY" -> AGG_MONTHLY_ID
            "PILOT" -> AGG_PILOT_ID
            "WEEKLY" -> AGG_WEEKLY_ID
            "CET" -> AGG_CET_ID
            "UNIT" -> AGG_UNIT_ID
            else -> -199L
        }

        fun aggregateLabelForCategory(categoryKey: String): String = when (categoryKey) {
            "MONTHLY" -> "ALL MONTHLY TESTS"
            "PILOT" -> "ALL PILOT TESTS"
            "WEEKLY" -> "ALL WEEKLY TESTS"
            "CET" -> "ALL CET TESTS"
            "UNIT" -> "ALL UNIT TESTS"
            else -> "ALL TESTS"
        }

        fun normalizeGradeKey(grade: String): String {
            // Strip all Unicode whitespace, format/zero-width chars (\p{Z}, \p{Cf}), hyphens and underscores
            val clean = grade
                .replace(Regex("[\\p{Z}\\p{Cf}\\s\\-_]+"), "")
                .uppercase()
                .replace("GRADE", "")
                .replace("CLASS", "")
                .replace("YEAR", "")
                .replace("PRIMARY", "P")
            return when {
                clean == "KG" || clean == "KINDERGARTEN" || clean == "PRESCHOOL" -> "KG"
                clean.startsWith("G") -> {
                    val digits = clean.removePrefix("G")
                    val n = digits.toIntOrNull()
                        ?: Regex("^(\\d+)").find(digits)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    if (n != null) "G$n" else clean
                }
                clean.startsWith("P") -> {
                    val digits = clean.removePrefix("P")
                    val n = digits.toIntOrNull()
                        ?: Regex("^(\\d+)").find(digits)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    if (n != null) "G$n" else clean
                }
                else -> {
                    val n = clean.toIntOrNull()
                    if (n != null) "G$n" else clean
                }
            }
        }

        fun isGradeMatch(assessmentGrade: String, targetGrade: String): Boolean {
            val asmNorm = normalizeGradeKey(assessmentGrade)
            val targetNorm = normalizeGradeKey(targetGrade)
            if (asmNorm == targetNorm) return true
            val rawAsm = assessmentGrade.trim().uppercase()
            if (rawAsm == "ALL" || rawAsm == "ALL GRADES" || rawAsm == "PRIMARY") {
                val isPrimary = targetNorm in listOf("KG", "G1", "G2", "G3", "G4", "G5")
                if (isPrimary) return true
            }
            return false
        }
    }
}

class ExamRankingViewModelFactory(
    private val assessmentDao: AssessmentDao,
    private val marksDao: MarksDao,
    private val studentDao: StudentDao,
    private val academicYearDao: AcademicYearDao
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ExamRankingViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return ExamRankingViewModel(
                assessmentDao, marksDao, studentDao, academicYearDao
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
