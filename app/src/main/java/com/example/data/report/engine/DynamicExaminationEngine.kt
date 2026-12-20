package com.example.data.report.engine

import com.example.data.local.entity.AssessmentEntity
import com.example.data.local.entity.StudentEntity
import com.example.data.local.entity.StudentMarkEntity
import com.example.data.report.DynamicExamCategoryTable
import com.example.data.report.DynamicSubjectScore
import com.example.data.report.PrimaryCetBlock
import com.example.data.report.PrimaryCustomExamRow
import com.example.data.report.PrimaryExamRow
import com.example.data.report.PrimaryReportSummary
import kotlin.math.roundToInt

object DynamicExaminationEngine {

    fun getCohortActiveStudentIds(
        allStudents: List<StudentEntity>,
        gradeName: String,
        studentClass: String,
        academicYear: String,
        studentMarks: List<StudentMarkEntity>,
        fallbackStudentId: Long
    ): List<Long> {
        val normGrade = gradeName.trim().lowercase()
        val isKg = normGrade == "kg" || normGrade.contains("kindergarten") || normGrade.contains("preschool")

        val cohort = allStudents.filter { st ->
            if (st.isDeleted || st.status.equals("Inactive", ignoreCase = true) || st.status.equals("Transferred", ignoreCase = true)) return@filter false
            val stGrade = st.gradeName.trim().lowercase()
            val gradeMatch = if (isKg) {
                stGrade == "kg" || stGrade.contains("kindergarten") || stGrade.contains("preschool")
            } else {
                stGrade == normGrade
            }
            val classMatch = studentClass.isBlank() || st.className.trim().equals(studentClass.trim(), ignoreCase = true)
            gradeMatch && classMatch
        }.map { it.id }.distinct()

        return if (cohort.isNotEmpty()) {
            cohort
        } else {
            val markedIds = studentMarks.map { it.studentId }.distinct()
            if (markedIds.isNotEmpty()) markedIds else listOf(fallbackStudentId)
        }
    }

    fun canonicalCoreSubjectForGrade(
        gradeName: String,
        studentStream: String,
        rawSubject: String
    ): String? {
        val sn = rawSubject.trim()
        if (sn.isBlank()) return null
        val gKey = com.example.ui.viewmodel.ExamRankingViewModel.normalizeGradeKey(gradeName)
        return when {
            gKey == "KG" -> when {
                sn.equals("Myanmar", ignoreCase = true) -> "Myanmar"
                sn.contains("Phonics", ignoreCase = true) -> "English (Phonics)"
                sn.equals("English", ignoreCase = true) || sn.contains("Language", ignoreCase = true) -> "English (Language)"
                sn.equals("Mathematics", ignoreCase = true) || sn.equals("Math", ignoreCase = true) -> "Mathematics"
                else -> null
            }
            gKey in listOf("G1", "G2", "G3", "G4", "G5") -> when {
                sn.equals("Myanmar", ignoreCase = true) -> "Myanmar"
                sn.equals("English", ignoreCase = true) || sn.contains("Language", ignoreCase = true) -> "English"
                sn.equals("Mathematics", ignoreCase = true) || sn.equals("Math", ignoreCase = true) -> "Mathematics"
                sn.equals("Science", ignoreCase = true) -> "Science"
                sn.equals("Social Studies", ignoreCase = true) || sn.equals("Social", ignoreCase = true) -> "Social Studies"
                else -> null
            }
            gKey in listOf("G6", "G7", "G8", "G9") -> when {
                sn.equals("Myanmar", ignoreCase = true) -> "Myanmar"
                sn.equals("English", ignoreCase = true) || sn.contains("Language", ignoreCase = true) -> "English"
                sn.equals("Mathematics", ignoreCase = true) || sn.equals("Math", ignoreCase = true) -> "Mathematics"
                sn.equals("Science", ignoreCase = true) -> "Science"
                sn.contains("Geo", ignoreCase = true) -> "Geography"
                sn.contains("Hist", ignoreCase = true) -> "History"
                else -> null
            }
            gKey in listOf("G10", "G11", "G12") -> {
                val streamUpper = studentStream.trim().uppercase()
                val isBio = streamUpper.contains("1") || streamUpper.contains("BIO")
                val isEcon = streamUpper.contains("2") || streamUpper.contains("ECON")
                when {
                    sn.equals("Myanmar", ignoreCase = true) -> "Myanmar"
                    sn.equals("English", ignoreCase = true) -> "English"
                    sn.equals("Mathematics", ignoreCase = true) || sn.equals("Math", ignoreCase = true) -> "Mathematics"
                    sn.contains("Phys", ignoreCase = true) -> "Physics"
                    sn.contains("Chem", ignoreCase = true) -> "Chemistry"
                    sn.contains("Bio", ignoreCase = true) -> if (!isEcon || isBio) "Biology" else null
                    sn.contains("Econ", ignoreCase = true) -> if (!isBio || isEcon) "Economics" else null
                    else -> null
                }
            }
            else -> sn
        }
    }

    fun classifyAssessmentCategory(asm: AssessmentEntity): String {
        val cat = asm.assessmentType.trim().uppercase()
        val name = asm.assessmentName.trim().uppercase()
        return when {
            cat.contains("CET") || name.contains("CET") -> "CET"
            cat.contains("PILOT") || name.contains("PILOT") -> "PILOT"
            cat.contains("WEEKLY") || name.contains("WEEKLY") -> "WEEKLY"
            cat.contains("UNIT") || name.contains("UNIT") || cat.contains("LESSON") || name.contains("LCT") -> "UNIT"
            cat.contains("CUSTOM") || name.contains("CUSTOM") || name.contains("INTERNATIONAL") -> "CUSTOM"
            cat.contains("MONTHLY") || name.contains("MONTHLY") -> "MONTHLY"
            else -> "OTHER"
        }
    }

    private fun isMonthlyAssessmentOnly(asm: AssessmentEntity): Boolean {
        return classifyAssessmentCategory(asm) == "MONTHLY"
    }

    fun normalizeCohortMarksForRanking(
        studentMarks: List<StudentMarkEntity>,
        allStudents: List<StudentEntity>,
        assessmentIds: Set<Long>,
        gradeName: String = "",
        coreOnly: Boolean = false
    ): Map<Long, List<StudentMarkEntity>> {
        // Build canonical studentId lookup by (studentCode|name) so classmates' orphan marks merge cleanly
        val studentById = allStudents.associateBy { it.id }
        val canonicalIdByCodeAndName = HashMap<String, Long>(allStudents.size * 2)
        val canonicalIdByCodeOnly = HashMap<String, Long>(allStudents.size * 2)
        for (st in allStudents) {
            val code = st.studentCode.trim().uppercase()
            val name = st.name.trim().lowercase()
            if (code.isNotBlank()) {
                canonicalIdByCodeAndName.putIfAbsent("$code|$name", st.id)
                canonicalIdByCodeOnly.putIfAbsent(code, st.id)
            }
        }

        val marksByCanonicalStudent = HashMap<Long, MutableList<StudentMarkEntity>>()
        for (m in studentMarks) {
            if (m.isDeleted || m.obtainedMarks == null || m.assessmentId !in assessmentIds) continue
            val mCode = m.studentCode.trim().uppercase()
            val mName = m.studentName.trim().lowercase()
            val ownerId = when {
                m.studentId in studentById -> m.studentId
                mCode.isNotBlank() && mName.isNotBlank() -> canonicalIdByCodeAndName["$mCode|$mName"] ?: m.studentId
                mCode.isNotBlank() -> canonicalIdByCodeOnly[mCode] ?: m.studentId
                else -> m.studentId
            }
            marksByCanonicalStudent.getOrPut(ownerId) { mutableListOf() }.add(m)
        }

        val cleanedByStudent = HashMap<Long, List<StudentMarkEntity>>(marksByCanonicalStudent.size)
        for ((stId, rawList) in marksByCanonicalStudent) {
            val stStream = studentById[stId]?.stream.orEmpty()
            val byAsm = rawList.groupBy { it.assessmentId }
            val resultForStudent = ArrayList<StudentMarkEntity>(rawList.size)
            for ((_, asmMarks) in byAsm) {
                val hasMyanmar = asmMarks.any {
                    it.subjectName.trim().equals("Myanmar", ignoreCase = true)
                }
                val perSubject = LinkedHashMap<String, StudentMarkEntity>()
                for (m in asmMarks.sortedBy { it.updatedAt }) {
                    val sn = m.subjectName.trim()
                    val isGeneric = sn.equals("All Subjects", ignoreCase = true) ||
                        sn.equals("All", ignoreCase = true) ||
                        sn.isBlank()
                    val effectiveName = when {
                        isGeneric && !hasMyanmar -> "Myanmar"
                        isGeneric -> continue // Drop stray "All Subjects" row when Myanmar exists
                        else -> sn
                    }
                    val finalSubjectKey = if (coreOnly && gradeName.isNotBlank()) {
                        canonicalCoreSubjectForGrade(gradeName, stStream, effectiveName) ?: continue
                    } else {
                        effectiveName.lowercase()
                    }
                    perSubject[finalSubjectKey] = m
                }
                resultForStudent.addAll(perSubject.values)
            }
            cleanedByStudent[stId] = resultForStudent
        }
        return cleanedByStudent
    }

