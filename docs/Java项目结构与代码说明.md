# Java 后端项目结构与代码说明

本文按当前源码说明目录、文件和主要调用关系。项目使用 Java 21、Spring Boot 3.5.7、Maven 和 PostgreSQL，接口路径与 Node 后端保持一致。

## 请求怎样走到数据库

```text
前端 /api 请求
  → ApiController：解析路径、请求体和登录令牌
  → AuthService：查询用户与会话
  → BusinessStore.run：在事务中读取业务状态和知识单元
  → BusinessService：权限、筛选及业务状态变更
  → BusinessStore.run：写回 knowledge_state 和有变化的 knowledge_units
  → ApiController / ApiErrors：返回统一响应或错误
```

上传和下载的文件内容另存于 `document_files`；登录会话存于 `sessions`。启动时 `DatabaseMigration` 执行尚未记录的 SQL 迁移。在本地 `.env` 或进程环境变量中配置了 `AI_API_KEY` 时，文档抽取还会经过 `AiExtraction` 调用 AI 接口。

## 目录

| 目录 | 用途 |
| --- | --- |
| `src/main/java/com/knowledgebase/backend/` | Spring Boot 应用入口、HTTP 接口、认证、业务逻辑、事务存储及辅助类。目前所有 Java 类都在这个包内。 |
| `src/main/resources/` | 运行配置、SQL 迁移、原型样例数据；构建时进入应用的 classpath。 |
| `src/main/resources/db/migration/` | 按文件名顺序执行的 PostgreSQL 结构和字典迁移。 |
| `src/test/java/com/knowledgebase/backend/` | Java 测试；覆盖 Spring 上下文启动、列表分页和知识流转状态。 |
| `scripts/` | 一次性数据迁移脚本，不参与 Java 服务启动。 |
| `docs/` | 本文档。 |
| `target/` | Maven 生成的 class、jar 和测试报告，由 `.gitignore` 忽略；无需手工维护。 |
| `.git/` | Git 本地版本记录，不属于业务代码。 |

## 根目录文件

| 文件 | 用途 |
| --- | --- |
| `pom.xml` | Maven 坐标、Java 21、Spring Boot 及 JDBC、PostgreSQL、PDF、Office、测试依赖和打包插件。 |
| `README.md` | 项目概况、启动、数据库连接、AI 配置和构建命令。 |
| `.env.example` | 本地配置模板，列出数据库、连接池、前端来源和 AI 参数，不包含真实密码。 |
| `.env` | 本机实际数据库连接配置，包含密码；被 Git 忽略，不会提交。Spring 通过 `application.yml` 导入它。 |
| `.gitignore` | 排除 `.env`、`target/`、IDE 配置等本地文件。 |
| `docs/Java项目结构与代码说明.md` | 当前这份目录、文件、调用关系及数据状态说明。 |

## Java 源文件

| 文件 | 负责什么 | 主要入口与要点 |
| --- | --- | --- |
| `src/main/java/com/knowledgebase/backend/KnowledgeBaseApplication.java` | 应用入口。 | `main` 调用 Spring Boot，创建 Web 服务和各组件。 |
| `src/main/java/com/knowledgebase/backend/ApiController.java` | HTTP 路由和统一成功响应。 | `/health` 检查数据库；登录、上传、下载单独处理；其他 `/api/knowledge/**` 路径交给 `dispatch` 分派。上传、下载和业务路由先鉴权。 |
| `src/main/java/com/knowledgebase/backend/AuthService.java` | 账号登录及 Bearer Token 鉴权。 | 用 scrypt 校验用户密码，生成随机 Token，数据库只存 Token 的 SHA-256 摘要；会话有效期为 7 天。 |
| `src/main/java/com/knowledgebase/backend/BusinessStore.java` | 业务数据的事务边界。 | `run` 锁定 `knowledge_state` 单行，加载 `knowledge_units`，执行 `BusinessService` 操作，然后保存状态和变化的知识单元。`Context` 携带当前用户和业务快照。 |
| `src/main/java/com/knowledgebase/backend/BusinessService.java` | 知识、文档、问答、分类、待办和运营规则。 | 负责角色与地域权限、知识审核与共享、文档授权和抽取、问答反馈、分类审批、待办汇总；`flowStatus` 计算前端展示的当前流转步骤。返回给前端前会隐藏无权查看的字段。 |
| `src/main/java/com/knowledgebase/backend/AiExtraction.java` | 从文件提取文本并生成 AI 候选知识。 | 解析 PDF、DOCX、XLS、XLSX；调用 OpenAI 兼容的 `/chat/completions`，校验候选类型和必填内容。在本地 `.env` 或进程环境变量中设置 `AI_API_KEY` 时启用。 |
| `src/main/java/com/knowledgebase/backend/DatabaseMigration.java` | 应用启动时执行数据库迁移。 | 逐个检查 `schema_migrations`；未执行的 SQL 与迁移记录在同一数据库事务中提交。测试可用 `app.migrations.enabled=false` 关闭。 |
| `src/main/java/com/knowledgebase/backend/CorsConfig.java` | 浏览器跨域访问规则。 | `/api/**` 默认允许 `http://localhost:3333`，可通过 `FRONTEND_ORIGIN` 调整。前端使用 Vite 代理时请求同源 `/api`。 |
| `src/main/java/com/knowledgebase/backend/ApiErrors.java` | 统一异常响应。 | 将业务异常、文件超限、缺少参数及未知异常转换为 `{code, data, message}`。未知错误会写入服务日志。 |
| `src/main/java/com/knowledgebase/backend/ApiException.java` | 带 HTTP 状态码的业务异常。 | `status()` 供 `ApiErrors` 设置响应状态和业务码。 |
| `src/main/java/com/knowledgebase/backend/Jsons.java` | JSON 与通用 Map/List 辅助方法。 | 读取动态业务对象、构造接口数据、序列化 JSONB、深拷贝返回值。 |

