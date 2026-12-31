package com.tungsten.fcl.activity

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fcl.util.AuthorConfig
import com.tungsten.fclcore.util.Logging
import com.tungsten.fclauncher.utils.FCLPath
import com.tungsten.fcllibrary.component.FCLActivity
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * 棍木启动器 · 反馈中心。
 * 汇集功能建议 / Bug 反馈 / 其他问题，自动附带设备与运行环境信息、可选附带最近日志，
 * 支持一键复制、系统分享、以及跳转 GitHub Issues 预填提交。
 */
class FeedbackActivity : FCLActivity() {
    private lateinit var typeFeature: RadioButton
    private lateinit var typeBug: RadioButton
    private lateinit var typeOther: RadioButton
    private lateinit var titleInput: EditText
    private lateinit var contentInput: EditText
    private lateinit var attachLog: CheckBox
    private lateinit var envView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_feedback)
        findViewById<TextView>(R.id.feedback_back).setOnClickListener { finish() }
        typeFeature = findViewById(R.id.feedback_type_feature)
        typeBug = findViewById(R.id.feedback_type_bug)
        typeOther = findViewById(R.id.feedback_type_other)
        titleInput = findViewById(R.id.feedback_title_input)
        contentInput = findViewById(R.id.feedback_content_input)
        attachLog = findViewById(R.id.feedback_attach_log)
        envView = findViewById(R.id.feedback_env)

        envView.text = buildEnvironmentBlock()
        attachLog.setOnCheckedChangeListener { _, _ -> envView.text = buildEnvironmentBlock() }

        findViewById<TextView>(R.id.feedback_copy).setOnClickListener { copyText(composeFeedback(), R.string.feedback_copied) }
        findViewById<TextView>(R.id.feedback_copy_log).setOnClickListener { copyText(buildLogBlock(), R.string.feedback_log_copied) }
        findViewById<TextView>(R.id.feedback_share).setOnClickListener { shareFeedback() }
        findViewById<TextView>(R.id.feedback_github).setOnClickListener { openGithubIssues() }
    }

    private fun typeName(): String = when {
        typeBug.isChecked -> getString(R.string.feedback_type_bug)
        typeOther.isChecked -> getString(R.string.feedback_type_other)
        else -> getString(R.string.feedback_type_feature)
    }

    private fun buildEnvironmentBlock(): String = buildString {
        appendLine(getString(R.string.feedback_env_device, Build.MANUFACTURER, Build.MODEL))
        appendLine(getString(R.string.feedback_env_android, Build.VERSION.RELEASE, Build.VERSION.SDK_INT))
        appendLine(getString(R.string.feedback_env_abi, firstAbi()))
        appendLine(getString(R.string.feedback_env_version, AuthorConfig.version(this@FeedbackActivity)))
        appendLine(getString(R.string.feedback_env_game, currentGameVersion()))
        if (attachLog.isChecked) {
            appendLine()
            append(buildLogBlock())
        }
    }

    private fun composeFeedback(): String = buildString {
        append(getString(R.string.feedback_head, typeName()))
        appendLine()
        appendLine()
        append(getString(R.string.feedback_body_title, titleInput.text.toString().trim().ifEmpty { getString(R.string.feedback_no_title) }))
        appendLine()
        append(contentInput.text.toString().trim().ifEmpty { getString(R.string.feedback_no_content) })
        appendLine()
        appendLine()
        append(buildEnvironmentBlock())
    }

    private fun buildLogBlock(): String = buildString {
        appendLine("=== ${getString(R.string.feedback_log_launcher)} ===")
        appendLine(tailOf(launcherLog(), MAX_LOG_CHARS / 2))
        appendLine()
        appendLine("=== ${getString(R.string.feedback_log_game)} ===")
        appendLine(tailOf(latestGameLog(), MAX_LOG_CHARS / 2))
    }.take(MAX_LOG_CHARS)

    private fun launcherLog(): String = runCatching {
        String(Logging.getRawLogs(), StandardCharsets.UTF_8)
    }.getOrDefault("")

    private fun latestGameLog(): String = runCatching {
        val file = FCLPath.getLatestGameLog()
        if (file != null && file.exists()) file.readText(StandardCharsets.UTF_8) else ""
    }.getOrDefault("")

    private fun tailOf(text: String, max: Int): String =
        if (text.length <= max) text else "…${text.substring(text.length - max)}"

    private fun copyText(text: String, toastRes: Int) {
        if (text.isBlank()) {
            Toast.makeText(this, R.string.feedback_log_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("GunMuFeedback", text))
        Toast.makeText(this, toastRes, Toast.LENGTH_SHORT).show()
    }

    private fun shareFeedback() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.feedback_head, typeName()))
            putExtra(Intent.EXTRA_TEXT, composeFeedback())
        }
        startActivity(Intent.createChooser(intent, getString(R.string.feedback_share)))
    }

    private fun openGithubIssues() {
        val title = titleInput.text.toString().trim().ifEmpty { "[棍木启动器] " + typeName() }
        val body = composeFeedback()
        val url = "https://github.com/GUNMUqdq/gunmu-launcher-android/issues/new" +
                "?title=" + URLEncoder.encode(title, "UTF-8") +
                "&body=" + URLEncoder.encode(body, "UTF-8")
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            copyText(body, R.string.feedback_copied)
        }
    }

    private fun firstAbi(): String =
        Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"

    private fun currentGameVersion(): String = runCatching {
        Profiles.getSelectedProfile().selectedVersion ?: getString(R.string.feedback_env_no_version)
    }.getOrDefault(getString(R.string.feedback_env_no_version))

    private companion object {
        const val MAX_LOG_CHARS = 16000
    }
}
