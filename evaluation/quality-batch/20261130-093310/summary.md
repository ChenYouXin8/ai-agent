# 质检链路批量评测

> 时间：2026-11-30 09:43　模型：qwen-max　阈值：0.6
> 抽样：六类各 3 张 + 空图 2 张　接口：http://127.0.0.1:8123/api

## 1. 总览

| 指标 | 值 |
|---|---|
| 用例数 | 20 |
| 任务完成 | 20（100.0%） |
| 验收通过 | 20（100.0%） |
| **报告数字与工具一致** | **20（100.0%）** |
| 触发补救 | 0 |
| 任务耗时 均值 / P50 / P95 | 28965 / 26198 / 41723 ms |
| 端到端墙钟 均值 | 31.1 s |
| Token 均值 输入 / 输出 | 11276 / 882 |
| Token 合计 输入 / 输出 | 225528 / 17641 |
| 模型调用合计 | 40 |

## 2. 逐条结果

| # | 图片 | GT 类别 | 检出 | 终态 | 验收 | 数字一致 | 报告步 | 耗时 | 输入/输出 |
|---|---|---|---|---|---|---|---|---|---|
| 1 | img1049.jpg | Scratches | 0 | COMPLETED | PASS | 是 | 1 | 23286 ms | 11127/782 |
| 2 | img112.jpg | Scratches | 0 | COMPLETED | PASS | 是 | 1 | 23605 ms | 11124/763 |
| 3 | img119.jpg | Scratches | 2 | COMPLETED | PASS | 是 | 1 | 30084 ms | 11433/1002 |
| 4 | img1006.jpg | Dents | 0 | COMPLETED | PASS | 是 | 1 | 23364 ms | 11149/773 |
| 5 | img1032.jpg | Dents | 0 | COMPLETED | PASS | 是 | 1 | 24622 ms | 11164/773 |
| 6 | img1035.jpg | Bare_Metal/Dents | 1 | COMPLETED | PASS | 是 | 1 | 26198 ms | 11352/947 |
| 7 | img1207.jpg | Dents/Peeling/Scratches | 1 | COMPLETED | PASS | 是 | 1 | 26689 ms | 11352/940 |
| 8 | img1227.jpg | Peeling | 0 | COMPLETED | PASS | 是 | 1 | 22398 ms | 11161/771 |
| 9 | img1232.jpg | Peeling | 0 | COMPLETED | PASS | 是 | 1 | 25590 ms | 11157/770 |
| 10 | img1196.jpg | Bare_Metal | 1 | COMPLETED | PASS | 是 | 1 | 26020 ms | 11325/938 |
| 11 | img1567.jpg | Bare_Metal | 0 | COMPLETED | PASS | 是 | 1 | 22452 ms | 11161/775 |
| 12 | img2865.jpg | Bare_Metal/Cracks | 2 | COMPLETED | PASS | 是 | 1 | 31309 ms | 11518/1116 |
| 13 | img1377.jpg | Dirty_Marks | 0 | COMPLETED | PASS | 是 | 1 | 36012 ms | 11143/767 |
| 14 | img1630.jpg | Dirty_Marks | 1 | COMPLETED | PASS | 是 | 1 | 42803 ms | 11340/943 |
| 15 | img1685.jpg | Dirty_Marks | 3 | COMPLETED | PASS | 是 | 1 | 40720 ms | 11629/1141 |
| 16 | img1085.jpg | Cracks | 1 | COMPLETED | PASS | 是 | 1 | 28936 ms | 11373/989 |
| 17 | img1119.jpg | Cracks | 1 | COMPLETED | PASS | 是 | 1 | 41723 ms | 11348/960 |
| 18 | img1128.jpg | Cracks | 1 | COMPLETED | PASS | 是 | 1 | 33337 ms | 11314/928 |
| 19 | empty_01_img903.jpg | 无 | 0 | COMPLETED | PASS | 是 | 1 | 24189 ms | 11180/782 |
| 20 | empty_02_img177.jpg | 无 | 0 | COMPLETED | PASS | 是 | 1 | 25957 ms | 11178/781 |

## 5. 口径说明

- 报告数字一致性：从报告正文解析「检出总数」与六类数量，逐项比对 `/quality/detect` 的返回；
- 报告来源：与 `QualityReportValidator.reportStep` 同口径（排除人工复核闸门，取序号最大的执行步）；
- 模型层指标（P/R、空图误报）不在此脚本口径内，见 `docs/quality-eval-report.md`。
