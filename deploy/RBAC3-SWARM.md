# RBAC3 与课程中心的六节点部署

已有数据库发布前须停写、备份，按[数据库升级说明](../docs/rbac3/database-rbac3-final.adoc)依次执行 V3（约束归属迁移）与 V4（核心管理读接口与菜单映射幂等补齐）迁移。仅新建空库使用生成的初始化 DDL。

2026-12-16 在已有 Swarm 上使用 `rbac3` 栈。管理节点是 `package`，Docker 20.10.21。六台均为 2 vCPU、约 1800 MiB 内存。没有执行 Swarm 重建。每个服务一个副本，使用节点名约束和本地卷，管理节点、数据库均为单点。节点断开时需恢复原节点或迁移数据后再改约束。

| 节点 | RBAC3 服务 | 用途 |
|---|---|---|
| package | rbac-web、course-web | 两个 Nginx TLS 入口，Swarm ingress 发布 8443、9443 |
| project | rbac-backend | FullPower MVC/JPA，8081。登录、管理写入、课程业务转发与审计 |
| monitor | rbac-reactive、prometheus | FullPower WebFlux/R2DBC，8082。高频读和模拟鉴权。Prometheus 仅限内网 |
| node1 | course-backend | 官方单体 DDD，业务 8080，管理与指标 8081 |
| mysql | mysql、redis、course-redis | MySQL 8 的 rbac_center 与 rbac_course 分库分账号。两个 Redis 分别用于权限和课程缓存、预约锁 |
| log | mongodb | MongoDB 7 的 rbac_logs，保存运行日志、安全日志和审计投影 |

## 访问和操作

