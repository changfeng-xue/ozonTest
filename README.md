# 鸥赞智能体 · TECH-001 实操测试（Web 版）

**1688 商品理解与 Ozon 俄语电商套图 Agent —— 前后端一体的 Web 项目（Spring Boot + Thymeleaf）**

以 1688 商品链接为输入，跑通「采集 → 商品理解 → 参考分析 → 套图规划 → 俄语文案 → 生图 → 自检」的完整链路，输出一套面向 Ozon 的俄语电商套图。向导式界面共 9 步，每步对应链路一个环节并展示该环节产出物。

---

## 一、测试商品与选定规格

| 项 | 内容 |
|---|---|
| 商品链接 | https://detail.1688.com/offer/972401133033.html |
| 商品标题 | 男士潮鞋2025春秋新款皮面防水透气休闲鞋潮流软底轻便耐磨运动鞋 |
| 选定 SKU | 颜色 730皮革-白色 / 灰色 / 黑色；尺码 39–44（以白色款为套图主体，主图并列展示三色） |
| 采集方式 | 官方 1688 采集插件 → 导出 JSON → 本系统「导入插件 JSON」 |
| 选品理由 | 图片与属性都完整（45 条属性、12 张图），卖点可逐条溯源；页面**未提供本体长宽高**，可演示缺失信息的处理；鞋服类与 Ozon 参考套图同类，便于对标 |

最终成图见 [`samples/TECH-001-972401133033/`](samples/TECH-001-972401133033/)，中间结果见 [`docs/mid-results/`](docs/mid-results/)。

## 二、整体架构

```
浏览器（static/js/app.js + templates/index.html，jQuery 本地化，无外网依赖）
        │  fetch JSON
        ▼
AgentController（/api/*，会话级流程上下文 FlowContext 存 HttpSession）
        │
        ├─ CollectorService   采集：插件 JSON 导入 / 自动抓取 / 示例数据，统一输出 16 键 schema
        │     └─ CollectParser   别名映射、description「键: 值」解析、证据分级、HTML 实体解码
        ├─ UnderstandService  商品理解：LLM 产出卖点 + 证据 + cautions + missingFacts
        ├─ PlanService        套图规划：6 张图的类型/目标/俄语标题/视觉方向/禁止事项
        ├─ CopyService        俄语文案：Ozon 标题、bullet、关键词、详情、尺寸行
        ├─ ImageGenService    生图：NervGate Image 2.5，幂等键 + 轮询 + 分级降级
        └─ CheckService       自检记录：核对项与结论
```

**核心设计**

- `ProductFacts.attributes`（LinkedHashMap）是**唯一事实源**，旧 12 个 typed 字段只是派生视图。品类无关，换任何商品都不会长成「保温杯形状」的卡片。
- **证据分级**：写入属性时判定 STRONG / NEUTRAL / WEAK，像「是否进口:否」「咨询客服」这类记为 WEAK，物理排除在卖点与生图 prompt 之外。
- **生图 prompt 组装**（`PromptLibrary`）：Subject 段只取事实属性；价格/起订量/货号永不进图；尺寸图跳过一切含数字属性；图上文字只允许 `RuGlossary` 命中的俄语词（`containsCjk` 断言拦截中文）。
- **NervGate 接入**（`NervGateClient` / `NervIdem`）：每次提交前落盘 `Idempotency-Key`，`request_id = nerv-idem- + SHA256(key)`；503/超时先按幂等键查原任务、不重发；仅 AUTH/QUOTA/ENDPOINT/NO_KEY 熔断，参考图失败自动降级为纯文生图。
- 三种采集来源（插件导入 / 自动抓取 / 示例）统一为**同一个 16 键 schema**，下游不分支。

## 三、环境与配置

| 项 | 要求 |
|---|---|
| JDK | 1.8（`D:\software\Java\jdk1.8.0_271`） |
| 构建 | Maven 3.9.x |
| 端口 | 8080 |
| 前端 | HTML5 + jQuery 3.7.1（已本地化到 `static/js/`） |

配置从**环境变量或项目根目录 `.env`** 读取（`AppConfig`）：

```bash
cp .env.example .env     # 然后填写真实 Key
```

| 变量 | 说明 |
|---|---|
| `REASONING_BASE_URL` / `REASONING_API_KEY` / `REASONING_MODEL` | 聊天模型（商品理解/规划/文案），本次用 `gpt-6.2-sol` |
| `IMAGE_BASE_URL` / `IMAGE_API_KEY` / `IMAGE_MODEL` | 生图接口，本次用 `GPT-Image-2.5-Flare` |
| `IMAGE_SIZE` / `IMAGE_ASPECT_RATIO` | `1K` / `1:1` |
| `IMAGE_WITH_REFERENCE` | 是否带商品参考图（失败自动降级纯文生图） |
| `IMAGE_CONCURRENCY` / `IMAGE_TASK_TIMEOUT_SEC` | 并发 2、单任务 240s |

> **密钥管理**：真实 Key **只**存在于本地 `.env`，`.env` 已在 `.gitignore` 中；仓库仅提供无 Key 的 `.env.example`。源码中无任何硬编码 Key（`git grep "sk-"` 为空）。运行日志写入 `logs/`（同样被忽略），日志记录调用原文但不记录请求头中的密钥。

