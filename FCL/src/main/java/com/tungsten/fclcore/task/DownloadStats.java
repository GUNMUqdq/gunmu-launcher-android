package com.tungsten.fclcore.task;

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
}
