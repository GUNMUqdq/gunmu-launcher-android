package com.tungsten.fcl.activity

import android.Manifest.permission
import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import com.mio.JavaManager
import com.mio.manager.RendererManager
import com.mio.util.ImageUtil
import com.mio.util.getFileName
import com.mio.util.getSystemDnsServerAddresses
import com.tungsten.fcl.R
import com.tungsten.fcl.databinding.ActivitySplashBinding
import com.tungsten.fcl.fragment.EulaFragment
import com.tungsten.fcl.fragment.RuntimeFragment
import com.tungsten.fcl.setting.Accounts
import com.tungsten.fcl.setting.ConfigHolder
import com.tungsten.fcl.setting.Controllers
import com.tungsten.fcl.setting.DownloadProviders
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fcl.ui.TaskDialog
import com.tungsten.fcl.util.AuthorConfig
import com.tungsten.fcl.util.PaletteDialog
import com.tungsten.fcl.util.TaskCancellationAction
import com.tungsten.fclcore.download.ComponentRemoteVersion
import com.tungsten.fclcore.game.GameComponentType
import com.tungsten.fclcore.task.Schedulers
import com.tungsten.fclcore.task.TaskExecutor
import com.tungsten.fclcore.task.TaskListener
import com.tungsten.fcl.util.LegalAgreement
import com.tungsten.fcl.util.RuntimeUtils
import com.tungsten.fclauncher.utils.FCLPath
import com.tungsten.fclcore.util.Logging
import com.tungsten.fclcore.util.io.FileUtils
import com.tungsten.fcllibrary.component.FCLActivity
import com.tungsten.fcllibrary.component.dialog.FCLAlertDialog
import com.tungsten.fcllibrary.component.theme.ThemeEngine
import com.tungsten.fcllibrary.util.LocaleUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Paths
import java.util.Locale
import java.util.logging.Level

