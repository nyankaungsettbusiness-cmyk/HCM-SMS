package com.example.data.util

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.FileProvider
import com.example.BuildConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

sealed class DownloadProgressState {
    object Idle : DownloadProgressState()
    data class Downloading(
        val progress: Float, // 0.0f to 1.0f (-1f if indeterminate)
        val percentage: Int, // 0 to 100 (-1 if indeterminate)
        val downloadedBytes: Long,
        val totalBytes: Long,
        val downloadedMb: String,
        val totalMb: String,
        val statusText: String
    ) : DownloadProgressState()
    data class Installing(val fileName: String) : DownloadProgressState()
    data class Error(val message: String) : DownloadProgressState()
}

data class AppUpdateInfo(
    val hasUpdate: Boolean,
    val latestVersionName: String,
    val currentVersionName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val publishedAt: String,
    val expectedSizeBytes: Long = 0L
)

object AppUpdateManager {
    private const val TAG = "AppUpdateManager"

    // Primary GitHub Repository for releases
    const val DEFAULT_REPO = "nyankaungsettbusiness-cmyk/HCM-SMS"

    // Fallback candidates if the repo was renamed or migrated
    private val REPO_CANDIDATES = listOf(
        DEFAULT_REPO,
        "nyankaungsett-business/HCM-SMS",
        "nyankaungsett-business/hcm-sms"
    )

    private val coroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var progressPollingJob: Job? = null
    private var directDownloadJob: Job? = null
    private val installLock = Any()
    private val launchedInstallDownloadId = AtomicLong(-1L)
    private val _downloadProgress = MutableStateFlow<DownloadProgressState>(DownloadProgressState.Idle)
    val downloadProgress: StateFlow<DownloadProgressState> = _downloadProgress.asStateFlow()

    var activeDownloadId: Long? = null
        private set
    var activeDownloadedFileName: String? = null
        private set
    var activeExpectedSizeBytes: Long = 0L
        private set

    fun resetDownloadState() {
        progressPollingJob?.cancel()
        progressPollingJob = null
        directDownloadJob?.cancel()
        directDownloadJob = null
        _downloadProgress.value = DownloadProgressState.Idle
    }

