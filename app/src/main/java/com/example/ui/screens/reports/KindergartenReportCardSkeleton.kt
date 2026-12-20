package com.example.ui.screens.reports

import android.graphics.BitmapFactory
import java.io.File
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import com.example.data.report.ReportAssessmentVisibilityManager
import com.example.data.report.GeneratedReportCardData
import com.example.data.report.DynamicExamCategoryTable
import com.example.data.report.engine.DynamicExaminationEngine
import com.example.data.policy.SchoolPolicy

private val PrimaryPrintHeaderColor = Color(0xFF1E3A5F) // Executive Deep Navy Text/Rules
private val AccentGoldColor = Color(0xFFB88917)           // Warm Academic Gold Accent
private val SoftTintSurfaceColor = Color(0xFFEEF3F8)      // Ink-Friendly Soft Header Tint
private val SoftGoldTintColor = Color(0xFFFCF7E8)         // Light Warm Highlight Fill
private val ZebraRowColor = Color(0xFFF8FAFC)             // Subtle Table Striping
private val CrispBorderColor = Color(0xFFCBD5E1)          // Clean Hairline Border
private val InkDarkColor = Color(0xFF0F172A)              // High-contrast Charcoal Ink
private val MutedSlateColor = Color(0xFF475569)           // Executive Secondary Text

/**
 * Dedicated A4 Portrait Printable Report Card Document.
 * Designed specifically for paper export, printing, and crisp A4 preview.
 */
