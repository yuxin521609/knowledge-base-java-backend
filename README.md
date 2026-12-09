# 知识库 Java 后端

这是知识库平台的 **Java 后端项目**（使用 JDK 21）。接口路径和响应结构与 `knowledge-base-backend` Node 版保持一致，数据保存在独立的 `knowledge_base_java` 数据库。

## 技术栈

- Java 21
- Spring Boot 3.5.7
- Maven
- PostgreSQL

## 目录

```text
knowledge-base-java-backend
├─ src/main/java/com/knowledgebase/backend  # 认证、知识、文档、问答及运营接口
├─ src/main/resources/db/migration          # 数据库结构与字典迁移
├─ src/main/resources/seed-full.json        # 原型静态数据
├─ src/main/resources/application.yml
├─ src/test/java/com/knowledgebase/backend
│  ├─ KnowledgeBaseApplicationTests.java
│  ├─ BusinessServicePaginationTests.java
│  └─ BusinessServiceFlowStatusTests.java
├─ scripts/copy-from-node.cjs               # 一次性复制 Node 数据
└─ pom.xml
```

各目录、文件和业务调用关系见 [Java 项目结构与代码说明](docs/Java项目结构与代码说明.md)。

## 启动

Windows 本地启动可使用项目脚本。它会固定使用本机 JDK 21，检查本地 `5433` 端口，必要时建立数据库 SSH 隧道，然后启动 Java 服务：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-local.ps1
```

在 Java 项目根目录执行上述命令；启动后访问 `http://127.0.0.1:8080/health`。SSH 隧道会在后台运行，Java 服务在当前终端运行，按 `Ctrl+C` 停止 Java。

如果 IDE 终端的 `mvn -version` 显示 Java 8，先在当前 PowerShell 终端切换到本机安装的 JDK 21：

```powershell
$env:JAVA_HOME = 'D:\DevTools\Java\zulu21.54.201-ca-jdk21.0.13.1-win_x64'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn -version
mvn spring-boot:run
```

服务默认端口为 `8080`，健康检查为 `GET /health`，业务接口使用 `/api/knowledge` 前缀。前端本地联调可运行 `pnpm dev:java`，通过 Vite 将 `/api` 代理到 Java 服务。

## 数据库连接

Java 项目使用独立数据库 `knowledge_base_java`，通过 SSH 隧道连接 PostgreSQL。默认连接地址为 `127.0.0.1:5433`，数据库用户为 `kb_app`。

启动 SSH 隧道后，项目会从本地 `.env` 读取数据库密码，再启动服务：

```powershell
mvn spring-boot:run
```

数据库迁移在 Java 服务启动时自动执行，并记录到 `schema_migrations`。2026-12-03 已将 Node 库的用户、会话、知识、流程状态、文件、组织和枚举复制到新库；这是一份当时的快照，后续两边的数据各自变化。复制脚本会拒绝覆盖已有业务数据。

运营页使用 `007_operations_rules.sql` 创建 `knowledge_rules` 规则目录，首次导入交互原型中的 26 条规则定义；重复执行不覆盖已有记录。`GET /api/knowledge/operations` 增加 `home` 数量与角色标题，`POST /api/knowledge/operations/reminders/list-page` 返回当前身份的操作提醒，`POST /api/knowledge/operations/rules/list-page` 分页查询规则说明、公式、参数和版本。库房统计与权限说明、贡献排行及验证占比从业务数据汇总，治理任务保留原有处理状态流程。

扩展标签通过 `POST /api/knowledge/taxonomy/actions` 新增、确认、申请纳入统一体系及总部审批；新增需非空名称和已有场景或因素分类，同省禁止重名。地域权限以登录账号为准，总部处理跨省同名标签需传 `province`。`POST /api/knowledge/taxonomy/tags/:name/decision` 支持省级 `confirm` 或 `merge`（需 `target`）；合并保存 `mergedInto`、累计使用数并更新本省文档标签和知识适用范围。标签及审批状态保存在现有 `knowledge_state.payload`，知识引用保存在 `knowledge_units.data`，无需额外建表。

可通过 `DB_URL`、`DB_USERNAME` 和 `FRONTEND_ORIGIN` 覆盖默认连接及前端来源。`.env` 被 Git 忽略，不会提交到仓库；环境变量 `DB_PASSWORD` 也可以覆盖其中的密码。

在本地 `.env` 或进程环境变量中配置 `AI_API_KEY` 后，文档抽取会解析已上传的 PDF、DOCX、XLS 或 XLSX，并调用 OpenAI 兼容的 `/chat/completions`；还可配置 `AI_BASE_URL`、`AI_MODEL` 和 `AI_TIMEOUT_MS`。未配置密钥时使用原型候选模板。与 Node 后端使用同一个 AI 服务时，保持两边的这四项配置一致。

## 构建和测试

```powershell
mvn verify
```

