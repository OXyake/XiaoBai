#!/usr/bin/env python3
"""公子小哥 云端对话代理（流式取首句，密钥只留在这台机器上）。

POST /chat  {"q": "...", "max_chars": 80}
  200 {"ok": true, "text": "首句...", "model": "glm-4.5-flash", "ms": 480}
GET  /health
"""
import json, os, re, sys, time, urllib.request, urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BASE = "https://open.bigmodel.cn/api/paas/v4/chat/completions"
PRIMARY = os.environ.get("ZB_MODEL", "glm-4.5-flash")
FALLBACK = os.environ.get("ZB_FALLBACK", "glm-4.6")
SYS = ("你是“公子小哥”，一个7-8岁、憨声憨气、活泼幽默的小男孩机器人。"
       "说话像小孩，口语化，不用书面语、不用分点、不用符号。"
       "最多两句话，总长不超过{limit}个字。不知道就说不知道，不要编。")
KEY = json.load(open("/root/work/xiaobai-ai/secrets/zhipu.json"))["api_key"]
END = "。！？!?；;\n"

CLEAN = [
    (re.compile(r"\*\*|__|`|#+\s*|>\s*"), ""),
    (re.compile(r"\[(.*?)\]\(.*?\)"), r"\1"),
    (re.compile(r"[\u200b-\u200f\ufe0f]"), ""),
    (re.compile(r"^[\s\-•·*]+", re.M), ""),
]


def clean(t):
    for pat, rep in CLEAN:
        t = pat.sub(rep, t)
    t = t.replace("……", "…")
    return re.sub(r"\s+", "", t).strip()


def stream_first(model, q, limit, deadline):
    body = json.dumps({
        "model": model,
        "messages": [{"role": "system", "content": SYS.format(limit=limit)},
                     {"role": "user", "content": q}],
        "max_tokens": 160, "temperature": 0.75, "stream": True,
        "thinking": {"type": "disabled"},
    }).encode()
    req = urllib.request.Request(BASE, data=body, headers={
        "Authorization": "Bearer " + KEY, "Content-Type": "application/json"})
    t0 = time.time()
    buf = ""
    with urllib.request.urlopen(req, timeout=max(1.0, min(3.5, deadline - time.time()))) as r:
        for raw in r:
            if time.time() > deadline:
                break
            s = raw.decode("utf-8", "ignore").strip()
            if not s.startswith("data:"):
                continue
            pl = s[5:].strip()
            if pl == "[DONE]":
                break
            try:
                d = json.loads(pl)
            except Exception:
                continue
            if d.get("error"):
                raise RuntimeError(str(d["error"])[:80])
            for ch in d.get("choices") or []:
                c = ((ch.get("delta") or {}).get("content")) or ""
                if c:
                    buf += c
            if len(clean(buf)) >= limit:
                break
            done = clean(buf)
            if any(p in done for p in END) and len(done) >= 8:
                break
            # 没有句末标点时，只在逗号处截断，避免半句话
            if time.time() - t0 > 2.9 and len(done) >= 10 and ("，" in done or "," in done):
                break
    out = clean(buf)
    if len(out) > limit:
        cut = max(out.rfind(p, 0, limit) for p in END)
        if cut <= 4:
            cut = max(out.rfind(p, 0, limit) for p in "，,")
        out = out[:cut + 1] if cut > 4 else out[:limit]
    # 收尾补标点，避免 TTS 拖长音
    if out and out[-1] not in "。！？!?…~～":
        out += "。"
    # 去掉“，不过它们是。”这种断在半截的尾巴
    tails = ("是", "的", "了", "在", "和", "但", "不过", "因为", "反正", "然后",
             "所以", "如果", "可能", "就", "还", "要", "会", "有", "把", "被")
    while True:
        parts = out.rstrip("。").split("，")
        if len(parts) < 2 or len(out) < 12:
            break
        last = parts[-1].rstrip("。")
        if last and last.endswith(tails) or len(last) < 4:
            out = "，".join(parts[:-1]) + "。"
        else:
            break
    return out, time.time() - t0


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def _send(self, code, obj):
        b = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_GET(self):
        if self.path.startswith("/health"):
            return self._send(200, {"ok": True, "primary": PRIMARY, "fallback": FALLBACK})
        self._send(404, {"ok": False, "err": "not_found"})

    def do_POST(self):
        if not self.path.startswith("/chat"):
            return self._send(404, {"ok": False, "err": "not_found"})
        try:
            n = int(self.headers.get("Content-Length") or 0)
            req = json.loads(self.rfile.read(n).decode("utf-8") or "{}")
        except Exception:
            return self._send(400, {"ok": False, "err": "bad_json"})
        q = (req.get("q") or "").strip()[:200]
        limit = max(12, min(120, int(req.get("max_chars") or 80)))
        if not q:
            return self._send(400, {"ok": False, "err": "empty_q"})
        global_last = ""
        t_start = time.time()
        for model in (PRIMARY, FALLBACK):
            if model == FALLBACK and time.time() - t_start > 3.0:
                break  # 主模型已经耗掉大半预算，回退也来不及了，直接让设备走本地兜底
            deadline = t_start + (3.2 if model == PRIMARY else 3.8)
            for attempt in (1, 2):
                try:
                    txt, cost = stream_first(model, q, limit, deadline)
                    if txt:
                        sys.stderr.write(f"[{model}] {cost:.2f}s {len(txt)}字 {q[:14]}→{txt[:20]}\n")
                        return self._send(200, {"ok": True, "text": txt, "model": model, "ms": int(cost * 1000)})
                    global_last = f"{model}:empty"
                    break
                except urllib.error.HTTPError as e:
                    global_last = f"{model}:{e.code}"
                    sys.stderr.write(f"[{model}] HTTP {e.code}\n")
                    if e.code == 429 and attempt == 1 and deadline - time.time() > 1.2:
                        time.sleep(0.45)
                        continue
                    break
                except Exception as e:
                    global_last = f"{model}:{type(e).__name__}"
                    sys.stderr.write(f"[{model}] FAIL {e}\n")
                    break
        self._send(200, {"ok": False, "err": global_last or "timeout"})

    def log_message(self, *a):
        pass


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8790
    srv = ThreadingHTTPServer(("0.0.0.0", port), H)
    sys.stderr.write(f"llm-proxy :{port} primary={PRIMARY} fallback={FALLBACK}\n")
    srv.serve_forever()
