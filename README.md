# FitAgent

## 本地运行

本机 Spring Boot 从项目根目录的 `.env` 读取 `DB_USER` 和 `DB_PASSWORD`，Docker Compose 使用独立的 `POSTGRES_ADMIN_PASSWORD`。当前数据卷中已创建普通账号 root，使用新数据卷时需另行创建该账号并授权。该文件不提交到 Git。已有数据库卷的密码不会随文件修改而自动更新。

1. 在 Docker Desktop 中确认 fitagent 的 postgres 容器正在运行。
2. 在 IDEA 中选择 JDK 21，以项目根目录为工作目录，直接运行 `FitAgentApplication`。使用默认配置即可，无需手动填写环境变量。若已有 FitAgent 实例，请先停止该实例。
3. 在 IDEA 的 `frontend/package.json` 中点击 dev 旁的运行按钮，打开 [登录页](http://127.0.0.1:5173/)。前端使用 Node.js 22.12+，将 /api 请求代理至 127.0.0.1:8081。

应用启动时自动建表。注册成功后需单独登录。登录成功页仅展示本次登录结果，刷新页面会回到表单。服务端会话保存 userId，闲置 30 分钟或重启服务后失效。

## 部署

在 frontend 执行 npm run build，将 dist 作为静态站点发布，在同一 HTTPS 域名下将 /api 反向代理至 Java 服务。后端设置 SPRING_PROFILES_ACTIVE=prod 启用 Secure Cookie，并配置 DB_PASSWORD，按需设置 DB_URL 和 DB_USER。使用单实例部署。
