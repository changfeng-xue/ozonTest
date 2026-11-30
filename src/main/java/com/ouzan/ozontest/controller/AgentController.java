package com.ouzan.ozontest.controller;

import com.ouzan.ozontest.core.*;
import com.ouzan.ozontest.core.api.NervGateClient;
import com.ouzan.ozontest.core.api.NervUrls;
import com.ouzan.ozontest.core.log.LogEvent;
import com.ouzan.ozontest.core.log.LogMask;
import com.ouzan.ozontest.core.log.LogSteps;
import com.ouzan.ozontest.core.model.GenerationReport;
import com.ouzan.ozontest.core.model.ImageShotPlan;
import com.ouzan.ozontest.core.model.ProductFacts;
import com.ouzan.ozontest.core.model.RussianCopy;
import com.ouzan.ozontest.core.model.ShotResult;
import com.ouzan.ozontest.core.model.UnderstandResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpSession;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 主控制器：流程各环节的 REST 接口。
 * 流程上下文存在 HttpSession；生成任务按 batchId 存在服务层，便于轮询。
 */
@RestController
public class AgentController {

    private static final String SESSION_KEY = "FLOW_CONTEXT";

    @Autowired private CollectorService collectorService;
    @Autowired private CollectParser collectParser;
    @Autowired private UnderstandService understandService;
    @Autowired private PlanService planService;
    @Autowired private CopyService copyService;
    @Autowired private CheckService checkService;
    @Autowired private ImageGenService imageGenService;
    @Autowired private GeneratedImageStore store;
    @Autowired private CallLogService logs;
    @Autowired private AppConfig config;
    @Autowired private NervGateClient client;
    @Autowired private CatalogService catalog;
    @Autowired private SampleProductData sampleData;

    private FlowContext ctx(HttpSession session) {
        FlowContext c = (FlowContext) session.getAttribute(SESSION_KEY);
        if (c == null) {
            c = new FlowContext();
            session.setAttribute(SESSION_KEY, c);
        }
        return c;
    }

    private Map<String, Object> ok() {
        Map<String, Object> m = new HashMap<String, Object>();
        m.put("success", true);
        return m;
    }

    // ---------- 登录 ----------

    @PostMapping("/api/login")
    public Map<String, Object> login(@RequestBody Map<String, String> body, HttpSession session) {
        String username = body.get("username");
        String password = body.get("password");
        boolean pass = "admin".equals(username) && "admin123".equals(password);
        FlowContext c = ctx(session);
        c.setLoggedIn(pass);
        logs.event(logs.begin(LogSteps.LOGIN, "POST /api/login")
                .status(pass ? "OK" : "WARN")
                .f("req.username", username)
                .f("req.password.len", password == null ? 0 : password.length())
                .f("req.session", tail(session.getId(), 6))
                .f("out.success", pass)
                .f("out.reason", pass ? "OK" : "BAD_CREDENTIAL")
                .detail(pass ? "登录成功" : "登录失败：账号或密码错误"));
        Map<String, Object> m = ok();
        m.put("success", pass);
        m.put("message", pass ? "登录成功" : "账号或密码错误");
        return m;
    }

    @PostMapping("/api/logout")
    public Map<String, Object> logout(HttpSession session) {
        session.invalidate();
        return ok();
    }

    /**
     * 重新开始：清空业务上下文，保留登录态。
     * 不 session.invalidate()，否则会把登录也一起清掉，体验断裂。
     */
    @PostMapping("/api/reset")
    public Map<String, Object> reset(HttpSession session) {
        FlowContext c = ctx(session);
        Map<String, Object> m = ok();
        if (c.isGenerateRunning()) {
            // 正在计费的批次不能被丢掉引用，否则无法继续查询结果
            m.put("success", false);
            m.put("message", "当前有生成任务在运行，请等待完成后再重新开始");
            logs.event(logs.begin(LogSteps.SYS, "POST /api/reset")
                    .status("WARN")
                    .f("out.reason", "GENERATE_RUNNING")
                    .f("out.batchId", c.getBatchId()));
            return m;
        }
        boolean wasLoggedIn = c.isLoggedIn();
        c.resetBusiness();
        m.put("loggedIn", wasLoggedIn);
        logs.event(logs.begin(LogSteps.SYS, "POST /api/reset")
                .status("OK")
                .f("out.keepLogin", wasLoggedIn)
                .f("req.session", tail(session.getId(), 6))
                .detail("重新开始：已清空业务上下文，保留登录态"));
        return m;
    }

    // ---------- 健康检查 ----------

    @GetMapping("/api/health/config")
    public Map<String, Object> health() {
        Map<String, Object> m = ok();
        m.put("diagnostics", config.diagnostics());
        m.put("hasReasoning", config.hasReasoning());
        m.put("hasImage", config.hasImage());
        m.put("reasoningModel", config.getReasoningModel());
        m.put("imageModel", config.getImageModel());
        m.put("urls", new String[]{
                NervUrls.chat(config.getReasoningBaseUrl()),
                NervUrls.images(config.getImageBaseUrl()),
                NervUrls.models(config.getImageBaseUrl())
        });
        // 实时公开价格目录：确认型号可用性与真实单价（不产生费用）
        com.ouzan.ozontest.core.CatalogService.Quote quote = catalog.quoteConfigured();
        m.put("price", quote.describe());
        m.put("priceAvailable", quote.available);
        m.put("priceFromCatalog", quote.fromCatalog);
        m.put("catalogUrl", NervUrls.catalog(config.getImageBaseUrl()));

        logs.event(logs.begin(LogSteps.LOGIN, "GET /api/health/config")
                .f("cfg.hasReasoning", config.hasReasoning())
                .f("cfg.hasImage", config.hasImage())
                .f("cfg.reasoningModel", config.getReasoningModel())
                .f("cfg.imageModel", config.getImageModel())
                .f("cfg.imageSize", config.getImageSize() + " / " + config.getImageAspectRatio())
                .f("cfg.chatUrl", NervUrls.chat(config.getReasoningBaseUrl()))
                .f("cfg.imageUrl", NervUrls.images(config.getImageBaseUrl()))
                .f("cfg.unitPrice", quote.unitPrice)
                .f("cfg.priceFromCatalog", quote.fromCatalog)
                .f("cfg.priceNote", quote.note)
                .f("cfg.logDir", config.getLogDir())
                .f("cfg.outputDir", config.getOutputDir())
                .detail("配置就绪检查"));
        return m;
    }