@Composable
fun KindergartenReportCardSkeleton(
    data: GeneratedReportCardData,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ================= A4 PAGE 1 =================
        A4PaperSheet(pageNumber = 1, totalPages = 2) {
            // 1. Compact Institutional Letterhead (Prominent Left Logo + Centered Name & Title)
            val logoBitmap = com.example.ui.util.rememberSchoolLogo()

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.8.dp, CrispBorderColor, RoundedCornerShape(4.dp))
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.White)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp)
                        .background(PrimaryPrintHeaderColor)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(AccentGoldColor)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFFFAFCFF))
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .size(50.dp)
                            .border(1.2.dp, AccentGoldColor, RoundedCornerShape(6.dp))
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.White)
                            .padding(3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (logoBitmap != null) {
                            Image(
                                bitmap = logoBitmap,
                                contentDescription = "School Logo",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.School,
                                contentDescription = "School Emblem",
                                tint = PrimaryPrintHeaderColor,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 54.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "HEIN CHAN MYAE PRIVATE SCHOOL",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = PrimaryPrintHeaderColor,
                            letterSpacing = 0.5.sp,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Grow with Character, Learn with Curiosity, Lead with Discipline",
                            fontSize = 8.2.sp,
                            fontWeight = FontWeight.Medium,
                            color = AccentGoldColor,
                            textAlign = TextAlign.Center
                        )

                        val reportTitleText = when {
                            data.gradeName.equals("KG", ignoreCase = true) || data.ruleResult.selectedTemplate.name.contains("KINDERGARTEN", ignoreCase = true) ->
                                "KINDERGARTEN PROGRESS REPORT CARD"
                            data.gradeName.contains("G1") || data.gradeName.contains("G2") || data.gradeName.contains("G3") || data.gradeName.contains("G4") || data.gradeName.contains("G5") ->
                                "PRIMARY PROGRESS REPORT CARD"
                            data.gradeName.contains("G6") || data.gradeName.contains("G7") || data.gradeName.contains("G8") || data.gradeName.contains("G9") ->
                                "SECONDARY PROGRESS REPORT CARD"
                            else ->
                                "${data.gradeName.uppercase()} PROGRESS REPORT CARD"
                        }
                        Box(
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .border(0.8.dp, PrimaryPrintHeaderColor, RoundedCornerShape(3.dp))
                                .clip(RoundedCornerShape(3.dp))
                                .background(SoftTintSurfaceColor)
                                .padding(horizontal = 10.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = reportTitleText,
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryPrintHeaderColor,
                                letterSpacing = 0.4.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                        Text(
                            text = "Academic Year: ${data.academicYear}   •   Report Month: ${data.selectedMonth}",
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MutedSlateColor,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 1.dp)
                        )
                    }
                }
            }

            // 2. Student Information (Executive Two-Column Grid)
            PrintSectionTitle(title = "1. Student Information")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CrispBorderColor, RoundedCornerShape(4.dp))
                    .clip(RoundedCornerShape(4.dp))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SoftTintSurfaceColor)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    PrintCellKeyVal("Student Name:", data.student.name, Modifier.weight(1.2f), valueBold = true)
                    val idDisplay = if (data.student.studentNrc.isNotBlank()) "${data.student.studentCode} (NRC: ${data.student.studentNrc})" else data.student.studentCode
                    PrintCellKeyVal("Student ID:", idDisplay, Modifier.weight(1f))
                }
                HorizontalDivider(color = CrispBorderColor, thickness = 0.75.dp)
                if (data.student.fatherName.isNotBlank() || data.student.motherName.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.White)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        PrintCellKeyVal("Grade / Class:", "${data.student.gradeName} / ${data.className}", Modifier.weight(1.2f))
                        val fNrc = if (data.student.fatherNrc.isNotBlank()) " (${data.student.fatherNrc})" else ""
                        PrintCellKeyVal("Father:", "${data.student.fatherName.ifBlank { "N/A" }}$fNrc", Modifier.weight(1f))
                    }
                    HorizontalDivider(color = CrispBorderColor, thickness = 0.75.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ZebraRowColor)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        PrintCellKeyVal("Roll Number:", "#${data.student.rollNumber}", Modifier.weight(1.2f), valueBold = true, valueColor = PrimaryPrintHeaderColor)
                        val mNrc = if (data.student.motherNrc.isNotBlank()) " (${data.student.motherNrc})" else ""
                        PrintCellKeyVal("Mother:", "${data.student.motherName.ifBlank { "N/A" }}$mNrc", Modifier.weight(1f))
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.White)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        PrintCellKeyVal("Grade / Class:", "${data.student.gradeName} / ${data.className}  •  Roll #${data.student.rollNumber}", Modifier.weight(1.2f), valueBold = true)
                        PrintCellKeyVal("Parent Name:", data.student.parentName.ifBlank { "N/A" }, Modifier.weight(1f))
                    }
                }
            }

            // 3. Attendance (Executive Table — Month / All Months Cumulative / Both)
            val attHeaderTitle = when (data.attendanceMode) {
                com.example.data.report.ReportAttendanceMode.CUMULATIVE -> "2. Attendance Record (All Months)"
                com.example.data.report.ReportAttendanceMode.MONTH -> "2. Attendance Record (${data.selectedMonth.ifBlank { "Month" }})"
                com.example.data.report.ReportAttendanceMode.BOTH -> "2. Attendance Record"
            }
            PrintSectionTitle(title = attHeaderTitle)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CrispBorderColor, RoundedCornerShape(4.dp))
                    .clip(RoundedCornerShape(4.dp))
            ) {
                if (data.attendanceMode == com.example.data.report.ReportAttendanceMode.BOTH) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SoftTintSurfaceColor)
                            .padding(vertical = 4.dp, horizontal = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        PrintTableHeaderCell("Period", Modifier.weight(1.25f))
                        PrintTableHeaderCell("Total Days", Modifier.weight(0.95f))
                        PrintTableHeaderCell("Present Days", Modifier.weight(1f))
                        PrintTableHeaderCell("Absent Days", Modifier.weight(0.95f))
                        PrintTableHeaderCell("Leave Days", Modifier.weight(0.95f))
                        PrintTableHeaderCell("Attendance %", Modifier.weight(1.1f))
                    }
                    HorizontalDivider(color = PrimaryPrintHeaderColor, thickness = 1.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.White)
                            .padding(vertical = 5.dp, horizontal = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PrintTableCell(data.selectedMonth.ifBlank { "Month" }, Modifier.weight(1.25f), fontWeight = FontWeight.SemiBold)
                        PrintTableCell("${data.attendanceSummary.monthTotalDays}", Modifier.weight(0.95f))
                        PrintTableCell("${data.attendanceSummary.monthPresentDays}", Modifier.weight(1f))
                        PrintTableCell("${data.attendanceSummary.monthAbsentDays}", Modifier.weight(0.95f))
                        PrintTableCell("${data.attendanceSummary.monthLeaveDays}", Modifier.weight(0.95f))
                        PrintTableCell(
                            text = "${data.attendanceSummary.monthAttendancePercentage}%",
                            modifier = Modifier.weight(1.1f),
                            fontWeight = FontWeight.Bold,
                            color = PrimaryPrintHeaderColor
                        )
                    }
                    HorizontalDivider(color = Color(0xFFE5E7EB))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ZebraRowColor)
                            .padding(vertical = 5.dp, horizontal = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PrintTableCell("All Months", Modifier.weight(1.25f), fontWeight = FontWeight.SemiBold)
                        PrintTableCell("${data.attendanceSummary.cumulativeTotalDays}", Modifier.weight(0.95f))
                        PrintTableCell("${data.attendanceSummary.cumulativePresentDays}", Modifier.weight(1f))
                        PrintTableCell("${data.attendanceSummary.cumulativeAbsentDays}", Modifier.weight(0.95f))
                        PrintTableCell("${data.attendanceSummary.cumulativeLeaveDays}", Modifier.weight(0.95f))
                        PrintTableCell(
                            text = "${data.attendanceSummary.cumulativePercentage}%",
                            modifier = Modifier.weight(1.1f),
                            fontWeight = FontWeight.Bold,
                            color = PrimaryPrintHeaderColor
                        )
                    }
                } else {
                    val isCumOnly = data.attendanceMode == com.example.data.report.ReportAttendanceMode.CUMULATIVE
                    val totalD = if (isCumOnly) data.attendanceSummary.cumulativeTotalDays else data.attendanceSummary.monthTotalDays
                    val presentD = if (isCumOnly) data.attendanceSummary.cumulativePresentDays else data.attendanceSummary.monthPresentDays
                    val absentD = if (isCumOnly) data.attendanceSummary.cumulativeAbsentDays else data.attendanceSummary.monthAbsentDays
                    val leaveD = if (isCumOnly) data.attendanceSummary.cumulativeLeaveDays else data.attendanceSummary.monthLeaveDays
                    val pctD = if (isCumOnly) data.attendanceSummary.cumulativePercentage else data.attendanceSummary.monthAttendancePercentage

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SoftTintSurfaceColor)
                            .padding(vertical = 4.dp, horizontal = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        PrintTableHeaderCell("Total Days", Modifier.weight(1f))
                        PrintTableHeaderCell("Present Days", Modifier.weight(1f))
                        PrintTableHeaderCell("Absent Days", Modifier.weight(1f))
                        PrintTableHeaderCell("Leave Days", Modifier.weight(1f))
                        PrintTableHeaderCell("Attendance %", Modifier.weight(1.2f))
                    }
                    HorizontalDivider(color = PrimaryPrintHeaderColor, thickness = 1.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.White)
                            .padding(vertical = 5.dp, horizontal = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PrintTableCell("$totalD", Modifier.weight(1f))
                        PrintTableCell("$presentD", Modifier.weight(1f))
                        PrintTableCell("$absentD", Modifier.weight(1f))
                        PrintTableCell("$leaveD", Modifier.weight(1f))
                        PrintTableCell(
                            text = "$pctD%",
                            modifier = Modifier.weight(1.2f),
                            fontWeight = FontWeight.Bold,
                            color = PrimaryPrintHeaderColor
                        )
                    }
                }
            }

            // 4. SGI (Student Growth Index) - Executive 4-Card KPI Strip
            PrintSectionTitle(
                title = if (data.useCumulativeSgi) "3. Student Growth Index (SGI • All Tests)" else "3. Student Growth Index (SGI)"
            )
            val sgiSummary = data.kgSgiSummary
            val attDays = if (data.useCumulativeSgi) data.attendanceSummary.cumulativeTotalDays else data.attendanceSummary.monthTotalDays
            val hasAtt = attDays > 0
            val attPct = if (hasAtt) {
                sgiSummary?.attendanceComponentPct?.toInt()
                    ?: if (data.useCumulativeSgi) data.attendanceSummary.cumulativePercentage.toInt() else data.attendanceSummary.monthAttendancePercentage.toInt()
            } else null

            val acadTable = data.dynamicExamTables.find { it.categoryKey == "MONTHLY_TESTS" }
                ?: data.dynamicExamTables.firstOrNull()
            val hasAcad = (sgiSummary?.academicComponentPct ?: 0.0) > 0.0 ||
                (acadTable != null && acadTable.maxPossibleAcrossExams > 0 && acadTable.totalMarksAcrossExams > 0)
            val acadPct = if (hasAcad) {
                sgiSummary?.academicComponentPct?.toInt()?.takeIf { it > 0 }
                    ?: acadTable?.overallCategoryAverage?.toInt()
            } else null

            val hasHcm = data.hcmSummary.overallScore > 0.0 ||
                data.hcmSummary.pillars.any { p -> p.items.any { it.starRating > 0 } }
            val hcmPct = if (hasHcm) {
                sgiSummary?.hcmComponentPct?.toInt()?.takeIf { it > 0 }
                    ?: ((data.hcmSummary.overallScore / 5.0) * 100.0).toInt()
            } else null

            val sgiOverallPct = if (hasAtt && (hasAcad || hasHcm)) {
                sgiSummary?.overallSgiPercentage?.toInt()?.takeIf { it > 0 }
                    ?: (((acadPct ?: 0) * 0.4) + ((attPct ?: 0) * 0.3) + ((hcmPct ?: 0) * 0.3)).toInt()
            } else {
                null
            }

            val sgiAcadStr = if (acadPct != null) "$acadPct%" else "-"
            val sgiAttStr = if (attPct != null) "$attPct%" else "-"
            val sgiHcmStr = if (hcmPct != null) "$hcmPct%" else "-"
            val sgiOverallStr = if (sgiOverallPct != null) "$sgiOverallPct%" else "-"

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PrintSgiKpiCard("Academic (40%)", sgiAcadStr, Modifier.weight(1f))
                PrintSgiKpiCard("Attendance (30%)", sgiAttStr, Modifier.weight(1f))
                PrintSgiKpiCard("HCM Holistic (30%)", sgiHcmStr, Modifier.weight(1f))
                PrintSgiKpiCard("Overall SGI", sgiOverallStr, Modifier.weight(1.05f), isHighlight = true)
            }

            // 5. Academic Assessment (Compact Marks Table)
            PrintSectionTitle(title = "4. Academic Assessment")
            val reportMonthTitle = if (data.selectedMonth.contains("Assessment", ignoreCase = true)) {
                data.selectedMonth
            } else {
                "${data.selectedMonth.ifEmpty { "June" }} Assessment"
            }

            val monthlyTable = data.dynamicExamTables.find { it.categoryKey == "MONTHLY_TESTS" }
                ?: data.dynamicExamTables.firstOrNull()

            val normGrade = data.gradeName.trim().lowercase()
            val isKg = normGrade == "kg" || normGrade.contains("kindergarten") || normGrade.contains("preschool")
            val isG1to3 = normGrade.contains("g1") || normGrade.contains("g2") || normGrade.contains("g3") ||
                    normGrade.contains("grade 1") || normGrade.contains("grade 2") || normGrade.contains("grade 3")
            val isG4 = normGrade.contains("g4") || normGrade.contains("grade 4")
            val isG5 = normGrade == "g5" || normGrade.contains("g5") || normGrade.contains("grade 5") || normGrade.contains("primary 5")
            val isG6to9 = normGrade.contains("g6") || normGrade.contains("g7") || normGrade.contains("g8") || normGrade.contains("g9") ||
                    normGrade.contains("grade 6") || normGrade.contains("grade 7") || normGrade.contains("grade 8") || normGrade.contains("grade 9")
            val isG10to12 = normGrade.contains("g10") || normGrade.contains("g11") || normGrade.contains("g12") ||
                    normGrade.contains("grade 10") || normGrade.contains("grade 11") || normGrade.contains("grade 12")

            val primarySubjects = listOf("Myanmar", "English", "Mathematics", "Science", "Social Studies")

            val showMonthly = ReportAssessmentVisibilityManager.isTypeVisible(context, "MONTHLY")
            val showWeekly = ReportAssessmentVisibilityManager.isTypeVisible(context, "WEEKLY")
            val showPilot = ReportAssessmentVisibilityManager.isTypeVisible(context, "PILOT")
            val showCet = ReportAssessmentVisibilityManager.isTypeVisible(context, "CET")
            val showLct = ReportAssessmentVisibilityManager.isTypeVisible(context, "LCT")
            val showCustom = ReportAssessmentVisibilityManager.isTypeVisible(context, "CUSTOM")

            fun hasValidScores(table: DynamicExamCategoryTable?): Boolean {
                if (table == null || table.categoryKey == "NO_DATA") return false
                return table.subjectRows.any { r ->
                    (r.maxPossible > 0 && r.totalObtained > 0.0) || r.examScores.values.any { it != null && it > 0.0 }
                }
            }

            val hasMonthly = data.dynamicExamTables.any {
                (it.categoryKey.uppercase().contains("MONTHLY") || it.categoryTitle.uppercase().contains("MONTHLY")) &&
                        !it.categoryKey.uppercase().contains("CET") && !it.categoryKey.uppercase().contains("PILOT") &&
                        hasValidScores(it)
            } || hasValidScores(monthlyTable)

            val hasWeekly = data.dynamicExamTables.any {
                (it.categoryKey.uppercase().contains("WEEKLY") || it.categoryTitle.uppercase().contains("WEEKLY") || it.categoryKey.uppercase().contains("WT")) &&
                        hasValidScores(it)
            }

            val hasPilot = data.dynamicExamTables.any {
                (it.categoryKey.uppercase().contains("PILOT") || it.categoryTitle.uppercase().contains("PILOT")) &&
                        hasValidScores(it)
            }

            val hasCet = data.dynamicExamTables.any {
                (it.categoryKey.uppercase().contains("CET") || it.categoryTitle.uppercase().contains("CET")) &&
                        hasValidScores(it)
            }

            val hasLct = data.dynamicExamTables.any {
                (it.categoryKey.uppercase().contains("LESSON") || it.categoryKey.uppercase().contains("UNIT") ||
                        it.categoryTitle.uppercase().contains("LESSON") || it.categoryTitle.uppercase().contains("UNIT") ||
                        it.categoryTitle.uppercase().contains("LCT")) &&
                        hasValidScores(it)
            }

            val hasCustom = data.dynamicExamTables.any {
                (it.categoryKey.uppercase().contains("CUSTOM") || it.categoryTitle.uppercase().contains("CUSTOM") ||
                        it.categoryTitle.uppercase().contains("INTERNATIONAL")) &&
                        hasValidScores(it)
            }

            val isMultiMonthly = (monthlyTable?.categoryKey == "MONTHLY_TESTS") && ((monthlyTable?.discoveredExams?.size ?: 0) >= 2)

            if (isKg) {
                if (showMonthly && hasMonthly && isMultiMonthly) {
                    val kgSubjects = listOf(
                        "Myanmar", "English (Phonics)", "English (Language)",
                        "Mathematics", "PE (Additional)", "Music (Additional)"
                    )
                    PrintMonthlyMultiColumnTable(data, kgSubjects)
                } else if (showMonthly && hasMonthly) {
                    // Kindergarten Academic Assessment
                    var coreTotalObtained = 0.0
                    var coreTotalMax = 0.0

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, Color(0xFF9CA3AF), RoundedCornerShape(3.dp))
                            .clip(RoundedCornerShape(3.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(SoftTintSurfaceColor)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Subject Name",
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                color = PrimaryPrintHeaderColor,
                                modifier = Modifier.weight(2f)
                            )
                            Text(
                                text = reportMonthTitle,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                color = PrimaryPrintHeaderColor,
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.End
                            )
                        }

                        HorizontalDivider(color = PrimaryPrintHeaderColor, thickness = 1.dp)

                        val requiredSubjects = listOf(
                            "Myanmar" to true,
                            "English (Phonics)" to true,
                            "English (Language)" to true,
                            "Mathematics" to true,
                            "PE (Additional)" to false,
                            "Music (Additional)" to false
                        )

                        requiredSubjects.forEachIndexed { idx, (subName, isCore) ->
                            val row = monthlyTable?.subjectRows?.find { s ->
                                s.subjectName.equals(subName, ignoreCase = true) ||
                                        (subName == "English (Language)" && (s.subjectName.equals("English", ignoreCase = true) || s.subjectName.contains("Language", ignoreCase = true))) ||
                                        (subName == "Mathematics" && s.subjectName.equals("Math", ignoreCase = true)) ||
                                        (subName == "English (Phonics)" && s.subjectName.contains("Phonics", ignoreCase = true)) ||
                                        (subName == "PE (Additional)" && (s.subjectName.equals("PE", ignoreCase = true) || s.subjectName.contains("Physical", ignoreCase = true))) ||
                                        (subName == "Music (Additional)" && s.subjectName.contains("Music", ignoreCase = true))
                            }

                            val displayScore = if (row != null && row.maxPossible > 0 && (row.totalObtained > 0.0 || row.examScores.values.any { it != null })) {
                                val scoreVal = row.totalObtained
                                val maxVal = row.maxPossible
                                if (isCore) {
                                    coreTotalObtained += scoreVal
                                    coreTotalMax += maxVal
                                }
                                if (scoreVal % 1.0 == 0.0) "${scoreVal.toInt()}" else "$scoreVal"
                            } else if (!isCore) {
                                "(-)"
                            } else {
                                "-"
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (idx % 2 == 1) Color(0xFFF9FAFB) else Color.White)
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = subName,
                                    fontSize = 10.sp,
                                    fontWeight = if (isCore) FontWeight.Medium else FontWeight.Normal,
                                    color = if (isCore) Color(0xFF111827) else Color(0xFF6B7280),
                                    modifier = Modifier.weight(2f)
                                )
                                val scoreNum = displayScore.toDoubleOrNull()
                                val scoreColor = when {
                                    scoreNum == null -> Color(0xFF111827)
                                    scoreNum < 40.0 -> Color(0xFFB91C1C)
                                    scoreNum >= (if (subName.contains("Math", ignoreCase = true)) 80.0 else 75.0) -> Color(0xFF15803D)
                                    else -> Color(0xFF111827)
                                }
                                Text(
                                    text = displayScore,
                                    fontSize = 10.sp,
                                    fontWeight = if (isCore) FontWeight.Bold else FontWeight.Normal,
                                    color = scoreColor,
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.End
                                )
                            }

                            if (idx < requiredSubjects.size - 1) {
                                HorizontalDivider(color = Color(0xFFE5E7EB))
                            }
                        }

                        HorizontalDivider(color = Color(0xFF9CA3AF))

                        val totalMarksStr = if (coreTotalMax > 0) {
                            val obtStr = if (coreTotalObtained % 1.0 == 0.0) "${coreTotalObtained.toInt()}" else "$coreTotalObtained"
                            val maxStr = if (coreTotalMax % 1.0 == 0.0) "${coreTotalMax.toInt()}" else "$coreTotalMax"
                            "$obtStr / $maxStr"
                        } else "-"

                        val rankStr = if (monthlyTable?.classRank != null && monthlyTable.totalStudentsInClass != null) {
                            "${monthlyTable.classRank} / ${monthlyTable.totalStudentsInClass}"
                        } else if (monthlyTable?.classRank != null) {
                            "${monthlyTable.classRank}"
                        } else "-"

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFFF3F4F6))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PrintSummaryItem("Total Marks:", totalMarksStr, Modifier.weight(1f))
                            PrintSummaryItem("Rank:", rankStr, Modifier.weight(1f))
                            PrintSummaryItem("Distinction:", "-", Modifier.weight(1f))
                        }
                    }
                }
            } else if (isG1to3 || isG4) {
                // 1. Monthly Test Section
                if (showMonthly && hasMonthly && isMultiMonthly) {
                    PrintMonthlyMultiColumnTable(data, primarySubjects)
                } else if (showMonthly && hasMonthly) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, Color(0xFF9CA3AF), RoundedCornerShape(3.dp))
                            .clip(RoundedCornerShape(3.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(SoftTintSurfaceColor)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Subject Name",
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                color = PrimaryPrintHeaderColor,
                                modifier = Modifier.weight(2f)
                            )
                            Text(
                                text = reportMonthTitle,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                color = PrimaryPrintHeaderColor,
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.End
                            )
                        }

                        HorizontalDivider(color = PrimaryPrintHeaderColor, thickness = 1.dp)

                        var mObtained = 0.0
                        var mMax = 0.0
                        var mDistCount = 0

                        primarySubjects.forEachIndexed { idx, subName ->
                            val row = monthlyTable?.subjectRows?.find { s ->
                                s.subjectName.equals(subName, ignoreCase = true) ||
                                        (subName == "Mathematics" && s.subjectName.equals("Math", ignoreCase = true)) ||
                                        (subName == "Social Studies" && s.subjectName.equals("Social", ignoreCase = true))
                            }

                            val scoreD = if (row != null && row.maxPossible > 0 && row.totalObtained > 0.0) row.totalObtained else null
                            val maxD = row?.maxPossible ?: 0.0

                            val scoreStr = if (scoreD != null) {
                                mObtained += scoreD
                                mMax += maxD
                                if (maxD > 0 && DynamicExaminationEngine.isDistinctionScore(scoreD, maxD, data.gradeName, subName, row?.distinctionThresholdPct)) {
                                    mDistCount++
                                }
                                if (scoreD % 1.0 == 0.0) "${scoreD.toInt()}" else "$scoreD"
                            } else {
                                "-"
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (idx % 2 == 1) Color(0xFFF9FAFB) else Color.White)
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = subName,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFF111827),
                                    modifier = Modifier.weight(2f)
                                )
                                Text(
                                    text = scoreStr,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF111827),
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.End
                                )
                            }

                            if (idx < primarySubjects.size - 1) {
                                HorizontalDivider(color = Color(0xFFE5E7EB))
                            }
                        }

                        HorizontalDivider(color = Color(0xFF9CA3AF))

                        val totalMarksStr = if (mMax > 0) {
                            val obtStr = if (mObtained % 1.0 == 0.0) "${mObtained.toInt()}" else "$mObtained"
                            val maxStr = if (mMax % 1.0 == 0.0) "${mMax.toInt()}" else "$mMax"
                            "$obtStr / $maxStr"
                        } else "-"

                        val rankStr = if (monthlyTable?.classRank != null && monthlyTable.totalStudentsInClass != null) {
                            "${monthlyTable.classRank}/${monthlyTable.totalStudentsInClass}"
                        } else if (monthlyTable?.classRank != null) {
                            "${monthlyTable.classRank}"
                        } else {
                            "-"
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFFF3F4F6))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PrintSummaryItem("Total Marks:", totalMarksStr, Modifier.weight(1f))
                            PrintSummaryItem("Rank:", rankStr, Modifier.weight(1f))
                            PrintSummaryItem("Distinction:", if (mMax > 0) "$mDistCount" else "-", Modifier.weight(1f))
                        }
                    }
                }

                // 2. Weekly Test
                if (showWeekly && hasWeekly) {
                    Spacer(modifier = Modifier.height(6.dp))
                    PrintWeeklyTable(data)
                }

                // 3. Pilot Test
                if (showPilot && hasPilot) {
                    Spacer(modifier = Modifier.height(6.dp))
                    PrintPilotTable(data, isG6to9 = false)
                }

                // 4. CET Table
                if (showCet && hasCet) {
                    Spacer(modifier = Modifier.height(6.dp))
                    PrintCetTable(data, isG6to9 = false, isG10to12 = false)
                }

                // 5. LCT Table
                if (showLct && hasLct) {
                    Spacer(modifier = Modifier.height(6.dp))
                    PrintLessonCompletionTable(data)
                }

                // 6. Custom Exam Section (English International)
                val customExamTable = data.dynamicExamTables.find {
                    it.categoryKey == "CUSTOM_EXAMS" || it.categoryTitle.uppercase().contains("CUSTOM") || it.categoryTitle.uppercase().contains("INTERNATIONAL")
                }
                val customRows = customExamTable?.subjectRows?.filter { it.totalObtained > 0.0 } ?: emptyList()

                if (showCustom && hasCustom && customRows.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, Color(0xFF9CA3AF), RoundedCornerShape(3.dp))
                            .clip(RoundedCornerShape(3.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(SoftTintSurfaceColor)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Custom Exam (English International)",
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                color = PrimaryPrintHeaderColor,
                                modifier = Modifier.weight(2f)
                            )
                            Text(
                                text = "Marks / Rank",
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                color = PrimaryPrintHeaderColor,
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.End
                            )
                        }

                        HorizontalDivider(color = Color(0xFF9CA3AF))

                        customRows.forEach { cRow ->
                            val scoreStr = if (cRow.totalObtained % 1.0 == 0.0) "${cRow.totalObtained.toInt()}" else "${cRow.totalObtained}"
                            val rStr = if (customExamTable?.classRank != null && customExamTable.totalStudentsInClass != null) {
                                "${customExamTable.classRank}/${customExamTable.totalStudentsInClass}"
                            } else if (customExamTable?.classRank != null) {
                                "${customExamTable.classRank}"
                            } else "-"

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color.White)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = cRow.subjectName,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFF111827),
                                    modifier = Modifier.weight(2f)
                                )
                                Text(
                                    text = "$scoreStr  |  Rank: $rStr",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF111827),
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.End
                                )
                            }
                        }
                    }
                }
            } else if (isG5 || isG6to9) {
                if (showMonthly && hasMonthly && isMultiMonthly) {
                    val defaultSubjects = if (isG6to9) listOf("Myanmar", "English", "Mathematics", "Science", "Geography", "History") else primarySubjects
                    PrintMonthlyMultiColumnTable(data, defaultSubjects)
                    Spacer(modifier = Modifier.height(6.dp))
                } else if (showMonthly && hasMonthly) {
                    val defaultSubjects = if (isG6to9) listOf("Myanmar", "English", "Mathematics", "Science", "Geography", "History") else primarySubjects
                    val defaultRows = getOneLineExamRowsPreview(data, defaultSubjects)
                    if (defaultRows.isNotEmpty()) {
                        PrintOneLineExamTable(subjectTitles = defaultSubjects, rows = defaultRows)
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                }
                if (showWeekly && hasWeekly) {
                    PrintWeeklyTable(data)
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (showPilot && hasPilot) {
                    PrintPilotTable(data, isG6to9 = isG6to9)
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (showCet && hasCet) {
                    PrintCetTable(data, isG6to9 = isG6to9)
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (showLct && hasLct) {
                    PrintLessonCompletionTable(data)
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (showCustom && hasCustom) {
                    PrintGrade5EnglishInternationalTable(data)
                }
            } else if (isG10to12) {
                if (showMonthly && hasMonthly && isMultiMonthly) {
                    val g10Subjects = SchoolPolicy.getDefaultSubjectNamesForGrade(data.gradeName, data.student.stream)
                    PrintMonthlyMultiColumnTable(data, g10Subjects)
                    Spacer(modifier = Modifier.height(6.dp))
                } else if (showMonthly && hasMonthly) {
                    val g10Subjects = SchoolPolicy.getDefaultSubjectNamesForGrade(data.gradeName, data.student.stream)
                    val defaultRows = getOneLineExamRowsPreview(data, g10Subjects)
                    if (defaultRows.isNotEmpty()) {
                        PrintOneLineExamTable(subjectTitles = g10Subjects, rows = defaultRows)
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                }
                if (showWeekly && hasWeekly) {
                    PrintWeeklyTable(data)
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (showLct && hasLct) {
                    PrintLessonCompletionTable(data)
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (showPilot && hasPilot) {
                    PrintPilotTable(data, isG6to9 = false, isG10to12 = true)
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (showCet && hasCet) {
                    PrintCetTable(data, isG6to9 = false, isG10to12 = true)
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (showCustom && hasCustom) {
                    PrintGrade5EnglishInternationalTable(data)
                }
            } else {
                if (showMonthly && hasMonthly && isMultiMonthly) {
                    val defaultSubjects = listOf("Myanmar", "English", "Mathematics", "Science", "Social Studies")
                    PrintMonthlyMultiColumnTable(data, defaultSubjects)
                } else if (showMonthly && hasMonthly) {
                    val defaultSubjects = listOf("Myanmar", "English", "Mathematics", "Science", "Social Studies")
                    val defaultRows = getOneLineExamRowsPreview(data, defaultSubjects)
                    if (defaultRows.isNotEmpty()) {
                        PrintOneLineExamTable(subjectTitles = defaultSubjects, rows = defaultRows)
                    }
                }
            }

            if (data.showAllTestRanking && data.dynamicExamTables.isNotEmpty()) {
                val rankBars = buildList {
                    if (showMonthly) data.categoryRankSummaries["MONTHLY"]?.let { add("Monthly — All Test Ranking" to it) }
                    if (showWeekly) data.categoryRankSummaries["WEEKLY"]?.let { add("Weekly — All Test Ranking" to it) }
                    if (showPilot) data.categoryRankSummaries["PILOT"]?.let { add("Pilot — All Test Ranking" to it) }
                    if (showCet) data.categoryRankSummaries["CET"]?.let { add("CET — All Test Ranking" to it) }
                    if (showLct) data.categoryRankSummaries["UNIT"]?.let { add("Unit — All Test Ranking" to it) }
                    if (isEmpty() && !data.allTestRankSummary.isNullOrBlank() && showMonthly) {
                        add("All Test Ranking" to data.allTestRankSummary)
                    }
                }
                rankBars.forEach { (barTitle, barValue) ->
                    Spacer(modifier = Modifier.height(5.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .border(1.dp, PrimaryPrintHeaderColor, RoundedCornerShape(4.dp))
                            .clip(RoundedCornerShape(4.dp))
                            .background(SoftTintSurfaceColor)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(4.dp)
                                .fillMaxHeight()
                                .background(AccentGoldColor)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = barTitle,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryPrintHeaderColor
                            )
                            Text(
                                text = barValue,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = InkDarkColor
                            )
                        }
                    }
                }
            }
        }

        // ================= A4 PAGE 2 =================
        A4PaperSheet(pageNumber = 2, totalPages = 2) {
            // 6. Holistic Assessment (HCM) — Numbered Checklist + Pillar Avg Badge
            val hcmPeriodSuffix = if (data.hcmSummary.assessedPeriodLabel.isNotBlank()) " — ${data.hcmSummary.assessedPeriodLabel}" else ""
            PrintSectionTitle(title = "5. Holistic Assessment (HCM)$hcmPeriodSuffix")
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                data.hcmSummary.pillars.forEach { pillarSummary ->
                    val ratedItems = pillarSummary.items.filter { it.starRating > 0 }
                    val pillarAvg = if (ratedItems.isNotEmpty()) {
                        ratedItems.map { it.starRating.toDouble() }.average()
                    } else 0.0
                    val pillarAvgLabel = if (ratedItems.isNotEmpty()) String.format(java.util.Locale.US, "★ %.1f / 5.0", pillarAvg) else "-"

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, CrispBorderColor, RoundedCornerShape(4.dp))
                            .clip(RoundedCornerShape(4.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(SoftTintSurfaceColor)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${pillarSummary.pillarName} (${pillarSummary.myanmarPillarName})",
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryPrintHeaderColor,
                                modifier = Modifier.weight(1f).padding(end = 6.dp)
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(SoftGoldTintColor)
                                    .border(0.75.dp, AccentGoldColor, RoundedCornerShape(3.dp))
                                    .padding(horizontal = 6.dp, vertical = 1.5.dp)
                            ) {
                                Text(
                                    text = pillarAvgLabel,
                                    fontSize = 8.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF92600A)
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.5.dp)
                                .background(AccentGoldColor)
                        )
                        pillarSummary.items.forEachIndexed { itemIdx, item ->
                            val numStr = String.format(java.util.Locale.US, "%02d.", itemIdx + 1)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (itemIdx % 2 == 1) ZebraRowColor else Color.White)
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = numStr,
                                    fontSize = 8.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = PrimaryPrintHeaderColor,
                                    modifier = Modifier.width(24.dp)
                                )
                                Text(
                                    text = item.categoryName,
                                    fontSize = 8.5.sp,
                                    lineHeight = 13.sp,
                                    color = InkDarkColor,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    CompactStarRatingRow(rating = item.starRating, maxStars = item.maxStars)
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(if (item.starRating > 0) SoftTintSurfaceColor else Color(0xFFF1F5F9))
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = "${item.starRating}/${item.maxStars}",
                                            fontSize = 7.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (item.starRating > 0) PrimaryPrintHeaderColor else MutedSlateColor
                                        )
                                    }
                                }
                            }
                            if (itemIdx < pillarSummary.items.size - 1) {
                                HorizontalDivider(color = Color(0xFFE2E8F0), thickness = 0.6.dp)
                            }
                        }
                    }
                }
            }

            // 6. Student Strength
            PrintSectionTitle(title = "6. Student Strength")
            PrintTextBox(text = data.teacherComments.positiveComments)

            // 7. Areas for Improvement
            PrintSectionTitle(title = "7. Areas for Improvement")
            PrintTextBox(text = data.teacherComments.areasForImprovement.ifBlank { data.teacherComments.futureRecommendation })

            // 8. Teacher Comment
            PrintSectionTitle(title = "8. Teacher Comment")
            PrintTextBox(text = data.teacherComments.generalComment)

            Spacer(modifier = Modifier.weight(1f, fill = false))

            // 10. Signatures Block - lowered cleanly toward footer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 26.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                PrintSignatureLine("Class Teacher", Modifier.weight(1f))
                Spacer(modifier = Modifier.width(10.dp))
                PrintSignatureLine("Academic Head", Modifier.weight(1f))
                Spacer(modifier = Modifier.width(10.dp))
                PrintSignatureLine("Principal", Modifier.weight(1f))
                Spacer(modifier = Modifier.width(10.dp))
                PrintSignatureLine("Parent", Modifier.weight(1f))
            }
        }
    }
}