    fun calculateStudentRank(
        studentId: Long,
        assessmentIds: Set<Long>,
        cohortStudentIds: List<Long>,
        studentMarks: List<StudentMarkEntity>,
        gradeName: String = "",
        allStudents: List<StudentEntity> = emptyList(),
        coreOnly: Boolean = false
    ): Pair<Int?, Int> {
        val totalCohort = if (cohortStudentIds.isNotEmpty()) cohortStudentIds.size else 1

        data class CohortStudentPerformance(
            val studentId: Long,
            val totalObtained: Double,
            val isPassed: Boolean
        )

        val cleanedMarksByStudent = if (allStudents.isNotEmpty() || coreOnly) {
            normalizeCohortMarksForRanking(
                studentMarks = studentMarks,
                allStudents = allStudents,
                assessmentIds = assessmentIds,
                gradeName = gradeName,
                coreOnly = coreOnly
            )
        } else {
            null
        }

        val studentPerformances: List<CohortStudentPerformance> = cohortStudentIds.mapNotNull { stId ->
            val validMarks = if (cleanedMarksByStudent != null) {
                cleanedMarksByStudent[stId].orEmpty()
            } else {
                val rawMarks = studentMarks.filter {
                    !it.isDeleted && it.studentId == stId && it.assessmentId in assessmentIds && it.obtainedMarks != null
                }
                rawMarks
                    .groupBy { it.assessmentId to it.subjectName.trim().lowercase() }
                    .values
                    .mapNotNull { dupes -> dupes.maxByOrNull { it.updatedAt } }
            }
            if (validMarks.isNotEmpty()) {
                val totalObtained: Double = validMarks.mapNotNull { it.obtainedMarks }.sum()
                val isPassed = validMarks.all { (it.obtainedMarks ?: 0.0) >= it.passMark }
                CohortStudentPerformance(stId, totalObtained, isPassed)
            } else {
                null
            }
        }

        if (studentPerformances.isEmpty()) {
            return Pair(null, totalCohort)
        }

        val target = studentPerformances.find { it.studentId == studentId }
            ?: return Pair(null, totalCohort)

        // Tie-preserving rank: Pass students strictly ahead of Fail students, then descending totalObtained
        val strictlyAhead = studentPerformances.count { other ->
            other.isPassed.compareTo(target.isPassed) > 0 ||
                (other.isPassed == target.isPassed && other.totalObtained > target.totalObtained + 0.0001)
        }
        return Pair(strictlyAhead + 1, totalCohort)
    }

    fun getDistinctionThresholdPct(gradeName: String, subjectName: String): Double {
        val sub = subjectName.trim().lowercase()
        val isHighSchool = com.example.data.policy.SchoolPolicy.isHighSchool(gradeName)
        return if (isHighSchool) {
            if (sub.contains("myanmar") || sub.contains("english")) 75.0 else 80.0
        } else {
            if (sub.contains("math")) 80.0 else 75.0
        }
    }

    fun resolveMarkDistinctionThresholdPct(
        gradeName: String,
        subjectName: String,
        marks: List<StudentMarkEntity>
    ): Double {
        val policyFromMark = marks
            .asSequence()
            .filter { it.distinctionMark in 1..it.maxMarks && it.maxMarks > 0 }
            .maxByOrNull { it.updatedAt }
            ?.let { (it.distinctionMark.toDouble() / it.maxMarks.toDouble()) * 100.0 }
        return policyFromMark ?: getDistinctionThresholdPct(gradeName, subjectName)
    }

    fun isDistinctionScore(
        score: Double?,
        maxScore: Double = 100.0,
        gradeName: String = "",
        subjectName: String = "",
        explicitThresholdPct: Double? = null
    ): Boolean {
        if (score == null) return false
        val pct = if (maxScore > 0.0 && maxScore != 100.0) (score / maxScore) * 100.0 else score
        val threshold = explicitThresholdPct ?: getDistinctionThresholdPct(gradeName, subjectName)
        return pct + 1e-6 >= threshold
    }

    fun calculateAllTestRankSummary(
        studentId: Long,
        gradeName: String,
        allAssessments: List<AssessmentEntity>,
        studentMarks: List<StudentMarkEntity>,
        academicYear: String = "",
        allStudents: List<StudentEntity> = emptyList(),
        studentClass: String = "",
        studentStream: String = ""
    ): String? {
        return calculateCategoryRankSummary(
            studentId = studentId,
            gradeName = gradeName,
            categoryKey = "MONTHLY",
            allAssessments = allAssessments,
            studentMarks = studentMarks,
            academicYear = academicYear,
            allStudents = allStudents,
            studentClass = studentClass,
            studentStream = studentStream
        )
    }

