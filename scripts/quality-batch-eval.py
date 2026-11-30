#!/usr/bin/env python3
"""质检 Agent 链路的批量评测。

与 Aluminum_Defect_YOLOv11/serving/eval_quality_service.py 的分工：
- 那个脚本测「模型层」：P/R、IoU 匹配、空图误报，需要 GPU 与权重；
- 本脚本测「链路层」：Agent 能不能把工具返回的数字如实写进报告、能不能通过验收、
  一次质检花多少时间与 token。不需要 GPU，只需要后端与检测服务在跑。

产出（默认写到 evaluation/quality-batch/<timestamp>/）：
- raw.json      每条用例的完整记录，供二次分析
- summary.md    可直接贴进文档的汇总表
- baseline.json 精简基线，用于跨版本对比与 CI 黄金样本

用法：
    python scripts/quality-batch-eval.py --per-class 2 --empty 2
    python scripts/quality-batch-eval.py --per-class 1 --empty 0 --dry-run

注意：每张图会真实调用 qwen-max 两次，产生费用。--dry-run 只抽样不调用。
"""

from __future__ import annotations

import argparse
import json
import re
import statistics
import sys
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime
from pathlib import Path

CLASSES = [
    ("Scratches", "擦花"),
    ("Dents", "碰凹"),
    ("Peeling", "起皮"),
    ("Bare_Metal", "漏底"),
    ("Dirty_Marks", "脏点"),
    ("Cracks", "裂纹"),
]
LABEL_TO_CLASS = {str(i): key for i, (key, _) in enumerate(CLASSES)}

TERMINAL = {"COMPLETED", "FAILED", "CANCELLED"}


# ---------------------------------------------------------------- HTTP 基础

def http_json(url: str, method: str = "GET", payload: dict | None = None, timeout: int = 60) -> dict:
    data = None
    headers = {}
    if payload is not None:
        data = json.dumps(payload).encode()
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode())


def http_upload(url: str, path: Path, timeout: int = 60) -> dict:
    boundary = "----ChenManusBoundary" + uuid.uuid4().hex
    body = bytearray()
    body += f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{path.name}"\r\n'.encode()
    body += b"Content-Type: application/octet-stream\r\n\r\n"
    body += path.read_bytes()
    body += f"\r\n--{boundary}--\r\n".encode()
    req = urllib.request.Request(
        url, data=bytes(body), method="POST",
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode())


def api_call(base: str, path: str, method: str = "GET", payload: dict | None = None) -> dict:
    body = http_json(base + path, method, payload)
    if body.get("code") != 0:
        raise RuntimeError(f"{path} 失败: {body.get('message')}")
    return body["data"]


# ---------------------------------------------------------------- 抽样

def load_image_classes(label_dir: Path) -> dict[str, set[str]]:
    mapping: dict[str, set[str]] = {}
    for label in label_dir.glob("*.txt"):
        ids = {line.split()[0] for line in label.read_text().splitlines() if line.strip()}
        mapping[label.stem] = {LABEL_TO_CLASS.get(i, i) for i in ids}
    return mapping


def stratified_sample(image_dir: Path, label_dir: Path, per_class: int) -> list[dict]:
    """六类各取 per_class 张，同一张图不重复入选，按文件名排序保证可复现。"""
    mapping = load_image_classes(label_dir)
    chosen: dict[str, dict] = {}
    for key, label in CLASSES:
        picked = 0
        for stem in sorted(mapping):
            if picked >= per_class:
                break
            if stem in chosen or key not in mapping[stem]:
                continue
            image = image_dir / f"{stem}.jpg"
            if not image.is_file():
                continue
            chosen[stem] = {"path": image, "gt_classes": sorted(mapping[stem]), "source": "val"}
            picked += 1
    return list(chosen.values())


def empty_samples(empty_dir: Path, count: int) -> list[dict]:
    if count <= 0 or not empty_dir.is_dir():
        return []
    files = sorted(p for p in empty_dir.glob("*.jpg"))[:count]
    return [{"path": p, "gt_classes": [], "source": "empty_crop"} for p in files]


# ---------------------------------------------------------------- 报告解析

def pick_report_step(task: dict) -> dict | None:
    """与 QualityReportValidator.reportStep 同口径：排除复核闸门，取序号最大的执行步。"""
    candidates = [
        step for step in task.get("steps", [])
        if (step.get("approvalStatus") or "NONE") == "NONE"
        and (step.get("output") or "").strip()
        and (step.get("sequence") == 1 or "检出总数" in (step.get("output") or ""))
    ]
    if not candidates:
        return None
    return max(candidates, key=lambda s: s.get("sequence", 0))


