#!/usr/bin/env python3
"""
Refactor Stage 2.4 (STAGE2_TEST_PLAN_2026-12-11 § 4.4): the photo eval's report.

  python3 tools/render_photo_eval_sheet.py <out_dir> <arm_dir> [<arm_dir> ...]

Each <arm_dir> is one PhotoEvalCapture run (results.json + photos/). Writes into <out_dir>:
  sheet.html  — blind: per scene and repeat the arms' photos side by side, in a random order, under neutral names (X/Y), with no
                prompt, no score and no file name that tells the arm. The owner chooses here first.
  key.html    — opens the sheet: which side was which arm, the judge's scores, the prompts the app sent, per-arm averages and cost.
  sheet/      — the photos under random names.
Stdlib only; reads nothing from the network.
"""
import html, json, os, random, shutil, sys

SCORES = ["real_photo", "skin", "pose", "likeness", "anatomy", "light", "scene"]
TITLES = {"real_photo": "реальне фото", "skin": "шкіра", "pose": "поза", "likeness": "схожість", "anatomy": "анатомія", "light": "світло", "scene": "сцена"}

CSS = """
:root{--bg:#fafaf9;--fg:#1c1917;--muted:#78716c;--card:#fff;--line:#e7e5e4}
@media (prefers-color-scheme:dark){:root{--bg:#1c1917;--fg:#f5f5f4;--muted:#a8a29e;--card:#292524;--line:#44403c}}
body{margin:0;padding:16px;background:var(--bg);color:var(--fg);font:15px/1.45 system-ui,sans-serif}
h1{font-size:20px}h2{font-size:16px;margin:28px 0 8px}.muted{color:var(--muted)}
.row{display:grid;grid-template-columns:repeat(auto-fit,minmax(260px,1fr));gap:12px}
figure{margin:0;background:var(--card);border:1px solid var(--line);border-radius:10px;padding:8px}
figure img{width:100%;height:auto;border-radius:6px;display:block}
figcaption{font-weight:600;margin-top:6px}.fail{padding:40px 8px;text-align:center;color:var(--muted)}
table{border-collapse:collapse;margin:8px 0}td,th{border:1px solid var(--line);padding:4px 8px;text-align:center}
pre{white-space:pre-wrap;font-size:12px;background:var(--card);border:1px solid var(--line);padding:8px;border-radius:6px}
"""


def page(title, body):
    return f"<!doctype html><html lang=uk><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>{html.escape(title)}</title><style>{CSS}</style></head><body>{body}</body></html>"


def load(arm_dir):
    with open(os.path.join(arm_dir, "results.json"), encoding="utf-8") as f:
        data = json.load(f)
    data["_dir"] = arm_dir
    return data


def avg(values):
    values = [v for v in values if isinstance(v, (int, float)) and v > 0]
    return sum(values) / len(values) if values else None


def main():
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    out, arms = sys.argv[1], [load(d) for d in sys.argv[2:]]
    sheet_dir = os.path.join(out, "sheet")
    os.makedirs(sheet_dir, exist_ok=True)
    rnd = random.SystemRandom()
    scenes = arms[0]["scenes"]
    repeats = max(a.get("repeats", 1) for a in arms)
    by = {(a["arm"], r["scene"], r["repeat"]): r for a in arms for r in a["results"]}
    letters = "XYZW"

    choice = " чи ".join([", ".join(letters[:len(arms) - 1]), letters[len(arms) - 1]]) if len(arms) > 1 else letters[0]
    blind, key = ["<h1>Фото: сліпе порівняння</h1><p class=muted>Для кожної сцени оберіть кращий знімок (" + choice + "). Порядок випадковий у кожному рядку. Потім відкрийте key.html.</p>"], []
    for s in scenes:
        for n in range(1, repeats + 1):
            order = arms[:]
            rnd.shuffle(order)
            cells, mapping = [], []
            for i, a in enumerate(order):
                r = by.get((a["arm"], s["id"], n))
                letter = letters[i]
                if r and r.get("ok") and r.get("file"):
                    ext = os.path.splitext(r["file"])[1]
                    name = "%016x%s" % (rnd.getrandbits(64), ext)
                    shutil.copyfile(os.path.join(a["_dir"], r["file"]), os.path.join(sheet_dir, name))
                    cells.append(f"<figure><img loading=lazy src='sheet/{name}' alt='{letter}'><figcaption>{letter}</figcaption></figure>")
                else:
                    cells.append(f"<figure><div class=fail>немає фото</div><figcaption>{letter}</figcaption></figure>")
                mapping.append((letter, a, r))
            blind.append(f"<h2>{html.escape(s['title'])} · {n}</h2><p class=muted>«{html.escape(s['request'])}»</p><div class=row>{''.join(cells)}</div>")
            rows = []
            for letter, a, r in mapping:
                j = (r or {}).get("judge") or {}
                scores = "".join(f"<td>{j.get(k, '–')}</td>" for k in SCORES)
                rows.append(f"<tr><th>{letter}</th><td>{html.escape(a['arm'])}</td>{scores}<td style='text-align:left'>{html.escape(str(j.get('note') or (r or {}).get('error') or ''))}</td></tr>")
            head = "".join(f"<th>{TITLES[k]}</th>" for k in SCORES)
            prompts = "".join(f"<p><b>{html.escape(a['arm'])}</b></p><pre>{html.escape((r or {}).get('prompt') or '—')}</pre>" for _, a, r in mapping)
            key.append(f"<h2>{html.escape(s['title'])} · {n}</h2><table><tr><th></th><th>гілка</th>{head}<th>суддя</th></tr>{''.join(rows)}</table><details><summary>промпти</summary>{prompts}</details>")

    summary = ["<table><tr><th>гілка</th><th>git</th><th>фото</th>" + "".join(f"<th>{TITLES[k]}</th>" for k in SCORES) + "<th>$</th></tr>"]
    for a in arms:
        ok = [r for r in a["results"] if r.get("ok")]
        cells = []
        for k in SCORES:
            v = avg([(r.get("judge") or {}).get(k) for r in ok])
            cells.append(f"<td>{'%.2f' % v if v else '–'}</td>")
        summary.append(f"<tr><td>{html.escape(a['arm'])}</td><td>{html.escape((a.get('gitSha') or '')[:8])}</td><td>{len(ok)}/{len(a['results'])}</td>{''.join(cells)}<td>{a.get('spentUsd', 0):.2f}</td></tr>")
    summary.append("</table><p class=muted>Суддя лише радить; вирішує ваш вибір на sheet.html.</p>")

    with open(os.path.join(out, "sheet.html"), "w", encoding="utf-8") as f:
        f.write(page("Фото: сліпе порівняння", "".join(blind)))
    with open(os.path.join(out, "key.html"), "w", encoding="utf-8") as f:
        f.write(page("Фото: ключ", "<h1>Ключ і оцінки судді</h1>" + "".join(summary) + "".join(key)))
    print("[eval] sheet rows=%d arms=%d" % (len(scenes) * repeats, len(arms)))


if __name__ == "__main__":
    main()
