package com.example.data.report.engine

import com.example.data.local.entity.AssessmentEntity
import com.example.data.local.entity.AttendanceRecordEntity
import com.example.data.local.entity.AttendanceStatus
import com.example.data.local.entity.HolisticCategoryEntity
import com.example.data.local.entity.HolisticResultEntity
import com.example.data.local.entity.SgiResultEntity
import com.example.data.local.entity.StudentEntity
import com.example.data.local.entity.StudentMarkEntity
import com.example.data.local.entity.TeacherCommentEntity
import com.example.data.report.GeneratedReportCardData
import com.example.data.report.ReportAttendanceSummary
import com.example.data.report.ReportHcmPillarItem
import com.example.data.report.ReportHcmPillarSummary
import com.example.data.report.ReportHcmSummary
import com.example.data.report.ReportTeacherComments
import com.example.data.report.rules.ReportSelectionRules
import kotlin.math.roundToInt

object ReportGeneratorEngine {

    fun generateReportCard(
        student: StudentEntity,
        selectedMonth: String,
        academicYear: String,
        allAssessments: List<AssessmentEntity>,
        studentMarks: List<StudentMarkEntity>,
        attendanceRecords: List<AttendanceRecordEntity>,
        holisticCategories: List<HolisticCategoryEntity>,
        holisticResults: List<HolisticResultEntity>,
        sgiResults: List<SgiResultEntity>,
        teacherComment: TeacherCommentEntity? = null,
        allStudents: List<StudentEntity> = emptyList(),
        options: com.example.data.report.ReportGenerationOptions = com.example.data.report.ReportGenerationOptions()
    ): GeneratedReportCardData? {

        // Normalize orphan marks linked to another local studentId with the same studentCode
        val studentCodeNorm = student.studentCode.trim().uppercase()
        val studentNameNorm = student.name.trim()
        val effectiveMarks = if (studentCodeNorm.isNotBlank()) {
            studentMarks.map { m ->
                val sameStudentName = m.studentName.isBlank() || m.studentName.trim().equals(studentNameNorm, ignoreCase = true)
                if (m.studentCode.trim().uppercase() == studentCodeNorm && sameStudentName && m.studentId != student.id) {
                    m.copy(studentId = student.id)
                } else m
            }
        } else studentMarks

        // Check if student has any records in assessments/marks, attendance, or HCM
        val studentMarksForStudent = effectiveMarks.filter { !it.isDeleted && it.studentId == student.id }
        val attendanceForStudent = attendanceRecords.filter {
            !it.isDeleted &&
                it.studentId == student.id &&
                (academicYear.isBlank() || it.academicYear.isBlank() || it.academicYear.equals(academicYear, ignoreCase = true))
        }
        val holisticForStudent = holisticResults.filter { !it.isDeleted && it.studentId == student.id }

        val hasAssessmentData = studentMarksForStudent.isNotEmpty()
        val hasAttendanceData = attendanceForStudent.isNotEmpty()
        val hasHcmData = holisticForStudent.isNotEmpty()

        // If no assessment, no attendance, and no HCM assessment record, do NOT show / generate report card
        if (!hasAssessmentData && !hasAttendanceData && !hasHcmData) {
            return null
        }

        // 1. Evaluate Template Selection Rule based on Student Grade
        val ruleResult = ReportSelectionRules.evaluateTemplate(
            gradeName = student.gradeName,
            educationLevel = null
        )

        // 2. Dynamic Examination Processing (NEVER hardcoded tables)
        val dynamicExamTables = DynamicExaminationEngine.generateDynamicExamTables(
            studentId = student.id,
            gradeName = student.gradeName,
            selectedMonthOrPeriod = selectedMonth,
            allAssessments = allAssessments,
            studentMarks = effectiveMarks,
            academicYear = academicYear,
            allStudents = allStudents,
            studentClass = student.className,
            selectedMonthlyMonths = options.selectedMonthlyMonths
        )

        // 3. Attendance Data Mapping (Selected Month + Cumulative Year-To-Date)
        val attendanceSummary = processAttendanceData(
            studentId = student.id,
            selectedMonth = selectedMonth,
            academicYear = academicYear,
            attendanceRecords = attendanceRecords
        )

        // 4. HCM Assessment Mapping (Honesty, Curiosity, Mindfulness)
        val hcmSummary = processHcmData(
            studentId = student.id,
            gradeName = student.gradeName,
            selectedMonth = selectedMonth,
            academicYear = academicYear,
            holisticCategories = holisticCategories,
            holisticResults = holisticResults,
            sgiResults = sgiResults,
            alwaysUseLatest = options.alwaysUseLatestHcm
        )

        // 5. Teacher Comments Mapping
        val comments = processTeacherComments(
            teacherComment = teacherComment,
            studentName = student.name,
            overallAverage = dynamicExamTables.firstOrNull()?.overallCategoryAverage ?: 80.0
        )

        // 6. Calculate Automatic SGI (Universal across all grades KG-G12, cumulative or selected-month)
        val hasMonthAttendance = attendanceSummary.monthTotalDays > 0
        val hasMonthAcademicMarks = dynamicExamTables.any { it.maxPossibleAcrossExams > 0 && it.totalMarksAcrossExams > 0 }
        val (hasAllAcademicMarks, allAcademicAvgPct) = if (options.useCumulativeSgi) {
            val allPct = DynamicExaminationEngine.calculateOverallAcademicSummary(
                studentId = student.id,
                gradeName = student.gradeName,
                allAssessments = allAssessments,
                studentMarks = effectiveMarks,
                academicYear = academicYear
            )
            if (allPct != null) Pair(true, allPct) else Pair(false, 0.0)
        } else {
            Pair(
                hasMonthAcademicMarks,
                (dynamicExamTables.find { it.categoryKey == "MONTHLY_TESTS" } ?: dynamicExamTables.firstOrNull())?.overallCategoryAverage ?: 0.0
            )
        }
        val sgiHasAtt = if (options.useCumulativeSgi) attendanceSummary.cumulativeTotalDays > 0 else hasMonthAttendance
        val sgiAttPct = if (options.useCumulativeSgi) attendanceSummary.cumulativePercentage else attendanceSummary.monthAttendancePercentage
        val hasHcmRatings = hcmSummary.overallScore > 0.0 || holisticForStudent.isNotEmpty()

        val kgSgiSummary = if (sgiHasAtt || hasAllAcademicMarks || hasHcmRatings) {
            val academicCompPct = if (hasAllAcademicMarks) allAcademicAvgPct else 0.0
            val attendanceCompPct = if (sgiHasAtt) sgiAttPct else 0.0
            val hcmCompPct = if (hcmSummary.overallScore > 0.0) (hcmSummary.overallScore / 5.0) * 100.0 else 0.0

            val isComplete = sgiHasAtt && (hasAllAcademicMarks || hcmSummary.overallScore > 0.0)
            val rawSgiVal = if (isComplete) {
                (academicCompPct * 0.4) + (attendanceCompPct * 0.3) + (hcmCompPct * 0.3)
            } else 0.0
            val overallSgiPct = (rawSgiVal * 10.0).roundToInt() / 10.0

            val sgiGrade = when {
                !isComplete -> "-"
                overallSgiPct >= 90.0 -> "S+ (Exceptional Growth)"
                overallSgiPct >= 80.0 -> "S (Advanced Growth)"
                overallSgiPct >= 70.0 -> "A (Proficient Growth)"
                overallSgiPct >= 60.0 -> "B (Developing Growth)"
                else -> "C (Needs Encouragement)"
            }

            com.example.data.report.ReportSgiSummary(
                academicComponentPct = if (hasAllAcademicMarks) (academicCompPct * 10.0).roundToInt() / 10.0 else 0.0,
                attendanceComponentPct = if (sgiHasAtt) (attendanceCompPct * 10.0).roundToInt() / 10.0 else 0.0,
                hcmComponentPct = if (hcmSummary.overallScore > 0.0) (hcmCompPct * 10.0).roundToInt() / 10.0 else 0.0,
                overallSgiPercentage = overallSgiPct,
                sgiGrade = sgiGrade,
                isAutoCalculated = true
            )
        } else null

        // 7. Calculate Primary Report Summary (Grades G1 to G4)
        val normGrade = student.gradeName.trim().uppercase()
        val isPrimary = normGrade in listOf("G1", "G2", "G3", "G4", "GRADE 1", "GRADE 2", "GRADE 3", "GRADE 4") ||
                ruleResult.selectedTemplate == com.example.data.local.entity.ReportTemplateType.PRIMARY

        val primaryReportSummary = if (isPrimary) {
            DynamicExaminationEngine.buildPrimaryReportSummary(
                studentId = student.id,
                gradeName = student.gradeName,
                selectedMonthOrPeriod = selectedMonth,
                allAssessments = allAssessments,
                studentMarks = studentMarks,
                allStudents = allStudents
            )
        } else null

        val categoryRankSummaries = DynamicExaminationEngine.calculateAllCategoryRankSummaries(
            studentId = student.id,
            gradeName = student.gradeName,
            allAssessments = allAssessments,
            studentMarks = effectiveMarks,
            academicYear = academicYear,
            allStudents = allStudents,
            studentClass = student.className,
            studentStream = student.stream
        )
        val allTestRankSummary = categoryRankSummaries["MONTHLY"]

        // 8. Return Clean Generated Data Package
        return GeneratedReportCardData(
            student = student,
            gradeName = student.gradeName,
            className = student.className,
            selectedMonth = selectedMonth,
            academicYear = academicYear,
            ruleResult = ruleResult,
            dynamicExamTables = dynamicExamTables,
            attendanceSummary = attendanceSummary,
            hcmSummary = hcmSummary,
            teacherComments = comments,
            kgSgiSummary = kgSgiSummary,
            primaryReportSummary = primaryReportSummary,
            allTestRankSummary = allTestRankSummary,
            categoryRankSummaries = categoryRankSummaries,
            showAllTestRanking = options.showAllTestRanking,
            attendanceMode = options.attendanceMode,
            useCumulativeSgi = options.useCumulativeSgi,
            generatedAt = 0L
        )
    }