    /** 只读探测模型列表，用于确认 Key 权限（不产生生图费用） */
    @GetMapping("/api/health/models")
    public Map<String, Object> models() {
        Map<String, Object> m = ok();
        com.ouzan.ozontest.core.api.HttpResult r = client.probeModels();
        m.put("status", r.getStatus());
        m.put("body", r.getBody() == null ? "" : r.getBody());
        logs.event(logs.begin(LogSteps.LOGIN, "GET /api/health/models")
                .status(r.is2xx() ? "OK" : "WARN")
                .f("out.httpStatus", r.getStatus())
                .f("out.body.bytes", r.getBody() == null ? 0 : r.getBody().length())
                .f("out.body.head", LogMask.cutUtf8(r.getBody(), 300))
                .detail("模型列表探测（只读，不产生费用）"));
        return m;
    }

    // ---------- 商品链接 ----------

    @PostMapping("/api/url")
    public Map<String, Object> saveUrl(@RequestBody Map<String, String> body, HttpSession session) {
        FlowContext c = ctx(session);
        String prev = c.getProductUrl();
        c.setProductUrl(body.get("url"));
        String url = c.getProductUrl();
        boolean changed = url != null && !url.equals(prev);
        logs.event(logs.begin(LogSteps.URL, "POST /api/url")
                .status(url == null || url.trim().isEmpty() ? "WARN" : "OK")
                .f("req.url", url)
                .f("req.url.host", hostOf(url))
                .f("req.url.offerId", offerIdOf(url))
                .f("out.changed", changed)
                .detail(url == null || url.trim().isEmpty() ? "链接为空" : "已保存商品链接"));
        Map<String, Object> m = ok();
        m.put("url", c.getProductUrl());
        return m;
    }

    // ---------- 采集 ----------

