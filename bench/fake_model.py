"""A canned OpenAI-compatible endpoint for the device benchmark.

It answers every chat completion with one fixed plan, so the run measures the
agent's own plumbing (model calls, dispatch and completion timing) rather than a
model's reasoning. Count one 'CALL' line per model request.
"""
import json
import os
from http.server import BaseHTTPRequestHandler, HTTPServer

PLAN = json.loads(os.environ.get("BENCH_PLAN", "{}"))
MODEL = os.environ.get("BENCH_MODEL", "local-no-inference")
PORT = int(os.environ.get("BENCH_PORT", "8080"))


class Handler(BaseHTTPRequestHandler):
    def reply(self, payload, code=200):
        body = json.dumps(payload).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path.endswith("/models"):
            self.reply({"object": "list", "data": [{"id": MODEL, "object": "model"}]})
        else:
            self.reply({"error": "not found"}, 404)

    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        if length:
            self.rfile.read(length)
        print("CALL", self.path, flush=True)
        self.reply({
            "id": "bench",
            "object": "chat.completion",
            "choices": [{"index": 0, "finish_reason": "stop",
                         "message": {"role": "assistant", "content": json.dumps(PLAN)}}],
            "usage": {"prompt_tokens": 100, "completion_tokens": 50, "total_tokens": 150},
        })

    def log_message(self, *args):
        pass


HTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
