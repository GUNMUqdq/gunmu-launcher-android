package com.tungsten.fcl.util

import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.graphics.Typeface
import java.util.Locale

/**
 * AI 回复解析：文本、指令块（```mccommand）、整合包关键词块（```modpack）、建筑蓝图块（```blueprint）。
 */
object GunMuAiContent {
    const val KIND_TEXT = 0
    const val KIND_COMMAND = 1
    const val KIND_MODPACK = 2
    const val KIND_BLUEPRINT = 3

    data class Segment(
        val kind: Int,
        val text: String = "",
        val commands: List<String> = emptyList(),
        val keywords: List<String> = emptyList(),
        val blueprint: Blueprint? = null
    )

    private val FENCE_REGEX = Regex("```([A-Za-z0-9_-]*)[ \\t]*\\r?\\n([\\s\\S]*?)```")

    fun parseAssistant(raw: String): List<Segment> {
        val result = ArrayList<Segment>()
        var lastEnd = 0
        for (m in FENCE_REGEX.findAll(raw)) {
            val before = raw.substring(lastEnd, m.range.first)
            addTextIfNotBlank(result, before)
            val tag = m.groupValues[1].lowercase(Locale.ROOT)
            val body = m.groupValues[2].trim('\n', '\r')
            when (tag) {
                "mccommand", "mcfunction", "command", "minecraft" -> {
                    val cmds = body.lines()
                        .map { it.trim().removePrefix("> ").trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
                    if (cmds.isNotEmpty()) {
                        result.add(Segment(KIND_COMMAND, commands = cmds))
                    } else {
                        addTextIfNotBlank(result, body)
                    }
                }
                "modpack" -> {
                    val kws = body.lines().map { cleanKeyword(it) }.filter { it.isNotBlank() }.distinct()
                    if (kws.isNotEmpty()) {
                        result.add(Segment(KIND_MODPACK, keywords = kws))
                    } else {
                        addTextIfNotBlank(result, body)
                    }
                }
                "blueprint" -> {
                    val bp = Blueprint.parse(body)
                    if (bp != null) {
                        result.add(Segment(KIND_BLUEPRINT, blueprint = bp))
                    } else {
                        result.add(Segment(KIND_TEXT, text = "蓝图解析失败，以下是原始数据：\n$body"))
                    }
                }
                else -> {
                    val fallback = if (tag == "text" || tag.isEmpty()) body else m.value
                    addTextIfNotBlank(result, fallback)
                }
            }
            lastEnd = m.range.last + 1
        }
        if (lastEnd < raw.length) {
            addTextIfNotBlank(result, raw.substring(lastEnd))
        }
        if (result.isEmpty()) result.add(Segment(KIND_TEXT, text = raw))

        // 兜底：模型偶尔没写 modpack 代码块但文本里有 ``` 已处理；不强行猜测
        return result
    }

    private fun addTextIfNotBlank(out: MutableList<Segment>, s: String) {
        val t = s.trim()
        if (t.isNotEmpty()) out.add(Segment(KIND_TEXT, text = t))
    }

    private fun cleanKeyword(line: String): String {
        var s = line.trim()
            .replace("`", "")
            .replace("**", "")
        s = s.replace(Regex("^(?:[-*•]+|\\d+[.、)])\\s*"), "")
        // 若写成 "名称 - 简介" 则只取搜索名（英文部分）
        val dash = s.indexOf(" - ")
        if (dash > 0) s = s.substring(0, dash).trim()
        return s.trim('"', '\'', ' ', '（', '）')
    }

    /** 轻量 Markdown 内联渲染：加粗、行内代码 */
    fun formatInline(text: String): CharSequence {
        val sb = SpannableStringBuilder()
        var i = 0
        var bold = false
        var code = false
        val buf = StringBuilder()

        fun flush() {
            if (buf.isEmpty()) return
            val start = sb.length
            sb.append(buf.toString())
            val end = sb.length
            if (bold) sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (code) {
                sb.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(0xFFFFD166.toInt()), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(RelativeSizeSpan(0.94f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            buf.setLength(0)
        }

        while (i < text.length) {
            when {
                text.startsWith("**", i) && !code -> {
                    flush()
                    bold = !bold
                    i += 2
                }
                text[i] == '`' -> {
                    flush()
                    code = !code
                    i++
                }
                else -> {
                    buf.append(text[i])
                    i++
                }
            }
        }
        flush()
        return sb
    }

    data class Blueprint(
        val width: Int,
        val depth: Int,
        val height: Int,
        val legend: Map<Char, String>,
        val layers: List<List<String>>
    ) {
        fun charAt(x: Int, y: Int, z: Int): Char {
            if (y !in layers.indices || z !in layers[y].indices || x !in 0 until width) return '.'
            val row = layers[y][z]
            return if (x < row.length) row[x] else '.'
        }

        fun blockAt(x: Int, y: Int, z: Int): String {
            val c = charAt(x, y, z)
            val id = legend[c] ?: "minecraft:air"
            return if (id.isBlank()) "minecraft:air" else id
        }

        /** 以玩家站位为原点 (~ ~ ~)，向东(+X)向南(+Z)向上(+Y)生成 /setblock 与横向合并后的 /fill */
        fun buildCommands(includeAir: Boolean = false): List<String> {
            val out = ArrayList<String>()
            for (y in layers.indices) {
                for (z in 0 until depth) {
                    var x = 0
                    while (x < width) {
                        val id = blockAt(x, y, z)
                        val isAir = id == "minecraft:air" || id.endsWith(":air")
                        if (!includeAir && isAir) {
                            x++
                            continue
                        }
                        var x2 = x
                        while (x2 + 1 < width) {
                            val nextId = blockAt(x2 + 1, y, z)
                            val nextAir = nextId == "minecraft:air" || nextId.endsWith(":air")
                            if (nextId != id || (!includeAir && nextAir)) break
                            x2++
                        }
                        val ys = "~$y"
                        val zs = "~$z"
                        if (x2 == x) {
                            out.add("/setblock ~$x $ys $zs $id")
                        } else {
                            out.add("/fill ~$x $ys $zs ~$x2 $ys $zs $id")
                        }
                        x = x2 + 1
                    }
                }
            }
            return out
        }

        fun usedLegendEntries(): List<Pair<Char, String>> {
            val used = LinkedHashSet<Char>()
            for (layer in layers) for (row in layer) for (c in row) {
                if ((legend[c] ?: "minecraft:air") !in listOf("minecraft:air", "air")) used.add(c)
            }
            return used.map { it to (legend[it] ?: "minecraft:air") }.sortedBy { it.first }
        }

        companion object {
            private val SEP_REGEX = Regex("^\\s*(?:-{3,}|L\\s*\\d+\\s*[:：]?.*|LAYER\\s+\\d+.*|第\\s*\\d+\\s*层.*)$", RegexOption.IGNORE_CASE)

            fun parse(raw: String): Blueprint? {
                val lines = raw.replace("\r\n", "\n").replace('\r', '\n').lines()
                val firstSep = lines.indexOfFirst { SEP_REGEX.matches(it) }
                val legendEnd = if (firstSep >= 0) firstSep else lines.size
                val legend = LinkedHashMap<Char, String>()
                legend['.'] = "minecraft:air"

                for (i in 0 until legendEnd) {
                    val line = lines[i].trim()
                    if (line.equals("LEGEND", ignoreCase = true) || line.isEmpty() || line.startsWith("#")) continue
                    val eq = line.indexOf('=').takeIf { it > 0 } ?: line.indexOf(' ').takeIf { it > 0 } ?: continue
                    val keyPart = line.substring(0, eq).trim()
                    val valPart = line.substring(eq + 1).trim().replace(" ", "")
                    if (keyPart.isEmpty() || valPart.isEmpty()) continue
                    val key = keyPart[0]
                    if (key == '.' || key == ' ') {
                        legend['.'] = "minecraft:air"
                        continue
                    }
                    var blockId = valPart.lowercase(Locale.ROOT)
                    if (!blockId.contains(":")) blockId = "minecraft:$blockId"
                    if (blockId.matches(Regex("^[a-z0-9_]+:[a-z0-9_/\\[\\]=,.{}\"]+$")) || blockId.matches(Regex("^minecraft:[a-z0-9_]+$"))) {
                        // 只取纯净方块 ID，去掉可能附带的 NBT/状态参数保证指令稳定
                        blockId = blockId.substringBefore('[').substringBefore('{')
                        legend[key] = blockId
                    }
                }
                if (legend.size <= 1) return null

                val layerLines = ArrayList<MutableList<String>>()
                var current = ArrayList<String>()
                var started = false
                for (line in lines) {
                    if (SEP_REGEX.matches(line)) {
                        if (started && current.isNotEmpty()) layerLines.add(current)
                        current = ArrayList()
                        started = true
                    } else {
                        if (!started) continue // 跳过 LEGEND 部分
                        val clean = line.replace('\t', ' ')
                        if (clean.isBlank()) continue
                        current.add(clean.map { c -> if (c == ' ') '.' else c }.joinToString(""))
                    }
                }
                if (started && current.isNotEmpty()) layerLines.add(current)
                if (layerLines.isEmpty()) return null

                val cappedLayers = layerLines.take(40)
                val height = cappedLayers.size
                val width = cappedLayers.flatten().maxOf { it.length }.coerceIn(1, 48)
                val depth = cappedLayers.maxOf { it.size }.coerceIn(1, 48)
                val normalized = cappedLayers.map { rows ->
                    val paddedRows = rows.take(depth).toMutableList()
                    while (paddedRows.size < depth) paddedRows.add(".".repeat(width))
                    paddedRows.map { r -> r.padEnd(width, '.').substring(0, width) }
                }
                return Blueprint(width, depth, height, legend, normalized)
            }
        }
    }

    fun shortBlockName(id: String): String {
        val clean = id.substringAfter(':').substringBefore('[')
        return BLOCK_CN[clean] ?: clean.replace('_', ' ')
    }

    private val BLOCK_CN = mapOf(
        "air" to "空气",
        "stone" to "石头",
        "stone_bricks" to "石砖",
        "mossy_stone_bricks" to "苔石砖",
        "cracked_stone_bricks" to "裂纹石砖",
        "chiseled_stone_bricks" to "錾制石砖",
        "cobblestone" to "圆石",
        "mossy_cobblestone" to "苔圆石",
        "stone_brick_slab" to "石砖台阶",
        "stone_brick_stairs" to "石砖楼梯",
        "stone_brick_wall" to "石砖墙",
        "smooth_stone" to "平滑石头",
        "smooth_stone_slab" to "平滑石台阶",
        "deepslate" to "深板岩",
        "deepslate_bricks" to "深板岩砖",
        "cobbled_deepslate" to "深板岩圆石",
        "polished_deepslate" to "磨制深板岩",
        "andesite" to "安山岩",
        "polished_andesite" to "磨制安山岩",
        "diorite" to "闪长岩",
        "granite" to "花岗岩",
        "calcite" to "方解石",
        "dripstone_block" to "滴水石块",
        "bricks" to "红砖块",
        "brick_slab" to "红砖台阶",
        "brick_stairs" to "红砖楼梯",
        "nether_bricks" to "下界砖",
        "red_nether_bricks" to "红色下界砖",
        "polished_blackstone" to "磨制黑石",
        "polished_blackstone_bricks" to "磨制黑石砖",
        "blackstone" to "黑石",
        "obsidian" to "黑曜石",
        "crying_obsidian" to "哭泣黑曜石",
        "gilded_blackstone" to "镶金黑石",
        "quartz_block" to "石英块",
        "smooth_quartz" to "平滑石英",
        "quartz_bricks" to "石英砖",
        "quartz_pillar" to "石英柱",
        "chiseled_quartz_block" to "錾制石英块",
        "quartz_slab" to "石英台阶",
        "quartz_stairs" to "石英楼梯",
        "purpur_block" to "紫珀块",
        "purpur_pillar" to "紫珀柱",
        "end_stone_bricks" to "末地石砖",
        "oak_planks" to "橡木木板",
        "spruce_planks" to "云杉木板",
        "birch_planks" to "白桦木板",
        "jungle_planks" to "丛林木板",
        "acacia_planks" to "金合欢木板",
        "dark_oak_planks" to "深色橡木木板",
        "mangrove_planks" to "红树木板",
        "cherry_planks" to "樱花木板",
        "bamboo_planks" to "竹板",
        "crimson_planks" to "绯红木板",
        "warped_planks" to "诡异木板",
        "oak_log" to "橡木原木",
        "spruce_log" to "云杉原木",
        "birch_log" to "白桦原木",
        "dark_oak_log" to "深色橡木原木",
        "stripped_oak_log" to "去皮橡木原木",
        "oak_wood" to "橡木",
        "oak_stairs" to "橡木楼梯",
        "spruce_stairs" to "云杉楼梯",
        "dark_oak_stairs" to "深色橡木楼梯",
        "oak_slab" to "橡木台阶",
        "spruce_slab" to "云杉台阶",
        "dark_oak_slab" to "深色橡木台阶",
        "oak_fence" to "橡木栅栏",
        "spruce_fence" to "云杉栅栏",
        "oak_fence_gate" to "橡木栅栏门",
        "oak_door" to "橡木门",
        "spruce_door" to "云杉门",
        "iron_door" to "铁门",
        "oak_trapdoor" to "橡木活板门",
        "spruce_trapdoor" to "云杉活板门",
        "glass" to "玻璃",
        "glass_pane" to "玻璃板",
        "white_stained_glass" to "白色染色玻璃",
        "light_blue_stained_glass" to "淡蓝染色玻璃",
        "cyan_stained_glass" to "青色染色玻璃",
        "purple_stained_glass" to "紫色染色玻璃",
        "orange_stained_glass" to "橙色染色玻璃",
        "black_stained_glass" to "黑色染色玻璃",
        "white_concrete" to "白色混凝土",
        "black_concrete" to "黑色混凝土",
        "gray_concrete" to "灰色混凝土",
        "light_gray_concrete" to "淡灰混凝土",
        "red_concrete" to "红色混凝土",
        "orange_concrete" to "橙色混凝土",
        "yellow_concrete" to "黄色混凝土",
        "lime_concrete" to "黄绿混凝土",
        "green_concrete" to "绿色混凝土",
        "cyan_concrete" to "青色混凝土",
        "blue_concrete" to "蓝色混凝土",
        "purple_concrete" to "紫色混凝土",
        "brown_concrete" to "棕色混凝土",
        "white_terracotta" to "白色陶瓦",
        "terracotta" to "陶瓦",
        "red_terracotta" to "红色陶瓦",
        "brown_terracotta" to "棕色陶瓦",
        "orange_terracotta" to "橙色陶瓦",
        "yellow_terracotta" to "黄色陶瓦",
        "cyan_terracotta" to "青色陶瓦",
        "light_blue_terracotta" to "淡蓝陶瓦",
        "sandstone" to "砂岩",
        "smooth_sandstone" to "平滑砂岩",
        "cut_sandstone" to "切制砂岩",
        "chiseled_sandstone" to "錾制砂岩",
        "red_sandstone" to "红砂岩",
        "sand" to "沙子",
        "gravel" to "沙砾",
        "dirt" to "泥土",
        "grass_block" to "草方块",
        "podzol" to "灰化土",
        "mycelium" to "菌丝",
        "moss_block" to "苔藓块",
        "dirt_path" to "土径",
        "farmland" to "耕地",
        "water" to "水",
        "lava" to "岩浆",
        "ice" to "冰",
        "packed_ice" to "浮冰",
        "blue_ice" to "蓝冰",
        "snow_block" to "雪块",
        "snow" to "雪",
        "oak_leaves" to "橡树树叶",
        "spruce_leaves" to "云杉树叶",
        "birch_leaves" to "白桦树叶",
        "dark_oak_leaves" to "深色橡树叶",
        "azalea_leaves" to "杜鹃花树叶",
        "glowstone" to "荧石",
        "sea_lantern" to "海晶灯",
        "shroomlight" to "菌光体",
        "lantern" to "灯笼",
        "soul_lantern" to "灵魂灯笼",
        "torch" to "火把",
        "soul_torch" to "灵魂火把",
        "campfire" to "营火",
        "soul_campfire" to "灵魂营火",
        "fire" to "火",
        "soul_fire" to "灵魂火",
        "iron_block" to "铁块",
        "gold_block" to "金块",
        "diamond_block" to "钻石块",
        "emerald_block" to "绿宝石块",
        "lapis_block" to "青金石块",
        "redstone_block" to "红石块",
        "copper_block" to "铜块",
        "oxidized_copper" to "氧化铜块",
        "waxed_copper_block" to "涂蜡铜块",
        "iron_bars" to "铁栏杆",
        "chain" to "锁链",
        "bookshelf" to "书架",
        "chiseled_bookshelf" to "雕纹书架",
        "enchanting_table" to "附魔台",
        "anvil" to "铁砧",
        "crafting_table" to "工作台",
        "furnace" to "熔炉",
        "smoker" to "烟熏炉",
        "blast_furnace" to "高炉",
        "chest" to "箱子",
        "barrel" to "木桶",
        "ender_chest" to "末影箱",
        "spawner" to "刷怪笼",
        "beacon" to "信标",
        "dragon_egg" to "龙蛋",
        "bedrock" to "基岩",
        "netherrack" to "下界岩",
        "nether_wart_block" to "下界疣块",
        "warped_wart_block" to "诡异疣块",
        "bone_block" to "骨块",
        "hay_block" to "干草块",
        "melon" to "西瓜",
        "pumpkin" to "南瓜",
        "carved_pumpkin" to "雕刻南瓜",
        "jack_o_lantern" to "南瓜灯",
        "wool" to "羊毛",
        "white_wool" to "白色羊毛",
        "black_wool" to "黑色羊毛",
        "red_wool" to "红色羊毛",
        "blue_wool" to "蓝色羊毛",
        "cyan_wool" to "青色羊毛",
        "purple_wool" to "紫色羊毛",
        "green_wool" to "绿色羊毛",
        "magenta_wool" to "品红羊毛",
        "pink_wool" to "粉红色羊毛",
        "gray_wool" to "灰色羊毛",
        "orange_wool" to "橙色羊毛",
        "yellow_wool" to "黄色羊毛",
        "carpet" to "地毯",
        "white_carpet" to "白色地毯",
        "red_carpet" to "红色地毯",
        "cyan_carpet" to "青色地毯",
        "black_carpet" to "黑色地毯",
        "coal_block" to "煤炭块",
        "amethyst_block" to "紫水晶块",
        "budding_amethyst" to "紫晶母岩",
        "mud_bricks" to "泥砖",
        "packed_mud" to "泥坯"
    )

    private val BLOCK_COLORS = mapOf(
        "air" to 0xFF202632.toInt(),
        "stone" to 0xFF8A8D90.toInt(),
        "stone_bricks" to 0xFF7D8185.toInt(),
        "mossy_stone_bricks" to 0xFF6B7D5E.toInt(),
        "cracked_stone_bricks" to 0xFF676A6D.toInt(),
        "chiseled_stone_bricks" to 0xFF888C8F.toInt(),
        "cobblestone" to 0xFF6E6E6E.toInt(),
        "mossy_cobblestone" to 0xFF5C7050.toInt(),
        "smooth_stone" to 0xFFA4A6A8.toInt(),
        "smooth_stone_slab" to 0xFF9A9C9E.toInt(),
        "stone_brick_slab" to 0xFF75797D.toInt(),
        "stone_brick_stairs" to 0xFF787C80.toInt(),
        "stone_brick_wall" to 0xFF717579.toInt(),
        "deepslate" to 0xFF4C4E52.toInt(),
        "deepslate_bricks" to 0xFF505258.toInt(),
        "cobbled_deepslate" to 0xFF585A60.toInt(),
        "polished_deepslate" to 0xFF56585E.toInt(),
        "andesite" to 0xFF8B8E90.toInt(),
        "polished_andesite" to 0xFF979A9C.toInt(),
        "diorite" to 0xFFC6C8CA.toInt(),
        "granite" to 0xFF9E6A56.toInt(),
        "calcite" to 0xFFD8D4C9.toInt(),
        "bricks" to 0xFF9E5242.toInt(),
        "brick_slab" to 0xFF965040.toInt(),
        "brick_stairs" to 0xFF995242.toInt(),
        "nether_bricks" to 0xFF341D22.toInt(),
        "red_nether_bricks" to 0xFF5A1F24.toInt(),
        "polished_blackstone" to 0xFF38363E.toInt(),
        "polished_blackstone_bricks" to 0xFF35323A.toInt(),
        "blackstone" to 0xFF2C2A30.toInt(),
        "obsidian" to 0xFF1B132B.toInt(),
        "crying_obsidian" to 0xFF3A1D5C.toInt(),
        "quartz_block" to 0xFFECE6DA.toInt(),
        "smooth_quartz" to 0xFFF0EAE0.toInt(),
        "quartz_bricks" to 0xFFE8E2D6.toInt(),
        "quartz_pillar" to 0xFFEAE4D8.toInt(),
        "quartz_slab" to 0xFFE8E2D6.toInt(),
        "quartz_stairs" to 0xFFE6E0D4.toInt(),
        "purpur_block" to 0xFFAC7BAC.toInt(),
        "purpur_pillar" to 0xFFA976A8.toInt(),
        "end_stone_bricks" to 0xFFD6D59B.toInt(),
        "oak_planks" to 0xFFB8945F.toInt(),
        "spruce_planks" to 0xFF7E5B34.toInt(),
        "birch_planks" to 0xFFD5C58A.toInt(),
        "jungle_planks" to 0xFFB07F55.toInt(),
        "acacia_planks" to 0xFFB56538.toInt(),
        "dark_oak_planks" to 0xFF664422.toInt(),
        "mangrove_planks" to 0xFF7A3B34.toInt(),
        "cherry_planks" to 0xFFE2B2B0.toInt(),
        "bamboo_planks" to 0xFFC8AF5B.toInt(),
        "crimson_planks" to 0xFF6B2F40.toInt(),
        "warped_planks" to 0xFF2D7A73.toInt(),
        "oak_log" to 0xFF6B5130.toInt(),
        "spruce_log" to 0xFF3F2E1B.toInt(),
        "birch_log" to 0xFFD2CDBB.toInt(),
        "dark_oak_log" to 0xFF3E2A17.toInt(),
        "stripped_oak_log" to 0xFFB3925B.toInt(),
        "oak_wood" to 0xFF6B5130.toInt(),
        "oak_stairs" to 0xFFB8945F.toInt(),
        "spruce_stairs" to 0xFF7E5B34.toInt(),
        "dark_oak_stairs" to 0xFF664422.toInt(),
        "oak_slab" to 0xFFB8945F.toInt(),
        "spruce_slab" to 0xFF7E5B34.toInt(),
        "dark_oak_slab" to 0xFF664422.toInt(),
        "oak_fence" to 0xFFAA8856.toInt(),
        "spruce_fence" to 0xFF765432.toInt(),
        "oak_door" to 0xFFB8945F.toInt(),
        "spruce_door" to 0xFF7E5B34.toInt(),
        "glass" to 0xFFBFE8F2.toInt(),
        "glass_pane" to 0xFFBFE8F2.toInt(),
        "white_stained_glass" to 0xFFE8F4F8.toInt(),
        "light_blue_stained_glass" to 0xFF67BFE8.toInt(),
        "cyan_stained_glass" to 0xFF35A7B5.toInt(),
        "purple_stained_glass" to 0xFF8C3BC4.toInt(),
        "orange_stained_glass" to 0xFFE88825.toInt(),
        "black_stained_glass" to 0xFF2C2D33.toInt(),
        "white_concrete" to 0xFFCED3D5.toInt(),
        "black_concrete" to 0xFF15171B.toInt(),
        "gray_concrete" to 0xFF373A3D.toInt(),
        "light_gray_concrete" to 0xFF7D8386.toInt(),
        "red_concrete" to 0xFF9F2420.toInt(),
        "orange_concrete" to 0xFFE0610F.toInt(),
        "yellow_concrete" to 0xFFF1BA18.toInt(),
        "lime_concrete" to 0xFF59A812.toInt(),
        "green_concrete" to 0xFF4D7E1E.toInt(),
        "cyan_concrete" to 0xFF158A93.toInt(),
        "blue_concrete" to 0xFF2D3E9C.toInt(),
        "purple_concrete" to 0xFF661FA6.toInt(),
        "brown_concrete" to 0xFF5A3822.toInt(),
        "white_terracotta" to 0xFFD5C0AE.toInt(),
        "terracotta" to 0xFF9C5238.toInt(),
        "red_terracotta" to 0xFF8B3B2A.toInt(),
        "brown_terracotta" to 0xFF573322.toInt(),
        "orange_terracotta" to 0xFFA8572C.toInt(),
        "yellow_terracotta" to 0xFFB87E33.toInt(),
        "cyan_terracotta" to 0xFF5C7374.toInt(),
        "light_blue_terracotta" to 0xFF6F8298.toInt(),
        "sandstone" to 0xFFDCD099.toInt(),
        "smooth_sandstone" to 0xFFE2D8A5.toInt(),
        "cut_sandstone" to 0xFFDDD09B.toInt(),
        "sand" to 0xFFE3D8A4.toInt(),
        "gravel" to 0xFF87827F.toInt(),
        "dirt" to 0xFF866043.toInt(),
        "grass_block" to 0xFF6E9E45.toInt(),
        "moss_block" to 0xFF5B8F2B.toInt(),
        "water" to 0xFF2E68D8.toInt(),
        "lava" to 0xFFE55B14.toInt(),
        "ice" to 0xFF8BB2F5.toInt(),
        "packed_ice" to 0xFF7BA0EE.toInt(),
        "blue_ice" to 0xFF6E9AF0.toInt(),
        "snow_block" to 0xFFF3FAFB.toInt(),
        "oak_leaves" to 0xFF4C8A2B.toInt(),
        "spruce_leaves" to 0xFF3F6838.toInt(),
        "birch_leaves" to 0xFF6D9445.toInt(),
        "dark_oak_leaves" to 0xFF3B7322.toInt(),
        "glowstone" to 0xFFE7B657.toInt(),
        "sea_lantern" to 0xFFD1E5DC.toInt(),
        "shroomlight" to 0xFFE5984B.toInt(),
        "lantern" to 0xFFE5B555.toInt(),
        "soul_lantern" to 0xFF58C7C2.toInt(),
        "torch" to 0xFFF2CF5C.toInt(),
        "soul_torch" to 0xFF64D8D1.toInt(),
        "campfire" to 0xFFB76B2A.toInt(),
        "fire" to 0xFFFF7B1C.toInt(),
        "soul_fire" to 0xFF3CF0EE.toInt(),
        "iron_block" to 0xFFDBDBDB.toInt(),
        "gold_block" to 0xFFF5CB2E.toInt(),
        "diamond_block" to 0xFF5CE3D3.toInt(),
        "emerald_block" to 0xFF2AD648.toInt(),
        "lapis_block" to 0xFF264E96.toInt(),
        "redstone_block" to 0xFFD31E13.toInt(),
        "copper_block" to 0xFFC1603C.toInt(),
        "oxidized_copper" to 0xFF4FA88D.toInt(),
        "waxed_copper_block" to 0xFFC1603C.toInt(),
        "iron_bars" to 0xFF8C9094.toInt(),
        "chain" to 0xFF474B50.toInt(),
        "bookshelf" to 0xFF9B7445.toInt(),
        "chiseled_bookshelf" to 0xFF9B7445.toInt(),
        "enchanting_table" to 0xFF9E3645.toInt(),
        "anvil" to 0xFF45484B.toInt(),
        "crafting_table" to 0xFF9E693C.toInt(),
        "furnace" to 0xFF6D6D6D.toInt(),
        "chest" to 0xFFAA782B.toInt(),
        "barrel" to 0xFF8A643B.toInt(),
        "ender_chest" to 0xFF23373B.toInt(),
        "spawner" to 0xFF3C4450.toInt(),
        "beacon" to 0xFF83C6D4.toInt(),
        "bedrock" to 0xFF3D3D3D.toInt(),
        "netherrack" to 0xFF6E2C2C.toInt(),
        "bone_block" to 0xFFE4DEC6.toInt(),
        "hay_block" to 0xFFBDA02B.toInt(),
        "melon" to 0xFF8FAE2C.toInt(),
        "pumpkin" to 0xFFC27C1A.toInt(),
        "carved_pumpkin" to 0xFFC27C1A.toInt(),
        "jack_o_lantern" to 0xFFD99E31.toInt(),
        "white_wool" to 0xFFE9ECED.toInt(),
        "black_wool" to 0xFF17191C.toInt(),
        "red_wool" to 0xFFA12721.toInt(),
        "blue_wool" to 0xFF353C99.toInt(),
        "cyan_wool" to 0xFF16989E.toInt(),
        "purple_wool" to 0xFF761EB5.toInt(),
        "green_wool" to 0xFF536B1B.toInt(),
        "magenta_wool" to 0xFFBC3BB7.toInt(),
        "pink_wool" to 0xFFEB78AC.toInt(),
        "gray_wool" to 0xFF3E4447.toInt(),
        "orange_wool" to 0xFFE87F18.toInt(),
        "yellow_wool" to 0xFFF1C224.toInt(),
        "coal_block" to 0xFF171717.toInt(),
        "amethyst_block" to 0xFF8652BE.toInt(),
        "mud_bricks" to 0xFF865A44.toInt()
    )

    fun colorForBlock(id: String): Int {
        val clean = id.substringAfter(':').substringBefore('[')
        BLOCK_COLORS[clean]?.let { return it }
        // 按命名关键词做次级匹配（如 xx_planks / xx_slab）
        when {
            clean.endsWith("_planks") -> return 0xFFB08A58.toInt()
            clean.endsWith("_slab") || clean.endsWith("_stairs") -> return 0xFF9E8259.toInt()
            clean.endsWith("_log") || clean.endsWith("_wood") -> return 0xFF6B5130.toInt()
            clean.endsWith("_glass") -> return 0xFF9ED7E6.toInt()
            clean.contains("concrete") -> return 0xFF9AA0A6.toInt()
            clean.contains("wool") -> return 0xFFD8D8D8.toInt()
        }
        // 未知方块：按哈希生成稳定、有区分度的柔和颜色
        val h = (clean.hashCode() and 0x7FFFFFFF) % 360
        return Color.HSVToColor(floatArrayOf(h.toFloat(), 0.38f, 0.72f))
    }
}