    @PostMapping("/api/collect")
    public Map<String, Object> collect(@RequestBody Map<String, String> body, HttpSession session) {
        FlowContext c = ctx(session);
        String mode = body.get("mode") == null ? "auto" : body.get("mode");
        if (body.get("url") != null && !body.get("url").trim().isEmpty()) {
            c.setProductUrl(body.get("url").trim());
        }
        String result;
        String source;
        String message = "";
        boolean fallback = false;

        if ("sample".equals(mode)) {
            result = collectorService.collectSample();
            source = "sample";
        } else if ("import".equals(mode)) {
            result = collectorService.importJson(body.get("json"));
            source = "plugin";
        } else {
            String url = c.getProductUrl();
            if (sampleData.isSampleUrl(url)) {
                // 默认链接就是内置示例商品：直接用示例数据（本身即为插件导出格式），来源如实标为 sample
                result = collectorService.collectSample();
                source = "sample";
                message = "该链接为内置示例商品，使用示例数据（与官方插件导出格式一致）";
            } else {
                result = collectorService.collectFromUrl(url);
                if (result.contains("\"ok\":false")) {
                    // 抓取失败必须直接失败：不允许把别的商品悄悄替换成示例数据
                    c.setFacts(null);
                    c.setCollectedJson(null);
                    c.setCollectSource("");
                    c.clearDownstream();
                    String reason = extractField(result, "message");
                    if (reason == null) reason = "未知原因";
                    reason = reason.trim();
                    if (!reason.endsWith("。") && !reason.endsWith(".")) reason = reason + "。";
                    logs.event(logs.begin(LogSteps.COLLECT, "POST /api/collect")
                            .status("ERR")
                            .f("req.mode", mode)
                            .f("req.url", url)
                            .f("out.fallback", false)
                            .f("out.error", extractField(result, "code"))
                            .detail("自动抓取失败，未回落示例数据：" + reason));
                    Map<String, Object> m = ok();
                    m.put("success", false);
                    m.put("message", "自动抓取失败：" + reason
                            + "1688 详情页有反爬，请改用「导入插件 JSON」导入官方插件导出的数据。");
                    m.put("data", result);
                    m.put("cleared", true);
                    m.put("needImport", true);
                    m.put("fallback", false);
                    return m;
                }
                source = "auto";
            }
        }

        if (result.contains("\"ok\":false")) {
            String rawIn = body.get("json") != null ? body.get("json") : result;
            // 失败必须清空旧事实：否则用户点「下一步」，理解环节会拿上一件商品的数据继续跑
            c.setFacts(null);
            c.setCollectedJson(null);
            c.setCollectSource("");
            c.clearDownstream();
            logs.event(logs.begin(LogSteps.COLLECT, "POST /api/collect")
                    .status("ERR")
                    .f("req.mode", mode)
                    .f("req.url", c.getProductUrl())
                    .f("req.json.bytes", rawIn == null ? 0 : rawIn.length())
                    .f("out.success", false)
                    .f("out.error", extractField(result, "code"))
                    .f("out.message", extractField(result, "message"))
                    .detail("采集失败，未进入解析，已清空上下文")
                    .block("collect.raw", rawIn, config.getLogMaxBlockBytes()));
            Map<String, Object> m = ok();
            m.put("success", false);
            m.put("message", extractField(result, "message"));
            m.put("data", result);
            m.put("cleared", true);
            m.put("needImport", true);
            return m;
        }

        CollectParser.Parsed parsed = collectParser.parseWithSchema(result);
        ProductFacts facts = parsed.facts;
        CollectSchemaReport schema = parsed.schema;
        facts.sourceType = source;
        if (facts.sourceUrl == null) {
            facts.sourceUrl = c.getProductUrl();
        }
        c.setCollectedJson(result);
        c.setFacts(facts);
        c.setCollectSource(source);
        c.setCollectMessage(message);
        // 重新采集后清空下游结果，避免脏数据串用
        c.clearDownstream();

        // 诊断要点：recognized/ignored 能一眼看出「字段名对不上」，这是下游全 UNKNOWN 的根因所在
        String rawIn = body.get("json") != null ? body.get("json") : result;
        boolean schemaSuspect = schema.recognized() <= 1 && schema.topLevelKeys.size() >= 3;
        LogEvent ev = logs.begin(LogSteps.COLLECT, "POST /api/collect")
                .status(fallback || schemaSuspect ? "WARN" : "OK")
                .f("req.mode", mode)
                .f("req.url", c.getProductUrl())
                .f("req.json.bytes", rawIn == null ? 0 : rawIn.length())
                .f("req.json.sha1", LogMask.sha1(rawIn))
                .f("schema.keys", schema.topLevelKeys.size())
                .f("schema.recognized", schema.recognized())
                .f("schema.mapped", schema.mappedCount())
                .f("schema.ignored", schema.unrecognized.size())
                .f("schema.map", String.join(",", schema.mapped))
                .f("schema.ignored.list", String.join(",", schema.unrecognized))
                .f("schema.emptyFacts", String.join(",", schema.emptyFacts))
                .f("schema.hint", schema.hint)
                .f("out.source", source)
                .f("out.fallback", fallback)
                .f("out.images", facts.imageUrls.size())
                .f("out.missing", facts.missingFacts.size())
                .f("facts.title", facts.title)
                .f("facts.priceRange", facts.priceRange)
                .f("facts.category", facts.sourceCategory)
                .f("facts.attributes", facts.attributes.size())
                .f("facts.strong", facts.strongAttributes().size())
                .f("facts.weak.list", String.join(",", facts.weakAttributes))
                .f("facts.dimensions", facts.dimensions.describe())
                .detail((fallback ? "[已回落示例数据] " : "") + "来源=" + source
                        + "，识别顶层键 " + schema.recognized() + "/" + schema.topLevelKeys.size()
                        + "，解析出属性 " + facts.attributes.size() + " 条（强证据 "
                        + facts.strongAttributes().size() + " 条），图片 " + facts.imageUrls.size() + " 张");
        if (config.isLogBody()) {
            ev.block("collect.raw", rawIn, config.getLogMaxBlockBytes());
        }
        logs.event(ev);

        Map<String, Object> m = ok();
        m.put("data", result);
        m.put("source", source);
        m.put("message", message);
        m.put("fallback", fallback);
        m.put("facts", facts);
        m.put("missingFacts", facts.missingFacts);
        return m;
    }

    // ---------- 商品理解 ----------

    @PostMapping("/api/understand")
    public Map<String, Object> understand(HttpSession session) {
        FlowContext c = ctx(session);
        if (c.getFacts() == null) {
            Map<String, Object> m = ok();
            m.put("success", false);
            m.put("message", "请先在采集步骤获取商品数据");
            logs.event(logs.begin(LogSteps.UNDERSTAND, "POST /api/understand")
                    .status("WARN").f("out.reason", "NO_FACTS")
                    .detail("未采集就点商品理解"));
            return m;
        }
        if (c.getFacts().isEmpty()) {
            Map<String, Object> m = ok();
            m.put("success", false);
            m.put("message", "采集数据为空（无标题、无属性、无图片），请重新采集或改用「导入插件 JSON」");
            logs.event(logs.begin(LogSteps.UNDERSTAND, "POST /api/understand")
                    .status("WARN").f("out.reason", "EMPTY_FACTS")
                    .detail("facts 为空壳，拒绝理解，避免产出无依据内容"));
            return m;
        }
        long t0 = System.currentTimeMillis();
        UnderstandResult ur = understandService.understand(c.getFacts());
        String text = understandService.render(c.getFacts(), ur);
        c.setUnderstandResult(ur);
        c.setProductUnderstanding(text);
        int spCount = ur.sellingPoints == null ? 0 : ur.sellingPoints.size();
        int cautionCount = ur.cautions == null ? 0 : ur.cautions.size();
        logs.event(logs.begin(LogSteps.UNDERSTAND, "POST /api/understand")
                .status(spCount == 0 ? "WARN" : ("template".equals(ur.engine) ? "WARN" : "OK"))
                .ms(System.currentTimeMillis() - t0)
                .f("req.facts.sourceType", c.getFacts().sourceType)
                .f("req.facts.title", c.getFacts().title)
                .f("req.facts.missing", c.getFacts().missingFacts.size())
                .f("req.facts.dimensions", c.getFacts().dimensions.describe())
                .f("out.engine", ur.engine)
                .f("out.elapsedMs", ur.elapsedMs)
                .f("out.sellingPoints", spCount)
                .f("out.cautions", cautionCount)
                .f("out.degrade", degradeReason(ur.cautions))
                .detail(spCount + " 条卖点，引擎 " + ur.engine));

        Map<String, Object> m = ok();
        m.put("data", text);
        m.put("engine", ur.engine);
        m.put("elapsedMs", ur.elapsedMs);
        m.put("sellingPoints", ur.sellingPoints);
        m.put("cautions", ur.cautions);
        m.put("facts", c.getFacts());
        return m;
    }

