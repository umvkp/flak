#!/usr/bin/env python3
"""
Brief reasoning A/B (docs/AUDIT_2026-10-23.md § 8; the user, 2026-10-24: «порівняй none і low на 40 запитах», up to $0.05).

Sends each captured CHARACTER_SCENE_BRIEF request (BriefCorpusCapture: the exact body the app builds) to OpenRouter twice,
reasoning effort "none" and "low", in alternating order, and stops before the next pair could pass the budget. Only the
reasoning effort differs from the app's request. The API key is read from OPENROUTER_API_KEY or asked without echo; it is
never written anywhere. Results: <dir>/results.jsonl.

Usage: python3 tools/brief_ab.py app/build/brief-ab [budget_usd] [arm ...]
Arms: none, low (effort) or capN (reasoning.max_tokens N, e.g. cap1000). With arms given, only the requests already in
results.jsonl are sent, one call each, into results_<arms>.jsonl (the user, 2026-10-24: «ті самі 11 запитів … max_tokens 1000»).
"""
import getpass, json, os, sys, time, urllib.request, urllib.error

def main():
    root = sys.argv[1]
    budget = float(sys.argv[2]) if len(sys.argv) > 2 else 0.05
    extra = sys.argv[3:]
    raw = os.environ.get("OPENROUTER_API_KEY") or getpass.getpass("OpenRouter API key (hidden): ")
    # Only the key itself (2026-10-24: text typed after it in the same field went into the header and the error showed the key).
    key = (raw.split() or [""])[0]
    if not key or not key.isascii():
        sys.exit("No usable key: paste only the key, then Enter.")
    def clean(text):
        return str(text).replace(key, "sk-…")
    corpus = json.load(open(os.path.join(root, "corpus.json")))
    req_dir = os.path.join(root, "requests")
    # Refused and delivered alternate, so a run cut by the budget stays balanced.
    refused = [i for i, e in enumerate(corpus) if e["outcome"] == "REFUSED"]
    delivered = [i for i, e in enumerate(corpus) if e["outcome"] != "REFUSED"]
    order = [x for pair in zip(refused, delivered) for x in pair] + refused[len(delivered):] + delivered[len(refused):]
    out_path = os.path.join(root, "results.jsonl")
    if extra:
        # The same requests as the first run, in its order.
        seen = []
        for line in open(out_path):
            n = json.loads(line)["n"]
            if n not in seen: seen.append(n)
        order = seen
        out_path = os.path.join(root, "results_" + "_".join(extra) + ".jsonl")
    done = set()
    spent = 0.0
    if os.path.exists(out_path):
        for line in open(out_path):
            r = json.loads(line); done.add((r["n"], r["arm"])); spent += r.get("cost") or 0
    pairs = 0
    with open(out_path, "a") as out:
        for k, n in enumerate(order):
            path = os.path.join(req_dir, "%02d.json" % n)
            if not os.path.exists(path): continue
            arms = extra or (["none", "low"] if k % 2 == 0 else ["low", "none"])
            if all((n, a) in done for a in arms): continue
            per_pair = spent / pairs if pairs else 0.0015 * len(arms) / 2
            if spent + per_pair * 1.3 > budget:
                print(f"budget: stop before request {n}, spent ${spent:.4f}"); break
            for arm in arms:
                if (n, arm) in done: continue
                body = json.load(open(path))
                body["reasoning"] = {"max_tokens": int(arm[3:])} if arm.startswith("cap") else {"effort": arm}
                body["usage"] = {"include": True}
                data = json.dumps(body).encode()
                rq = urllib.request.Request("https://openrouter.ai/api/v1/chat/completions", data=data, method="POST",
                    headers={"Authorization": "Bearer " + key, "Content-Type": "application/json", "X-Title": "FlaK brief A/B"})
                t0 = time.time()
                try:
                    with urllib.request.urlopen(rq, timeout=120) as resp: answer = json.loads(resp.read())
                    error = None
                except urllib.error.HTTPError as e:
                    answer = {}; error = clean(f"HTTP {e.code}: {e.read()[:300]!r}")
                except Exception as e:
                    answer = {}; error = clean(type(e).__name__)
                ms = int((time.time() - t0) * 1000)
                usage = answer.get("usage") or {}
                cost = float(usage.get("cost") or 0)
                spent += cost
                choice = (answer.get("choices") or [{}])[0].get("message") or {}
                row = {"n": n, "arm": arm, "outcome": corpus[n]["outcome"], "text": corpus[n]["text"], "ms": ms,
                       "provider": answer.get("provider"), "prompt_tokens": usage.get("prompt_tokens"),
                       "completion_tokens": usage.get("completion_tokens"),
                       "reasoning_tokens": (usage.get("completion_tokens_details") or {}).get("reasoning_tokens"),
                       "cost": cost, "content": choice.get("content"), "error": error}
                out.write(json.dumps(row, ensure_ascii=False) + "\n"); out.flush()
                print(f"#{n:02d} {arm:4} {ms:6d} ms ${cost:.5f} total ${spent:.4f} {'ERROR ' + error if error else ''}")
            pairs += 1
    print(f"done: spent ${spent:.4f}")

if __name__ == "__main__":
    main()