- [权限中心](https://49.4.114.16:8443/) 未登录时统一进入独立 `/login` 登录页；管理员 `admin` 登录后提供「用户与部门 / 角色与授权 / 应用与资源 / 审计与排查」四组任务化导航（含 `/roles` 可折叠树形赋权、`/hierarchy` 角色继承图、`/authorization` 鉴权排查与 `/system-logs` 运行与安全日志）。
- [课程中心](https://49.4.114.16:9443/) 选择教师登录可使用 `T1001` 或课程管理账号 `admin`，学生为 `20260001`。`T1002` 用于双岗冲突测试。名册只含以上四个教学身份，没有导入上游表格或历史业务数据。
- 管理节点以 root 读取 `/root/rbac3/private/app-accounts.tsv`。其中是首次部署的应用登录口令，用户改密后不再同步。请勿复制进 Git、日志或群聊。
- 当前使用自签证书。首次访问前与管理节点 `openssl x509 -in /root/rbac3/private/tls.crt -noout -fingerprint -sha256` 对照指纹。所有节点均发布同一对端口，正式域名接入后应替换为可信证书。
- 业务管理以 `rbac_center.sys_audit_log` 为准，MongoDB 的 `rbac_audit_log_views` 保存读投影。运行和安全集合 TTL 分别为 30、180 天。容器标准输出按 10 MB × 3 轮转。Prometheus 采集课程后端与自身，未配置 RBAC JVM 或主机采集。

## 联动契约

课程系统固定 [上游提交 64ef8e8](https://gitee.com/mingqcn/course-project-mgt/tree/64ef8e8176729e7110f42c532095c1172f90e4ff)。前端来自同一提交的 `web`，关闭 Mock。课程后端使用 `swarm` 配置和 `APP_BACKEND_STRATEGY=ddd`。旧版六个 patch 均无法直接应用，当前使用上游自带的身份客户端、接口鉴权、审计和 Flyway，未叠加历史 integration 过滤链。历史验证报告不能代表本次验收。

1. 课程网页将 `/api/login` 交给课程后端，先匹配本地教师或学生名册，再请求权限中心发放 `course-project-management` 受众的令牌。
2. 课程网页其余 `/api/*` 请求经 MVC 代理校验会话、权限和 operationId，去掉 /api 后转交 DDD。课程后端以 /auth/me 和操作短码校验权限，继续执行课程对象检查。课程入口阻断 /api/v1、/integration、/identity 和 Actuator。
3. 权限入口按路径与方法分流。两个 RBAC 进程共享数据库、RSA、AES、盲索引及行签名密钥。管理目录 DIR_CPM_ADMIN 下区分学期 MTR、教师 MTE、课程 MCO、审计 MLG。业务路由和 17 个 API 能力码均通过 UI 映射获得。
4. 课程里程碑等受审计操作通过 /auth/audit-logs 写入中心。学期增删本身不触发上游里程碑审计。当前代理限制单次请求体 10 MiB，大于该值的文件需要另行评估流式转发和内存预算。

## 构建与发布

使用 JDK 21、Node 22.22.2 以上的 22.x、Docker、Git Bash 或 Linux。安装课程 CloneFactory 后在独立构建环境执行 `bash deploy/build-swarm.sh`。上游测试使用独立的 MySQL 与 Redis，不能指向运行库。构建脚本同时从 schema.sql 生成一次性 MySQL DDL，去除 MySQL 8 不支持的 CREATE INDEX IF NOT EXISTS 并缩短 utf8mb4 部门路径索引。初始化只在新空卷执行。后续变更单独迁移，禁止删除在线卷来重跑初始化。

分发同一版本的镜像到表中固定节点。可以使用 docker save、传输校验和 docker load。RBAC 的两个 JVM 使用同一个镜像。更换镜像要同步更新构建和 Stack 中的版本标签。部署文件、生成的 schema-mysql.sql、Nginx 模板和 Prometheus 配置均放在 package 的 /root/rbac3 下。Stack 只读取预构建镜像。当前节点不需要重新生成密钥。

```bash
cd /root/rbac3
docker stack services rbac3
docker stack ps rbac3 --filter desired-state=running
python3 verify.py
```

首次新建环境才执行以下步骤。先设置 TLS_SAN，例如包含网关 IP、IP:127.0.0.1 和 DNS:localhost。已有密钥或数据卷时应先核对目录和版本。不要用新的 AES 或签名密钥覆盖原有数据所需密钥。Swarm Config 和 Secret 内容变化时要更换版本名。

```bash
bash init-secrets.sh
MVC_REPLICAS=0 READ_REPLICAS=0 COURSE_REPLICAS=0 WEB_REPLICAS=0 docker stack deploy --resolve-image never -c rbac3-swarm.yml rbac3
# 等待 MySQL 21 张表、MongoDB 和两个 Redis 就绪
docker service scale rbac3_rbac-backend=1 rbac3_rbac-reactive=1 rbac3_course-backend=1
# 等待 MVC 自举与课程 Flyway 完成。仅对新建的教学库执行一次 course-demo-roster.sql
docker stack deploy --resolve-image never -c rbac3-swarm.yml rbac3
python3 verify.py
```

## 本次验收记录

2026-12-16，管理节点上 10 项服务均为 1/1。六个公网地址的 8443 和 9443 均使用指定证书验证成功，入口页面均返回 200。Edge 无头浏览器加载了角色继承与约束页和课程登录页。自签证书 SHA-256 为 `C7:80:29:C5:CD:DF:C1:7A:CB:97:B4:BF:78:C7:F7:3C:86:6A:74:42:45:4C:6B:2E:2E:B7:CF:0D:0B:6D:33:31`。

- RBAC3 后端 46 个测试（含 `structured` / `ddd` / `fullpower` 三范式对同一页部门连续两次查询的 Redis 缓存键、正数 TTL 及第二次省去 Service/DB 分层查询日志等价实跑断言）、前端 TypeScript + Vitest 覆盖率门禁、课程准备与环境隔离 6 个测试、上游契约校验 3 个测试通过。校验覆盖 80 条路由、17 个授权短码及前端菜单按钮。课程上游完整领域测试集未运行。
- 最新镜像在管理节点执行 `python3 verify.py` 返回 0。通过 HTTPS 验证了管理员、教师和学生登录，双平面查询与模拟鉴权、角色树、角色授权及约束、运行与安全日志、业务审计、课程名册与课程列表。学生访问管理接口为 403，已退出令牌为 401。浏览器仅检查页面渲染，登录测试通过真实 HTTP 接口完成。
- 一次性写入验收通过课程网关创建学期、课程、里程碑，在课程审计界面对应接口查询到里程碑记录。随后通过业务接口删除三个临时对象。MySQL 与 MongoDB 均留下创建和删除两条审计。两个 Redis 均有命中记录，课程 Prometheus 抓取为 up。
- JVM 更新使用 stop-first 和单副本，启动窗口内实测出现短暂 502/503。更新后应等待 verify.py 通过再对外宣布可用。Stack 的 Running 只代表进程在运行。

### 现场检查演示顺序（后端日志 / Redis 缓存命中与 TTL / MongoDB 追踪 / 跨空闲周期连接池验收）

1. **权限后端分层日志与 MongoDB 同 `traceId` 对照**：在管理节点打开 `docker service logs -f --tail 40 rbac3_rbac-backend`，从权限中心网页进入「角色与授权 → 角色继承图（`/hierarchy`）或角色与系统授权（`/roles`）」触发一次查询，随后切至「审计与排查 → 运行与安全日志（`/system-logs`）」，顶部「最近业务请求」栏会自动捕获刚才请求的 `TraceId`，点击「填入此 TraceId 检索全链路」即可同屏对照后端日志与 MongoDB `rbac_operation_logs` 中的 `API`、`SERVICE`、`PERSISTENCE`（或 `REACTIVE_WEBFLUX`）记录。
2. **高频接口连续两次同页查询的 Redis 命中与 TTL 核验**：在 `/system-logs` 展开「高频目录接口 Redis 读缓存与分层日志现场核验」，点击「连续发起 2 次同一页部门查询」（调用 `GET /auth/departments?page=1&pageSize=10`），可直观对比第 1 次查库回填与第 2 次命中 Redis（`rbac:dept-page::*` 或 `rbac:reactive:dept-page:*`）后的日志差异，并立即在 `rbac3_redis` 中查看缓存键与剩余 TTL。
3. **Swarm IPVS 900s 空闲超时对齐与深度健康探测**：针对 Swarm overlay 网络 IPVS 15 分钟（`900s`）回收空闲 TCP 映射的特性，`rbac-reactive` R2DBC 连接池已显式配置 `max-idle-time=8m`、`max-life-time=12m`、`validation-depth=remote`（借出前执行远端 `SELECT 1`）及 `5s` 有界获取/建连超时，`rbac-backend` HikariCP 已配置 `max-lifetime=600000`（10 分钟）与 `keepalive-time=180000`（3 分钟），MySQL 配置 `--wait-timeout=900` 防止僵死休眠连接挤占 `max_connections=70` 预算。底层数据资源故障统一映射为 `503 AUTHORIZATION_STATE_UNAVAILABLE` 并在服务端记录驱动异常类名与 `SQLSTATE`。跨 `>= 15` 分钟空闲周期验收时，除网关 `/healthz` 与 `mysqladmin ping` 外，应通过完整授权读取探测（`GET /auth/session/active-roles`、两类 `/authorization` 诊断与 `GET /auth/departments`）同时核对 HTTP 5xx、驱动断连日志、`Threads_connected` 及 `Aborted_connects` / `Connection_errors_max_connections` 零增量。

## 其他实验

Lab5 的五个 Swarm 服务保留在集群，已暂停。MySQL 服务显式绑定原匿名卷，mysql 节点上的 lab5-mysql-volume-guard 只读占用原卷且不运行。全局采集器使用暂停约束。恢复 Lab5 时在 package 执行 `bash /root/rbac3/resume-lab5.sh`，该脚本会先将 RBAC3 缩容到零，再解除约束并恢复 Lab5 数据库、应用与监控。在 mysql 上执行 `systemctl start javaee-lab5-mysqld-exporter.service` 恢复宿主机采集。脚本已检查语法与卷名，实际恢复会中断线上服务，未在本次上线执行。

RBAC1 运行卷、Secret、Config、旧部署目录和集群旧镜像已退役。未创建归档。未操作远端镜像仓库或其他实验源码。
