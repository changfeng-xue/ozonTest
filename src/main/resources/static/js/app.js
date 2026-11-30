$(function () {

    // ============ 默认商品链接（本项目选定的演示商品：350ml 真空保温杯） ============
    var DEFAULT_URL = "https://detail.1688.com/offer/704639068242.html";

    var STEPS = [
        { id: "step-url",        name: "链接输入" },
        { id: "step-collect",    name: "商品采集" },
        { id: "step-understand", name: "商品理解" },
        { id: "step-reference",  name: "参考分析" },
        { id: "step-plan",       name: "套图规划" },
        { id: "step-generate",   name: "文案与生图" },
        { id: "step-result",     name: "成图结果" },
        { id: "step-check",      name: "自检记录" }
    ];

    var currentStep = 0;
    var currentBatchId = null;
    var pollTimer = null;
    var lastReport = null;
    // 这两个守卫若不清，第二轮会直接复用上一商品的分析/自检文本
    var refLoaded = false;
    var checkLoaded = false;

    /** 采集换了商品后，把下游所有展示区与内存状态一并清空 */
    function resetDownstream() {
        if (pollTimer) { clearInterval(pollTimer); pollTimer = null; }
        currentBatchId = null;
        lastReport = null;
        refLoaded = false;
        checkLoaded = false;

        $("#understand-result").val("");
        $("#understand-engine").hide();
        $("#btn-understand-next").prop("disabled", true);

        $("#plan-content").val("");
        $("#plan-cards").html("");
        $("#plan-engine").hide();

        $("#copy-content").val("");
        $("#copy-engine").hide();

        $("#result-grid").html("");
        $("#check-content").val("");

        $("#progress-wrap").hide();
        $("#progress-inner").css("width", "0%");
        $("#progress-text").text("");
        $("#generate-errors").html("");
        $("#btn-generate-next").prop("disabled", true);
        $("#btn-resume").hide();

        $("#reference-content").val("");
        $("#btn-collect-next").prop("disabled", true);
    }

    function esc(s) {
        return String(s == null ? "" : s).replace(/[&<>"']/g, function (c) {
            return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c];
        });
    }

    // ============ 步骤条 ============
    function renderStepsBar() {
        var html = "";
        for (var i = 0; i < STEPS.length; i++) {
            var cls = "step-indicator";
            if (i === currentStep) cls += " active";
            else if (i < currentStep) cls += " done";
            html += '<div class="' + cls + '">'
                + '<div class="step-dot">' + (i + 2) + '</div>'
                + '<span class="step-name">' + STEPS[i].name + '</span>'
                + '</div>';
            if (i < STEPS.length - 1) html += '<div class="step-line"></div>';
        }
        $("#steps-bar").html(html);
    }

    function showStep(id) {
        $(".step").removeClass("active");
        $("#" + id).addClass("active");
        for (var i = 0; i < STEPS.length; i++) {
            if (STEPS[i].id === id) { currentStep = i; break; }
        }
        renderStepsBar();
        window.scrollTo(0, 0);
        if (id === "step-result") renderResult();
        if (id === "step-check") loadCheckDefault();
    }

    // ============ 登录 ============
    $("#login-form").on("submit", function (e) {
        e.preventDefault();
        $.ajax({
            url: "/api/login", type: "POST", contentType: "application/json",
            data: JSON.stringify({ username: $("#username").val().trim(), password: $("#password").val() }),
            success: function (res) {
                if (res.success) {
                    $("#login-page").removeClass("active");
                    $("#main-page").addClass("active");
                    $("#product-url").val(DEFAULT_URL);
                    $("#cost-estimate").text("预计费用：6 张 × 0.05 元 ≈ 0.30 元");
                    showStep("step-url");
                    loadConfig();
                    loadLogs();
                } else {
                    alert(res.message);
                }
            },
            error: function () { alert("登录请求失败，请检查后端是否启动"); }
        });
    });

    // ============ 配置提示 ============
    function loadConfig() {
        $.get("/api/health/config", function (res) {
            var msgs = [];
            if (!res.hasReasoning) msgs.push("未配置 REASONING_API_KEY，商品理解与文案将使用模板兜底");
            if (!res.hasImage) msgs.push("未配置 IMAGE_API_KEY，生图将输出占位图");
            if (msgs.length > 0) {
                $("#config-bar").text("⚠ " + msgs.join("；")).show();
            } else {
                $("#config-bar").text("接口已就绪：" + res.reasoningModel + " / " + res.imageModel).show();
            }
        });
    }

    // ============ 上一步 / 下一步 ============
    $(document).on("click", ".btn-next", function () {
        var next = $(this).data("next");
        if (next) showStep(next);
    });
    $(document).on("click", ".btn-prev", function () {
        var prev = $(this).data("prev");
        if (prev) showStep(prev);
    });

    // ============ 步骤1：链接 ============
    // 输入框在登录时已自动填入默认演示商品链接，用户直接覆盖即可，无需额外按钮

    function saveUrlAndGo(target) {
        var url = $("#product-url").val().trim();
        if (!url) { alert("请输入 1688 商品链接"); return; }
        $.ajax({
            url: "/api/url", type: "POST", contentType: "application/json",
            data: JSON.stringify({ url: url }),
            success: function () { showStep(target); },
            error: function () { showStep(target); }
        });
    }
    // 修复旧版竞态：等 URL 保存成功后再切页
    $("#btn-url-next").on("click", function (e) {
        e.stopPropagation();
        saveUrlAndGo("step-collect");
        return false;
    });

    // ============ 步骤2：采集 ============
    function doCollect(mode, extra) {
        var body = { mode: mode, url: $("#product-url").val().trim() };
        if (extra) $.extend(body, extra);
        $("#collect-result").val("采集中，请稍候…");
        $("#collect-alert").hide();
        $.ajax({
            url: "/api/collect", type: "POST", contentType: "application/json",
            data: JSON.stringify(body),
            success: function (res) {
                if (res.success === false) {
                    $("#collect-alert").text("采集失败：" + res.message).show();
                    $("#collect-result").val(res.data || "");
                    // 后端已清空上下文，前端也必须清屏，否则旧的属性卡片还挂在页面上
                    $("#facts-card").html("");
                    $("#collect-badges").html("");
                    resetDownstream();
                    return;
                }
                $("#collect-result").val(res.data);
                showSourceBadges(res);
                // 换了商品：先把上一轮的理解/规划/文案/成图全部清掉
                resetDownstream();
                if (res.fallback) {
                    $("#collect-alert").text("命中内置示例链接，已使用示例数据。" + res.message).show();
                } else if (res.source === "plugin") {
                    var n = res.facts && res.facts.attributes ? Object.keys(res.facts.attributes).length : 0;
                    var weak = res.facts && res.facts.weakAttributes ? res.facts.weakAttributes.length : 0;
                    $("#collect-alert").text("已导入插件采集数据，解析出属性 " + n + " 条"
                        + (weak > 0 ? "（其中弱证据 " + weak + " 条，不计入卖点）" : "") + "。").show();
                } else if (res.source === "sample") {
                    $("#collect-alert").text("当前为内置示例商品，数据格式与官方插件导出完全一致。").show();
                } else if (res.source === "auto") {
                    $("#collect-alert").text("已自动抓取并解析，输出格式与官方插件导出一致。").show();
                }
                if (res.facts) renderFacts(res.facts);
                $("#btn-collect-next").prop("disabled", false);
            },
            error: function (x) {
                $("#collect-alert").text("采集请求失败：" + (x.responseText || x.statusText)).show();
                $("#facts-card").html("");
                resetDownstream();
            }
        });
    }

    function showSourceBadges(res) {
        var map = { sample: "内置示例数据", plugin: "插件导入", auto: "自动抓取" };
        var html = '<span class="badge badge-ok">来源：' + (map[res.source] || res.source) + "</span>";
        if (res.missingFacts && res.missingFacts.length > 0) {
            html += '<span class="badge badge-warn">缺失项 ' + res.missingFacts.length + " 个</span>";
        }
        $("#collect-badges").html(html);
    }

    $("#btn-collect-sample").on("click", function () { doCollect("sample"); });
    $("#btn-collect-auto").on("click", function () { doCollect("auto"); });
    $("#btn-collect-import").on("click", function () {
        var json = prompt("请粘贴官方插件导出的采集 JSON：", "");
        if (json !== null && json.trim() !== "") doCollect("import", { json: json });
    });

    // ============ 重新开始 ============
    $("#btn-restart").on("click", function () {
        if (!confirm("将清空本次采集、理解、规划、文案与成图结果，是否继续？")) return;
        $.post("/api/reset", function (res) {
            if (res.success === false) {
                alert(res.message || "重置失败");
                return;
            }
            resetDownstream();
            $("#facts-card").html("");
            $("#collect-badges").html("");
            $("#collect-result").val("");
            $("#collect-alert").hide();
            $("#product-url").val(DEFAULT_URL);
            showStep("step-url");
        }).fail(function () {
            alert("重置请求失败，请检查服务是否在运行");
        });
    });

    // ============ 事实卡片（按商品实际属性渲染，不再写死品类） ============
    function renderFacts(facts) {
        if (!facts) { $("#facts-card").html(""); return; }
        var d = facts.dimensions || {};
        var q = facts.attributeQuality || {};
        var unknown = function (v) { return !v || v === "UNKNOWN"; };

        var html = "";

        // 1) 只有这三个关键槽位允许「待确认」
        html += factItem("商品标题", facts.title, "");
        html += factItem("价格区间", facts.priceRange, "");
        var dimTxt = [];
        if (!unknown(d.height)) dimTxt.push("高 " + d.height);
        if (!unknown(d.diameter)) dimTxt.push("直径 " + d.diameter);
        if (!unknown(d.length)) dimTxt.push("长 " + d.length);
        if (!unknown(d.width)) dimTxt.push("宽 " + d.width);
        html += factItem("本体尺寸", dimTxt.join("；"), "");

        // 2) 属性表：全部渲染，弱证据打标并灰显
        var attrs = facts.attributes || {};
        var keys = Object.keys(attrs);
        if (keys.length === 0) {
            html += '<div class="fact-empty">未解析到任何属性，请改用「导入插件 JSON」后重试</div>';
        } else {
            var strong = 0, weak = 0;
            $.each(keys, function (i, k) {
                if (q[k] === "WEAK") weak++; else if (q[k] !== "NEUTRAL") strong++;
            });
            html += '<div class="fact-group">属性表（' + keys.length + ' 项：强证据 ' + strong
                + ' · 弱证据 ' + weak + '）</div>';
            $.each(keys, function (i, k) {
                var cls = "";
                var tag = "";
                if (q[k] === "WEAK") { cls = " fact-weak"; tag = '<em class="fact-tag">弱证据</em>'; }
                else if (q[k] === "NEUTRAL") { cls = " fact-neutral"; }
                html += '<div class="fact-item' + cls + '">'
                    + '<span class="fact-k">' + esc(k) + '</span>'
                    + '<span class="fact-v">' + esc(attrs[k]) + tag + '</span></div>';
            });
        }
        $("#facts-card").html(html);

        function factItem(label, value, extraCls) {
            var bad = unknown(value);
            return '<div class="fact-item' + (bad ? ' fact-warn' : '') + (extraCls || "") + '">'
                + '<span class="fact-k">' + label + '</span>'
                + '<span class="fact-v">' + (bad ? '待确认' : esc(value)) + '</span></div>';
        }
    }

    // ============ 步骤3：理解 ============
    $("#btn-understand").on("click", function () {
        var $b = $(this).prop("disabled", true);
        $("#understand-result").val("理解中，请稍候…");
        $.ajax({
            url: "/api/understand", type: "POST", timeout: 0,
            success: function (res) {
                if (res.success === false) {
                    $("#understand-result").val(res.message);
                    $b.prop("disabled", false);
                    return;
                }
                $("#understand-result").val(res.data);
                $("#understand-engine").text("引擎：" + res.engine + "　耗时：" + res.elapsedMs + " ms").show();
                renderFacts(res.facts);
                $("#btn-understand-next").prop("disabled", false);
                $b.prop("disabled", false);
                loadLogs();
            },
            error: function (x) {
                $("#understand-result").val("请求失败：" + (x.responseText || x.statusText));
                $b.prop("disabled", false);
            }
        });
    });

    // ============ 步骤4：参考分析 ============
    function loadReferenceDefault() {
        if (refLoaded && $("#reference-content").val()) return;
        $.get("/api/reference/default", function (res) {
            if (!$("#reference-content").val()) $("#reference-content").val(res.data);
            refLoaded = true;
        });
    }
    $("#btn-understand-next").on("click", function () { loadReferenceDefault(); setTimeout(saveReference, 300); });
    function saveReference() {
        var c = $("#reference-content").val();
        if (!c) return;
        $.ajax({ url: "/api/reference", type: "POST", contentType: "application/json",
            data: JSON.stringify({ content: c }) });
    }

    // ============ 步骤5：规划 ============
    $("#btn-plan-ai").on("click", function () {
        var $b = $(this).prop("disabled", true);
        $("#plan-content").val("规划中，请稍候…");
        $.ajax({
            url: "/api/plan/ai", type: "POST", timeout: 0,
            success: function (res) {
                if (res.success === false) { $("#plan-content").val(res.message); $b.prop("disabled", false); return; }
                $("#plan-content").val(res.data);
                $("#plan-engine").text("引擎：" + res.engine).show();
                renderPlanCards(res.shots);
                $b.prop("disabled", false);
                loadLogs();
            },
            error: function (x) { $("#plan-content").val("请求失败：" + x.statusText); $b.prop("disabled", false); }
        });
    });
    $("#btn-plan-template").on("click", function () {
        $.get("/api/plan/default", function (res) {
            $("#plan-content").val(res.data);
            $("#plan-engine").text("引擎：template").show();
            renderPlanCards(res.shots);
        });
    });

    function renderPlanCards(shots) {
        if (!shots) { $("#plan-cards").html(""); return; }
        var html = "";
        $.each(shots, function (i, s) {
            html += '<div class="plan-card' + (s.type === "size" ? " plan-card-warn" : "") + '">'
                + '<div class="plan-head">' + s.shotId + ' · ' + s.type + '</div>'
                + '<div class="plan-headline">' + (s.ruHeadline || "") + '</div>'
                + '<div class="plan-sub">' + (s.ruSubline || "—") + '</div>'
                + '<div class="plan-meta">' + (s.needReferenceImage ? "参考图" : "文生图")
                + (s.textOnImage ? " · 有文字" : " · 无文字") + '</div>'
                + '</div>';
        });
        $("#plan-cards").html(html);
    }

    // ============ 步骤6：文案 ============
    $("#btn-copy-ai").on("click", function () {
        var $b = $(this).prop("disabled", true);
        $("#copy-content").val("生成中，请稍候…");
        $.ajax({
            url: "/api/copy/ai", type: "POST", timeout: 0,
            success: function (res) {
                if (res.success === false) { $("#copy-content").val(res.message); $b.prop("disabled", false); return; }
                $("#copy-content").val(res.data);
                $("#copy-engine").text("引擎：" + res.engine).show();
                $b.prop("disabled", false);
                loadLogs();
            },
            error: function (x) { $("#copy-content").val("请求失败：" + x.statusText); $b.prop("disabled", false); }
        });
    });

    // ============ 生图 ============
    $("#dryrun-toggle").on("change", function () {
        $("#cost-estimate").text(this.checked ? "dryRun：不调用 API，费用 0 元" : "预计费用：6 张 × 0.05 元 ≈ 0.30 元");
    });

    $("#btn-generate").on("click", function () {
        var $b = $(this).prop("disabled", true);
        var dryRun = $("#dryrun-toggle").is(":checked");
        $("#generate-errors").html("");
        $("#progress-wrap").show();
        $("#progress-inner").css("width", "0%");
        $("#progress-text").text("正在提交任务…");

        $.ajax({
            url: "/api/generate/start", type: "POST", contentType: "application/json", timeout: 0,
            data: JSON.stringify({ dryRun: dryRun, copy: $("#copy-content").val() }),
            success: function (res) {
                if (res.success === false) {
                    $("#progress-text").text(res.message);
                    $b.prop("disabled", false);
                    return;
                }
                currentBatchId = res.batchId;
                if (dryRun) {
                    $("#progress-text").text("dryRun 完成：已生成 6 条 prompt，保存到 outputs/" + res.batchId + "/prompts.txt（未产生费用）");
                    $("#progress-inner").css("width", "100%");
                    $("#btn-generate-next").prop("disabled", false);
                    $b.prop("disabled", false);
                    loadLogs();
                    return;
                }
                $("#progress-text").text("已提交 " + res.count + " 张，模型 " + res.model
                    + "，" + res.imageSize + " " + res.aspectRatio
                    + "，预计费用 " + res.estimatedCost.toFixed(2) + " 元"
                    + (res.priceNote ? "（" + res.priceNote + "）" : "")
                    + "，正在生成…");
                startPolling();
                $b.prop("disabled", false);
            },
            error: function (x) {
                $("#progress-text").text("提交失败：" + (x.responseText || x.statusText));
                $b.prop("disabled", false);
            }
        });
    });

    function startPolling() {
        if (pollTimer) clearInterval(pollTimer);
        pollTimer = setInterval(pollStatus, 2000);
        pollStatus();
    }

    function pollStatus() {
        if (!currentBatchId) return;
        $.get("/api/generate/status", { batchId: currentBatchId }, function (res) {
            if (!res.success) return;
            var r = res.report;
            lastReport = r;
            var total = r.items.length;
            var done = 0;
            $.each(r.items, function (i, it) {
                if (it.status !== "PENDING" && it.status !== "RUNNING") done++;
            });
            var pct = total === 0 ? 0 : Math.round(done * 100 / total);
            // 兜底：所有单张都已结束即视为完成，不依赖后端 state 是否及时置位
            var allSettled = total > 0 && done === total;
            var isOver = r.state === "DONE" || r.state === "ABORTED" || allSettled;
            $("#progress-inner").css("width", pct + "%");
            if (!isOver) {
                $("#progress-text").text("进度 " + done + "/" + total + "　已用 "
                    + Math.round(r.totalElapsedMs / 1000) + " 秒");
            }

            var errHtml = "";
            $.each(r.items, function (i, it) {
                if (it.failureKind) {
                    errHtml += '<div class="alert-warn">图 ' + it.shotId + '（' + it.type + '）：'
                        + it.failureKind + ' → ' + (it.note || it.errorMessage || "") + '</div>';
                }
            });
            $("#generate-errors").html(errHtml);
            if (res.logs) renderLogs(res.logs);

            if (isOver) {
                clearInterval(pollTimer);
                pollTimer = null;
                $("#progress-inner").css("width", "100%");
                if (r.state === "ABORTED") {
                    $("#progress-text").text("批次已熔断：" + (r.abortReason || "") + "，其余图片已跳过");
                } else {
                    $("#progress-text").text("已完成：成功 " + r.successCount + " 张，占位 "
                        + r.placeholderCount + " 张，失败 " + r.failedCount + " 张，共 "
                        + Math.round(r.totalElapsedMs / 1000) + " 秒");
                }
                $("#btn-generate-next").prop("disabled", false);
                var needResume = false;
                $.each(r.items, function (i, it) {
                    if (it.status === "TIMEOUT_PENDING") needResume = true;
                    // 5xx / 超时类失败可凭原编号继续查询，不重新提交
                    if (it.status === "PLACEHOLDER" && it.requestId) {
                        var k = it.failureKind || "";
                        if (k === "TIMEOUT" || k === "TASK_FAILED" || k.indexOf("SERVER_") === 0) {
                            needResume = true;
                        }
                    }
                });
                $("#btn-resume").toggle(needResume);
                loadLogs();
            }
        });
    }

    $("#btn-resume").on("click", function () {
        if (!currentBatchId) return;
        $(this).prop("disabled", true);
        $.ajax({
            url: "/api/generate/resume", type: "POST", contentType: "application/json",
            data: JSON.stringify({ batchId: currentBatchId }),
            success: function (res) {
                if (res.success === false) { alert(res.message); return; }
                lastReport = res.report;
                pollStatus();
            },
            complete: function () { $("#btn-resume").prop("disabled", false); }
        });
    });

    // ============ 步骤7：结果 ============
    function renderResult() {
        var grid = $("#result-grid");
        grid.html("");
        if (!lastReport) { grid.html('<p class="hint">尚未生成图片。</p>'); return; }
        var html = "";
        $.each(lastReport.items, function (i, it) {
            var badge = "";
            if (it.level === "L1") badge = '<span class="badge badge-ok">参考图</span>';
            else if (it.level === "L2" || it.level === "L2-resume") badge = '<span class="badge badge-info">文生图</span>';
            else if (it.level === "L3") badge = '<span class="badge badge-warn">占位图</span>';
            else if (it.level === "DRY") badge = '<span class="badge badge-info">dryRun</span>';

            var img = it.url
                ? '<img src="' + it.url + '?t=' + Date.now() + '" alt="' + it.shotId + '">'
                : '<div class="no-img">' + (it.level === "DRY" ? "dryRun 未生成图片" : "无图片") + '</div>';

            html += '<figure class="result-item">' + img
                + '<figcaption>' + badge
                + '<span class="cap-type">' + it.shotId + ' ' + it.type + '</span>'
                + (it.width ? '<span class="cap-meta">' + it.width + '×' + it.height + '</span>' : '')
                + (it.elapsedMs ? '<span class="cap-meta">' + Math.round(it.elapsedMs / 1000) + 's</span>' : '')
                + '</figcaption></figure>';
        });
        grid.html(html);
    }

    // ============ 步骤8：自检 ============
    function loadCheckDefault() {
        $.get("/api/check/default", function (res) {
            if (!checkLoaded || !$("#check-content").val()) {
                $("#check-content").val(res.data);
                checkLoaded = true;
            }
        });
    }
    $("#btn-check-auto").on("click", function () {
        $.post("/api/check/auto", function (res) {
            if (res.success === false) { alert(res.message); return; }
            $("#check-content").val(res.data);
        });
    });

    $("#btn-finish").on("click", function () {
        $.ajax({
            url: "/api/check", type: "POST", contentType: "application/json",
            data: JSON.stringify({ content: $("#check-content").val() }),
            success: function () { alert("所有流程已完成!"); }
        });
    });

    // ============ 日志 ============
    $("#log-toggle").on("click", function () {
        $("#log-body").toggle();
        $(this).text($("#log-body").is(":visible") ? "调用日志（点击收起）" : "调用日志（点击展开）");
        if ($("#log-body").is(":visible")) loadLogs();
    });

    function loadLogs() {
        $.get("/api/log/recent", function (res) { renderLogs(res.logs); });
    }

    function renderLogs(logs) {
        if (!logs) return;
        var html = "";
        $.each(logs, function (i, l) {
            html += "<tr><td>" + (l.time || "") + "</td><td>" + (l.step || "") + "</td><td>"
                + (l.action || "") + "</td><td>" + (l.status || "") + "</td><td>"
                + (l.ms || 0) + "ms</td><td>" + (l.detail || "") + "</td></tr>";
        });
        $("#log-rows").html(html);
    }

    setInterval(function () {
        if ($("#log-body").is(":visible")) loadLogs();
    }, 5000);
});
