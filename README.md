# FitAgent

## 本地运行

本机 Spring Boot 从项目根目录的 `.env` 读取 `DB_USER` 和 `DB_PASSWORD`，Docker Compose 使用独立的 `POSTGRES_ADMIN_PASSWORD`。当前数据卷中已创建普通账号 root，使用新数据卷时需另行创建该账号并授权。该文件不提交到 Git。已有数据库卷的密码不会随文件修改而自动更新。

1. 在项目根目录执行 `docker compose up -d postgres redis minio namesrv broker elasticsearch`，启动 PostgreSQL（含 pgvector）、Redis、MinIO、RocketMQ 和 Elasticsearch。旧数据卷请先执行下方扩展初始化。用 `docker compose logs broker` 确认出现 `boot success`。
2. 在 IDEA 中选择 JDK 21，以项目根目录为工作目录，直接运行 `FitAgentApplication`。使用默认配置即可，无需手动填写环境变量。若已有 FitAgent 实例，请先停止该实例。
3. 在 IDEA 的 `frontend/package.json` 中点击 dev 旁的运行按钮，打开 [登录页](http://127.0.0.1:5173/)。前端使用 Node.js 22.12+，将 /api 请求代理至 127.0.0.1:8081。

应用启动时自动建表。注册成功后需单独登录。登录成功页仅展示本次登录结果，刷新页面会回到表单。服务端会话保存 userId，闲置 30 分钟或重启服务后失效。

## AI 请求限流

对话、新建视频分析任务和手动重试共用两级 Redis 令牌桶。默认每位用户满桶可连续发起 5 次请求，每 12 秒补充 1 次。所有用户合计满桶可连续发起 30 次，每 2 秒补充 1 次。配置见 [AGENTS.md](AGENTS.md#ai-请求令牌桶配置)，在根目录 `.env` 填写四项参数后重启后端。

Redis Lua 用服务端时间计算余额，同时从用户桶和全局桶各扣一个令牌。任一桶不足时均不扣减，返回 HTTP 429 和 `RATE_LIMITED`，响应头 `Retry-After` 和 JSON 字段 `retryAfterSeconds` 给出预计等待秒数。限流器不可用时返回 HTTP 503 和 `RATE_LIMIT_UNAVAILABLE`。空闲 120 秒后桶会重置为满桶，调整容量和速率时建议让空桶在两分钟内补满。

重复提交复用已有任务或报告，暂停后继续、自动重试、上传、查询和下载不扣令牌。一次请求内的模型调用和记忆提取不重复扣减。已放行请求后续调用模型或投递消息失败时不退还令牌。

使用 JDK 21、Docker Redis 和已初始化的 PostgreSQL 执行 `mvn -Drate.integration=true test`。限流集成测试使用随机 Redis 键和 PostgreSQL 临时表，不启动 MQ 消费者，也不请求模型。

## 大模型并发控制

在根目录 `.env` 设置 `FITAGENT_LLM_MAX_CONCURRENCY=5` 和 `FITAGENT_LLM_PERMIT_TIMEOUT_MS=3000`。两项均为正整数，修改后重启后端。每个 Java 实例最多同时调用大模型 5 次，等待空位最多 3000 毫秒。此限制独立于 Redis 请求频率和视频任务消费并发数。

聊天、偏好提取、长期记忆分类和每次视觉分析（含格式重试）共用公平信号量。流关闭或建立连接失败时归还许可证。Embedding、抽帧和姿态分析不占用许可证。

等待超时后，聊天返回 HTTP 503 和 `LLM_BUSY`，不退还已扣的 Redis 令牌。视频任务按临时失败重试，偏好提取回退到规则，长期记忆跳过本次提取。

## 大模型指数退避重试

根目录 `.env` 中的 `FITAGENT_LLM_MAX_RETRIES=3` 指首次请求之外的自动重试次数，允许设为 0 至 3。首次等待由 `FITAGENT_LLM_RETRY_INITIAL_DELAY_MS=1000` 指定，单位为毫秒，必须为正整数。修改后重启后端。

每次逻辑模型调用最多向上游请求 4 次。默认依次等待 1、2、4 秒，另计每次连接、读取和等待许可证的时间。遇到网络故障、超时、上游 429、5xx 或无效响应时才重试。鉴权或参数被拒绝、本地并发已满、线程被中断时停止当前模型调用。重试不重复扣减 Redis 令牌，每次重新申请并发许可证。

- 流式聊天只在首段输出前重试。已输出部分内容后断流会发送错误事件，避免重复显示回答。
- 视频分析的格式校验和上游请求共用重试次数。模型最终失败后显示原因，保留进度，等待用户手动重试，MQ 不再自动重投该模型故障。
- 偏好提取和长期记忆分类各自重试，最终失败时分别回退到规则和跳过本轮写入。Embedding 保持原有降级策略。

## 健身视频分析队列

本地开发在根目录 `.env` 中配置以下参数。消费者并发沿用 `FITAGENT_FITNESS_MAX_CONCURRENCY`，消费超时以分钟计。Redis 的 ACL 需要允许 `lock:fitness:` 相关键及通知频道，Compose 已包含该配置。

```dotenv
FITAGENT_MQ_IMAGE=apache/rocketmq:5.3.1
FITAGENT_MQ_HOST=127.0.0.1
FITAGENT_MQ_NAMESRV_PORT=19876
FITAGENT_MQ_BROKER_PORT=10911
FITAGENT_MQ_TOPIC=FitAgentFitness
FITAGENT_MQ_DEAD_TOPIC=FitAgentFitnessDead
FITAGENT_MQ_PRODUCER=FitAgentFitnessProducer
FITAGENT_MQ_CONSUMER=FitAgentFitnessConsumer
FITAGENT_MQ_SEND_TIMEOUT_MS=5000
FITAGENT_MQ_CONSUME_TIMEOUT_MIN=120
```

同一用户的相同 MD5 复用活动任务或成功报告。点击暂停后，当前节点可完成存档，收尾期间请稍后再继续。单实例启动时自动补投排队和运行中的任务，已暂停的任务保持暂停。模型提供商故障按上节处理，其他临时分析故障每轮失败三次后可从原任务手动重试。暂停和等待手动重试时长期保留存档与必需帧，自动清理废弃帧和本地视频缓存。详见[节点级检查点设计](doc/技术设计/健身视频分析-Checkpoint.md)。

集成测试会启动消费者，执行任务恢复和临时文件清理。请使用独立测试数据库和 MinIO 存储桶，确保 Java 与 Python 使用同一套测试配置。停止其他后端实例后，使用 `mvn -Dfitness.mq.integration=true -Dtest=FitnessMqIntegrationTest test` 验证真实消息收发。该测试模拟视频分析，不调用模型。

## 部署

在 frontend 执行 npm run build，将 dist 作为静态站点发布，在同一 HTTPS 域名下将 /api 反向代理至 Java 服务。后端设置 SPRING_PROFILES_ACTIVE=prod 启用 Secure Cookie，并配置 DB_PASSWORD，按需设置 DB_URL 和 DB_USER。使用单实例部署。

## 私人知识库

登录后进入「正常对话」→「管理知识库」，上传 Markdown、TXT 或文字型 PDF（每份最多 5 MB）。关键词索引就绪后，勾选「RAG 知识库检索」再提问。展开回答下方的「参考资料」可以查看本轮命中原文。离开页面后开关重置，私人问答历史按账号保留。文档删除后停止检索，已生成的回答仍会保留。

在根目录 `.env` 添加 [RAG 配置](AGENTS.md#私人知识库-rag-配置)。初次使用可以将 `FITAGENT_EMBEDDING_URL`、`FITAGENT_EMBEDDING_MODEL` 和 `FITAGENT_EMBEDDING_API_KEY` 留空，使用 Elasticsearch 关键词检索。需要语义检索时，填写 OpenAI 兼容的完整 embeddings 地址、模型名和所需密钥，重启 Java 服务后自动补建向量。该接口与长期记忆共用，配置后文档片段及查询将发送到指定服务，请选用可信端点。命中片段会随问题发送给聊天模型。

### 已有 PostgreSQL 17 Alpine 数据卷升级

先停止后端并备份数据库。以下命令保留现有数据卷。新空卷会自动执行扩展初始化脚本。普通应用账号无需超级用户权限。

```sh
mkdir -p .backups
(umask 077 && docker compose exec -T postgres pg_dump -U fitagent -Fc fitagent > ".backups/fitagent-$(date +%Y%m%d-%H%M%S).dump")
docker compose build postgres
docker compose up -d --wait postgres elasticsearch
docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U fitagent -d fitagent < docker/postgres/vector.sql
```

使用 JDK 21 启动后端自动创建三张 RAG 表。ES 只绑定本机回环地址，开发配置不开放给公网。使用 `mvn -Drag.integration=true -Dmemory.integration=true -Drate.integration=true test` 验证。RAG 集成测试使用临时表、随机 ES 索引和本地模拟模型。更多说明见 [RAG 技术设计](doc/技术设计/私人知识库-RAG.md)。

## 聊天记忆

普通对话按单用户部署。所有登录账号共享普通聊天历史、偏好和长期记忆，包括后续注册的账号。请仅在个人可信环境中使用。登录后调用 `POST /api/chat/stream` 即可使用记忆。调用 `GET /api/memory` 可查看 `short_term`、`preference` 和 `long_term`。偏好及长期记忆异步提取，流式回复结束后可能需要稍等才能看到。前端刷新不会自动展示历史记录。

Redis List 使用 `fitagent:memory:short`，不设过期时间。默认只保留最近 10 条消息，PostgreSQL 的 `chat_history` 保留完整记录。Redis 离线或窗口缺失时由数据库恢复。退出账号不会清除历史记录。偏好在启动时恢复，长期记忆在首次访问时加载，适用于单实例部署。

新数据库由应用启动时建表。旧版多账号数据库需先停止旧后端，以表所有者身份执行一次 `src/main/resources/migrations/single-memory.sql`。若存在多个账号的记忆，迁移会中止。新库无需执行。当前开发数据库已完成初始化。使用不同账号建表时，应用账号需有聊天记录的读写权限、偏好的读写和更新权限、长期记忆的读写、更新和删除权限。

已有长期记忆表需由表所有者执行一次 `src/main/resources/migrations/memory-decay.sql`。旧记录保留当前权重，从迁移时刻开始计算后续衰减。新提取的长期记忆只保存用户原文片段，使用 `source:user` 标签标记来源。

模型配置见 AGENTS.md。未配置向量模型时使用词频余弦相似度。Redis 连接与记忆参数均从根目录 .env 读取。


## 视频分片上传

登录后打开「健身视频分析」，选择或拖入不超过 2 GB 的视频。暂停或断网后可继续上传。刷新后需重新登录并选择同一文件，浏览器会计算内容指纹，再向服务端查询缺失分片。浏览器需要 localhost、127.0.0.1 或 HTTPS 才能计算指纹。请允许本地存储以保留续传凭据。上传后可手动启动视频分析。

根目录 `.env` 还需配置以下变量。配置变更后重启相应的 Docker 服务和后端。

| 变量 | 用途 |
| --- | --- |
| `FITAGENT_MINIO_IMAGE` | 可执行 `server /data` 的 MinIO 镜像，本机使用 DOVideo-AI 已构建的 `dovideo-minio:local-20251015` |
| `FITAGENT_MINIO_PORT`、`FITAGENT_MINIO_ENDPOINT` | 本地映射端口和后端使用的完整地址，两者端口须一致 |
| `FITAGENT_MINIO_CONSOLE_PORT` | MinIO 控制台端口，仅绑定本机。浏览器打开 http://127.0.0.1:19001 并使用 MinIO 账号登录。 |
| `FITAGENT_MINIO_USER`、`FITAGENT_MINIO_SECRET` | MinIO 账号和至少 8 位的密钥，只写入本地配置 |
| `FITAGENT_MINIO_BUCKET` | 专用私有桶名称，首次写入时自动创建 |
| `FITAGENT_FFPROBE` | 后端主机的 ffprobe 可执行文件路径 |

应用启动时通过 `schema.sql` 创建视频表，也可单独执行 `src/main/resources/migrations/video-upload.sql`。已有数据库若由不同角色创建用户表，表所有者需先执行 `GRANT REFERENCES (id) ON app_user TO root;`。Redis 的 ACL 由 Compose 配置，旧容器需执行上面的启动命令以应用权限。

分片大小为 5 MB，最多并发 3 片。每次成功写入后续期 24 小时。服务每 30 秒检查待清理的任务，完成和放弃后回收分片，过期任务首次检查在创建 25 小时后。合并时后端临时目录需能容纳每个正在合并的完整视频，MinIO 也需为分片和成品同时预留空间。

### 上传验证

在 frontend 目录执行 `npm ci`、`npm test`、`npm run typecheck` 和 `npm run build`。在根目录使用 JDK 21 和运行中的中间件执行以下命令。小视频测试需要大小在 5 MiB 到 10 MiB 之间的有效 MP4。可选的大视频测试额外传入 `-Dvideo.large=文件路径 -DargLine=-Xmx256m`，文件大小需在 1 至 2 GiB 之间。

```sh
mkdir -p target
ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=30 -t 4 -c:v libx264 -preset ultrafast -crf 15 target/upload-fixture.mp4
mvn test -Dvideo.integration=true -Dvideo.fixture=target/upload-fixture.mp4
```
