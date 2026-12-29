# InsightFeed 可复现部署与验收手册

> 目标：独立本机/单机演示环境，验证 Java 21 + Spring Boot 4.1.4 + MySQL 8.4、RSS、可选 AI 摘要以及运维保护措施。本文不是生产安全认证，也不代表已经在公网运营。

## 0. 版本与范围

- 可复现代码基线：GitHub main 的 `bf3cfaeee19b7e68d937ad8d3f18f3bdec23c07a`（2026-12-29，整改 PR #1 合并），源文件树 `b32f3e8e3f2662fdc8074a9e302048f5a6614609`。
- [合并后的 CI #63](https://github.com/yumuhunzhu03/insightfeed/actions/runs/52470783359) 已成功；GitHub 主分支代码与已验证的整改分支代码一致。
- 历史隔离测试结果和边界见 [HARDENING-VERIFICATION.md](HARDENING-VERIFICATION.md)（此文件是整改时的历史记录，“未推送”是当时状态）。该记录包含真实 MySQL 8.4 新建与旧库升级、合成数据保留、重复 URL 拦截、备份恢复、权限、Docker health 和 Maven/前端测试。
- 本手册不依赖原来的 InsightFeed 容器、卷、端口、文章数据或密钥。以下带启动、联网或写入动作的命令为将来明确选择独立环境后执行的操作步骤；本次补文档不会启动 Docker，不会调用模型，不会开放公网。

### 先看效果：不启动后台、不用密钥

| 用户操作 | 演示里能看到什么 |
| --- | --- |
| [打开新闻首页](assets/news-home.png) | 三张新闻卡片。两张展示来源摘录；有示例摘要的卡片展示摘要和标签。 |
| [点击 Fetch latest](assets/rss-fetch.png) | 前端接收模拟采集结果：首次新增 1 条、跳过 2 条，列表由 3 条变 4 条；相同输入第二次新增 0 条。 |
| [点击 curation 标签](assets/summary-card.png) | 只剩一条匹配；近景展示该卡片的摘要、来源日期和三个可点的标签。 |

三张 PNG 均由浏览器运行仓库原始页面、点击真实控件后截取；来源名标明 fixture，摘要为手写示例。模拟数据不代表真实新闻、模型输出、费用或后台运行结果。页面页脚描述的是可选的定时采集能力，默认关闭。若要在隔离环境重新生成截图并验证交互，见 [截图复现说明](demo/README.md)；若要部署 Java/MySQL 再看下文。

## 1. 先决条件

- 已获私有 GitHub 仓库读取权限的 Git；不要在 URL 里放令牌。
- Docker Engine 或 Docker Desktop，Docker Compose v2 或兼容新版 CLI（支持 `docker compose up --wait`）；可访问 GitHub、Docker 镜像仓库和 Maven 依赖仓库。Dockerfile 的构建阶段还需要 BuildKit cache mount。
- 建议为本机演示预留约 2–4 GB 可用内存、数 GB 磁盘和可用的 loopback TCP 端口；这是建议而不是压测得出的硬需求。Mac Apple Silicon 与 Linux amd64 可能选到不同平台镜像；拉取失败先确认架构和目标 digest，可验证更新镜像后再重新验收，不能默默换成未扫描的标签。
- `python3`、`curl`、POSIX shell 或 bash/zsh；开发者若不用 Docker，另需 JDK 21 和 Maven 3.9+；Node.js 用于前端回归脚本（非应用运行依赖）。
- 本机没有公网绑定；以后选择实际主机、域名和 HTTPS 前，先完成第 9 节所有门禁。

## 2. 全新独立演示启动

在自己的终端中逐条操作；任何命令失败即停下检查，不要继续执行后续写入/启动步骤。以下目录和项目名必须尚未被其他环境使用，不能套用到原有项目目录；端口示例是 18180，不是既有演示端口。若端口被占用，改用另一个未占用的本机端口。

~~~bash
git clone --branch main --single-branch https://github.com/yumuhunzhu03/insightfeed.git insightfeed-demo-new
cd insightfeed-demo-new
git checkout --detach bf3cfaeee19b7e68d937ad8d3f18f3bdec23c07a
git rev-parse HEAD
docker compose version
python3 scripts/init-env.py
chmod 600 .env
# 如需双重零费用保护，先按第 3 节修改两项日额度为 0，再启动。

# 同一个终端中，后续命令都使用这一独立项目名与端口。
export COMPOSE_PROJECT_NAME=insightfeed-demo-new
export HOST_PORT=18180
# Mac / Linux 若安装了 lsof，可先检查该端口没有监听者：
lsof -nP -iTCP:18180 -sTCP:LISTEN || true

# 安全检查，不输出展开后的 Compose 配置（其中包含密钥）。
docker compose config --quiet
# 只有明确准备启动独立演示才执行下面这一行。
docker compose up -d --build --wait --wait-timeout 180
docker compose ps
~~~

**注意：** `init-env.py` 使用独占创建，自动生成数据库业务账号密码、root 密码与随机管理员令牌，拒绝覆盖已有 .env，且不会把秘密打印出来；不要为了重置密码重复执行或删除 .env。不要在家目录全局导出旧项目的 DB/LLM/管理员环境变量覆盖本项目 .env；Compose 的 shell 环境变量优先于文件。如果终端原来已经导出相关变量，改用干净的终端并重新设置本节的项目名和端口。现有 MySQL 卷的初始化凭证不会因修改 .env 而自动改变；轮换密码需另做数据库账户操作和验证，绝不能通过删除卷解决。

应用构建阶段以 Java 21 执行 `mvn -B verify`，运行阶段为非 root JRE；MySQL 使用固定 digest、用户 999:999、独立持久化卷。两个服务根文件系统只读、临时目录 tmpfs、禁止提权并移除 capabilities；MySQL 只有内部 data 网络，无宿主机 3306 端口，应用只映射 `127.0.0.1:${HOST_PORT}:8080`，另有 edge 网络用于外部 RSS/模型连接。健康检查等待数据库就绪，Spring 启动时 Flyway 迁移、Hibernate validate。

如果只需要浏览页面：打开 `http://127.0.0.1:18180/`。首次启动是空 MySQL 库，不是已导入历史数据；空资讯列表是正常表现。定时采集、AI 自动摘要、LLM 调用均默认关闭，即使没有 API key 也可以运行。

## 3. 配置、认证与预算

Compose 从本目录 .env 取配置；`.env.example` 是完整常用配置说明，`init-env.py` 使用小而安全的初始化集合。未设置的变量走 Compose/Spring 默认值。Spring Boot 直接运行时并不会自动读取 .env，需要私下导出相应环境变量或通过安全的运行配置注入。严禁上传 .env、数据库备份、Bearer Token 或真实密钥到 GitHub、简历、截图、聊天记录。

| Compose 变量 | 常用缺省（或初始化值） | 演示注意事项 |
| --- | --- | --- |
| DB_NAME / DB_USERNAME | insightfeed / insightfeed | DB_HOST=mysql、DB_PORT=3306 由 Compose 固定；仅 DB 网络 |
| DB_PASSWORD / DB_ROOT_PASSWORD | 无默认值，必填 | 独立随机密码，root 仅维护使用 |
| HOST_PORT | 8080 | 示例临时设置 18180，仅 loopback |
| INSIGHTFEED_ADMIN_TOKEN | 空 | 初始化脚本生成随机值，至少 32 字节；空值禁用管理操作，太短会拒绝启动 |
| FETCH_SCHEDULING_ENABLED | false | 不自动联网采集 |
| FETCH_ALLOWED_HOSTS | 空 | 仅在明确需要抓取时填精确域名白名单、含必要跳转域名；空不等于禁止所有公网域名 |
| FETCH_ALLOW_PRIVATE_ADDRESSES | false | 访内网/本机地址的测试逃逸开关，**一直保持 false** |
| FETCH_MAX_REDIRECTS / FETCH_MAX_FEED_BYTES | 3 / 5242880 | 重定向逐跳验证；流式字节上限（5 MiB） |
| DIGEST_TIMEZONE | Asia/Shanghai | 日报日期边界；与 LLM 的 UTC 预算日不同 |
| LLM_ENABLED / LLM_AUTO_ENRICH | false / false | 主开关、采集后自动摘要分别控制 |
| LLM_API_KEY | 空 | 未配置 key 或主开关关时，摘要 no-op |
| LLM_BASE_URL / LLM_MODEL | https://api.deepseek.com / deepseek-flash | DeepSeek 官方 HTTPS；旧 .env 中 deepseek-chat 显式配置需要更新后才启用；不要把 ReviewPilot 配置混到本项目 |
| LLM_DAILY_MAX_REQUESTS / LLM_DAILY_MAX_RESERVED_TOKENS | 20 / 500000 | 每个 UTC 日的数据库级请求预留与保守 token 预留；任意上限为 0 就停止新模型请求 |
| LLM_MAX_CONCURRENT / LLM_MAX_OUTPUT_TOKENS | 2 / 256 | 并发是单进程限制（代码夹在 1–8）；输出配额夹在 32–1024 tokens |
| LLM_BATCH_LIMIT | Compose 默认 20，初始化脚本 1 | 一个批次/抓取任务内全局文章上限（不是账单限额） |
| LLM_MAX_RETRIES / LLM_RETRY_BACKOFF_MS | 2 / 500 | 网络、429、5xx 才重试；每次重试也是独立数据库预留；其他 4xx 与无效 JSON 不自动重试 |

**推荐日常零费用演示**：将 .env 内上述对应项更新为下面数值（在本地编辑已存在的项、确保没有重复键）。不需要设置真实 key。

~~~ini
LLM_ENABLED=false
LLM_AUTO_ENRICH=false
FETCH_SCHEDULING_ENABLED=false
FETCH_ALLOW_PRIVATE_ADDRESSES=false
LLM_DAILY_MAX_REQUESTS=0
LLM_DAILY_MAX_RESERVED_TOKENS=0
~~~

变更环境变量后才需要重建相应容器：`docker compose up -d --force-recreate app --wait --wait-timeout 180`；仅执行 restart 不重新读取 .env。切断正在运行的付费任务不能撤销已发送的请求；如要紧急停付费，从停止 app 开始、确认开关和额度后再启动。未收到明确调用预算许可，不开启 LLM。

**若以后经确认要演示一次真实摘要**（本次不执行）：使用独立、可撤销且带供应商预算限制的 key，保存在本机权限 0600 的 .env。保持 `LLM_AUTO_ENRICH=false`、`FETCH_SCHEDULING_ENABLED=false`，设置 `LLM_ENABLED=true`、`LLM_MODEL=deepseek-flash`、`LLM_MAX_RETRIES=0`、`LLM_MAX_CONCURRENT=1`、`LLM_BATCH_LIMIT=1`、`LLM_DAILY_MAX_REQUESTS=1`、`LLM_DAILY_MAX_RESERVED_TOKENS` 不超出已获批准的保守额度（例如要先核对输入长度和现行官方费率，不能把示例 token 数当成货币上限），输出 256 或在允许的范围内调整。不要盲目复用其他项目 key。如果该 UTC 日已有预留记录，新的限额生效后可能拒绝调用；勿删除记录以绕过预算。启用后只对经人工确认的公开文章触发 `POST /api/articles/{id}/enrich`，然后重新关闭主开关和额度、重建 app。不要把真实客户数据、私人代码、秘密放入新闻摘要。

DeepSeek Flash 默认请求关闭思考模式并要求结构化 JSON；官方地址和受支持模型满足代码条件时才加该专有字段，其他 OpenAI-compatible 服务使用通用格式。摘要和标签必须经模型返回、严格解析与校验；旧文章有摘要但无 token 元数据时不要猜测费用。管理员可在 `GET /api/articles/request-usage`（UTC 日期、已预留请求/token、已知 prompt/completion、未知使用次数）和 `GET /api/articles/enrichment-stats`（成功/失败/待处理计数、尝试次数、token 等）检查。预算每次 HTTP 尝试原子落库，未确认用量不退款；数据库共享总额与文章 claim，进程级并发不同。额度是保守请求/token 防线，不是供应商账单精确货币保证，供应商侧额度/定价仍需核对；本地 UTC 日期与日报上海时区不同。

## 4. 可核对的安全与功能验收

仅在上面独立环境已经启动时执行。以下步骤应在第 3 节的零费用配置下验收；无真实外部 RSS 下载或模型请求。

~~~bash
export INSIGHTFEED_BASE_URL=http://127.0.0.1:18180
bash scripts/health-check.sh
curl -fsS "$INSIGHTFEED_BASE_URL/actuator/health"
curl -fsS "$INSIGHTFEED_BASE_URL/api/articles?page=0&size=20"
curl -fsS "$INSIGHTFEED_BASE_URL/api/digest/daily"
# 容器内验证开关、令牌及模型 key 不打印（只看状态）。
docker compose exec -T app sh -c 'test "$LLM_ENABLED" = false && test "$LLM_AUTO_ENRICH" = false && test "$FETCH_SCHEDULING_ENABLED" = false && test "$FETCH_ALLOW_PRIVATE_ADDRESSES" = false && test -z "$LLM_API_KEY" && test "$LLM_DAILY_MAX_REQUESTS" = 0 && test "$LLM_DAILY_MAX_RESERVED_TOKENS" = 0' && echo 'Network/model switches PASS'
# 这三个请求应分别返回 401；没有认证不应执行任何写入或付费。
curl -sS -o /dev/null -w '%{http_code}\n' "$INSIGHTFEED_BASE_URL/api/sources"
curl -sS -o /dev/null -w '%{http_code}\n' -X POST "$INSIGHTFEED_BASE_URL/api/articles/enrich"
curl -sS -o /dev/null -w '%{http_code}\n' "$INSIGHTFEED_BASE_URL/swagger-ui.html"
~~~

必须先确认上述开关/额度检查显示 PASS，否则不要执行 POST 验收。下面函数仅适用于 `init-env.py` 生成的未加引号、随机 URL-safe 管理员 token。它从本地文件取 token，通过管道向 curl 传 Authorization header，不把 token 放 URL、命令参数、shell 历史或屏幕。不要开启 `set -x`、curl verbose 或复制完整请求。管理 API 只针对本机 loopback 地址，不能带着 token 测试其他主机。

~~~bash
admin_curl() {
  python3 -c 'from pathlib import Path; import re; v=[line.split("=",1)[1] for line in Path(".env").read_text().splitlines() if line.startswith("INSIGHTFEED_ADMIN_TOKEN=")]; assert len(v)==1 and re.fullmatch(r"[A-Za-z0-9_-]{32,}",v[0]); print("Authorization: Bearer "+v[0])' |
    curl -sS --max-time 20 -H @- "$@"
}
# 有效 token：下列状态应为 200。
admin_curl -o /dev/null -w '%{http_code}\n' "$INSIGHTFEED_BASE_URL/api/sources"
admin_curl "$INSIGHTFEED_BASE_URL/api/articles/request-usage"
admin_curl "$INSIGHTFEED_BASE_URL/api/articles/enrichment-stats"
# 不支持的协议应返回 HTTP 400；示例不是可访问的 RSS 地址。
admin_curl -o /dev/null -w '%{http_code}\n' -X POST -H 'Content-Type: application/json' \
  -d '{"name":"URL validation fixture","url":"mailto:fixture@example.invalid","category":"qa","enabled":true}' \
  "$INSIGHTFEED_BASE_URL/api/sources"
# 零费用配置下才验收：disabled=true，attempted=0。
admin_curl -X POST "$INSIGHTFEED_BASE_URL/api/articles/enrich"
# 检查预算数没增加之后退出管理用的 shell 函数。
admin_curl "$INSIGHTFEED_BASE_URL/api/articles/request-usage"
unset -f admin_curl
~~~

验收预期：

| 检查项 | 通过标准 |
| --- | --- |
| Docker health | mysql 和 app 都 healthy；Actuator 仅返回 `{"status":"UP"}` |
| 浏览 | 主页、文章分页（size 最大 100）、数字 id 单篇、日报可公开读/HEAD；关键词、精确标签可筛选；空日报 HTTP 200 |
| 管理 | 未带有效 token 的源管理、fetch、LLM enrich、request-usage、stats、Swagger、Actuator info 均 401；有效 token 可访问已有管理 API |
| SSRF | 私有地址和非 http(s) 源被拒绝，端口/网络隔离没有削弱；抓源与浏览是独立动作 |
| 开关/预算 | LLM/enrich disabled、无发送请求或增长的用量行；自动采集关闭 |
| 可持久化 | 重启 app 不丢 MySQL 文章、标签、预算与 Flyway 历史；此项在独立备份恢复演练中验收 |
| 错误隔离 | RSS/AI 失败不会拖垮公开列表；具体错误与日志脱敏，未产生秘密、文章真实数据或 provider 原始响应输出 |

可选的真 RSS 演示需事先确认联网源、精确允许域名及跳转域名（不得指向私有地址），用管理员 token 建源，明确对该源执行 `POST /api/sources/{id}/fetch`（调试可先看 `GET /api/sources` 获取 id），核对结果 JSON 的 fetchedCount/newCount/skippedCount/error，随后浏览 `GET /api/articles`。重复抓取在没有上游增量时一般 newCount=0；不要把动态 RSS 结果当作固定测试断言。无需给 LLM 开关开权限即可演示采集去重。不要为了让 RSS 源在代理的保留地址 DNS 环境中工作而开启 FETCH_ALLOW_PRIVATE_ADDRESSES。

## 5. 开发/测试的无付费路径

~~~bash
# 在有 JDK 21/Maven 且依赖缓存完整的独立代码副本
mvn -o -B verify
# 离线缓存不足时应明确告知；经许可正常解析依赖后可运行 mvn -B verify。
node scripts/test-frontend.cjs
sh -n scripts/backup.sh
sh -n scripts/health-check.sh
bash -n scripts/verify-mysql-upgrade.sh
~~~

GitHub CI 执行 `mvn -B verify` 和上述 Node 回归。模型客户端测试使用 mock，保持 LLM/定时采集关闭，不依赖真实 key。历史真实 MySQL 验收脚本 `scripts/verify-mysql-upgrade.sh` 是基于 V4 schema-only/metadata 和合成数据的专用 QA 工具，需单独的测试容器和 candidate 镜像；不是在正在运行的真实库直接重试升级的命令。它会创建/删除本次唯一命名的临时容器/网络，会启动 Docker 并读指定源 schema/history；先确认正确源版本、候选镜像、本机端口和维护范围，不必为日常 demo 运行。不要将 H2 dev profile 暴露公网；它是内存库，H2 console 当前配置为关闭。

## 6. 持久化、备份及恢复

MySQL 的 `mysql-data:/var/lib/mysql` 是 Compose 项目限定的命名卷，容器 root filesystem 只读，业务数据、标签、每日额度/摘要使用账本、Flyway 历史都在此卷。保持原项目名和 volume，重新建应用不会丢数据库；换项目名是隔离新卷，不是迁移。应用不把密钥写入 DB，但 .env、SQL、日志仍需隔离和最小权限，生产应加密备份到异地主机并定期做实际恢复演练。

### 6.1 维护窗口备份（仅待选实例）

先核对当前终端目录、项目名、选中的数据库及版本，记录将要备份代码 commit 和 SQL 统计值。停止**该独立** app 写入后再 dump，保持 MySQL running。

~~~bash
docker compose ps
git rev-parse HEAD
docker compose stop app
# 在备份前取业务计数和 schema history，用来与恢复结果比较。
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE" -e "SELECT COUNT(*) AS articles, SUM(ai_summary IS NOT NULL) AS summarized FROM article; SELECT COUNT(*) AS tags FROM article_tag; SELECT COUNT(*) AS llm_requests FROM llm_request_usage; SELECT installed_rank, type, version, success FROM flyway_schema_history ORDER BY installed_rank;"'
bash scripts/backup.sh
~~~

脚本以 umask 077 创建 `backups/YYYYmmddTHHMMSSZ/database.sql` 与 SHA256SUMS，使用单事务一致性 dump、不写 .env、不打印密码。仅在成功后按其实际 output 选择绝对路径，例如：

~~~bash
# 替换实际目录名，保留原始绝对路径，别使用另一个项目的备份。
BACKUP_DIR="$PWD/backups/实际时间戳"
test -s "$BACKUP_DIR/database.sql"
(cd "$BACKUP_DIR" && shasum -a 256 -c SHA256SUMS)
# Linux 若没有 shasum，使用 (cd "$BACKUP_DIR" && sha256sum -c SHA256SUMS)
# 若独立环境仍要继续演示：docker compose up -d app --wait --wait-timeout 180
~~~

备份目录 Git 忽略；若启动/备份失败，先看 exit status 和当前目标，不覆盖有效备份。同一秒不并发运行备份。

### 6.2 隔离恢复演练（不得导回原库）

只有用户选择实际演练后执行。将备份目录的绝对路径保存到 `BACKUP_DIR`；另起一个独立 repo 副本，checkout 与备份对应的 commit、生成新的密码，并确认项目名/卷与旧实例不同。下面用示例名 insightfeed-restore-check 和端口 18181；不能与任何现存服务相同。此示例假设备份已在本机安全读取且来自当前 V7 schema。

~~~bash
# 先在原工作目录把 BACKUP_DIR 导出为真实的绝对路径。
export BACKUP_DIR
test -s "$BACKUP_DIR/database.sql"
(cd "$BACKUP_DIR" && shasum -a 256 -c SHA256SUMS)
cd ..
git clone --branch main --single-branch https://github.com/yumuhunzhu03/insightfeed.git insightfeed-restore-check
cd insightfeed-restore-check
# 如备份来自不同版本，替换为该备份所记录的实际代码 commit。
git checkout --detach bf3cfaeee19b7e68d937ad8d3f18f3bdec23c07a
python3 scripts/init-env.py
chmod 600 .env
export COMPOSE_PROJECT_NAME=insightfeed-restore-check
export HOST_PORT=18181
# 先确认以下检查未找到旧卷。若已有同名卷，换独立项目名，不要删除该卷。
docker volume inspect insightfeed-restore-check_mysql-data
# 上一条在全新项目应返回 No such volume；若 Docker daemon 未连接，不能因此判为空。
# 只起目标新 MySQL、不要让 app 提前创建/迁移数据库。
docker compose up -d mysql --wait --wait-timeout 180
# 确认目标库为空、目标容器/卷属于 restore-check。
docker compose ps
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE" -e "SHOW TABLES;"'
~~~

确认属于新的 restore-check 项目、目标库不存在表后，执行以下单独一组命令。导入命令仍会再次检查空库，以免误操作已存在数据库。

~~~bash
# 只有确认空库且目标项目名匹配才导入；绝对不能对原库执行。
test "$COMPOSE_PROJECT_NAME" = insightfeed-restore-check &&
  test "$(docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE" -N -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE();"')" = 0 &&
  docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE"' < "$BACKUP_DIR/database.sql" &&
  echo 'Isolated import PASS'
~~~

看到 Isolated import PASS，且无错误后再启动应用、核对计数；否则停止并检查，不得强制继续。

~~~bash
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE" -e "SELECT COUNT(*) AS articles, SUM(ai_summary IS NOT NULL) AS summarized FROM article; SELECT COUNT(*) AS tags FROM article_tag; SELECT COUNT(*) AS llm_requests FROM llm_request_usage; SELECT installed_rank, type, version, success FROM flyway_schema_history ORDER BY installed_rank;"'
docker compose up -d --build --wait --wait-timeout 180
INSIGHTFEED_BASE_URL=http://127.0.0.1:18181 bash scripts/health-check.sh
~~~

实际通过条件：checksum 成功，导入无 error（不能用 --force 忽略错误），articles/summary/tag/LLM 请求计数、迁移记录一致；应用健康、公开浏览和未授权拒绝通过。关闭恢复环境但保留卷供核查：`docker compose down`。不要默认使用 `down -v`、volume prune/system prune。目标卷/备份清理由用户另行明确确认。

### 6.3 升级/回退边界

Flyway V1–V7（新库使用仅 fresh 的 B1，再执行 V2–V7），Hibernate 只 validate；保留历史迁移 checksum，旧库 upgrade 前必须备份与在隔离副本测试。V7 用 SHA-256 生成列解决 MySQL utf8mb4 全长 URL 唯一索引限制；历史已有重复 URL 会显式失败，不能静默删除。此外 V2 之前的旧 wall-clock 日期如果不是 UTC，需先查原服务器时区，不能假设偏移并批量重写。

- 升级前记录 app 代码 commit、构建镜像、实际平台 digest、Flyway version、旧库备份/sha256，保留旧版容器和副本。
- 只在验证新 schema 后切换。不能把旧应用直接指向已迁移的新 schema；回退应当恢复旧版本匹配的备份到一个独立库，先验收再切换，不在原库进行破坏性覆盖。
- 恢复和迁移都不是并行多副本部署的安全证明。

## 7. 停机、检查及故障排除

同一 Compose 项目目录/终端变量：

~~~bash
docker compose ps
docker compose logs --tail=80 app
docker compose logs --tail=80 mysql
# 停止该项目而保留容器、数据
docker compose stop
docker compose ps
# 或 remove 容器/网络但保留 mysql-data 命名卷
docker compose down
~~~

只在自己电脑看脱敏日志，勿转发原始数据库、密钥、provider body 或展开后的 Compose 配置。退出 shell 时可 `unset COMPOSE_PROJECT_NAME HOST_PORT INSIGHTFEED_BASE_URL`，避免影响下个项目。

| 症状 | 排查顺序 |
| --- | --- |
| Docker 未启动 / socket 不可用 | 等用户明确需要演示再启动 Docker，先用 Compose version/config 做离线检查；不能擅自启动全部项目 |
| 端口占用 | 查监听者并换 HOST_PORT，不停止其他项目 |
| MySQL unhealthy | 确认新/旧卷归属、既有初始化凭证、目标平台 digest、tmpfs 和权限、数据库日志；不要删卷或降安全设置 |
| app unhealthy | 先确认 mysql healthy、DB_NAME/USERNAME/PASSWORD 配置和授权、Flyway checksum/重复 URL、JRE 日志；不要把 ddl-auto 改为 update 来掩盖迁移失败 |
| API 401 | 管理 token 是否 >=32 bytes 且 Authorization Bearer 正确；缺失 token 的管理 API 默认就是拒绝，公开读仍可用 |
| RSS 无数据 | 先核对源启用/URL/上游响应、精确域名和重定向白名单、保留地址 DNS / TLS 时间/证书/出站网络；绝不关闭地址安全校验来绕过 |
| AI 未生成摘要 | 先看开关/是否配置 key、日预算和 UTC 日期、已有 summary/claim/backoff，再看模型当前名称、provider HTTP 错误/网络与 request-usage；不盲目重试或放大预算 |
| 日报日期不对 | DIGEST_TIMEZONE、publishedAt/fetchedAt UTC instant，检查旧时间历史偏移 |

## 8. 演示验收清单与记录

在自有独立实例、仅零付费配置下，记录执行者、目标环境、commit、实际镜像 ID/平台/digest、时间和各步骤状态。保留 CI 日志链接、脱敏的公开 health / API 结果、实际备份校验/恢复统计、截图（不含 token、真实数据）作为证据。

- [ ] Compose 配置静态检查：缺密码立即失败、no-new-privileges、non-root、只读文件系统、内部 DB 网络及 loopback 端口、LLM/fetch opt-in。
- [ ] 单机新项目构建、MySQL / app healthy、Flyway migration 验证。
- [ ] 公开 GET/HEAD 通过，未授权管理拒绝、授权管理成功；私有 URL 拒绝；LLM disabled，调用计数不增加。
- [ ] 经确认的可选 RSS 演示、去重及查询；AI 可只使用测试中的 mock，不把模拟称真实。
- [ ] DB 备份 checksum、独立恢复、业务计数与 schema 记录一致。
- [ ] 停止 app/数据库并确认该项目运行容器为零，不删原项目数据。
- [ ] 如果另有明确的真实模型测试授权，单独记录模型、日期、用量、一次真实调用/失败、提供商账单依据；没有执行填“未执行”。

## 9. 从本机到公网的剩余门禁（不得略过）

1. **基础镜像与目标主机**：当前固定 MySQL 8.4 digest 为 `sha256:40cbe63f35f4ebcf8261d4bf3eceabce8a7d0043fef38b36315206a0c91a60ea`。历史扫描发现 OS/库层镜像风险；Maven 运行依赖 OSV 的历史“105 组件已映射、0 advisories”（2026-12-28）不覆盖容器 OS 或主机且不能作为当前无漏洞证明。经核实供应商签名补丁后重建，并对实际 amd64/arm64 MySQL/JRE/构建产物与目标宿主机重新扫描、保留扫描记录、处理尚存高危风险；隔离非 root/只读/无 capabilities 不能替代补丁。检查当前实际镜像 `docker compose images`，后续使用目标架构扫描工具、对应供应商安全公告与版本证据。对 app JAR 可显式授权联网运行 `python3 scripts/audit-runtime.py path/to/insightfeed-0.1.0-SNAPSHOT.jar`（仅查询 Maven 坐标，仍不覆盖基础镜像 OS 包）。没有已确认供应商修复时维持本机演示，不自行降低门禁。
2. **网络/认证**：单机应用/DB 仍保持私有端口，DNS/域名、TLS 证书、反向代理、最小防火墙（仅需要的外部端口/受控 SSH）、出站限制/公网 RSS 精确白名单必须落实；生产 API 至少限制管理路径到受控网段/独立访问策略。仓库有 `deploy/Caddyfile.example`（示例反代 127.0.0.1:8080，实际端口需一致；只有 HTTPS 完成后使用 HSTS）；不得直接拿示例向公网暴露，先在目标机验证。管理员单用户 Bearer Token 非多用户 IAM/RBAC，不在前端持久化，生产采用更强的独立认证/轮换方案与不记录认证头的日志策略。
3. **应用/数据**：数据库 JDBC 本机容器内为隔离连接（当前 useSSL=false）；若改成远程数据库需 TLS 与最小授权，正式环境分离迁移账号与运行账号。评估数据留存/隐私、源内容许可、同步读取负载、流量/并发、速率限制、配额异常、磁盘/内存、证书到期告警、定期查看 LLM 供应商限额及重试费用。多实例还需全局 worker 容量与真实异步队列，单机测试不证明水平扩展能力。
4. **持续运维**：实际选定服务器后验证 HTTPS/防火墙/证书更新、真实目标架构镜像扫描、备份加密与异地保留/恢复、回退方案、监控与告警、真实负载下阈值。脚本不会自动创建定时任务；无服务器、域名和上线授权时不能宣称已完成公网部署。

本手册所称“可复现”是明确版本、配置、安全检查、验证命令和数据恢复操作路径；实际环境的结果仍需逐项验收。此前的生产式隔离 QA/CI 证据与本文补充的文档验证分别记录，不把静态检查当成本次真实运行结果。


## 10. 本次文档验证记录（2026-12-29）

在精确 main 的独立工作副本中实际执行，未建立或启动任何容器、未读取原项目 .env、未发送 RSS/LLM 请求：

- GitHub compare 确认 main 与本基线一致，GitHub Actions CI #63 completed/success。
- 本机 Docker Compose v5.8.1 静态解析测试通过：临时随机 env 0600、不同数据库密码、有效管理员令牌、拒绝覆盖已有 env；缺少必填数据库密码的 Compose 配置会失败。
- 解析后的 Compose JSON 断言通过：应用 loopback 18180、数据库无端口映射且 data internal、非 root、两个容器均只读/移除所有 capabilities/禁止提权、依赖数据库 healthy 才启动、命名持久化卷、默认 DeepSeek Flash、无 LLM key、全部 LLM 与自动抓取开关关闭。临时检验凭证已删除，没有生成项目 .env。
- Node v16.20.2 前端查找请求取消与旧结果防覆盖回归通过；备份/health/MySQL QA shell 脚本、Python 脚本语法检查通过；手册中的 bash 代码块只做语法检查，不运行写入或联网操作。
- 本次仅更新文档和 README，无 Java/前端/数据库配置变更。当前本机 Maven 缓存缺 Spring Boot 4.1.4 父 POM，未重复运行 Maven 或真实 MySQL/Docker 恢复；参考上述 CI 与历史 QA 记录，不将静态验证写成真实现场复验。

### 浏览器补验：截图版

独立主机回环地址 + 未改动的产品前端 + 浏览器内固定的模拟 API。实际点击首页、刷新、再次刷新、筛选、清除、搜索与日报标签页：首次 3→4 条、第二次仍 4 条；筛选后 1 张卡片/3 个标签、日报显示 4 条。演示页没有向外部站点请求；此次没有启动 Docker、连接数据库、抓取真实 RSS 或调用 DeepSeek。检查方法、三张原始 PNG 和可重跑脚本均在 [docs/demo](demo/README.md)。上线仍需完成第 9 节，特别是 MySQL/JRE 镜像在目标架构的补丁复核与复扫。
