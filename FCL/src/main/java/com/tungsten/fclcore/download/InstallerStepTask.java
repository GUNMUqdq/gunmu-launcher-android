package com.tungsten.fclcore.download;

/**
 * 运行外部安装器处理器的任务（Forge / NeoForge 等）。
 * UI 通过该接口获取固定的当前步骤摘要与纯日志，避免把本地 Java 处理误显示成网络下载。
 */
public interface InstallerStepTask {

    /** 当前步骤摘要（含第几步/总步数、处理器名、JRE 版本与已耗时），未在运行处理器时返回 null */
    String getStepHeaderText();

    /** 不包含步骤头的纯安装器日志文本，供日志框直接显示与滚动 */
    String getInstallerLogText();
}