/**
 * A4 Paper Sheet Container.
 * Represents a physical sheet of paper with standard print margins (15–18 mm).
 */
@Composable
private fun A4PaperSheet(
    pageNumber: Int,
    totalPages: Int,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color(0xFFD1D5DB), RoundedCornerShape(2.dp)),
        color = Color.White,
        shadowElevation = 2.dp,
        shape = RoundedCornerShape(2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp), // Compact 15-18 mm print margins
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            content()

            Spacer(modifier = Modifier.height(4.dp))

            // A4 Page Footer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Hein Chan Myae Private School • Official Report Card Document",
                    fontSize = 8.sp,
                    color = Color(0xFF9CA3AF)
                )
                Text(
                    text = "Page $pageNumber of $totalPages",
                    fontSize = 8.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF6B7280)
                )
            }
        }
    }
}

@Composable
private fun PrintSectionTitle(title: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 5.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .width(3.5.dp)
                .height(13.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(AccentGoldColor)
        )
        Text(
            text = title.uppercase(),
            fontSize = 10.5.sp,
            fontWeight = FontWeight.ExtraBold,
            color = PrimaryPrintHeaderColor,
            letterSpacing = 0.5.sp
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            thickness = 0.8.dp,
            color = CrispBorderColor
        )
    }
}

