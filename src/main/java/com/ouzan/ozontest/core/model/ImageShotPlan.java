package com.ouzan.ozontest.core.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 套图规划：严格 6 张，类型顺序固定
 * main -> detail -> selling_point -> function -> size -> scene
 */
public class ImageShotPlan {

    public static final String[] TYPES = {"main", "detail", "selling_point", "function", "size", "scene"};

    public String globalStyle;
    public List<Shot> shots = new ArrayList<Shot>();
    public String engine = "template";
    public long elapsedMs;

    public static class Shot {
        public String shotId;
        /** main / detail / selling_point / function / size / scene */
        public String type;
        public String goalZh;
        public String ruHeadline;
        public String ruSubline;
        public String visualDirection;
        public String background;
        public List<String> props = new ArrayList<String>();
        public boolean needReferenceImage = true;
        public boolean textOnImage = true;
        public List<String> mustNotDo = new ArrayList<String>();

        public Shot() {
        }

        public Shot(String shotId, String type, String goalZh, String ruHeadline) {
            this.shotId = shotId;
            this.type = type;
            this.goalZh = goalZh;
            this.ruHeadline = ruHeadline;
        }

        public String fileName() {
            return shotId + "-" + type + ".png";
        }

        public boolean isSizeShot() {
            return "size".equals(type);
        }
    }

    /** 校验 6 张且类型顺序正确；不通过返回错误描述，通过返回 null */
    public String validate() {
        if (shots == null || shots.size() != 6) {
            return "shots 必须为 6 张，实际 " + (shots == null ? 0 : shots.size());
        }
        for (int i = 0; i < TYPES.length; i++) {
            Shot s = shots.get(i);
            if (s == null) return "第 " + (i + 1) + " 张为空";
            if (!TYPES[i].equals(s.type)) {
                return "第 " + (i + 1) + " 张类型应为 " + TYPES[i] + "，实际 " + s.type;
            }
            if (s.shotId == null || s.shotId.trim().isEmpty()) {
                s.shotId = String.format("%02d", i + 1);
            }
            if (s.ruHeadline == null) s.ruHeadline = "";
        }
        return null;
    }

    /** 尺寸图硬约束：只允许「待确认」文案，不允许任何数值 */
    public void enforceSizeShotRule() {
        for (Shot s : shots) {
            if (s.isSizeShot()) {
                s.ruHeadline = "Размеры уточняются";
                s.ruSubline = "";
                s.textOnImage = true;
                if (s.mustNotDo == null) s.mustNotDo = new ArrayList<String>();
                if (!s.mustNotDo.contains("no numeric dimension values")) {
                    s.mustNotDo.add("no numeric dimension values");
                }
            }
        }
    }
}
