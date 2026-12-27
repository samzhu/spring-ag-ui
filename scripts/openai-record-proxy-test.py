import importlib.util
import http.client
import json
import threading
import time
import unittest
from pathlib import Path
from unittest.mock import patch


PROXY_PATH = Path(__file__).with_name("openai-record-proxy.py")
SPEC = importlib.util.spec_from_file_location("openai_record_proxy", PROXY_PATH)
PROXY = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PROXY)


class OpenAiRecordProxyTests(unittest.TestCase):
	class FakeResponse:
		def __init__(self, status, headers, body):
			self.status = status
			self.headers = headers
			self.body = body

		def getheaders(self):
			return self.headers

		def read1(self, size):
			chunk, self.body = self.body[:size], self.body[size:]
			return chunk

	class FakeHttpsConnection:
		responses = []
		requests = []

		def __init__(self, host, context, timeout):
			self.host = host
			self.response = self.responses.pop(0)

		def request(self, method, path, body, headers):
			self.requests.append((self.host, method, path, body, headers))

		def getresponse(self):
			return self.response

		def close(self):
			return

	def fixture_request(self, scenario):
		fixture_path = Path("src/test/resources/openai-recordings") / (scenario + ".json")
		fixture = json.loads(fixture_path.read_text(encoding="utf-8"))
		return json.loads(fixture["model"]["requestBody"])

	def encoded(self, value):
		return json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8")

	def test_accepts_actual_spring_ai_utf8_and_multiturn_requests(self):
		for scenario in ("utf8", "multi-turn"):
			self.assertTrue(PROXY.validate_body(self.encoded(self.fixture_request(scenario))), scenario)

	def test_rejects_tokens_over_the_fixed_limit(self):
		body = self.fixture_request("utf8")
		body["max_completion_tokens"] = 129
		self.assertFalse(PROXY.validate_body(self.encoded(body)))

	def test_rejects_tools_and_non_streaming_requests(self):
		body = self.fixture_request("utf8")
		body["tools"] = []
		self.assertFalse(PROXY.validate_body(self.encoded(body)))
		body = self.fixture_request("utf8")
		body["stream"] = False
		self.assertFalse(PROXY.validate_body(self.encoded(body)))

	def test_uses_only_the_fixed_https_destination(self):
		self.assertEqual("api.openai.com", PROXY.DESTINATION)
		self.assertEqual("/v1/chat/completions", PROXY.DESTINATION_PATH)
		self.assertTrue(issubclass(PROXY.QuietServer, __import__("http.server").server.HTTPServer))
		self.assertIsNotNone(PROXY.REQUEST_ID_PATTERN.fullmatch("trace-123.safe:1"))
		self.assertIsNone(PROXY.REQUEST_ID_PATTERN.fullmatch("trace id"))
		self.assertIsNone(PROXY.REQUEST_ID_PATTERN.fullmatch("x" * 129))

	def test_loopback_proxy_streams_success_and_sanitizes_non_200_then_stops(self):
		body = self.encoded(self.fixture_request("utf8"))
		sse = b"data: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}\n\ndata: [DONE]\n\n"
		self.FakeHttpsConnection.responses = [
			self.FakeResponse(200, [("Content-Type", "text/event-stream"), ("x-request-id", "safe-id"),
				("openai-version", "v1"), ("Set-Cookie", "secret-cookie")], sse),
			self.FakeResponse(401, [("Content-Type", "application/json"), ("x-request-id", "safe-error-id"),
				("Set-Cookie", "provider-secret")], b"provider error fake-key"),
		]
		self.FakeHttpsConnection.requests = []
		server = PROXY.QuietServer(("127.0.0.1", 0), PROXY.ProxyHandler)
		server.api_key = "fake-key"
		server.request_limit = 2
		server.request_count = 0
		server.completed_count = 0
		server.request_lock = threading.Lock()
		server.deadline = time.monotonic() + 30
		server.active_connection = None
		serve_thread = threading.Thread(target=server.serve_forever, daemon=True)
		serve_thread.start()
		try:
			with patch.object(PROXY.http.client, "HTTPSConnection", self.FakeHttpsConnection):
				invalid = self.proxy_post(server.server_port, body, "unsafe id")
				self.assertEqual(400, invalid.status)
				self.assertEqual(b"", invalid.read())
				first = self.proxy_post(server.server_port, body, "trace-123.safe:1")
				self.assertEqual(200, first.status)
				self.assertEqual(sse, first.read())
				self.assertEqual("safe-id", first.getheader("x-request-id"))
				self.assertIsNone(first.getheader("Set-Cookie"))
				second = self.proxy_post(server.server_port, body)
				second_body = second.read()
				self.assertEqual(401, second.status)
				self.assertEqual(b'{"error":{"type":"upstream_error","code":"OPENAI_UPSTREAM_ERROR"}}', second_body)
				self.assertNotIn(b"provider error", second_body)
				self.assertNotIn(b"fake-key", second_body)
				self.assertEqual("safe-error-id", second.getheader("x-request-id"))
				self.assertIsNone(second.getheader("Set-Cookie"))
			self.assertEqual(2, len(self.FakeHttpsConnection.requests))
			self.assertTrue(all(item[0] == "api.openai.com" and item[1] == "POST" and item[2] == "/v1/chat/completions" for item in self.FakeHttpsConnection.requests))
			self.assertTrue(all(item[4]["Authorization"] == "Bearer fake-key" for item in self.FakeHttpsConnection.requests))
			self.assertEqual("trace-123.safe:1", self.FakeHttpsConnection.requests[0][4]["X-Client-Request-Id"])
			serve_thread.join(3)
			self.assertFalse(serve_thread.is_alive())
			self.assertEqual(2, server.completed_count)
		finally:
			if serve_thread.is_alive():
				server.shutdown()
			serve_thread.join(3)
			server.server_close()

	@staticmethod
	def proxy_post(port, body, request_id=None):
		connection = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
		headers = {"Content-Type": "application/json", "Accept": "text/event-stream"}
		if request_id is not None:
			headers["X-Client-Request-Id"] = request_id
		connection.request("POST", "/v1/chat/completions", body=body, headers=headers)
		return connection.getresponse()


if __name__ == "__main__":
	unittest.main(verbosity=2)