    // ---------- 参考分析 ----------

    @GetMapping("/api/reference/default")
    public Map<String, Object> defaultReference() {
        String text = buildDefaultReference();
        logs.event(logs.begin(LogSteps.REFERENCE, "GET /api/reference/default")
                .f("out.source", "DEFAULT_TEMPLATE")
                .f("out.bytes", text.length())
                .f("out.sha1", LogMask.sha1(text))
                .detail("读取默认参考分析模板"));
        Map<String, Object> m = ok();
        m.put("data", text);
        return m;
    }

    @PostMapping("/api/reference")
    public Map<String, Object> saveReference(@RequestBody Map<String, String> body, HttpSession session) {
        FlowContext c = ctx(session);
        String content = body.get("content");
        boolean usedDefault = content == null || content.trim().isEmpty();
        c.setReferenceAnalysis(usedDefault ? buildDefaultReference() : content);
        String saved = c.getReferenceAnalysis();
        LogEvent ev = logs.begin(LogSteps.REFERENCE, "POST /api/reference")
                .status(usedDefault ? "WARN" : "OK")
                .f("req.content.bytes", content == null ? 0 : content.length())
                .f("req.content.empty", usedDefault)
                .f("out.bytes", saved == null ? 0 : saved.length())
                .f("out.sha1", LogMask.sha1(saved))
                .f("out.usedDefault", usedDefault)
                .detail(usedDefault ? "内容为空，已回填默认模板" : "已保存参考分析");
        if (config.isLogBody()) {
            ev.block("reference.content", saved, config.getLogMaxBlockBytes());
        }
        logs.event(ev);
        Map<String, Object> m = ok();
        m.put("data", saved);
        return m;
    }

    // ---------- 套图规划 ----------

    @GetMapping("/api/plan/default")
    public Map<String, Object> defaultPlan(HttpSession session) {
        FlowContext c = ctx(session);
        if (c.getFacts() == null) {
            // 原来这里会 NPE 抛 500，页面无提示且不留日志
            logs.event(logs.begin(LogSteps.PLAN, "GET /api/plan/default")
                    .status("WARN").f("out.reason", "NO_FACTS")
                    .detail("未采集就点默认规划"));
            Map<String, Object> m = ok();
            m.put("success", false);
            m.put("message", "请先完成商品采集，再生成套图规划");
            return m;
        }
        ImageShotPlan plan = planService.template(c.getFacts(), c.getUnderstandResult());
        String text = planService.render(c.getFacts(), plan);
        logs.event(logs.begin(LogSteps.PLAN, "GET /api/plan/default")
                .f("req.facts.title", c.getFacts().title)
                .f("req.understand.present", c.getUnderstandResult() != null)
                .f("out.shots", plan.shots.size())
                .f("out.types", shotTypes(plan))
                .f("out.bytes", text.length())
                .f("out.sha1", LogMask.sha1(text))
                .detail("使用模板规划（" + plan.shots.size() + " 张）"));
        Map<String, Object> m = ok();
        m.put("data", text);
        m.put("shots", plan.shots);
        return m;
    }

    @PostMapping("/api/plan/ai")
    public Map<String, Object> planAi(HttpSession session) {
        FlowContext c = ctx(session);
        if (c.getFacts() == null) {
            Map<String, Object> m = ok();
            m.put("success", false);
            m.put("message", "请先完成采集与商品理解");
            return m;
        }
        if (c.getFacts().isEmpty()) {
            Map<String, Object> m = ok();
            m.put("success", false);
            m.put("message", "采集数据为空，无法规划套图，请重新采集或改用「导入插件 JSON」");
            return m;
        }
        long t0 = System.currentTimeMillis();
        ImageShotPlan plan = planService.plan(c.getFacts(), c.getUnderstandResult());
        String text = planService.render(c.getFacts(), plan);
        c.setShotPlan(plan);
        c.setImagePlan(text);
        String degrade = plan.globalStyle != null && plan.globalStyle.contains("回退模板")
                ? plan.globalStyle.substring(Math.max(0, plan.globalStyle.indexOf("注：")))
                : "";
        logs.event(logs.begin(LogSteps.PLAN, "POST /api/plan/ai")
                .status("template".equals(plan.engine) ? "WARN" : "OK")
                .ms(System.currentTimeMillis() - t0)
                .f("req.facts.title", c.getFacts().title)
                .f("req.facts.missing", c.getFacts().missingFacts.size())
                .f("req.understand.sp", c.getUnderstandResult() == null || c.getUnderstandResult().sellingPoints == null
                        ? 0 : c.getUnderstandResult().sellingPoints.size())
                .f("out.engine", plan.engine)
                .f("out.elapsedMs", plan.elapsedMs)
                .f("out.shots", plan.shots.size())
                .f("out.types", shotTypes(plan))
                .f("out.sizeShotHeadline", sizeShotHeadline(plan))
                .f("out.degrade", degrade)
                .detail(plan.shots.size() + " 张，引擎 " + plan.engine));

        Map<String, Object> m = ok();
        m.put("data", text);
        m.put("shots", plan.shots);
        m.put("engine", plan.engine);
        m.put("elapsedMs", plan.elapsedMs);
        return m;
    }