def parse_report(report: str) -> dict:
    # 先剥掉代码块：模型常把工具原始 JSON 贴进报告，里面的 "class":"脏点","conf":0.4563
    # 会被「类别 + 数字」的正则误当成数量（实测把 1 处脏点解析成 4563）
    cleaned = re.sub(r"```[\s\S]*?```", "", report)
    cleaned = "\n".join(
        line for line in cleaned.splitlines()
        if not any(marker in line for marker in ('"bbox":', '"status":', '"summary":'))
    )

    total = None
    match = re.search(r"检出总数[^0-9]{0,12}(\d+)", cleaned)
    if match:
        total = int(match.group(1))

    per_class = {}
    for key, label in CLASSES:
        # 两轮匹配，优先级从强到弱：
        #   ① 「N 个」——最可靠的写法，模型叙述工具调用时不会带这个量词
        #   ② 表格「| 擦花 | 1 |」、紧凑「擦花 0/0.00」——无「个」，但也不能不认
        # 先强后弱可以避免把「裂纹 conf = 0.8465」这类叙述当成数量（实测把 1 个解析成 8465）
        count_match = re.search(rf"{label}[^\n]{{0,24}}?(\d+)\s*个", cleaned)
        if not count_match:
            count_match = re.search(rf"{label}[^\n]{{0,24}}?(\d+)\s*(?:/|\||、|，|,|\s*$)", cleaned)
        if count_match:
            per_class[key] = int(count_match.group(1))
    return {"total": total, "per_class": per_class}


def normalize_summary(summary: dict | None) -> dict:
    """检测服务返回的 summary 键可能是中文类名（裂纹）或英文（Cracks），统一成英文 key。

    这一步不能省：早期版本直接用英文 key 取中文键的字典，取不到就当成 0，
    会把「LLM 如实抄写」误判成「数字不一致」——测量口径本身先要正确。
    """
    normalized = {}
    for raw_key, value in (summary or {}).items():
        for key, label in CLASSES:
            if raw_key == key or raw_key == label:
                normalized[key] = value
                break
        else:
            normalized[raw_key] = value
    return normalized


def check_consistency(report_numbers: dict, detect: dict) -> tuple[bool, list[str]]:
    """报告里的数字必须与工具返回逐项一致，这是「LLM 没编数字」的唯一硬证据。"""
    problems = []
    summary = normalize_summary(detect.get("summary"))
    if report_numbers["total"] != detect.get("total"):
        problems.append(f"总数不一致：报告 {report_numbers['total']} vs 工具 {detect.get('total')}")
    for key, _ in CLASSES:
        expected = int((summary.get(key) or {}).get("count", 0))
        actual = report_numbers["per_class"].get(key)
        if actual is None:
            problems.append(f"{key} 未在报告中出现")
        elif actual != expected:
            problems.append(f"{key} 数量不一致：报告 {actual} vs 工具 {expected}")
    return (not problems), problems


# ---------------------------------------------------------------- 单条用例

