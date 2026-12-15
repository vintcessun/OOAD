# RBAC3 统一身份与权限中心（含课程项目管理系统集成）

厦门大学《面向对象分析与设计（OOAD）》第三阶段课程设计仓库（3-1 组）。本仓库已完成历史遗留模块与旧阶段冗余文档清理，统一由单一 Maven 后端工程 **`rbac-center`**、Vue 3 管理与联调前端 **`rbac-web`** 以及课程项目管理系统集成目录 **`course-integration`** 组成：

- **单工程多设计范式等价切换**：共享同一套外部 `/auth/*` 与内部 `/api/v1/*` HTTP 契约、编译期 `CloneFactory` 对象拷贝与多存储底座，通过 `app.backend-strategy` 在 **`structured`（结构化事务脚本）**、**`ddd`（纯净领域驱动设计）**、**`fullpower`（满血领域模型）** 三套实现间一键切换。
- **满血模型专属 WebFlux + R2DBC 高频读平面**：严格遵循课程规范，仅在 `fullpower` 模式下启用 `Spring WebFlux` 函数式路由（`RouterFunction` / `HandlerFunction`）+ `Spring Data R2DBC` + Reactive Redis + Reactive MongoDB 承载 **9 项高频只读业务接口**与公钥发现端点（物理隔离阻塞 JDBC/JPA）。
- **RBAC0/1/2 + 开闭原则（OCP）+ 密码学防篡改 + 双层缓存 + MongoDB 日志**：完整实现全局跨系统无环角色继承 DAG、双维度六类（11 种 `scope`）多态 `ConstraintEvaluatorRegistry`、`BCrypt`（`<= 72` UTF-8 字节守卫）+ `AES-256-GCM`（含盲索引）+ 三表 `HMAC-SHA256` 逐行验签、`Spring Cache` + 角色闭包增量快照缓存以及 `Spring Data MongoDB` 三集合脱敏日志中心。
- **零侵入对接课程项目管理系统（`course-project-management`）**：原生提供顶层无包裹 `/auth/*` 统一认证、权限回显（`{ operationId, allowed }`）、启用组织选人目录、按 `requestId` 幂等的集中业务审计（含 `termId`/`courseId`/`classId`），以及内置 80 条固定课程路由前置鉴权的同源代理网关（`CourseIntegrationProxyFilter`）。

---

## 文档导航

全套第三阶段设计文档遵循 `course-project-mgt` 文档分层规范编写，位于 [`docs/rbac3/`](docs/rbac3/README.adoc)：

| 文档 | 说明 |
| --- | --- |
| [文档总索引 (`docs/rbac3/README.adoc`)](docs/rbac3/README.adoc) | 第三阶段文档套件总览与 36 项稳定需求编号清单 |
| [需求规格说明书 (`docs/rbac3/requirements.adoc`)](docs/rbac3/requirements.adoc) | 纯业务需求规格（30 项功能需求 + 6 项非功能需求 = 36 项 ID），零实现细节越界 |
| [领域模型设计说明 (`docs/rbac3/domain-model.adoc`)](docs/rbac3/domain-model.adoc) | RBAC0/1/2 概念领域模型、DDD 与 FullPower 聚合边界、六类约束矩阵与生命周期状态机 |
| [概要设计说明书 (`docs/rbac3/overview-design.adoc`)](docs/rbac3/overview-design.adoc) | 六边形总体架构、四维范式对比、`com.xmu.rbac3` 包结构、课程中心集成边界与多存储概览 |
| [详细设计说明书 (`docs/rbac3/detailed-design.adoc`)](docs/rbac3/detailed-design.adoc) | 锚定真实 Java 源码的类图/顺序图、粗细两级鉴权分层、OCP 约束引擎与 WebFlux+R2DBC 详细设计 |
| [数据库与多存储设计 (`docs/rbac3/database-rbac3-final.adoc`)](docs/rbac3/database-rbac3-final.adoc) | 20 张权威关系表（26 条外键）+ 3 个 MongoDB 集合 + Redis 键空间与多存储 ER 图 |
| [核心设计正反例精要 (`docs/rbac3/design-examples.adoc`)](docs/rbac3/design-examples.adoc) | 8 组高价值设计正反例（含 `Spring Security` 粗权限守门 vs `Service/Domain` 细权限边界） |
| [需求-测试追踪与等价类说明 (`docs/rbac3/test-cases.adoc`)](docs/rbac3/test-cases.adoc) | 36 项需求全量有效/无效等价类、边界值分析与前后端自动化测试双向追踪 |
| [OpenAPI 3.1 接口契约 (`docs/rbac3/openapi-rbac3.yaml`)](docs/rbac3/openapi-rbac3.yaml) | `/auth/*` 外部接入契约与 `/api/v1/*` 管理后台契约 |
| [双链路代码走查指南 (`docs/rbac3/showcase-review-guide.adoc`)](docs/rbac3/showcase-review-guide.adoc) | 人工 Code Review 逐层源码导航与双平面联调复现步骤 |
| [课程中心集成说明 (`course-integration/README.md`)](course-integration/README.md) | 固定版本 `course-project-mgt` 源码准备、补丁边界与双中心真实联调指南 |

