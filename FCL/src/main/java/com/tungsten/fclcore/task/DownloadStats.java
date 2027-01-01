package com.tungsten.fclcore.task;

import java.util.ArrayDeque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 直接埋点在 FetchTask 网络读流循环里的全局下载统计。
 * 不依赖任务树嵌套、监听器回调或文件落盘时机，只要网络字节写入临时文件就一定被记录。
 */
public final class DownloadStats {
    private static final AtomicLong totalBytes = new AtomicLong(0L);
    /** 当前前台下载会话内真实写入的字节，避免跨启动会话累加 */
    private static final AtomicLong sessionBytes = new AtomicLong(0L);
    private static volatile boolean sessionActive = false;
    private static final AtomicLong activeCount = new AtomicLong(0L);
    private static final AtomicLong connectCount = new AtomicLong(0L);
    private static final AtomicLong failCount = new AtomicLong(0L);

    private static volatile String currentFileName = "";
    private static volatile String currentHost = "";
    private static volatile long connectStartMs = 0L;
    private static volatile long lastByteMs = 0L;
    private static volatile String lastError = "";

    private DownloadStats() {
    }

    public static void resetSession() {
        totalBytes.set(0L);
        sessionBytes.set(0L);
        sessionActive = false;
        activeCount.set(0L);
        connectCount.set(0L);
        failCount.set(0L);
        currentFileName = "";
        currentHost = "";
        connectStartMs = 0L;
        lastByteMs = 0L;
        lastError = "";
    }

    public static void beginTask(String taskName) {
        activeCount.incrementAndGet();
    }

    public static void endTask() {
        activeCount.decrementAndGet();
    }

    public static void beginConnect(String host, String taskName) {
        connectStartMs = System.currentTimeMillis();
        if (host != null) currentHost = host;
        if (taskName != null && !taskName.isEmpty()) currentFileName = taskName;
        connectCount.incrementAndGet();
    }

    public static void connectFailed(String err) {
        failCount.incrementAndGet();
        if (err != null) {
            lastError = err.length() > 80 ? err.substring(0, 80) : err;
        }
    }

    public static void beginSession() {
        sessionBytes.set(0L);
        sessionActive = true;
    }

    public static void endSession() {
        sessionActive = false;
    }

    public static void addBytes(long n) {
        if (n > 0) {
            totalBytes.addAndGet(n);
            if (sessionActive) sessionBytes.addAndGet(n);
            lastByteMs = System.currentTimeMillis();
        }
    }

    public static long getTotalBytes() { return totalBytes.get(); }
    public static long getSessionBytes() { return sessionBytes.get(); }
    public static long getActiveCount() { return activeCount.get(); }
    public static long getConnectCount() { return connectCount.get(); }
    public static long getFailCount() { return failCount.get(); }
    public static String getCurrentFileName() { return currentFileName; }
    public static String getCurrentHost() { return currentHost; }
    public static long getConnectStartMs() { return connectStartMs; }
    public static long getLastByteMs() { return lastByteMs; }
    public static String getLastError() { return lastError; }

    // ===== 实时速度 / 剩余字节 / 预计剩余时间（所有下载共用） =====
    private static final Set<FetchTask> activeFetches = ConcurrentHashMap.newKeySet();
    private static final ArrayDeque<long[]> speedSamples = new ArrayDeque<>();
    private static long lastSampleMs = 0L;

    public static void registerFetch(FetchTask fetch) {
        if (fetch != null) activeFetches.add(fetch);
    }

    public static void unregisterFetch(FetchTask fetch) {
        if (fetch != null) activeFetches.remove(fetch);
    }

    /** 当前所有已知文件大小的在途下载剩余字节总和（未知大小的不计入，结果只作估算） */
    public static long getRemainingBytes() {
        long sum = 0L;
        for (FetchTask f : activeFetches) {
            long total = f.getTotalBytes();
            if (total > 0L) {
                long rem = total - f.getDownloadedBytes();
                if (rem > 0L) sum += rem;
            }
        }
        return sum;
    }

    /** 最近 5 秒滑动窗口的平均下载速度（字节/秒）；无样本时返回 0 */
    public static synchronized double getSpeedBps() {
        long now = System.currentTimeMillis();
        long bytes = totalBytes.get();
        if (now - lastSampleMs >= 200L || speedSamples.isEmpty()) {
            speedSamples.addLast(new long[]{now, bytes});
            lastSampleMs = now;
        }
        while (!speedSamples.isEmpty() && now - speedSamples.peekFirst()[0] > 5000L) {
            speedSamples.pollFirst();
        }
        if (speedSamples.size() < 2) return 0.0;
        long[] first = speedSamples.peekFirst();
        long[] last = speedSamples.peekLast();
        double dt = (last[0] - first[0]) / 1000.0;
        if (dt <= 0.1) return 0.0;
        long delta = last[1] - first[1];
        return delta > 0 ? delta / dt : 0.0;
    }

    /**
     * 估算全局预计剩余秒数：剩余字节 / 平滑速度。
     * 返回 -1 表示当前速度或大小未知、仍在估算。
     */
    public static long estimateEtaSeconds() {
        double bps = getSpeedBps();
        long remaining = getRemainingBytes();
        if (bps < 512.0 || remaining <= 0L) return -1L;
        long eta = (long) Math.ceil(remaining / bps);
        return eta > 86400L ? -1L : eta;
    }

    /** 会话切换/重置时清空速度窗口 */
    public static synchronized void resetSpeedWindow() {
        speedSamples.clear();
        lastSampleMs = 0L;
    }
}
