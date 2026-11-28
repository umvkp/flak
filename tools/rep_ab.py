#!/usr/bin/env python3
"""
REP-06 A/B (docs/AUDIT_2026-10-23.md § 12; the user, 2026-10-24: «Дозволяю платний A/B REP-06 до $0,05: ті самі репліки Анюші
й Галі з новим і старим механізмом повторів, порівняй тексти відповідей»).

Each case is a moment of a real chat of a backup, captured by CharacterRequestCapture twice — with RepeatedWords of 8.0.6
(old) and of 8.0.7 (new): the two bodies differ only in the «Repeated words» part. Every body is sent as the app sends it,
except without streaming. Cases go round by round (both arms of every case, then the next sample), the arm order alternates,
and the run stops before the next round could pass the budget. The API key is read from OPENROUTER_API_KEY or asked without
echo; only its first word is used and it is never written anywhere. Results: <dir>/results.jsonl.

Usage: python3 tools/rep_ab.py app/build/rep-ab [budget_usd] [samples]
"""
import getpass, json, os, sys, time, urllib.request, urllib.error

def main():
    root = sys.argv[1]
    budget = float(sys.argv[2]) if len(sys.argv) > 2 else 0.05
    samples = int(sys.argv[3]) if len(sys.argv) > 3 else 2
    raw = os.environ.get("OPENROUTER_API_KEY") or getpass.getpass("OpenRouter API key (hidden): ")
    key = (raw.split() or [""])[0]
    if not key or not key.isascii():
        sys.exit("No usable key: paste only the key, then Enter.")
    def clean(text):
        return str(text).replace(key, "sk-…")
    cases = sorted(int(d) for d in os.listdir(os.path.join(root, "new")) if d.isdigit())
    out_path = os.path.join(root, "results.jsonl")
    done, spent, calls = set(), 0.0, 0
    if os.path.exists(out_path):
        for line in open(out_path):
            r = json.loads(line); spent += r.get("cost") or 0; calls += 1
            if not r.get("error"): done.add((r["case"], r["arm"], r["sample"]))  # a failed request is asked again
    with open(out_path, "a") as out:
        for s in range(samples):
            for k, c in enumerate(cases):
                arms = ["old", "new"] if (k + s) % 2 == 0 else ["new", "old"]
                todo = [a for a in arms if (c, a, s) not in done]
                if not todo: continue
                per_call = spent / calls if calls else 0.004
                if spent + per_call * len(todo) * 1.3 > budget:
                    print(f"budget: stop before case {c} sample {s}, spent ${spent:.4f}"); return
                for arm in todo:
                    body = json.load(open(os.path.join(root, arm, str(c), "00-reply.json")))
                    body["stream"] = False
                    body.pop("stream_options", None)
                    body["usage"] = {"include": True}
                    rq = urllib.request.Request("https://openrouter.ai/api/v1/chat/completions", data=json.dumps(body).encode(), method="POST",
                        headers={"Authorization": "Bearer " + key, "Content-Type": "application/json", "X-Title": "FlaK REP A/B"})
                    t0 = time.time()
                    try:
                        with urllib.request.urlopen(rq, timeout=180) as resp: answer = json.loads(resp.read())
                        error = None
                    except urllib.error.HTTPError as e:
                        if e.code in (401, 403):  # the key is refused: every other request would be refused too
                            sys.exit(f"OpenRouter не прийняв ключ (HTTP {e.code}): нічого не надіслано й не списано. Перевір ключ на openrouter.ai/keys і запусти ще раз.")
                        answer = {}; error = clean(f"HTTP {e.code}: {e.read()[:300]!r}")
                    except Exception as e:
                        answer = {}; error = clean(type(e).__name__)
                    usage = answer.get("usage") or {}
                    cost = float(usage.get("cost") or 0)
                    spent += cost; calls += 1
                    msg = (answer.get("choices") or [{}])[0].get("message") or {}
                    row = {"case": c, "arm": arm, "sample": s, "model": body.get("model"), "ms": int((time.time() - t0) * 1000),
                           "provider": answer.get("provider"), "prompt_tokens": usage.get("prompt_tokens"),
                           "completion_tokens": usage.get("completion_tokens"), "cost": cost, "error": error,
                           "text": msg.get("content"), "tool_calls": [t.get("function", {}).get("name") for t in msg.get("tool_calls") or []]}
                    out.write(json.dumps(row, ensure_ascii=False) + "\n"); out.flush()
                    print(f"case {c} {arm} s{s}: {row['ms']} ms, ${cost:.5f}, total ${spent:.4f}" + (f", {error}" if error else ""))
    print(f"done, spent ${spent:.4f}")

if __name__ == "__main__":
    main()
