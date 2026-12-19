## 强制性的约束

### 代码风格

- 编辑代码时，保留已有代码的格式和注释。发现已有代码存在 Bug 时，须先向用户确认，获得同意后再修改。
- 方法体超过 100 行时，应考虑抽取方法。
- 项目中间件统一使用 Docker 部署，并在开发期间帮我部署到docker上
- 涉及环境变量 一律写在.env当中
- 凡是需要登录的账号密码，账号统一设置为root，密码设置为123456
- 方法上要写注释，说明这个方法的作用
- 项目需要严格mvc三层架构，controller,service,mapper层

### LLM 配置

- 模型请求完整地址（含接口路径）、默认模型、连接和读取超时等可配置参数统一写入项目根目录的 `.env`，由后端读取。禁止在 Java、前端或 YAML 中硬编码这些值或设置重复的默认值。
- 新增模型配置时，同步更新 `.env` 和本节的配置说明。密钥仅在本地 `.env` 中填写，不带 `Bearer ` 前缀，不写入文档、仓库或日志。
- 本地开发默认配置如下，连接、读取和等待许可证的超时单位均为毫秒。并发上限和许可证等待时间必须为正整数。修改后重启后端生效。
- 每个 Java 实例内，聊天、视频视觉分析、用户偏好提取和长期记忆分类共用一个公平信号量。每次模型调用单独申请许可证，关闭流时归还。独立的 Embedding 请求不占用许可证。
- 模型首次调用失败后最多重试 3 次，次数可设为 0 至 3。首次退避时间为正整数毫秒，后续逐次翻倍。等待时归还许可证，已输出内容的聊天不自动重放。视频格式校验和上游故障共用重试次数，耗尽后仅允许手动重试。

```dotenv
FITAGENT_LLM_URL=http://127.0.0.1:3425/v1/chat/completions
FITAGENT_LLM_MODEL=codex/gpt-6.3-astra
FITAGENT_LLM_CONNECT_TIMEOUT_MS=5000
FITAGENT_LLM_READ_TIMEOUT_MS=60000
FITAGENT_LLM_MAX_CONCURRENCY=5
FITAGENT_LLM_PERMIT_TIMEOUT_MS=3000
FITAGENT_LLM_MAX_RETRIES=3
FITAGENT_LLM_RETRY_INITIAL_DELAY_MS=1000
FITAGENT_LLM_API_KEY=
```

### AI 请求令牌桶配置

聊天、视频分析新建任务及手动重试共用用户桶和全局桶。根目录 `.env` 中的容量和每分钟补充量均为正整数，修改后重启后端生效。Redis 在最后一次扣减 120 秒后回收空闲桶，新桶初始为满桶。

```dotenv
FITAGENT_AI_RATE_LIMIT_USER_CAPACITY=5
FITAGENT_AI_RATE_LIMIT_USER_PER_MINUTE=5
FITAGENT_AI_RATE_LIMIT_GLOBAL_CAPACITY=30
FITAGENT_AI_RATE_LIMIT_GLOBAL_PER_MINUTE=30
```

### 记忆向量模型配置

根目录 .env 中配置完整的 OpenAI 兼容 embeddings 接口地址、模型名和毫秒超时。地址或模型为空时使用词频余弦召回。密钥仅在本地填写，不带 Bearer 前缀。修改后重启后端。

```dotenv
FITAGENT_EMBEDDING_URL=
FITAGENT_EMBEDDING_MODEL=
FITAGENT_EMBEDDING_API_KEY=
FITAGENT_EMBEDDING_CONNECT_TIMEOUT_MS=5000
FITAGENT_EMBEDDING_READ_TIMEOUT_MS=60000
```

### 健身视频分析配置

Python 服务在 Mac 本机的 Conda 环境 `fitagent` 中启动。依赖只安装到该环境，保持系统 Python 和 base 环境不变。Docker 仅部署中间件。Java 复用上述 FITAGENT_LLM_* 多模态模型配置。姿态模型权重和临时文件目录相对于 fitness-analysis-service 解析，MinIO 复用 FITAGENT_MINIO_ENDPOINT，以下参数由根目录 .env 提供。连接和读取超时为毫秒，抽帧间隔为秒。

```dotenv
FITAGENT_FITNESS_API_URL=http://127.0.0.1:18085
FITAGENT_FITNESS_CONNECT_TIMEOUT_MS=5000
FITAGENT_FITNESS_READ_TIMEOUT_MS=600000
FITAGENT_FITNESS_MAX_CONCURRENCY=1
FITAGENT_FITNESS_FRAME_INTERVAL=1.5
FITAGENT_FITNESS_ZOOM_INTERVAL=0.25
FITAGENT_FITNESS_POSE_MODEL=yolo11s-pose.pt
FITAGENT_FITNESS_DEVICE=cpu
FITAGENT_FITNESS_TEMP_DIR=.runtime
FITAGENT_FITNESS_WEIGHTS_DIR=weights
```

FITAGENT_FITNESS_SERVICE_TOKEN 为 Java 和 FastAPI 之间的私有调用令牌，仅在本地 .env 中设置，不打印到日志。

### 私人知识库 RAG 配置

根目录 `.env` 维护切片、检索和 Elasticsearch 参数，修改后重启后端。切片按 Unicode 码点计数，重叠长度必须小于窗口长度。RRF 常数和 Top-K 为正整数，相似度为余弦相似度，连接及读取超时单位为毫秒。

```dotenv
FITAGENT_RAG_CHUNK_SIZE=200
FITAGENT_RAG_CHUNK_OVERLAP=50
FITAGENT_RAG_TOP_K=3
FITAGENT_RAG_RRF_K=60
FITAGENT_RAG_MIN_SIMILARITY=0.5
FITAGENT_ES_IMAGE=elasticsearch:8.17.0
FITAGENT_ES_URL=http://127.0.0.1:19200
FITAGENT_ES_PORT=19200
FITAGENT_ES_RAG_INDEX=fitagent_rag_chunks
FITAGENT_ES_CONNECT_TIMEOUT_MS=3000
FITAGENT_ES_READ_TIMEOUT_MS=5000
```

复用“记忆向量模型配置”中的 FITAGENT_EMBEDDING_*，地址或模型为空时仅启用关键词索引。配置模型后重启自动补建，切换模型需更新模型名。私人问答只使用登录账号的 rag_chat_history，禁止写入共享聊天历史、偏好或长期记忆。仅索引用户上传的文档。
