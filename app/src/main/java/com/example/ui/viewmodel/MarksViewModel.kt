package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.entity.*
import com.example.data.repository.AssessmentRepository
import com.example.data.repository.MarksRepository
import com.example.data.repository.StudentRepository
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

import com.example.data.policy.SchoolPolicy

enum class MarkFilterStatus(val displayName: String) {
    ALL("All Students"),
    PASSED("Passed"),
    FAILED("Failed"),
    DISTINCTION("Distinction"),
    PENDING("Pending / Unmarked")
}

enum class MarkSortOption(val displayName: String) {
    ROLL_ASC("Roll No (Ascending)"),
    ROLL_DESC("Roll No (Descending)"),
    NAME_ASC("Student Name (A-Z)"),
    MARKS_DESC("Marks (Highest First)"),
    MARKS_ASC("Marks (Lowest First)")
}

data class QuestionAnalysisStat(
    val qNo: String,
    val title: String,
    val maxMark: Double,
    val averageScore: Double,
    val percentage: Double,
    val evaluatedStudentCount: Int
)

data class AssessmentQuestionAnalytics(
    val questions: List<QuestionAnalysisStat>,
    val weakestQuestion: QuestionAnalysisStat?,
    val strongestQuestion: QuestionAnalysisStat?,
    val totalEvaluatedStudents: Int
)

data class EditableMarkRow(
    val studentId: Long,
    val studentCode: String,
    val studentName: String,
    val rollNo: Int,
    val maxMarks: Int,
    val obtainedText: String, // String for live input editing
    val obtainedMarks: Double?,
    val passMark: Int,
    val distinctionMark: Int,
    val isPassed: Boolean,
    val isDistinction: Boolean,
    val remarks: String,
    val errorMessage: String? = null,
    val questionMarksJson: String? = null,
    val questionMarks: Map<String, Double> = emptyMap(),
    val existingId: Long = 0L,
    val uuid: String = "",
    val isDraft: Boolean = false,
    val isDirty: Boolean = false,
    val studentStream: String = ""
)

private data class MarkEditKey(
    val assessmentId: Long,
    val subjectName: String,
    val studentId: Long
)

private data class DraftMarkEdit(
    val obtainedText: String,
    val obtainedMarks: Double?,
    val passMark: Int,
    val distinctionMark: Int,
    val isPassed: Boolean,
    val isDistinction: Boolean,
    val remarks: String,
    val errorMessage: String? = null,
    val questionMarksJson: String? = null,
    val questionMarks: Map<String, Double> = emptyMap()
)