    @PostMapping("/api/plan")
    public Map<String, Object> savePlan(@RequestBody Map<String, String> body, HttpSession session) {
        FlowContext c = ctx(session);
        String content = body.get("content");
        c.setImagePlan(content);
        LogEvent ev = logs.begin(LogSteps.PLAN, "POST /api/plan")
                .f("req.content.bytes", content == null ? 0 : content.length())
                .f("req.content.empty", content == null || content.trim().isEmpty())
                .f("out.bytes", content == null ? 0 : content.length())
                .f("out.sha1", LogMask.sha1(content))
                .detail("保存手工编辑的套图规划");
        if (config.isLogBody()) {
            ev.block("plan.content", content, config.getLogMaxBlockBytes());
        }
        logs.event(ev);
        Map<String, Object> m = ok();
        m.put("data", c.getImagePlan());
        return m;
    }

    // ---------- 俄语文案 ----------

    @PostMapping("/api/copy/ai")
    public Map<String, Object> copyAi(HttpSession session) {
        FlowContext c = ctx(session);
        if (c.getFacts() == null) {
            Map<String, Object> m = ok();
            m.put("success", false);
            m.put("message", "请先完成采集");
            logs.event(logs.begin(LogSteps.COPY, "POST /api/copy/ai")
                    .status("WARN").f("out.reason", "NO_FACTS")
                    .detail("未采集就点俄语文案"));
            return m;
        }
        if (c.getFacts().isEmpty()) {
            Map<String, Object> m = ok();
            m.put("success", false);
            m.put("message", "采集数据为空，无法生成文案，请重新采集或改用「导入插件 JSON」");
            logs.event(logs.begin(LogSteps.COPY, "POST /api/copy/ai")
                    .status("WARN").f("out.reason", "EMPTY_FACTS")
                    .detail("facts 为空壳，拒绝生成文案"));
            return m;
        }
        long t0 = System.currentTimeMillis();
        RussianCopy copy = copyService.generate(c.getFacts(), c.getUnderstandResult());
        String text = copyService.render(c.getFacts(), copy);
        c.setRussianCopy(copy);
        c.setRussianCopyText(text);
        c.setRussianCopyEngine(copy.engine);
        int bullets = copy.bullets == null ? 0 : copy.bullets.size();
        logs.event(logs.begin(LogSteps.COPY, "POST /api/copy/ai")
                .status("template".equals(copy.engine) ? "WARN" : "OK")
                .ms(System.currentTimeMillis() - t0)
                .f("req.facts.title", c.getFacts().title)
                .f("req.understand.sp", c.getUnderstandResult() == null || c.getUnderstandResult().sellingPoints == null
                        ? 0 : c.getUnderstandResult().sellingPoints.size())
                .f("out.engine", copy.engine)
                .f("out.elapsedMs", copy.elapsedMs)
                .f("out.title", copy.title)
                .f("out.bullets", bullets)
                .f("out.sizeLine", copy.sizeLine)
                .detail(bullets + " 条卖点，引擎 " + copy.engine));

        Map<String, Object> m = ok();
        m.put("data", text);
        m.put("json", copy);
        m.put("engine", copy.engine);
        m.put("elapsedMs", copy.elapsedMs);
        return m;
    }

    // ---------- 生图 ----------

