# 健身视频算法服务

在 Mac 本机的 Conda 环境 `fitagent` 中运行 FastAPI。Docker 仅运行 PostgreSQL、Redis 和 MinIO。Java 负责鉴权、任务、视觉模型和报告。Python 负责视频解码、拼图和姿态指标。

## 本地启动

在项目根目录执行以下命令。

```sh
docker compose up -d
conda activate fitagent
python fitness-analysis-service/run.py
```

IDE 可选择 `conda env list` 中 fitagent 所在目录的 bin/python，运行 fitness-analysis-service/run.py。启动入口自动读取根目录 .env 中的 FITAGENT_FITNESS_* 和 FITAGENT_MINIO_*，端口取自 FITAGENT_FITNESS_API_URL。默认健康检查地址为 http://127.0.0.1:18085/health 。

仅在首次创建环境时执行以下命令，已创建的环境无需重复创建。

```sh
conda create -n fitagent python=3.11 pip
conda activate fitagent
python -m pip install -r fitness-analysis-service/requirements.txt
```

将受信任的姿态模型放入 fitness-analysis-service/weights，文件名与 FITAGENT_FITNESS_POSE_MODEL 一致。当前权重 yolo11s-pose.pt 的 SHA-256 为 1060bda4a27012060eca246f9b2adeea22eabb045a1e58f8d229be29b7ebc2ba。仅在本地 .env 填写 Java 和 Python 共享的服务令牌。测试时在 fitness-analysis-service 目录下执行 `python -m unittest discover -s tests`。

启动 Java 21 后端和现有前端。上传后点击「开始分析」，刷新后回到视频上传页可查询最近一个视频的任务。下载的 Markdown 中时间戳为原片时间。仅对支持的拍摄角度展示量化值。分析失败后点击「重新分析」从头运行。

## 接口和数据

- GET /health 仅检查 API 进程。其余接口要求 X-Fitness-Token。
- POST /api/v1/video/probe 接收 taskId、objectKey，返回 duration、fps、width、height。
- POST /api/v1/video/frames 另需 startSeconds、endSeconds 和 intervalSeconds，每批最多 128 帧，输出私有拼图路径。
- POST /api/v1/fitness/measure 接收 sets 数组。每组包含 id、start、end、exercise、view 和可空的 repsSeen。输出区分视觉计数 repsSeen 与姿态识别次数 n。
- POST /api/v1/tasks/{taskId}/prune 接收 keep 对象键列表。清除本地视频缓存和该任务未被存档引用的拼图。
- DELETE /api/v1/tasks/{taskId} 清除本次临时视频和拼图，不删除上传原片和最终报告。

Java 输出存入 fitness_analysis_task 和 MinIO 的 fitness/reports 目录。单实例 Java 后端重启时补投未完成任务，暂停任务等待用户继续。暂停和等待手动重试时长期保留存档和必需帧。若缓存已清理，算法服务会按需从 MinIO 重新获取原视频。详见[节点级检查点设计](../doc/技术设计/健身视频分析-Checkpoint.md)。

## 验证

使用独立测试数据库和 MinIO 存储桶，确保 Java 与 Python 使用同一套测试配置。运行 `mvn test -Dfitness.integration=true -Dvideo.fixture=/path/to/sample.mp4`，用至少 3 秒的测试片验证真实 FastAPI、数据库、MinIO、暂停、清理、恢复和下载鉴权。模型响应固定，测试不会向视觉模型发送视频。如同时开启 `-Dvideo.integration=true`，原上传续传测试要求样片大于 5 MiB 且不超过 10 MiB。

算法和资料改编自 sports-video-coach 的 svc_fitness，版权与许可保留在 src/main/resources/fitness/LICENSE。动作库和资料来源见同目录的 library/SOURCES.md。依赖项及模型权重使用各自的许可。
