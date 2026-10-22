"""Reads a FlaK backup's data.json: characters' chats after a time, photo prompts with what uses her hands, state, memory, coffee."""
import json, sys, datetime, re

path, since = sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else "2026-10-22 05:08"
d = json.load(open(path))
t0 = datetime.datetime.strptime(since, "%Y-%m-%d %H:%M").timestamp() * 1000
chars = {c["id"]: c for c in d["Character"]}
convs = {c["id"]: c for c in d["Conversation"]}
coffee = re.compile(r"(?i)\b(кав[аиуоіею]\w*|coffee|капучин\w*|латте|еспресо|cup|чашк\w*|tea\b|чай\w*)")
hands = re.compile(r"(?i)\b(hand|hands|arm|arms|holding|holds|held|рук\w*|тримає)\b")

def ts(ms): return datetime.datetime.fromtimestamp(ms / 1000).strftime("%m-%d %H:%M:%S")

print("CHARACTERS")
for c in d["Character"]:
    print(" ", c["id"][:8], c["name"], "| text", c.get("textModel"), "| image", c.get("imageModel"), "| instructions", len(c.get("instructions") or ""))
print("\nSTATE")
for st in d["CharacterState"]:
    name = chars.get(st["characterId"], {}).get("name")
    s = json.loads(st.get("state") or "{}")
    print(" ", name, "mood:", s.get("mood"), "irritation:", s.get("irritation"), "stress:", s.get("stress"), "updated:", ts(st.get("updated", 0)))
    for stc in s.get("stances", []):
        print("    stance", stc.get("kind"), "|", stc.get("topic"), "|", stc.get("position"), "| chat", (stc.get("conversationId") or "")[:8] or "OWN", "| src", stc.get("source"), "| upd", ts(stc.get("updated", 0)))
    print("    relationship:", st.get("relationship"))
print("\nMEMORY")
for m in d["MemoryRecord"]:
    print(" ", m.get("ownerType"), chars.get(m.get("ownerId"), {}).get("name"), m.get("type"), m.get("status"), "|", m.get("content"))
print("\nOPEN LOOPS")
for o in d["OpenLoop"]:
    print(" ", chars.get(o.get("characterId"), {}).get("name"), o.get("status"), "|", o.get("summary"))
print("\nCONVERSATIONS")
for c in d["Conversation"]:
    msgs = [m for m in d["Message"] if m["conversationId"] == c["id"]]
    print(" ", c["id"][:8], c.get("type"), chars.get(c.get("ownerId"), {}).get("name"), c.get("title"), "| messages", len(msgs), "| last", ts(max([m["created"] for m in msgs], default=0)))
print("\nTRANSCRIPTS AFTER", since)
for c in d["Conversation"]:
    msgs = sorted([m for m in d["Message"] if m["conversationId"] == c["id"] and m["created"] >= t0], key=lambda m: m["created"])
    if not msgs: continue
    print("\n==== chat", c["id"][:8], chars.get(c.get("ownerId"), {}).get("name"), c.get("title"))
    for m in msgs:
        meta = json.loads(m.get("meta") or "{}")
        flags = []
        if meta.get("outOfCharacter"): flags.append("OUT_OF_ROLE:" + str(meta.get("outOfCharacter")))
        if m.get("images") and m["images"] != "[]": flags.append("PHOTO")
        if meta.get("imageFailure"): flags.append("PHOTO_FAILED")
        text = (m.get("text") or "").replace("\n", " / ")
        print(ts(m["created"]), m["role"][:4], m.get("model", "")[-28:], " ".join(flags), "|", text[:600])
        if coffee.search(text) and m["role"] == "assistant": print("      ^^ COFFEE/CUP:", coffee.findall(text))
        v = meta.get("visual") or {}
        if v.get("prompt"):
            print("      PROMPT:", v["prompt"].replace("\n", " ⏎ ")[:3000])
            for k in ("posture", "activity", "composition", "takenBy", "photoType"):
                if v.get(k): print("      ", k, ":", v.get(k))
            print("      HAND words:", hands.findall(v["prompt"]))