    @PostMapping("/api/generate/start")
    public Map<String, Object> generateStart(@RequestBody(required = false) Map<String, Object> body, HttpSession session) {
        FlowContext c = ctx(session);
        Map<String, Object> m = ok();

        if (c.getFacts() == null) {
            m.put("success", false);
            m.put("message", "请先完成采集");
            logs.event(logs.begin(LogSteps.IMAGE, "POST /api/generate/start")
                    .status("WARN").f("out.reason", "NO_FACTS")
                    .detail("未采集就点开始生成"));
            return m;
        }
        if (c.isGenerateRunning()) {
            m.put("success", false);
            m.put("message", "当前已有生成任务在运行，请等待完成");
            m.put("batchId", c.getBatchId());
            logs.event(logs.begin(LogSteps.IMAGE, "POST /api/generate/start")
                    .status("WARN").f("out.reason", "ALREADY_RUNNING")
                    .f("out.batchId", c.getBatchId())
                    .detail("已有生成任务在运行，本次请求被拒绝"));
            return m;
        }

        boolean dryRun = body != null && Boolean.TRUE.equals(body.get("dryRun"));
        if (body != null && body.get("copy") instanceof String) {
            c.setRussianCopyText((String) body.get("copy"));
        }

        ImageShotPlan plan = c.getShotPlan();
        if (plan == null) {
            plan = planService.template(c.getFacts(), c.getUnderstandResult());
            c.setShotPlan(plan);
        }
        // limit：只先生成前 N 张，用于低成本验证参考图链路（官方建议先验通再批量）
        int requestedLimit = 0;
        if (body != null && body.get("limit") != null) {
            try {
                requestedLimit = Integer.parseInt(String.valueOf(body.get("limit")));
            } catch (NumberFormatException e) {
                requestedLimit = 0;
            }
            if (requestedLimit > 0 && requestedLimit < plan.shots.size()) {
                ImageShotPlan sub = new ImageShotPlan();
                sub.shots = new java.util.ArrayList<ImageShotPlan.Shot>(plan.shots.subList(0, requestedLimit));
                plan = sub;
            }
        }
        RussianCopy copy = c.getRussianCopy();
        if (copy == null) {
            copy = copyService.template(c.getFacts());
        }

        String batchId = store.newBatchId();
        c.setBatchId(batchId);
        c.setGenerateRunning(true);

        GenerationReport report = imageGenService.start(batchId, plan, c.getFacts(), copy, dryRun);
        c.setLastReport(report);
        // dryRun 是同步返回的，不会走异步完成回调，必须立即释放运行标志
        if (dryRun) {
            c.setGenerateRunning(false);
        }

        logs.event(logs.begin(LogSteps.IMAGE, "POST /api/generate/start")
                .status(dryRun ? "DRY" : "OK")
                .batch(batchId)
                .f("req.dryRun", dryRun)
                .f("req.limit", requestedLimit)
                .f("req.copy.bytes", c.getRussianCopyText() == null ? 0 : c.getRussianCopyText().length())
                .f("req.copy.empty", c.getRussianCopyText() == null || c.getRussianCopyText().trim().isEmpty())
                .f("req.plan.shots", plan.shots.size())
                .f("req.plan.types", shotTypes(plan))
                .f("req.facts.images", c.getFacts().imageUrls.size())
                .f("cfg.model", config.getImageModel())
                .f("cfg.size", config.getImageSize())
                .f("cfg.ratio", config.getImageAspectRatio())
                .f("cfg.concurrency", config.getImageConcurrency())
                .f("cfg.withReference", config.isImageWithReference())
                .f("cfg.hasImageKey", config.hasImage())
                .f("out.count", plan.shots.size())
                .f("out.unitPrice", report.unitPrice)
                .f("out.estimatedCost", report.estimatedCost)
                .f("out.priceNote", report.priceNote)
                .f("out.state", report.state)
                .detail((dryRun ? "[dryRun 只出 prompt] " : "") + "批次 " + batchId
                        + " 共 " + plan.shots.size() + " 张，预估 " + report.estimatedCost + " 元"));

        m.put("batchId", batchId);
        m.put("count", plan.shots.size());
        m.put("dryRun", dryRun);
        m.put("estimatedCost", report.estimatedCost);
        m.put("unitPrice", report.unitPrice);
        m.put("priceNote", report.priceNote);
        m.put("model", config.getImageModel());
        m.put("imageSize", config.getImageSize());
        m.put("aspectRatio", config.getImageAspectRatio());
        return m;
    }

    @GetMapping("/api/generate/status")
    public Map<String, Object> generateStatus(@RequestParam String batchId, HttpSession session) {
        FlowContext c = ctx(session);
        GenerationReport report = imageGenService.report(batchId);
        Map<String, Object> m = ok();
        if (report == null) {
            m.put("success", false);
            m.put("message", "未找到该批次");
            // 前端每 2 秒轮询，同一 batchId 只记首次，避免刷屏
            if (statusSeen.add("NOTFOUND:" + batchId)) {
                logs.event(logs.begin(LogSteps.IMAGE, "GET /api/generate/status")
                        .status("ERR").batch(batchId).f("out.reason", "NOT_FOUND")
                        .detail("批次不存在（可能是服务重启后内存状态丢失）"));
            }
            return m;
        }
        report.recompute();
        if (report.finished()) {
            // 兜底收敛：即使异步收尾漏了置位，这里也能把批次判为 DONE
            report.finishIfDone();
            imageGenService.summarizeIfDone(report);
            if (c.isGenerateRunning()) {
                c.setGenerateRunning(false);
                imageGenService.flushIdem();
                c.setGeneratedImages(collectPaths(report));
                c.setGeneratedUrls(collectUrls(report));
            }
        }
        logStatusChange(report);
        m.put("report", report);
        m.put("logs", logs.recent(20));
        return m;
    }

    @PostMapping("/api/generate/resume")
    public Map<String, Object> generateResume(@RequestBody Map<String, String> body, HttpSession session) {
        FlowContext c = ctx(session);
        String batchId = body.get("batchId");
        if (batchId == null) batchId = c.getBatchId();
        GenerationReport report = imageGenService.resume(batchId);
        Map<String, Object> m = ok();
        if (report == null) {
            m.put("success", false);
            m.put("message", "未找到该批次");
            logs.event(logs.begin(LogSteps.IMAGE, "POST /api/generate/resume")
                    .status("ERR").f("req.batchId", batchId).f("out.reason", "NOT_FOUND")
                    .detail("继续查询失败：批次不存在"));
            return m;
        }
        c.setGeneratedImages(collectPaths(report));
        c.setGeneratedUrls(collectUrls(report));
        int ok = 0, failed = 0;
        for (ShotResult r : report.items) {
            if ("SUCCESS".equals(r.status)) ok++;
            else if ("FAILED".equals(r.status) || "PLACEHOLDER".equals(r.status)) failed++;
        }
        logs.event(logs.begin(LogSteps.IMAGE, "POST /api/generate/resume")
                .status(failed > 0 ? "WARN" : "OK")
                .batch(batchId)
                .f("req.batchId.from", body.get("batchId") == null ? "SESSION" : "BODY")
                .f("out.state", report.state)
                .f("out.success", ok)
                .f("out.failed", failed)
                .detail("继续查询（只 GET 原任务，不重新提交）"));
        m.put("report", report);
        return m;
    }

    private List<String> collectPaths(GenerationReport report) {
        List<String> list = new ArrayList<String>();
        for (ShotResult r : report.items) {
            if (r.filePath != null) list.add(r.filePath);
        }
        return list;
    }

    private List<String> collectUrls(GenerationReport report) {
        List<String> list = new ArrayList<String>();
        for (ShotResult r : report.items) {
            if (r.url != null) list.add(r.url);
        }
        return list;
    }

