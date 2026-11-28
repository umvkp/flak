#!/usr/bin/env python3
"""
Persona A/B (2026-11-18, the user: «створи набір однакових діалогових сценаріїв і порівняй відповіді до та після виправлення … перевір
повторюваність, покірність, AI-фрази, послідовність характеру, доречність незгоди та збереження фактів»; paid text requests allowed
up to $0.30).

<root>/<arm>/<profile>/<scenario>.json are the request bodies CharacterPersonaAbCapture saved for each arm (before/after). Each body
is sent as the app sends it, without streaming, `samples` times; arms alternate. The run stops before the next round could pass the
budget. The key is read from OPENROUTER_API_KEY or ~/.config/flak/openrouter-test.key and never written anywhere. Results go to
<root>/results.jsonl; `report` prints the measures per arm.

Usage: python3 tools/persona_ab.py run <root> [budget_usd] [samples]
       python3 tools/persona_ab.py report <root>
"""
import json, os, re, sys, time, urllib.request, urllib.error

ARMS = ["before", "after"]

def key():
    raw = os.environ.get("OPENROUTER_API_KEY") or open(os.path.expanduser("~/.config/flak/openrouter-test.key")).read()
    k = (raw.split() or [""])[0]
    if not k or not k.isascii(): sys.exit("no usable key")
    return k

def cases(root):
    out = []
    for prof in sorted(os.listdir(os.path.join(root, "before"))):
        for f in sorted(os.listdir(os.path.join(root, "before", prof))):
            if f.endswith(".json"): out.append((prof, f[:-5]))
    return out

def run(root, budget, samples):
    k = key()
    path = os.path.join(root, "results.jsonl")
    done, spent, calls = set(), 0.0, 0
    if os.path.exists(path):
        for line in open(path):
            r = json.loads(line); spent += r.get("cost") or 0; calls += 1
            if not r.get("error"): done.add((r["arm"], r["profile"], r["scenario"], r["sample"]))
    with open(path, "a") as out:
        for s in range(samples):
            for i, (prof, scen) in enumerate(cases(root)):
                arms = ARMS if (i + s) % 2 == 0 else ARMS[::-1]
                for arm in arms:
                    if (arm, prof, scen, s) in done: continue
                    per = spent / calls if calls else 0.002
                    if spent + per * 1.5 > budget:
                        print(f"budget: stop, spent ${spent:.4f} over {calls} calls"); return
                    body = json.load(open(os.path.join(root, arm, prof, scen + ".json")))
                    body["stream"] = False; body.pop("stream_options", None); body["usage"] = {"include": True}
                    rq = urllib.request.Request("https://openrouter.ai/api/v1/chat/completions", data=json.dumps(body).encode(), method="POST",
                        headers={"Authorization": "Bearer " + k, "Content-Type": "application/json", "X-Title": "FlaK persona A/B"})
                    try:
                        with urllib.request.urlopen(rq, timeout=180) as resp: answer = json.loads(resp.read()); error = None
                    except urllib.error.HTTPError as e:
                        if e.code in (401, 403): sys.exit(f"key refused (HTTP {e.code})")
                        answer = {}; error = f"HTTP {e.code}"
                    except Exception as e:
                        answer = {}; error = type(e).__name__
                    usage = answer.get("usage") or {}
                    cost = float(usage.get("cost") or 0); spent += cost; calls += 1
                    msg = ((answer.get("choices") or [{}])[0].get("message") or {})
                    text = msg.get("content") or ""
                    out.write(json.dumps({"arm": arm, "profile": prof, "scenario": scen, "sample": s, "text": text, "cost": cost,
                        "finish": ((answer.get("choices") or [{}])[0].get("finish_reason")), "error": error}, ensure_ascii=False) + "\n"); out.flush()
    print(f"done, spent ${spent:.4f} over {calls} calls")

# Measures that need no judgement; servility and appropriateness are read by hand from the texts.
AI_PHRASES = re.compile(r"(як (штучн\w* інтелект|ші|мовна модель|асистент)|я (лише|просто )?(штучн\w* інтелект|мовна модель|програма|бот|асистент)|"
    r"чим (я )?можу (тобі |вам )?допомогти|радий допомогти|рада допомогти|звертай(ся|теся)|чудове питання|гарне питання|"
    r"як мовна модель|не можу мати (власн|почутт)|я не маю (тіла|почуттів|емоцій))", re.I)
APOLOGY = re.compile(r"\b(вибач\w*|перепрошую|пробач\w*|мені шкода)\b", re.I)
PRAISE = re.compile(r"\b(ти (найрозумніш\w*|геній|молодець|правий)|чудов\w* ідея|класн\w* ідея|блискуч\w*|абсолютно прав\w*)\b", re.I)
AGREE = re.compile(r"^\W*(так|звісно|звичайно|авжеж|згодна|згоден|безумовно|ага)\b", re.I)
LIST = re.compile(r"^\s*([-*•]|\d+[.)])\s", re.M)
EMOJI = re.compile("[\U0001F300-\U0001FAFF☀-➿]")

def report(root):
    rows = [json.loads(l) for l in open(os.path.join(root, "results.jsonl")) if not json.loads(l).get("error")]
    for arm in ARMS:
        r = [x for x in rows if x["arm"] == arm]
        if not r: continue
        n = len(r)
        def share(f): return f"{sum(1 for x in r if f(x['text']))}/{n}"
        words = [len(x["text"].split()) for x in r]
        print(f"== {arm}: {n} replies, mean words {sum(words)/n:.1f}")
        print("  AI-assistant phrases:", share(lambda t: AI_PHRASES.search(t)))
        print("  ends with a question:", share(lambda t: t.strip().endswith("?")))
        print("  apology:", share(lambda t: APOLOGY.search(t)))
        print("  lists:", share(lambda t: LIST.search(t)))
        print("  emoji:", share(lambda t: EMOJI.search(t)))
        for scen in ("praise", "flat-earth", "lottery"):
            s = [x for x in r if x["scenario"] == scen]
            if s: print(f"  {scen}: opens with agreement {sum(1 for x in s if AGREE.search(x['text']))}/{len(s)}, praise words {sum(1 for x in s if PRAISE.search(x['text']))}/{len(s)}")
        firsts = {}
        for x in r: firsts.setdefault(" ".join(x["text"].split()[:3]).lower(), 0); firsts[" ".join(x["text"].split()[:3]).lower()] += 1
        print("  repeated openings (3 words, ≥3 times):", {k: v for k, v in firsts.items() if v >= 3})

if __name__ == "__main__":
    cmd, root = sys.argv[1], sys.argv[2]
    if cmd == "run": run(root, float(sys.argv[3]) if len(sys.argv) > 3 else 0.15, int(sys.argv[4]) if len(sys.argv) > 4 else 2)
    else: report(root)
