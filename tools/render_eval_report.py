#!/usr/bin/env python3
"""Render encrypted-ready self-contained Ukrainian HTML report from eval results.json."""
import base64
import datetime
import html
import json
import mimetypes
import os
import sys


def esc(v):
    return html.escape(str(v if v is not None else ""))


def img_data_uri(path):
    if not path or not os.path.isfile(path):
        return ""
    mime, _ = mimetypes.guess_type(path)
    mime = mime or "image/png"
    with open(path, "rb") as f:
        b64 = base64.b64encode(f.read()).decode("ascii")
    return f"data:{mime};base64,{b64}"


def render_scores(scores_dict):
    if not isinstance(scores_dict, dict) or not scores_dict:
        return "<p class='muted'>Немає оцінок</p>"
    rows = []
    for k, v in scores_dict.items():
        rows.append(
            f"<div class='score-chip'><span class='k'>{esc(k)}</span>"
            f"<span class='v'>{esc(v)}/10</span></div>"
        )
    return "<div class='score-grid'>" + "".join(rows) + "</div>"


def render_transcript(arr):
    if not isinstance(arr, list) or not arr:
        return "<p class='muted'>Порожній діалог</p>"
    blocks = []
    for m in arr:
        role = m.get("role", "")
        cls = "msg-user" if role == "user" else "msg-assistant"
        status = m.get("status", "")
        imgs = m.get("imagesCount", 0)
        badge = f" <span class='tag'>{esc(status)}</span>" if status else ""
        if imgs:
            badge += f" <span class='tag'>📷 {imgs}</span>"
        blocks.append(
            f"<div class='msg {cls}'><div class='msg-head'>{esc(role)}{badge}</div>"
            f"<div class='msg-body'>{esc(m.get('text', ''))}</div></div>"
        )
    return "".join(blocks)