## 四、运行方式

### IDEA（推荐）
1. `File → Open` 选择本项目目录；
2. Project SDK 选 JDK 8；
3. 等 Maven 导入依赖；
4. 运行 `com.ouzan.ozontest.OzonTestApplication`；
5. 浏览器打开 http://127.0.0.1:8080 。

### 命令行
```bash
mvn clean package
java -jar target/ozon-test.jar
```

### 网页流程
登录（默认 `admin` / `admin123`，写死用于演示）→ 输入链接 → 采集 → 商品理解 → 参考分析 → 套图规划 → 文案与生图 → 成图结果 → 自检记录。

## 五、必要的人工步骤（题目允许的环节）

1. **商品采集**：真实 1688 详情页有反爬（滑块/登录），纯 HTTP 请求只能拿到约 2.7KB 验证页。因此用官方采集插件在浏览器里采集后导出 JSON，再在「采集」步骤点「导入插件 JSON」。这是本链路唯一的人工数据入口。
2. **确认 SKU**：导入后核对颜色/尺码，后续分析、文案、成图都针对同一规格。
3. **生图前确认**：第 7 步会展示每张图的俄语标题与 prompt，确认后再点「生成」（失败按幂等键恢复，不重复扣费）。

其余环节（理解、规划、文案、生图、自检）全部由程序完成，无人工逐张修图。

## 六、目录结构

```
ozonTest/
├─ src/main/java/com/ouzan/ozontest/
│  ├─ controller/   AgentController（全部 REST 接口）、WebConfig（/outputs/** 静态映射）
│  └─ core/         CollectorService / UnderstandService / PlanService / CopyService /
│                   ImageGenService / CheckService / ProductFacts / PromptLibrary …
│                   api/ NervGateClient、NervIdem、NervUrls
│                   llm/ LlmService、PromptLibrary、JsonContract
├─ src/main/resources/
│  ├─ static/       index 前端资源（app.js、jquery-3.7.1.min.js、css）
│  ├─ templates/    Thymeleaf 页面
│  └─ sample/       product-704639068242.json（演示用示例商品，即插件导出格式）
├─ samples/TECH-001-972401133033/   最终样例：6 张成图 + manifest + 说明
├─ docs/
│  ├─ reference-analysis.md   Ozon 参考套图分析（逐张）
│  ├─ mid-results/            采集 JSON / 理解 / 规划 / 文案 / 生成清单
│  └─ self-check.md           结果检查、问题修正、与参考对比、局限
├─ outputs/         运行时产物（已 gitignore，样例另存于 samples/）
└─ logs/            运行日志（已 gitignore）
```

## 七、接口一览

| 接口 | 作用 |
|---|---|
| `POST /api/login` `/api/logout` `/api/reset` | 登录 / 退出 / 重开流程（保留登录态） |
| `GET /api/health/config` `/api/health/models` | 配置与模型可用性探活 |
| `POST /api/url` | 提交商品链接 |
| `POST /api/collect` | 采集（`mode=auto` 自动抓取 / `mode=import` 导入插件 JSON） |
| `POST /api/understand` | 商品理解 |
| `GET /api/reference/default` `POST /api/reference` | 参考分析（默认框架 / 保存人工分析） |
| `GET /api/plan/default` `POST /api/plan/ai` `POST /api/plan` | 套图规划（默认 / AI / 保存） |
| `POST /api/copy/ai` | 俄语文案 |
| `POST /api/generate/start` `GET /api/generate/status` `POST /api/generate/resume` | 生图：启动 / 轮询 / 断点恢复 |
| `GET /api/check/default` `POST /api/check/auto` `POST /api/check` | 自检记录 |
| `GET /api/log/recent` `GET /api/summary` | 运行日志与链路摘要（复盘用） |

## 八、主要设计取舍

1. **事实优先于美观**：宁可在图上只放一句「Размеры уточняются」，也不用包装尺寸或估算值凑一个好看的尺寸图。
2. **单一事实源**：属性表驱动一切（卡片、卖点、prompt），换来品类无关；代价是字段质量完全依赖采集质量，所以加了证据分级兜底。
3. **降级而非熔断**：参考图生图失败自动退到纯文生图，只有鉴权/额度/端点问题才整批停——避免一个 SKU 的图片问题毁掉整批。
4. **幂等优先**：每次提交前落盘幂等键，503 先查原任务再决定，宁可慢也不重复扣费。
5. **人工只在入口**：只把「过反爬」交给插件，其余全程序化，保证可复现。

## 九、当前局限

1. 真实 1688 页面纯 HTTP 抓取不可用（反爬），必须走插件导入；`CollectorService.collectFromUrl` 的解析逻辑对可访问页面（本地 HTML 夹具）已验证可用。
2. 文本型俄语文案仍有中文残留（品牌「走走看」、货号「730皮革」），成图已由断言拦截；详见 `docs/self-check.md` 局限 1。
3. 尺寸图受数据限制只有「Размеры уточняются」，未利用「尺码 39–44」这一可用事实。
4. **Ozon 站点直连不可达**：本机出网 IP 被 Ozon 判定为不可信（商品页 307 反爬、第三方读器 401），10 款参考商品最终靠浏览器人工截图获取（共 76 张），逐张分析见 `docs/reference-analysis.md`。