    fun calculateAllCategoryRankSummaries(
        studentId: Long,
        gradeName: String,
        allAssessments: List<AssessmentEntity>,
        studentMarks: List<StudentMarkEntity>,
        academicYear: String = "",
        allStudents: List<StudentEntity> = emptyList(),
        studentClass: String = "",
        studentStream: String = ""
    ): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        listOf("MONTHLY", "WEEKLY", "PILOT", "CET", "UNIT").forEach { catKey ->
            val summary = calculateCategoryRankSummary(
                studentId = studentId,
                gradeName = gradeName,
                categoryKey = catKey,
                allAssessments = allAssessments,
                studentMarks = studentMarks,
                academicYear = academicYear,
                allStudents = allStudents,
                studentClass = studentClass,
                studentStream = studentStream
            )
            if (!summary.isNullOrBlank()) {
                result[catKey] = summary
            }
        }
        return result
    }

    fun calculateCategoryRankSummary(
        studentId: Long,
        gradeName: String,
        categoryKey: String,
        allAssessments: List<AssessmentEntity>,
        studentMarks: List<StudentMarkEntity>,
        academicYear: String = "",
        allStudents: List<StudentEntity> = emptyList(),
        studentClass: String = "",
        studentStream: String = ""
    ): String? {
        val cohortIds = getCohortActiveStudentIds(
            allStudents = allStudents,
            gradeName = gradeName,
            studentClass = studentClass,
            academicYear = academicYear,
            studentMarks = studentMarks,
            fallbackStudentId = studentId
        )
        val targetGradeKey = com.example.ui.viewmodel.ExamRankingViewModel.normalizeGradeKey(gradeName)
        val marksForStudent = studentMarks.filter { it.studentId == studentId && it.obtainedMarks != null && !it.isDeleted }
        val markedAssessmentIds = marksForStudent.map { it.assessmentId }.toSet()

        val completedCategoryAssessments = allAssessments.filter { asm ->
            if (asm.isDeleted || !markedAssessmentIds.contains(asm.id)) return@filter false
            if (classifyAssessmentCategory(asm) != categoryKey) return@filter false
            val asmGradeKey = com.example.ui.viewmodel.ExamRankingViewModel.normalizeGradeKey(asm.grade)
            val matchesGrade = when {
                asm.grade.isBlank() || asm.grade.equals("ALL GRADES", ignoreCase = true) || asm.grade.equals("ALL", ignoreCase = true) -> true
                asmGradeKey == targetGradeKey -> true
                targetGradeKey == "KG" && (asm.grade.contains("KINDERGARTEN", ignoreCase = true) || asm.grade.contains("PRESCHOOL", ignoreCase = true)) -> true
                targetGradeKey in listOf("G1", "G2", "G3", "G4", "G5") && asm.grade.contains("PRIMARY", ignoreCase = true) -> true
                targetGradeKey in listOf("G6", "G7", "G8", "G9") && asm.grade.contains("SECONDARY", ignoreCase = true) -> true
                targetGradeKey in listOf("G10", "G11", "G12") && asm.grade.contains("HIGH", ignoreCase = true) -> true
                else -> false
            }
            val matchesYear = asm.academicYear.isBlank() ||
                    academicYear.isBlank() ||
                    asm.academicYear.equals(academicYear, ignoreCase = true) ||
                    (academicYear == "2026-2027" && asm.academicYear == "2025-2026")
            matchesGrade && matchesYear
        }

        if (completedCategoryAssessments.isEmpty()) return null

        val asmIds = completedCategoryAssessments.map { it.id }.toSet()
        val effectiveStudents = if (allStudents.any { it.id == studentId }) {
            allStudents
        } else {
            allStudents + StudentEntity(
                id = studentId,
                studentCode = "",
                name = "",
                gender = "",
                dateOfBirth = "",
                gradeName = gradeName,
                className = studentClass,
                rollNumber = 0,
                parentName = "",
                phone = "",
                address = "",
                stream = studentStream
            )
        }
        val cleanedByStudent = normalizeCohortMarksForRanking(
            studentMarks = studentMarks,
            allStudents = effectiveStudents,
            assessmentIds = asmIds,
            gradeName = gradeName,
            coreOnly = (categoryKey in setOf("MONTHLY", "PILOT", "CET"))
        )
        val studentCleanMarks = cleanedByStudent[studentId].orEmpty()
        if (studentCleanMarks.isEmpty()) return null

        val (rankVal, totalCohort) = calculateStudentRank(
            studentId = studentId,
            assessmentIds = asmIds,
            cohortStudentIds = cohortIds,
            studentMarks = studentMarks,
            gradeName = gradeName,
            allStudents = effectiveStudents,
            coreOnly = (categoryKey in setOf("MONTHLY", "PILOT", "CET"))
        )
        if (rankVal == null) return null

        val dedupedStudentTotal = studentCleanMarks.sumOf { it.obtainedMarks ?: 0.0 }
        val roundedTotal = (dedupedStudentTotal * 10.0).roundToInt() / 10.0
        val totalStr = if (roundedTotal % 1.0 == 0.0) "${roundedTotal.toInt()}" else "$roundedTotal"
        val examCount = studentCleanMarks.map { it.assessmentId }.distinct().size
        return "$rankVal/$totalCohort  (Total: $totalStr | $examCount ${if (examCount == 1) "test" else "tests"})"
    }

    private val ACADEMIC_MONTH_ORDER = listOf(
        "june", "july", "august", "september", "october", "november",
        "december", "january", "february", "march", "april", "may"
    )

    fun monthOrderIndex(periodText: String): Int {
        val t = periodText.trim().lowercase()
        if (t.isBlank()) return -1
        val exact = ACADEMIC_MONTH_ORDER.indexOfFirst { t == it || t.startsWith(it.take(3)) }
        if (exact >= 0) return exact
        val partial = ACADEMIC_MONTH_ORDER.indexOfFirst { t.contains(it) || t.contains(it.take(3)) }
        return partial
    }

    private fun monthOrderIndex(asm: AssessmentEntity): Int {
        val idxM = monthOrderIndex(asm.month)
        if (idxM >= 0) return idxM
        val idxN = monthOrderIndex(asm.assessmentName)
        return if (idxN >= 0) idxN else 99
    }

    private fun matchesMonthTerm(asm: AssessmentEntity, termLower: String): Boolean {
        if (termLower.isBlank()) return false
        val abbr = termLower.take(3)
        return asm.month.trim().lowercase() == termLower ||
            asm.assessmentName.lowercase().contains(termLower) ||
            asm.assessmentType.lowercase().contains(termLower) ||
            (abbr.length == 3 && (asm.month.lowercase().contains(abbr) || asm.assessmentName.lowercase().contains(abbr)))
    }

    /**
     * Computes overall Academic % across all completed non-deleted grade exams in the academic year,
     * deduplicated per (assessmentId, subjectName) for cumulative SGI calculation.
     */
    fun calculateOverallAcademicSummary(
        studentId: Long,
        gradeName: String,
        allAssessments: List<AssessmentEntity>,
        studentMarks: List<StudentMarkEntity>,
        academicYear: String = ""
    ): Double? {
        val targetGradeKey = com.example.ui.viewmodel.ExamRankingViewModel.normalizeGradeKey(gradeName)
        val marksForStudent = studentMarks.filter { it.studentId == studentId && it.obtainedMarks != null && !it.isDeleted }
        val markedAsmIds = marksForStudent.map { it.assessmentId }.toSet()

        val gradeAsmIds = allAssessments.filter { asm ->
            if (asm.isDeleted || asm.id !in markedAsmIds) return@filter false
            val asmGradeKey = com.example.ui.viewmodel.ExamRankingViewModel.normalizeGradeKey(asm.grade)
            val matchesGrade = when {
                asm.grade.isBlank() || asm.grade.equals("ALL GRADES", ignoreCase = true) || asm.grade.equals("ALL", ignoreCase = true) -> true
                asmGradeKey == targetGradeKey -> true
                targetGradeKey == "KG" && (asm.grade.contains("KINDERGARTEN", ignoreCase = true) || asm.grade.contains("PRESCHOOL", ignoreCase = true)) -> true
                targetGradeKey in listOf("G1", "G2", "G3", "G4", "G5") && asm.grade.contains("PRIMARY", ignoreCase = true) -> true
                targetGradeKey in listOf("G6", "G7", "G8", "G9") && asm.grade.contains("SECONDARY", ignoreCase = true) -> true
                targetGradeKey in listOf("G10", "G11", "G12") && asm.grade.contains("HIGH", ignoreCase = true) -> true
                else -> false
            }
            val matchesYear = asm.academicYear.isBlank() ||
                academicYear.isBlank() ||
                asm.academicYear.equals(academicYear, ignoreCase = true) ||
                (academicYear == "2026-2027" && asm.academicYear == "2025-2026")
            matchesGrade && matchesYear
        }.map { it.id }.toSet()

        if (gradeAsmIds.isEmpty()) return null

        val deduped = marksForStudent
            .filter { it.assessmentId in gradeAsmIds }
            .groupBy { it.assessmentId to it.subjectName.trim().lowercase() }
            .values
            .mapNotNull { it.maxByOrNull { m -> m.updatedAt } }

        val sumObt = deduped.sumOf { it.obtainedMarks ?: 0.0 }
        val sumMax = deduped.sumOf { it.maxMarks.toDouble().coerceAtLeast(1.0) }
        return if (sumMax > 0.0) (sumObt / sumMax) * 100.0 else null
    }

    fun generateDynamicExamTables(
        studentId: Long,
        gradeName: String,
        selectedMonthOrPeriod: String,
        allAssessments: List<AssessmentEntity>,
        studentMarks: List<StudentMarkEntity>,
        academicYear: String = "",
        allStudents: List<StudentEntity> = emptyList(),
        studentClass: String = "",
        selectedMonthlyMonths: List<String> = emptyList()
    ): List<DynamicExamCategoryTable> {
        val normalizedGrade = gradeName.trim().lowercase()
        val isKg = normalizedGrade == "kg" || normalizedGrade.contains("kindergarten") || normalizedGrade.contains("preschool")
        val isPrimary = normalizedGrade in listOf("g1", "g2", "g3", "g4", "g5", "grade 1", "grade 2", "grade 3", "grade 4", "grade 5")

        val cohortIds = getCohortActiveStudentIds(
            allStudents = allStudents,
            gradeName = gradeName,
            studentClass = studentClass,
            academicYear = academicYear,
            studentMarks = studentMarks,
            fallbackStudentId = studentId
        )

        if (isKg) {
            return generateKgExamTables(
                studentId = studentId,
                selectedMonthOrPeriod = selectedMonthOrPeriod,
                allAssessments = allAssessments,
                studentMarks = studentMarks,
                academicYear = academicYear,
                cohortIds = cohortIds,
                selectedMonthlyMonths = selectedMonthlyMonths,
                allStudents = allStudents
            )
        }

        if (isPrimary) {
            return generatePrimaryExamTables(
                studentId = studentId,
                gradeName = gradeName,
                selectedMonthOrPeriod = selectedMonthOrPeriod,
                allAssessments = allAssessments,
                studentMarks = studentMarks,
                academicYear = academicYear,
                cohortIds = cohortIds,
                selectedMonthlyMonths = selectedMonthlyMonths,
                allStudents = allStudents
            )
        }

        // 1. Filter assessments matching grade and academic year strictly
        val gradeAssessments = allAssessments.filter { asm ->
            if (asm.isDeleted) return@filter false
            val asmGradeKey = com.example.ui.viewmodel.ExamRankingViewModel.normalizeGradeKey(asm.grade)
            val targetGradeKey = com.example.ui.viewmodel.ExamRankingViewModel.normalizeGradeKey(gradeName)

            val matchesGrade = when {
                asm.grade.isBlank() || asm.grade.equals("ALL GRADES", ignoreCase = true) || asm.grade.equals("ALL", ignoreCase = true) -> true
                asmGradeKey == targetGradeKey -> true
                targetGradeKey in listOf("G6", "G7", "G8", "G9") && asm.grade.contains("SECONDARY", ignoreCase = true) -> true
                targetGradeKey in listOf("G10", "G11", "G12") && asm.grade.contains("HIGH", ignoreCase = true) -> true
                targetGradeKey in listOf("G1", "G2", "G3", "G4", "G5") && asm.grade.contains("PRIMARY", ignoreCase = true) -> true
                else -> false
            }

            val matchesYear = asm.academicYear.isBlank() ||
                    academicYear.isBlank() ||
                    asm.academicYear.equals(academicYear, ignoreCase = true) ||
                    (academicYear == "2026-2027" && asm.academicYear == "2025-2026")

            matchesGrade && matchesYear
        }

        // 2. Filter assessments by selected month(s)/period if specified (Weekly & Monthly filter by month; Pilot & CET do NOT)
        val effectiveMonthlyTerms = selectedMonthlyMonths
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(4)

        val filteredAssessments = if (selectedMonthOrPeriod.isBlank() ||
            selectedMonthOrPeriod.equals("All Months", ignoreCase = true) ||
            selectedMonthOrPeriod.equals("All Periods", ignoreCase = true)
        ) {
            gradeAssessments
        } else {
            val term = selectedMonthOrPeriod.lowercase()
            gradeAssessments.filter { asm ->
                val cat = asm.assessmentType.trim().uppercase()
                // Pilot Test and CET do NOT filter by report month
                if (cat.contains("PILOT") || cat.contains("CET")) {
                    true
                } else if (cat.contains("MONTHLY") && effectiveMonthlyTerms.isNotEmpty()) {
                    effectiveMonthlyTerms.any { mTerm -> matchesMonthTerm(asm, mTerm) }
                } else {
                    matchesMonthTerm(asm, term) || asm.academicYear.lowercase().contains(term)
                }
            }
        }

        // 3. Find marks for this student strictly by studentId with non-null obtainedMarks
        val marksForStudent = studentMarks.filter { it.studentId == studentId && it.obtainedMarks != null && !it.isDeleted }
        val markedAssessmentIds = marksForStudent.map { it.assessmentId }.toSet()

        // Completed assessments for this student MUST have actual student marks
        val completedAssessments = filteredAssessments.filter { asm ->
            markedAssessmentIds.contains(asm.id)
        }

        if (completedAssessments.isEmpty()) {
            return emptyList()
        }

        // 4. Group completed assessments dynamically by Category
        val groupedByCategory = completedAssessments.groupBy { asm ->
            val cat = asm.assessmentType.trim().uppercase()
            when {
                cat.contains("MONTHLY") -> "MONTHLY_TESTS"
                cat.contains("CET") -> "CET_EXAMINATIONS"
                cat.contains("PILOT") -> "PILOT_TESTS"
                cat.contains("WEEKLY") -> "WEEKLY_TESTS"
                cat.contains("UNIT") || cat.contains("LESSON") -> "UNIT_ASSESSMENTS"
                else -> "OTHER_EXAMINATIONS"
            }
        }

        val resultTables = mutableListOf<DynamicExamCategoryTable>()

        groupedByCategory.forEach { (catKey, rawAssessmentsInCat) ->
            val assessmentsInCat = if (catKey == "MONTHLY_TESTS") {
                rawAssessmentsInCat.sortedWith(compareBy<AssessmentEntity>({ monthOrderIndex(it) }, { it.id }))
            } else {
                rawAssessmentsInCat
            }
            val catTitle = when (catKey) {
                "MONTHLY_TESTS" -> "Monthly Examinations Record"
                "CET_EXAMINATIONS" -> "CET (Comprehensive Evaluation Test) Record"
                "PILOT_TESTS" -> "Pilot Exam Performance Record"
                "WEEKLY_TESTS" -> "Weekly Test Performance Record"
                "UNIT_ASSESSMENTS" -> "Unit & Lesson Completion Assessments"
                else -> "Academic Examinations Record"
            }

            val isWeekly = catKey == "WEEKLY_TESTS"
            val isMonthly = catKey == "MONTHLY_TESTS"
            val examTitles: List<String> = if (isWeekly) listOf("WT1", "WT2", "WT3", "WT4") else assessmentsInCat.map { asm -> asm.assessmentName }.distinct()
            val asmIdsInCat = assessmentsInCat.map { it.id }.toSet()

            // Normalize category marks (strips stray "All Subjects" duplicates & restricts Monthly to Core subjects)
            val studentStream = allStudents.find { it.id == studentId }?.stream.orEmpty()
            val categoryMarks = normalizeCohortMarksForRanking(
                studentMarks = studentMarks,
                allStudents = allStudents,
                assessmentIds = asmIdsInCat,
                gradeName = gradeName,
                coreOnly = isMonthly
            )[studentId].orEmpty()

            val displaySubjectFor: (StudentMarkEntity) -> String = { mark ->
                if (isMonthly) {
                    canonicalCoreSubjectForGrade(gradeName, studentStream, mark.subjectName) ?: mark.subjectName.trim()
                } else {
                    mark.subjectName.trim()
                }
            }

            // Group marks by normalized Subject Name
            val subjectNames = categoryMarks.map(displaySubjectFor).distinct().sorted()

            val subjectRows = mutableListOf<DynamicSubjectScore>()
            var sumObtainedAllSubjects = 0.0
            var sumMaxAllSubjects = 0.0

            subjectNames.forEach { subName ->
                val subMarks = categoryMarks.filter { displaySubjectFor(it) == subName }
                val scoreMap = mutableMapOf<String, Double?>()
                var subObtained = 0.0
                var subMax = 0.0

                if (isWeekly) {
                    val fixedWeeks = listOf("WT1", "WT2", "WT3", "WT4")
                    fixedWeeks.forEach { wtKey ->
                        val matchedAsm = assessmentsInCat.find { asm ->
                            asm.weekNumber.equals(wtKey, ignoreCase = true) ||
                                    asm.assessmentName.contains(wtKey, ignoreCase = true) ||
                                    asm.assessmentType.contains(wtKey, ignoreCase = true)
                        }
                        val markObj = if (matchedAsm != null) {
                            subMarks.filter { it.assessmentId == matchedAsm.id }.maxByOrNull { it.updatedAt }
                        } else null
                        val markVal: Double? = markObj?.obtainedMarks
                        scoreMap[wtKey] = markVal
                        if (markVal != null) {
                            subObtained += markVal
                            subMax += markObj?.maxMarks?.toDouble() ?: 50.0
                        }
                    }
                } else {
                    assessmentsInCat.forEach { asm ->
                        val markObj = subMarks.filter { it.assessmentId == asm.id }.maxByOrNull { it.updatedAt }
                        val markVal: Double? = markObj?.obtainedMarks
                        scoreMap[asm.assessmentName] = markVal
                        if (markVal != null) {
                            subObtained += markVal
                            subMax += markObj.maxMarks.toDouble()
                        }
                    }
                }

                val avgPct = if (subMax > 0) (subObtained / subMax) * 100.0 else 0.0
                val distThresholdPct = resolveMarkDistinctionThresholdPct(gradeName, subName, subMarks)
                val gradeLetter = computeGradeLetter(avgPct)
                val isPass = avgPct >= 50.0
                val distinction = when {
                    avgPct + 1e-6 >= distThresholdPct -> "Distinction (D)"
                    avgPct >= 75.0 -> "Merit (M)"
                    avgPct >= 50.0 -> "Pass (P)"
                    else -> "Needs Improvement"
                }

                subjectRows.add(
                    DynamicSubjectScore(
                        subjectName = subName,
                        category = "ACADEMIC",
                        examScores = scoreMap,
                        totalObtained = (subObtained * 10.0).roundToInt() / 10.0,
                        maxPossible = subMax,
                        averagePercentage = (avgPct * 10.0).roundToInt() / 10.0,
                        gradeLetter = gradeLetter,
                        isPass = isPass,
                        distinctionBadge = distinction,
                        distinctionThresholdPct = distThresholdPct
                    )
                )

                sumObtainedAllSubjects += subObtained
                sumMaxAllSubjects += subMax
            }

            val catAvg = if (sumMaxAllSubjects > 0) (sumObtainedAllSubjects / sumMaxAllSubjects) * 100.0 else 0.0

            val examRanksMap = mutableMapOf<String, String>()
            if (isWeekly) {
                listOf("WT1", "WT2", "WT3", "WT4").forEach { wtKey ->
                    val matchedAsm = assessmentsInCat.find { asm ->
                        asm.weekNumber.equals(wtKey, ignoreCase = true) ||
                                asm.assessmentName.contains(wtKey, ignoreCase = true) ||
                                asm.assessmentType.contains(wtKey, ignoreCase = true)
                    }
                    if (matchedAsm != null) {
                        val (r, tot) = calculateStudentRank(
                            studentId = studentId,
                            assessmentIds = setOf(matchedAsm.id),
                            cohortStudentIds = cohortIds,
                            studentMarks = studentMarks,
                            gradeName = gradeName,
                            allStudents = allStudents,
                            coreOnly = isMonthly
                        )
                        if (r != null) {
                            examRanksMap[wtKey] = "$r/$tot"
                        }
                    }
                }
            } else {
                assessmentsInCat.forEach { asm ->
                    val (r, tot) = calculateStudentRank(
                        studentId = studentId,
                        assessmentIds = setOf(asm.id),
                        cohortStudentIds = cohortIds,
                        studentMarks = studentMarks,
                        gradeName = gradeName,
                        allStudents = allStudents,
                        coreOnly = isMonthly
                    )
                    if (r != null) {
                        examRanksMap[asm.assessmentName] = "$r/$tot"
                    }
                }
            }

            // Fallback table-level rank: prefer the selected month's individual exam if matched cleanly, else category aggregate
            val selectedPeriodTerm = selectedMonthOrPeriod.trim().lowercase()
            val periodMatchedAsms = if (selectedPeriodTerm.isNotBlank() &&
                selectedPeriodTerm != "all months" &&
                selectedPeriodTerm != "all periods"
            ) {
                assessmentsInCat.filter { asm ->
                    asm.month.trim().lowercase() == selectedPeriodTerm ||
                            asm.assessmentName.lowercase().contains(selectedPeriodTerm)
                }
            } else emptyList()

            val primaryRankAsmIds = if (periodMatchedAsms.size == 1) {
                setOf(periodMatchedAsms.first().id)
            } else {
                asmIdsInCat
            }

            val (rankVal, totalCohort) = calculateStudentRank(
                studentId = studentId,
                assessmentIds = primaryRankAsmIds,
                cohortStudentIds = cohortIds,
                studentMarks = studentMarks,
                gradeName = gradeName,
                allStudents = allStudents,
                coreOnly = isMonthly
            )

            resultTables.add(
                DynamicExamCategoryTable(
                    categoryKey = catKey,
                    categoryTitle = catTitle,
                    discoveredExams = examTitles,
                    subjectRows = subjectRows,
                    totalMarksAcrossExams = (sumObtainedAllSubjects * 10.0).roundToInt() / 10.0,
                    maxPossibleAcrossExams = sumMaxAllSubjects,
                    overallCategoryAverage = (catAvg * 10.0).roundToInt() / 10.0,
                    overallCategoryGrade = computeGradeLetter(catAvg),
                    classRank = rankVal,
                    totalStudentsInClass = totalCohort,
                    examRanks = examRanksMap
                )
            )
        }

        return resultTables
    }

    private fun generateKgExamTables(
        studentId: Long,
        selectedMonthOrPeriod: String,
        allAssessments: List<AssessmentEntity>,
        studentMarks: List<StudentMarkEntity>,
        academicYear: String = "",
        cohortIds: List<Long> = emptyList(),
        selectedMonthlyMonths: List<String> = emptyList(),
        allStudents: List<StudentEntity> = emptyList()
    ): List<DynamicExamCategoryTable> {
        // Filter assessments for KG that are strictly MONTHLY TESTS only and match academic year
        val kgAssessments = allAssessments.filter { asm ->
            val g = asm.grade.trim().lowercase()
            val gKey = com.example.ui.viewmodel.ExamRankingViewModel.normalizeGradeKey(asm.grade)
            val matchesGrade = (g == "kg" || gKey == "KG" || g.contains("kindergarten") || g.contains("preschool") || g.isBlank() ||
                    asm.grade.equals("ALL GRADES", ignoreCase = true) || asm.grade.equals("ALL", ignoreCase = true)) &&
                    (asm.assessmentType.uppercase().contains("MONTHLY") || asm.assessmentName.uppercase().contains("MONTHLY")) &&
                    !asm.assessmentType.uppercase().contains("CET") &&
                    !asm.assessmentType.uppercase().contains("PILOT") &&
                    !asm.assessmentType.uppercase().contains("WEEKLY") &&
                    !asm.assessmentType.uppercase().contains("LESSON") &&
                    !asm.assessmentType.uppercase().contains("CUSTOM")
            val matchesYear = asm.academicYear.isBlank() ||
                    academicYear.isBlank() ||
                    asm.academicYear.equals(academicYear, ignoreCase = true) ||
                    (academicYear == "2026-2027" && asm.academicYear == "2025-2026")
            matchesGrade && matchesYear
        }

        // Filter by selected month(s)/period if specified
        val effectiveMonthlyTerms = selectedMonthlyMonths
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(4)

        val filteredMonthlyAssessments = if (effectiveMonthlyTerms.isNotEmpty()) {
            kgAssessments.filter { asm -> effectiveMonthlyTerms.any { mTerm -> matchesMonthTerm(asm, mTerm) } }
                .sortedWith(compareBy<AssessmentEntity>({ monthOrderIndex(it) }, { it.id }))
        } else if (selectedMonthOrPeriod.isBlank() ||
            selectedMonthOrPeriod.equals("All Months", ignoreCase = true) ||
            selectedMonthOrPeriod.equals("All Periods", ignoreCase = true)
        ) {
            kgAssessments
        } else {
            val term = selectedMonthOrPeriod.lowercase()
            kgAssessments.filter { asm ->
                matchesMonthTerm(asm, term) || asm.academicYear.lowercase().contains(term)
            }
        }

        val marksForStudent = studentMarks.filter { it.studentId == studentId && it.obtainedMarks != null && !it.isDeleted }
        val markedAssessmentIds = marksForStudent.map { it.assessmentId }.toSet()

        val completedAssessments = filteredMonthlyAssessments.filter { asm ->
            !asm.isDeleted && markedAssessmentIds.contains(asm.id)
        }

        // Rule: If there is no Monthly Test in the selected month, hide the Academic Assessment table (return empty list)
        if (completedAssessments.isEmpty()) {
            return emptyList()
        }

        val examTitles = completedAssessments.map { it.assessmentName }.distinct()
        val asmIds = completedAssessments.map { it.id }.toSet()
        val categoryMarks = marksForStudent.filter { it.assessmentId in asmIds }

        // Define KG Mandatory Subject Orders & Categories
        val academicSubjectsDef = listOf("Myanmar", "English (Phonics)", "English (Language)", "Mathematics")
        val additionalSubjectsDef = listOf("PE", "Music")

        val allKgSubjects = academicSubjectsDef + additionalSubjectsDef

        val subjectRows = mutableListOf<DynamicSubjectScore>()
        var sumObtainedAcademic = 0.0
        var sumMaxAcademic = 0.0

        val hasMyanmarMarks = categoryMarks.any { it.subjectName.equals("Myanmar", ignoreCase = true) }

        allKgSubjects.forEach { subName ->
            val isAcademic = academicSubjectsDef.contains(subName)
            val subCategory = if (isAcademic) "ACADEMIC" else "ADDITIONAL"

            val subMarks = categoryMarks.filter { mark ->
                val sn = mark.subjectName.trim()
                sn.equals(subName, ignoreCase = true) ||
                        (subName == "Myanmar" && !hasMyanmarMarks && (sn.equals("All Subjects", ignoreCase = true) || sn.equals("All", ignoreCase = true))) ||
                        (subName == "English (Phonics)" && sn.contains("Phonics", ignoreCase = true)) ||
                        (subName == "English (Language)" && (sn.equals("English", ignoreCase = true) || sn.contains("Language", ignoreCase = true))) ||
                        (subName == "Mathematics" && (sn.equals("Math", ignoreCase = true) || sn.startsWith("Math", ignoreCase = true))) ||
                        (subName == "PE" && (sn.equals("PE", ignoreCase = true) || sn.contains("Physical Education", ignoreCase = true) || sn.contains("(PE)", ignoreCase = true))) ||
                        (subName == "Music" && (sn.equals("Music", ignoreCase = true) || sn.contains("Music", ignoreCase = true)))
            }

            val scoreMap = mutableMapOf<String, Double?>()
            var subObtained = 0.0
            var subMax = 0.0
            var hasAnyMark = false

            completedAssessments.forEach { asm ->
                val markObj = subMarks.filter { it.assessmentId == asm.id }.maxByOrNull { it.updatedAt }
                val markVal: Double? = markObj?.obtainedMarks
                scoreMap[asm.assessmentName] = markVal
                if (markVal != null) {
                    subObtained += markVal
                    subMax += markObj.maxMarks.toDouble()
                    hasAnyMark = true
                }
            }

            val avgPct = if (subMax > 0) (subObtained / subMax) * 100.0 else 0.0
            val distThresholdPct = resolveMarkDistinctionThresholdPct("KG", subName, subMarks)
            val gradeLetter = if (hasAnyMark) computeGradeLetter(avgPct) else "-"
            val isPass = avgPct >= 50.0
            val distinction = when {
                !hasAnyMark -> "-"
                avgPct + 1e-6 >= distThresholdPct -> "Distinction (D)"
                avgPct >= 75.0 -> "Merit (M)"
                avgPct >= 50.0 -> "Pass (P)"
                else -> "Needs Improvement"
            }

            subjectRows.add(
                DynamicSubjectScore(
                    subjectName = subName,
                    category = subCategory,
                    examScores = scoreMap,
                    totalObtained = if (hasAnyMark) (subObtained * 10.0).roundToInt() / 10.0 else 0.0,
                    maxPossible = if (hasAnyMark) subMax else 0.0,
                    averagePercentage = if (hasAnyMark) (avgPct * 10.0).roundToInt() / 10.0 else 0.0,
                    gradeLetter = gradeLetter,
                    isPass = isPass,
                    distinctionBadge = distinction,
                    distinctionThresholdPct = distThresholdPct
                )
            )

            // Include ONLY the academic subjects with actual marks in Total Marks
            if (isAcademic && hasAnyMark) {
                sumObtainedAcademic += subObtained
                sumMaxAcademic += subMax
            }
        }

        val catAvg = if (sumMaxAcademic > 0) (sumObtainedAcademic / sumMaxAcademic) * 100.0 else 0.0

        val kgExamRanks = mutableMapOf<String, String>()
        completedAssessments.forEach { asm ->
            val (r, tot) = calculateStudentRank(
                studentId = studentId,
                assessmentIds = setOf(asm.id),
                cohortStudentIds = cohortIds,
                studentMarks = studentMarks,
                gradeName = "KG",
                allStudents = allStudents,
                coreOnly = true
            )
            if (r != null) {
                kgExamRanks[asm.assessmentName] = "$r/$tot"
            }
        }

        val (rankVal, totalCohort) = calculateStudentRank(
            studentId = studentId,
            assessmentIds = asmIds,
            cohortStudentIds = cohortIds,
            studentMarks = studentMarks,
            gradeName = "KG",
            allStudents = allStudents,
            coreOnly = true
        )

        return listOf(
            DynamicExamCategoryTable(
                categoryKey = "MONTHLY_TESTS",
                categoryTitle = "Monthly Assessment (Kindergarten)",
                discoveredExams = examTitles,
                subjectRows = subjectRows,
                totalMarksAcrossExams = (sumObtainedAcademic * 10.0).roundToInt() / 10.0,
                maxPossibleAcrossExams = sumMaxAcademic,
                overallCategoryAverage = (catAvg * 10.0).roundToInt() / 10.0,
                overallCategoryGrade = computeGradeLetter(catAvg),
                classRank = rankVal,
                totalStudentsInClass = totalCohort,
                examRanks = kgExamRanks
            )
        )
    }

    private fun computeGradeLetter(pct: Double): String {
        return when {
            pct >= 90.0 -> "A+"
            pct >= 80.0 -> "A"
            pct >= 70.0 -> "B"
            pct >= 60.0 -> "C"
            pct >= 50.0 -> "D"
            else -> "F"
        }
    }

    private fun generatePrimaryExamTables(
        studentId: Long,
        gradeName: String,
        selectedMonthOrPeriod: String,
        allAssessments: List<AssessmentEntity>,
        studentMarks: List<StudentMarkEntity>,
        academicYear: String = "",
        cohortIds: List<Long> = emptyList(),
        selectedMonthlyMonths: List<String> = emptyList(),
        allStudents: List<StudentEntity> = emptyList()
    ): List<DynamicExamCategoryTable> {
        val summary = buildPrimaryReportSummary(
            studentId = studentId,
            gradeName = gradeName,
            selectedMonthOrPeriod = selectedMonthOrPeriod,
            allAssessments = allAssessments,
            studentMarks = studentMarks,
            academicYear = academicYear,
            cohortIds = cohortIds,
            allStudents = allStudents
        )

        val resultTables = mutableListOf<DynamicExamCategoryTable>()

        val coreSubjectsDef = listOf("Myanmar", "English", "Mathematics", "Science", "Social Studies")

        // 1. Monthly Tests Category Table
        if (summary.monthlyTests.isNotEmpty()) {
            val monthlyAsmIds = allAssessments.filter { asm ->
                val cat = asm.assessmentType.uppercase()
                val name = asm.assessmentName.uppercase()
                (cat.contains("MONTHLY") || name.contains("MONTHLY")) && !cat.contains("CET") && !cat.contains("UNIT") && !cat.contains("CUSTOM")
            }.map { it.id }.toSet()

            val effectiveMonthlyTerms = selectedMonthlyMonths
                .map { it.trim().lowercase() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(4)
            val term = selectedMonthOrPeriod.trim().lowercase()
            val isSpecificMonth = term.isNotBlank() && term != "all months" && term != "all periods"
            val targetAssessments = allAssessments.filter { asm ->
                !asm.isDeleted && monthlyAsmIds.contains(asm.id) && if (effectiveMonthlyTerms.isNotEmpty()) {
                    effectiveMonthlyTerms.any { mTerm -> matchesMonthTerm(asm, mTerm) }
                } else if (isSpecificMonth) {
                    matchesMonthTerm(asm, term)
                } else true
            }.sortedWith(compareBy<AssessmentEntity>({ monthOrderIndex(it) }, { it.id }))
            val activeMonthlyAsmIds = if (targetAssessments.isNotEmpty()) targetAssessments.map { it.id }.toSet() else monthlyAsmIds
            val monthlyMarks = studentMarks.filter { it.studentId == studentId && it.obtainedMarks != null && !it.isDeleted && it.assessmentId in activeMonthlyAsmIds }
            val completedTargetAssessments = targetAssessments.filter { asm -> monthlyMarks.any { it.assessmentId == asm.id } }

            val rows = coreSubjectsDef.map { subName ->
                val subMarks = monthlyMarks.filter { mark ->
                    mark.subjectName.equals(subName, ignoreCase = true) ||
                            (subName == "Mathematics" && mark.subjectName.equals("Math", ignoreCase = true)) ||
                            (subName == "Social Studies" && mark.subjectName.equals("Social", ignoreCase = true))
                }
                val markObj = subMarks.maxByOrNull { it.updatedAt } ?: subMarks.firstOrNull()
                val markVal = markObj?.obtainedMarks
                val maxVal = markObj?.maxMarks?.toDouble() ?: 100.0
                val hasMark = markVal != null

                val scoreMap = mutableMapOf<String, Double?>()
                if (completedTargetAssessments.isNotEmpty()) {
                    completedTargetAssessments.forEach { asm ->
                        val m = subMarks.filter { it.assessmentId == asm.id }.maxByOrNull { it.updatedAt }
                        scoreMap[asm.assessmentName] = m?.obtainedMarks
                    }
                } else if (targetAssessments.isNotEmpty()) {
                    targetAssessments.forEach { asm ->
                        val m = subMarks.filter { it.assessmentId == asm.id }.maxByOrNull { it.updatedAt }
                        scoreMap[asm.assessmentName] = m?.obtainedMarks
                    }
                } else {
                    scoreMap["Total"] = markVal
                }

                val avgPct = if (hasMark && maxVal > 0) (markVal / maxVal) * 100.0 else 0.0
                val distThresholdPct = resolveMarkDistinctionThresholdPct(gradeName, subName, listOfNotNull(markObj))
                val gradeLetter = if (hasMark) computeGradeLetter(avgPct) else "-"
                val isPass = hasMark && markVal >= (maxVal * 0.40)
                val distinctionBadge = when {
                    !hasMark -> "-"
                    avgPct + 1e-6 >= distThresholdPct -> "Distinction (D)"
                    avgPct >= 75.0 -> "Merit (M)"
                    avgPct >= 40.0 -> "Pass (P)"
                    else -> "Needs Improvement"
                }

                DynamicSubjectScore(
                    subjectName = subName,
                    category = "ACADEMIC",
                    examScores = scoreMap,
                    totalObtained = if (hasMark) markVal else 0.0,
                    maxPossible = if (hasMark) maxVal else 0.0,
                    averagePercentage = if (hasMark) (avgPct * 10.0).roundToInt() / 10.0 else 0.0,
                    gradeLetter = gradeLetter,
                    isPass = isPass,
                    distinctionBadge = distinctionBadge,
                    distinctionThresholdPct = distThresholdPct
                )
            }

            val totalObtained = rows.filter { it.maxPossible > 0 }.sumOf { it.totalObtained }
            val totalMax = rows.filter { it.maxPossible > 0 }.sumOf { it.maxPossible }
            val avg = if (totalMax > 0) (totalObtained / totalMax) * 100.0 else 0.0

            val primaryExamRanks = mutableMapOf<String, String>()
            completedTargetAssessments.forEach { asm ->
                val (r, tot) = calculateStudentRank(
                    studentId = studentId,
                    assessmentIds = setOf(asm.id),
                    cohortStudentIds = cohortIds,
                    studentMarks = studentMarks,
                    gradeName = gradeName,
                    allStudents = allStudents,
                    coreOnly = true
                )
                if (r != null) {
                    primaryExamRanks[asm.assessmentName] = "$r/$tot"
                }
            }

            val (rankVal, totalCohort) = calculateStudentRank(
                studentId = studentId,
                assessmentIds = activeMonthlyAsmIds,
                cohortStudentIds = cohortIds,
                studentMarks = studentMarks,
                gradeName = gradeName,
                allStudents = allStudents,
                coreOnly = true
            )

            resultTables.add(
                DynamicExamCategoryTable(
                    categoryKey = "MONTHLY_TESTS",
                    categoryTitle = "Monthly Examinations (Primary G1-G4)",
                    discoveredExams = if (completedTargetAssessments.isNotEmpty()) {
                        completedTargetAssessments.map { it.assessmentName }.distinct()
                    } else {
                        summary.monthlyTests.map { it.examName }
                    },
                    subjectRows = rows,
                    totalMarksAcrossExams = (totalObtained * 10.0).roundToInt() / 10.0,
                    maxPossibleAcrossExams = totalMax,
                    overallCategoryAverage = (avg * 10.0).roundToInt() / 10.0,
                    overallCategoryGrade = if (totalMax > 0) computeGradeLetter(avg) else "-",
                    classRank = rankVal,
                    totalStudentsInClass = totalCohort,
                    examRanks = primaryExamRanks
                )
            )
        }

        // 2. Unit Tests Category Table (if completed)
        if (summary.unitTests.isNotEmpty()) {
            val unitAsmIds = allAssessments.filter { asm ->
                val cat = asm.assessmentType.uppercase()
                val name = asm.assessmentName.uppercase()
                cat.contains("UNIT") || name.contains("UNIT") || cat.contains("LESSON")
            }.map { it.id }.toSet()
            val unitMarks = studentMarks.filter { it.studentId == studentId && it.obtainedMarks != null && !it.isDeleted && it.assessmentId in unitAsmIds }

            val rows = coreSubjectsDef.map { subName ->
                val subMarks = unitMarks.filter { mark ->
                    mark.subjectName.equals(subName, ignoreCase = true) ||
                            (subName == "Mathematics" && mark.subjectName.equals("Math", ignoreCase = true)) ||
                            (subName == "Social Studies" && mark.subjectName.equals("Social", ignoreCase = true))
                }
                val markObj = subMarks.maxByOrNull { it.updatedAt } ?: subMarks.firstOrNull()
                val markVal = markObj?.obtainedMarks
                val maxVal = markObj?.maxMarks?.toDouble() ?: 100.0
                val hasMark = markVal != null

                val scoreMap = mutableMapOf<String, Double?>()
                unitMarks.forEach { m ->
                    val asm = allAssessments.find { it.id == m.assessmentId }
                    scoreMap[asm?.assessmentName ?: "Score"] = m.obtainedMarks
                }

                val avgPct = if (hasMark && maxVal > 0) (markVal / maxVal) * 100.0 else 0.0
                val distThresholdPct = resolveMarkDistinctionThresholdPct(gradeName, subName, listOfNotNull(markObj))
                val gradeLetter = if (hasMark) computeGradeLetter(avgPct) else "-"
                val isPass = hasMark && markVal >= (maxVal * 0.40)
                val distinctionBadge = when {
                    !hasMark -> "-"
                    avgPct + 1e-6 >= distThresholdPct -> "Distinction (D)"
                    avgPct >= 75.0 -> "Merit (M)"
                    avgPct >= 40.0 -> "Pass (P)"
                    else -> "Needs Improvement"
                }

                DynamicSubjectScore(
                    subjectName = subName,
                    category = "ACADEMIC",
                    examScores = scoreMap,
                    totalObtained = if (hasMark) markVal else 0.0,
                    maxPossible = if (hasMark) maxVal else 0.0,
                    averagePercentage = if (hasMark) (avgPct * 10.0).roundToInt() / 10.0 else 0.0,
                    gradeLetter = gradeLetter,
                    isPass = isPass,
                    distinctionBadge = distinctionBadge,
                    distinctionThresholdPct = distThresholdPct
                )
            }

            val totalObtained = rows.filter { it.maxPossible > 0 }.sumOf { it.totalObtained }
            val totalMax = rows.filter { it.maxPossible > 0 }.sumOf { it.maxPossible }
            val avg = if (totalMax > 0) (totalObtained / totalMax) * 100.0 else 0.0

            val (rankVal, totalCohort) = calculateStudentRank(
                studentId = studentId,
                assessmentIds = unitAsmIds,
                cohortStudentIds = cohortIds,
                studentMarks = studentMarks,
                gradeName = gradeName,
                allStudents = allStudents,
                coreOnly = true
            )

            resultTables.add(
                DynamicExamCategoryTable(
                    categoryKey = "UNIT_TESTS",
                    categoryTitle = "Unit Tests (Primary G1-G4)",
                    discoveredExams = summary.unitTests.map { it.examName },
                    subjectRows = rows,
                    totalMarksAcrossExams = (totalObtained * 10.0).roundToInt() / 10.0,
                    maxPossibleAcrossExams = totalMax,
                    overallCategoryAverage = (avg * 10.0).roundToInt() / 10.0,
                    overallCategoryGrade = if (totalMax > 0) computeGradeLetter(avg) else "-",
                    classRank = rankVal,
                    totalStudentsInClass = totalCohort
                )
            )
        }

        // 3. CET Blocks Category Table (G4 only)
        if (summary.isG4 && summary.cetBlocks.isNotEmpty()) {
            summary.cetBlocks.forEach { cet ->
                resultTables.add(
                    DynamicExamCategoryTable(
                        categoryKey = "CET_EXAMINATIONS",
                        categoryTitle = cet.cetTitle,
                        discoveredExams = listOf(cet.cetTitle),
                        subjectRows = cet.subjectRows,
                        totalMarksAcrossExams = cet.totalObtainedCore,
                        maxPossibleAcrossExams = cet.maxPossibleCore,
                        overallCategoryAverage = if (cet.maxPossibleCore > 0) (cet.totalObtainedCore / cet.maxPossibleCore) * 100.0 else 0.0,
                        overallCategoryGrade = computeGradeLetter(if (cet.maxPossibleCore > 0) (cet.totalObtainedCore / cet.maxPossibleCore) * 100.0 else 0.0),
                        classRank = cet.classRank.split("/").firstOrNull()?.toIntOrNull(),
                        totalStudentsInClass = cet.classRank.split("/").getOrNull(1)?.toIntOrNull() ?: cohortIds.size
                    )
                )
            }
        }

        // 4. Custom Exam (English International) Category Table
        if (summary.customExams.isNotEmpty()) {
            val rows = summary.customExams.map { row ->
                DynamicSubjectScore(
                    subjectName = "${row.subjectName} (${row.examName})",
                    category = "ADDITIONAL",
                    examScores = mapOf("Score" to row.obtainedMark),
                    totalObtained = row.obtainedMark,
                    maxPossible = row.maxMark,
                    averagePercentage = if (row.maxMark > 0) (row.obtainedMark / row.maxMark) * 100.0 else 0.0,
                    gradeLetter = computeGradeLetter(if (row.maxMark > 0) (row.obtainedMark / row.maxMark) * 100.0 else 0.0),
                    isPass = row.obtainedMark >= (row.maxMark * 0.5),
                    distinctionBadge = "-"
                )
            }
            resultTables.add(
                DynamicExamCategoryTable(
                    categoryKey = "CUSTOM_EXAMS",
                    categoryTitle = "Custom Exam (English International)",
                    discoveredExams = summary.customExams.map { it.examName },
                    subjectRows = rows,
                    totalMarksAcrossExams = rows.sumOf { it.totalObtained },
                    maxPossibleAcrossExams = rows.sumOf { it.maxPossible },
                    overallCategoryAverage = if (rows.isNotEmpty()) rows.map { it.averagePercentage }.average() else 0.0,
                    overallCategoryGrade = "-",
                    classRank = summary.customExams.firstOrNull()?.classRank?.split("/")?.firstOrNull()?.toIntOrNull(),
                    totalStudentsInClass = summary.customExams.firstOrNull()?.classRank?.split("/")?.getOrNull(1)?.toIntOrNull() ?: cohortIds.size
                )
            )
        }

        // 5. Pilot Tests for Primary (if created with marks)
        val pilotAsms = allAssessments.filter { asm ->
            val cat = asm.assessmentType.uppercase()
            val name = asm.assessmentName.uppercase()
            cat.contains("PILOT") || name.contains("PILOT")
        }
        val marksForStudent = studentMarks.filter { it.studentId == studentId }
        val pilotAsmsWithMarks = pilotAsms.filter { asm -> marksForStudent.any { it.assessmentId == asm.id } }
        if (pilotAsmsWithMarks.isNotEmpty()) {
            val pilotGrouped = pilotAsmsWithMarks.groupBy { it.assessmentName }
            pilotGrouped.forEach { (pName, asms) ->
                val pAsmIds = asms.map { it.id }.toSet()
                val coreSubjectsDef = listOf("Myanmar", "English", "Mathematics", "Science", "Social Studies")
                val subRows = mutableListOf<DynamicSubjectScore>()
                var totalObt = 0.0
                var totalMax = 0.0

                coreSubjectsDef.forEach { subName ->
                    val markObj = marksForStudent.filter { mark ->
                        !mark.isDeleted && mark.assessmentId in pAsmIds && (
                            mark.subjectName.equals(subName, ignoreCase = true) ||
                            (subName == "Mathematics" && mark.subjectName.equals("Math", ignoreCase = true)) ||
                            (subName == "Social Studies" && mark.subjectName.equals("Social", ignoreCase = true))
                        )
                    }.maxByOrNull { it.updatedAt }
                    val obt = markObj?.obtainedMarks
                    val maxM = markObj?.maxMarks?.toDouble() ?: 0.0
                    if (obt != null) {
                        totalObt += obt
                        totalMax += maxM
                        val pct = if (maxM > 0) (obt / maxM) * 100.0 else 0.0
                        val distThresholdPct = resolveMarkDistinctionThresholdPct(gradeName, subName, listOfNotNull(markObj))
                        subRows.add(
                            DynamicSubjectScore(
                                subjectName = subName,
                                category = "ACADEMIC",
                                examScores = mapOf(pName to obt),
                                totalObtained = obt,
                                maxPossible = maxM,
                                averagePercentage = (pct * 10.0).roundToInt() / 10.0,
                                gradeLetter = computeGradeLetter(pct),
                                isPass = pct >= 50.0,
                                distinctionBadge = if (pct + 1e-6 >= distThresholdPct) "Distinction (D)" else "-",
                                distinctionThresholdPct = distThresholdPct
                            )
                        )
                    }
                }
                if (subRows.isNotEmpty()) {
                    val (rankVal, totalCohort) = calculateStudentRank(
                        studentId = studentId,
                        assessmentIds = pAsmIds,
                        cohortStudentIds = cohortIds,
                        studentMarks = studentMarks,
                        gradeName = gradeName,
                        allStudents = allStudents,
                        coreOnly = true
                    )
                    resultTables.add(
                        DynamicExamCategoryTable(
                            categoryKey = "PILOT_TESTS",
                            categoryTitle = pName,
                            discoveredExams = listOf(pName),
                            subjectRows = subRows,
                            totalMarksAcrossExams = (totalObt * 10.0).roundToInt() / 10.0,
                            maxPossibleAcrossExams = totalMax,
                            overallCategoryAverage = if (totalMax > 0) (totalObt / totalMax) * 100.0 else 0.0,
                            overallCategoryGrade = computeGradeLetter(if (totalMax > 0) (totalObt / totalMax) * 100.0 else 0.0),
                            classRank = rankVal,
                            totalStudentsInClass = totalCohort
                        )
                    )
                }
            }
        }

        return resultTables
    }

    fun buildPrimaryReportSummary(
        studentId: Long,
        gradeName: String,
        selectedMonthOrPeriod: String,
        allAssessments: List<AssessmentEntity>,
        studentMarks: List<StudentMarkEntity>,
        academicYear: String = "",
        cohortIds: List<Long> = emptyList(),
        allStudents: List<StudentEntity> = emptyList()
    ): PrimaryReportSummary {
        val normGrade = gradeName.trim().uppercase()
        val isG4 = normGrade == "G4" || normGrade == "GRADE 4"

        val marksForStudent = studentMarks.filter { it.studentId == studentId && it.obtainedMarks != null && !it.isDeleted }
        val markedAssessmentIds = marksForStudent.map { it.assessmentId }.toSet()

        val primaryAssessments = allAssessments.filter { asm ->
            if (asm.isDeleted) return@filter false
            val g = asm.grade.trim().uppercase()
            val matchesGrade = when {
                g.isBlank() || g == "ALL" || g == "ALL GRADES" -> true
                g == normGrade -> true
                normGrade in listOf("G1", "GRADE 1") && (g in listOf("G1", "GRADE 1", "PRIMARY 1")) -> true
                normGrade in listOf("G2", "GRADE 2") && (g in listOf("G2", "GRADE 2", "PRIMARY 2")) -> true
                normGrade in listOf("G3", "GRADE 3") && (g in listOf("G3", "GRADE 3", "PRIMARY 3")) -> true
                normGrade in listOf("G4", "GRADE 4") && (g in listOf("G4", "GRADE 4", "PRIMARY 4")) -> true
                normGrade in listOf("G5", "GRADE 5") && (g in listOf("G5", "GRADE 5", "PRIMARY 5")) -> true
                normGrade in listOf("G1", "G2", "G3", "G4", "G5", "GRADE 1", "GRADE 2", "GRADE 3", "GRADE 4", "GRADE 5") && (g == "PRIMARY" || g == "KG-G5" || g == "G1-G5") -> true
                markedAssessmentIds.contains(asm.id) -> true
                else -> false
            }
            val matchesYear = asm.academicYear.isBlank() ||
                    academicYear.isBlank() ||
                    asm.academicYear.equals(academicYear, ignoreCase = true) ||
                    (academicYear == "2026-2027" && asm.academicYear == "2025-2026")
            matchesGrade && matchesYear
        }

        val completedAssessments = primaryAssessments.filter { asm ->
            markedAssessmentIds.contains(asm.id)
        }

        val coreSubjectsDef = listOf("Myanmar", "English", "Mathematics", "Science", "Social Studies")

        // 1. Monthly Tests (one exam = one row)
        val allMonthlyAssessments = completedAssessments.filter { asm ->
            val cat = asm.assessmentType.uppercase()
            val name = asm.assessmentName.uppercase()
            (cat.contains("MONTHLY") || name.contains("MONTHLY")) &&
                    !cat.contains("CET") && !cat.contains("UNIT") && !cat.contains("CUSTOM")
        }

        val term = selectedMonthOrPeriod.trim().lowercase()
        val isSpecificMonth = term.isNotBlank() && term != "all months" && term != "all periods"
        val monthlyAssessments = if (isSpecificMonth) {
            val matched = allMonthlyAssessments.filter { asm ->
                asm.month.trim().lowercase() == term ||
                        asm.assessmentName.lowercase().contains(term) ||
                        asm.assessmentType.lowercase().contains(term) ||
                        (term == "october" && (asm.month.lowercase().contains("oct") || asm.assessmentName.lowercase().contains("oct"))) ||
                        (term == "november" && (asm.month.lowercase().contains("nov") || asm.assessmentName.lowercase().contains("nov"))) ||
                        (term == "december" && (asm.month.lowercase().contains("dec") || asm.assessmentName.lowercase().contains("dec"))) ||
                        (term == "january" && (asm.month.lowercase().contains("jan") || asm.assessmentName.lowercase().contains("jan"))) ||
                        (term == "february" && (asm.month.lowercase().contains("feb") || asm.assessmentName.lowercase().contains("feb"))) ||
                        (term == "march" && (asm.month.lowercase().contains("mar") || asm.assessmentName.lowercase().contains("mar"))) ||
                        (term == "june" && (asm.month.lowercase().contains("jun") || asm.assessmentName.lowercase().contains("jun"))) ||
                        (term == "july" && (asm.month.lowercase().contains("jul") || asm.assessmentName.lowercase().contains("jul"))) ||
                        (term == "august" && (asm.month.lowercase().contains("aug") || asm.assessmentName.lowercase().contains("aug"))) ||
                        (term == "september" && (asm.month.lowercase().contains("sep") || asm.assessmentName.lowercase().contains("sep")))
            }
            if (matched.isNotEmpty()) matched else allMonthlyAssessments
        } else {
            allMonthlyAssessments
        }

        val monthlyRows = if (monthlyAssessments.isNotEmpty()) {
            val groupedByExam = monthlyAssessments.groupBy {
                it.assessmentName.trim().ifBlank { "Monthly Test" }
            }
            groupedByExam.map { (examName, asmsInExam) ->
                val examAsmIds = asmsInExam.map { it.id }.toSet()
                val asmMarks = marksForStudent.filter { it.assessmentId in examAsmIds }
                var obtainedSum = 0.0
                var maxSum = 0.0
                var distCount = 0
                val scoreMap = mutableMapOf<String, Double?>()

                coreSubjectsDef.forEach { subName ->
                    val markObj = asmMarks.find { mark ->
                        mark.subjectName.equals(subName, ignoreCase = true) ||
                                (subName == "Mathematics" && mark.subjectName.equals("Math", ignoreCase = true)) ||
                                (subName == "Social Studies" && mark.subjectName.equals("Social", ignoreCase = true))
                    }
                    val markVal = markObj?.obtainedMarks
                    scoreMap[subName] = markVal
                    if (markVal != null) {
                        obtainedSum += markVal
                        val maxVal = markObj.maxMarks.toDouble()
                        maxSum += maxVal
                        val dThresh = resolveMarkDistinctionThresholdPct(gradeName, subName, listOf(markObj))
                        if (isDistinctionScore(markVal, maxVal, gradeName, subName, dThresh)) distCount++
                    }
                }

                val (rankVal, totalCohort) = calculateStudentRank(
                    studentId = studentId,
                    assessmentIds = examAsmIds,
                    cohortStudentIds = cohortIds,
                    studentMarks = studentMarks,
                    gradeName = gradeName,
                    allStudents = allStudents,
                    coreOnly = true
                )
                val rankStr = if (rankVal != null) "$rankVal/$totalCohort" else "-"

                PrimaryExamRow(
                    examName = examName,
                    examType = "MONTHLY",
                    totalObtainedCore = (obtainedSum * 10.0).roundToInt() / 10.0,
                    maxPossibleCore = if (maxSum > 0) maxSum else 0.0,
                    classRank = rankStr,
                    distinctionBadge = if (distCount > 0) "${distCount}D" else "-",
                    coreSubjectScores = scoreMap
                )
            }
        } else {
            emptyList()
        }

        // 2. Unit Tests (Display only if completed)
        val unitAssessments = completedAssessments.filter { asm ->
            val cat = asm.assessmentType.uppercase()
            val name = asm.assessmentName.uppercase()
            cat.contains("UNIT") || name.contains("UNIT") || cat.contains("LESSON")
        }

        val unitRows = unitAssessments.map { asm ->
            val asmMarks = marksForStudent.filter { it.assessmentId == asm.id }
            var obtainedSum = 0.0
            var maxSum = 0.0
            var distCount = 0
            val scoreMap = mutableMapOf<String, Double?>()

            coreSubjectsDef.forEach { subName ->
                val markObj = asmMarks.find { mark ->
                    mark.subjectName.equals(subName, ignoreCase = true) ||
                            (subName == "Mathematics" && mark.subjectName.equals("Math", ignoreCase = true)) ||
                            (subName == "Social Studies" && mark.subjectName.equals("Social", ignoreCase = true))
                }
                val markVal = markObj?.obtainedMarks
                scoreMap[subName] = markVal
                if (markVal != null) {
                    obtainedSum += markVal
                    val maxVal = markObj.maxMarks.toDouble()
                    maxSum += maxVal
                    val dThresh = resolveMarkDistinctionThresholdPct(gradeName, subName, listOf(markObj))
                    if (isDistinctionScore(markVal, maxVal, gradeName, subName, dThresh)) distCount++
                }
            }

            val (rankVal, totalCohort) = calculateStudentRank(
                studentId = studentId,
                assessmentIds = setOf(asm.id),
                cohortStudentIds = cohortIds,
                studentMarks = studentMarks,
                gradeName = gradeName,
                allStudents = allStudents,
                coreOnly = true
            )
            val rankStr = if (rankVal != null) "$rankVal/$totalCohort" else "-"

            PrimaryExamRow(
                examName = asm.assessmentName,
                examType = "UNIT",
                totalObtainedCore = (obtainedSum * 10.0).roundToInt() / 10.0,
                maxPossibleCore = if (maxSum > 0) maxSum else 0.0,
                classRank = rankStr,
                distinctionBadge = if (distCount > 0) "${distCount}D" else "-",
                coreSubjectScores = scoreMap
            )
        }

        // 3. CET Blocks (G4 only: CET 1, CET 2, CET 3, CET 4)
        val cetBlocks = if (isG4) {
            val cetAssessments = completedAssessments.filter { asm ->
                val cat = asm.assessmentType.uppercase()
                val name = asm.assessmentName.uppercase()
                cat.contains("CET") || name.contains("CET")
            }

            val blocks = mutableListOf<PrimaryCetBlock>()

            cetAssessments.forEach { matchedAsm ->
                val asmMarks = marksForStudent.filter { it.assessmentId == matchedAsm.id }
                val subRows = mutableListOf<DynamicSubjectScore>()
                var totalObt = 0.0
                var totalMax = 0.0
                var distCount = 0

                coreSubjectsDef.forEach { subName ->
                    val markObj = asmMarks.find { mark ->
                        mark.subjectName.equals(subName, ignoreCase = true) ||
                                (subName == "Mathematics" && mark.subjectName.equals("Math", ignoreCase = true)) ||
                                (subName == "Social Studies" && mark.subjectName.equals("Social", ignoreCase = true))
                    }
                    val obt = markObj?.obtainedMarks
                    val maxM = markObj?.maxMarks?.toDouble() ?: 0.0
                    if (obt != null) {
                        totalObt += obt
                        totalMax += maxM
                        val pct = if (maxM > 0) (obt / maxM) * 100.0 else 0.0
                        val dThresh = resolveMarkDistinctionThresholdPct(gradeName, subName, listOfNotNull(markObj))
                        if (isDistinctionScore(obt, maxM, gradeName, subName, dThresh)) distCount++

                        val gradeLetter = computeGradeLetter(pct)
                        val distBadge = when {
                            pct + 1e-6 >= dThresh -> "Distinction (D)"
                            pct >= 75.0 -> "Merit (M)"
                            pct >= 50.0 -> "Pass (P)"
                            else -> "Needs Improvement"
                        }

                        subRows.add(
                            DynamicSubjectScore(
                                subjectName = subName,
                                category = "ACADEMIC",
                                examScores = mapOf(matchedAsm.assessmentName to obt),
                                totalObtained = obt,
                                maxPossible = maxM,
                                averagePercentage = (pct * 10.0).roundToInt() / 10.0,
                                gradeLetter = gradeLetter,
                                isPass = pct >= 50.0,
                                distinctionBadge = distBadge,
                                distinctionThresholdPct = dThresh
                            )
                        )
                    } else {
                        subRows.add(
                            DynamicSubjectScore(
                                subjectName = subName,
                                category = "ACADEMIC",
                                examScores = mapOf(matchedAsm.assessmentName to null),
                                totalObtained = 0.0,
                                maxPossible = 0.0,
                                averagePercentage = 0.0,
                                gradeLetter = "-",
                                isPass = false,
                                distinctionBadge = "-"
                            )
                        )
                    }
                }

                val (rankVal, totalCohort) = calculateStudentRank(
                    studentId = studentId,
                    assessmentIds = setOf(matchedAsm.id),
                    cohortStudentIds = cohortIds,
                    studentMarks = studentMarks,
                    gradeName = gradeName,
                    allStudents = allStudents,
                    coreOnly = true
                )
                val rankStr = if (rankVal != null) "$rankVal/$totalCohort" else "-"

                blocks.add(
                    PrimaryCetBlock(
                        cetTitle = matchedAsm.assessmentName,
                        subjectRows = subRows,
                        totalObtainedCore = (totalObt * 10.0).roundToInt() / 10.0,
                        maxPossibleCore = totalMax,
                        classRank = rankStr,
                        distinctionBadge = if (distCount > 0) "${distCount}D" else "-"
                    )
                )
            }
            blocks
        } else {
            emptyList()
        }

        // 4. Custom Exam (English International ONLY)
        val customAssessments = completedAssessments.filter { asm ->
            val cat = asm.assessmentType.uppercase()
            val name = asm.assessmentName.uppercase()
            cat.contains("CUSTOM") || name.contains("CUSTOM") || name.contains("INTERNATIONAL") || name.contains("ENGLISH (INT)")
        }

        val customRows = if (customAssessments.isNotEmpty()) {
            customAssessments.mapNotNull { asm ->
                val asmMark = marksForStudent.find { mark ->
                    mark.assessmentId == asm.id && (mark.subjectName.contains("International", ignoreCase = true) || mark.subjectName.contains("English", ignoreCase = true))
                }
                val obt = asmMark?.obtainedMarks
                val maxM = asmMark?.maxMarks?.toDouble() ?: 100.0

                if (obt != null) {
                    val (rankVal, totalCohort) = calculateStudentRank(
                        studentId = studentId,
                        assessmentIds = setOf(asm.id),
                        cohortStudentIds = cohortIds,
                        studentMarks = studentMarks,
                        gradeName = gradeName,
                        allStudents = allStudents,
                        coreOnly = false
                    )
                    val rankStr = if (rankVal != null) "$rankVal/$totalCohort" else "-"

                    PrimaryCustomExamRow(
                        examName = asm.assessmentName,
                        subjectName = "English (International)",
                        obtainedMark = obt,
                        maxMark = maxM,
                        classRank = rankStr
                    )
                } else null
            }
        } else {
            emptyList()
        }

        return PrimaryReportSummary(
            monthlyTests = monthlyRows,
            unitTests = unitRows,
            cetBlocks = cetBlocks,
            customExams = customRows,
            isG4 = isG4
        )
    }
}