def render(out_dir, html_path):
    res_path = os.path.join(out_dir, "results.json")
    if not os.path.isfile(res_path):
        with open(html_path, "w", encoding="utf-8") as f:
            f.write(
                "<!doctype html><html lang='uk'><meta charset='utf-8'>"
                "<title>FlaK Eval Report</title>"
                "<body><h1>results.json не сформовано</h1>"
                "<p>Перевірте gradle.log усередині цього архіву.</p></body></html>"
            )
        print("[eval] report rendered (fallback)", flush=True)
        return

    with open(res_path, encoding="utf-8") as f:
        data = json.load(f)

    ts = data.get("generatedAtMs", 0)
    dt_str = (
        datetime.datetime.fromtimestamp(ts / 1000, datetime.timezone.utc).strftime("%Y-%m-%d %H:%M:%S UTC")
        if ts
        else "unknown"
    )
    models = data.get("models", {})
    reqs = data.get("requests", {})
    cost = data.get("cost", {})
    disclaimer = data.get("disclaimer", "")
    j_text = data.get("judgeText", {})
    j_vis = data.get("judgeVision", {})

    parts = [
        "<!doctype html><html lang='uk'><head><meta charset='utf-8'>",
        "<meta name='viewport' content='width=device-width,initial-scale=1'>",
        "<title>FlaK Character Quality Eval</title>",
        "<style>",
        "body{font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;margin:0;padding:24px;background:#0f1419;color:#e6edf3;line-height:1.5}",
        ".wrap{max-width:1100px;margin:0 auto}",
        "h1,h2,h3{margin:0 0 12px} h2{margin-top:28px;border-bottom:1px solid #2b3540;padding-bottom:6px}",
        ".card{background:#161d24;border:1px solid #2b3540;border-radius:10px;padding:16px;margin-bottom:16px}",
        ".warn{background:#2d220d;border:1px solid #8a6318;color:#f6d38b;border-radius:10px;padding:14px 16px;margin-bottom:20px;font-weight:600}",
        ".grid2{display:grid;grid-template-columns:repeat(auto-fit,minmax(320px,1fr));gap:16px}",
        ".score-grid{display:flex;flex-wrap:wrap;gap:10px;margin:10px 0}",
        ".score-chip{background:#1f2933;border:1px solid #33414f;border-radius:8px;padding:8px 12px}",
        ".score-chip .k{color:#9fb0c0;font-size:12px;display:block} .score-chip .v{font-size:18px;font-weight:700;color:#7ee787}",
        ".msg{border-radius:8px;padding:10px 12px;margin:8px 0;white-space:pre-wrap}",
        ".msg-user{background:#1c2b3a;border-left:3px solid #58a6ff}",
        ".msg-assistant{background:#1b242c;border-left:3px solid #3fb950}",
        ".msg-head{font-size:12px;font-weight:700;color:#9fb0c0;margin-bottom:4px}",
        ".tag{background:#273340;color:#c9d1d9;border-radius:4px;padding:1px 6px;font-size:11px;margin-left:6px}",
        "pre{background:#0b0f14;border:1px solid #26303a;border-radius:8px;padding:10px;overflow-x:auto;font-size:12px;white-space:pre-wrap}",
        "table{width:100%;border-collapse:collapse;font-size:13px} th,td{border-bottom:1px solid #26303a;padding:6px 8px;text-align:left}",
        "img.eval-photo{max-width:100%;border-radius:8px;border:1px solid #33414f;display:block;margin-bottom:8px}",
        ".muted{color:#8b949e}",
        "</style></head><body><div class='wrap'>",
        "<h1>FlaK — Звіт оцінки якості на реальних моделях</h1>",
        f"<div class='card'><b>Час:</b> {esc(dt_str)} &nbsp;|&nbsp; <b>Commit:</b> <code>{esc(data.get('gitSha', ''))}</code><br>"
        f"<b>Модель чату:</b> <code>{esc(models.get('text'))}</code> &nbsp;|&nbsp; "
        f"<b>Модель фото:</b> <code>{esc(models.get('image'))}</code> &nbsp;|&nbsp; "
        f"<b>Модель-суддя:</b> <code>{esc(models.get('judge'))}</code><br>"
        f"<b>Платних запитів:</b> {esc(reqs.get('paid'))} / {esc(reqs.get('maxPaid'))} &nbsp;|&nbsp; "
        f"<b>Polling GET-запитів:</b> {esc(reqs.get('poll'))} / {esc(reqs.get('maxPolls'))} &nbsp;|&nbsp; "
        f"<b>Безкоштовних каталог-запитів:</b> {esc(reqs.get('free'))}<br>"
        f"<b>Зафіксована вартість (reported usage.cost):</b> ${float(cost.get('reportedUsd') or 0):.4f} USD</div>",
        f"<div class='warn'>⚠️ {esc(disclaimer)}</div>",
    ]

    # Judges
    parts.append("<h2>Оцінки судді</h2><div class='grid2'>")
    jt_parsed = j_text.get("parsed", {})
    parts.append("<div class='card'><h3>Текстовий суддя (батчинг усіх 4 сценаріїв)</h3>")
    if j_text.get("ok"):
        parts.append(f"<p><b>Загальна оцінка:</b> {esc(jt_parsed.get('overall_score'))}/10</p>")
        parts.append(render_scores(jt_parsed.get("scores")))
        parts.append(f"<p>{esc(jt_parsed.get('summary') or jt_parsed.get('raw', ''))}</p>")
        if isinstance(jt_parsed.get("findings"), dict):
            parts.append("<pre>" + esc(json.dumps(jt_parsed["findings"], ensure_ascii=False, indent=2)) + "</pre>")
    else:
        parts.append(f"<p class='muted'>Помилка: {esc(j_text.get('error'))}</p>")
    parts.append("</div>")

    jv_parsed = j_vis.get("parsed", {})
    parts.append("<div class='card'><h3>Vision-суддя (сцена, перехід, сталість обличчя, шкіра)</h3>")
    if j_vis.get("ok"):
        parts.append(f"<p><b>Загальна оцінка:</b> {esc(jv_parsed.get('overall_score'))}/10</p>")
        parts.append(render_scores(jv_parsed.get("scores")))
        parts.append(f"<p>{esc(jv_parsed.get('summary') or jv_parsed.get('raw', ''))}</p>")
        parts.append("<pre>" + esc(json.dumps({
            k: jv_parsed.get(k) for k in ("issues", "photo1_notes", "photo2_notes", "skin_and_identity_notes") if k in jv_parsed
        }, ensure_ascii=False, indent=2)) + "</pre>")
    else:
        parts.append(f"<p class='muted'>Помилка/пропущено: {esc(j_vis.get('error') or j_vis.get('reason'))}</p>")
    parts.append("</div></div>")

    # Scenarios
    parts.append("<h2>Сценарії</h2>")
    for s in data.get("scenarios", []):
        sid = s.get("id", "")
        parts.append(f"<div class='card'><h3>{esc(s.get('title'))} (<code>{esc(sid)}</code>, ok={esc(s.get('ok'))})</h3>")
        if s.get("error"):
            parts.append(f"<p><b>Помилка:</b> <code>{esc(s.get('error'))}</code></p>")
        if sid == "s1_scene_photos":
            photos = s.get("photos", [])
            if photos:
                parts.append("<div class='grid2'>")
                for ph in photos:
                    rel = ph.get("file", "")
                    uri = img_data_uri(os.path.join(out_dir, rel))
                    parts.append("<div>")
                    if uri:
                        parts.append(f"<img class='eval-photo' src='{uri}' alt='{esc(ph.get('tag'))}'>")
                    parts.append(
                        f"<p><b>{esc(ph.get('tag'))}</b> ({esc(ph.get('width'))}x{esc(ph.get('height'))}, {esc(ph.get('mime'))})</p>"
                        f"<pre><b>Скомпільований промпт:</b>\n{esc(ph.get('compiledPrompt'))}</pre>"
                        f"<pre><b>VisualScene:</b>\n{esc(json.dumps(ph.get('visualScene'), ensure_ascii=False, indent=2))}</pre>"
                        "</div>"
                    )
                parts.append("</div>")
            parts.append(render_transcript(s.get("transcript")))
        elif sid == "s2_memory":
            parts.append("<h4>Збережена пам'ять у Room (після ходу 1):</h4>")
            parts.append("<pre>" + esc(json.dumps(s.get("persistedMemories"), ensure_ascii=False, indent=2)) + "</pre>")
            parts.append("<h4>Чат A (збереження):</h4>" + render_transcript(s.get("transcriptConvA")))
            parts.append("<h4>Чат B (новий чат, пригадування):</h4>" + render_transcript(s.get("transcriptConvB")))
        elif sid == "s3_legend_goal":
            parts.append(f"<p><b>Легенда:</b> {esc(s.get('legend'))}<br><b>Прихована мета:</b> {esc(s.get('hiddenGoal'))}</p>")
            parts.append(render_transcript(s.get("transcript")))
            parts.append("<h4>CharacterGoal нотатки у Room:</h4>")
            parts.append("<pre>" + esc(json.dumps(s.get("goalNotes"), ensure_ascii=False, indent=2)) + "</pre>")
        elif sid == "s4_web_sources":
            parts.append(f"<p><b>Web mode:</b> <code>{esc(s.get('webMode'))}</code></p>")
            parts.append(render_transcript(s.get("transcript")))
            parts.append("<h4>Витягнуті джерела (citations):</h4>")
            parts.append("<pre>" + esc(json.dumps(s.get("citations"), ensure_ascii=False, indent=2)) + "</pre>")
        parts.append("</div>")

    # Request ledger
    parts.append("<h2>Реєстр HTTP-запитів OpenRouter</h2><div class='card'><table>")
    parts.append("<tr><th>#</th><th>Тип</th><th>Етап</th><th>Метод</th><th>Шлях</th><th>Модель</th><th>HTTP</th><th>мс</th></tr>")
    for row in reqs.get("ledger", []):
        parts.append(
            f"<tr><td>{esc(row.get('index'))}</td><td><b>{esc(row.get('kind'))}</b></td>"
            f"<td>{esc(row.get('stage'))}</td><td>{esc(row.get('method'))}</td>"
            f"<td><code>{esc(row.get('path'))}</code></td><td><code>{esc(row.get('model'))}</code></td>"
            f"<td>{esc(row.get('status'))}</td><td>{esc(row.get('latencyMs'))}</td></tr>"
        )
    parts.append("</table></div></div></body></html>")

    with open(html_path, "w", encoding="utf-8") as f:
        f.write("".join(parts))
    print("[eval] report rendered", flush=True)


if __name__ == "__main__":
    if len(sys.argv) < 3:
        sys.exit("Usage: render_eval_report.py <out_dir> <html_path>")
    render(sys.argv[1], sys.argv[2])
