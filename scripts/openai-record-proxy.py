#!/usr/bin/env python3
"""從 loopback 轉送受限的 OpenAI Chat Completions request。"""

import argparse
import getpass
import http.client
import json
import os
import re
import ssl
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, HTTPServer


DESTINATION = "api.openai.com"
DESTINATION_PATH = "/v1/chat/completions"
MODEL = "gpt-4.1-mini"
MAX_BODY = 8192
MAX_MESSAGE_CHARS = 1200
MAX_TOTAL_CHARS = 2400
REQUEST_HEADERS = {"content-type", "accept", "x-client-request-id"}
RESPONSE_HEADERS = {"content-type", "cache-control", "x-request-id", "openai-version"}
REQUEST_ID_PATTERN = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:-]{0,127}\Z")


def validate_body(raw):
	if len(raw) > MAX_BODY:
		return False
	try:
		body = json.loads(raw.decode("utf-8"))
	except (UnicodeDecodeError, json.JSONDecodeError):
		return False
	if not isinstance(body, dict) or set(body) - {"model", "messages", "stream", "max_completion_tokens", "stream_options"}:
		return False
	if body.get("model") != MODEL or body.get("stream") is not True:
		return False
	messages = body.get("messages")
	if not isinstance(messages, list) or not 1 <= len(messages) <= 4:
		return False
	total = 0
	for message in messages:
		if not isinstance(message, dict) or set(message) != {"role", "content"}:
			return False
		if message.get("role") not in {"system", "user", "assistant"}:
			return False
		content = message.get("content")
		if not isinstance(content, str) or not content or len(content) > MAX_MESSAGE_CHARS:
			return False
		total += len(content)
	if total > MAX_TOTAL_CHARS:
		return False
	limit = body.get("max_completion_tokens")
	stream_options = body.get("stream_options")
	return (isinstance(limit, int) and not isinstance(limit, bool) and 1 <= limit <= 128
			and isinstance(stream_options, dict) and stream_options == {"include_usage": True})


class QuietServer(HTTPServer):
	allow_reuse_address = False

	def take_request(self):
		with self.request_lock:
			if self.request_count >= self.request_limit or time.monotonic() >= self.deadline:
				return False
			self.request_count += 1
			return True

	def complete_request(self):
		with self.request_lock:
			self.completed_count += 1
			if self.request_count >= self.request_limit and self.completed_count >= self.request_count:
				threading.Thread(target=self.shutdown, daemon=True).start()


class ProxyHandler(BaseHTTPRequestHandler):
	protocol_version = "HTTP/1.1"
	server_version = ""
	sys_version = ""

	def log_message(self, _format, *_args):
		return

	def send_empty(self, status):
		self.send_response(status)
		self.send_header("Content-Length", "0")
		self.send_header("Connection", "close")
		self.end_headers()
		self.close_connection = True

	def do_POST(self):
		if self.path != DESTINATION_PATH:
			self.send_empty(404)
			return
		request_id = self.headers.get("X-Client-Request-Id")
		if request_id is not None and REQUEST_ID_PATTERN.fullmatch(request_id) is None:
			self.send_empty(400)
			return
		length = self.headers.get("Content-Length")
		if length is None or not length.isdecimal() or int(length) > MAX_BODY:
			self.send_empty(400)
			return
		raw = self.rfile.read(int(length))
		if len(raw) != int(length) or not validate_body(raw):
			self.send_empty(400)
			return
		if not self.server.take_request():
			self.send_empty(429)
			return
		headers = {"Authorization": "Bearer " + self.server.api_key, "Content-Type": "application/json"}
		for name, value in self.headers.items():
			if name.lower() in REQUEST_HEADERS:
				headers[name] = value
		connection = http.client.HTTPSConnection(DESTINATION, context=ssl.create_default_context(), timeout=60)
		self.server.active_connection = connection
		try:
			connection.request("POST", DESTINATION_PATH, body=raw, headers=headers)
			response = connection.getresponse()
			self.send_response(response.status)
			for name, value in response.getheaders():
				if name.lower() in RESPONSE_HEADERS and (response.status == 200 or name.lower() != "content-type"):
					self.send_header(name, value)
			if response.status != 200:
				safe_error = b'{"error":{"type":"upstream_error","code":"OPENAI_UPSTREAM_ERROR"}}'
				self.send_header("Content-Type", "application/json")
				self.send_header("Content-Length", str(len(safe_error)))
				self.send_header("Connection", "close")
				self.end_headers()
				self.wfile.write(safe_error)
				self.close_connection = True
				return
			self.send_header("Transfer-Encoding", "chunked")
			self.send_header("Connection", "close")
			self.end_headers()
			while True:
				chunk = response.read1(1024)
				if not chunk:
					break
				self.wfile.write((format(len(chunk), "x") + "\r\n").encode("ascii"))
				self.wfile.write(chunk)
				self.wfile.write(b"\r\n")
			self.wfile.write(b"0\r\n\r\n")
		except (OSError, http.client.HTTPException, ssl.SSLError, TimeoutError):
			self.close_connection = True
		finally:
			connection.close()
			self.server.active_connection = None
			self.server.complete_request()


def main():
	parser = argparse.ArgumentParser(description="啟動無日誌且有請求數和時間上限的 loopback 轉送器。")
	parser.add_argument("--key-env", metavar="NAME", help="從指定環境變數讀取 API key")
	parser.add_argument("--max-requests", type=int, default=3)
	parser.add_argument("--lifetime-seconds", type=int, default=600)
	args = parser.parse_args()
	if not 1 <= args.max_requests <= 3 or not 30 <= args.lifetime_seconds <= 1800:
		parser.error("max-requests 必須介於 1 到 3，lifetime-seconds 必須介於 30 到 1800")
	if args.key_env:
		api_key = os.environ.get(args.key_env, "")
	else:
		api_key = getpass.getpass("請輸入 OpenAI API key（輸入不會顯示）：")
	if not api_key or "\r" in api_key or "\n" in api_key:
		print("需要有效的 API key。", file=sys.stderr)
		return 2

	server = QuietServer(("127.0.0.1", 0), ProxyHandler)
	server.api_key = api_key
	server.request_limit = args.max_requests
	server.request_count = 0
	server.completed_count = 0
	server.request_lock = threading.Lock()
	server.deadline = time.monotonic() + args.lifetime_seconds
	server.active_connection = None
	server.shutdown_timer = threading.Timer(args.lifetime_seconds, expire_server, args=(server,))
	server.shutdown_timer.daemon = True
	server.shutdown_timer.start()
	print("http://127.0.0.1:{}/v1/chat/completions".format(server.server_port), flush=True)
	try:
		server.serve_forever(poll_interval=0.2)
	finally:
		server.shutdown_timer.cancel()
		server.server_close()
		server.api_key = None
	return 0


def expire_server(server):
	connection = server.active_connection
	if connection is not None:
		connection.close()
	server.shutdown()

if __name__ == "__main__":
	raise SystemExit(main())
