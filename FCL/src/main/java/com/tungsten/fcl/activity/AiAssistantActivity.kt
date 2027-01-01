package com.tungsten.fcl.activity

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tungsten.fcl.R
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fcl.util.GunMuAiClient
import com.tungsten.fcl.util.GunMuAiContent
import com.tungsten.fclauncher.utils.FCLPath
import com.tungsten.fcllibrary.component.FCLActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * 棍木启动器 · AI 游戏助手：
 * 填写 OpenAI 兼容 API 后，支持找整合包（一键跳启动器真实搜索下载）、写指令（一键复制/返回游戏）、
 * 做建筑（分层彩色蓝图预览 + 自动生成 /fill /setblock 指令 + 导出 .mcfunction 文件）。
 */
class AiAssistantActivity : FCLActivity() {

    companion object {
        const val EXTRA_FROM_GAME = "from_game"
        private val idCounter = AtomicLong(1)
    }

    private data class ChatItem(
        val id: Long,
        val role: String,
        val raw: String,
        val isLoading: Boolean = false,
        val isError: Boolean = false
    )

    private var currentMode = "pack"
    private var fromGame = false
    @Volatile private var isGenerating = false
    @Volatile private var cancelRequested = false

    private lateinit var chatList: RecyclerView
    private lateinit var inputEdit: EditText
    private lateinit var sendBtn: TextView
    private lateinit var hintView: TextView
    private lateinit var adapter: ChatAdapter
    private val modeButtons = HashMap<String, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fromGame = intent.getBooleanExtra(EXTRA_FROM_GAME, false)
        setContentView(R.layout.activity_ai_assistant)

        findViewById<TextView>(R.id.ai_back).setOnClickListener {
            if (isGenerating) cancelGenerating()
            finish()
        }
        findViewById<TextView>(R.id.ai_api_btn).setOnClickListener { showApiDialog() }
        findViewById<TextView>(R.id.ai_clear_btn).setOnClickListener {
            if (isGenerating) return@setOnClickListener
            adapter.clear()
            addWelcome()
        }

        modeButtons["pack"] = findViewById(R.id.ai_mode_pack)
        modeButtons["cmd"] = findViewById(R.id.ai_mode_cmd)
        modeButtons["build"] = findViewById(R.id.ai_mode_build)
        modeButtons["chat"] = findViewById(R.id.ai_mode_chat)
        for ((mode, btn) in modeButtons) {
            btn.setOnClickListener { switchMode(mode) }
        }

        chatList = findViewById(R.id.ai_chat_list)
        inputEdit = findViewById(R.id.ai_input)
        sendBtn = findViewById(R.id.ai_send)
        hintView = findViewById(R.id.ai_hint)

        adapter = ChatAdapter()
        chatList.layoutManager = LinearLayoutManager(this)
        chatList.adapter = adapter

        sendBtn.setOnClickListener {
            if (isGenerating) cancelGenerating() else sendCurrentInput()
        }