    // ---------- 自检 ----------

    @GetMapping("/api/check/default")
    public Map<String, Object> defaultCheck(HttpSession session) {
        Map<String, Object> m = ok();
        FlowContext c = ctx(session);
        boolean hasFacts = c.getFacts() != null;
        if (hasFacts) {
            m.put("data", checkService.build(c.getFacts(), c.getUnderstandResult(),
                    c.getShotPlan(), c.getRussianCopy(), c.getLastReport()));
        } else {
            m.put("data", "【自检与对比记录】\n请先完成采集与生成。\n");
        }
        String text = String.valueOf(m.get("data"));
        logs.event(logs.begin(LogSteps.CHECK, "GET /api/check/default")
                .status(hasFacts ? "OK" : "WARN")
                .f("req.facts.present", hasFacts)
                .f("out.bytes", text.length())
                .f("out.placeholder", !hasFacts)
                .detail(hasFacts ? "读取自检记录模板" : "未采集，返回占位文本"));
        return m;
    }

    @PostMapping("/api/check/auto")
    public Map<String, Object> checkAuto(HttpSession session) {
        FlowContext c = ctx(session);
        Map<String, Object> m = ok();
        if (c.getFacts() == null) {
            m.put("success", false);
            m.put("message", "请先完成采集");
            logs.event(logs.begin(LogSteps.CHECK, "POST /api/check/auto")
                    .status("WARN").f("out.reason", "NO_FACTS")
                    .detail("未采集就点自动生成自检"));
            return m;
        }
        String text = checkService.build(c.getFacts(), c.getUnderstandResult(),
                c.getShotPlan(), c.getRussianCopy(), c.getLastReport());
        c.setCheckRecord(text);
        LogEvent ev = logs.begin(LogSteps.CHECK, "POST /api/check/auto")
                .f("req.facts.title", c.getFacts().title)
                .f("req.facts.missing", c.getFacts().missingFacts.size())
                .f("req.report.state", c.getLastReport() == null ? "NONE" : c.getLastReport().state)
                .f("out.bytes", text.length())
                .f("out.sha1", LogMask.sha1(text))
                .detail("自动生成自检记录");
        if (config.isLogBody()) {
            ev.block("check.record", text, config.getLogMaxBlockBytes());
        }
        logs.event(ev);
        m.put("data", text);
        return m;
    }

    @PostMapping("/api/check")
    public Map<String, Object> saveCheck(@RequestBody Map<String, String> body, HttpSession session) {
        String content = body.get("content");
        ctx(session).setCheckRecord(content);
        LogEvent ev = logs.begin(LogSteps.CHECK, "POST /api/check")
                .f("req.content.bytes", content == null ? 0 : content.length())
                .f("out.sha1", LogMask.sha1(content))
                .detail("保存手工编辑的自检记录");
        if (config.isLogBody()) {
            ev.block("check.content", content, config.getLogMaxBlockBytes());
        }
        logs.event(ev);
        return ok();
    }

    // ---------- 日志与汇总 ----------

    @GetMapping("/api/log/recent")
    public Map<String, Object> recentLogs() {
        Map<String, Object> m = ok();
        m.put("logs", logs.recent(50));
        return m;
    }

    @GetMapping("/api/summary")
    public Map<String, Object> summary(HttpSession session) {
        FlowContext c = ctx(session);
        Map<String, Object> m = ok();
        m.put("productUrl", c.getProductUrl());
        m.put("collectSource", c.getCollectSource());
        m.put("facts", c.getFacts());
        m.put("productUnderstanding", c.getProductUnderstanding());
        m.put("referenceAnalysis", c.getReferenceAnalysis());
        m.put("imagePlan", c.getImagePlan());
        m.put("russianCopy", c.getRussianCopyText());
        m.put("batchId", c.getBatchId());
        m.put("generatedUrls", c.getGeneratedUrls());
        m.put("checkRecord", c.getCheckRecord());
        logs.event(logs.begin(LogSteps.SYS, "GET /api/summary")
                .f("out.facts.present", c.getFacts() != null)
                .f("out.understanding.bytes", c.getProductUnderstanding() == null ? 0 : c.getProductUnderstanding().length())
                .f("out.plan.bytes", c.getImagePlan() == null ? 0 : c.getImagePlan().length())
                .f("out.copy.bytes", c.getRussianCopyText() == null ? 0 : c.getRussianCopyText().length())
                .f("out.batchId", c.getBatchId())
                .f("out.generatedUrls", c.getGeneratedUrls() == null ? 0 : c.getGeneratedUrls().size())
                .f("out.check.present", c.getCheckRecord() != null)
                .detail("获取流程汇总（可用于诊断重启后 session 是否丢失）"));
        return m;
    }

    // ---------- 内部工具 ----------

