#!/usr/bin/env python3
"""Behaviour eval report (refactor Stage 2.3): results.json of BehaviorEvalCapture -> one self-contained HTML page.

Usage: render_behavior_eval_report.py <out dir with results.json> <report.html>
Every reply is shown next to its deterministic checks and the judge's score, so the owner reads the replies, not only the numbers.
"""
import html
import json
import sys
from collections import defaultdict


def esc(value):
    return html.escape(str(value if value is not None else ""))


def main(out_dir, target):
    with open(f"{out_dir}/results.json", encoding="utf-8") as f:
        data = json.load(f)
    results = data.get("results", [])

    summary = defaultdict(lambda: {"runs": 0, "passed": 0, "scores": [], "usd": 0.0, "ms": []})
    for r in results:
        s = summary[r["model"]]
        s["runs"] += 1
        s["passed"] += 1 if r.get("passed") else 0
        s["usd"] += r.get("usd", 0.0)
        for t in r.get("turns", []):
            j = t.get("judge") or {}
            if isinstance(j.get("score"), (int, float)) and j["score"] > 0:
                s["scores"].append(j["score"])
            s["ms"].append(t.get("ms", 0))

    rows = []
    for model, s in summary.items():
        avg = sum(s["scores"]) / len(s["scores"]) if s["scores"] else None
        ms = sorted(s["ms"])
        median = ms[len(ms) // 2] / 1000 if ms else 0
        rows.append(
            f"<tr><td>{esc(model)}</td><td>{s['passed']}/{s['runs']}</td><td>{'%.2f' % avg if avg else '—'}</td>"
            f"<td>{median:.1f} с</td><td>${s['usd']:.3f}</td></tr>"
        )

    cards = []
    for r in results:
        turns = []
        for t in r.get("turns", []):
            checks = "".join(
                f"<li class='{'ok' if c['ok'] else 'bad'}'>{'✓' if c['ok'] else '✗'} {esc(c['kind'])} <code>{esc(c['pattern'])}</code></li>"
                for c in t.get("checks", [])
            )
            j = t.get("judge") or {}
            judge = f"<p class='judge'>Суддя: <b>{esc(j.get('score', '—'))}</b> — {esc(j.get('reason', j.get('error', '')))}</p>" if j else ""
            calls = ", ".join(f"{esc(c['kind'])} {c['ms'] / 1000:.1f} с" for c in t.get("calls", []))
            turns.append(
                f"<div class='turn'><p class='user'>{esc(t.get('user'))}</p><p class='reply'>{esc(t.get('reply')) or '<i>порожньо</i>'}</p>"
                f"<ul>{checks}</ul>{judge}<p class='meta'>{t.get('ms', 0) / 1000:.1f} с · виклики: {calls}</p></div>"
            )
        error = f"<p class='bad'>Помилка: {esc(r['error'])}</p>" if r.get("error") else ""
        cards.append(
            f"<section class='{'pass' if r.get('passed') else 'fail'}'><h3>{esc(r['scenario'])} · {esc(r.get('title'))}</h3>"
            f"<p class='meta'>{esc(r['model'])} · прогін {r.get('run')} · місцевий час {esc(r.get('localTime'))} · ${r.get('usd', 0):.4f}</p>"
            f"{error}{''.join(turns)}</section>"
        )

    page = f"""<!doctype html><html lang="uk"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Поведінковий eval</title><style>
:root{{--bg:#fff;--fg:#1d1d1f;--muted:#6e6e73;--line:#e5e5ea;--ok:#1a7f37;--bad:#c62828;--card:#f7f7f9}}
@media (prefers-color-scheme:dark){{:root{{--bg:#111;--fg:#eee;--muted:#999;--line:#333;--ok:#4caf50;--bad:#ef5350;--card:#1b1b1d}}}}
body{{background:var(--bg);color:var(--fg);font:15px/1.5 -apple-system,system-ui,sans-serif;margin:0 auto;max-width:900px;padding:16px}}
table{{border-collapse:collapse;width:100%}}td,th{{border-bottom:1px solid var(--line);padding:6px;text-align:left}}
section{{background:var(--card);border-left:4px solid var(--ok);border-radius:8px;margin:14px 0;padding:10px 14px}}
section.fail{{border-left-color:var(--bad)}}.meta{{color:var(--muted);font-size:13px}}.user{{color:var(--muted)}}
.reply{{white-space:pre-wrap}}.ok{{color:var(--ok)}}.bad{{color:var(--bad)}}ul{{margin:4px 0;padding-left:18px}}code{{font-size:12px;word-break:break-all}}
.turn{{border-top:1px solid var(--line);padding-top:6px}}
</style></head><body>
<h1>Поведінковий eval</h1>
<p class="meta">Витрачено ${data.get('spentUsd', 0):.3f} з ${data.get('budgetUsd', 0)} · суддя {esc(data.get('judgeModel') or 'немає')}
{' · <b class="bad">зупинено бюджетом</b>' if data.get('stoppedByBudget') else ''}</p>
<table><tr><th>Модель</th><th>Пройдено</th><th>Суддя, сер.</th><th>Медіана ходу</th><th>Вартість</th></tr>{''.join(rows)}</table>
<p class="meta">Вирішальні — автоматичні перевірки (✓/✗). Оцінка судді лише допоміжна: читайте самі відповіді.</p>
{''.join(cards)}
</body></html>"""
    with open(target, "w", encoding="utf-8") as f:
        f.write(page)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