@Composable
private fun PrintDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 2.dp),
        thickness = 1.dp,
        color = AccentGoldColor
    )
}

@Composable
private fun PrintCellKeyVal(
    key: String,
    value: String,
    modifier: Modifier = Modifier,
    valueBold: Boolean = false,
    valueColor: Color = InkDarkColor
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = key,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            color = MutedSlateColor,
            modifier = Modifier.padding(end = 4.dp)
        )
        Text(
            text = value,
            fontSize = 9.5.sp,
            fontWeight = if (valueBold) FontWeight.Bold else FontWeight.Medium,
            color = valueColor
        )
    }
}

@Composable
private fun PrintSgiKpiCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    isHighlight: Boolean = false
) {
    Column(
        modifier = modifier
            .border(
                width = if (isHighlight) 1.dp else 0.8.dp,
                color = if (isHighlight) AccentGoldColor else CrispBorderColor,
                shape = RoundedCornerShape(4.dp)
            )
            .clip(RoundedCornerShape(4.dp))
            .background(if (isHighlight) SoftGoldTintColor else ZebraRowColor)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            fontSize = 7.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (isHighlight) Color(0xFF92600A) else MutedSlateColor,
            textAlign = TextAlign.Center
        )
        Text(
            text = value,
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            color = PrimaryPrintHeaderColor
        )
    }
}

