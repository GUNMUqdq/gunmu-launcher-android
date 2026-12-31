package com.tungsten.fcl.util

import com.tungsten.fclcore.game.DefaultGameRepository
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * 棍木启动器 · 游戏下载字节进度。
 * 已下载量：对 .minecraft 基目录做大小采样（相对下载开始时的基线）；
 * 总量：由版本 JSON（客户端 + 依赖库）与资产索引 totalSize 估算，索引未就绪前返回 null。
 */
object GameDownloadProgress {

    /** 递归统计目录大小（单位：字节） */
    fun sizeOfDir(dir: File): Long {
        var total = 0L
        dir.walkBottomUp().forEach { f ->
            if (f.isFile) {
                total += try {
                    f.length()
                } catch (_: Exception) {
                    0L
                }
            }
        }
        return total
    }

    /**
     * 估算该版本还需下载/生成的总字节数（不含基线）。
     * 资产索引尚未下载完成时，资产部分无法计入，返回的只是已知的部分总量。
     */
    fun estimateVersionBytes(repo: DefaultGameRepository, versionId: String): Long? {
        return try {
            val version = repo.readVersionJson(versionId)
            var total = 0L
            version.getDownloadInfo()?.let { total += it.getSize().toLong() }
            version.getLibraries().forEach { lib ->
                lib.getDownload()?.let { total += it.getSize().toLong() }
            }
            val assetIndex = version.getAssetIndex()
            if (assetIndex != null) {
                val indexFile = repo.getIndexFile(versionId, assetIndex.getId()).toFile()
                if (indexFile.exists()) {
                    val objects = JSONObject(indexFile.readText()).optJSONObject("objects")
                    if (objects != null) {
                        val keys = objects.keys()
                        while (keys.hasNext()) {
                            val entry = objects.getJSONObject(keys.next())
                            total += entry.optLong("size", 0)
                        }
                    }
                }
            }
            if (total > 0) total else null
        } catch (_: Exception) {
            null
        }
    }

    /** 格式化字节为易读字符串（MB） */
    fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1000) String.format("%.2f GB", mb / 1024.0)
        else String.format("%.1f MB", mb)
    }
}
