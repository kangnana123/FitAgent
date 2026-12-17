# FitAgent

## 本地运行

本机 Spring Boot 从项目根目录的 `.env` 读取 `DB_USER` 和 `DB_PASSWORD`，Docker Compose 使用独立的 `POSTGRES_ADMIN_PASSWORD`。当前数据卷中已创建普通账号 root，使用新数据卷时需另行创建该账号并授权。该文件不提交到 Git。已有数据库卷的密码不会随文件修改而自动更新。

1. 在项目根目录执行 `docker compose up -d --wait postgres redis`，启动 PostgreSQL 和 Redis。
2. 在 IDEA 中选择 JDK 21，以项目根目录为工作目录，直接运行 `FitAgentApplication`。使用默认配置即可，无需手动填写环境变量。若已有 FitAgent 实例，请先停止该实例。
3. 在 IDEA 的 `frontend/package.json` 中点击 dev 旁的运行按钮，打开 [登录页](http://127.0.0.1:5173/)。前端使用 Node.js 22.12+，将 /api 请求代理至 127.0.0.1:8081。

应用启动时自动建表。注册成功后需单独登录。登录成功页仅展示本次登录结果，刷新页面会回到表单。服务端会话保存 userId，闲置 30 分钟或重启服务后失效。

## 部署

在 frontend 执行 npm run build，将 dist 作为静态站点发布，在同一 HTTPS 域名下将 /api 反向代理至 Java 服务。后端设置 SPRING_PROFILES_ACTIVE=prod 启用 Secure Cookie，并配置 DB_PASSWORD，按需设置 DB_URL 和 DB_USER。使用单实例部署。

## 聊天记忆

本项目按单用户部署。所有登录账号共享聊天历史、偏好和长期记忆，包括后续注册的账号。请仅在个人可信环境中使用。登录后调用 `POST /api/chat/stream` 即可使用记忆。调用 `GET /api/memory` 可查看 `short_term`、`preference` 和 `long_term`。偏好及长期记忆异步提取，流式回复结束后可能需要稍等才能看到。前端刷新不会自动展示历史记录。

Redis List 使用 `fitagent:memory:short`，不设过期时间。默认只保留最近 10 条消息，PostgreSQL 的 `chat_history` 保留完整记录。Redis 离线或窗口缺失时由数据库恢复。退出账号不会清除历史记录。偏好在启动时恢复，长期记忆在首次访问时加载，适用于单实例部署。

新数据库由应用启动时建表。旧版多账号数据库需先停止旧后端，以表所有者身份执行一次 `src/main/resources/migrations/single-memory.sql`。若存在多个账号的记忆，迁移会中止。新库无需执行。当前开发数据库已完成初始化。使用不同账号建表时，应用账号需有聊天记录的读写权限、偏好的读写和更新权限、长期记忆的读写、更新和删除权限。

模型配置见 AGENTS.md。未配置向量模型时使用词频余弦相似度。Redis 连接与记忆参数均从根目录 .env 读取。