@Composable
private fun PrintTableHeaderCell(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        fontSize = 9.sp,
        fontWeight = FontWeight.Bold,
        color = PrimaryPrintHeaderColor,
        textAlign = TextAlign.Center,
        modifier = modifier
    )
}

@Composable
private fun PrintTableCell(
    text: String,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight = FontWeight.Normal,
    color: Color = Color(0xFF111827)
) {
    Text(
        text = text,
        fontSize = 9.5.sp,
        fontWeight = fontWeight,
        color = color,
        textAlign = TextAlign.Center,
        modifier = modifier
    )
}

@Composable
private fun PrintSgiMetric(
    label: String,
    value: String,
    isHighlight: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF4B5563)
        )
        Text(
            text = value,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = if (isHighlight) PrimaryPrintHeaderColor else Color(0xFF111827)
        )
    }
}

@Composable
private fun PrintSummaryItem(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Text(
            text = "$label ",
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF4B5563)
        )
        Text(
            text = value,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF111827)
        )
    }
}

@Composable
private fun PrintTextBox(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .border(1.dp, CrispBorderColor, RoundedCornerShape(4.dp))
            .clip(RoundedCornerShape(4.dp))
            .background(ZebraRowColor)
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(PrimaryPrintHeaderColor)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Text(
                text = text.ifBlank { "-" },
                fontSize = 9.5.sp,
                color = InkDarkColor,
                lineHeight = 13.sp
            )
        }
    }
}

@Composable
private fun CompactStarRatingRow(
    rating: Int,
    maxStars: Int = 5,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(1.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 1..maxStars) {
            Icon(
                imageVector = if (i <= rating) Icons.Default.Star else Icons.Outlined.Star,
                contentDescription = null,
                tint = if (i <= rating) AccentGoldColor else Color(0xFFCBD5E1),
                modifier = Modifier.size(10.5.dp)
            )
        }
    }
}

private fun getOneLineExamRowsPreview(
    data: GeneratedReportCardData,
    subjects: List<String>
): List<OneLineExamRow> {
    val rows = mutableListOf<OneLineExamRow>()

    // STRICT FILTER: Only strictly MONTHLY tests belong to the one-line Monthly Examinations table!
    // Never include CET, PILOT, WEEKLY, UNIT, or CUSTOM in Monthly tests.
    val monthlyTables = data.dynamicExamTables.filter { table ->
        val key = table.categoryKey.uppercase()
        val title = table.categoryTitle.uppercase()
        (key == "MONTHLY_TESTS" || title.contains("MONTHLY")) &&
                !key.contains("CET") && !key.contains("PILOT") &&
                !key.contains("WEEKLY") && !key.contains("UNIT") &&
                !key.contains("LESSON") && !key.contains("CUSTOM") &&
                !title.contains("CET") && !title.contains("PILOT") &&
                !title.contains("WEEKLY") && !title.contains("UNIT") &&
                !title.contains("INTERNATIONAL")
    }

    if (monthlyTables.isNotEmpty()) {
        monthlyTables.forEach { table ->
            if (table.discoveredExams.isNotEmpty()) {
                table.discoveredExams.forEach { examName ->
                    val scoreList = mutableListOf<Double?>()
                    var distCount = 0
                    subjects.forEach { sub ->
                        val row = table.subjectRows.find { s ->
                            s.subjectName.equals(sub, ignoreCase = true) ||
                                    (sub == "Mathematics" && s.subjectName.equals("Math", ignoreCase = true)) ||
                                    (sub == "Social Studies" && (s.subjectName.contains("Social", ignoreCase = true) || s.subjectName.contains("Geo", ignoreCase = true))) ||
                                    (sub == "Geography" && (s.subjectName.contains("Geo", ignoreCase = true) || s.subjectName.contains("Social", ignoreCase = true))) ||
                                    (sub == "History" && (s.subjectName.contains("Hist", ignoreCase = true) || s.subjectName.contains("Social", ignoreCase = true))) ||
                                    (sub.contains("Bio", ignoreCase = true) && s.subjectName.contains("Bio", ignoreCase = true)) ||
                                    (sub.contains("Econ", ignoreCase = true) && s.subjectName.contains("Econ", ignoreCase = true)) ||
                                    (sub == "Chemistry" && s.subjectName.contains("Chem", ignoreCase = true)) ||
                                    (sub == "Physics" && s.subjectName.contains("Phys", ignoreCase = true))
                        }
                        val sc = row?.examScores?.get(examName)
                        scoreList.add(sc)
                        if (sc != null && DynamicExaminationEngine.isDistinctionScore(sc, 100.0, data.gradeName, sub, row?.distinctionThresholdPct)) {
                            distCount++
                        }
                    }

                    val validScores = scoreList.filterNotNull()
                    if (validScores.isNotEmpty()) {
                        val totalVal = validScores.sum()
                        val fallbackRank = if (table.classRank != null && table.totalStudentsInClass != null) {
                            "${table.classRank}/${table.totalStudentsInClass}"
                        } else if (table.classRank != null) {
                            "${table.classRank}"
                        } else {
                            "-"
                        }
                        val rankStr = table.examRanks[examName] ?: fallbackRank

                        fun fmt(d: Double?) = if (d == null) "-" else if (d % 1.0 == 0.0) "${d.toInt()}" else "$d"

                        rows.add(
                            OneLineExamRow(
                                examName = examName,
                                subjectScores = scoreList.map { fmt(it) },
                                total = fmt(totalVal),
                                rank = rankStr,
                                distinction = "$distCount"
                            )
                        )
                    }
                }
            } else {
                val examName = table.categoryTitle
                val scoreList = mutableListOf<Double?>()
                var distCount = 0

                subjects.forEach { sub ->
                    val row = table.subjectRows.find { s ->
                        s.subjectName.equals(sub, ignoreCase = true) ||
                                (sub == "Mathematics" && s.subjectName.equals("Math", ignoreCase = true)) ||
                                (sub == "Social Studies" && (s.subjectName.contains("Social", ignoreCase = true) || s.subjectName.contains("Geo", ignoreCase = true))) ||
                                (sub == "Geography" && (s.subjectName.contains("Geo", ignoreCase = true) || s.subjectName.contains("Social", ignoreCase = true))) ||
                                (sub == "History" && (s.subjectName.contains("Hist", ignoreCase = true) || s.subjectName.contains("Social", ignoreCase = true))) ||
                                (sub.contains("Bio", ignoreCase = true) && s.subjectName.contains("Bio", ignoreCase = true)) ||
                                (sub.contains("Econ", ignoreCase = true) && s.subjectName.contains("Econ", ignoreCase = true)) ||
                                (sub == "Chemistry" && s.subjectName.contains("Chem", ignoreCase = true)) ||
                                (sub == "Physics" && s.subjectName.contains("Phys", ignoreCase = true))
                    }
                    val sc = if (row != null && row.maxPossible > 0 && row.totalObtained > 0.0) row.totalObtained else null
                    scoreList.add(sc)
                    if (sc != null && DynamicExaminationEngine.isDistinctionScore(sc, 100.0, data.gradeName, sub, row?.distinctionThresholdPct)) {
                        distCount++
                    }
                }

                val validScores = scoreList.filterNotNull()
                val totalVal = validScores.sum()

                val fallbackRank = if (table.classRank != null && table.totalStudentsInClass != null) {
                    "${table.classRank}/${table.totalStudentsInClass}"
                } else if (table.classRank != null) {
                    "${table.classRank}"
                } else {
                    "-"
                }
                val rankStr = table.examRanks[examName] ?: fallbackRank

                fun fmt(d: Double?) = if (d == null) "-" else if (d % 1.0 == 0.0) "${d.toInt()}" else "$d"

                if (validScores.isNotEmpty()) {
                    rows.add(
                        OneLineExamRow(
                            examName = examName,
                            subjectScores = scoreList.map { fmt(it) },
                            total = fmt(totalVal),
                            rank = rankStr,
                            distinction = "$distCount"
                        )
                    )
                }
            }
        }
    }
    return rows
}

