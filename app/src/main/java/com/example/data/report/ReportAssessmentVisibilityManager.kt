package com.example.data.report

import android.content.Context
import android.content.SharedPreferences

object ReportAssessmentVisibilityManager {
    private const val PREF_NAME = "report_assessment_visibility_prefs"

    const val KEY_MONTHLY_TEST = "show_monthly_test"
    const val KEY_WEEKLY_TEST = "show_weekly_test"
    const val KEY_PILOT_TEST = "show_pilot_test"
    const val KEY_CET_TEST = "show_cet_test"
    const val KEY_LCT = "show_lct"
    const val KEY_CUSTOM_EXAM = "show_custom_exam"

    // Specific sub-keys
    const val KEY_PILOT_1 = "show_pilot_1"
    const val KEY_PILOT_2 = "show_pilot_2"
    const val KEY_PILOT_3 = "show_pilot_3"
    const val KEY_PILOT_4 = "show_pilot_4"
    const val KEY_CET_1 = "show_cet_1"
    const val KEY_CET_2 = "show_cet_2"
    const val KEY_CET_3 = "show_cet_3"
    const val KEY_CET_4 = "show_cet_4"

    const val KEY_ATTENDANCE_MODE = "report_attendance_mode"
    const val KEY_MONTHLY_COMPARE_MONTHS = "report_monthly_compare_months"
    const val KEY_HCM_LATEST_ONLY = "report_hcm_latest_only"
    const val KEY_SGI_CUMULATIVE = "report_sgi_cumulative"
    const val KEY_ALL_TEST_RANKING = "report_show_all_test_ranking"

    val ACADEMIC_MONTH_ORDER = listOf(
        "June", "July", "August", "September", "October", "November",
        "December", "January", "February", "March", "April", "May"
    )

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    fun isTypeVisible(context: Context, typeNameOrKey: String): Boolean {
        val prefs = getPrefs(context)
        val upper = typeNameOrKey.trim().uppercase()

        if (upper.contains("PILOT 1") || upper.contains("PILOT TEST 1")) {
            return prefs.getBoolean(KEY_PILOT_1, prefs.getBoolean(KEY_PILOT_TEST, true))
        }
        if (upper.contains("PILOT 2") || upper.contains("PILOT TEST 2")) {
            return prefs.getBoolean(KEY_PILOT_2, prefs.getBoolean(KEY_PILOT_TEST, true))
        }
        if (upper.contains("CET 1") || upper.contains("CET1")) {
            return prefs.getBoolean(KEY_CET_1, prefs.getBoolean(KEY_CET_TEST, true))
        }
        if (upper.contains("CET 2") || upper.contains("CET2")) {
            return prefs.getBoolean(KEY_CET_2, prefs.getBoolean(KEY_CET_TEST, true))
        }

        return when {
            upper.contains("MONTHLY") -> prefs.getBoolean(KEY_MONTHLY_TEST, true)
            upper.contains("WEEKLY") -> prefs.getBoolean(KEY_WEEKLY_TEST, true)
            upper.contains("PILOT") -> prefs.getBoolean(KEY_PILOT_TEST, true)
            upper.contains("CET") -> prefs.getBoolean(KEY_CET_TEST, true)
            upper.contains("LESSON") || upper.contains("UNIT") || upper.contains("LCT") -> prefs.getBoolean(KEY_LCT, true)
            upper.contains("CUSTOM") || upper.contains("INTERNATIONAL") -> prefs.getBoolean(KEY_CUSTOM_EXAM, true)
            else -> true
        }
    }

    fun setVisibility(context: Context, key: String, visible: Boolean) {
        getPrefs(context).edit().putBoolean(key, visible).apply()
    }

    fun getVisibility(context: Context, key: String): Boolean {
        return getPrefs(context).getBoolean(key, true)
    }