@SuppressLint("CustomSplashScreen")
class SplashActivity : FCLActivity() {
    var lwjgl: Boolean = false
    var cacio: Boolean = false
    var cacio17: Boolean = false
    var java8: Boolean = false
    var java17: Boolean = false
    var java21: Boolean = false
    var java25: Boolean = false
    var jna: Boolean = false
    lateinit var binding: ActivitySplashBinding
    private lateinit var sharedPreferences: SharedPreferences
    private var splashPlayer: MediaPlayer? = null
    private var progressAnimating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installSplashScreen()
        binding = ActivitySplashBinding.inflate(layoutInflater)
        sharedPreferences = getSharedPreferences("launcher", MODE_PRIVATE)
        setContentView(binding.root)
        ImageUtil.loadInto(
            binding.background, ThemeEngine.getInstance().getTheme().getBackground(this)
        )
        setupSplashUi()
        // 启动流程第一步：确认用户协议与隐私政策。同意前不申请权限、不联网
        if (LegalAgreement.isAccepted(this)) {
            showStorageNotice()
        } else {
            supportFragmentManager.beginTransaction()
                .setCustomAnimations(R.anim.frag_start_anim, R.anim.frag_stop_anim)
                .replace(R.id.fragment, EulaFragment::class.java, null)
                .commitAllowingStateLoss()
        }
    }

    /** 确认页点击同意后由 EulaFragment 回调：移除确认页，继续权限申请与初始化 */
    fun onLegalAgreementAccepted() {
        supportFragmentManager.findFragmentById(R.id.fragment)?.let {
            supportFragmentManager.beginTransaction().remove(it).commitAllowingStateLoss()
        }
        showStorageNotice()
    }

    /** 存储权限说明（仅首次）→ 权限检查 → 初始化 */
    private fun showStorageNotice() {
        if (sharedPreferences.getBoolean("isAgree", false)) {
            checkPermission()
        } else {
            FCLAlertDialog.Builder(this).apply {
                setCancelable(false)
                setAlertLevel(FCLAlertDialog.AlertLevel.ALERT)
                setMessage(getString(R.string.splash_agreement))
                setPositiveButton {
                    sharedPreferences.edit { putBoolean("isAgree", true) }
                    checkPermission()
                }
                setNegativeButton(getString(R.string.crash_reporter_close)) { finish() }
                create().show()
            }
        }
    }

    private fun checkPermission() {
        if (hasPermission()) {
            init()
            return
        }
        FCLAlertDialog.Builder(this).apply {
            setCancelable(false)
            setAlertLevel(FCLAlertDialog.AlertLevel.ALERT)
            setMessage(getString(R.string.splash_permission_msg))
            setPositiveButton { requestPermission() }
            setNegativeButton { finish() }
            create().show()
        }
    }

    private fun init() {
        lifecycleScope.launch {
            setStatus(getString(R.string.splash_status_prepare))
            setProgress(25f)
            async(Dispatchers.IO) {
                FCLPath.loadPaths(this@SplashActivity)
                Logging.start(Paths.get(FCLPath.LOG_DIR))
                initState()
            }.await()
            setProgress(60f)
            if (lwjgl && cacio && cacio17 && java8 && java17 && java21 && java25 && jna) {
                enterLauncher()
            } else {
                start()
            }
        }
    }

    fun start() {
        // 运行库缺失：显示原生安装页，隐藏三角洲风格的加载覆盖层
        listOf(binding.splashBrand, binding.splashTopRight, binding.splashStatus, binding.splashPercent).forEach {
            it.visibility = android.view.View.GONE
        }
        // init 协程可能在 Activity 转后台（onSaveInstanceState 之后）才恢复，Splash 流程无需保留事务状态，允许状态丢失。
        // 用户协议与隐私政策已在启动流程最前面确认，这里直接进入运行库安装
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(R.anim.frag_start_anim, R.anim.frag_stop_anim)
            .replace(R.id.fragment, RuntimeFragment::class.java, null)
            .commitAllowingStateLoss()
    }

    fun enterLauncher() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                RendererManager.init(this@SplashActivity)
                JavaManager.init()
                Controllers.init()
                runCatching { ConfigHolder.init() }.exceptionOrNull()?.let {
                    Logging.LOG.log(Level.WARNING, it.message)
                }
                if (System.currentTimeMillis() - sharedPreferences.getLong(
                        "clear_cache", 0L
                    ) >= 3 * 1000 * 60 * 60 * 24
                ) {
                    FileUtils.cleanDirectoryQuietly(File(FCLPath.CACHE_DIR).getParentFile())
                    sharedPreferences.edit {
                        putLong("clear_cache", System.currentTimeMillis())
                    }
                }
            }
            setStatus(getString(R.string.splash_status_launch))
            animateProgressToFull {
                maybeShowPalette {
                    promptDownloadIfNeeded { openMainOrLogin() }
                }
            }
        }
    }

    // ================= 棍木启动器：三角洲风格加载页 / 一键下载 =================

    private fun setupSplashUi() {
        binding.splashBrandTitle.text = AuthorConfig.title(this)
        binding.splashBrandSubtitle.text = AuthorConfig.subtitle(this)
        binding.splashVersion.text = AuthorConfig.version(this)
        setupSplashVideo()
        updateSplashMuteLabel()
        binding.splashMute.setOnClickListener {
            val next = !isSplashMuted()
            sharedPreferences.edit { putBoolean("videoBackgroundMuted", next) }
            applySplashMute()
        }
        setStatus(getString(R.string.splash_status_checking))
        setProgress(0f)
    }

    private fun setupSplashVideo() {
        try {
            binding.splashVideo.setVideoURI(
                Uri.parse("android.resource://$packageName/${R.raw.gunmu_default_wallpaper}")
            )
            binding.splashVideo.setOnPreparedListener { mp ->
                splashPlayer = mp
                mp.isLooping = true
                fitSplashVideo(mp.videoWidth, mp.videoHeight)
                applySplashMute()
                binding.splashVideo.start()
            }
            binding.splashVideo.setOnErrorListener { _, _, _ -> true }
        } catch (_: Exception) {
        }
    }

    private fun fitSplashVideo(videoWidth: Int, videoHeight: Int) {
        if (videoWidth <= 0 || videoHeight <= 0) return
        val dm = resources.displayMetrics
        val pw = dm.widthPixels
        val ph = dm.heightPixels
        val scale = maxOf(pw.toFloat() / videoWidth, ph.toFloat() / videoHeight)
        val lp = binding.splashVideo.layoutParams
        lp.width = (videoWidth * scale).toInt()
        lp.height = (videoHeight * scale).toInt()
        binding.splashVideo.layoutParams = lp
        binding.splashVideo.translationX = (pw - lp.width) / 2f
        binding.splashVideo.translationY = (ph - lp.height) / 2f
    }

    private fun isSplashMuted(): Boolean = sharedPreferences.getBoolean("videoBackgroundMuted", true)

    private fun updateSplashMuteLabel() {
        binding.splashMute.text =
            getString(if (isSplashMuted()) R.string.splash_mute_off else R.string.splash_mute_on)
    }

    private fun applySplashMute() {
        splashPlayer?.let {
            try {
                val vol = if (isSplashMuted()) 0f else 0.8f
                it.setVolume(vol, vol)
            } catch (_: Exception) {
                splashPlayer = null
            }
        }
        updateSplashMuteLabel()
    }

    private fun setStatus(text: String) {
        binding.splashStatus.text = text
    }

    private fun setProgress(value: Float) {
        binding.splashPercent.text = String.format(Locale.US, "%.1f%%", value.coerceIn(0f, 100f))
    }

    private fun animateProgressToFull(onEnd: () -> Unit) {
        if (progressAnimating) return
        progressAnimating = true
        val handler = Handler(Looper.getMainLooper())
        val start = System.currentTimeMillis()
        val duration = 650L
        val from = 60f
        val runnable = object : Runnable {
            override fun run() {
                val t = ((System.currentTimeMillis() - start).toFloat() / duration).coerceIn(0f, 1f)
                setProgress(from + (100f - from) * t)
                if (t < 1f) handler.postDelayed(this, 30L) else onEnd()
            }
        }
        handler.post(runnable)
    }

    private fun maybeShowPalette(next: () -> Unit) {
        if (!sharedPreferences.getBoolean("gunmu_palette_prompt", true)) {
            next()
            return
        }
        try {
            PaletteDialog.show(this) { next() }
        } catch (_: Exception) {
            next()
        }
    }

    private fun promptDownloadIfNeeded(onDone: () -> Unit) {
        val noGame = try {
            Profiles.getSelectedProfile().repository.getVersions().isEmpty()
        } catch (_: Exception) {
            false
        }
        if (!noGame) {
            onDone()
            return
        }
        FCLAlertDialog.Builder(this).apply {
            setCancelable(false)
            setAlertLevel(FCLAlertDialog.AlertLevel.INFO)
            setTitle(getString(R.string.splash_download_title))
            setMessage(getString(R.string.splash_download_message))
            setPositiveButton(getString(R.string.splash_download_yes)) { showVersionPicker(onDone) }
            setNegativeButton(getString(R.string.splash_download_later)) { onDone() }
            create().show()
        }
    }

    private fun showVersionPicker(onDone: () -> Unit) {
        setStatus(getString(R.string.splash_status_fetch_versions))
        try {
            val versionList = DownloadProviders.getDownloadProvider()
                .getVersionList(GameComponentType.GAME)
            val showList = {
                try {
                    val versions = versionList.getVersions("")
                        .filterIsInstance<ComponentRemoteVersion>()
                        .filter { it.getVersionType() == ComponentRemoteVersion.Type.RELEASE }
                        .sorted()
                        .map { it.getGameVersion() }
                        .distinct()
                        .take(120)
                    if (versions.isEmpty()) {
                        Toast.makeText(this, R.string.splash_download_failed, Toast.LENGTH_SHORT).show()
                        onDone()
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle(R.string.splash_choose_version)
                            .setSingleChoiceItems(versions.toTypedArray(), -1) { dialog, which ->
                                dialog.dismiss()
                                installVanillaVersion(versions[which], onDone)
                            }
                            .setNegativeButton(R.string.splash_download_later) { _, _ -> onDone() }
                            .setOnCancelListener { onDone() }
                            .show()
                    }
                } catch (_: Exception) {
                    onDone()
                }
            }
            if (versionList.isLoaded()) {
                showList()
            } else {
                versionList.refreshAsync("").whenComplete(Schedulers.androidUIThread()) { ex: Exception? ->
                    if (ex != null) {
                        Toast.makeText(this, R.string.splash_download_failed, Toast.LENGTH_SHORT).show()
                        onDone()
                    } else {
                        showList()
                    }
                }.start()
            }
        } catch (_: Exception) {
            onDone()
        }
    }

    private fun installVanillaVersion(versionId: String, onDone: () -> Unit) {
        try {
            val profile = Profiles.getSelectedProfile()
            val builder = profile.getDependency().gameBuilder()
            builder.name(versionId)
            builder.gameVersion(versionId)
            val task = builder.buildAsync()
            setStatus(getString(R.string.splash_download_installing))
            val pane = TaskDialog(this, TaskCancellationAction { dlg -> dlg.dismiss() })
            pane.setTitle(getString(R.string.splash_download_installing))
            Schedulers.androidUIThread().execute {
                val executor = task.executor(object : TaskListener() {
                    override fun onStop(success: Boolean, executor: TaskExecutor) {
                        Schedulers.androidUIThread().execute {
                            runCatching { pane.dismiss() }
                            if (isFinishing || isDestroyed) return@execute
                            if (success) {
                                runCatching {
                                    Profiles.getSelectedProfile().repository.refreshVersions()
                                    Profiles.getSelectedProfile().selectedVersion = versionId
                                }
                                FCLAlertDialog.Builder(this@SplashActivity).apply {
                                    setAlertLevel(FCLAlertDialog.AlertLevel.INFO)
                                    setCancelable(false)
                                    setMessage(getString(R.string.splash_download_done))
                                    setPositiveButton(getString(com.tungsten.fcl.R.string.dialog_positive)) { onDone() }
                                    create().show()
                                }
                            } else {
                                val e = executor.exception
                                if (e == null || e is java.util.concurrent.CancellationException) {
                                    // 用户点了任务框的取消按钮：不算失败，静默进入启动器
                                    Toast.makeText(this@SplashActivity, R.string.splash_download_cancelled, Toast.LENGTH_SHORT).show()
                                    onDone()
                                } else if (e != null) {
                                    runCatching {
                                        Logging.LOG.log(Level.WARNING, "Splash download Minecraft failed", e)
                                    }
                                    val detail = buildString {
                                        append(getString(R.string.splash_download_failed))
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
                                        append("\n")
                                        append(e.stackTrace.take(6).joinToString("\n") { "  at $it" })
                                    }
                                    FCLAlertDialog.Builder(this@SplashActivity).apply {
                                        setAlertLevel(FCLAlertDialog.AlertLevel.ALERT)
                                        setCancelable(false)
                                        setMessage(detail + "\n\n" + getString(R.string.splash_download_retry_hint))
                                        setPositiveButton(getString(R.string.splash_download_retry)) {
                                            installVanillaVersion(versionId, onDone)
                                        }
                                        setNegativeButton(getString(R.string.splash_download_later)) { onDone() }
                                        create().show()
                                    }
                                } else {
                                    onDone()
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
            Toast.makeText(this, getString(R.string.splash_download_failed) + ": " + e.message, Toast.LENGTH_LONG).show()
            onDone()
        }
    }

    private fun openMainOrLogin() {
        val noAccount = try {
            Accounts.getAccounts().isEmpty()
        } catch (_: Exception) {
            false
        }
        if (noAccount) {
            startActivity(
                Intent(this@SplashActivity, LoginActivity::class.java),
                ActivityOptionsCompat.makeCustomAnimation(this@SplashActivity, 0, 0).toBundle()
            )
        } else {
            startActivity(
                handleModpack(Intent(this@SplashActivity, MainActivity::class.java)),
                ActivityOptionsCompat.makeCustomAnimation(this@SplashActivity, 0, 0).toBundle()
            )
        }
        finish()
    }

    private fun handleModpack(newIntent: Intent): Intent {
        val intent = intent
        val action = intent.action
        val data = intent.data

        if (Intent.ACTION_VIEW == action && data != null) {
            try {
                val fileName = getFileName(this, data)
                val cacheFile = File(cacheDir, fileName)
                contentResolver.openInputStream(data)?.use { input ->
                    cacheFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                newIntent.putExtra("modpack_cache_path", cacheFile.absolutePath)
            } catch (e: Exception) {
                Logging.LOG.log(
                    Level.WARNING, "Failed to handle modpack intent: ${e.message}"
                )
            }
        }
        return newIntent
    }

    private fun requestPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = "package:$packageName".toUri()
                    startActivityForResult(this) {
                        checkPermission()
                    }
                }
            } catch (_: Exception) {
                startActivityForResult(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) {
                    checkPermission()
                }
            }
        } else {
            if (!ActivityCompat.shouldShowRequestPermissionRationale(
                    this, permission.WRITE_EXTERNAL_STORAGE
                ) || !ActivityCompat.shouldShowRequestPermissionRationale(
                    this, permission.READ_EXTERNAL_STORAGE
                )
            ) {
                requestPermissions(
                    arrayOf(
                        permission.WRITE_EXTERNAL_STORAGE, permission.READ_EXTERNAL_STORAGE
                    )
                ) {
                    checkPermission()
                }
            } else {
                Toast.makeText(this, R.string.splash_permission_settings_msg, Toast.LENGTH_LONG)
                    .show()
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = "package:$packageName".toUri()
                    startActivityForResult(this) {
                        checkPermission()
                    }
                }
            }
        }
    }

    private fun hasPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager()
        }
        return ContextCompat.checkSelfPermission(
            this, permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED && ContextCompat.checkSelfPermission(
            this, permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun initState() {
        try {
            lwjgl = RuntimeUtils.isLatest(
                FCLPath.LWJGL_DIR + "/3.3.3",
                "/assets/app_runtime/lwjgl/3.3.3"
            ) && RuntimeUtils.isLatest(
                FCLPath.LWJGL_DIR + "/3.4.1",
                "/assets/app_runtime/lwjgl/3.4.1"
            )
            cacio = RuntimeUtils.isLatest(
                FCLPath.CACIOCAVALLO_8_DIR, "/assets/app_runtime/caciocavallo"
            )
            cacio17 = RuntimeUtils.isLatest(
                FCLPath.CACIOCAVALLO_17_DIR, "/assets/app_runtime/caciocavallo17"
            )
            java8 = RuntimeUtils.isLatest(FCLPath.JAVA_8_PATH, "/assets/app_runtime/java/jre8")
            java17 = RuntimeUtils.isLatest(FCLPath.JAVA_17_PATH, "/assets/app_runtime/java/jre17")
            java21 = RuntimeUtils.isLatest(FCLPath.JAVA_21_PATH, "/assets/app_runtime/java/jre21")
            java25 = RuntimeUtils.isLatest(FCLPath.JAVA_25_PATH, "/assets/app_runtime/java/jre25")
            jna = RuntimeUtils.isLatest(FCLPath.JNA_PATH, "/assets/app_runtime/jna")
            val resolvFile = File(FCLPath.JAVA_PATH, "resolv.conf")
            val servers = buildSet {
                getSystemDnsServerAddresses()
                    // JNDI DNS 的 nameserver 解析无法处理裸 IPv6 地址，仅保留 IPv4
                    ?.filterNot { it.contains(':') }
                    ?.let { addAll(it) }

                // 按地区获取公共 DNS
                if (LocaleUtils.getSystemLocale().displayName != Locale.CHINA.displayName) {
                    add("1.1.1.1")
                    add("1.0.0.1")
                } else {
                    add("223.5.5.5")
                    add("119.29.29.29")
                }
            }
            Logging.LOG.log(Level.INFO, "Using DNS servers for game: $servers")
            val configText = servers.joinToString(separator = "\n") { "nameserver $it" }
            runCatching {
                // 配置文件不存在或内容不一致时覆写一次
                if (!resolvFile.exists() || resolvFile.readText().trim() != configText.trim()) {
                    resolvFile.writeText(configText)
                }
            }.onFailure {
                Logging.LOG.log(Level.WARNING, "Failed to create resolv.conf", it)
                resolvFile.delete()
            }
        } catch (e: IOException) {
            e.printStackTrace()
        }
    }
}