class MarksViewModel(
    private val marksRepository: MarksRepository,
    private val studentRepository: StudentRepository,
    private val assessmentRepository: AssessmentRepository,
    private val academicYearRepository: com.example.data.repository.AcademicYearRepository? = null
) : ViewModel() {

    val academicYear = MutableStateFlow("2026-2027")

    init {
        viewModelScope.launch {
            val activeYear = academicYearRepository?.getActiveAcademicYear()?.firstOrNull()?.yearCode
            if (!activeYear.isNullOrBlank()) {
                academicYear.value = activeYear
            }
        }
    }

    val selectedGrade = MutableStateFlow("G5")
    val selectedStream = MutableStateFlow("ALL STREAMS")
    val selectedClass = MutableStateFlow("All Classes")
    val selectedAssessment = MutableStateFlow<AssessmentEntity?>(null)
    val selectedSubject = MutableStateFlow("Mathematics")

    val searchQuery = MutableStateFlow("")
    val filterStatus = MutableStateFlow(MarkFilterStatus.ALL)
    val sortOption = MutableStateFlow(MarkSortOption.ROLL_ASC)

    private val _isSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    private val draftEdits = MutableStateFlow<Map<MarkEditKey, DraftMarkEdit>>(emptyMap())

    // Dual Mode: Total Mark Mode (default false for simple backdated entry) vs Question Breakdown Mode
    val isQuestionBreakdownMode = MutableStateFlow(false)
    fun setQuestionBreakdownMode(enabled: Boolean) {
        isQuestionBreakdownMode.value = enabled
    }

    private val academicHistories: Flow<List<StudentAcademicHistoryEntity>> = academicYearRepository?.getAllStudentAcademicHistories()
        ?: flowOf(emptyList())

    // Dynamic subjects based on School Policy for selected grade and stream
    val availableSubjectsForGrade: StateFlow<List<String>> = combine(
        marksRepository.getAllSubjects(),
        selectedGrade,
        selectedStream
    ) { subjects, grade, stream ->
        SchoolPolicy.getSubjectNamesForGrade(subjects, grade, stream)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // All available assessments for selected grade and academic year
    val availableAssessments: StateFlow<List<AssessmentEntity>> = combine(
        selectedGrade,
        academicYear
    ) { grade, year ->
        Pair(grade, year)
    }.flatMapLatest { (grade, year) ->
        assessmentRepository.getAssessmentsByGrade(grade, year)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val currentBlueprint: StateFlow<ExamQuestionBlueprintEntity?> = combine(
        selectedGrade,
        selectedSubject
    ) { grade, subject ->
        Pair(grade, subject)
    }.flatMapLatest { (grade, subject) ->
        marksRepository.getQuestionBlueprintFlow(grade, subject)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private data class MarkStudentFilter(
        val grade: String,
        val className: String,
        val stream: String,
        val year: String
    )

    private val markStudentFilterFlow = combine(
        selectedGrade,
        selectedClass,
        selectedStream,
        academicYear
    ) { grade, className, stream, year ->
        MarkStudentFilter(grade, className, stream, year)
    }

    // All students for selected grade/class/stream and academic year
    val classStudents: StateFlow<List<StudentEntity>> = combine(
        studentRepository.allStudents,
        academicHistories,
        markStudentFilterFlow
    ) { students, histories, filter ->
        val historiesByStudent = histories.groupBy { it.studentId }

        val projected = students.mapNotNull { student ->
            val studentHistories = historiesByStudent[student.id] ?: emptyList()
            val yearHistory = studentHistories.firstOrNull { it.academicYear.equals(filter.year, ignoreCase = true) }

            if (yearHistory != null) {
                student.copy(
                    gradeName = yearHistory.gradeName,
                    className = yearHistory.className,
                    rollNumber = if (yearHistory.rollNumber > 0) yearHistory.rollNumber else student.rollNumber,
                    status = yearHistory.status
                )
            } else if (studentHistories.isEmpty()) {
                student
            } else {
                val activeCode = academicYearRepository?.getActiveAcademicYear()?.firstOrNull()?.yearCode ?: "2026-2027"
                if (filter.year.equals(activeCode, ignoreCase = true)) {
                    student
                } else {
                    null
                }
            }
        }
        com.example.data.repository.StudentRepository.applyAutoRollNumbers(projected).filter { student ->
            val stGrade = student.gradeName.trim()
            val selGrade = filter.grade.trim()
            val matchesGrade = stGrade.equals(selGrade, ignoreCase = true) ||
                (selGrade.equals("KG", ignoreCase = true) && (stGrade.equals("KG", ignoreCase = true) || stGrade.contains("Kindergarten", ignoreCase = true)))

            val normalizedFilterClass = filter.className.removePrefix("Class ").removePrefix("class ").trim()
            val matchesClass = normalizedFilterClass.equals("All Classes", ignoreCase = true) ||
                normalizedFilterClass.equals("All", ignoreCase = true) ||
                normalizedFilterClass.isBlank() ||
                student.className.trim().equals(normalizedFilterClass, ignoreCase = true) ||
                (normalizedFilterClass.equals("A", ignoreCase = true) && (student.className.isBlank() || student.className.equals("None", ignoreCase = true) || student.className.trim() == "-"))

            val matchesStream = if (SchoolPolicy.isHighSchool(filter.grade)) {
                val stStream = student.stream.trim().uppercase()
                val selStream = filter.stream.trim().uppercase()
                if (selStream.isBlank() || selStream == "ALL" || selStream.contains("ALL STREAM")) {
                    true
                } else if (stStream.isBlank()) {
                    true
                } else if (selStream.contains("1")) {
                    stStream.contains("1") || stStream.contains("BIO")
                } else if (selStream.contains("2")) {
                    stStream.contains("2") || stStream.contains("ECON")
                } else {
                    stStream == selStream
                }
            } else true

            matchesGrade && matchesClass && matchesStream
        }.sortedBy { it.rollNumber }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Currently loaded marks from DB
    private val dbMarks: StateFlow<List<StudentMarkEntity>> = combine(
        selectedAssessment,
        selectedSubject
    ) { assessment, subject ->
        if (assessment != null && subject.isNotBlank()) {
            marksRepository.getMarksForAssessmentAndSubject(assessment.id, subject)
        } else {
            flowOf(emptyList())
        }
    }.flatMapLatest { it }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Current Assessment Lock Status
    val lockStatus: StateFlow<AssessmentLockStatusEntity?> = selectedAssessment
        .flatMapLatest { assessment ->
            if (assessment != null) {
                marksRepository.getLockStatus(assessment.id)
            } else {
                flowOf(null)
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val isLocked: StateFlow<Boolean> = lockStatus.map { it?.isLocked == true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    // Reactive editable rows combining DB state with unsaved draft edits so sync/Flow updates never wipe typed marks
    val editableMarkRows: StateFlow<List<EditableMarkRow>> = combine(
        classStudents,
        dbMarks,
        selectedAssessment,
        selectedSubject,
        draftEdits
    ) { students, marks, assessment, subject, drafts ->
        val level = getEducationLevel(selectedGrade.value)
        val passMark = marksRepository.getPassMarkForSubject(level, subject)
        val distinctionMark = marksRepository.getDistinctionMarkForSubject(level, subject)
        val maxMark = assessment?.maxMarks ?: 100
        val asmId = assessment?.id ?: 0L
        val normSubject = subject.trim()

        val markMap = marks.associateBy { it.studentId }
        val marksByCode = marks.filter { it.studentCode.isNotBlank() }
            .associateBy { it.studentCode.trim().uppercase() }

        students.map { student ->
            val existing = markMap[student.id]
                ?: if (student.studentCode.isNotBlank()) marksByCode[student.studentCode.trim().uppercase()] else null
            val draft = drafts[MarkEditKey(asmId, normSubject, student.id)]

            if (draft != null) {
                EditableMarkRow(
                    studentId = student.id,
                    studentCode = student.studentCode,
                    studentName = student.name,
                    rollNo = student.rollNumber,
                    maxMarks = maxMark,
                    obtainedText = draft.obtainedText,
                    obtainedMarks = draft.obtainedMarks,
                    passMark = passMark,
                    distinctionMark = distinctionMark,
                    isPassed = draft.obtainedMarks != null && draft.obtainedMarks >= passMark,
                    isDistinction = draft.obtainedMarks != null && draft.obtainedMarks >= distinctionMark,
                    remarks = draft.remarks,
                    errorMessage = draft.errorMessage,
                    questionMarksJson = draft.questionMarksJson,
                    questionMarks = draft.questionMarks,
                    existingId = existing?.id ?: 0L,
                    uuid = existing?.uuid ?: "",
                    isDraft = true,
                    isDirty = existing?.isDirty ?: false,
                    studentStream = student.stream
                )
            } else {
                val obtainedVal = existing?.obtainedMarks
                val textVal = obtainedVal?.let {
                    if (it % 1.0 == 0.0) it.toInt().toString() else it.toString()
                } ?: ""

                val qJson = existing?.questionMarksJson
                val qMarksMap = com.example.data.policy.ExamQuestionBlueprintHelper.parseQuestionMarks(qJson)

                EditableMarkRow(
                    studentId = student.id,
                    studentCode = student.studentCode,
                    studentName = student.name,
                    rollNo = student.rollNumber,
                    maxMarks = maxMark,
                    obtainedText = textVal,
                    obtainedMarks = obtainedVal,
                    passMark = passMark,
                    distinctionMark = distinctionMark,
                    isPassed = obtainedVal != null && obtainedVal >= passMark,
                    isDistinction = obtainedVal != null && obtainedVal >= distinctionMark,
                    remarks = existing?.remarks ?: "",
                    errorMessage = null,
                    questionMarksJson = qJson,
                    questionMarks = qMarksMap,
                    existingId = existing?.id ?: 0L,
                    uuid = existing?.uuid ?: "",
                    isDraft = false,
                    isDirty = existing?.isDirty ?: false,
                    studentStream = student.stream
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pendingDraftCount: StateFlow<Int> = draftEdits
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    init {
        viewModelScope.launch {
            availableSubjectsForGrade.collect { subjects ->
                val curSub = selectedSubject.value
                val asmSub = selectedAssessment.value?.subjectName.orEmpty()
                val matchesAsmSub = asmSub.isNotBlank() &&
                    !asmSub.equals("All Subjects", ignoreCase = true) &&
                    !asmSub.equals("All", ignoreCase = true) &&
                    asmSub.equals(curSub, ignoreCase = true)
                if (subjects.isNotEmpty() && subjects.none { it.equals(curSub, ignoreCase = true) } && !matchesAsmSub) {
                    selectedSubject.value = subjects.first()
                }
            }
        }
    }

    // Filtered & Sorted Display Rows
    val displayedRows: StateFlow<List<EditableMarkRow>> = combine(
        editableMarkRows,
        searchQuery,
        filterStatus,
        sortOption
    ) { rows, query, filter, sort ->
        rows.filter { row ->
            val matchesQuery = query.isBlank() ||
                    row.studentName.contains(query, ignoreCase = true) ||
                    row.studentCode.contains(query, ignoreCase = true) ||
                    row.rollNo.toString() == query

            val matchesFilter = when (filter) {
                MarkFilterStatus.ALL -> true
                MarkFilterStatus.PASSED -> row.obtainedMarks != null && row.isPassed
                MarkFilterStatus.FAILED -> row.obtainedMarks != null && !row.isPassed
                MarkFilterStatus.DISTINCTION -> row.obtainedMarks != null && row.isDistinction
                MarkFilterStatus.PENDING -> row.obtainedMarks == null
            }

            matchesQuery && matchesFilter
        }.sortedWith { r1, r2 ->
            when (sort) {
                MarkSortOption.ROLL_ASC -> r1.rollNo.compareTo(r2.rollNo)
                MarkSortOption.ROLL_DESC -> r2.rollNo.compareTo(r1.rollNo)
                MarkSortOption.NAME_ASC -> r1.studentName.compareTo(r2.studentName, ignoreCase = true)
                MarkSortOption.MARKS_DESC -> (r2.obtainedMarks ?: -1.0).compareTo(r1.obtainedMarks ?: -1.0)
                MarkSortOption.MARKS_ASC -> (r1.obtainedMarks ?: -1.0).compareTo(r2.obtainedMarks ?: -1.0)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private fun normalizeNumericInput(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw.trim()) {
            when (ch) {
                in '\u1040'..'\u1049' -> sb.append(('0'.code + (ch.code - '\u1040'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    // Update cell value with real-time validation (stored in draftEdits so sync never overwrites live input)
    fun updateObtainedMark(studentId: Long, input: String) {
        if (isLocked.value) return
        val assessmentId = selectedAssessment.value?.id ?: 0L
        val normSubject = selectedSubject.value.trim()
        val target = editableMarkRows.value.firstOrNull { it.studentId == studentId } ?: return

        val normalizedInput = normalizeNumericInput(input)
        // Allow up to maxOf(target.maxMarks, 100) so teachers entering standard 0-100 exam marks are not blocked by accidental low maxMarks
        val max = if (target.maxMarks > 0) maxOf(target.maxMarks, 100) else 100

        var errorMsg: String? = null
        val numVal = normalizedInput.toDoubleOrNull()

        if (normalizedInput.isNotBlank() && numVal == null) {
            errorMsg = "Invalid Number"
        } else if (numVal != null) {
            if (numVal < 0) {
                errorMsg = "Marks cannot be negative"
            } else if (numVal > max) {
                errorMsg = "Max mark is $max"
            }
        }

        val validObtained = if (errorMsg == null) numVal else null
        val passed = validObtained != null && validObtained >= target.passMark
        val distinction = validObtained != null && validObtained >= target.distinctionMark

        val key = MarkEditKey(assessmentId, normSubject, studentId)
        val currentMap = draftEdits.value.toMutableMap()
        if (target.existingId == 0L && normalizedInput.isBlank() && target.remarks.isBlank() && target.questionMarks.isEmpty()) {
            currentMap.remove(key)
        } else {
            currentMap[key] = DraftMarkEdit(
                obtainedText = normalizedInput,
                obtainedMarks = validObtained,
                passMark = target.passMark,
                distinctionMark = target.distinctionMark,
                isPassed = passed,
                isDistinction = distinction,
                remarks = target.remarks,
                errorMessage = errorMsg,
                questionMarksJson = target.questionMarksJson,
                questionMarks = target.questionMarks
            )
        }
        draftEdits.value = currentMap
    }

    fun updateQuestionMarks(studentId: Long, marksMap: Map<String, Double>) {
        if (isLocked.value) return
        val assessmentId = selectedAssessment.value?.id ?: 0L
        val normSubject = selectedSubject.value.trim()
        val target = editableMarkRows.value.firstOrNull { it.studentId == studentId } ?: return

        val max = if (target.maxMarks > 0) maxOf(target.maxMarks, 100) else 100
        val totalObtained = marksMap.values.sum()
        val textVal = if (totalObtained % 1.0 == 0.0) totalObtained.toInt().toString() else String.format(java.util.Locale.US, "%.1f", totalObtained)
        val errorMsg = if (totalObtained > max) "Max mark is $max" else null
        val passed = errorMsg == null && totalObtained >= target.passMark
        val distinction = errorMsg == null && totalObtained >= target.distinctionMark
        val json = com.example.data.policy.ExamQuestionBlueprintHelper.serializeQuestionMarks(marksMap)

        val key = MarkEditKey(assessmentId, normSubject, studentId)
        val currentMap = draftEdits.value.toMutableMap()
        currentMap[key] = DraftMarkEdit(
            obtainedText = textVal,
            obtainedMarks = if (errorMsg == null) totalObtained else null,
            passMark = target.passMark,
            distinctionMark = target.distinctionMark,
            isPassed = passed,
            isDistinction = distinction,
            remarks = target.remarks,
            errorMessage = errorMsg,
            questionMarksJson = json,
            questionMarks = marksMap
        )
        draftEdits.value = currentMap
    }

    // Question analytics across all students in the class
    val questionAnalytics: StateFlow<AssessmentQuestionAnalytics?> = combine(
        editableMarkRows,
        currentBlueprint
    ) { rows, blueprint ->
        if (blueprint == null) return@combine null
        val questions = com.example.data.policy.ExamQuestionBlueprintHelper.parseQuestions(blueprint.questionsJson)
        if (questions.isEmpty()) return@combine null

        val rowsWithQMarks = rows.filter { it.questionMarks.isNotEmpty() }
        if (rowsWithQMarks.isEmpty()) return@combine null

        val evaluatedCount = rowsWithQMarks.size
        val stats = questions.map { q ->
            val sumMarks = rowsWithQMarks.mapNotNull { it.questionMarks[q.qNo] }.sum()
            val avg = sumMarks / evaluatedCount
            val pct = if (q.maxMark > 0) (avg / q.maxMark) * 100.0 else 0.0
            QuestionAnalysisStat(
                qNo = q.qNo,
                title = q.title,
                maxMark = q.maxMark,
                averageScore = avg,
                percentage = pct,
                evaluatedStudentCount = evaluatedCount
            )
        }

        val weakest = stats.minByOrNull { it.percentage }
        val strongest = stats.maxByOrNull { it.percentage }

        AssessmentQuestionAnalytics(
            questions = stats,
            weakestQuestion = weakest,
            strongestQuestion = strongest,
            totalEvaluatedStudents = evaluatedCount
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun updateRemarks(studentId: Long, remarks: String) {
        if (isLocked.value) return
        val assessmentId = selectedAssessment.value?.id ?: 0L
        val normSubject = selectedSubject.value.trim()
        val target = editableMarkRows.value.firstOrNull { it.studentId == studentId } ?: return

        val key = MarkEditKey(assessmentId, normSubject, studentId)
        val currentMap = draftEdits.value.toMutableMap()
        currentMap[key] = DraftMarkEdit(
            obtainedText = target.obtainedText,
            obtainedMarks = target.obtainedMarks,
            passMark = target.passMark,
            distinctionMark = target.distinctionMark,
            isPassed = target.isPassed,
            isDistinction = target.isDistinction,
            remarks = remarks,
            errorMessage = target.errorMessage,
            questionMarksJson = target.questionMarksJson,
            questionMarks = target.questionMarks
        )
        draftEdits.value = currentMap
    }

    fun discardCurrentDrafts() {
        val assessmentId = selectedAssessment.value?.id ?: 0L
        val normSubject = selectedSubject.value.trim()
        draftEdits.value = draftEdits.value.filterKeys {
            !(it.assessmentId == assessmentId && it.subjectName == normSubject)
        }
    }

    // Save Draft / Quick Save to database: only persists entered/modified rows (never creates fake 0.0 rows for blanks) and saves valid rows even if another row has an inline error
    fun saveAllMarks(currentUserName: String, onComplete: (Boolean, String) -> Unit) {
        val assessment = selectedAssessment.value
        if (assessment == null) {
            onComplete(false, "Please select an assessment first.")
            return
        }

        if (_isSaving.value) return

        val rows = editableMarkRows.value
        val currentAsmId = assessment.id
        val currentNormSubject = selectedSubject.value.trim()
        val otherDrafts = draftEdits.value.filterKeys {
            it.assessmentId != currentAsmId || !it.subjectName.equals(currentNormSubject, ignoreCase = true)
        }.filterValues { it.errorMessage == null && (it.obtainedMarks != null || it.remarks.isNotBlank() || !it.questionMarksJson.isNullOrBlank()) }

        val invalidRows = rows.filter { it.errorMessage != null }
        val validCandidateRows = rows.filter { row ->
            row.errorMessage == null && (
                row.isDraft ||
                (row.existingId == 0L && (row.obtainedMarks != null || row.remarks.isNotBlank() || !row.questionMarksJson.isNullOrBlank()))
            )
        }

        if (validCandidateRows.isEmpty() && otherDrafts.isEmpty()) {
            if (invalidRows.isNotEmpty()) {
                val firstErr = invalidRows.first()
                onComplete(false, "Cannot save: ${firstErr.studentName} (${firstErr.errorMessage})")
            } else {
                onComplete(true, "All entered marks are already saved.")
            }
            return
        }

        viewModelScope.launch {
            _isSaving.value = true
            try {
                val now = System.currentTimeMillis()
                val subject = selectedSubject.value.trim()
                val markEntities = mutableListOf<StudentMarkEntity>()
                val savedDraftKeys = mutableSetOf<MarkEditKey>()

                for (row in validCandidateRows) {
                    val isClearedExisting = row.existingId > 0L &&
                        row.obtainedMarks == null &&
                        row.obtainedText.isBlank() &&
                        row.remarks.isBlank() &&
                        row.questionMarks.isEmpty()

                    val isBlankNew = row.existingId == 0L &&
                        row.obtainedMarks == null &&
                        row.obtainedText.isBlank() &&
                        row.remarks.isBlank() &&
                        row.questionMarks.isEmpty()

                    if (isBlankNew) {
                        savedDraftKeys.add(MarkEditKey(assessment.id, subject, row.studentId))
                        continue
                    }

                    val stableUuid = row.uuid.ifBlank { java.util.UUID.randomUUID().toString() }
                    markEntities.add(
                        StudentMarkEntity(
                            id = row.existingId,
                            assessmentId = assessment.id,
                            studentId = row.studentId,
                            studentCode = row.studentCode,
                            studentName = row.studentName,
                            rollNo = row.rollNo,
                            subjectName = subject,
                            maxMarks = row.maxMarks,
                            obtainedMarks = if (isClearedExisting) null else row.obtainedMarks,
                            passMark = row.passMark,
                            distinctionMark = row.distinctionMark,
                            isPassed = if (isClearedExisting) false else row.isPassed,
                            isDistinction = if (isClearedExisting) false else row.isDistinction,
                            remarks = row.remarks,
                            questionMarksJson = if (isClearedExisting) null else row.questionMarksJson,
                            updatedAt = now,
                            updatedBy = currentUserName,
                            uuid = stableUuid,
                            isDirty = true,
                            isDeleted = isClearedExisting
                        )
                    )
                    savedDraftKeys.add(MarkEditKey(assessment.id, subject, row.studentId))
                }

                // Also persist any unsaved drafts from other subjects/assessments switched prior to clicking Save
                if (otherDrafts.isNotEmpty()) {
                    val allStudentsById = (classStudents.value + (studentRepository.allStudents.firstOrNull() ?: emptyList()))
                        .associateBy { it.id }
                    val allAsmById = availableAssessments.value.associateBy { it.id }
                    for ((dKey, dVal) in otherDrafts) {
                        val st = allStudentsById[dKey.studentId] ?: continue
                        val maxM = allAsmById[dKey.assessmentId]?.maxMarks ?: 100
                        markEntities.add(
                            StudentMarkEntity(
                                id = 0L,
                                assessmentId = dKey.assessmentId,
                                studentId = dKey.studentId,
                                studentCode = st.studentCode,
                                studentName = st.name,
                                rollNo = st.rollNumber,
                                subjectName = dKey.subjectName,
                                maxMarks = maxM,
                                obtainedMarks = dVal.obtainedMarks,
                                passMark = dVal.passMark,
                                distinctionMark = dVal.distinctionMark,
                                isPassed = dVal.isPassed,
                                isDistinction = dVal.isDistinction,
                                remarks = dVal.remarks,
                                questionMarksJson = dVal.questionMarksJson,
                                updatedAt = now,
                                updatedBy = currentUserName,
                                uuid = java.util.UUID.randomUUID().toString(),
                                isDirty = true,
                                isDeleted = false
                            )
                        )
                        savedDraftKeys.add(dKey)
                    }
                }

                if (markEntities.isNotEmpty()) {
                    marksRepository.saveMarks(markEntities)
                }

                // Clear all persisted draft keys across subjects/assessments
                draftEdits.value = draftEdits.value.filterKeys { key -> key !in savedDraftKeys }

                val savedCount = markEntities.size
                val msg = when {
                    invalidRows.isNotEmpty() ->
                        "Saved $savedCount mark(s). Skipped ${invalidRows.size} invalid (${invalidRows.joinToString { "${it.studentName}: ${it.errorMessage}" }})."
                    savedCount > 0 ->
                        "Successfully saved marks for $savedCount students."
                    else ->
                        "All entered marks are already saved."
                }
                onComplete(invalidRows.isEmpty() || savedCount > 0, msg)
            } finally {
                _isSaving.value = false
            }
        }
    }

    fun triggerForceSync(onComplete: () -> Unit = {}) {
        viewModelScope.launch {
            marksRepository.forceResyncAllMarks()
            com.example.data.sync.SyncManager.triggerTableSyncAsync("student_marks", forceImmediate = true)
            onComplete()
        }
    }

    // Lock Assessment
    fun lockAssessment(userName: String, note: String, onComplete: () -> Unit) {
        val assessment = selectedAssessment.value ?: return
        viewModelScope.launch {
            marksRepository.lockAssessment(assessment.id, userName, note)
            // Also update assessment status to LOCKED/PUBLISHED
            assessmentRepository.updateAssessmentStatus(assessment.id, AssessmentStatus.COMPLETED)
            onComplete()
        }
    }

    // Unlock Assessment (Admin/Super Admin only)
    fun unlockAssessment(userName: String, onComplete: () -> Unit) {
        val assessment = selectedAssessment.value ?: return
        viewModelScope.launch {
            marksRepository.unlockAssessment(assessment.id, userName)
            assessmentRepository.updateAssessmentStatus(assessment.id, AssessmentStatus.PUBLISHED)
            onComplete()
        }
    }

    private fun getEducationLevel(grade: String): EducationLevel {
        return SchoolPolicy.getEducationLevel(grade)
    }
}

class MarksViewModelFactory(
    private val marksRepository: MarksRepository,
    private val studentRepository: StudentRepository,
    private val assessmentRepository: AssessmentRepository,
    private val academicYearRepository: com.example.data.repository.AcademicYearRepository? = null
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MarksViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return MarksViewModel(marksRepository, studentRepository, assessmentRepository, academicYearRepository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
