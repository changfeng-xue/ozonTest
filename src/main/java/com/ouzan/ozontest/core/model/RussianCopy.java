package com.ouzan.ozontest.core.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 俄语文案。
 * bullets 固定 5 条；sizeLine 在尺寸缺失时必须为 "Размеры уточняются"。
 */
public class RussianCopy {

    public String title;
    public List<String> bullets = new ArrayList<String>();
    public List<String> keywords = new ArrayList<String>();
    public String description;
    public String sizeLine;
    public String engine = "template";
    public long elapsedMs;

    public void ensureSizeLine(ProductFacts facts) {
        if (facts != null && facts.dimensions != null && facts.dimensions.allUnknown()) {
            sizeLine = "Размеры уточняются";
        }
        if (sizeLine == null || sizeLine.trim().isEmpty()) {
            sizeLine = "Размеры уточняются";
        }
    }
}