@Composable
private fun PrintOneLineExamTable(
    subjectTitles: List<String>,
    rows: List<OneLineExamRow>
) {
    if (rows.isEmpty()) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color(0xFF9CA3AF), RoundedCornerShape(3.dp))
            .clip(RoundedCornerShape(3.dp))
    ) {
        // Table Header Row (Ink-Friendly Light Header)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SoftTintSurfaceColor)
                .padding(horizontal = 4.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Exam", fontWeight = FontWeight.Bold, fontSize = 8.sp, color = PrimaryPrintHeaderColor, modifier = Modifier.weight(1.2f))
            subjectTitles.forEach { titleText ->
                val displayTitle = when {
                    titleText.equals("Mathematics", ignoreCase = true) -> "Math"
                    titleText.equals("Social Studies", ignoreCase = true) -> "Social"
                    titleText.equals("Geography", ignoreCase = true) -> "Geo"
                    titleText.equals("History", ignoreCase = true) -> "Hist"
                    titleText.equals("Chemistry", ignoreCase = true) -> "Chem"
                    titleText.equals("Physics", ignoreCase = true) -> "Phys"
                    titleText.equals("Economics", ignoreCase = true) -> "Econ"
                    else -> titleText
                }
                Text(displayTitle, fontWeight = FontWeight.Bold, fontSize = 8.sp, color = PrimaryPrintHeaderColor, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            }
            Text("Total", fontWeight = FontWeight.Bold, fontSize = 8.sp, color = PrimaryPrintHeaderColor, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            Text("Rank", fontWeight = FontWeight.Bold, fontSize = 8.sp, color = PrimaryPrintHeaderColor, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            Text("Distinction", fontWeight = FontWeight.Bold, fontSize = 7.5.sp, color = PrimaryPrintHeaderColor, modifier = Modifier.weight(1.3f), textAlign = TextAlign.Center)
        }

        HorizontalDivider(color = PrimaryPrintHeaderColor, thickness = 1.dp)

        // Exam Rows
        rows.forEachIndexed { idx, r ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (idx % 2 == 1) Color(0xFFF9FAFB) else Color.White)
                    .padding(horizontal = 4.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(r.examName, fontWeight = FontWeight.Bold, fontSize = 8.5.sp, color = Color(0xFF111827), modifier = Modifier.weight(1.2f))
                r.subjectScores.forEach { sVal ->
                    Text(sVal, fontSize = 8.5.sp, color = Color(0xFF111827), modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                }
                Text(r.total, fontWeight = FontWeight.Bold, fontSize = 8.5.sp, color = Color(0xFF111827), modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                Text(r.rank, fontSize = 8.5.sp, color = Color(0xFF111827), modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                Text(r.distinction, fontWeight = FontWeight.Bold, fontSize = 8.5.sp, color = Color(0xFF111827), modifier = Modifier.weight(1.3f), textAlign = TextAlign.Center)
            }

            if (idx < rows.size - 1) {
                HorizontalDivider(color = Color(0xFFE5E7EB))
            }
        }
    }
}

@Composable
private fun PrintSignatureLine(
    title: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Space above for physical signing
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color(0xFF374151))
        )
        Text(
            text = title,
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF111827),
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun PrintWeeklyTable(data: GeneratedReportCardData) {
    val normGrade = data.gradeName.trim().lowercase()
    val isG10to12 = normGrade.contains("g10") || normGrade.contains("g11") || normGrade.contains("g12") ||
            normGrade.contains("grade 10") || normGrade.contains("grade 11") || normGrade.contains("grade 12")
    val isG6to9 = normGrade.contains("g6") || normGrade.contains("g7") || normGrade.contains("g8") || normGrade.contains("g9") ||
            normGrade.contains("grade 6") || normGrade.contains("grade 7") || normGrade.contains("grade 8") || normGrade.contains("grade 9")
    val subjects = if (isG10to12) {
        SchoolPolicy.getDefaultSubjectNamesForGrade(data.gradeName, data.student.stream)
    } else if (isG6to9) {
        listOf("Myanmar", "English", "Mathematics", "Science", "Geography", "History")
    } else {
        listOf("Myanmar", "English", "Mathematics", "Science", "Social Studies")
    }
    val weeklyTables = data.dynamicExamTables.filter {
        it.categoryKey.uppercase().contains("WEEKLY") || it.categoryTitle.uppercase().contains("WEEKLY")
    }

    val completedCols = if (weeklyTables.isNotEmpty()) {
        val cols = mutableListOf<MultiExamColData>()
        weeklyTables.forEachIndexed { idx, t ->
            val scores = mutableMapOf<String, Double>()
            subjects.forEach { sub ->
                val row = t.subjectRows.find { s ->
                    s.subjectName.equals(sub, ignoreCase = true) ||
                            (sub == "Mathematics" && s.subjectName.equals("Math", ignoreCase = true)) ||
                            (sub.contains("Bio", ignoreCase = true) && s.subjectName.contains("Bio", ignoreCase = true)) ||
                            (sub.contains("Econ", ignoreCase = true) && s.subjectName.contains("Econ", ignoreCase = true)) ||
                            (sub == "Chemistry" && s.subjectName.contains("Chem", ignoreCase = true)) ||
                            (sub == "Physics" && s.subjectName.contains("Phys", ignoreCase = true))
                }
                if (row != null && row.maxPossible > 0 && row.totalObtained > 0.0) {
                    scores[sub] = row.totalObtained
                }
            }
            if (scores.isNotEmpty()) {
                val totalVal = scores.values.sum()
                val rStr = if (t.classRank != null && t.totalStudentsInClass != null) "${t.classRank}/${t.totalStudentsInClass}" else if (t.classRank != null) "${t.classRank}" else "-"
                cols.add(
                    MultiExamColData(
                        title = if (t.categoryTitle.isNotBlank()) t.categoryTitle else "Week ${idx + 1}",
                        subjectScores = scores,
                        totalStr = if (totalVal % 1.0 == 0.0) "${totalVal.toInt()}" else "$totalVal",
                        rankStr = rStr,
                        distinctionStr = "-"
                    )
                )
            }
        }
        cols
    } else {
        emptyList()
    }

    if (completedCols.isNotEmpty()) {
        PrintMultiColumnAssessmentTable(
            sectionTitle = "Weekly Test",
            subjects = subjects,
            completedCols = completedCols,
            showAverageColumn = false,
            rankLabel = "Rank over Grade",
            showDistinctionRow = false
        )
    }
}

@Composable
private fun PrintLessonCompletionTable(data: GeneratedReportCardData) {
    val normGrade = data.gradeName.trim().lowercase()
    val isG10to12 = normGrade.contains("g10") || normGrade.contains("g11") || normGrade.contains("g12") ||
            normGrade.contains("grade 10") || normGrade.contains("grade 11") || normGrade.contains("grade 12")
    val isG6to9 = normGrade.contains("g6") || normGrade.contains("g7") || normGrade.contains("g8") || normGrade.contains("g9") ||
            normGrade.contains("grade 6") || normGrade.contains("grade 7") || normGrade.contains("grade 8") || normGrade.contains("grade 9")
    val subjects = if (isG10to12) {
        SchoolPolicy.getDefaultSubjectNamesForGrade(data.gradeName, data.student.stream)
    } else if (isG6to9) {
        listOf("Myanmar", "English", "Mathematics", "Science", "Geography", "History")
    } else {
        listOf("Myanmar", "English", "Mathematics", "Science", "Social Studies")
    }
    val lessonTables = data.dynamicExamTables.filter {
        it.categoryKey.uppercase().contains("LESSON") || it.categoryKey.uppercase().contains("UNIT") ||
                it.categoryTitle.uppercase().contains("LESSON") || it.categoryTitle.uppercase().contains("UNIT") || it.categoryTitle.uppercase().contains("LCT")
    }

    val completedCols = if (lessonTables.isNotEmpty()) {
        val cols = mutableListOf<MultiExamColData>()
        lessonTables.forEachIndexed { idx, t ->
            val scores = mutableMapOf<String, Double>()
            subjects.forEach { sub ->
                val row = t.subjectRows.find { s ->
                    s.subjectName.equals(sub, ignoreCase = true) ||
                            (sub == "Mathematics" && s.subjectName.equals("Math", ignoreCase = true)) ||
                            (sub.contains("Bio", ignoreCase = true) && s.subjectName.contains("Bio", ignoreCase = true)) ||
                            (sub.contains("Econ", ignoreCase = true) && s.subjectName.contains("Econ", ignoreCase = true)) ||
                            (sub == "Chemistry" && s.subjectName.contains("Chem", ignoreCase = true)) ||
                            (sub == "Physics" && s.subjectName.contains("Phys", ignoreCase = true))
                }
                if (row != null && row.maxPossible > 0 && row.totalObtained > 0.0) {
                    scores[sub] = row.totalObtained
                }
            }
            if (scores.isNotEmpty()) {
                val totalVal = scores.values.sum()
                val rStr = if (t.classRank != null && t.totalStudentsInClass != null) "${t.classRank}/${t.totalStudentsInClass}" else if (t.classRank != null) "${t.classRank}" else "-"
                cols.add(
                    MultiExamColData(
                        title = "${idx + 1}",
                        subjectScores = scores,
                        totalStr = if (totalVal % 1.0 == 0.0) "${totalVal.toInt()}" else "$totalVal",
                        rankStr = rStr,
                        distinctionStr = "-"
                    )
                )
            }
        }
        cols
    } else {
        emptyList()
    }

    if (completedCols.isNotEmpty()) {
        PrintMultiColumnAssessmentTable(
            sectionTitle = "Lesson Completion Test",
            subjects = subjects,
            completedCols = completedCols,
            showAverageColumn = false,
            rankLabel = "Rank over Grade",
            showDistinctionRow = false
        )
    }
}

@Composable
private fun PrintPilotTable(
    data: GeneratedReportCardData,
    isG6to9: Boolean = false,
    isG10to12: Boolean = false
) {
    val subjects = if (isG10to12) {
        SchoolPolicy.getDefaultSubjectNamesForGrade(data.gradeName, data.student.stream)
    } else if (isG6to9) {
        listOf("Myanmar", "English", "Mathematics", "Science", "Geography", "History")
    } else {
        listOf("Myanmar", "English", "Mathematics", "Science", "Social Studies")
    }

    val pilotTables = data.dynamicExamTables.filter {
        it.categoryKey.uppercase().contains("PILOT") || it.categoryTitle.uppercase().contains("PILOT")
    }

    val completedCols = if (pilotTables.isNotEmpty()) {
        val cols = mutableListOf<MultiExamColData>()
        pilotTables.forEach { t ->
            if (t.discoveredExams.isNotEmpty()) {
                t.discoveredExams.forEachIndexed { idx, examName ->
                    val scores = mutableMapOf<String, Double>()
                    var distCount = 0
                    subjects.forEach { sub ->
                        val row = t.subjectRows.find { s ->
                            s.subjectName.equals(sub, ignoreCase = true) ||
                                    (sub == "Mathematics" && s.subjectName.equals("Math", ignoreCase = true)) ||
                                    (sub == "Social Studies" && (s.subjectName.contains("Social", ignoreCase = true) || s.subjectName.contains("Geo", ignoreCase = true))) ||
                                    (sub == "Geography" && (s.subjectName.contains("Geo", ignoreCase = true) || s.subjectName.contains("Social", ignoreCase = true))) ||
                                    (sub == "History" && (s.subjectName.contains("Hist", ignoreCase = true) || s.subjectName.contains("Social", ignoreCase = true))) ||
                                    (sub.contains("Bio", ignoreCase = true) && s.subjectName.contains("Bio", ignoreCase = true)) ||
                                    (sub.contains("Econ", ignoreCase = true) && s.subjectName.contains("Econ", ignoreCase = true)) ||
                                    (sub == "Chemistry" && s.subjectName.contains("Chem", ignoreCase = true)) ||
                                    (sub == "Physics" && s.subjectName.contains("Phys", ignoreCase = true))
                        }
                        // STRICT ISOLATION: Only get marks for this exact examName!
                        val scoreForExam = row?.examScores?.get(examName)
                        if (scoreForExam != null && scoreForExam > 0.0) {
                            scores[sub] = scoreForExam
                            if (DynamicExaminationEngine.isDistinctionScore(scoreForExam, 100.0, data.gradeName, sub, row.distinctionThresholdPct)) {
                                distCount++
                            }
                        }
                    }
                    if (scores.isNotEmpty()) {
                        val totalVal = scores.values.sum()
                        val fallbackRank = if (t.classRank != null && t.totalStudentsInClass != null) "${t.classRank}/${t.totalStudentsInClass}" else if (t.classRank != null) "${t.classRank}" else "-"
                        val rStr = t.examRanks[examName] ?: fallbackRank
                        val dist = distCount
                        val displayTitle = examName.replace("Secondary ", "").replace("High School ", "").replace("G12 ", "").replace("G10 ", "")
                        cols.add(
                            MultiExamColData(
                                title = if (displayTitle.isNotBlank()) displayTitle else "Pilot Test ${idx + 1}",
                                subjectScores = scores,
                                totalStr = if (totalVal % 1.0 == 0.0) "${totalVal.toInt()}" else "$totalVal",
                                rankStr = rStr,
                                distinctionStr = "$dist"
                            )
                        )
                    }
                }
            } else {
                val scores = mutableMapOf<String, Double>()
                var distCount = 0
                subjects.forEach { sub ->
                    val row = t.subjectRows.find { s -> s.subjectName.equals(sub, ignoreCase = true) }
                    if (row != null && row.maxPossible > 0 && row.totalObtained > 0.0) {
                        scores[sub] = row.totalObtained
                        if (DynamicExaminationEngine.isDistinctionScore(row.totalObtained, row.maxPossible, data.gradeName, sub, row.distinctionThresholdPct)) {
                            distCount++
                        }
                    }
                }
                if (scores.isNotEmpty()) {
                    val totalVal = scores.values.sum()
                    val dist = distCount
                    val rStr = if (t.classRank != null && t.totalStudentsInClass != null) "${t.classRank}/${t.totalStudentsInClass}" else if (t.classRank != null) "${t.classRank}" else "-"
                    cols.add(
                        MultiExamColData(
                            title = t.categoryTitle.ifBlank { "Pilot Test" },
                            subjectScores = scores,
                            totalStr = if (totalVal % 1.0 == 0.0) "${totalVal.toInt()}" else "$totalVal",
                            rankStr = rStr,
                            distinctionStr = "$dist"
                        )
                    )
                }
            }
        }
        cols
    } else {
        emptyList()
    }

    if (completedCols.isNotEmpty()) {
        PrintMultiColumnAssessmentTable(
            sectionTitle = "Pilot Test",
            subjects = subjects,
            completedCols = completedCols,
            showAverageColumn = (completedCols.size >= 4),
            rankLabel = "Rank",
            showDistinctionRow = true,
            gradeName = data.gradeName
        )
    }
}

@Composable
private fun PrintCetTable(
    data: GeneratedReportCardData,
    isG6to9: Boolean = false,
    isG10to12: Boolean = false
) {
    val subjects = if (isG10to12) {
        SchoolPolicy.getDefaultSubjectNamesForGrade(data.gradeName, data.student.stream)
    } else if (isG6to9) {
        listOf("Myanmar", "English", "Mathematics", "Science", "Geography", "History")
    } else {
        listOf("Myanmar", "English", "Mathematics", "Science", "Social Studies")
    }

    val cetTables = data.dynamicExamTables.filter {
        it.categoryKey.uppercase().contains("CET") || it.categoryTitle.uppercase().contains("CET")
    }

    val completedCols = if (cetTables.isNotEmpty()) {
        val cols = mutableListOf<MultiExamColData>()
        cetTables.forEach { t ->
            if (t.discoveredExams.isNotEmpty()) {
                t.discoveredExams.forEachIndexed { idx, examName ->
                    val scores = mutableMapOf<String, Double>()
                    var distCount = 0
                    subjects.forEach { sub ->
                        val row = t.subjectRows.find { s ->
                            s.subjectName.equals(sub, ignoreCase = true) ||
                                    (sub == "Mathematics" && s.subjectName.equals("Math", ignoreCase = true)) ||
                                    (sub == "Social Studies" && (s.subjectName.contains("Social", ignoreCase = true) || s.subjectName.contains("Geo", ignoreCase = true))) ||
                                    (sub == "Geography" && (s.subjectName.contains("Geo", ignoreCase = true) || s.subjectName.contains("Social", ignoreCase = true))) ||
                                    (sub == "History" && (s.subjectName.contains("Hist", ignoreCase = true) || s.subjectName.contains("Social", ignoreCase = true))) ||
                                    (sub.contains("Bio", ignoreCase = true) && s.subjectName.contains("Bio", ignoreCase = true)) ||
                                    (sub.contains("Econ", ignoreCase = true) && s.subjectName.contains("Econ", ignoreCase = true)) ||
                                    (sub == "Chemistry" && s.subjectName.contains("Chem", ignoreCase = true)) ||
                                    (sub == "Physics" && s.subjectName.contains("Phys", ignoreCase = true))
                        }
                        val scoreForExam = row?.examScores?.get(examName)
                        if (scoreForExam != null && scoreForExam > 0.0) {
                            scores[sub] = scoreForExam
                            if (DynamicExaminationEngine.isDistinctionScore(scoreForExam, 100.0, data.gradeName, sub, row.distinctionThresholdPct)) {
                                distCount++
                            }
                        }
                    }
                    if (scores.isNotEmpty()) {
                        val totalVal = scores.values.sum()
                        val fallbackRank = if (t.classRank != null && t.totalStudentsInClass != null) "${t.classRank}/${t.totalStudentsInClass}" else if (t.classRank != null) "${t.classRank}" else "-"
                        val rStr = t.examRanks[examName] ?: fallbackRank
                        val dist = distCount
                        val displayTitle = examName.replace("Secondary ", "").replace("High School ", "").replace("G12 ", "").replace("G10 ", "")
                        cols.add(
                            MultiExamColData(
                                title = if (displayTitle.isNotBlank()) displayTitle else "CET ${idx + 1}",
                                subjectScores = scores,
                                totalStr = if (totalVal % 1.0 == 0.0) "${totalVal.toInt()}" else "$totalVal",
                                rankStr = rStr,
                                distinctionStr = "$dist"
                            )
                        )
                    }
                }
            } else {
                val scores = mutableMapOf<String, Double>()
                var distCount = 0
                subjects.forEach { sub ->
                    val row = t.subjectRows.find { s -> s.subjectName.equals(sub, ignoreCase = true) }
                    if (row != null && row.maxPossible > 0 && row.totalObtained > 0.0) {
                        scores[sub] = row.totalObtained
                        if (DynamicExaminationEngine.isDistinctionScore(row.totalObtained, row.maxPossible, data.gradeName, sub, row.distinctionThresholdPct)) {
                            distCount++
                        }
                    }
                }
                if (scores.isNotEmpty()) {
                    val totalVal = scores.values.sum()
                    val dist = distCount
                    val rStr = if (t.classRank != null && t.totalStudentsInClass != null) "${t.classRank}/${t.totalStudentsInClass}" else if (t.classRank != null) "${t.classRank}" else "-"
                    cols.add(
                        MultiExamColData(
                            title = t.categoryTitle.ifBlank { "CET" },
                            subjectScores = scores,
                            totalStr = if (totalVal % 1.0 == 0.0) "${totalVal.toInt()}" else "$totalVal",
                            rankStr = rStr,
                            distinctionStr = "$dist"
                        )
                    )
                }
            }
        }
        cols
    } else {
        emptyList()
    }

    if (completedCols.isNotEmpty()) {
        PrintMultiColumnAssessmentTable(
            sectionTitle = "CET",
            subjects = subjects,
            completedCols = completedCols,
            showAverageColumn = (completedCols.size >= 4),
            rankLabel = "Rank",
            showDistinctionRow = true,
            gradeName = data.gradeName
        )
    }
}

@Composable
private fun PrintGrade5EnglishInternationalTable(data: GeneratedReportCardData) {
    val customTable = data.dynamicExamTables.find {
        it.categoryKey.uppercase().contains("CUSTOM") || it.categoryTitle.uppercase().contains("CUSTOM") || it.categoryTitle.uppercase().contains("INTERNATIONAL")
    }

    val customExams = if (customTable != null && customTable.subjectRows.isNotEmpty()) {
        customTable.subjectRows.filter { it.totalObtained > 0.0 }.mapIndexed { idx, s ->
            CustomExamColData(
                seq = "${idx + 1}",
                mark = if (s.totalObtained % 1.0 == 0.0) "${s.totalObtained.toInt()}" else "${s.totalObtained}",
                rank = if (customTable.classRank != null) "${customTable.classRank}/${customTable.totalStudentsInClass ?: 35}" else "${idx + 1}/35"
            )
        }
    } else {
        emptyList()
    }

    if (customExams.isNotEmpty()) {
        PrintEnglishInternationalTable(customExams = customExams)
    }
}

@Composable
private fun PrintMonthlyMultiColumnTable(
    data: GeneratedReportCardData,
    subjects: List<String>
) {
    val t = data.dynamicExamTables.find { it.categoryKey == "MONTHLY_TESTS" } ?: return
    if (t.discoveredExams.isEmpty()) return

    val completedCols = mutableListOf<MultiExamColData>()
    t.discoveredExams.forEachIndexed { idx, examName ->
        val scores = mutableMapOf<String, Double>()
        var distCount = 0
        subjects.forEach { sub ->
            val row = t.subjectRows.find { s ->
                s.subjectName.equals(sub, ignoreCase = true) ||
                    (sub == "Mathematics" && s.subjectName.equals("Math", ignoreCase = true)) ||
                    (sub == "English (Phonics)" && s.subjectName.contains("Phonics", ignoreCase = true)) ||
                    (sub == "English (Language)" && s.subjectName.contains("Language", ignoreCase = true)) ||
                    (sub == "PE (Additional)" && (s.subjectName.equals("PE", ignoreCase = true) || s.subjectName.contains("Physical", ignoreCase = true))) ||
                    (sub == "Music (Additional)" && s.subjectName.contains("Music", ignoreCase = true)) ||
                    (sub == "Social Studies" && (s.subjectName.contains("Social", ignoreCase = true) || s.subjectName.contains("Geo", ignoreCase = true))) ||
                    (sub == "Geography" && (s.subjectName.contains("Geo", ignoreCase = true) || s.subjectName.contains("Social", ignoreCase = true))) ||
                    (sub == "History" && (s.subjectName.contains("Hist", ignoreCase = true) || s.subjectName.contains("Social", ignoreCase = true))) ||
                    (sub.contains("Bio", ignoreCase = true) && s.subjectName.contains("Bio", ignoreCase = true)) ||
                    (sub.contains("Econ", ignoreCase = true) && s.subjectName.contains("Econ", ignoreCase = true)) ||
                    (sub == "Chemistry" && s.subjectName.contains("Chem", ignoreCase = true)) ||
                    (sub == "Physics" && s.subjectName.contains("Phys", ignoreCase = true))
            }
            val scoreForExam = row?.examScores?.get(examName)
            if (scoreForExam != null && scoreForExam > 0.0) {
                scores[sub] = scoreForExam
                if (DynamicExaminationEngine.isDistinctionScore(scoreForExam, 100.0, data.gradeName, sub, row.distinctionThresholdPct)) {
                    distCount++
                }
            }
        }
        if (scores.isNotEmpty()) {
            val totalVal = scores.values.sum()
            val fallbackRank = if (t.classRank != null && t.totalStudentsInClass != null) "${t.classRank}/${t.totalStudentsInClass}" else if (t.classRank != null) "${t.classRank}" else "-"
            val rStr = t.examRanks[examName] ?: fallbackRank
            val cleanTitle = examName
                .replace(Regex("(?i)\\b(Monthly\\s+Tests?|Monthly\\s+Assessment|Assessment|Monthly)\\b"), "")
                .trim()
                .ifBlank { examName.ifBlank { "Month ${idx + 1}" } }
            completedCols.add(
                MultiExamColData(
                    title = cleanTitle,
                    subjectScores = scores,
                    totalStr = if (totalVal % 1.0 == 0.0) "${totalVal.toInt()}" else "$totalVal",
                    rankStr = rStr,
                    distinctionStr = "$distCount"
                )
            )
        }
    }

    if (completedCols.isNotEmpty()) {
        PrintMultiColumnAssessmentTable(
            sectionTitle = "Monthly Assessment",
            subjects = subjects,
            completedCols = completedCols,
            showAverageColumn = (completedCols.size >= 4),
            rankLabel = "Rank",
            showDistinctionRow = true,
            gradeName = data.gradeName
        )
    }
}

@Composable
private fun PrintMultiColumnAssessmentTable(
    sectionTitle: String,
    subjects: List<String>,
    completedCols: List<MultiExamColData>,
    showAverageColumn: Boolean = false,
    rankLabel: String = "Rank",
    showDistinctionRow: Boolean = true,
    gradeName: String = ""
) {
    if (completedCols.isEmpty()) return

    val subjectWeight = if (completedCols.size > 8) 2.0f else 1.5f
    val fontSizeSmall = if (completedCols.size > 8) 8.sp else 10.sp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color(0xFF9CA3AF), RoundedCornerShape(3.dp))
            .clip(RoundedCornerShape(3.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SoftTintSurfaceColor)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = sectionTitle,
                fontWeight = FontWeight.Bold,
                fontSize = 10.5.sp,
                color = PrimaryPrintHeaderColor
            )
        }

        HorizontalDivider(color = PrimaryPrintHeaderColor, thickness = 1.dp)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ZebraRowColor)
                .padding(horizontal = 4.dp, vertical = 3.5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Subject",
                fontWeight = FontWeight.Bold,
                fontSize = fontSizeSmall,
                color = PrimaryPrintHeaderColor,
                modifier = Modifier.weight(subjectWeight)
            )
            completedCols.forEach { col ->
                Text(
                    text = col.title,
                    fontWeight = FontWeight.Bold,
                    fontSize = fontSizeSmall,
                    color = PrimaryPrintHeaderColor,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
            }
            if (showAverageColumn) {
                Text(
                    text = "Average",
                    fontWeight = FontWeight.Bold,
                    fontSize = fontSizeSmall,
                    color = PrimaryPrintHeaderColor,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
            }
        }

        HorizontalDivider(color = Color(0xFF9CA3AF))

        subjects.forEachIndexed { idx, subName ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (idx % 2 == 1) Color(0xFFF9FAFB) else Color.White)
                    .padding(horizontal = 4.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = subName,
                    fontSize = fontSizeSmall,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF111827),
                    modifier = Modifier.weight(subjectWeight)
                )

                var sumScore = 0.0
                var validCount = 0
                completedCols.forEach { col ->
                    val sc = col.subjectScores[subName] ?: 0.0
                    sumScore += sc
                    validCount++
                    val scStr = if (sc % 1.0 == 0.0) "${sc.toInt()}" else "$sc"
                    Text(
                        text = scStr,
                        fontSize = fontSizeSmall,
                        fontWeight = FontWeight.Normal,
                        color = Color(0xFF111827),
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center
                    )
                }

                if (showAverageColumn) {
                    val avgVal = if (validCount > 0) sumScore / validCount else 0.0
                    val avgStr = if (avgVal % 1.0 == 0.0) "${avgVal.toInt()}" else String.format("%.1f", avgVal)
                    Text(
                        text = avgStr,
                        fontSize = fontSizeSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF111827),
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center
                    )
                }
            }

            HorizontalDivider(color = Color(0xFFE5E7EB))
        }

        HorizontalDivider(color = Color(0xFF9CA3AF))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFFF3F4F6))
                .padding(horizontal = 4.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Total",
                fontSize = fontSizeSmall,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF111827),
                modifier = Modifier.weight(subjectWeight)
            )

            var sumTotal = 0.0
            completedCols.forEach { col ->
                Text(
                    text = col.totalStr,
                    fontSize = fontSizeSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF111827),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
                sumTotal += (col.totalStr.toDoubleOrNull() ?: 0.0)
            }

            if (showAverageColumn) {
                val avgTotalVal = if (completedCols.isNotEmpty()) sumTotal / completedCols.size else 0.0
                val avgTotalStr = if (avgTotalVal % 1.0 == 0.0) "${avgTotalVal.toInt()}" else String.format("%.1f", avgTotalVal)
                Text(
                    text = avgTotalStr,
                    fontSize = fontSizeSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF111827),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
            }
        }

        HorizontalDivider(color = Color(0xFFE5E7EB))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFFF3F4F6))
                .padding(horizontal = 4.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = rankLabel,
                fontSize = fontSizeSmall,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF111827),
                modifier = Modifier.weight(subjectWeight)
            )

            completedCols.forEach { col ->
                Text(
                    text = col.rankStr,
                    fontSize = fontSizeSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF111827),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
            }

            if (showAverageColumn) {
                val avgRankStr = completedCols.lastOrNull()?.rankStr ?: "-"
                Text(
                    text = avgRankStr,
                    fontSize = fontSizeSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF111827),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
            }
        }

        if (showDistinctionRow) {
            HorizontalDivider(color = Color(0xFFE5E7EB))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFF3F4F6))
                    .padding(horizontal = 4.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Distinction",
                    fontSize = fontSizeSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF111827),
                    modifier = Modifier.weight(subjectWeight)
                )

                completedCols.forEach { col ->
                    Text(
                        text = col.distinctionStr,
                        fontSize = fontSizeSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF111827),
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center
                    )
                }

                if (showAverageColumn) {
                    var avgDistCount = 0
                    subjects.forEach { subName ->
                        var subSum = 0.0
                        completedCols.forEach { col -> subSum += (col.subjectScores[subName] ?: 0.0) }
                        val subAvg = if (completedCols.isNotEmpty()) subSum / completedCols.size else 0.0
                        if (DynamicExaminationEngine.isDistinctionScore(subAvg, 100.0, gradeName, subName)) avgDistCount++
                    }

                    Text(
                        text = "$avgDistCount",
                        fontSize = fontSizeSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF111827),
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun PrintEnglishInternationalTable(
    customExams: List<CustomExamColData>
) {
    if (customExams.isEmpty()) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color(0xFF9CA3AF), RoundedCornerShape(3.dp))
            .clip(RoundedCornerShape(3.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SoftTintSurfaceColor)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "English (International)",
                fontWeight = FontWeight.Bold,
                fontSize = 10.5.sp,
                color = PrimaryPrintHeaderColor
            )
        }

        HorizontalDivider(color = PrimaryPrintHeaderColor, thickness = 1.dp)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ZebraRowColor)
                .padding(horizontal = 8.dp, vertical = 3.5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "English (Intl)",
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
                color = PrimaryPrintHeaderColor,
                modifier = Modifier.weight(1.5f)
            )
            customExams.forEach { col ->
                Text(
                    text = col.seq,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    color = PrimaryPrintHeaderColor,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
            }
        }

        HorizontalDivider(color = Color(0xFF9CA3AF))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.White)
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Marks",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF111827),
                modifier = Modifier.weight(1.5f)
            )
            customExams.forEach { col ->
                Text(
                    text = col.mark,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF111827),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
            }
        }

        HorizontalDivider(color = Color(0xFFE5E7EB))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.White)
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Rank",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF111827),
                modifier = Modifier.weight(1.5f)
            )
            customExams.forEach { col ->
                Text(
                    text = col.rank,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF111827),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
