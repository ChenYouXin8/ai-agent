# 质检链路批量评测

> 时间：2026-11-30 10:58　模型：qwen-max　阈值：0.6
> 抽样：六类各 3 张 + 空图 2 张　接口：http://127.0.0.1:8123/api

## 1. 总览

| 指标 | 值 |
|---|---|
| 用例数 | 20 |
| 任务完成 | 20（100.0%） |
| 验收通过 | 20（100.0%） |
| **报告数字与工具一致** | **20（100.0%）** |
| 触发补救 | 0 |
| 自动放行 / 需人工 | 11 / 9 |
| 任务耗时 均值 / P50 / P95 | 22168 / 16016 / 37794 ms |
| 端到端墙钟 均值 | 24.4 s |
| Token 均值 输入 / 输出 | 7422 / 708 |
| Token 合计 输入 / 输出 | 148440 / 14156 |
| 模型调用合计 | 29 |

## 2. 逐条结果

| # | 图片 | GT 类别 | 检出 | 终态 | 验收 | 数字一致 | 报告步 | 耗时 | 输入/输出 |
|---|---|---|---|---|---|---|---|---|---|
| 1 | img1049.jpg | Scratches | 0 | COMPLETED | PASS | 是 | 1 | 13833 ms | 5351/446 |
| 2 | img112.jpg | Scratches | 0 | COMPLETED | PASS | 是 | 1 | 13940 ms | 5034/448 |
| 3 | img119.jpg | Scratches | 2 | COMPLETED | PASS | 是 | 1 | 29239 ms | 10249/992 |
| 4 | img1006.jpg | Dents | 0 | COMPLETED | PASS | 是 | 1 | 15037 ms | 5036/449 |
| 5 | img1032.jpg | Dents | 0 | COMPLETED | PASS | 是 | 1 | 12211 ms | 5034/446 |
| 6 | img1035.jpg | Bare_Metal/Dents | 1 | COMPLETED | PASS | 是 | 1 | 15256 ms | 5087/585 |
| 7 | img1207.jpg | Dents/Peeling/Scratches | 1 | COMPLETED | PASS | 是 | 1 | 26971 ms | 10178/942 |
| 8 | img1227.jpg | Peeling | 0 | COMPLETED | PASS | 是 | 1 | 15154 ms | 5039/451 |
| 9 | img1232.jpg | Peeling | 0 | COMPLETED | PASS | 是 | 1 | 13959 ms | 5041/448 |
| 10 | img1196.jpg | Bare_Metal | 1 | COMPLETED | PASS | 是 | 1 | 29073 ms | 10186/1043 |
| 11 | img1567.jpg | Bare_Metal | 0 | COMPLETED | PASS | 是 | 1 | 12936 ms | 5041/448 |
| 12 | img2865.jpg | Bare_Metal/Cracks | 2 | COMPLETED | PASS | 是 | 1 | 31333 ms | 10288/1009 |
| 13 | img1377.jpg | Dirty_Marks | 0 | COMPLETED | PASS | 是 | 1 | 12925 ms | 5037/446 |
| 14 | img1630.jpg | Dirty_Marks | 1 | COMPLETED | PASS | 是 | 1 | 29866 ms | 10211/1018 |
| 15 | img1685.jpg | Dirty_Marks | 3 | COMPLETED | PASS | 是 | 1 | 45393 ms | 10933/1137 |
| 16 | img1085.jpg | Cracks | 1 | COMPLETED | PASS | 是 | 1 | 34263 ms | 10224/1093 |
| 17 | img1119.jpg | Cracks | 1 | COMPLETED | PASS | 是 | 1 | 37794 ms | 10156/906 |
| 18 | img1128.jpg | Cracks | 1 | COMPLETED | PASS | 是 | 1 | 26256 ms | 10179/929 |
| 19 | empty_01_img903.jpg | 无 | 0 | COMPLETED | PASS | 是 | 1 | 11907 ms | 5068/460 |
| 20 | empty_02_img177.jpg | 无 | 0 | COMPLETED | PASS | 是 | 1 | 16016 ms | 5068/460 |

## 5. 口径说明

- 报告数字一致性：从报告正文解析「检出总数」与六类数量，逐项比对 `/quality/detect` 的返回；
- 报告来源：与 `QualityReportValidator.reportStep` 同口径（排除人工复核闸门，取序号最大的执行步）；
- 模型层指标（P/R、空图误报）不在此脚本口径内，见 `docs/quality-eval-report.md`。
