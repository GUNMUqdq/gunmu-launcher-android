package com.tungsten.fcl.util

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * 棍木启动器 · AI 游戏助手网络客户端（OpenAI 兼容 /chat/completions 协议）。
 * 支持 DeepSeek、Kimi、智谱、通义千问、硅基流动、OpenAI、OpenRouter 等任何兼容接口。
 */
object GunMuAiClient {
    private const val PREFS = "ai_assistant"

    data class Preset(val label: String, val baseUrl: String, val model: String)

    val PRESETS = listOf(
        Preset("DeepSeek（推荐，便宜好用）", "https://api.deepseek.com/v1", "deepseek-chat"),
        Preset("Moonshot Kimi", "https://api.moonshot.cn/v1", "moonshot-v1-8k"),
        Preset("智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash"),
        Preset("通义千问 Qwen", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"),
        Preset("硅基流动 SiliconFlow", "https://api.siliconflow.cn/v1", "deepseek-ai/DeepSeek-V3"),
        Preset("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
        Preset("OpenRouter", "https://openrouter.ai/api/v1", "deepseek/deepseek-chat"),
        Preset("自定义接口", "", ""),
    )

    data class AiConfig(val baseUrl: String, val apiKey: String, val model: String)

    @Volatile
    private var activeConnection: HttpURLConnection? = null

    fun loadConfig(context: Context): AiConfig {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return AiConfig(
            baseUrl = sp.getString("base_url", null)?.takeIf { it.isNotBlank() } ?: PRESETS[0].baseUrl,
            apiKey = sp.getString("api_key", "") ?: "",
            model = sp.getString("model", null)?.takeIf { it.isNotBlank() } ?: PRESETS[0].model
        )
    }

    fun saveConfig(context: Context, config: AiConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("base_url", config.baseUrl.trim())
            .putString("api_key", config.apiKey.trim())
            .putString("model", config.model.trim())
            .apply()
    }

    fun buildEndpoint(baseUrl: String): String {
        var u = baseUrl.trim().trimEnd('/')
        if (u.endsWith("/chat/completions", ignoreCase = true)) return u
        return "$u/chat/completions"
    }

    fun cancelActive() {
        runCatching { activeConnection?.disconnect() }
        activeConnection = null
    }

    /** messages: List of (role, content)，role 为 user 或 assistant */
    @Throws(IOException::class)
    fun chat(config: AiConfig, systemPrompt: String, messages: List<Pair<String, String>>, maxTokens: Int = 4096): String {
        val endpoint = buildEndpoint(config.baseUrl)
        val body = JsonObject()
        body.addProperty("model", config.model)
        val arr = JsonArray()
        arr.add(JsonObject().apply {
            addProperty("role", "system")
            addProperty("content", systemPrompt)
        })
        for ((role, content) in messages) {
            arr.add(JsonObject().apply {
                addProperty("role", role)
                addProperty("content", content)
            })
        }
        body.add("messages", arr)
        body.addProperty("temperature", 0.7)
        body.addProperty("max_tokens", maxTokens)
        body.addProperty("stream", false)

        val bytes = body.toString().toByteArray(StandardCharsets.UTF_8)
        val url = URL(endpoint)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 180000
            doOutput = true
            doInput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
        }
        activeConnection = conn
        try {
            conn.outputStream.use { os: OutputStream -> os.write(bytes) }
            val code = conn.responseCode
            val rawStream = if (code in 200..299) conn.inputStream
                else (conn.errorStream ?: runCatching { conn.inputStream }.getOrNull())
            val text = if (rawStream != null) {
                BufferedReader(InputStreamReader(rawStream, StandardCharsets.UTF_8)).use { it.readText() }
            } else ""
            if (code !in 200..299) {
                throw IOException("HTTP $code：${extractError(text)}")
            }
            val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
                ?: throw IOException("返回内容不是有效 JSON：${text.take(160)}")
            if (root.has("error") && root.get("error").isJsonObject) {
                throw IOException("接口报错：${extractError(text)}")
            }
            val choices = root.getAsJsonArray("choices")
            if (choices == null || choices.size() == 0) {
                throw IOException("接口未返回结果：${text.take(160)}")
            }
            val message = choices[0].asJsonObject.getAsJsonObject("message")
                ?: throw IOException("返回缺少 message 字段")
            val contentEl = message.get("content")
            val result = when {
                contentEl == null || contentEl.isJsonNull -> ""
                contentEl.isJsonPrimitive -> contentEl.asString
                contentEl.isJsonArray -> {
                    val sb = StringBuilder()
                    for (e in contentEl.asJsonArray) {
                        if (e.isJsonObject && e.asJsonObject.has("text")) {
                            sb.append(e.asJsonObject.get("text").asString)
                        } else if (e.isJsonPrimitive) {
                            sb.append(e.asString)
                        }
                    }
                    sb.toString()
                }
                else -> ""
            }.trim()
            if (result.isEmpty()) throw IOException("模型返回了空内容，请重试或换用非纯推理模型（如 deepseek-chat）")
            return result
        } finally {
            activeConnection = null
            runCatching { conn.disconnect() }
        }
    }

    private fun extractError(raw: String): String {
        return runCatching {
            val obj = JsonParser.parseString(raw).asJsonObject
            val err = obj.get("error")
            when {
                err != null && err.isJsonObject && err.asJsonObject.has("message") -> err.asJsonObject.get("message").asString
                err != null && err.isJsonPrimitive -> err.asString
                obj.has("message") -> obj.get("message").asString
                else -> raw.take(240)
            }
        }.getOrDefault(raw.take(240))
    }

    fun systemPrompt(mode: String, gameVersion: String?): String {
        val ver = gameVersion?.takeIf { it.isNotBlank() } ?: "未知（未选择具体版本）"
        val common = """
你是「棍木启动器」内置的 AI 游戏助手，服务对象是使用手机/平板触屏玩 Minecraft Java 版（FCL/棍木启动器）的玩家。
玩家当前启动器选择的游戏版本标识：$ver（若用户指定了别的版本，以用户指定为准）。
回答一律使用简体中文，语气直接实用、不啰嗦，少用花哨排比。关键步骤分点说明。
""".trimIndent()

        return when (mode) {
            "pack" -> common + "\n\n" + """
【当前模式：找整合包】
1. 根据玩家的喜好（科技、魔法、冒险、生存、肉鸽、光影、养老、整合包难度、期望 MC 版本等）推荐 3~5 个真实存在、能在 CurseForge 或 Modrinth 搜索到的知名整合包，不要编造不存在的名字。
2. 每个整合包用一小段说明：核心玩法亮点、MC 版本与加载器（Forge / NeoForge / Fabric）、难度与模组量、在手机触屏上的流畅度建议（模组特别多的重包提醒手机可能会卡或内存不够）。
3. 推荐完不要只写名字，必须另外给玩家可执行的操作指引（例如点下方搜索按钮直接跳转到启动器下载页搜索并安装）。
4. 回复的最末尾必须单独附上一个固定格式的代码块，里面每行写一个用于在 CurseForge/Modrinth 精确搜索的英文关键词（用官方英文名，最多 5 行，不要序号、不要解释），格式如下：
```modpack
Better MC
Prominence II
```
""".trimIndent()

            "cmd" -> common + "\n\n" + """
【当前模式：写指令】
1. 你是 Minecraft Java 版指令专家，精通 1.12~1.21+ 指令语法。务必注意版本差异：
   - 1.20.5 及以上物品附魔/名称/属性使用 components 语法（例如 /give @p minecraft:diamond_sword[minecraft:enchantments={levels:{"minecraft:sharpness":5}}]），旧版本用 NBT（{Enchantments:[...]}）。不确定用户版本且语法有差异时，同时给「1.20.5+」和「1.20.4及以下」两份指令并标注清楚。
   - 属性修饰符（attribute）在 1.21+ 使用 modifiers 组件，旧版用 AttributeModifiers NBT。
   - /execute、/summon、/fill、/setblock、/tp、/effect、/give、/enchant 等都要给完整可直接复制的指令。
2. 先用简短中文说明指令效果、使用方法与前提（需要开启作弊或 OP 权限；相对坐标 ~ 和 ^ 的含义；需要站在哪/对准什么）。
3. 每一条可执行指令都必须放进 ```mccommand 代码块中，每行一条完整指令（以 / 开头），不要给指令加行内中文注释，不同方案可以分多个代码块。格式示例：
```mccommand
/give @p minecraft:diamond 64
```
4. 如果单条指令超过 240 个字符，主动提醒：手机聊天框最多输入 256 字符，超长指令请放到「命令方块」（创造模式输入 /give @p minecraft:command_block 获取）里执行。
""".trimIndent()

            "build" -> common + "\n\n" + """
【当前模式：做建筑】
1. 根据玩家想要的建筑风格/尺寸（如小木屋、HIM 神殿、城堡塔楼、附魔台小屋、雕像、刷怪塔外观、内饰等）设计建筑。尺寸默认控制在宽 5~21、深 5~21、高 3~16 层，方便手机玩家在生存/创造里照着搭；玩家指定大建筑时先建议拆成局部或缩小比例。
2. 先用中文给出：建筑名称与尺寸、外观和风格说明、建材清单（写方块中文名+大致数量，给出易获得的替代方块）、分层搭建要点。
3. 随后必须输出一个 ```blueprint 代码块，程序会自动解析它生成分层彩色预览图和 /fill、/setblock 建造指令。格式严格如下：
```blueprint
LEGEND
S=minecraft:stone_bricks
P=minecraft:oak_planks
G=minecraft:glass
O=minecraft:oak_log
.=air
---
SPPPPPPS
P.....P
P.....P
P.....P
SPPPPPPS
---
SSSSSSS
S.....S
...
```
4. blueprint 代码块硬性规则（非常重要，否则程序无法解析）：
   - 第一行写 LEGEND，接着每行定义一个单字符对应的完整方块 ID，格式为「字符=minecraft:方块id」（等号两边不要空格），`.` 必须且只代表 air（minecraft:air），可写也可省略。
   - 每层用单独一行三个连字符 `---` 分隔（第一个 `---` 放在 LEGEND 之后）。
   - 每个 `---` 段落代表从下往上的一层（第 1 段是地面第 1 层），段内每一行字符串代表 Z 方向一排（从北到南），行内每个字符代表 X 方向一格（从西到东）。
   - 每层行数保持一致（等于深度），每行字符数保持一致（等于宽度），不要用空格凑数（空格会被当空气，但强烈建议只用字母和 `.`）。
   - 只能使用 LEGEND 里定义过的字符；方块必须用 Minecraft Java 原版方块 ID（例如 minecraft:stone_bricks、minecraft:cobblestone、minecraft:oak_planks、minecraft:spruce_planks、minecraft:glass、minecraft:glowstone、minecraft:bricks、minecraft:white_concrete、minecraft:deepslate_bricks、minecraft:lantern 等），不要用带 mod 前缀的方块。
   - 建筑不能是空心不可用的，记得留门洞（门洞处填 `.` 空气）、窗户（玻璃）和屋顶/地板。
""".trimIndent()

            else -> common + "\n\n" + """
【当前模式：自由问答】
玩家可能会问生存攻略、合成表、附魔搭配、红石原理、指令、整合包或建筑问题。简洁准确地用中文回答。
如果回答里包含可直接执行的 MC 指令，请放进 ```mccommand 代码块（每行一条以 / 开头的指令）；如果推荐了多个可搜索下载的整合包，末尾附上 ```modpack 代码块（每行一个英文搜索关键词）。
""".trimIndent()
        }
    }
}