def run_case(base: str, case: dict, args, batch_prefix: str) -> dict:
    record = {
        "image": case["path"].name,
        "source": case["source"],
        "gt_classes": case["gt_classes"],
    }
    started = time.time()
    try:
        upload = http_upload(base + "/quality/upload", case["path"])
        if upload.get("code") != 0:
            raise RuntimeError(upload.get("message") or "上传失败")
        image_id = upload["data"]["imageId"]
        record["imageId"] = image_id

        detect = api_call(base, "/quality/detect", "POST", {
            "imageId": image_id,
            "batchNo": f"{batch_prefix}-{case['path'].stem}",
        })
        record["detect"] = {
            "status": detect.get("status"),
            "total": detect.get("total"),
            "elapsed_ms": detect.get("elapsed_ms"),
            "summary": normalize_summary(detect.get("summary")),
            "summaryRaw": detect.get("summary"),
        }
        if detect.get("status") != "ok":
            record["error"] = f"检测失败: {detect.get('reason')} {detect.get('detail')}"
            record["status"] = "DETECT_ERROR"
            return record

        task = api_call(base, "/quality/inspect", "POST", {
            "imageId": image_id,
            "batchNo": f"{batch_prefix}-{case['path'].stem}",
            "reviewThreshold": args.threshold,
            "tenantId": args.tenant,
            "userId": args.user,
            "sessionId": args.session,
        })
        task_id = task["taskId"]
        record["taskId"] = task_id

        approved = False
        deadline = time.time() + args.timeout
        while time.time() < deadline:
            current = api_call(base, f"/tasks/{task_id}?tenantId={args.tenant}&userId={args.user}")
            status = current.get("status")
            if status == "WAITING_USER" and not approved:
                api_call(base, f"/tasks/{task_id}/approve?tenantId={args.tenant}&userId={args.user}",
                         "POST", {"note": "批量评测自动批准"})
                approved = True
                record["approved"] = True
            if status in TERMINAL:
                break
            time.sleep(args.poll)
        else:
            record["error"] = "轮询超时"
            record["status"] = "TIMEOUT"
            return record

        record["status"] = current.get("status")
        record["durationMs"] = current.get("durationMs")
        record["inputTokens"] = current.get("actualInputTokens")
        record["outputTokens"] = current.get("actualOutputTokens")
        record["modelCallCount"] = current.get("modelCallCount")
        record["steps"] = len(current.get("steps", []))
        record["repairTriggered"] = any(s.get("sequence", 0) >= 3 for s in current.get("steps", []))
        # 闸门被策略跳过 = 判定为「无需人工审批」，可直接从步骤状态读出
        record["gateAutoReleased"] = any(
            s.get("status") == "SKIPPED" for s in current.get("steps", []))
        review = current.get("review") or {}
        record["reviewPassed"] = review.get("passed")
        record["reviewFeedback"] = review.get("feedback")
        record["missingItems"] = review.get("missingItems")

        step = pick_report_step(current)
        report = (step or {}).get("output") or ""
        record["reportStep"] = (step or {}).get("sequence")
        record["reportLength"] = len(report)
        record["reportNumbers"] = parse_report(report)
        consistent, problems = check_consistency(record["reportNumbers"], detect)
        record["numbersConsistent"] = consistent
        record["consistencyProblems"] = problems
    except (urllib.error.URLError, RuntimeError, TimeoutError) as exc:
        record["status"] = "ERROR"
        record["error"] = str(exc)
    finally:
        record["wallSeconds"] = round(time.time() - started, 1)
    return record


# ---------------------------------------------------------------- 汇总

def pct(value: float) -> str:
    return f"{value * 100:.1f}%"


def summarize(records: list[dict]) -> dict:
    total = len(records)
    completed = [r for r in records if r.get("status") == "COMPLETED"]
    passed = [r for r in records if r.get("reviewPassed")]
    consistent = [r for r in records if r.get("numbersConsistent")]
    durations = [r["durationMs"] for r in completed if r.get("durationMs")]
    wall = [r["wallSeconds"] for r in records if r.get("wallSeconds")]
    inputs = [r["inputTokens"] for r in completed if r.get("inputTokens")]
    outputs = [r["outputTokens"] for r in completed if r.get("outputTokens")]
    repairs = [r for r in records if r.get("repairTriggered")]
    released = [r for r in records if r.get("gateAutoReleased")]

    def quantile(values: list[float], q: float) -> float:
        if not values:
            return 0.0
        ordered = sorted(values)
        index = min(len(ordered) - 1, int(round(q * (len(ordered) - 1))))
        return ordered[index]

    return {
        "cases": total,
        "completed": len(completed),
        "completedRate": len(completed) / total if total else 0,
        "reviewPassed": len(passed),
        "reviewPassRate": len(passed) / total if total else 0,
        "numbersConsistent": len(consistent),
        "consistencyRate": len(consistent) / total if total else 0,
        "repairTriggered": len(repairs),
        "gateAutoReleased": len(released),
        "gateAutoReleaseRate": len(released) / total if total else 0,
        "humanApprovals": total - len(released),
        "durationMeanMs": round(statistics.mean(durations)) if durations else 0,
        "durationP50Ms": round(quantile(durations, 0.5)) if durations else 0,
        "durationP95Ms": round(quantile(durations, 0.95)) if durations else 0,
        "wallMeanSeconds": round(statistics.mean(wall), 1) if wall else 0,
        "inputTokensMean": round(statistics.mean(inputs)) if inputs else 0,
        "outputTokensMean": round(statistics.mean(outputs)) if outputs else 0,
        "inputTokensTotal": sum(inputs),
        "outputTokensTotal": sum(outputs),
        "modelCallsTotal": sum(r.get("modelCallCount") or 0 for r in completed),
    }


