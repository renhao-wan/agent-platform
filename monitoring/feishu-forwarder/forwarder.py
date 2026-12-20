#!/usr/bin/env python3
"""Alertmanager webhook -> 飞书自定义机器人 告警转发器。

只用 Python 标准库，作为独立小容器运行（不塞进平台进程——告警系统必须独立于被监控对象）。
环境变量：
  FEISHU_WEBHOOK_URL     飞书群自定义机器人 webhook 地址（必填；为空时返回 503，Alertmanager 会重试）
  FEISHU_WEBHOOK_SECRET  机器人安全设置开启「签名校验」时填的密钥（可选）
  FEISHU_WEBHOOK_KEYWORD 机器人安全设置开启「自定义关键词」时填的关键词（可选，放在消息开头）
  FORWARDER_PORT         监听端口，默认 9095
"""
import base64
import hashlib
import hmac
import json
import os
import time
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

WEBHOOK_URL = os.environ.get("FEISHU_WEBHOOK_URL", "").strip()
WEBHOOK_SECRET = os.environ.get("FEISHU_WEBHOOK_SECRET", "").strip()
WEBHOOK_KEYWORD = os.environ.get("FEISHU_WEBHOOK_KEYWORD", "").strip()
PORT = int(os.environ.get("FORWARDER_PORT", "9095") or "9095")
MAX_TEXT_CHARS = 3800


def log(message):
    print(time.strftime("%Y-%m-%d %H:%M:%S"), message, flush=True)


def gen_sign(timestamp, secret):
    """飞书自定义机器人签名：key = timestamp + "\\n" + secret，对空消息做 HMAC-SHA256 后 Base64。"""
    string_to_sign = "{}\n{}".format(timestamp, secret)
    digest = hmac.new(string_to_sign.encode("utf-8"), digestmod=hashlib.sha256).digest()
    return base64.b64encode(digest).decode("utf-8")


def format_message(payload):
    status = str(payload.get("status", "firing")).upper()
    alerts = payload.get("alerts") or []
    lines = []
    if WEBHOOK_KEYWORD:
        lines.append(WEBHOOK_KEYWORD)
    lines.append("[{}] 平台告警（{} 条）".format(status, len(alerts)))
    for alert in alerts:
        labels = alert.get("labels") or {}
        annotations = alert.get("annotations") or {}
        alert_status = str(alert.get("status", payload.get("status", "firing"))).upper()
        name = labels.get("alertname", "unknown")
        severity = labels.get("severity", "unknown")
        summary = annotations.get("summary", "")
        description = annotations.get("description", "")
        lines.append("- [{}] {} ({}) {}".format(alert_status, name, severity, summary))
        if description:
            lines.append("  " + description)
        if alert.get("startsAt"):
            lines.append("  开始时间: " + str(alert.get("startsAt")))
    text = "\n".join(lines)
    if len(text) > MAX_TEXT_CHARS:
        text = text[:MAX_TEXT_CHARS] + "\n…(已截断)"
    return text


def build_body(text):
    body = {"msg_type": "text", "content": {"text": text}}
    if WEBHOOK_SECRET:
        timestamp = str(int(time.time()))
        body["timestamp"] = timestamp
        body["sign"] = gen_sign(timestamp, WEBHOOK_SECRET)
    return body


def post_to_feishu(body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        WEBHOOK_URL,
        data=data,
        headers={"Content-Type": "application/json; charset=utf-8"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=10) as response:
        raw = response.read().decode("utf-8", errors="replace")
        status = response.status
    parsed = None
    try:
        parsed = json.loads(raw)
    except ValueError:
        pass
    if isinstance(parsed, dict):
        code = parsed.get("code", parsed.get("StatusCode"))
        if code not in (None, 0):
            return False, "feishu rejected: " + raw[:300]
    return 200 <= status < 300, raw[:300]


class Handler(BaseHTTPRequestHandler):
    def _send(self, status, payload):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/healthz":
            self._send(200, {"status": "ok"})
        else:
            self._send(404, {"error": "not found"})

    def do_POST(self):
        if self.path != "/webhook":
            self._send(404, {"error": "not found"})
            return
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length > 0 else b""
        try:
            payload = json.loads(raw.decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            self._send(400, {"error": "invalid json"})
            return
        if not WEBHOOK_URL:
            log("FEISHU_WEBHOOK_URL is not configured; alert dropped")
            self._send(503, {"error": "FEISHU_WEBHOOK_URL is not configured"})
            return
        text = format_message(payload)
        try:
            ok, detail = post_to_feishu(build_body(text))
        except Exception as exc:  # 网络错误：返回 502 让 Alertmanager 重试
            log("post to feishu failed: " + str(exc))
            self._send(502, {"error": str(exc)})
            return
        if not ok:
            log("feishu responded with error: " + detail)
            self._send(502, {"error": detail})
            return
        log("forwarded alert status={} alerts={}".format(payload.get("status"), len(payload.get("alerts") or [])))
        self._send(200, {"status": "ok"})

    def log_message(self, fmt, *args):
        log(fmt % args)


if __name__ == "__main__":
    log("feishu forwarder listening on :{} (webhook configured={}, sign={}, keyword={})".format(
        PORT, bool(WEBHOOK_URL), bool(WEBHOOK_SECRET), bool(WEBHOOK_KEYWORD)))
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
