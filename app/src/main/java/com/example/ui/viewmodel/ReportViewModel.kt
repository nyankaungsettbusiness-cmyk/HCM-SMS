package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.entity.GradeEntity
import com.example.data.local.entity.PdfExportHistoryEntity
import com.example.data.local.entity.PrintHistoryEntity
import com.example.data.local.entity.ReportGenerationHistoryEntity
import com.example.data.local.entity.StudentEntity
import com.example.data.report.GeneratedReportCardData
import com.example.data.repository.ReportRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ArchivedReportRecord(
    val studentId: Long,
    val selectedMonth: String,
    val academicYear: String,
    val reportData: GeneratedReportCardData,
    val generatedAtTimestamp: Long = System.currentTimeMillis()
)

private data class QuadReportRequest(
    val student: StudentEntity?,
    val month: String,
    val year: String,
    val options: com.example.data.report.ReportGenerationOptions
)

class ReportViewModel(private val repository: ReportRepository) : ViewModel() {

    init {
        viewModelScope.launch {
            try {
                repository.ensureG4Student()
                val activeYear = repository.getActiveAcademicYear()
                if (!activeYear.isNullOrBlank()) {
                    academicYear.value = activeYear
                }
            } catch (_: Exception) {}
        }
    }

    val selectedGradeFilter = MutableStateFlow("All")
    private val defaultCurrentMonthName: String = when (java.util.Calendar.getInstance().get(java.util.Calendar.MONTH)) {
        java.util.Calendar.JANUARY -> "January"
        java.util.Calendar.FEBRUARY -> "February"
        java.util.Calendar.MARCH -> "March"
        java.util.Calendar.APRIL -> "April"
        java.util.Calendar.MAY -> "May"
        java.util.Calendar.JUNE -> "June"
        java.util.Calendar.JULY -> "July"
        java.util.Calendar.AUGUST -> "August"
        java.util.Calendar.SEPTEMBER -> "September"
        java.util.Calendar.OCTOBER -> "October"
        java.util.Calendar.NOVEMBER -> "November"
        java.util.Calendar.DECEMBER -> "December"
        else -> "July"
    }
    val selectedMonth = MutableStateFlow(defaultCurrentMonthName)
    val academicYear = MutableStateFlow("2026-2027")

