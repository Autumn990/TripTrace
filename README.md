<div align="center">

# 游迹 · TripTrace

**基于 Spring AI 的 AI 旅行规划工作台**：把一句自然语言需求，流式生成为可校验、可修订、可导出、可分享的结构化行程。

[![Java](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square&logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.7-6DB33F?style=flat-square&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-1.0.1-0FA968?style=flat-square)](https://spring.io/projects/spring-ai)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL%2016-pgvector-4169E1?style=flat-square&logo=postgresql&logoColor=white)](https://github.com/pgvector/pgvector)

<img src="docs/images/01-workspace.png" alt="TripTrace AI 规划工作台" width="100%" />

</div>

---

## 项目亮点

- **双模型容灾路由**：`ChatClientFactory` 以 Qwen（DashScope OpenAI 兼容端点）为首选，云端未配置、超时或异常时自动切换本地 Ollama；失败后进入 60s 冷却窗口，窗口内直接走本地模型避免重复超时，并在下次成功后自动恢复。
- **单通道多事件 SSE 工作台**：`/api/workspace/plan/stream` 在一次流式响应中依次推送 `meta / status / token / plan / done`，前端据此同步刷新自然语言回复、结构化草案与地图；草案按用户隔离暂存在 `WorkspaceDraftStore`，用户点击保存后才落库。
- **带目的地门控的 RAG**：`TikaDocumentReader → TokenTextSplitter → PGVector(HNSW, COSINE)` 构建攻略知识库，检索前通过 `inferPlaceHint` 识别目的地并严格校验，避免把「杭州攻略」拼进「日本行程」；知识库未命中时回退联网搜索与大模型补全。
- **确定性可行性校验与版本回滚**：`ValidationService` 用纯 Java 规则校验时段重叠、天数一致性、费用与预算勾稽、单日密度及相邻景点距离；`TripDiffService` 生成条目级 `added / removed / modified` 结构化 Diff，支撑修订版本应用与回滚。
- **可观测的 ReAct Agent 与工具治理**：关闭框架内置工具自动执行，由 `AgentService` 手动驱动「思考-行动-观察」循环（最多 8 轮）并逐轮推送 SSE；工具层聚合本地 `@Tool`（地理编码、天气、POI、攻略检索、门票抓取、网页搜索）与高德 MCP，网页抓取与图片下载均做公网地址校验与逐跳重定向检查以防 SSRF。
- **默认拒绝的安全基线**：无状态 JWT + 显式白名单，验证码与密保问题找回，AI/SSE 接口按用户或 IP 限流（10 次/分钟、100 次/天），管理端提供内容治理与敏感词审计。

---

## 系统界面

<table>
  <tr>
    <td width="50%"><img src="docs/images/02-ai-chat.png" alt="AI 流式对话生成行程" width="100%" /><br/><sub><b>AI 对话规划</b>：SSE 流式输出回复与逐日行程草案</sub></td>
    <td width="50%"><img src="docs/images/03-trip-detail.png" alt="我的行程详情" width="100%" /><br/><sub><b>行程详情</b>：时间轴、地图标点、预算明细与 PDF / ICS 导出</sub></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/images/04-knowledge.png" alt="攻略知识库" width="100%" /><br/><sub><b>攻略知识库</b>：上传 PDF / DOCX / Markdown 攻略并入库检索</sub></td>
    <td width="50%"><img src="docs/images/05-community.png" alt="旅行社区" width="100%" /><br/><sub><b>旅行社区</b>：图文游记、点赞收藏评论与一键复刻行程</sub></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/images/06-admin.png" alt="管理后台" width="100%" /><br/><sub><b>管理后台</b>：运营总览、用户台账与 AI 社区内容治理</sub></td>
    <td width="50%"></td>
  </tr>
</table>

---

## 系统架构

<img src="docs/images/architecture.png" alt="游迹 TripTrace 系统架构图" width="100%" />

**一次规划请求的主链路**：工作台提交需求 → 鉴权与 AI 限流 → 目的地提示与 RAG 检索 → `ChatClientFactory` 路由模型 → SSE 推送文本与结构化 `TripPlan` → 坐标回填与可行性校验 → 前端渲染草案与地图 → 用户确认后保存为行程，后续修订生成版本快照与结构化 Diff。

### 技术栈

| 模块 | 技术选型 | 版本 |
| :--- | :--- | :--- |
| 语言与运行时 | Java（Maven 3.9+ 构建） | 21 |
| 后端框架 | Spring Boot、Spring Security、Bean Validation | 3.5.7 |
| AI 框架 | Spring AI BOM（OpenAI / Ollama / PGVector / MCP Client / Tika Reader Starter） | 1.0.1 |
| 对话模型 | 通义千问 DashScope OpenAI 兼容端点（默认 `qwen3.8-flash`）· Ollama（默认 `qwen2.5:7b`） | — |
| 向量模型 | `text-embedding-v3`（1024 维）· `nomic-embed-text`（768 维） | — |
| 鉴权 | Spring Security + JJWT（HS256） | JJWT 0.12.6 |
| 数据库 | PostgreSQL + pgvector（HNSW 索引、余弦距离）· Flyway 迁移（V1–V18） | PG 16 · Flyway 10.20.1 |
| 文档与导出 | Apache PDFBox（PDF 行程单）、Jsoup（网页正文抽取） | 3.0.4 / 1.18.3 |
| 地图与外部服务 | Leaflet · 高德 Web 服务 · 高德 MCP Server（可选）· Wikimedia Commons | 1.9.4 |
| 前端 | 原生 HTML5 / CSS3 Design Tokens / ES6+，Node 零依赖开发服务器（`/api`、`/share` 代理） | Node 18+ |

---

## 快速开始

### 1. 环境依赖

JDK 21、Maven 3.9+、Docker（或本机 PostgreSQL 16 + pgvector）、Node.js 18+。云端模型与高德服务均可留空，纯本地模式可只运行 Ollama。

### 2. 配置环境变量

```bash
cp .env.example .env    # .env 已被 .gitignore 忽略
```

| 变量 | 默认值 | 说明 |
| :--- | :--- | :--- |
| `DB_HOST` / `DB_PORT` / `DB_NAME` | `localhost` / `5432` / `travel` | 数据库连接 |
| `DB_USER` / `DB_PASSWORD` | `travel` / `change-me` | 数据库账号，请修改默认口令 |
| `QWEN_API_KEY` | 空 | 阿里云百炼 Key；留空时自动使用本地 Ollama |
| `AMAP_API_KEY` | 空 | 高德 Web 服务 Key（天气 / 地理编码 / POI） |
| `EMBEDDING_PROVIDER` | `openai` | `openai`（1024 维）或 `ollama`（768 维，需同步设置 `VECTOR_DIM=768`） |
| `AI_PRIMARY` / `AI_FALLBACK_ENABLED` | `qwen` / `true` | 首选模型与故障降级开关 |
| `MCP_ENABLED` | `false` | 是否启用高德 MCP Client（本机需有 `npx`） |
| `JWT_SECRET` | 开发默认值 | 生产环境必须替换为 ≥ 32 字节随机密钥 |
| `CORS_ALLOWED_ORIGINS` | `*` | 生产环境收紧为域名白名单 |

完整变量见 [`.env.example`](.env.example) 与 `backend/src/main/resources/application.yml`。

### 3. 启动数据库

```bash
docker compose up -d postgres        # pgvector/pgvector:pg16，自动执行 sql/init.sql 启用 vector 扩展
# 可选本地模型：docker compose --profile ollama up -d
#               ollama pull qwen2.5:7b && ollama pull nomic-embed-text
```

业务表由 Flyway 在应用启动时自动迁移；内置 6 篇城市攻略种子文档会在首次启动时向量化入库。

### 4. 启动后端（8080）

```bash
mvn -f backend/pom.xml clean package
java -jar backend/target/ai-travel-planner-1.0.0.jar
```

### 5. 启动前端（5173）

```bash
node frontend/dev-server.mjs         # 零依赖静态服务，/api 与 /share 代理到 8080
```

### 6. 全栈容器化启动与 CI 检查

```bash
# 一键构建并启动 PostgreSQL + 后端 + 前端（含 Nginx SSE 反代与图片上传卷）
docker compose --profile full up -d --build
```

CI 流水线（`.github/workflows/ci.yml`）会在每次推送与 PR 时自动运行 JDK 21 后端测试（`mvn -B -f backend/pom.xml test`）、全量前端语法检查与设计规范审计（`node frontend/design/audit.mjs`）。

---

## 目录结构

```text
TripTrace/
├── backend/
│   ├── src/main/java/com/travel/planner/
│   │   ├── controller/        # REST + SSE 接口（对话、工作台、行程、修订、社区、知识库、管理端）
│   │   ├── service/           # 规划工作台、ReAct Agent、RAG、模型路由、校验、Diff、导出
│   │   ├── tools/             # @Tool 工具与 MCP 工具注册
│   │   ├── security/          # JWT 过滤器、限流拦截器、验证码、密保
│   │   ├── repository/ dto/ model/ config/ exception/
│   ├── src/main/resources/
│   │   ├── application.yml    # 配置（敏感项全部走环境变量）
│   │   ├── db/migration/      # Flyway V1–V17
│   │   ├── docs/seed/         # 内置城市攻略种子文档
│   │   └── prompts/           # 系统提示词与修订/Agent 提示词
│   └── src/test/java/         # CoreComplianceTest（10 项确定性单元测试）
├── frontend/
│   ├── public/                # index.html / css / js / img
│   ├── design/                # Design Tokens 与审计脚本
│   └── dev-server.mjs         # 零依赖开发服务器与反向代理
├── docs/images/               # README 系统截图
├── sql/init.sql               # pgvector 扩展初始化
├── docker-compose.yml         # PostgreSQL 16(+pgvector) 与可选 Ollama
├── .env.example
└── README.md
```
