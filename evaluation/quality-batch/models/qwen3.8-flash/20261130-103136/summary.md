# 质检链路批量评测

> 时间：2026-11-30 10:58　模型：qwen-max　阈值：0.6
> 抽样：六类各 3 张 + 空图 2 张　接口：http://127.0.0.1:8123/api

## 1. 总览

| 指标 | 值 |
|---|---|
| 用例数 | 20 |
| 任务完成 | 18（90.0%） |
| 验收通过 | 18（90.0%） |
| **报告数字与工具一致** | **18（90.0%）** |
| 触发补救 | 4 |
| 自动放行 / 需人工 | 8 / 12 |
| 任务耗时 均值 / P50 / P95 | 61928 / 48746 / 178344 ms |
| 端到端墙钟 均值 | 72.2 s |
| Token 均值 输入 / 输出 | 12715 / 1766 |
| Token 合计 输入 / 输出 | 228873 / 31789 |
| 模型调用合计 | 31 |

## 2. 逐条结果

| # | 图片 | GT 类别 | 检出 | 终态 | 验收 | 数字一致 | 报告步 | 耗时 | 输入/输出 |
|---|---|---|---|---|---|---|---|---|---|
| 1 | img1049.jpg | Scratches | 0 | FAILED | FAIL | 否 | 3 | 147013 ms | 26925/1719 |
| 2 | img112.jpg | Scratches | 0 | COMPLETED | PASS | 是 | 1 | 14060 ms | 5073/918 |
| 3 | img119.jpg | Scratches | 2 | COMPLETED | PASS | 是 | 1 | 68097 ms | 14619/1375 |
| 4 | img1006.jpg | Dents | 0 | COMPLETED | PASS | 是 | 1 | 14596 ms | 5065/902 |
| 5 | img1032.jpg | Dents | 0 | COMPLETED | PASS | 是 | 1 | 15871 ms | 5051/1069 |
| 6 | img1035.jpg | Bare_Metal/Dents | 1 | COMPLETED | PASS | 是 | 1 | 64907 ms | 13736/2179 |
| 7 | img1207.jpg | Dents/Peeling/Scratches | 1 | COMPLETED | PASS | 是 | 1 | 48746 ms | 13033/413 |
| 8 | img1227.jpg | Peeling | 0 | COMPLETED | PASS | 是 | 3 | 178344 ms | 29779/1007 |
| 9 | img1232.jpg | Peeling | 0 | COMPLETED | PASS | 是 | 1 | 24811 ms | 5016/1714 |
| 10 | img1196.jpg | Bare_Metal | 1 | COMPLETED | PASS | 是 | 1 | 42422 ms | 10978/3371 |
| 11 | img1567.jpg | Bare_Metal | 0 | COMPLETED | PASS | 是 | 1 | 23180 ms | 6426/378 |
| 12 | img2865.jpg | Bare_Metal/Cracks | 2 | COMPLETED | PASS | 是 | 1 | 64051 ms | 13694/2388 |
| 13 | img1377.jpg | Dirty_Marks | 0 | COMPLETED | PASS | 是 | 1 | 20276 ms | 4957/1461 |
| 14 | img1630.jpg | Dirty_Marks | 1 | COMPLETED | PASS | 是 | 1 | 50864 ms | 10885/3897 |
| 15 | img1685.jpg | Dirty_Marks | 3 | COMPLETED | PASS | 否 | 1 | 87482 ms | 15928/1769 |
| 16 | img1085.jpg | Cracks | 1 | COMPLETED | PASS | 是 | 1 | 104435 ms | 17490/1891 |
| 17 | img1119.jpg | Cracks | 1 | COMPLETED | PASS | 是 | 1 | 81688 ms | 16586/3601 |
| 18 | img1128.jpg | Cracks | 1 | COMPLETED | PASS | 是 | 3 | 191901 ms | 35565/2156 |
| 19 | empty_01_img903.jpg | 无 | 0 | COMPLETED | PASS | 是 | 1 | 18969 ms | 4992/1300 |
| 20 | empty_02_img177.jpg | 无 | 0 | FAILED | FAIL | 是 | 1 | 146231 ms | 25142/413 |

## 3. 数字不一致明细

- `img1049.jpg`（task task_2f09a4f08228）：Scratches 未在报告中出现；Dents 未在报告中出现；Peeling 未在报告中出现；Bare_Metal 未在报告中出现；Dirty_Marks 未在报告中出现；Cracks 未在报告中出现
- `img1685.jpg`（task task_c3268ad2aaf8）：Scratches 未在报告中出现；Dents 未在报告中出现；Bare_Metal 未在报告中出现；Cracks 未在报告中出现

## 4. 失败与异常

- `img1049.jpg` FAILED：缺少类别：擦花；缺少类别：碰凹；缺少类别：起皮；缺少类别：漏底；缺少类别：脏点；缺少类别：裂纹；缺少处置结论（返工 / 报废）
- `empty_02_img177.jpg` FAILED：空检出报告不得出现「合格」；空检出报告不得出现「放行」

## 5. 口径说明

- 报告数字一致性：从报告正文解析「检出总数」与六类数量，逐项比对 `/quality/detect` 的返回；
- 报告来源：与 `QualityReportValidator.reportStep` 同口径（排除人工复核闸门，取序号最大的执行步）；
- 模型层指标（P/R、空图误报）不在此脚本口径内，见 `docs/quality-eval-report.md`。
