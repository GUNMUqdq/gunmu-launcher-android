package com.tungsten.fclcore.mod;

import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 模组社区镜像加速与候选地址工具（MCIM 公益镜像，国内优先、官方源兜底）。
 *
 * MCIM 替换规则（https://docs.mcimirror.top/）：
 * - Modrinth API：api.modrinth.com -> mod.mcimirror.top/modrinth
 * - Modrinth 文件：cdn.modrinth.com -> mod.mcimirror.top（命中缓存直接分发，未命中 302 回官方，作为首选配合官方兜底）
 * - CurseForge API：api.curseforge.com -> mod.mcimirror.top/curseforge（镜像侧自带 Key，无需客户端 X-API-KEY）
 * - CurseForge 文件：edge.forgecdn.net / mediafilez.forgecdn.net -> mod.mcimirror.top（保留 /files/... 路径）
 */
public final class ModMirror {

    public static final String MR_API_OFFICIAL = "https://api.modrinth.com";
    public static final String MR_API_MIRROR = "https://mod.mcimirror.top/modrinth";
    public static final String MR_CDN_OFFICIAL = "https://cdn.modrinth.com";
    public static final String MR_CDN_MIRROR = "https://mod.mcimirror.top";

    public static final String CF_API_OFFICIAL = "https://api.curseforge.com";
    public static final String CF_API_MIRROR = "https://mod.mcimirror.top/curseforge";
    public static final String CF_CDN_MIRROR = "https://mod.mcimirror.top";

    private ModMirror() {
    }

    /** CurseForge API Key 是否真实有效（排除 CI 未注入环境变量时的 null / "null" / 空白串） */
    public static boolean isValidCurseForgeKey(String key) {
        if (key == null) return false;
        String k = key.trim();
        return !k.isEmpty() && !"null".equalsIgnoreCase(k);
    }

    /** API 候选地址列表（字符串）：MCIM 镜像在前、官方原地址在后，去重且保持顺序 */
    public static List<String> apiCandidates(String officialUrl) {
        List<String> result = new ArrayList<>();
        if (officialUrl == null || officialUrl.isEmpty()) return result;
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (officialUrl.equals(MR_API_OFFICIAL) || officialUrl.startsWith(MR_API_OFFICIAL + "/") || officialUrl.startsWith(MR_API_OFFICIAL + "?")) {
            set.add(MR_API_MIRROR + officialUrl.substring(MR_API_OFFICIAL.length()));
            set.add(officialUrl);
        } else if (officialUrl.equals(CF_API_OFFICIAL) || officialUrl.startsWith(CF_API_OFFICIAL + "/") || officialUrl.startsWith(CF_API_OFFICIAL + "?")) {
            set.add(CF_API_MIRROR + officialUrl.substring(CF_API_OFFICIAL.length()));
            set.add(officialUrl);
        } else {
            set.add(officialUrl);
        }
        result.addAll(set);
        return result;
    }

    /** 模组文件下载候选地址（字符串）：镜像在前、官方 CDN 原地址在后 */
    public static List<String> fileCandidates(String fileUrl) {
        List<String> result = new ArrayList<>();
        if (fileUrl == null || fileUrl.trim().isEmpty()) return result;
        String u = fileUrl.trim();
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (u.startsWith(MR_CDN_OFFICIAL + "/") || u.startsWith(MR_CDN_OFFICIAL + "?")) {
            set.add(MR_CDN_MIRROR + u.substring(MR_CDN_OFFICIAL.length()));
            set.add(u);
        } else if (u.startsWith("https://edge.forgecdn.net/") || u.startsWith("https://mediafilez.forgecdn.net/")
                || u.startsWith("http://edge.forgecdn.net/") || u.startsWith("http://mediafilez.forgecdn.net/")) {
            int slash = u.indexOf('/', u.indexOf("://") + 3);
            set.add(CF_CDN_MIRROR + (slash >= 0 ? u.substring(slash) : "/"));
            set.add(u);
        } else {
            set.add(u);
        }
        result.addAll(set);
        return result;
    }

    /** 批量展开 URL 列表：每个地址都展开为镜像 + 原地址并保持去重 */
    public static List<URL> expandFileUrls(java.util.Collection<URL> source) {
        List<URL> urls = new ArrayList<>();
        if (source == null) return urls;
        for (URL u : source) {
            if (u == null) continue;
            for (URL expanded : fileUrls(u.toExternalForm())) {
                if (!urls.contains(expanded)) urls.add(expanded);
            }
        }
        return urls;
    }

    /** 模组文件下载候选 URL 列表（直接传给支持多候选轮询的 FileDownloadTask） */
    public static List<URL> fileUrls(String fileUrl) {
        List<URL> urls = new ArrayList<>();
        for (String candidate : fileCandidates(fileUrl)) {
            try {
                urls.add(new URL(candidate.replace(" ", "%20")));
            } catch (Exception ignored) {
            }
        }
        if (urls.isEmpty() && fileUrl != null) {
            try {
                urls.add(new URL(fileUrl));
            } catch (Exception ignored) {
            }
        }
        return urls;
    }
}
