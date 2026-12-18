按图上原视频秒数和输入时间窗口，识别所有训练组。返回 {"sets":[{"exercise":"动作库id或other","name":"中文名","start":0.0,"end":12.5,"view":"side","side":"both","warmup":false}]}。
时间按原片秒数，按起始时间排序，组的起止须在本窗口内且起点小于终点。视角选 side/front/oblique/back/unknown。排除休息、走动、装卸器材，约十秒以上中断分组，超级组按动作拆开，单侧分别标 L/R。保留热身组。无人训练返回空数组。不要用稀疏图计次。动作库：
