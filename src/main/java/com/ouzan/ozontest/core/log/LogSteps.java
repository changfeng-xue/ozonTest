package com.ouzan.ozontest.core.log;

/**
 * 步骤编号常量。
 * 与页面步骤条对齐：登录是第 1 步，商品采集是第 3 步（页面显示「步骤 2」是步骤条内部的序号）。
 */
public final class LogSteps {

    private LogSteps() {
    }

    public static final String LOGIN = "S1 登录";
    public static final String URL = "S2 链接";
    public static final String COLLECT = "S3 采集";
    public static final String UNDERSTAND = "S4 理解";
    public static final String REFERENCE = "S5 参考";
    public static final String PLAN = "S6 规划";
    public static final String COPY = "S7 文案";
    public static final String IMAGE = "S7 生图";
    public static final String CHECK = "S9 自检";
    public static final String SYS = "S0 系统";
}
