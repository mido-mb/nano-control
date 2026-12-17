#!/usr/bin/env python3
"""يد نانو: طلب جلسة، لقطة، أمر واحد، لقطة جديدة.

الإعداد في tools/config.json (مش في git):
    {"project_id": "...", "api_key": "...", "code": "XXXX-XXXX-XXXX"}

الاستعمال:
    nano.py request "نفتح الإعدادات ونصلح الواي فاي"
    nano.py status
    nano.py shot                 # يحفظ آخر لقطة في tools/shots/
    nano.py tap 500 640          # إحداثيات 0..1000 من الشاشة
    nano.py swipe 500 800 500 300
    nano.py text "سلام"
    nano.py back | home | recents
    nano.py seq "tap 500 640; wait 800; tap 500 300"   # حتى 8 خطوات، لقطة وحدة في اللخر
    nano.py end

كل أمر يستنى حتى الهاتف يكمّل ويبعث لقطة جديدة، ومن بعد يطبع مسارها.
ما كاش أوامر خارج جلسة قبلها المستخدم في التطبيق.
"""
import base64, json, sys, time, urllib.parse, urllib.request
from pathlib import Path

HERE = Path(__file__).parent
CFG = json.loads((HERE / "config.json").read_text())
if not CFG.get("code"):
    sys.exit("كود الربط فارغ في tools/config.json. خوذو من التطبيق عند Mido وعمّرو أولا.")
DOC = ("https://firestore.googleapis.com/v1/projects/{project_id}"
       "/databases/(default)/documents/sessions/{code}?key={api_key}").format(
           project_id=CFG["project_id"], api_key=CFG["api_key"],
           code=urllib.parse.quote(CFG["code"]))

def get():
    try:
        with urllib.request.urlopen(DOC, timeout=10) as r:
            fields = json.load(r).get("fields", {})
    except urllib.error.HTTPError as e:
        if e.code == 404: return {}
        raise
    out = {}
    for k, v in fields.items():
        out[k] = next(iter(v.values()))
    return out

def patch(values):
    mask = "".join(f"&updateMask.fieldPaths={k}" for k in values)
    fields = {k: ({"integerValue": str(v)} if isinstance(v, int)
                  else {"stringValue": str(v)}) for k, v in values.items()}
    req = urllib.request.Request(DOC + mask, method="PATCH",
        data=json.dumps({"fields": fields}).encode(),
        headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=15) as r:
        return r.status

def save_shot(doc):
    if not doc.get("shot"):
        print("ما كانش لقطة"); return None
    d = HERE / "shots"; d.mkdir(exist_ok=True)
    p = d / f"shot-{doc.get('shotId','x')}.jpg"
    p.write_bytes(base64.b64decode(doc["shot"]))
    print(f"اللقطة: {p}  ({doc.get('shotW')}x{doc.get('shotH')}, "
          f"الشاشة {doc.get('deviceW')}x{doc.get('deviceH')}, الحالة {doc.get('cmdStatus')})")
    return p

def coord(v):
    v = int(v)
    if not 0 <= v <= 1000: sys.exit(f"إحداثية خارج 0..1000: {v}")
    return v

def command(type_, **kw):
    doc = get()
    if doc.get("state") != "active":
        sys.exit(f"ما كاش جلسة نشطة (الحالة: {doc.get('state','مجهولة')}). "
                 "ابعث طلب واستنى المستخدم يقبل في التطبيق.")
    cid = str(int(time.time() * 1000))
    patch({"cmdId": cid, "cmdType": type_,
           "cmdX": kw.get("x", 0), "cmdY": kw.get("y", 0),
           "cmdX2": kw.get("x2", 0), "cmdY2": kw.get("y2", 0),
           "cmdText": kw.get("text", "")})
    for _ in range(180):
        time.sleep(0.5)
        doc = get()
        if doc.get("doneCmdId") == cid:
            if doc.get("shotId") == cid: save_shot(doc)
            else: print(f"الأمر كمل بلا لقطة جديدة (الحالة: {doc.get('cmdStatus')}). جرّب shot.")
            return
        if doc.get("state") == "ended":
            if type_ == "end": print("الجلسة خلصت واللقطة تتمسحت من الوسيط."); return
            sys.exit(f"الجلسة خلصت: {doc.get('cmdStatus')}")
    sys.exit("الهاتف ما ردش في الوقت.  بالاك الجلسة تقطعت ولا الهاتف طفا.")

def main():
    a = sys.argv[1:]
    if not a: sys.exit(__doc__)
    cmd, rest = a[0], a[1:]
    if cmd == "request":
        if get().get("state") == "active":
            sys.exit("كاين جلسة خدامة أصلاً. خلّصها بـend قبل ما تطلب وحدة جديدة، وإلا الهاتف يعلّق.")
        patch({"state": "requested", "requestId": str(int(time.time()*1000)),
               "requestNote": " ".join(rest), "requestedAt": int(time.time()*1000),
               "shot": "", "cmdId": "", "doneCmdId": ""})
        print("الطلب تبعث. استنى المستخدم يقبل في التطبيق، ومن بعد nano.py status")
    elif cmd == "status":
        d = get()
        print({k: v for k, v in d.items() if k != "shot"} or "ما كانش وثيقة بعد")
        if d.get("shot"): save_shot(d)
    elif cmd == "shot": command("shot")
    elif cmd == "tap": command("tap", x=coord(rest[0]), y=coord(rest[1]))
    elif cmd == "swipe": command("swipe", x=coord(rest[0]), y=coord(rest[1]),
                                 x2=coord(rest[2]), y2=coord(rest[3]))
    elif cmd == "text": command("text", text=" ".join(rest))
    elif cmd in ("back", "home", "recents"): command(cmd)
    elif cmd == "seq":
        spec = " ".join(rest)
        steps = [s.strip() for s in spec.split(";") if s.strip()]
        if not steps or len(steps) > 8: sys.exit("seq: من خطوة حتى ثمانية")
        for s in steps:
            p = s.split()
            if p[0] == "tap": [coord(v) for v in p[1:3]]
            elif p[0] == "swipe": [coord(v) for v in p[1:5]]
            elif p[0] == "wait":
                if not 0 <= int(p[1]) <= 5000: sys.exit("wait حتى 5000ms")
            elif p[0] not in ("back", "home", "recents"):
                sys.exit(f"خطوة مجهولة في seq: {p[0]} (الكتابة تبقى بأمر text وحدها)")
        command("seq", text=spec)
    elif cmd == "end": command("end")
    else: sys.exit(f"أمر مجهول: {cmd}")

if __name__ == "__main__":
    main()
