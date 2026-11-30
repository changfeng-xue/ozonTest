package com.ouzan.ozontest.core;

import com.ouzan.ozontest.core.model.GenerationReport;
import com.ouzan.ozontest.core.model.ImageShotPlan;
import com.ouzan.ozontest.core.model.ProductFacts;
import com.ouzan.ozontest.core.model.RussianCopy;
import com.ouzan.ozontest.core.model.UnderstandResult;

import java.util.ArrayList;
import java.util.List;

/**
 * 流程上下文：保存在 HttpSession 中，贯穿整个向导流程。
 * 注意：只存结构化结果与路径，绝不存 base64 图片（单张约 2.7MB，会让 session 与日志爆掉）。
 */
public class FlowContext {

    private String productUrl;
    private String collectedJson;
    private String collectSource = "";
    private String collectMessage = "";

    private ProductFacts facts;
    private String productUnderstanding;
    private UnderstandResult understandResult;

    private String referenceAnalysis;
    private String imagePlan;
    private ImageShotPlan shotPlan;

    private RussianCopy russianCopy;
    private String russianCopyText;
    private String russianCopyEngine = "";

    private String batchId;
    private GenerationReport lastReport;

    private List<String> generatedImages = new ArrayList<String>();
    private List<String> generatedUrls = new ArrayList<String>();

    private String checkRecord;
    private boolean loggedIn = false;
    private boolean generateRunning = false;

    public String getProductUrl() { return productUrl; }
    public void setProductUrl(String productUrl) { this.productUrl = productUrl; }

    public String getCollectedJson() { return collectedJson; }
    public void setCollectedJson(String collectedJson) { this.collectedJson = collectedJson; }

    public String getCollectSource() { return collectSource; }
    public void setCollectSource(String collectSource) { this.collectSource = collectSource; }

    public String getCollectMessage() { return collectMessage; }
    public void setCollectMessage(String collectMessage) { this.collectMessage = collectMessage; }

    public ProductFacts getFacts() { return facts; }
    public void setFacts(ProductFacts facts) { this.facts = facts; }

    public String getProductUnderstanding() { return productUnderstanding; }
    public void setProductUnderstanding(String productUnderstanding) { this.productUnderstanding = productUnderstanding; }

    public UnderstandResult getUnderstandResult() { return understandResult; }
    public void setUnderstandResult(UnderstandResult understandResult) { this.understandResult = understandResult; }

    public String getReferenceAnalysis() { return referenceAnalysis; }
    public void setReferenceAnalysis(String referenceAnalysis) { this.referenceAnalysis = referenceAnalysis; }

    public String getImagePlan() { return imagePlan; }
    public void setImagePlan(String imagePlan) { this.imagePlan = imagePlan; }

    public ImageShotPlan getShotPlan() { return shotPlan; }
    public void setShotPlan(ImageShotPlan shotPlan) { this.shotPlan = shotPlan; }

    public RussianCopy getRussianCopy() { return russianCopy; }
    public void setRussianCopy(RussianCopy russianCopy) { this.russianCopy = russianCopy; }

    public String getRussianCopyText() { return russianCopyText; }
    public void setRussianCopyText(String russianCopyText) { this.russianCopyText = russianCopyText; }

    public String getRussianCopyEngine() { return russianCopyEngine; }
    public void setRussianCopyEngine(String russianCopyEngine) { this.russianCopyEngine = russianCopyEngine; }

    public String getBatchId() { return batchId; }
    public void setBatchId(String batchId) { this.batchId = batchId; }

    public GenerationReport getLastReport() { return lastReport; }
    public void setLastReport(GenerationReport lastReport) { this.lastReport = lastReport; }

    public List<String> getGeneratedImages() { return generatedImages; }
    public void setGeneratedImages(List<String> generatedImages) { this.generatedImages = generatedImages; }

    public List<String> getGeneratedUrls() { return generatedUrls; }
    public void setGeneratedUrls(List<String> generatedUrls) { this.generatedUrls = generatedUrls; }

    public String getCheckRecord() { return checkRecord; }
    public void setCheckRecord(String checkRecord) { this.checkRecord = checkRecord; }

    public boolean isLoggedIn() { return loggedIn; }
    public void setLoggedIn(boolean loggedIn) { this.loggedIn = loggedIn; }

    public boolean isGenerateRunning() { return generateRunning; }
    public void setGenerateRunning(boolean generateRunning) { this.generateRunning = generateRunning; }

    /**
     * 清空全部业务状态，保留登录态与会话本身。
     * 用于「重新开始」，避免上一件商品的采集/理解/文案/成图串到下一轮。
     * 注意：不清 generateRunning —— 是否允许重置由调用方判断，避免丢掉正在计费的批次号。
     */
    public void resetBusiness() {
        productUrl = null;
        collectedJson = null;
        collectSource = "";
        collectMessage = "";

        facts = null;
        productUnderstanding = null;
        understandResult = null;

        referenceAnalysis = null;
        imagePlan = null;
        shotPlan = null;

        russianCopy = null;
        russianCopyText = null;
        russianCopyEngine = "";

        batchId = null;
        lastReport = null;

        generatedImages = new ArrayList<String>();
        generatedUrls = new ArrayList<String>();

        checkRecord = null;
    }

    /** 只清下游结果（采集成功后调用），保留本次采集结果 */
    public void clearDownstream() {
        productUnderstanding = null;
        understandResult = null;
        imagePlan = null;
        shotPlan = null;
        russianCopy = null;
        russianCopyText = null;
        russianCopyEngine = "";
        batchId = null;
        lastReport = null;
        generatedImages = new ArrayList<String>();
        generatedUrls = new ArrayList<String>();
        checkRecord = null;
    }
}