    /** 轮询降噪用的状态快照：只在变化或心跳时写日志 */
    private final java.util.Map<String, String> statusDigest =
            new java.util.concurrent.ConcurrentHashMap<String, String>();
    private final java.util.Map<String, String> shotDigest =
            new java.util.concurrent.ConcurrentHashMap<String, String>();
    private final java.util.Map<String, Long> statusLastLog =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private final java.util.Set<String> statusSeen =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    /**
     * 状态轮询降噪：前端每 2 秒拉一次，全记会把日志淹掉。
     * 只在「批次状态变化 / 单张状态变化 / 首次 / 超过 60 秒心跳」时落一条。
     */
    private void logStatusChange(GenerationReport report) {
        StringBuilder digest = new StringBuilder();
        digest.append(report.state).append('|')
                .append(report.successCount).append('/').append(report.degradedCount).append('/')
                .append(report.placeholderCount).append('/').append(report.failedCount);
        StringBuilder changed = new StringBuilder();
        for (ShotResult r : report.items) {
            String now = r.status + "|" + nvl(r.level) + "|" + nvl(r.failureKind);
            digest.append('|').append(r.shotId).append(':').append(now);
            String prev = shotDigest.put(report.batchId + "/" + r.shotId, now);
            if (prev != null && !prev.equals(now)) {
                if (changed.length() > 0) changed.append(", ");
                changed.append(r.shotId).append(':').append(prev).append("->").append(now);
            }
        }
        String d = digest.toString();
        String prevD = statusDigest.put(report.batchId, d);
        boolean first = prevD == null;
        boolean stateChanged = prevD != null && !prevD.equals(d);
        long now = System.currentTimeMillis();
        Long last = statusLastLog.get(report.batchId);
        boolean heartbeat = last == null || now - last > 60000L;
        if (!first && !stateChanged && !heartbeat) {
            return;
        }
        statusLastLog.put(report.batchId, now);

        String status = "DONE".equals(report.state) ? "OK"
                : ("ABORTED".equals(report.state) ? "ERR" : (first ? "INFO" : "CHANGE"));
        logs.event(logs.begin(LogSteps.IMAGE, "GET /api/generate/status")
                .status(status)
                .batch(report.batchId)
                .f("req.batchId", report.batchId)
                .f("out.state", report.state)
                .f("out.counts", "ok:" + report.successCount + "/deg:" + report.degradedCount
                        + "/ph:" + report.placeholderCount + "/fail:" + report.failedCount)
                .f("out.changed", changed.length() == 0 ? "" : changed.toString())
                .f("out.elapsedMs", report.totalElapsedMs)
                .detail("进度变化：" + report.successCount + "/" + report.items.size()
                        + " 成功，state=" + report.state));
    }

    private static String shotTypes(ImageShotPlan plan) {
        if (plan == null || plan.shots == null) return "";
        StringBuilder sb = new StringBuilder();
        for (ImageShotPlan.Shot s : plan.shots) {
            if (sb.length() > 0) sb.append(',');
            sb.append(s.type);
        }
        return sb.toString();
    }

    private static String sizeShotHeadline(ImageShotPlan plan) {
        if (plan == null || plan.shots == null) return "";
        for (ImageShotPlan.Shot s : plan.shots) {
            if ("size".equals(s.type)) return s.ruHeadline;
        }
        return "";
    }

    /** 从卖点/注意事项里提取降级原因，便于日志直接看出「为什么是模板结果」 */
    private static String degradeReason(java.util.List<String> cautions) {
        if (cautions == null) return "";
        for (String c : cautions) {
            if (c != null && c.contains("LLM 调用失败")) return c;
        }
        return "";
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }

    /** 取字符串尾部 n 位，用于日志里标注 session 而不泄露完整 id */
    private static String tail(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(s.length() - n);
    }

    /** 从 URL 里取 host，日志用 */
    private static String hostOf(String url) {
        if (url == null) return "";
        try {
            java.net.URI u = java.net.URI.create(url.trim());
            return u.getHost() == null ? "" : u.getHost();
        } catch (Exception e) {
            return "";
        }
    }

    /** 从 URL 里取 1688 offerId，日志用（能一眼看出是不是同一件商品） */
    private static String offerIdOf(String url) {
        if (url == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("/offer/(\\d+)").matcher(url);
        return m.find() ? m.group(1) : "";
    }

    private String extractField(String json, String field) {
        try {
            com.google.gson.JsonObject o = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            if (o.has(field)) return o.get(field).getAsString();
        } catch (Exception ignored) {
        }
        return "";
    }

    private String buildDefaultReference() {
        StringBuilder sb = new StringBuilder();
        sb.append("【Ozon 参考套图分析】\n");
        sb.append("========================================\n\n");
        sb.append("一、实际查看的参考商品\n");
        sb.append("  · 参考清单：materials/ozon-references.md（《ozon站前优质ai套图商品.docx》共 10 款）\n");
        sb.append("  · 请逐张打开商品页查看完整套图，记录链接与失效替代链接。\n\n");
        sb.append("二、参考套图的组织方式\n");
        sb.append("  · 主图：商品主体占比约 60-70%，纯浅色背景，仅 1 个卖点短句；\n");
        sb.append("  · 细节图：局部特写 + 材质/工艺说明；\n");
        sb.append("  · 卖点图：左侧文案块 + 右侧商品，图标化表达；\n");
        sb.append("  · 尺寸图：虚线标注 + 明确单位，测量对象单一；\n");
        sb.append("  · 场景图：真实生活场景，主体清晰不抢戏。\n\n");
        sb.append("三、可借鉴的设计方法\n");
        sb.append("  · 统一浅灰/米白背景，整套色温一致；\n");
        sb.append("  · 俄语文案层级：主标题 1 行 + 副标题 1 行，字号对比明显；\n");
        sb.append("  · 各图信息不重复：主图讲定位，细节讲工艺，卖点讲收益，场景讲用途。\n\n");
        sb.append("四、访问与检索问题记录\n");
        sb.append("  · 1688 详情页存在反爬（punish 验证页），改用官方插件导出 JSON；\n");
        sb.append("  · Ozon 页面为境外站点，需自行完成网络环境配置（不记录凭证）。\n");
        return sb.toString();
    }

    private String buildDefaultPlan() {
        return "请点击「AI 生成规划」生成 6 张套图规划。\n";
    }
}