    fun setAllVisibilities(context: Context, visible: Boolean) {
        getPrefs(context).edit().apply {
            putBoolean(KEY_MONTHLY_TEST, visible)
            putBoolean(KEY_WEEKLY_TEST, visible)
            putBoolean(KEY_PILOT_TEST, visible)
            putBoolean(KEY_PILOT_1, visible)
            putBoolean(KEY_PILOT_2, visible)
            putBoolean(KEY_PILOT_3, visible)
            putBoolean(KEY_PILOT_4, visible)
            putBoolean(KEY_CET_TEST, visible)
            putBoolean(KEY_CET_1, visible)
            putBoolean(KEY_CET_2, visible)
            putBoolean(KEY_CET_3, visible)
            putBoolean(KEY_CET_4, visible)
            putBoolean(KEY_LCT, visible)
            putBoolean(KEY_CUSTOM_EXAM, visible)
        }.apply()
    }

    fun getAllVisibilities(context: Context): Map<String, Boolean> {
        val prefs = getPrefs(context)
        return mapOf(
            KEY_MONTHLY_TEST to prefs.getBoolean(KEY_MONTHLY_TEST, true),
            KEY_WEEKLY_TEST to prefs.getBoolean(KEY_WEEKLY_TEST, true),
            KEY_PILOT_TEST to prefs.getBoolean(KEY_PILOT_TEST, true),
            KEY_CET_TEST to prefs.getBoolean(KEY_CET_TEST, true),
            KEY_LCT to prefs.getBoolean(KEY_LCT, true),
            KEY_CUSTOM_EXAM to prefs.getBoolean(KEY_CUSTOM_EXAM, true)
        )
    }

    fun getAttendanceMode(context: Context): ReportAttendanceMode {
        val raw = getPrefs(context).getString(KEY_ATTENDANCE_MODE, ReportAttendanceMode.BOTH.name)
        return try {
            ReportAttendanceMode.valueOf(raw ?: ReportAttendanceMode.BOTH.name)
        } catch (_: Exception) {
            ReportAttendanceMode.BOTH
        }
    }

    fun setAttendanceMode(context: Context, mode: ReportAttendanceMode) {
        getPrefs(context).edit().putString(KEY_ATTENDANCE_MODE, mode.name).apply()
    }

    fun getSelectedMonthlyMonths(context: Context): List<String> {
        val raw = getPrefs(context).getString(KEY_MONTHLY_COMPARE_MONTHS, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        val chosen = raw.split(",").map { it.trim() }.filter { it.isNotBlank() }.distinct()
        return ACADEMIC_MONTH_ORDER.filter { m -> chosen.any { it.equals(m, ignoreCase = true) } }.take(4)
    }

    fun setSelectedMonthlyMonths(context: Context, months: List<String>) {
        val normalized = ACADEMIC_MONTH_ORDER.filter { m -> months.any { it.equals(m, ignoreCase = true) } }.take(4)
        getPrefs(context).edit().putString(KEY_MONTHLY_COMPARE_MONTHS, normalized.joinToString(",")).apply()
    }

    fun getAlwaysUseLatestHcm(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_HCM_LATEST_ONLY, false)
    }

    fun setAlwaysUseLatestHcm(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_HCM_LATEST_ONLY, enabled).apply()
    }

    fun getUseCumulativeSgi(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_SGI_CUMULATIVE, true)
    }

    fun setUseCumulativeSgi(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SGI_CUMULATIVE, enabled).apply()
    }

    fun getShowAllTestRanking(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_ALL_TEST_RANKING, true)
    }

    fun setShowAllTestRanking(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_ALL_TEST_RANKING, enabled).apply()
    }

    fun loadReportOptions(context: Context): ReportGenerationOptions {
        return ReportGenerationOptions(
            attendanceMode = getAttendanceMode(context),
            selectedMonthlyMonths = getSelectedMonthlyMonths(context),
            alwaysUseLatestHcm = getAlwaysUseLatestHcm(context),
            useCumulativeSgi = getUseCumulativeSgi(context),
            showAllTestRanking = getShowAllTestRanking(context)
        )
    }
}