        switchMode(if (fromGame) "cmd" else "pack")
        addWelcome()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundedBg(color: Int, radiusDp: Int, strokeColor: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != 0) setStroke(dp(1), strokeColor)
        }
    }

    private fun makeButton(text: String, primary: Boolean = false, onClick: (() -> Unit)? = null): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = if (primary) roundedBg(0xFF3B6CE0.toInt(), 9)
                else roundedBg(0xFF2E374B.toInt(), 9, 0x33FFFFFF)
            isClickable = true
            isFocusable = true
            if (onClick != null) setOnClickListener { onClick() }
        }
    }

    private fun switchMode(mode: String) {
        currentMode = mode
        for ((m, btn) in modeButtons) {
            if (m == mode) {
                btn.background = roundedBg(0xFF3B6CE0.toInt(), 10)
                btn.setTextColor(Color.WHITE)
                btn.setTypeface(null, android.graphics.Typeface.BOLD)
            } else {
                btn.background = roundedBg(0x88222A3A.toInt(), 10, 0x22FFFFFF)
                btn.setTextColor(0xCCFFFFFF.toInt())
                btn.setTypeface(null, android.graphics.Typeface.NORMAL)
            }
        }
        inputEdit.setHint(getString(when (mode) {
            "pack" -> R.string.ai_input_hint_pack
            "cmd" -> R.string.ai_input_hint_cmd
            "build" -> R.string.ai_input_hint_build
            else -> R.string.ai_input_hint
        }))
        refreshHint()
    }

    private fun currentVersionLabel(): String {
        return runCatching { Profiles.getSelectedProfile().selectedVersion }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: "未选择"
    }

    private fun refreshHint() {
        val cfg = GunMuAiClient.loadConfig(this)
        val modelText = if (cfg.apiKey.isBlank()) getString(R.string.ai_status_no_key)
            else "模型：${cfg.model}"
        val desc = getString(when (currentMode) {
            "pack" -> R.string.ai_mode_desc_pack
            "cmd" -> R.string.ai_mode_desc_cmd
            "build" -> R.string.ai_mode_desc_build
            else -> R.string.ai_mode_desc_chat
        })
        hintView.text = "$desc  |  当前游戏版本：${currentVersionLabel()}  |  $modelText"
    }

    private fun addWelcome() {
        val text = when (currentMode) {
            "pack" -> "你好！我是 AI 游戏助手。告诉我你喜欢什么玩法（例如：「适合手机流畅玩的科技生存整合包，1.20.1」「像 RLCraft 那样难但别太虐的包」），我会帮你挑真实存在的整合包，点下方按钮直接跳到启动器里搜索下载。"
            "cmd" -> "我是你的 MC 指令助手。直接说要什么指令（例如：「给我一把锋利 5 抢夺 3 的下界合金剑」「在主城周围下雨变晴天」「召唤一只骑猪的僵尸」），我会按版本写好可复制的指令，点「复制并返回游戏」就能回游戏粘贴。"
            "build" -> "我是你的 MC 建筑设计师。描述想要的建筑（例如：「帮我设计一个 11x11 的 HIM 神殿，黑曜石配金块和荧石」「做一个 7x7 两层小木屋带阳台」），我会给出建材清单、可切换图层的彩色分层蓝图，以及可直接复制的 /fill、/setblock 建造指令。"
            else -> "有什么关于 Minecraft 的问题都可以问我：合成表、附魔搭配、红石、游戏机制、整合包、指令、建筑都行。"
        }
        adapter.append(ChatItem(idCounter.getAndIncrement(), "assistant", text))
        scrollBottom()
    }

    private fun sendCurrentInput() {
        val text = inputEdit.text?.toString()?.trim().orEmpty()
        if (text.isEmpty() || isGenerating) return
        val cfg = GunMuAiClient.loadConfig(this)
        if (cfg.apiKey.isBlank()) {
            Toast.makeText(this, R.string.ai_need_key_first, Toast.LENGTH_LONG).show()
            showApiDialog()
            return
        }

        inputEdit.setText("")
        adapter.append(ChatItem(idCounter.getAndIncrement(), "user", text))
        val loadingId = idCounter.getAndIncrement()
        adapter.append(ChatItem(loadingId, "assistant", "", isLoading = true))
        scrollBottom()

        // 组装历史（排除加载中/报错项，截断历史超长回复以节省 token）
        val history = ArrayList<Pair<String, String>>()
        for (item in adapter.snapshot()) {
            if (item.isLoading || item.isError) continue
            if (item.role != "user" && item.role != "assistant") continue
            val content = if (item.role == "assistant") {
                item.raw.replace(Regex("```blueprint[\\s\\S]*?```"), "[已生成分层建筑蓝图]").let {
                    if (it.length > 1800) it.substring(0, 1800) + "..." else it
                }
            } else item.raw
            history.add(item.role to content)
        }
        val sysPrompt = GunMuAiClient.systemPrompt(currentMode, currentVersionLabel())
        cancelRequested = false
        isGenerating = true
        sendBtn.text = getString(R.string.ai_stop)

        Thread {
            try {
                val reply = GunMuAiClient.chat(cfg, sysPrompt, history)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    adapter.removeById(loadingId)
                    if (!cancelRequested) {
                        adapter.append(ChatItem(idCounter.getAndIncrement(), "assistant", reply))
                    }
                    finishGenerating()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    adapter.removeById(loadingId)
                    if (!cancelRequested) {
                        val msg = e.message ?: e.javaClass.simpleName
                        adapter.append(ChatItem(
                            idCounter.getAndIncrement(),
                            "assistant",
                            "请求失败：$msg\n\n排查建议：1. 检查 API Key 是否填对、账户是否有余额；2. Base URL 是否正确；3. 网络是否能连到该服务商（国内直连 OpenAI 通常不通，可换 DeepSeek / Kimi / 智谱等）。\n点右上角「API 设置」可修改并测试连接。",
                            isError = true
                        ))
                    }
                    finishGenerating()
                }
            }
        }.start()
    }

    private fun cancelGenerating() {
        cancelRequested = true
        GunMuAiClient.cancelActive()
    }

    private fun finishGenerating() {
        isGenerating = false
        sendBtn.text = getString(R.string.ai_send)
        scrollBottom()
    }

    private fun scrollBottom() {
        if (adapter.itemCount > 0) {
            chatList.post { chatList.scrollToPosition(adapter.itemCount - 1) }
        }
    }

    override fun onDestroy() {
        if (isGenerating) GunMuAiClient.cancelActive()
        super.onDestroy()
    }

    private fun copyText(label: String, text: String, toastMsg: String? = null) {
        runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            if (toastMsg != null) Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "复制失败，请长按文字手动选择复制", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyAndReturn(text: String) {
        copyText("MC指令", text)
        Toast.makeText(this, "已复制指令并返回游戏，打开聊天框粘贴即可（长指令请用命令方块）", Toast.LENGTH_LONG).show()
        finish()
    }

    private fun openModpackSearch(keyword: String) {
        val main = runCatching { MainActivity.getInstance() }.getOrNull()
        if (main != null) {
            val ok = runCatching {
                main.uiManager.switchUI(main.uiManager.downloadUI)
                main.uiManager.downloadUI.showModpackSearch(keyword)
            }.isSuccess
            if (ok) {
                copyText("整合包关键词", keyword)
                runCatching {
                    startActivity(
                        Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                }
                Toast.makeText(this, "已跳转到整合包搜索：$keyword", Toast.LENGTH_SHORT).show()
                finish()
                return
            }
        }
        copyText("整合包关键词", keyword)
        Toast.makeText(this, "已复制关键词「$keyword」，请回到启动器「下载 → 整合包」粘贴搜索", Toast.LENGTH_LONG).show()
    }

    // ---------------- API 设置弹窗 ----------------

    private fun showApiDialog() {
        val current = GunMuAiClient.loadConfig(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(4))
        }
        val scroll = ScrollView(this).apply { addView(container) }

        fun label(t: String) {
            container.addView(TextView(this).apply {
                text = t
                textSize = 12f
                setTextColor(Color.DKGRAY)
                setPadding(0, dp(8), 0, dp(3))
            })
        }

        label("服务商预设（选择后自动填 Base URL 和默认模型，也可下方手改）")
        val spinner = Spinner(this)
        val labels = GunMuAiClient.PRESETS.map { it.label }
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        container.addView(spinner)

        label("Base URL（支持带 /v1 的地址或直接填完整的 .../chat/completions）")
        val urlEdit = EditText(this).apply {
            setText(current.baseUrl)
            setSingleLine(true)
            textSize = 13f
        }
        container.addView(urlEdit)

        label("API Key")
        val keyEdit = EditText(this).apply {
            setText(current.apiKey)
            setSingleLine(true)
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = PasswordTransformationMethod.getInstance()
            hint = "sk-..."
        }
        container.addView(keyEdit)

        val showKeyBox = CheckBox(this).apply {
            text = "显示 API Key"
            textSize = 12f
            setOnCheckedChangeListener { _, checked ->
                keyEdit.transformationMethod = if (checked) HideReturnsTransformationMethod.getInstance()
                    else PasswordTransformationMethod.getInstance()
                keyEdit.setSelection(keyEdit.text.length)
            }
        }
        container.addView(showKeyBox)

        label("模型名称 Model（须与该服务商控制台支持的模型名一致）")
        val modelEdit = EditText(this).apply {
            setText(current.model)
            setSingleLine(true)
            textSize = 13f
        }
        container.addView(modelEdit)

        var suppressPreset = true
        spinner.setSelection(0)
        spinner.post { suppressPreset = false }
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressPreset) return
                val p = GunMuAiClient.PRESETS[position]
                if (p.baseUrl.isNotBlank()) {
                    urlEdit.setText(p.baseUrl)
                    modelEdit.setText(p.model)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val testBtn = makeButton("测试当前填写的 API 是否能连通", primary = false)
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.setMargins(0, dp(12), 0, dp(4))
        testBtn.layoutParams = lp
        testBtn.setOnClickListener {
            val cfg = GunMuAiClient.AiConfig(urlEdit.text.toString(), keyEdit.text.toString(), modelEdit.text.toString())
            if (cfg.apiKey.isBlank()) {
                Toast.makeText(this, "请先填写 API Key", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            testBtn.text = "正在测试连接（最多等 30 秒）..."
            testBtn.isClickable = false
            Thread {
                val result = runCatching {
                    val r = GunMuAiClient.chat(cfg, "你是连通性测试助手。", listOf("user" to "只回复两个字：正常"), maxTokens = 32)
                    "连接成功！\n模型「${cfg.model}」回复：$r\n\n（提示：测试通过后记得点下方「保存」）"
                }.getOrElse { "连接失败：\n${it.message ?: it.javaClass.simpleName}" }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    testBtn.text = "测试当前填写的 API 是否能连通"
                    testBtn.isClickable = true
                    AlertDialog.Builder(this)
                        .setTitle("API 连接测试")
                        .setMessage(result)
                        .setPositiveButton("知道了", null)
                        .show()
                }
            }.start()
        }
        container.addView(testBtn)

        AlertDialog.Builder(this)
            .setTitle(R.string.ai_api_settings)
            .setView(scroll)
            .setPositiveButton("保存") { _, _ ->
                GunMuAiClient.saveConfig(this, GunMuAiClient.AiConfig(urlEdit.text.toString(), keyEdit.text.toString(), modelEdit.text.toString()))
                refreshHint()
                Toast.makeText(this, R.string.ai_config_saved, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.dialog_negative, null)
            .show()
    }

    // ---------------- 消息列表与卡片渲染 ----------------

    private inner class ChatAdapter : RecyclerView.Adapter<ChatAdapter.Holder>() {
        private val items = ArrayList<ChatItem>()
        private val layerMap = HashMap<Long, Int>()
        private val batchMap = HashMap<Long, Int>()

        init {
            setHasStableIds(true)
        }

        fun snapshot(): List<ChatItem> = ArrayList(items)

        fun append(item: ChatItem) {
            items.add(item)
            notifyItemInserted(items.size - 1)
        }

        fun removeById(id: Long) {
            val idx = items.indexOfFirst { it.id == id }
            if (idx >= 0) {
                items.removeAt(idx)
                notifyItemRemoved(idx)
            }
        }

        fun clear() {
            items.clear()
            layerMap.clear()
            batchMap.clear()
            notifyDataSetChanged()
        }

        // 注意：itemView 必须是没有父容器的顶层 View（outer），不能传已经 addView 到 outer 里的 bubble，
        // 否则 RecyclerView 会抛 IllegalStateException: ViewHolder views must not be attached when created。
        inner class Holder(val bubble: LinearLayout, val outer: FrameLayout) : RecyclerView.ViewHolder(outer)

        override fun getItemCount(): Int = items.size

        override fun getItemId(position: Int): Long = items[position].id

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val outer = FrameLayout(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setPadding(dp(8), dp(4), dp(8), dp(4))
            }
            val bubble = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = FrameLayout.LayoutParams(
                    (parent.resources.displayMetrics.widthPixels * 0.78f).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            outer.addView(bubble)
            return Holder(bubble, outer)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val b = holder.bubble
            b.removeAllViews()
            b.background = when {
                item.role == "user" -> roundedBg(0xD93462B8.toInt(), 12)
                item.isError -> roundedBg(0xD94A242C.toInt(), 12, 0x44FF8888)
                else -> roundedBg(0xE61B2130.toInt(), 12, 0x1EFFFFFF)
            }
            val lp = b.layoutParams as FrameLayout.LayoutParams
            lp.gravity = if (item.role == "user") Gravity.END or Gravity.TOP else Gravity.START or Gravity.TOP
            b.layoutParams = lp
            b.setOnLongClickListener {
                copyText("AI消息", item.raw, "已复制该条消息全文")
                true
            }

            if (item.isLoading) {
                b.addView(TextView(this@AiAssistantActivity).apply {
                    text = "AI 正在思考中，请稍候…（点右下角「停止」可取消）"
                    textSize = 13f
                    setTextColor(0xFFB8D0FF.toInt())
                })
                return
            }

            val segments = GunMuAiContent.parseAssistant(item.raw)
            segments.forEachIndexed { idx, seg ->
                when (seg.kind) {
                    GunMuAiContent.KIND_COMMAND -> addCommandCard(b, item.id, idx, seg)
                    GunMuAiContent.KIND_MODPACK -> addModpackCard(b, seg)
                    GunMuAiContent.KIND_BLUEPRINT -> seg.blueprint?.let { addBlueprintCard(b, item.id, idx, it) }
                        ?: addText(b, seg.text, item.role == "user")
                    else -> addText(b, seg.text, item.role == "user")
                }
            }
        }

        private fun addText(parent: LinearLayout, text: String, isUser: Boolean) {
            parent.addView(TextView(this@AiAssistantActivity).apply {
                this.text = GunMuAiContent.formatInline(text)
                textSize = 14f
                setTextColor(if (isUser) Color.WHITE else 0xFFF0F3F8.toInt())
                setLineSpacing(dp(2).toFloat(), 1.0f)
                setTextIsSelectable(true)
            })
        }

        private fun addCommandCard(parent: LinearLayout, itemId: Long, segIdx: Int, seg: GunMuAiContent.Segment) {
            val card = LinearLayout(this@AiAssistantActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(0xFF0F131B.toInt(), 10, 0x33FFFFFF)
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.setMargins(0, dp(8), 0, dp(4))
            card.layoutParams = lp

            val cmds = seg.commands
            val body = cmds.joinToString("\n")
            card.addView(TextView(this@AiAssistantActivity).apply {
                text = body
                textSize = 13f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(0xFF9EEFB4.toInt())
                setTextIsSelectable(true)
            })

            val tooLong = cmds.filter { it.length > 255 }
            if (tooLong.isNotEmpty()) {
                card.addView(TextView(this@AiAssistantActivity).apply {
                    text = "提示：有 ${tooLong.size} 条指令超过聊天框 256 字上限，请放到命令方块里执行（可分批复制后逐条粘进命令方块）。"
                    textSize = 11f
                    setTextColor(0xFFFFD166.toInt())
                    setPadding(0, dp(6), 0, 0)
                })
            }

            val btnRow = LinearLayout(this@AiAssistantActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val rowLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            btnRow.addView(makeButton("复制全部指令", primary = true) {
                copyText("MC指令", body, "已复制 ${cmds.size} 条指令")
            }.apply { layoutParams = rowLp })

            if (fromGame) {
                btnRow.addView(makeButton("复制并返回游戏", primary = false) {
                    copyAndReturn(body)
                }.apply {
                    val m = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    m.setMargins(dp(8), 0, 0, 0)
                    layoutParams = m
                })
            }

            card.addView(btnRow)

            // 分批复制（手机聊天框一次粘一条最方便）
            val key = itemId * 1000 + segIdx
            val batchStatus = TextView(this@AiAssistantActivity).apply {
                textSize = 11f
                setTextColor(0xFFB0BEC5.toInt())
                setPadding(0, dp(4), 0, 0)
            }
            val batchBtn = makeButton("分批复制（每次 1 条，方便逐条粘贴）") {
                if (cmds.isEmpty()) {
                    Toast.makeText(this@AiAssistantActivity, "当前没有可复制的指令", Toast.LENGTH_SHORT).show()
                    return@makeButton
                }
                val cursor = (batchMap[key] ?: 0) % cmds.size
                copyText("MC指令", cmds[cursor])
                val next = (cursor + 1) % cmds.size
                batchMap[key] = next
                batchStatus.text = "刚复制第 ${cursor + 1}/${cmds.size} 条（再次点击继续复制第 ${next + 1} 条）"
                Toast.makeText(this@AiAssistantActivity, "第 ${cursor + 1}/${cmds.size} 条：已复制", Toast.LENGTH_SHORT).show()
            }
            batchBtn.setPadding(dp(10), dp(6), dp(10), dp(6))
            card.addView(batchBtn)
            card.addView(batchStatus)
            parent.addView(card)
        }

        private fun addModpackCard(parent: LinearLayout, seg: GunMuAiContent.Segment) {
            val card = LinearLayout(this@AiAssistantActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(0xFF162B26.toInt(), 10, 0x444CAF50)
                setPadding(dp(10), dp(8), dp(10), dp(10))
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.setMargins(0, dp(8), 0, dp(4))
            card.layoutParams = lp

            card.addView(TextView(this@AiAssistantActivity).apply {
                text = "点下面按钮直接跳转到启动器「整合包」真实搜索页，看中后一键下载："
                textSize = 12f
                setTextColor(0xFFA5D6A7.toInt())
            })
            for (kw in seg.keywords) {
                val btn = makeButton("去搜索并下载：$kw", primary = true) { openModpackSearch(kw) }
                btn.textSize = 13f
                val blp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                blp.setMargins(0, dp(6), 0, 0)
                btn.layoutParams = blp
                card.addView(btn)
            }
            parent.addView(card)
        }

        private fun addBlueprintCard(parent: LinearLayout, itemId: Long, segIdx: Int, bp: GunMuAiContent.Blueprint) {
            val commands by lazy(LazyThreadSafetyMode.NONE) { bp.buildCommands(false) }
            // 含空气的指令条数可能上万，不要在列表绑定时在 UI 线程预生成，点击按钮时才算
            val airCommands by lazy(LazyThreadSafetyMode.NONE) { bp.buildCommands(true) }

            val card = LinearLayout(this@AiAssistantActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(0xFF101620.toInt(), 10, 0x44FFFFFF)
                setPadding(dp(10), dp(8), dp(10), dp(10))
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.setMargins(0, dp(8), 0, dp(4))
            card.layoutParams = lp

            val title = TextView(this@AiAssistantActivity).apply {
                text = "建筑蓝图  ·  宽 ${bp.width} × 深 ${bp.depth} × 高 ${bp.height} 层"
                textSize = 13f
                setTextColor(Color.WHITE)
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            card.addView(title)

            val key = itemId * 1000 + segIdx
            var currentLayer = (layerMap[key] ?: 0).coerceIn(0, bp.height - 1)

            val canvasView = BlueprintCanvasView(this@AiAssistantActivity, bp).apply { this.layerIndex = currentLayer }
            val canvasLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            canvasLp.setMargins(0, dp(8), 0, dp(4))
            canvasView.layoutParams = canvasLp
            card.addView(canvasView)

            val layerLabel = TextView(this@AiAssistantActivity).apply {
                textSize = 12f
                setTextColor(0xFFB8D0FF.toInt())
                gravity = Gravity.CENTER
            }
            fun updateLayerLabel() {
                layerLabel.text = "当前第 ${currentLayer + 1} / ${bp.height} 层（从下往上搭，本层全部搭完再点下一层）"
                canvasView.layerIndex = currentLayer
                canvasView.invalidate()
                layerMap[key] = currentLayer
            }
            updateLayerLabel()

            val layerBar = LinearLayout(this@AiAssistantActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val prevBtn = makeButton("上一层") {
                if (currentLayer > 0) { currentLayer--; updateLayerLabel() }
            }
            val nextBtn = makeButton("下一层") {
                if (currentLayer < bp.height - 1) { currentLayer++; updateLayerLabel() }
            }
            layerBar.addView(prevBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(0, 0, dp(4), 0) })
            layerBar.addView(layerLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2.4f))
            layerBar.addView(nextBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(4), 0, 0, 0) })
            card.addView(layerBar)

            // 图例（颜色块 + 方块中文名 + 字符）
            val legendContainer = LinearLayout(this@AiAssistantActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(4), 0, 0)
            }
            val entries = bp.usedLegendEntries()
            val sb = StringBuilder("本图用到的方块：\n")
            for ((ch, id) in entries) {
                sb.append("[$ch]  ${GunMuAiContent.shortBlockName(id)}  ($id)\n")
            }
            legendContainer.addView(TextView(this@AiAssistantActivity).apply {
                text = sb.toString().trimEnd()
                textSize = 11f
                setTextColor(0xFFC9D1D9.toInt())
            })
            card.addView(legendContainer)

            val airCheck = CheckBox(this@AiAssistantActivity).apply {
                text = "指令中同时填充空气（会清理内部空间，默认关闭只放实体方块）"
                textSize = 11f
                setTextColor(0xFFCFD8DC.toInt())
                isChecked = false
            }
            card.addView(airCheck)

            val cmdInfo = TextView(this@AiAssistantActivity).apply {
                text = "已生成 ${commands.size} 条建造指令（不含空气；勾选下方选项可按需生成填充空气的指令）。坐标以你站位为第 1 层起点（向东 +X、向南 +Z、向上 +Y）。"
                textSize = 11f
                setTextColor(0xFFB0BEC5.toInt())
            }
            card.addView(cmdInfo)

            val bkey = key + 77
            val batchTip = TextView(this@AiAssistantActivity).apply {
                textSize = 11f
                setTextColor(0xFFFFD166.toInt())
            }
            card.addView(makeButton("复制下一批（每次 8 条，去聊天框逐条发）") {
                val list = if (airCheck.isChecked) airCommands else commands
                if (list.isEmpty()) {
                    Toast.makeText(this@AiAssistantActivity, "当前没有可复制的指令", Toast.LENGTH_SHORT).show()
                    return@makeButton
                }
                val start = (batchMap[bkey] ?: 0) % list.size
                val end = minOf(start + 8, list.size)
                val slice = list.subList(start, end).joinToString("\n")
                copyText("建造指令", slice)
                val next = if (end >= list.size) 0 else end
                batchMap[bkey] = next
                batchTip.text = "已复制第 ${start + 1}~$end 条 / 共 ${list.size} 条" + if (next == 0) "（已全部复制完，再点从头开始）" else "（再点继续复制第 ${next + 1} 条起）"
                Toast.makeText(this@AiAssistantActivity, "已复制第 ${start + 1}~$end 条，请到聊天框粘贴", Toast.LENGTH_SHORT).show()
            })

            val actionRow1 = LinearLayout(this@AiAssistantActivity).apply { orientation = LinearLayout.HORIZONTAL }
            actionRow1.addView(makeButton("复制全部指令", primary = true) {
                val list = if (airCheck.isChecked) airCommands else commands
                copyText("建造指令", list.joinToString("\n"), "已复制全部 ${list.size} 条指令（超过256字请用命令方块）")
            })
            if (fromGame) {
                actionRow1.addView(makeButton("复制并返回游戏") {
                    val list = if (airCheck.isChecked) airCommands else commands
                    copyAndReturn(list.joinToString("\n"))
                })
            }
            card.addView(actionRow1)

            card.addView(makeButton("保存为 .mcfunction 指令文件") {
                val list = if (airCheck.isChecked) airCommands else commands
                val file = saveBlueprintCommands(bp, list)
                if (file != null) {
                    AlertDialog.Builder(this@AiAssistantActivity)
                        .setTitle("已保存指令文件")
                        .setMessage("文件位置：\n${file.absolutePath}\n\n共 ${list.size} 条指令。可用支持 mcfunction 的工具或数据包执行，也可以打开文件分批复制指令。")
                        .setPositiveButton("复制文件路径") { _, _ ->
                            copyText("路径", file.absolutePath, "已复制文件路径")
                        }
                        .setNegativeButton("关闭", null)
                        .show()
                } else {
                    Toast.makeText(this@AiAssistantActivity, "保存失败，请改用「复制全部指令」", Toast.LENGTH_SHORT).show()
                }
            })
            card.addView(batchTip)

            parent.addView(card)
        }
    }

    private fun saveBlueprintCommands(bp: GunMuAiContent.Blueprint, commands: List<String>): File? {
        val stamp = SimpleDateFormat("MMdd_HHmmss", Locale.US).format(Date())
        val header = buildString {
            appendLine("# GunMu AI 建筑蓝图")
            appendLine("# 尺寸: ${bp.width} x ${bp.depth} x ${bp.height}（宽x深x高）")
            appendLine("# 站在起点方块位置执行，坐标从 ~ ~ ~ 开始")
        }
        val body = commands.joinToString("\n")
        val content = "$header$body\n"

        val dirs = ArrayList<File>()
        runCatching { dirs.add(File(File(FCLPath.SHARED_COMMON_DIR).parentFile, "AI_Builds")) }
        dirs.add(File(getExternalFilesDir(null) ?: filesDir, "AI_Builds"))

        for (dir in dirs) {
            try {
                if (!dir.exists()) dir.mkdirs()
                val f = File(dir, "gunmu_build_${bp.width}x${bp.depth}_${stamp}.mcfunction")
                f.writeText(content, Charsets.UTF_8)
                if (f.exists() && f.length() > 0) return f
            } catch (_: Exception) {
            }
        }
        return null
    }

    /** 分层蓝图 2D 网格绘制视图 */
    private class BlueprintCanvasView(context: Context, private val bp: GunMuAiContent.Blueprint) : View(context) {
        var layerIndex: Int = 0
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val linePaint = Paint().apply {
            color = Color.parseColor("#44FFFFFF")
            strokeWidth = 1.5f
            style = Paint.Style.STROKE
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
        }

        private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            if (w <= 0) {
                setMeasuredDimension(dp(240), dp(180))
                return
            }
            val h = (w.toFloat() * bp.depth / bp.width).toInt().coerceIn(dp(130), dp(320))
            setMeasuredDimension(w, h)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (bp.width <= 0 || bp.depth <= 0) return
            val y = layerIndex.coerceIn(0, bp.height - 1)
            val cell = minOf(width.toFloat() / bp.width, height.toFloat() / bp.depth)
            val startX = (width - cell * bp.width) / 2f
            val startY = (height - cell * bp.depth) / 2f

            canvas.drawColor(Color.parseColor("#0B0F17"))

            for (z in 0 until bp.depth) {
                for (x in 0 until bp.width) {
                    val id = bp.blockAt(x, y, z)
                    val color = GunMuAiContent.colorForBlock(id)
                    fillPaint.color = color
                    val l = startX + x * cell
                    val t = startY + z * cell
                    canvas.drawRect(l, t, l + cell, t + cell, fillPaint)
                    canvas.drawRect(l, t, l + cell, t + cell, linePaint)

                    if (id != "minecraft:air" && cell >= dp(15)) {
                        val ch = bp.charAt(x, y, z).toString()
                        val luminance = 0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)
                        textPaint.color = if (luminance > 140) Color.BLACK else Color.WHITE
                        textPaint.textSize = (cell * 0.52f).coerceAtMost(dp(14).toFloat())
                        val ty = t + cell / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
                        canvas.drawText(ch, l + cell / 2f, ty, textPaint)
                    }
                }
            }
        }
    }
}
