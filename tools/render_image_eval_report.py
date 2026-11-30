#!/usr/bin/env python3
"""Render encrypted-archive offline HTML report for 5-generator image comparison eval."""

import base64
import html
import json
import mimetypes
import os
import sys
from collections import defaultdict


AXES = [
    ("non_ai_look", "Природність (не ШІ)"),
    ("skin_naturalness", "Шкіра"),
    ("facial_expression", "Вираз обличчя"),
    ("background_integration", "Інтеграція з фоном"),
    ("face_preservation", "Схожість обличчя"),
    ("scene_match", "Відповідність сцені"),
    ("anatomy", "Анатомія"),
    ("physics", "Фізика"),
]


def esc(v) -> str:
    return html.escape("" if v is None else str(v), quote=True)


def img_data_uri(path: str) -> str:
    if not path or not os.path.isfile(path):
        return ""
    mime, _ = mimetypes.guess_type(path)
    mime = mime or "image/png"
    with open(path, "rb") as f:
        b64 = base64.b64encode(f.read()).decode("ascii")
    return f"data:{mime};base64,{b64}"


def score_class(val: float) -> str:
    if val >= 4.0:
        return "good"
    if val >= 3.0:
        return "mid"
    return "bad"


def avg(vals) -> float:
    return sum(vals) / len(vals) if vals else 0.0


