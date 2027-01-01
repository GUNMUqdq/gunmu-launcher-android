package com.tungsten.fcl.activity

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fcl.game.ManuallyCreatedModpackException
import com.tungsten.fcl.game.ModpackHelper
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fcl.ui.TaskDialog
import com.tungsten.fcl.ui.download.modpack.ModpackInstaller
import com.tungsten.fcl.util.TaskCancellationAction
import com.tungsten.fclcore.mod.Modpack
import com.tungsten.fclcore.mod.UnsupportedModpackException
import com.tungsten.fclcore.task.Schedulers
import com.tungsten.fclcore.task.TaskExecutor
import com.tungsten.fclcore.task.TaskListener
import com.tungsten.fclcore.util.Logging
import com.tungsten.fcllibrary.component.FCLActivity
import com.tungsten.fcllibrary.component.dialog.FCLAlertDialog
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.concurrent.CancellationException
import java.util.logging.Level

/**
 * 棍木启动器 · 整合包导入向导。
 * 选择本地 zip/mrpack → 自动识别类型（CurseForge / Modrinth / MCBBS / MultiMC / 服务端 / 手动打包）
 * → 展示整合包信息 → 命名 → 一键安装（含模组与依赖自动下载）。
 */
class ModpackImportActivity : FCLActivity() {

    private lateinit var fileNameView: TextView
    private lateinit var fileStatusView: TextView
    private lateinit var infoCard: View
    private lateinit var infoNameView: TextView
    private lateinit var infoBodyView: TextView
    private lateinit var nameInput: EditText
    private lateinit var installBtn: TextView