    private fun processAttendanceData(
        studentId: Long,
        selectedMonth: String,
        academicYear: String,
        attendanceRecords: List<AttendanceRecordEntity>
    ): ReportAttendanceSummary {
        val studentRecords = attendanceRecords.filter {
            !it.isDeleted &&
                it.studentId == studentId &&
                (it.academicYear.equals(academicYear, ignoreCase = true) || academicYear.isBlank() || it.academicYear.isBlank())
        }

        var cumTotalD = 0.0
        var cumPresentD = 0.0
        var cumLateD = 0.0
        var cumAbsentD = 0.0
        var cumLeaveD = 0.0
        studentRecords.groupBy { it.date.take(7) }.values.forEach { monthGroup ->
            val monthlyRec = monthGroup
                .filter { com.example.data.local.entity.MonthlyAttendanceCodec.isMonthlySummary(it) }
                .maxByOrNull { it.updatedAt }
            val decoded = monthlyRec?.let { com.example.data.local.entity.MonthlyAttendanceCodec.decode(it) }
            if (decoded != null) {
                cumTotalD += decoded.schoolDays
                cumPresentD += decoded.presentDays
                cumAbsentD += decoded.absentDays
                cumLeaveD += decoded.leaveDays
            } else {
                val hasDual = monthGroup.groupBy { it.date }.any { it.value.size > 1 }
                val div = if (hasDual) 2.0 else 1.0
                cumTotalD += monthGroup.size / div
                cumPresentD += monthGroup.count { it.status == AttendanceStatus.PRESENT } / div
                cumLateD += monthGroup.count { it.status == AttendanceStatus.LATE } / div
                cumAbsentD += monthGroup.count { it.status == AttendanceStatus.ABSENT } / div
                cumLeaveD += monthGroup.count { it.status == AttendanceStatus.LEAVE } / div
            }
        }

        val cumTotal = cumTotalD.roundToInt()
        val cumPresent = cumPresentD.roundToInt()
        val cumAbsent = cumAbsentD.roundToInt()
        val cumLeave = cumLeaveD.roundToInt()
        val cumPct = if (cumTotalD > 0.0) {
            ((cumPresentD + cumLateD * 0.5) / cumTotalD) * 100.0
        } else {
            0.0
        }

        // Selected month records: match strictly on month segment (YYYY-MM), never day segment or cross-month fallback
        val monthRecords = if (selectedMonth.isBlank() || selectedMonth.contains("All", ignoreCase = true)) {
            studentRecords
        } else {
            val monthNum = when (selectedMonth.trim().lowercase()) {
                "january", "jan" -> "01"
                "february", "feb" -> "02"
                "march", "mar" -> "03"
                "april", "apr" -> "04"
                "may" -> "05"
                "june", "jun" -> "06"
                "july", "jul" -> "07"
                "august", "aug" -> "08"
                "september", "sep" -> "09"
                "october", "oct" -> "10"
                "november", "nov" -> "11"
                "december", "dec" -> "12"
                else -> null
            }
            studentRecords.filter { record ->
                val dateMonth = record.date.trim().split("-").getOrNull(1)
                record.date.contains(selectedMonth, ignoreCase = true) ||
                    (monthNum != null && dateMonth == monthNum)
            }
        }

        var monthTotalD = 0.0
        var monthPresentD = 0.0
        var monthLateD = 0.0
        var monthAbsentD = 0.0
        var monthLeaveD = 0.0
        monthRecords.groupBy { it.date.take(7) }.values.forEach { monthGroup ->
            val monthlyRec = monthGroup
                .filter { com.example.data.local.entity.MonthlyAttendanceCodec.isMonthlySummary(it) }
                .maxByOrNull { it.updatedAt }
            val decoded = monthlyRec?.let { com.example.data.local.entity.MonthlyAttendanceCodec.decode(it) }
            if (decoded != null) {
                monthTotalD += decoded.schoolDays
                monthPresentD += decoded.presentDays
                monthAbsentD += decoded.absentDays
                monthLeaveD += decoded.leaveDays
            } else {
                val hasDual = monthGroup.groupBy { it.date }.any { it.value.size > 1 }
                val div = if (hasDual) 2.0 else 1.0
                monthTotalD += monthGroup.size / div
                monthPresentD += monthGroup.count { it.status == AttendanceStatus.PRESENT } / div
                monthLateD += monthGroup.count { it.status == AttendanceStatus.LATE } / div
                monthAbsentD += monthGroup.count { it.status == AttendanceStatus.ABSENT } / div
                monthLeaveD += monthGroup.count { it.status == AttendanceStatus.LEAVE } / div
            }
        }

        val monthTotal = monthTotalD.roundToInt()
        val monthPresent = monthPresentD.roundToInt()
        val monthAbsent = monthAbsentD.roundToInt()
        val monthLeave = monthLeaveD.roundToInt()
        val monthPct = if (monthTotalD > 0.0) {
            ((monthPresentD + monthLateD * 0.5) / monthTotalD) * 100.0
        } else {
            0.0
        }

        val badge = when {
            monthTotalD <= 0.0 -> "No Attendance Recorded"
            monthPct >= 95.0 -> "Excellent Attendance (${(monthPct * 10).roundToInt() / 10.0}%)"
            monthPct >= 85.0 -> "Good Attendance (${(monthPct * 10).roundToInt() / 10.0}%)"
            else -> "Needs Attention (${(monthPct * 10).roundToInt() / 10.0}%)"
        }

        return ReportAttendanceSummary(
            selectedMonth = selectedMonth,
            monthTotalDays = monthTotal,
            monthPresentDays = monthPresent,
            monthAbsentDays = monthAbsent,
            monthLeaveDays = monthLeave,
            monthAttendancePercentage = (monthPct * 10.0).roundToInt() / 10.0,
            cumulativeTotalDays = cumTotal,
            cumulativePresentDays = cumPresent,
            cumulativeAbsentDays = cumAbsent,
            cumulativeLeaveDays = cumLeave,
            cumulativePercentage = (cumPct * 10.0).roundToInt() / 10.0,
            statusBadge = badge
        )
    }