    fun hasUnknownSourcesPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                context.packageManager.canRequestPackageInstalls()
            } catch (e: Exception) {
                true
            }
        } else {
            true
        }
    }

    fun requestUnknownSourcesPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val intent = Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                try {
                    val fallbackIntent = Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(fallbackIntent)
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Checks GitHub Releases for a newer version than current BuildConfig.VERSION_NAME
     */
    suspend fun checkForUpdates(
        repoSlug: String? = null,
        currentVersion: String = BuildConfig.VERSION_NAME
    ): AppUpdateInfo = withContext(Dispatchers.IO) {
        val reposToCheck = if (!repoSlug.isNullOrBlank()) listOf(repoSlug) else REPO_CANDIDATES

        for (repo in reposToCheck) {
            try {
                val endpoint = "https://api.github.com/repos/$repo/releases/latest"
                val url = URL(endpoint)
                val connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.github.v3+json")
                    setRequestProperty("User-Agent", "HCM-SMS-Android")
                    connectTimeout = 8000 // Allow slower mobile networks to connect reliably
                    readTimeout = 8000
                    instanceFollowRedirects = true
                }

                val responseCode = try {
                    connection.responseCode
                } catch (timeoutEx: java.net.SocketTimeoutException) {
                    Log.d(TAG, "GitHub API timeout for $repo (Network restricted or offline)")
                    continue
                } catch (ioEx: Exception) {
                    Log.d(TAG, "GitHub API network unavailable for $repo: ${ioEx.message}")
                    continue
                }

                if (responseCode == 200) {
                    val responseText = connection.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(responseText)
                    val tagName = json.optString("tag_name", "").removePrefix("v")
                    val cleanTagName = tagName.substringBefore("-build").substringBefore("-")
                    val releaseNotes = json.optString("body", "Bug fixes and improvements.")
                    val publishedAt = json.optString("published_at", "")

                    // Look for .apk asset
                    var apkUrl = ""
                    var apkSize = 0L
                    val assets: JSONArray = json.optJSONArray("assets") ?: JSONArray()
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val name = asset.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url", "")
                            apkSize = asset.optLong("size", 0L)
                            break
                        }
                    }

                    // If no asset found, fallback to html_url
                    if (apkUrl.isBlank()) {
                        apkUrl = json.optString("html_url", "")
                    }

                    val isNewer = isVersionNewer(cleanTagName, currentVersion)

                    if (isNewer && apkUrl.isNotBlank()) {
                        return@withContext AppUpdateInfo(
                            hasUpdate = true,
                            latestVersionName = cleanTagName.ifBlank { tagName },
                            currentVersionName = currentVersion,
                            releaseNotes = releaseNotes,
                            apkDownloadUrl = apkUrl,
                            publishedAt = publishedAt,
                            expectedSizeBytes = apkSize
                        )
                    } else {
                        // Found valid latest release for this repo and already up to date, no need to check further candidates
                        break
                    }
                } else if (responseCode == 404) {
                    Log.d(TAG, "No public release found for repo: $repo (HTTP 404)")
                } else {
                    Log.w(TAG, "GitHub API for $repo returned HTTP $responseCode")
                }
            } catch (e: Exception) {
                Log.d(TAG, "Failed to check for updates from $repo: ${e.message}")
            }
        }

        return@withContext AppUpdateInfo(
            hasUpdate = false,
            latestVersionName = currentVersion,
            currentVersionName = currentVersion,
            releaseNotes = "",
            apkDownloadUrl = "",
            publishedAt = ""
        )
    }

    /**
     * Validates that an APK file is complete (matches expected byte size when known)
     * and parses cleanly as a valid Android package archive for this app.
     */
    fun isValidApkFile(context: Context, file: File?, expectedSizeBytes: Long = 0L): Boolean {
        if (file == null || !file.exists() || !file.isFile) return false
        val len = file.length()
        if (len < 5L * 1024L * 1024L) return false
        if (expectedSizeBytes > 0L && len != expectedSizeBytes) {
            Log.w(TAG, "APK size mismatch: actual=$len, expected=$expectedSizeBytes")
            return false
        }
        return try {
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageArchiveInfo(
                    file.absolutePath,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            }
            pkgInfo != null && pkgInfo.packageName == context.packageName
        } catch (e: Exception) {
            Log.w(TAG, "APK archive parse validation failed: ${e.message}")
            false
        }
    }

    private fun clearBrokenOrStaleApks(context: Context, targetFile: File?) {
        try {
            targetFile?.takeIf { it.exists() }?.delete()
        } catch (_: Exception) {}
        try {
            File(context.cacheDir, "update_installer.apk").takeIf { it.exists() }?.delete()
        } catch (_: Exception) {}
        try {
            val downloadsDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            downloadsDir?.listFiles { f ->
                f.isFile && f.name.startsWith("HCM_SMS_") && f.name.endsWith(".apk", ignoreCase = true)
            }?.forEach { stale ->
                try { stale.delete() } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    /**
     * Downloads APK using Android's built-in DownloadManager (with verified OkHttp fallback)
     * and launches PackageInstaller only after integrity verification succeeds.
     */
    fun startDownloadAndInstall(
        context: Context,
        apkUrl: String,
        versionName: String,
        expectedSizeBytes: Long = 0L,
        forceFreshDownload: Boolean = false
    ) {
        val appContext = context.applicationContext
        try {
            if (apkUrl.isBlank()) return

            activeExpectedSizeBytes = expectedSizeBytes
            launchedInstallDownloadId.set(-1L)

            val fileName = "HCM_SMS_v${versionName.replace(' ', '_')}.apk"
            activeDownloadedFileName = fileName
            val downloadsDir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            val targetFile = if (downloadsDir != null) File(downloadsDir, fileName) else null

            if (!forceFreshDownload && isValidApkFile(appContext, targetFile, expectedSizeBytes)) {
                val fileSizeMb = String.format(Locale.US, "%.1f MB", targetFile!!.length() / (1024.0 * 1024.0))
                _downloadProgress.value = DownloadProgressState.Downloading(
                    progress = 1f,
                    percentage = 100,
                    downloadedBytes = targetFile.length(),
                    totalBytes = targetFile.length(),
                    downloadedMb = fileSizeMb,
                    totalMb = fileSizeMb,
                    statusText = "Verified APK ready. Launching installer..."
                )
                _downloadProgress.value = DownloadProgressState.Installing(fileName)
                installDownloadedApk(context, fileName, null, expectedSizeBytes)
                return
            }

            // Delete any partial, corrupt, or stale APKs before downloading so DownloadManager never writes -1/-2 duplicates or installs old partial files
            clearBrokenOrStaleApks(appContext, targetFile)

            // Proactively verify / prompt Unknown App Sources permission (Android 8.0+)
            if (!hasUnknownSourcesPermission(appContext)) {
                requestUnknownSourcesPermission(appContext)
                try {
                    android.widget.Toast.makeText(
                        appContext,
                        "ကျေးဇူးပြု၍ HCM-SMS အတွက် 'Allow from this source' (ပြင်ပ App သွင်းခွင့်) ခွင့်ပြုပေးပါ",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                } catch (_: Exception) {}
            }

            _downloadProgress.value = DownloadProgressState.Downloading(
                progress = -1f,
                percentage = -1,
                downloadedBytes = 0,
                totalBytes = expectedSizeBytes,
                downloadedMb = "0.0 MB",
                totalMb = if (expectedSizeBytes > 0L) String.format(Locale.US, "%.1f MB", expectedSizeBytes / (1024.0 * 1024.0)) else "-- MB",
                statusText = "Connecting to update server..."
            )

            val uri = Uri.parse(apkUrl)
            val downloadManager = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val request = DownloadManager.Request(uri).apply {
                setTitle("HCM-SMS Update $versionName")
                setDescription("Downloading latest application APK...")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalFilesDir(appContext, Environment.DIRECTORY_DOWNLOADS, fileName)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
            }

            val downloadId = downloadManager.enqueue(request)
            activeDownloadId = downloadId

            // Register receiver to trigger single-guarded install on completion
            val onComplete = object : BroadcastReceiver() {
                override fun onReceive(ctxt: Context, intent: Intent) {
                    val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
                    if (id == downloadId) {
                        try {
                            appContext.unregisterReceiver(this)
                        } catch (_: Exception) {}
                        if (launchedInstallDownloadId.compareAndSet(-1L, downloadId)) {
                            _downloadProgress.value = DownloadProgressState.Installing(fileName)
                            installDownloadedApk(context, fileName, downloadId, expectedSizeBytes)
                        }
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(
                    onComplete,
                    IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                    Context.RECEIVER_EXPORTED
                )
            } else {
                appContext.registerReceiver(
                    onComplete,
                    IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
                )
            }

            // Start polling progress every 250ms
            progressPollingJob?.cancel()
            progressPollingJob = coroutineScope.launch {
                var isDone = false
                var pendingStartMs = System.currentTimeMillis()
                while (!isDone && isActive) {
                    delay(250)
                    try {
                        val query = DownloadManager.Query().setFilterById(downloadId)
                        val cursor = downloadManager.query(query)
                        if (cursor != null) {
                            if (cursor.moveToFirst()) {
                                val bytesSoFar = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                                val totalBytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                                val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))

                                when (status) {
                                    DownloadManager.STATUS_RUNNING -> {
                                        pendingStartMs = System.currentTimeMillis()
                                        val denom = if (totalBytes > 0) totalBytes else expectedSizeBytes
                                        val pct = if (denom > 0) {
                                            ((bytesSoFar.toDouble() / denom.toDouble()) * 100).toInt().coerceIn(0, 100)
                                        } else -1
                                        val fraction = if (denom > 0) {
                                            (bytesSoFar.toFloat() / denom.toFloat()).coerceIn(0f, 1f)
                                        } else -1f
                                        val dlMb = String.format(Locale.US, "%.1f MB", bytesSoFar / (1024.0 * 1024.0))
                                        val totMb = if (denom > 0) String.format(Locale.US, "%.1f MB", denom / (1024.0 * 1024.0)) else "-- MB"
                                        _downloadProgress.value = DownloadProgressState.Downloading(
                                            progress = fraction,
                                            percentage = pct,
                                            downloadedBytes = bytesSoFar,
                                            totalBytes = denom,
                                            downloadedMb = dlMb,
                                            totalMb = totMb,
                                            statusText = if (pct >= 0) "Downloading... $pct%" else "Downloading... ($dlMb)"
                                        )
                                    }
                                    DownloadManager.STATUS_PENDING -> {
                                        if (System.currentTimeMillis() - pendingStartMs > 12_000L) {
                                            isDone = true
                                            try { appContext.unregisterReceiver(onComplete) } catch (_: Exception) {}
                                            try { downloadManager.remove(downloadId) } catch (_: Exception) {}
                                            startDirectHttpDownload(context, apkUrl, fileName, expectedSizeBytes)
                                        } else {
                                            _downloadProgress.value = DownloadProgressState.Downloading(
                                                progress = -1f,
                                                percentage = -1,
                                                downloadedBytes = 0,
                                                totalBytes = expectedSizeBytes,
                                                downloadedMb = "0.0 MB",
                                                totalMb = if (expectedSizeBytes > 0L) String.format(Locale.US, "%.1f MB", expectedSizeBytes / (1024.0 * 1024.0)) else "--",
                                                statusText = "Waiting for network connection..."
                                            )
                                        }
                                    }
                                    DownloadManager.STATUS_SUCCESSFUL -> {
                                        isDone = true
                                        try { appContext.unregisterReceiver(onComplete) } catch (_: Exception) {}
                                        val finalSize = if (totalBytes > 0) totalBytes else bytesSoFar
                                        val finalMb = String.format(Locale.US, "%.1f MB", finalSize / (1024.0 * 1024.0))
                                        _downloadProgress.value = DownloadProgressState.Downloading(
                                            progress = 1f,
                                            percentage = 100,
                                            downloadedBytes = finalSize,
                                            totalBytes = finalSize,
                                            downloadedMb = finalMb,
                                            totalMb = finalMb,
                                            statusText = "Verifying APK (100%)..."
                                        )
                                        delay(300)
                                        if (launchedInstallDownloadId.compareAndSet(-1L, downloadId)) {
                                            _downloadProgress.value = DownloadProgressState.Installing(fileName)
                                            installDownloadedApk(context, fileName, downloadId, expectedSizeBytes)
                                        }
                                    }
                                    DownloadManager.STATUS_PAUSED -> {
                                        if (System.currentTimeMillis() - pendingStartMs > 12_000L) {
                                            isDone = true
                                            try { appContext.unregisterReceiver(onComplete) } catch (_: Exception) {}
                                            try { downloadManager.remove(downloadId) } catch (_: Exception) {}
                                            startDirectHttpDownload(context, apkUrl, fileName, expectedSizeBytes)
                                        } else {
                                            val denom = if (totalBytes > 0) totalBytes else expectedSizeBytes
                                            _downloadProgress.value = DownloadProgressState.Downloading(
                                                progress = if (denom > 0) (bytesSoFar.toFloat() / denom.toFloat()).coerceIn(0f, 1f) else -1f,
                                                percentage = if (denom > 0) ((bytesSoFar.toDouble() / denom.toDouble()) * 100).toInt() else -1,
                                                downloadedBytes = bytesSoFar,
                                                totalBytes = denom,
                                                downloadedMb = String.format(Locale.US, "%.1f MB", bytesSoFar / (1024.0 * 1024.0)),
                                                totalMb = if (denom > 0) String.format(Locale.US, "%.1f MB", denom / (1024.0 * 1024.0)) else "--",
                                                statusText = "Download paused (switching to direct download soon)..."
                                            )
                                        }
                                    }
                                    DownloadManager.STATUS_FAILED -> {
                                        isDone = true
                                        try { appContext.unregisterReceiver(onComplete) } catch (_: Exception) {}
                                        try { downloadManager.remove(downloadId) } catch (_: Exception) {}
                                        startDirectHttpDownload(context, apkUrl, fileName, expectedSizeBytes)
                                    }
                                }
                            }
                            cursor.close()
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error querying download progress", e)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enqueue DownloadManager, falling back to direct HTTP download", e)
            val fileName = "HCM_SMS_v${versionName.replace(' ', '_')}.apk"
            startDirectHttpDownload(context, apkUrl, fileName, expectedSizeBytes)
        }
    }

    private fun startDirectHttpDownload(
        context: Context,
        apkUrl: String,
        fileName: String,
        expectedSizeBytes: Long
    ) {
        val appContext = context.applicationContext
        directDownloadJob?.cancel()
        directDownloadJob = coroutineScope.launch {
            val cacheApk = File(appContext.cacheDir, "update_installer.apk")
            try {
                cacheApk.takeIf { it.exists() }?.delete()
                _downloadProgress.value = DownloadProgressState.Downloading(
                    progress = -1f,
                    percentage = -1,
                    downloadedBytes = 0L,
                    totalBytes = expectedSizeBytes,
                    downloadedMb = "0.0 MB",
                    totalMb = if (expectedSizeBytes > 0L) String.format(Locale.US, "%.1f MB", expectedSizeBytes / (1024.0 * 1024.0)) else "-- MB",
                    statusText = "Direct downloading update..."
                )

                val client = OkHttpClient.Builder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .build()

                val req = Request.Builder()
                    .url(apkUrl)
                    .header("User-Agent", "HCM-SMS-Android")
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        _downloadProgress.value = DownloadProgressState.Error(
                            "Download failed (HTTP ${resp.code}). Please tap Retry Download or Open in Browser."
                        )
                        return@launch
                    }
                    val body = resp.body ?: run {
                        _downloadProgress.value = DownloadProgressState.Error("Empty response from server.")
                        return@launch
                    }
                    val totalBytes = if (body.contentLength() > 0L) body.contentLength() else expectedSizeBytes
                    val totMb = if (totalBytes > 0L) String.format(Locale.US, "%.1f MB", totalBytes / (1024.0 * 1024.0)) else "-- MB"

                    body.byteStream().use { input ->
                        FileOutputStream(cacheApk).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var bytesRead: Int
                            var downloaded = 0L
                            var lastEmitMs = 0L
                            while (input.read(buffer).also { bytesRead = it } != -1) {
                                if (!isActive) return@launch
                                output.write(buffer, 0, bytesRead)
                                downloaded += bytesRead
                                val now = System.currentTimeMillis()
                                if (now - lastEmitMs > 200L) {
                                    lastEmitMs = now
                                    val pct = if (totalBytes > 0L) ((downloaded.toDouble() / totalBytes.toDouble()) * 100).toInt().coerceIn(0, 100) else -1
                                    val frac = if (totalBytes > 0L) (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else -1f
                                    val dlMb = String.format(Locale.US, "%.1f MB", downloaded / (1024.0 * 1024.0))
                                    _downloadProgress.value = DownloadProgressState.Downloading(
                                        progress = frac,
                                        percentage = pct,
                                        downloadedBytes = downloaded,
                                        totalBytes = totalBytes,
                                        downloadedMb = dlMb,
                                        totalMb = totMb,
                                        statusText = if (pct >= 0) "Direct download... $pct%" else "Direct download... ($dlMb)"
                                    )
                                }
                            }
                            output.flush()
                        }
                    }
                }

                if (isValidApkFile(appContext, cacheApk, expectedSizeBytes)) {
                    _downloadProgress.value = DownloadProgressState.Installing(fileName)
                    launchInstallerIntent(context, cacheApk)
                } else {
                    cacheApk.takeIf { it.exists() }?.delete()
                    _downloadProgress.value = DownloadProgressState.Error(
                        "Downloaded APK file failed integrity check. Please tap Retry Download or Open in Browser."
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "Direct HTTP download failed: ${e.message}", e)
                cacheApk.takeIf { it.exists() }?.delete()
                _downloadProgress.value = DownloadProgressState.Error(
                    "Download failed (${e.message ?: "Network error"}). Please tap Retry Download or Open in Browser."
                )
            }
        }
    }

    fun openApkInBrowser(context: Context, apkUrl: String) {
        try {
            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(browserIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open browser", e)
        }
    }

    fun installDownloadedApk(
        context: Context,
        fileName: String? = null,
        downloadId: Long? = null,
        expectedSizeBytes: Long = activeExpectedSizeBytes
    ) {
        val appContext = context.applicationContext
        synchronized(installLock) {
            try {
                // 1. Verify and request Unknown App Sources permission if needed
                if (!hasUnknownSourcesPermission(appContext)) {
                    Handler(Looper.getMainLooper()).post {
                        try {
                            android.widget.Toast.makeText(
                                appContext,
                                "Installer ဖွင့်ရန် 'Allow from this source' (ပြင်ပ App သွင်းခွင့်) ခွင့်ပြုပေးပါ",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        } catch (_: Exception) {}
                        requestUnknownSourcesPermission(appContext)
                    }
                    return
                }

                val effectiveDownloadId = downloadId ?: activeDownloadId
                val downloadManager = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                val downloadsDir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                var targetFile: File? = null

                // 2a. Query DownloadManager cursor for the exact downloaded local file
                if (effectiveDownloadId != null && effectiveDownloadId > 0 && downloadManager != null) {
                    try {
                        val query = DownloadManager.Query().setFilterById(effectiveDownloadId)
                        downloadManager.query(query)?.use { c ->
                            if (c.moveToFirst()) {
                                val localUriIdx = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
                                if (localUriIdx >= 0) {
                                    val localUriStr = c.getString(localUriIdx)
                                    if (!localUriStr.isNullOrBlank()) {
                                        val parsed = Uri.parse(localUriStr)
                                        val f = if (parsed.scheme == "file") File(parsed.path ?: "") else null
                                        if (f != null && f.exists() && f.length() > 1024 * 50) {
                                            targetFile = f
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "Error resolving local file from DownloadManager cursor: ${e.message}")
                    }
                }

                // 2b. Check downloadsDir with specified name
                val nameToLookFor = fileName ?: activeDownloadedFileName
                if (targetFile == null && !nameToLookFor.isNullOrBlank() && downloadsDir != null) {
                    val candidate = File(downloadsDir, nameToLookFor)
                    if (candidate.exists() && candidate.length() > 1024 * 50) {
                        targetFile = candidate
                    }
                }

                // 2c. Check cached installer APK (from direct HTTP download)
                val cacheApk = File(appContext.cacheDir, "update_installer.apk")
                if (targetFile == null && cacheApk.exists() && cacheApk.length() > 1024 * 50) {
                    targetFile = cacheApk
                }

                // 2d. Fallback: Stream directly from DownloadManager PFD into cache
                if (targetFile == null && effectiveDownloadId != null && effectiveDownloadId > 0 && downloadManager != null) {
                    try {
                        downloadManager.openDownloadedFile(effectiveDownloadId)?.use { pfd ->
                            java.io.FileInputStream(pfd.fileDescriptor).use { input ->
                                FileOutputStream(cacheApk).use { output ->
                                    input.copyTo(output)
                                }
                            }
                        }
                        if (cacheApk.exists() && cacheApk.length() > 1024 * 50) {
                            targetFile = cacheApk
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to stream APK from DownloadManager PFD: ${e.message}")
                    }
                }

                // 3. Copy to internal cache cleanly so PackageInstaller always has permission
                val fileToInstall: File? = if (targetFile != null && targetFile!!.exists()) {
                    try {
                        if (targetFile != cacheApk) {
                            targetFile!!.copyTo(cacheApk, overwrite = true)
                            if (cacheApk.exists() && cacheApk.length() == targetFile!!.length()) cacheApk else targetFile
                        } else {
                            cacheApk
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Cache copy note: ${e.message}, using original file")
                        targetFile
                    }
                } else {
                    null
                }

                if (fileToInstall == null || !fileToInstall.exists()) {
                    _downloadProgress.value = DownloadProgressState.Error(
                        "APK ဖိုင် မတွေ့ရှိပါ။ ကျေးဇူးပြု၍ 'Retry Download' ကို နှိပ်ပါ။"
                    )
                    return
                }

                // 4. Verify APK integrity BEFORE launching Android PackageInstaller (prevents "There was a problem parsing the package")
                if (!isValidApkFile(appContext, fileToInstall, expectedSizeBytes)) {
                    clearBrokenOrStaleApks(appContext, targetFile)
                    _downloadProgress.value = DownloadProgressState.Error(
                        "APK ဖိုင် မပြည့်စုံပါ (သို့မဟုတ် ပျက်စီးနေပါသည်)။ 'Retry Download' ကို နှိပ်၍ အသစ်ပြန်ဆွဲပါ။"
                    )
                    return
                }

                launchInstallerIntent(context, fileToInstall)
            } catch (e: Exception) {
                Log.e(TAG, "Failed in installDownloadedApk", e)
                _downloadProgress.value = DownloadProgressState.Error(
                    "Installer ဖွင့်ရာတွင် အမှားရှိနေပါသည် (${e.message ?: "Error"})။ 'Open in Browser' ဖြင့် ဒေါင်းလုဒ်ဆွဲကြည့်ပါ။"
                )
            }
        }
    }

    private fun launchInstallerIntent(context: Context, fileToInstall: File) {
        val appContext = context.applicationContext
        var installUri: Uri? = null
        try {
            installUri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                fileToInstall
            )
        } catch (e: Exception) {
            Log.e(TAG, "FileProvider error: ${e.message}")
        }

        if (installUri == null) {
            _downloadProgress.value = DownloadProgressState.Error(
                "APK ဖိုင် URI ဖွင့်မရပါ။ 'Open in Browser' ကို အသုံးပြုပါ။"
            )
            return
        }

        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(installUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
        }

        val resolvedActivities = try {
            appContext.packageManager.queryIntentActivities(installIntent, 0)
        } catch (_: Exception) {
            emptyList()
        }

        for (resolveInfo in resolvedActivities) {
            val packageName = resolveInfo.activityInfo.packageName
            try {
                appContext.grantUriPermission(packageName, installUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
        }

        listOf(
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.android.shell"
        ).forEach { pkg ->
            try {
                appContext.grantUriPermission(pkg, installUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
        }

        Handler(Looper.getMainLooper()).post {
            try {
                context.startActivity(installIntent)
            } catch (e: Exception) {
                try {
                    appContext.startActivity(installIntent)
                } catch (e2: Exception) {
                    Log.e(TAG, "Failed to launch package installer", e2)
                    try {
                        android.widget.Toast.makeText(
                            appContext,
                            "Installer တိုက်ရိုက်မပွင့်ပါက 'Open in Browser' မှတစ်ဆင့် ထည့်သွင်းနိုင်ပါသည်",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    } catch (_: Exception) {}
                }
            }
        }
    }

    private fun isVersionNewer(latest: String, current: String): Boolean {
        try {
            val latestParts = latest.split(".").mapNotNull { it.toIntOrNull() }
            val currentParts = current.split(".").mapNotNull { it.toIntOrNull() }
            val maxLen = maxOf(latestParts.size, currentParts.size)
            for (i in 0 until maxLen) {
                val l = latestParts.getOrElse(i) { 0 }
                val c = currentParts.getOrElse(i) { 0 }
                if (l > c) return true
                if (l < c) return false
            }
        } catch (_: Exception) {}
        return false
    }
}
