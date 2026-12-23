package com.example.nagivator.data.repository

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Opt-in local trip diagnostic logger (disabled by default via `UserSettings.tripDiagnosticLogEnabled`).
 * Keeps at most the last [MAX_LOG_FILES] trips in app-private storage (`filesDir/trip_diagnostics/`)
 * so ETA jumps, reroutes, and online/offline switches can be inspected or shared after a drive.
 */
class TripDiagnosticLogger private constructor(private val appContext: Context) {

    private val logDir: File get() = File(appContext.filesDir, "trip_diagnostics")
    private var activeFile: File? = null
    private var lastPeriodicLogMs = 0L
    private var lastLoggedEtaMin: Int? = null

    fun startTrip(sourceLabel: String, totalDistMeters: Double, totalDurSeconds: Double, stepCount: Int) {
        if (!UserSettingsRepository.isTripDiagnosticLogEnabled) return
        runCatching {
            logDir.mkdirs()
            pruneOldLogs()
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(logDir, "trip_$stamp.log")
            activeFile = file
            lastPeriodicLogMs = 0L
            lastLoggedEtaMin = null
            appendLine(
                "START source=$sourceLabel dist=%.1fkm dur=%.1fmin steps=$stepCount offline=${UserSettingsRepository.isOfflineModeEnabled}"
                    .format(Locale.US, totalDistMeters / 1000.0, totalDurSeconds / 60.0)
            )
        }
    }

    fun logEvent(category: String, details: String) {
        if (!UserSettingsRepository.isTripDiagnosticLogEnabled) return
        appendLine("$category $details")
    }

    /**
     * Logs ETA snapshots every 60 seconds OR immediately whenever the predicted remaining time
     * jumps by >= 2 minutes compared to the previous reading.
     */
    fun logEtaTick(
        remainingDistMeters: Double,
        remainingSeconds: Double,
        speedKmh: Int,
        stepIndex: Int,
        totalSteps: Int,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (!UserSettingsRepository.isTripDiagnosticLogEnabled) return
        val remMin = (remainingSeconds / 60.0).roundToInt()
        val prevMin = lastLoggedEtaMin
        val isJump = prevMin != null && kotlin.math.abs(remMin - prevMin) >= 2
        val isPeriodic = (nowMs - lastPeriodicLogMs) >= 60_000L

        if (isJump || isPeriodic) {
            lastPeriodicLogMs = nowMs
            lastLoggedEtaMin = remMin
            val tag = if (isJump) "ETA_JUMP" else "ETA_TICK"
            appendLine(
                "$tag remDist=%.1fkm remMin=$remMin speed=${speedKmh}km/h step=$stepIndex/$totalSteps"
                    .format(Locale.US, remainingDistMeters / 1000.0)
            )
        }
    }

    fun endTrip(reason: String = "STOPPED") {
        if (activeFile != null) {
            appendLine("END reason=$reason")
            activeFile = null
            lastLoggedEtaMin = null
        }
    }

    data class TripLogEntry(
        val fileName: String,
        val displayLabel: String,
        val sizeBytes: Long
    )

    fun listLogs(): List<File> {
        val files = logDir.listFiles { f -> f.isFile && f.name.endsWith(".log") } ?: return emptyList()
        return files.sortedByDescending { it.lastModified() }
    }

    fun listLogEntries(): List<TripLogEntry> {
        return listLogs().map { f ->
            TripLogEntry(
                fileName = f.name,
                displayLabel = formatLogDisplayLabel(f.name),
                sizeBytes = f.length()
            )
        }
    }

    fun readLogText(fileName: String): String? {
        val safeName = File(fileName).name
        val file = File(logDir, safeName)
        return file.takeIf { it.isFile && it.exists() }?.readText()
    }

    fun readLatestLogText(): String? {
        return listLogs().firstOrNull()?.takeIf { it.exists() }?.readText()
    }

    fun readAllLogsText(): String? {
        val files = listLogs().filter { it.exists() }
        if (files.isEmpty()) return null
        val pairs = files.map { it.name to it.readText() }
        return formatCombinedLogs(pairs).takeIf { it.isNotBlank() }
    }

    /**
     * Exports ALL stored diagnostic log files (up to [MAX_LOG_FILES], newest first) into one
     * text file in the public Downloads folder (`Downloads/nagivator_trips_YYYYMMDD_HHmmss.txt`)
     * using MediaStore on API 29+ (no storage permission required).
     */
    fun exportAllLogsToDownloads(): Result<String> = runCatching {
        val text = readAllLogsText()?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Kein Protokoll vorhanden")
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "nagivator_trips_$stamp.txt"
        writeTextToDownloads(fileName, text)
        fileName
    }

    /**
     * Exports the latest diagnostic log file into the public Downloads folder
     * (`Downloads/nagivator_trip_YYYYMMDD_HHmmss.txt`) using MediaStore on API 29+
     * (no storage permission required). Returns the exported filename on success.
     */
    fun exportLatestLogToDownloads(): Result<String> = runCatching {
        val text = readLatestLogText()?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Kein Protokoll vorhanden")
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "nagivator_trip_$stamp.txt"
        writeTextToDownloads(fileName, text)
        fileName
    }

    private fun writeTextToDownloads(fileName: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val resolver = appContext.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Downloads-Eintrag konnte nicht erstellt werden")
            resolver.openOutputStream(uri)?.use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
            } ?: throw IllegalStateException("Ausgabestrom konnte nicht geöffnet werden")
        } else {
            @Suppress("DEPRECATION")
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            downloadsDir.mkdirs()
            File(downloadsDir, fileName).writeText(text, Charsets.UTF_8)
        }
    }

    fun deleteAllLogs() {
        activeFile = null
        logDir.listFiles()?.forEach { it.delete() }
    }

    private fun appendLine(message: String) {
        val file = activeFile ?: return
        runCatching {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            file.appendText("[$ts] $message\n")
        }
    }

    private fun pruneOldLogs() {
        val existing = listLogs()
        if (existing.size >= MAX_LOG_FILES) {
            existing.drop(MAX_LOG_FILES - 1).forEach { it.delete() }
        }
    }

    companion object {
        private const val MAX_LOG_FILES = 5
        private val LOG_FILE_STAMP_REGEX = Regex("""trip_(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})\d{2}\.log""")

        fun formatLogDisplayLabel(fileName: String): String {
            val match = LOG_FILE_STAMP_REGEX.matchEntire(fileName) ?: return fileName
            val (yyyy, mm, dd, hh, min) = match.destructured
            return "$dd.$mm.$yyyy $hh:$min"
        }

        fun formatCombinedLogs(files: List<Pair<String, String>>): String {
            if (files.isEmpty()) return ""
            val total = files.size
            return files.mapIndexed { idx, (fileName, content) ->
                val label = formatLogDisplayLabel(fileName)
                val body = content.trimEnd('\n')
                "=== Fahrt ${idx + 1}/$total — $label ($fileName) ===\n$body"
            }.joinToString("\n\n") + "\n"
        }

        @Volatile
        private var INSTANCE: TripDiagnosticLogger? = null

        fun getInstance(context: Context): TripDiagnosticLogger {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: TripDiagnosticLogger(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