    val students: StateFlow<List<StudentEntity>> = combine(
        repository.allStudents,
        repository.allAcademicHistories,
        academicYear
    ) { all, histories, currentYear ->
        val historiesByStudent = histories.groupBy { it.studentId }

        val projected = all.map { student ->
            val studentHistories = historiesByStudent[student.id] ?: emptyList()
            val yearHistory = studentHistories.firstOrNull { it.academicYear.equals(currentYear, ignoreCase = true) }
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
        val deduped = com.example.data.repository.StudentRepository.deduplicateCanonicalStudents(projected)
        com.example.data.repository.StudentRepository.applyAutoRollNumbers(deduped)
            .sortedWith(compareBy<StudentEntity>({ it.rollNumber }, { it.name.trim().lowercase() }, { it.id }))
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val grades: StateFlow<List<GradeEntity>> = repository.allGrades.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val generationHistory: StateFlow<List<ReportGenerationHistoryEntity>> = repository.generationHistory.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val selectedStudent = MutableStateFlow<StudentEntity?>(null)

    private val _visibilityTrigger = MutableStateFlow(0)
    val visibilityTrigger: StateFlow<Int> = _visibilityTrigger.asStateFlow()

    private val _reportOptions = MutableStateFlow(com.example.data.report.ReportGenerationOptions())

    fun syncOptionsFromPrefs(context: android.content.Context) {
        _reportOptions.value = com.example.data.report.ReportAssessmentVisibilityManager.loadReportOptions(context)
        _visibilityTrigger.value += 1
    }

    fun refreshVisibility(context: android.content.Context? = null) {
        if (context != null) {
            _reportOptions.value = com.example.data.report.ReportAssessmentVisibilityManager.loadReportOptions(context)
        }
        _visibilityTrigger.value += 1
    }

    // Map of archived report records keyed by "${studentId}_${month}_${academicYear}"
    private val _archivedReportsMap = MutableStateFlow<Map<String, ArchivedReportRecord>>(emptyMap())
    val archivedReportsMap: StateFlow<Map<String, ArchivedReportRecord>> = _archivedReportsMap.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val liveSourceData: StateFlow<GeneratedReportCardData?> = combine(
        selectedStudent,
        selectedMonth,
        academicYear,
        _reportOptions
    ) { student, month, year, options ->
        QuadReportRequest(student, month, year, options)
    }.flatMapLatest { req ->
        val student = req.student
        if (student == null) {
            flowOf(null)
        } else {
            repository.generateReportCard(
                studentId = student.id,
                selectedMonth = req.month,
                academicYear = req.year,
                options = req.options
            )
        }
    }.catch { e ->
        e.printStackTrace()
        emit(null)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = null
    )

    // Archived / Saved Report Data for current selection
    val archivedReportData: StateFlow<GeneratedReportCardData?> = combine(
        selectedStudent,
        selectedMonth,
        academicYear,
        _archivedReportsMap
    ) { student, month, year, map ->
        if (student == null) null
        else {
            val key = "${student.id}_${month}_${year}"
            map[key]?.reportData
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = null
    )

    // Detect if live source data differs from the archived snapshot
    val hasSourceDataChanged: StateFlow<Boolean> = combine(
        archivedReportData,
        liveSourceData
    ) { archived, live ->
        if (archived == null || live == null) false
        else {
            // Compare archived snapshot with live source data
            archived != live
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = false
    )

    fun selectStudent(student: StudentEntity?) {
        selectedStudent.value = student
    }

    fun setSelectedGradeFilter(grade: String) {
        selectedGradeFilter.value = grade
    }

    fun setSelectedMonth(month: String) {
        selectedMonth.value = month
    }

    fun setAcademicYear(year: String) {
        academicYear.value = year
    }

    /**
     * Explicitly generates the report card for the selected student & period.
     * Takes the current live source data snapshot and stores it as the archived report.
     */
    fun generateReport(dataToSave: GeneratedReportCardData? = null) {
        val student = selectedStudent.value ?: return
        val month = selectedMonth.value
        val year = academicYear.value
        val data = dataToSave ?: liveSourceData.value ?: return

        val key = "${student.id}_${month}_${year}"
        val record = ArchivedReportRecord(
            studentId = student.id,
            selectedMonth = month,
            academicYear = year,
            reportData = data,
            generatedAtTimestamp = System.currentTimeMillis()
        )

        _archivedReportsMap.value = _archivedReportsMap.value + (key to record)
        logReportGeneration(data, isRegenerate = false)
    }

    /**
     * Regenerates the report card upon teacher confirmation when source data changes.
     * Overwrites the archived report snapshot with the latest live source data.
     */
    fun regenerateReport(dataToSave: GeneratedReportCardData? = null) {
        val student = selectedStudent.value ?: return
        val month = selectedMonth.value
        val year = academicYear.value
        val data = dataToSave ?: liveSourceData.value ?: return

        val key = "${student.id}_${month}_${year}"
        val record = ArchivedReportRecord(
            studentId = student.id,
            selectedMonth = month,
            academicYear = year,
            reportData = data,
            generatedAtTimestamp = System.currentTimeMillis()
        )

        _archivedReportsMap.value = _archivedReportsMap.value + (key to record)
        logReportGeneration(data, isRegenerate = true)
    }

    private fun logReportGeneration(data: GeneratedReportCardData, isRegenerate: Boolean) {
        viewModelScope.launch {
            val log = ReportGenerationHistoryEntity(
                studentId = data.student.id,
                studentName = data.student.name,
                studentCode = data.student.studentCode,
                gradeName = data.gradeName,
                className = data.className,
                templateType = data.ruleResult.selectedTemplate.name,
                reportType = if (isRegenerate) "REGENERATION" else "INITIAL_GENERATION",
                assessmentPeriodName = data.selectedMonth,
                academicYear = data.academicYear,
                generatedBy = "Class Teacher",
                generatedAtTimestamp = System.currentTimeMillis(),
                status = "SUCCESS"
            )
            repository.saveGenerationLog(log)
        }
    }

    fun logPdfExport(data: GeneratedReportCardData) {
        viewModelScope.launch {
            val exportLog = PdfExportHistoryEntity(
                studentId = data.student.id,
                studentName = data.student.name,
                gradeName = data.gradeName,
                className = data.className,
                academicYear = data.academicYear,
                reportType = data.ruleResult.selectedTemplate.displayName,
                assessmentPeriodName = data.selectedMonth,
                fileName = com.example.ui.screens.reports.ReportCardGenerator.buildReportPdfFileName(data),
                fileSizeBytes = 245000L,
                exportedBy = "Class Teacher",
                exportedAtTimestamp = System.currentTimeMillis()
            )
            repository.saveGenerationLog(
                ReportGenerationHistoryEntity(
                    studentId = data.student.id,
                    studentName = data.student.name,
                    studentCode = data.student.studentCode,
                    gradeName = data.gradeName,
                    className = data.className,
                    templateType = data.ruleResult.selectedTemplate.name,
                    reportType = "PDF_EXPORT",
                    assessmentPeriodName = data.selectedMonth,
                    academicYear = data.academicYear,
                    generatedBy = "Class Teacher",
                    generatedAtTimestamp = System.currentTimeMillis(),
                    status = "SUCCESS"
                )
            )
        }
    }

    // AI Comment State for Teacher Review
    private val _isGeneratingAiComment = MutableStateFlow(false)
    val isGeneratingAiComment: StateFlow<Boolean> = _isGeneratingAiComment.asStateFlow()

    private val _aiReportCommentResult = MutableStateFlow<Pair<com.example.data.ai.StudentReportFacts, com.example.data.ai.ReportCardAiResult>?>(null)
    val aiReportCommentResult: StateFlow<Pair<com.example.data.ai.StudentReportFacts, com.example.data.ai.ReportCardAiResult>?> = _aiReportCommentResult.asStateFlow()

    private val _aiErrorMessage = MutableStateFlow<String?>(null)
    val aiErrorMessage: StateFlow<String?> = _aiErrorMessage.asStateFlow()

    private val reportCardAiEngine = com.example.data.ai.ReportCardAiEngine()

    fun dismissAiReviewDialog() {
        _aiReportCommentResult.value = null
    }

    fun clearAiErrorMessage() {
        _aiErrorMessage.value = null
    }

    /**
     * Generates a grounded AI comment draft for the currently selected student, period, and academic year.
     */
    fun generateAiCommentForSelectedStudent(language: String = "MYANMAR") {
        val student = selectedStudent.value ?: return
        val period = selectedMonth.value
        val year = academicYear.value

        viewModelScope.launch {
            _isGeneratingAiComment.value = true
            _aiErrorMessage.value = null
            try {
                val aggregator = repository.getStudentFactsAggregator()
                val facts = aggregator.aggregateFacts(
                    studentId = student.id,
                    periodName = period,
                    academicYear = year
                )

                if (facts == null) {
                    _aiErrorMessage.value = "Unable to retrieve academic or holistic facts for ${student.name}."
                    _isGeneratingAiComment.value = false
                    return@launch
                }

                val aiResult = reportCardAiEngine.generateReportComment(
                    facts = facts,
                    preferredLanguage = language
                )

                _aiReportCommentResult.value = Pair(facts, aiResult)
            } catch (e: Exception) {
                e.printStackTrace()
                _aiErrorMessage.value = "AI comment generation error: ${e.localizedMessage ?: "Unknown error"}"
            } finally {
                _isGeneratingAiComment.value = false
            }
        }
    }

    /**
     * Teacher explicit confirmation: Saves the teacher comment & parent suggestion to the database
     * and immediately updates the report card.
     */
    fun applyAiCommentToReportCard(
        teacherComment: String,
        parentSuggestion: String
    ) {
        val student = selectedStudent.value ?: return
        val period = selectedMonth.value
        val year = academicYear.value

        viewModelScope.launch {
            try {
                val existingComment = repository.getExistingTeacherComment(student.id, period, year)
                val commentEntity = existingComment?.copy(
                    areasForImprovement = parentSuggestion,
                    generalComment = teacherComment,
                    futureRecommendation = parentSuggestion,
                    updatedBy = "Teacher (AI Assisted)",
                    updatedAt = System.currentTimeMillis(),
                    isDirty = true
                ) ?: com.example.data.local.entity.TeacherCommentEntity(
                    studentId = student.id,
                    assessmentPeriod = period,
                    academicYear = year,
                    grade = student.gradeName,
                    className = student.className,
                    positiveComments = "",
                    areasForImprovement = parentSuggestion,
                    generalComment = teacherComment,
                    futureRecommendation = parentSuggestion,
                    updatedBy = "Teacher (AI Assisted)",
                    updatedAt = System.currentTimeMillis(),
                    uuid = java.util.UUID.randomUUID().toString(),
                    isDirty = true
                )

                repository.saveTeacherComment(commentEntity)
                _aiReportCommentResult.value = null
                refreshVisibility()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun logPrint(data: GeneratedReportCardData) {
        viewModelScope.launch {
            repository.saveGenerationLog(
                ReportGenerationHistoryEntity(
                    studentId = data.student.id,
                    studentName = data.student.name,
                    studentCode = data.student.studentCode,
                    gradeName = data.gradeName,
                    className = data.className,
                    templateType = data.ruleResult.selectedTemplate.name,
                    reportType = "PRINT_JOB",
                    assessmentPeriodName = data.selectedMonth,
                    academicYear = data.academicYear,
                    generatedBy = "Class Teacher",
                    generatedAtTimestamp = System.currentTimeMillis(),
                    status = "SUCCESS"
                )
            )
        }
    }
}

class ReportViewModelFactory(private val repository: ReportRepository) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ReportViewModel::class.java)) {
            return ReportViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
