# NGSIM US-101 轨迹样例

U.S. Department of Transportation Federal Highway Administration, 2016, Next Generation Simulation (NGSIM) Vehicle Trajectories and Supporting Data. DOI 10.21949/1504477. [FHWA 数据集](https://data.transportation.gov/d/8ect-6jqj) · [US-101 数据说明](https://data.transportation.gov/api/views/8ect-6jqj/files/ddb2c29d-2ef4-4b67-94ea-b55169229bd9?download=true)

本目录中的轨迹摘录及 `samples/Yujian-NGSIM-*.json` 回放样例保留来源署名，数据摘录和基于轨迹绘制的画面按 CC BY-SA 3.0 提供。JSON 增加了单位换算、跟车条件复算和模拟提醒结果。 [美国交通部数据目录与许可](https://catalog.data.gov/dataset/next-generation-simulation-ngsim-open-data)

从官方 Socrata `/resource/8ect-6jqj.csv` 提取 `location='us-101' AND vehicle_id between 90 and 135` 的记录，将时间和车辆 ID 排序，保留原始行中的导入字段。样例仅包含这个 ID 范围内的车辆。

| 文件 | 本车 ID | 起始 Global_Time（毫秒） | 结束 Global_Time（毫秒） |
| --- | --- | --- | --- |
| reminders.csv | 99 | 1118847919400 | 1118847961100 |
| short-104.csv | 104 | 1118847936500 | 1118847965500 |
| normal-100.csv | 100 | 1118847005600 | 1118847016500 |