    private var modpackFile: File? = null
    private var modpack: Modpack? = null
    private var manualMode: Boolean = false
    private var manualCharset: Charset = StandardCharsets.UTF_8

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_modpack_import)
        findViewById<TextView>(R.id.import_back).setOnClickListener { finish() }
        fileNameView = findViewById(R.id.import_file_name)
        fileStatusView = findViewById(R.id.import_file_status)
        infoCard = findViewById(R.id.import_info_card)
        infoNameView = findViewById(R.id.import_info_name)
        infoBodyView = findViewById(R.id.import_info_body)
        nameInput = findViewById(R.id.import_name_input)
        installBtn = findViewById(R.id.import_install)

        findViewById<View>(R.id.import_pick).setOnClickListener { pickFile() }
        installBtn.setOnClickListener { startInstall() }
    }

    private fun pickFile() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/octet-stream"
                putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf(
                        "application/zip",
                        "application/x-zip-compressed",
                        "application/java-archive",
                        "application/octet-stream"
                    )
                )
            }
            startActivityForResult(
                Intent.createChooser(intent, getString(R.string.modpack_import_pick)),
                REQUEST_PICK
            )
        } catch (e: Exception) {
            Toast.makeText(this, R.string.modpack_import_picker_missing, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_PICK || resultCode != RESULT_OK || data?.data == null) return
        importFromUri(data.data!!)
    }

    private fun importFromUri(uri: Uri) {
        fileNameView.text = queryDisplayName(uri) ?: uri.lastPathSegment ?: "modpack.zip"
        fileStatusView.text = getString(R.string.modpack_import_copying)
        resetParse()
        Schedulers.io().execute {
            try {
                val dir = File(cacheDir, "gunmu_modpack_import").apply { mkdirs() }
                val name = (fileNameView.text?.toString() ?: "modpack.zip")
                    .substringAfterLast('/')
                    .ifBlank { "modpack.zip" }
                val target = File(dir, name)
                contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("Cannot open selected file")
                modpackFile = target
                Schedulers.androidUIThread().execute { parseModpack(target) }
            } catch (e: Exception) {
                Logging.LOG.log(Level.WARNING, "Import modpack: copy failed", e)
                Schedulers.androidUIThread().execute {
                    if (isFinishing || isDestroyed) return@execute
                    fileStatusView.text = getString(R.string.modpack_import_copy_failed, e.message ?: "")
                }
            }
        }
    }

    private fun parseModpack(file: File) {
        fileStatusView.text = getString(R.string.modpack_import_parsing)
        try {
            modpack = try {
                ModpackHelper.readModpackManifest(file.toPath(), StandardCharsets.UTF_8)
            } catch (first: UnsupportedModpackException) {
                ModpackHelper.readModpackManifest(file.toPath(), Charset.forName("GBK"))
            }
            manualMode = false
            showModpackInfo()
        } catch (manual: ManuallyCreatedModpackException) {
            // zip 里直接是 .minecraft 目录：手动打包结构，无清单可读，仍可安装
            modpack = null
            manualMode = true
            manualCharset = StandardCharsets.UTF_8
            showManualInfo()
        } catch (e: Exception) {
            Logging.LOG.log(Level.WARNING, "Import modpack: parse failed", e)
            resetParse()
            fileStatusView.text = getString(R.string.modpack_import_unsupported)
        }
    }

    private fun showModpackInfo() {
        val m = modpack ?: return
        infoNameView.text = m.name
        infoBodyView.text = buildString {
            append(getString(R.string.modpack_import_info_version, m.version ?: "-"))
            append('\n')
            append(getString(R.string.modpack_import_info_game, m.gameVersion ?: getString(R.string.modpack_import_info_game_unknown)))
            m.author?.takeIf { it.isNotBlank() }?.let {
                append('\n')
                append(getString(R.string.modpack_import_info_author, it))
            }
            m.description?.takeIf { it.isNotBlank() }?.let {
                append("\n\n").append(it)
            }
        }
        nameInput.setText(sanitizeName(m.name))
        infoCard.visibility = View.VISIBLE
        installBtn.visibility = View.VISIBLE
        fileStatusView.text = getString(R.string.modpack_import_ready)
    }

    private fun showManualInfo() {
        infoNameView.text = fileNameView.text?.toString() ?: getString(R.string.modpack_import_manual_title)
        infoBodyView.text = getString(R.string.modpack_import_manual_body)
        nameInput.setText(sanitizeName(fileNameView.text?.toString() ?: "gunmu-modpack"))
        infoCard.visibility = View.VISIBLE
        installBtn.visibility = View.VISIBLE
        fileStatusView.text = getString(R.string.modpack_import_ready)
    }

    private fun resetParse() {
        modpack = null
        manualMode = false
        infoCard.visibility = View.GONE
        installBtn.visibility = View.GONE
    }

    private fun sanitizeName(raw: String): String {
        val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        return cleaned.ifBlank { "gunmu-modpack" }
    }

    private fun uniqueName(base: String): String {
        val repository = Profiles.getSelectedProfile().repository
        if (!repository.hasVersion(base)) return base
        var i = 2
        while (repository.hasVersion("$base-$i")) i++
        return "$base-$i"
    }

    private fun startInstall() {
        val file = modpackFile ?: return
        if (modpack == null && !manualMode) return
        val name = uniqueName(sanitizeName(nameInput.text?.toString() ?: ""))
        installBtn.isEnabled = false
        try {
            val profile = Profiles.getSelectedProfile()
            val task = if (manualMode) {
                ModpackInstaller.getModpackInstallTask(profile, file, name, manualCharset)
            } else {
                ModpackInstaller.getModpackInstallTask(this, profile, file, modpack!!, name)
            }
            val pane = TaskDialog(this, TaskCancellationAction { dlg -> dlg.dismiss() }, true)
            pane.setTitle(getString(R.string.modpack_import_installing))
            Schedulers.androidUIThread().execute {
                val executor = task.executor(object : TaskListener() {
                    override fun onStop(success: Boolean, executor: TaskExecutor) {
                        Schedulers.androidUIThread().execute {
                            runCatching { pane.dismiss() }
                            if (isFinishing || isDestroyed) return@execute
                            installBtn.isEnabled = true
                            if (success) {
                                runCatching {
                                    Profiles.getSelectedProfile().repository.refreshVersions()
                                    Profiles.getSelectedProfile().selectedVersion = name
                                }
                                FCLAlertDialog.Builder(this@ModpackImportActivity).apply {
                                    setAlertLevel(FCLAlertDialog.AlertLevel.INFO)
                                    setCancelable(false)
                                    setMessage(getString(R.string.modpack_import_done, name))
                                    setPositiveButton(getString(R.string.dialog_positive)) { finish() }
                                    create().show()
                                }
                            } else {
                                val e = executor.exception
                                if (e == null || e is CancellationException) {
                                    Toast.makeText(this@ModpackImportActivity, R.string.modpack_import_cancelled, Toast.LENGTH_SHORT).show()
                                } else {
                                    runCatching {
                                        Logging.LOG.log(Level.WARNING, "Import modpack failed", e)
                                    }
                                    val detail = buildString {
                                        append(getString(R.string.modpack_import_failed))
                                        append("\n")
                                        append(e.javaClass.name)
                                        if (e.message != null) append(": ").append(e.message)
                                        var cause = e.cause
                                        var depth = 0
                                        while (cause != null && depth < 2) {
                                            append("\nCaused by: ").append(cause.javaClass.name)
                                            if (cause.message != null) append(": ").append(cause.message)
                                            cause = cause.cause
                                            depth++
                                        }
                                    }
                                    FCLAlertDialog.Builder(this@ModpackImportActivity).apply {
                                        setAlertLevel(FCLAlertDialog.AlertLevel.ALERT)
                                        setCancelable(false)
                                        setMessage(detail)
                                        setPositiveButton(getString(R.string.dialog_positive)) { }
                                        create().show()
                                    }
                                }
                            }
                        }
                    }
                })
                pane.setExecutor(executor)
                pane.show()
                executor.start()
            }
        } catch (e: Exception) {
            installBtn.isEnabled = true
            Logging.LOG.log(Level.WARNING, "Import modpack: build task failed", e)
            Toast.makeText(this, getString(R.string.modpack_import_failed) + ": " + e.message, Toast.LENGTH_LONG).show()
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val REQUEST_PICK = 6101
    }
}