---

## 仓库目录结构

```text
OOAD/
├── pom.xml                       # Maven 父工程（Java 21 / Spring Boot 3.3.5）
├── rbac-center/                  # 统一身份与权限中心后端（structured / ddd / fullpower / WebFlux+R2DBC）
├── rbac-web/                     # Vue 3 + TypeScript + Vite 管理与双平面联调工作台
├── course-integration/           # 课程项目管理系统（course-project-mgt）固定版本集成层与联调测试
├── deploy/                       # Docker Swarm 双平面编排、课程全栈 Nginx 网关与初始化配置
├── tools/                        # CloneFactory 安装编译、课程源码准备与代码锚定 UML 图表渲染器
└── docs/rbac3/                   # 第三阶段需求、领域模型、概要/详细设计、数据库、测试矩阵与 SVG/PNG 图集
```

---

## 快速构建与自动化验证

环境要求：**JDK 21**、**Node.js 20/22+**、**Python 3.10+**。

### 1. 安装编译期 `CloneFactory` 并运行后端全量测试

```bash
# 首次在新环境构建若本地 Maven 仓库尚未安装课程 CloneFactory 0.0.2：
bash tools/install-clonefactory.sh

# 运行三范式等价契约、FullPower WebFlux+R2DBC、OCP 扩展、并发防成环、课程集成与 ArchUnit 红线测试：
./mvnw clean test
```

> Windows PowerShell 可使用：`.\mvnw.cmd clean test`（测试内置真实嵌入式 TCP MongoDB 与真实 RESP Redis，无需手工预启外部容器）。

### 2. 运行前端类型检查、单元测试与生产构建

```bash
npm --prefix rbac-web run typecheck
npm --prefix rbac-web run test:coverage
npm --prefix rbac-web run build
```

### 3. 校验代码锚定 UML 设计图与课程集成边界测试

```bash
python tools/render-rbac3-design.py --check
node --test tools/prepare-course.test.mjs course-integration/tests/real-environment.test.mjs
```

---

## 本地运行与课程管理系统联调

### 启动 `rbac-center`（切换三套范式与满血响应式双平面）

```bash
# 1) 启动 MVC 读写平面（默认 8081，可将 fullpower 替换为 structured 或 ddd）：
./mvnw -pl rbac-center spring-boot:run -Dspring-boot.run.arguments="--app.backend-strategy=fullpower"

# 2) （可选，仅 fullpower 模式）在 8082 端口启动 WebFlux + R2DBC 纯响应式高频只读平面：
./mvnw -pl rbac-center spring-boot:run -Dspring-boot.run.profiles=reactive

# 3) 启动前端工作台（设置 RBAC_REACTIVE_API 后自动将 9 项高频只读业务接口分流至 8082）：
RBAC_API=http://localhost:8081 RBAC_REACTIVE_API=http://localhost:8082 npm --prefix rbac-web run dev
```

预置演示账号（默认口令均为 `Rbac3@2026`）：
- `admin`：平台超级管理员（拥有全量写权限、课程管理员角色与 MongoDB 日志中心权限）
- `T1001`：张院长（跨系统菱形继承顶点角色，在权限中心具备只读权限以演示按钮级中文禁用提示）
- `T1002`：李双岗老师（同时持有 `DSD` 动态互斥角色，用于演示 `403 SESSION_ROLE_CONFLICT` 在线自救恢复）
- `20260001`：王同学（课程选课学生基础角色）

### 与 `course-project-management` 全栈容器联调

准备好固定版本课程源码（`bash tools/prepare-course.sh --build`）并配置环境变量后，可通过根目录 [`docker-compose.yml`](docker-compose.yml) 一键拉起 `mysql`、`redis`、`mongodb`、`rbac-mvc`、`rbac-reactive`、`course-backend` 与 `course-web`（或使用 `node course-integration/tests/run-real-centers.mjs` 执行双中心真实进程端到端验证）。
