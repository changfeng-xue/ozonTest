package com.ouzan.ozontest.core.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 商品理解结果：卖点、受众、场景、注意事项、缺失项。
 * 每条卖点都必须带 evidence（来源依据），体现「有依据的卖点」。
 */
public class UnderstandResult {

    public List<SellingPoint> sellingPoints = new ArrayList<SellingPoint>();
    public String targetAudience;
    public List<String> useScenarios = new ArrayList<String>();
    public List<String> cautions = new ArrayList<String>();
    public List<String> missingFacts = new ArrayList<String>();
    /** 引擎标识：llm:<model> / template */
    public String engine = "template";
    public long elapsedMs;

    public static class SellingPoint {
        public String id;
        public String pointZh;
        public String pointRu;
        public String evidence;
        public String confidence;

        public SellingPoint() {
        }

        public SellingPoint(String id, String zh, String ru, String evidence, String confidence) {
            this.id = id;
            this.pointZh = zh;
            this.pointRu = ru;
            this.evidence = evidence;
            this.confidence = confidence;
        }
    }
}