def render(out_dir: str, html_path: str) -> None:
    results_path = os.path.join(out_dir, "results.json")
    if not os.path.isfile(results_path):
        raise FileNotFoundError(f"Missing {results_path}")
    with open(results_path, "r", encoding="utf-8") as f:
        data = json.load(f)

    items = data.get("items", [])
    generators = data.get("generators", [])
    scenes = data.get("scenes", [])
    ref = data.get("reference", {})

    # Group stats by (generator_id, style) and by generator_id overall
    by_gs = defaultdict(list)
    by_gen = defaultdict(list)
    by_style = defaultdict(list)
    for it in items:
        by_gs[(it.get("generator"), it.get("style"))].append(it)
        by_gen[it.get("generator")].append(it)
        by_style[it.get("style")].append(it)

    def summarize(group):
        ok_items = [x for x in group if x.get("ok")]
        judged = [x for x in ok_items if (x.get("judge") or {}).get("ok")]
        non_ai = [x["judge"]["scores"]["non_ai_look"] for x in judged]
        skin = [x["judge"]["scores"]["skin_naturalness"] for x in judged]
        bg = [x["judge"]["scores"]["background_integration"] for x in judged]
        face = [x["judge"]["scores"]["face_preservation"] for x in judged]
        overall = [x["judge"]["avg_score"] for x in judged]
        secs = [x["latencySec"] for x in ok_items if isinstance(x.get("latencySec"), (int, float))]
        costs = [x["costUsd"] for x in ok_items if isinstance(x.get("costUsd"), (int, float))]
        chars = [x["promptChars"] for x in group if isinstance(x.get("promptChars"), (int, float))]
        return {
            "count": len(ok_items),
            "judged": len(judged),
            "non_ai": avg(non_ai),
            "skin": avg(skin),
            "bg": avg(bg),
            "face": avg(face),
            "overall": avg(overall),
            "sec": avg(secs),
            "cost": avg(costs),
            "chars": avg(chars),
        }

    gen_overall = {g["id"]: summarize(by_gen[g["id"]]) for g in generators if by_gen[g["id"]]}
    best_quality_id = max(gen_overall, key=lambda k: (gen_overall[k]["non_ai"], gen_overall[k]["overall"])) if gen_overall else ""
    fastest_id = min(gen_overall, key=lambda k: gen_overall[k]["sec"] or 9999) if gen_overall else ""
    cheapest_id = min(gen_overall, key=lambda k: gen_overall[k]["cost"] or 9999) if gen_overall else ""

    # Balanced score: 70% normalized quality (avg/5), 15% speed, 15% cost
    def overall_rank(gid: str) -> float:
        s = gen_overall[gid]
        if s["judged"] == 0:
            return -1.0
        q_norm = s["overall"] / 5.0
        min_sec = min((v["sec"] for v in gen_overall.values() if v["sec"] > 0), default=1.0)
        min_cost = min((v["cost"] for v in gen_overall.values() if v["cost"] > 0), default=0.01)
        sp_norm = min_sec / s["sec"] if s["sec"] > 0 else 0.0
        co_norm = min_cost / s["cost"] if s["cost"] > 0 else 0.0
        return 0.70 * q_norm + 0.15 * sp_norm + 0.15 * co_norm

    best_overall_id = max(gen_overall, key=overall_rank) if gen_overall else ""

    cur_sum = summarize(by_style.get("current_flak", []))
    new_sum = summarize(by_style.get("phone_natural", []))
    delta_non_ai = new_sum["non_ai"] - cur_sum["non_ai"]
    delta_skin = new_sum["skin"] - cur_sum["skin"]
    delta_bg = new_sum["bg"] - cur_sum["bg"]
    delta_all = new_sum["overall"] - cur_sum["overall"]

    gen_labels = {g["id"]: g.get("label", g["id"]) for g in generators}

    parts = [
        """<!DOCTYPE html>
<html lang="uk">
<head>
<meta charset="utf-8">
<title>FlaK Image Generators Eval Report</title>
<style>
  body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #0f1117; color: #e6edf3; margin: 0; padding: 24px; }
  h1, h2, h3 { margin-top: 0; }
  .wrap { max-width: 1480px; margin: 0 auto; }
  .card { background: #161b22; border: 1px solid #30363d; border-radius: 10px; padding: 16px; margin-bottom: 18px; }
  .grid4 { display: grid; grid-template-columns: repeat(auto-fit, minmax(260px, 1fr)); gap: 14px; }
  .grid2 { display: grid; grid-template-columns: repeat(auto-fit, minmax(360px, 1fr)); gap: 14px; }
  table { width: 100%; border-collapse: collapse; font-size: 13px; }
  th, td { border: 1px solid #30363d; padding: 8px 10px; text-align: left; vertical-align: top; }
  th { background: #1f2630; color: #c9d1d9; }
  .badge { display: inline-block; padding: 2px 8px; border-radius: 999px; font-size: 12px; font-weight: 600; }
  .good { background: #143d26; color: #56d364; }
  .mid { background: #3b2e13; color: #e3b341; }
  .bad { background: #491a1d; color: #f85149; }
  .muted { color: #8b949e; }
  .thumb { max-width: 240px; max-height: 320px; border-radius: 8px; border: 1px solid #30363d; display: block; margin-bottom: 8px; }
  .ref-img { max-width: 180px; border-radius: 8px; border: 1px solid #30363d; }
  pre { white-space: pre-wrap; word-break: break-word; background: #0d1117; border: 1px solid #30363d; padding: 10px; border-radius: 6px; font-size: 12px; }
  details summary { cursor: pointer; color: #58a6ff; font-size: 12px; margin-top: 6px; }
  code { background: #21262d; padding: 2px 5px; border-radius: 4px; font-size: 12px; }
</style>
</head>
<body><div class="wrap">
"""
    ]

    parts.append("<h1>Порівняння 5 генераторів фото для FlaK</h1>")
    parts.append(
        f"<p class='muted'>Суддя: <code>{esc(data.get('judgeModel'))}</code> · "
        f"Витрачено: <b>${data.get('spentUsd', 0.0):.4f}</b> / ліміт ${data.get('maxBudgetUsd', 4.0):.2f} · "
        f"Зупинка за лімітом: <b>{esc(data.get('budgetStopped'))}</b></p>"
    )

    # Top summary cards
    parts.append("<div class='grid4'>")
    parts.append(
        f"<div class='card'><h3>Найкращий за якістю</h3><p><b>{esc(gen_labels.get(best_quality_id, best_quality_id))}</b></p>"
        f"<p class='muted'>Не-ШІ вигляд: {gen_overall.get(best_quality_id, {}).get('non_ai', 0):.2f}/5 · "
        f"Загальна: {gen_overall.get(best_quality_id, {}).get('overall', 0):.2f}/5</p></div>"
    )
    parts.append(
        f"<div class='card'><h3>Найшвидший</h3><p><b>{esc(gen_labels.get(fastest_id, fastest_id))}</b></p>"
        f"<p class='muted'>Середній час: {gen_overall.get(fastest_id, {}).get('sec', 0):.2f} с</p></div>"
    )
    parts.append(
        f"<div class='card'><h3>Найдешевший</h3><p><b>{esc(gen_labels.get(cheapest_id, cheapest_id))}</b></p>"
        f"<p class='muted'>Середня вартість: ${gen_overall.get(cheapest_id, {}).get('cost', 0):.4f}/фото</p></div>"
    )
    parts.append(
        f"<div class='card'><h3>Найкращий загалом</h3><p><b>{esc(gen_labels.get(best_overall_id, best_overall_id))}</b></p>"
        f"<p class='muted'>Баланс якості (70%), швидкості (15%) та вартості (15%)</p></div>"
    )
    parts.append("</div>")

    # Style A/B comparison card
    sign = lambda x: f"+{x:.2f}" if x >= 0 else f"{x:.2f}"
    parts.append("<div class='card'><h2>Новий стиль «фото з телефону» vs поточний промпт FlaK</h2>")
    parts.append(
        f"<p>Поточний FlaK (n={cur_sum['judged']}): не-ШІ <b>{cur_sum['non_ai']:.2f}/5</b>, шкіра <b>{cur_sum['skin']:.2f}/5</b>, "
        f"фон <b>{cur_sum['bg']:.2f}/5</b>, загалом <b>{cur_sum['overall']:.2f}/5</b> ({cur_sum['chars']:.0f} симв.)</p>"
        f"<p>Новий «фото з телефону» (n={new_sum['judged']}): не-ШІ <b>{new_sum['non_ai']:.2f}/5 ({sign(delta_non_ai)})</b>, "
        f"шкіра <b>{new_sum['skin']:.2f}/5 ({sign(delta_skin)})</b>, "
        f"фон <b>{new_sum['bg']:.2f}/5 ({sign(delta_bg)})</b>, "
        f"загалом <b>{new_sum['overall']:.2f}/5 ({sign(delta_all)})</b> ({new_sum['chars']:.0f} симв.)</p>"
        "</div>"
    )

    # Reference photo card
    ref_uri = img_data_uri(os.path.join(out_dir, ref.get("file", "")))
    parts.append("<div class='card'><h2>Спільний референс обличчя</h2><div class='grid2'>")
    if ref_uri:
        parts.append(f"<div><img class='ref-img' src='{ref_uri}' alt='reference'></div>")
    parts.append(
        f"<div><p>Розмір: {esc(ref.get('width'))}x{esc(ref.get('height'))} · "
        f"Час: {ref.get('latencySec', 0):.2f} с · Вартість: ${ref.get('costUsd', 0):.4f}</p></div></div></div>"
    )

    # Summary table (Generator x Style)
    parts.append("<div class='card'><h2>Зведена таблиця (генератор × стиль)</h2><table>")
    parts.append(
        "<tr><th>Генератор</th><th>Стиль</th><th>Фото</th><th>Не-ШІ (1–5)</th><th>Шкіра</th>"
        "<th>Фон</th><th>Обличчя</th><th>Загалом (1–5)</th><th>Час (с)</th><th>Вартість ($)</th><th>Промпт (симв.)</th></tr>"
    )
    for g in generators:
        for st in ("current_flak", "phone_natural"):
            s = summarize(by_gs[(g["id"], st)])
            if s["count"] == 0 and not by_gs[(g["id"], st)]:
                continue
            parts.append(
                f"<tr><td><b>{esc(g.get('label'))}</b><br><code>{esc(g['id'])}</code></td>"
                f"<td><code>{esc(st)}</code></td>"
                f"<td>{s['count']}/{len(scenes)}</td>"
                f"<td><span class='badge {score_class(s['non_ai'])}'>{s['non_ai']:.2f}</span></td>"
                f"<td>{s['skin']:.2f}</td><td>{s['bg']:.2f}</td><td>{s['face']:.2f}</td>"
                f"<td><b>{s['overall']:.2f}</b></td>"
                f"<td>{s['sec']:.2f}</td><td>${s['cost']:.4f}</td><td>{s['chars']:.0f}</td></tr>"
            )
    parts.append("</table></div>")

    # Full comparison matrix: generator x scene x style
    by_key = {(x.get("generator"), x.get("sceneId"), x.get("style")): x for x in items}
    parts.append("<h2>Детальна матриця (генератор × сцена × стиль)</h2>")
    for g in generators:
        parts.append(f"<div class='card'><h3>{esc(g.get('label'))} (<code>{esc(g['id'])}</code>)</h3><table>")
        parts.append("<tr><th>Сцена</th><th>Поточний промпт FlaK</th><th>Стиль «фото з телефону»</th></tr>")
        for sc in scenes:
            parts.append(f"<tr><td><b>{esc(sc.get('title'))}</b><br><span class='muted'>{esc(sc.get('userRequest'))}</span></td>")
            for st in ("current_flak", "phone_natural"):
                it = by_key.get((g["id"], sc["id"], st))
                if not it:
                    parts.append("<td class='muted'>Пропущено (ліміт бюджету)</td>")
                    continue
                if not it.get("ok"):
                    parts.append(f"<td><span class='badge bad'>Помилка</span><pre>{esc(it.get('error'))}</pre></td>")
                    continue
                uri = img_data_uri(os.path.join(out_dir, it.get("file", "")))
                j = it.get("judge") or {}
                sc_map = j.get("scores") or {}
                badges = " ".join(
                    f"<span class='badge {score_class(sc_map.get(k, 0))}'>{esc(label)}: {esc(sc_map.get(k, '-'))}</span>"
                    for k, label in AXES
                )
                parts.append("<td>")
                if uri:
                    parts.append(f"<img class='thumb' src='{uri}' alt='{esc(g['id'])} {esc(sc['id'])} {esc(st)}'>")
                parts.append(
                    f"<p>Час: <b>{it.get('latencySec', 0):.2f} с</b> · Вартість: <b>${it.get('costUsd', 0):.4f}</b> · "
                    f"Промпт: {it.get('promptChars', 0)} симв. ({it.get('promptWords', 0)} слів) · "
                    f"Сер. оцінка: <b>{j.get('avg_score', 0):.2f}/5</b></p>"
                    f"<p>{badges}</p>"
                    f"<p>{esc(j.get('explanation') or j.get('error') or '')}</p>"
                    f"<details><summary>Повний промпт</summary><pre>{esc(it.get('prompt'))}</pre></details>"
                    "</td>"
                )
            parts.append("</tr>")
        parts.append("</table></div>")

    parts.append("</div></body></html>")
    with open(html_path, "w", encoding="utf-8") as f:
        f.write("".join(parts))
    print("[eval] image report rendered", flush=True)


if __name__ == "__main__":
    if len(sys.argv) < 3:
        sys.exit("Usage: render_image_eval_report.py <out_dir> <html_path>")
    render(sys.argv[1], sys.argv[2])
