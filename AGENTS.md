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
- 本地开发默认配置如下，两个超时参数的单位均为毫秒。修改后重启后端生效。

```dotenv
FITAGENT_LLM_URL=http://127.0.0.1:3425/v1/chat/completions
FITAGENT_LLM_MODEL=codex/gpt-6.3-astra
FITAGENT_LLM_CONNECT_TIMEOUT_MS=5000
FITAGENT_LLM_READ_TIMEOUT_MS=60000
FITAGENT_LLM_API_KEY=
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