    private fun processHcmData(
        studentId: Long,
        gradeName: String,
        selectedMonth: String,
        academicYear: String,
        holisticCategories: List<HolisticCategoryEntity>,
        holisticResults: List<HolisticResultEntity>,
        sgiResults: List<SgiResultEntity>,
        alwaysUseLatest: Boolean = false
    ): ReportHcmSummary {
        val yearResults = holisticResults.filter {
            !it.isDeleted &&
                it.studentId == studentId &&
                (academicYear.isBlank() || it.academicYear.isBlank() || it.academicYear.equals(academicYear, ignoreCase = true))
        }
        val periodTerm = selectedMonth.trim().lowercase()
        val isSpecificPeriod = periodTerm.isNotBlank() && periodTerm != "all months" && periodTerm != "all periods"
        val candidatePool = if (!alwaysUseLatest && isSpecificPeriod) {
            val matchedPeriod = yearResults.filter { res ->
                val p = res.assessmentPeriod.trim().lowercase()
                p == periodTerm || p.contains(periodTerm) || (periodTerm.contains(p) && p.isNotBlank())
            }
            if (matchedPeriod.isNotEmpty()) matchedPeriod else yearResults
        } else {
            yearResults
        }
        // Pick strictly ONE single latest assessmentPeriod so ratings never mix across months
        val latestPeriodKey = candidatePool
            .groupBy { it.assessmentPeriod.trim() }
            .maxWithOrNull(
                compareBy<Map.Entry<String, List<HolisticResultEntity>>>(
                    { DynamicExaminationEngine.monthOrderIndex(it.key) },
                    { it.value.maxOfOrNull { r -> r.updatedAt } ?: 0L }
                )
            )
            ?.key
        val periodFiltered = if (latestPeriodKey != null) {
            candidatePool.filter { it.assessmentPeriod.trim().equals(latestPeriodKey, ignoreCase = true) }
        } else {
            candidatePool
        }
        val assessedPeriodLabel = latestPeriodKey?.takeIf { it.isNotBlank() } ?: ""
        val studentResults = periodFiltered.sortedByDescending { it.updatedAt }

        val normGrade = gradeName.trim().uppercase()
        val studentLevel = when {
            normGrade == "KG" || normGrade.contains("KINDERGARTEN") -> "KINDERGARTEN"
            normGrade in listOf("G1", "G2", "G3", "G4", "G5", "GRADE 1", "GRADE 2", "GRADE 3", "GRADE 4", "GRADE 5", "PRIMARY 1", "PRIMARY 2", "PRIMARY 3", "PRIMARY 4", "PRIMARY 5") || normGrade.startsWith("PRIMARY") -> "PRIMARY"
            normGrade in listOf("G6", "G7", "G8", "G9", "GRADE 6", "GRADE 7", "GRADE 8", "GRADE 9") || normGrade.startsWith("SECONDARY") -> "SECONDARY"
            normGrade in listOf("G10", "G11", "G12", "GRADE 10", "GRADE 11", "GRADE 12") || normGrade.startsWith("HIGH") -> "HIGH_SCHOOL"
            else -> "PRIMARY"
        }

        val levelCategories = holisticCategories.filter { !it.isDeleted && it.isEnabled && it.educationLevel.equals(studentLevel, ignoreCase = true) }

        val pillarsDef = listOf(
            Triple("HONESTY", "ရိုးသားဖြောင့်မတ်မှု", "HONESTY"),
            Triple("CURIOSITY", "စူးစမ်းလိုစိတ်", "CURIOSITY"),
            Triple("MINDFULNESS", "သတိတရားနှင့်ကိုယ်ကျင့်တရား", "MINDFULNESS")
        )

        val pillarSummaries = mutableListOf<ReportHcmPillarSummary>()
        var sumHonesty = 0.0
        var countHonesty = 0
        var sumCuriosity = 0.0
        var countCuriosity = 0
        var sumMindfulness = 0.0
        var countMindfulness = 0

        pillarsDef.forEach { (pillarKey, myanmarName, pillarEnum) ->
            val pillarRaw = levelCategories.filter { it.pillar.equals(pillarKey, ignoreCase = true) }
            val matchingIdsByCatName = pillarRaw
                .groupBy { it.categoryName.trim().lowercase() }
                .mapValues { (_, rows) -> rows.map { it.id }.toSet() }
            val categoriesInPillar = pillarRaw
                .sortedWith(compareBy<HolisticCategoryEntity>({ it.orderIndex }, { it.id }))
                .distinctBy { it.categoryName.trim().lowercase() }
            val items = mutableListOf<ReportHcmPillarItem>()
            var pillarSum = 0

            if (categoriesInPillar.isNotEmpty()) {
                categoriesInPillar.forEach { cat ->
                    val catNameNorm = cat.categoryName.trim()
                    val candidateIds = matchingIdsByCatName[catNameNorm.lowercase()] ?: setOf(cat.id)
                    val result = studentResults.find { it.categoryId in candidateIds }
                        ?: studentResults.find {
                            it.categoryName.isNotBlank() &&
                                it.categoryName.trim().equals(catNameNorm, ignoreCase = true) &&
                                (it.pillar.isBlank() || it.pillar.equals(pillarKey, ignoreCase = true))
                        }
                    val stars = result?.ratingStars ?: 0 // Default 0-star (unrated) if not entered
                    items.add(
                        ReportHcmPillarItem(
                            categoryName = cat.categoryName,
                            pillar = pillarEnum,
                            starRating = stars,
                            maxStars = cat.maxStars
                        )
                    )
                    pillarSum += stars
                }
            } else {
                val defaults = when (studentLevel.uppercase()) {
                    "KINDERGARTEN" -> when (pillarKey) {
                        "HONESTY" -> listOf("မိမိကိုယ်ကို ယုံကြည်မှုရှိခြင်း", "စည်းကမ်းလိုက်နာခြင်း", "ဆရာ/ဆရာမ၏ ညွှန်ကြားချက်ကို လိုက်နာခြင်း")
                        "CURIOSITY" -> listOf("သင်ယူလိုစိတ်ရှိခြင်း", "စူးစမ်းမေးမြန်းခြင်း")
                        else -> listOf("သူငယ်ချင်းများနှင့် ပူးပေါင်းဆောင်ရွက်ခြင်း", "အခြေခံတစ်ကိုယ်ရေသန့်ရှင်းရေးကို ထိန်းသိမ်းခြင်း")
                    }
                    "PRIMARY" -> when (pillarKey) {
                        "HONESTY" -> listOf("တာဝန်ယူမှုရှိခြင်း", "အချိန်ကို တန်ဖိုးထားအသုံးပြုခြင်း")
                        "CURIOSITY" -> listOf("သင်ယူမှုတွင် စိတ်ပါဝင်စားခြင်း")
                        else -> listOf("အဖွဲ့လိုက်လုပ်ဆောင်နိုင်ခြင်း", "ရိုသေလေးစားမှုနှင့် ယဉ်ကျေးပျူငှာမှုရှိခြင်း")
                    }
                    "SECONDARY" -> when (pillarKey) {
                        "HONESTY" -> listOf("ခေါင်းဆောင်မှုစွမ်းရည်")
                        "CURIOSITY" -> listOf("ဝေဖန်စဉ်းစားနိုင်ခြင်း", "ပြဿနာဖြေရှင်းနိုင်စွမ်းရှိခြင်း")
                        else -> listOf("မိမိကိုယ်ကို စီမံခန့်ခွဲနိုင်ခြင်း", "လူမှုဆက်ဆံရေးကောင်းမွန်ခြင်း")
                    }
                    "HIGH_SCHOOL" -> when (pillarKey) {
                        "HONESTY" -> listOf("စည်းကမ်းနှင့် တာဝန်ယူမှု")
                        "CURIOSITY" -> listOf("မိမိရည်မှန်းချက်အတွက် ကြိုးစားအားထုတ်မှု", "ကိုယ်ပိုင်ဆုံးဖြတ်ချက်ချနိုင်မှု")
                        else -> listOf("ခေါင်းဆောင်မှုနှင့် ပူးပေါင်းဆောင်ရွက်မှု", "လူ့ကျင့်ဝတ်နှင့် ပတ်ဝန်းကျင်ဆိုင်ရာ သတိပြုမှု")
                    }
                    else -> when (pillarKey) {
                        "HONESTY" -> listOf("တာဝန်ယူမှုရှိခြင်း", "အချိန်ကို တန်ဖိုးထားအသုံးပြုခြင်း")
                        "CURIOSITY" -> listOf("သင်ယူမှုတွင် စိတ်ပါဝင်စားခြင်း")
                        else -> listOf("အဖွဲ့လိုက်လုပ်ဆောင်နိုင်ခြင်း", "ရိုသေလေးစားမှုနှင့် ယဉ်ကျေးပျူငှာမှုရှိခြင်း")
                    }
                }
                defaults.forEach { d ->
                    items.add(ReportHcmPillarItem(categoryName = d, pillar = pillarEnum, starRating = 0))
                }
            }

            val pillarAvg = if (items.isNotEmpty()) pillarSum.toDouble() / items.size else 0.0
            pillarSummaries.add(
                ReportHcmPillarSummary(
                    pillarName = pillarKey,
                    myanmarPillarName = myanmarName,
                    items = items,
                    averageStars = (pillarAvg * 10.0).roundToInt() / 10.0
                )
            )

            when (pillarKey) {
                "HONESTY" -> { sumHonesty += pillarAvg; countHonesty++ }
                "CURIOSITY" -> { sumCuriosity += pillarAvg; countCuriosity++ }
                "MINDFULNESS" -> { sumMindfulness += pillarAvg; countMindfulness++ }
            }
        }

        val honestyAvg = if (countHonesty > 0) sumHonesty / countHonesty else 0.0
        val curiosityAvg = if (countCuriosity > 0) sumCuriosity / countCuriosity else 0.0
        val mindfulnessAvg = if (countMindfulness > 0) sumMindfulness / countMindfulness else 0.0
        val overallScore = ((honestyAvg + curiosityAvg + mindfulnessAvg) / 3.0 * 10.0).roundToInt() / 10.0

        val overallLevel = when {
            overallScore >= 4.5 -> "Outstanding (ထူးချွန်)"
            overallScore >= 3.5 -> "Proficient (ကောင်းမွန်)"
            overallScore > 0 -> "Developing (တိုးတက်ရန်လို)"
            else -> "Pending (အကဲဖြတ်ဆဲ)"
        }

        val studentSgi = sgiResults.filter { it.studentId == studentId }
        val sgiPct = if (studentSgi.isNotEmpty()) {
            studentSgi.map { it.ratingStars * 20.0 }.average()
        } else if (overallScore > 0.0) {
            (overallScore / 5.0) * 100.0
        } else {
            0.0
        }

        return ReportHcmSummary(
            pillars = pillarSummaries,
            honestyAvg = (honestyAvg * 10.0).roundToInt() / 10.0,
            curiosityAvg = (curiosityAvg * 10.0).roundToInt() / 10.0,
            mindfulnessAvg = (mindfulnessAvg * 10.0).roundToInt() / 10.0,
            overallScore = overallScore,
            overallLevel = overallLevel,
            sgiGrowthPercentage = (sgiPct * 10.0).roundToInt() / 10.0,
            assessedPeriodLabel = assessedPeriodLabel
        )
    }

    private fun processTeacherComments(
        teacherComment: TeacherCommentEntity?,
        studentName: String,
        overallAverage: Double
    ): ReportTeacherComments {
        if (teacherComment != null && (teacherComment.positiveComments.isNotBlank() || teacherComment.generalComment.isNotBlank() || teacherComment.areasForImprovement.isNotBlank() || teacherComment.futureRecommendation.isNotBlank())) {
            return ReportTeacherComments(
                positiveComments = teacherComment.positiveComments,
                areasForImprovement = teacherComment.areasForImprovement,
                generalComment = teacherComment.generalComment,
                futureRecommendation = teacherComment.futureRecommendation,
                updatedBy = teacherComment.updatedBy,
                updatedAt = teacherComment.updatedAt
            )
        }

        // Leave empty when comments have not been entered by teacher yet
        return ReportTeacherComments(
            positiveComments = "",
            areasForImprovement = "",
            generalComment = "",
            futureRecommendation = "",
            updatedBy = "",
            updatedAt = teacherComment?.updatedAt ?: 0L
        )
    }
}