def render_markdown(summary: dict, records: list[dict], args) -> str:
    lines = [
        "# 质检链路批量评测",
        "",
        f"> 时间：{datetime.now():%Y-%m-%d %H:%M}　模型：qwen-max　阈值：{args.threshold}",
        f"> 抽样：六类各 {args.per_class} 张 + 空图 {args.empty} 张　接口：{args.api}",
        "",
        "## 1. 总览",
        "",
        "| 指标 | 值 |",
        "|---|---|",
        f"| 用例数 | {summary['cases']} |",
        f"| 任务完成 | {summary['completed']}（{pct(summary['completedRate'])}） |",
        f"| 验收通过 | {summary['reviewPassed']}（{pct(summary['reviewPassRate'])}） |",
        f"| **报告数字与工具一致** | **{summary['numbersConsistent']}（{pct(summary['consistencyRate'])}）** |",
        f"| 触发补救 | {summary['repairTriggered']} |",
        f"| 自动放行 / 需人工 | {summary['gateAutoReleased']} / {summary['humanApprovals']} |",
        f"| 任务耗时 均值 / P50 / P95 | {summary['durationMeanMs']} / {summary['durationP50Ms']} / {summary['durationP95Ms']} ms |",
        f"| 端到端墙钟 均值 | {summary['wallMeanSeconds']} s |",
        f"| Token 均值 输入 / 输出 | {summary['inputTokensMean']} / {summary['outputTokensMean']} |",
        f"| Token 合计 输入 / 输出 | {summary['inputTokensTotal']} / {summary['outputTokensTotal']} |",
        f"| 模型调用合计 | {summary['modelCallsTotal']} |",
        "",
        "## 2. 逐条结果",
        "",
        "| # | 图片 | GT 类别 | 检出 | 终态 | 验收 | 数字一致 | 报告步 | 耗时 | 输入/输出 |",
        "|---|---|---|---|---|---|---|---|---|---|",
    ]
    for index, record in enumerate(records, 1):
        detect = record.get("detect") or {}
        gt = "/".join(record.get("gt_classes") or []) or "无"
        lines.append(
            f"| {index} | {record['image']} | {gt} | {detect.get('total', '-')} | "
            f"{record.get('status', '-')} | {'PASS' if record.get('reviewPassed') else 'FAIL'} | "
            f"{'是' if record.get('numbersConsistent') else '否'} | {record.get('reportStep', '-')} | "
            f"{record.get('durationMs', '-')} ms | {record.get('inputTokens', '-')}/{record.get('outputTokens', '-')} |"
        )

    problems = [r for r in records if r.get("consistencyProblems")]
    if problems:
        lines += ["", "## 3. 数字不一致明细", ""]
        for record in problems:
            lines.append(f"- `{record['image']}`（task {record.get('taskId')}）：" + "；".join(record["consistencyProblems"]))

    failures = [r for r in records if r.get("status") not in ("COMPLETED",) or not r.get("reviewPassed")]
    if failures:
        lines += ["", "## 4. 失败与异常", ""]
        for record in failures:
            reason = record.get("error") or record.get("missingItems") or record.get("reviewFeedback") or ""
            lines.append(f"- `{record['image']}` {record.get('status')}：{reason}")

    lines += ["", "## 5. 口径说明", "",
              "- 报告数字一致性：从报告正文解析「检出总数」与六类数量，逐项比对 `/quality/detect` 的返回；",
              "- 报告来源：与 `QualityReportValidator.reportStep` 同口径（排除人工复核闸门，取序号最大的执行步）；",
              "- 模型层指标（P/R、空图误报）不在此脚本口径内，见 `docs/quality-eval-report.md`。", ""]
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description="质检 Agent 链路批量评测")
    parser.add_argument("--api", default="http://127.0.0.1:8123/api")
    parser.add_argument("--dataset", default="../Aluminum_Defect_YOLOv11/data/dataset_v5")
    parser.add_argument("--empty-dir", default="../Aluminum_Defect_YOLOv11/evaluation/empty_crops")
    parser.add_argument("--per-class", type=int, default=1)
    parser.add_argument("--empty", type=int, default=0)
    parser.add_argument("--threshold", type=float, default=0.6)
    parser.add_argument("--timeout", type=int, default=240, help="单条用例轮询上限（秒）")
    parser.add_argument("--poll", type=float, default=3.0)
    parser.add_argument("--tenant", default="default")
    parser.add_argument("--user", default="eval-bot")
    parser.add_argument("--session", default="eval-batch")
    parser.add_argument("--out", default="evaluation/quality-batch")
    parser.add_argument("--dry-run", action="store_true", help="只抽样并打印，不发起调用")
    parser.add_argument("--regenerate", metavar="DIR",
                        help="用已有 raw.json 按当前统计口径重算 summary.md 与 baseline.json（不发起调用）")
    args = parser.parse_args()

    if args.regenerate:
        target = Path(args.regenerate).resolve()
        raw_file = target / "raw.json"
        if not raw_file.is_file():
            print(f"找不到 {raw_file}", file=sys.stderr)
            return 2
        records = json.loads(raw_file.read_text(encoding="utf-8"))
        summary = summarize(records)
        (target / "summary.md").write_text(render_markdown(summary, records, args), encoding="utf-8")
        baseline_path = target / "baseline.json"
        if baseline_path.is_file():
            baseline = json.loads(baseline_path.read_text(encoding="utf-8"))
            baseline["summary"] = summary
            for case, record in zip(baseline.get("cases", []), records):
                case["gateAutoReleased"] = record.get("gateAutoReleased")
            baseline_path.write_text(json.dumps(baseline, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"已按当前口径重算：{target}/summary.md 与 baseline.json")
        return 0

    dataset = Path(args.dataset).resolve()
    image_dir = dataset / "images" / "val"
    label_dir = dataset / "labels" / "val"
    if not image_dir.is_dir():
        print(f"找不到验证集图片目录: {image_dir}", file=sys.stderr)
        return 2

    cases = stratified_sample(image_dir, label_dir, args.per_class)
    cases += empty_samples(Path(args.empty_dir).resolve(), args.empty)
    if not cases:
        print("抽样结果为空，检查数据集路径", file=sys.stderr)
        return 2

    print(f"抽样 {len(cases)} 张：")
    for case in cases:
        print(f"  - {case['path'].name}  GT={case['gt_classes'] or '空图'}  ({case['source']})")
    if args.dry_run:
        return 0

    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    batch_prefix = f"EVAL-{stamp}"
    out_dir = Path(args.out).resolve() / stamp
    out_dir.mkdir(parents=True, exist_ok=True)

    records = []
    for index, case in enumerate(cases, 1):
        print(f"[{index}/{len(cases)}] {case['path'].name} ...", flush=True)
        record = run_case(args.api, case, args, batch_prefix)
        records.append(record)
        flag = "PASS" if record.get("reviewPassed") else "FAIL"
        print(f"    -> {record.get('status')} {flag} "
              f"detect={((record.get('detect') or {}).get('total'))} "
              f"一致={record.get('numbersConsistent')} {record.get('wallSeconds')}s", flush=True)

    summary = summarize(records)
    (out_dir / "raw.json").write_text(json.dumps(records, ensure_ascii=False, indent=2), encoding="utf-8")
    (out_dir / "summary.md").write_text(render_markdown(summary, records, args), encoding="utf-8")

    baseline = {
        "generatedAt": datetime.now().isoformat(timespec="seconds"),
        "model": "qwen-max",
        "threshold": args.threshold,
        "sampling": {"perClass": args.per_class, "empty": args.empty},
        "summary": summary,
        "cases": [
            {
                "image": r["image"],
                "source": r["source"],
                "gtClasses": r["gt_classes"],
                "status": r.get("status"),
                "reviewPassed": r.get("reviewPassed"),
                "numbersConsistent": r.get("numbersConsistent"),
                "gateAutoReleased": r.get("gateAutoReleased"),
                "reportStep": r.get("reportStep"),
                "detectTotal": (r.get("detect") or {}).get("total"),
                "durationMs": r.get("durationMs"),
                "inputTokens": r.get("inputTokens"),
                "outputTokens": r.get("outputTokens"),
                "taskId": r.get("taskId"),
            }
            for r in records
        ],
    }
    (out_dir / "baseline.json").write_text(json.dumps(baseline, ensure_ascii=False, indent=2), encoding="utf-8")

    print("\n==== 汇总 ====")
    for key in ("cases", "completed", "reviewPassed", "numbersConsistent", "repairTriggered",
                "durationMeanMs", "durationP50Ms", "durationP95Ms", "inputTokensMean", "outputTokensMean"):
        print(f"  {key}: {summary[key]}")
    print(f"\n产物目录: {out_dir}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