`BusinessService.java` 中的主要方法可按业务查看：

| 业务 | 方法 |
| --- | --- |
| 权限和列表 | `visible`、`locked`、`actions`、`viewUnit`、`flowStatus`、`page`、`listUnits`、`unitDetail`；列表默认每页 10 条，最多 50 条。 |
| 知识流转 | `addUnit`、`unitAction`、`accessDecision` |
| 文档及授权 | `viewDocument`、`listDocuments`、`requestDocumentAccess`、`decideDocumentAccess`、`upload`、`download` |
| 文档抽取 | `aiCandidates`、`extraction`、`reviewCandidate`、`completeExtraction` |
| 问答 | `ask`、`qaAction`、`supplement` |
| 分类和运营 | `taxonomyAction`、`tagDecision`、`operations`、`runOperation`、`todos` |

## 资源与脚本文件

| 文件 | 用途 |
| --- | --- |
| `src/main/resources/application.yml` | 服务名、`.env` 导入、数据库地址和账号默认值、连接池、上传大小上限、服务端口 `8080`。 |
| `src/main/resources/seed-full.json` | 原型展示数据和候选模板；包含知识与文档样例、问答答案、分类、因素、库和候选模板。运行中的业务状态以数据库为准，此文件仍用于部分样例列表、问答规则和模板抽取。 |
| `src/main/resources/db/migration/001_initial.sql` | 创建用户、会话及 JSONB 知识单元表。 |
| `src/main/resources/db/migration/002_business.sql` | 创建单行业务状态表和文档文件二进制表。 |
| `src/main/resources/db/migration/003_units_pagination.sql` | 添加知识单元列表排序索引。 |
| `src/main/resources/db/migration/004_knowledge_enums.sql` | 创建并填充知识类型、库范围、质量等级、来源枚举表。 |
| `src/main/resources/db/migration/005_unit_stage_enums.sql` | 填充地市、省级、总部流转阶段枚举。 |
| `src/main/resources/db/migration/006_organizations.sql` | 创建组织层级，将用户绑定组织，并补充知识和文档的地域字段。 |
| `scripts/copy-from-node.cjs` | 一次性从 Node 的 `knowledge_base` 复制用户、会话、知识、流程状态、文件、组织和枚举到 `knowledge_base_java`；目标已有业务数据时拒绝复制。脚本借用相邻 Node 项目的 `pg` 依赖。 |
| `src/test/java/com/knowledgebase/backend/KnowledgeBaseApplicationTests.java` | 用 H2 数据源、禁用迁移验证 Spring 上下文能加载；不覆盖真实 PostgreSQL 业务流程。 |
| `src/test/java/com/knowledgebase/backend/BusinessServicePaginationTests.java` | 验证列表分页允许每页 20、50 条，并拒绝超过 50 条的请求。 |
| `src/test/java/com/knowledgebase/backend/BusinessServiceFlowStatusTests.java` | 验证知识视图随阶段和质量等级变化返回正确的当前流转步骤。 |

## 数据和状态约定

| 数据库表 | 作用 |
| --- | --- |
| `users`、`organizations` | 登录账号、角色、所属组织及省市关系。 |
| `sessions` | Token 摘要、用户和到期时间。 |
| `knowledge_units` | 每条知识一个 JSONB 对象，主键为知识 ID。 |
| `knowledge_state` | `id = 1` 的 JSONB 快照，保存文档列表、授权、分类、问答、待办相关状态及知识显示顺序。 |
| `document_files` | 上传文件的名称、类型和二进制内容，以文档 ID 关联。 |
| `knowledge_enum_options` | 列表筛选和表单使用的枚举代码与展示值。 |
| `schema_migrations` | 已执行的迁移文件名和执行时间。 |

知识 `stage` 中，`c0` 表示地市待确认、`c1` 表示省级审核中、`p` 表示省级库、`s` 表示总部审核中、`g` 表示通用库。`lv` 从 0 到 3，分别对应草稿、本单位认可、专家认证和后验验证。角色 `hq` 是总部、`ex` 是专家，省市用户通过组织编码判断地域权限。

## 当前实现边界

- 问答 `ask` 使用关键词和样例答案，运营页面的部分指标和任务文案也是原型数据；它们不是实时统计或通用大模型问答。
- 未配置 `AI_API_KEY` 时，文档抽取从 `seed-full.json` 取候选模板；配置后需要文档已有可解析的原文件，并调用外部 AI 服务。
- `BusinessStore.run` 对每次业务请求都锁定并写回同一条 `knowledge_state`。这保证当前状态变更串行化，但并发量扩大时需要重新评估。
- 知识授权记录由 `unitAction` 写为含 `status` 的对象，而 `locked` 目前直接把该对象转成字符串比较 `granted`；跨省知识授权后的解锁效果需要单独核对。本文只说明现状，没有改动该业务规则。
