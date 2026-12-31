"""网页入口的离线测试。运行时 HTTP 响应由 MockTransport 提供。"""
import asyncio
import unittest
from unittest.mock import patch

import httpx
from starlette.testclient import TestClient

from server import app

ORIGIN = "http://127.0.0.1:8765"
SESSION = "/api/sessions/" + "a" * 32


def mock_runtime(handler):
    client = httpx.AsyncClient(transport=httpx.MockTransport(handler))
    return patch("server.httpx.AsyncClient", return_value=client)


class ProxyTest(unittest.TestCase):
    def test_status_body_and_header_boundary(self):
        def respond(request):
            self.assertEqual(str(request.url), "http://127.0.0.1:8766" + SESSION + "/decision")
            self.assertEqual(request.method, "POST")
            self.assertEqual(request.content, b'{"choice":"cancel"}')
            self.assertEqual(request.headers["content-type"], "application/json")
            for header in ("cookie", "authorization", "origin", "x-forwarded-for"):
                self.assertNotIn(header, request.headers)
            return httpx.Response(409, json={"error": "报价已过期"}, headers={"Set-Cookie": "secret=x"})

        with TestClient(app, base_url=ORIGIN) as client, mock_runtime(respond):
            response = client.post(SESSION + "/decision?ignored=true", content=b'{"choice":"cancel"}',
                                   headers={"Origin": ORIGIN, "Cookie": "id=1", "Authorization": "secret",
                                            "Content-Type": "application/json", "X-Forwarded-For": "untrusted"})
            self.assertEqual(response.status_code, 409)
            self.assertEqual(response.json(), {"error": "报价已过期"})
            self.assertNotIn("set-cookie", response.headers)
            self.assertEqual(response.headers["cache-control"], "no-store")

    def test_recovery_and_discard_forward_only_the_session_run(self):
        def respond(request):
            self.assertEqual(request.url.path, SESSION + "/run")
            if request.method == "GET":
                return httpx.Response(200, json={"run_id": "one", "text": "杭州"})
            self.assertEqual(request.method, "DELETE")
            self.assertEqual(request.read(), b'{"version":2,"run_id":"one"}')
            return httpx.Response(204)

        with TestClient(app, base_url=ORIGIN) as client, mock_runtime(respond):
            self.assertEqual(client.get(SESSION + "/run").json()["run_id"], "one")
        with TestClient(app, base_url=ORIGIN) as client, mock_runtime(respond):
            response = client.request("DELETE", SESSION + "/run", content=b'{"version":2,"run_id":"one"}',
                                      headers={"Content-Type": "application/json"})
            self.assertEqual(response.status_code, 204)

    def test_rejects_untrusted_origins_and_unlisted_routes(self):
        with TestClient(app, base_url=ORIGIN) as client, patch("server.httpx.AsyncClient") as runtime:
            for origin in ("null", "https://example.org", "http://127.0.0.1:8000"):
                self.assertEqual(client.post("/api/sessions", json={}, headers={"Origin": origin}).status_code, 403)
            self.assertEqual(client.delete(SESSION, headers={"Sec-Fetch-Site": "cross-site"}).status_code, 403)
            self.assertEqual(client.get("/api/sessions", headers={"Host": "example.org"}).status_code, 400)
            self.assertEqual(client.post(SESSION + "/decision", content=b"{}").status_code, 415)
            self.assertEqual(client.get("/api/sessions/%3Fbad").status_code, 400)
            self.assertEqual(client.get("/api/admin").status_code, 404)
            self.assertEqual(client.get("/server.py").status_code, 404)
            self.assertEqual(client.post("/api/health", json={}).status_code, 405)
            runtime.assert_not_called()

    def test_teaching_event_is_forwarded_without_rewriting(self):
        body = b'{"text":"hello","version":0,"observe":true}'
        event = b'data: {"type":"observation","observation":{"phase":"route"}}\n\n'

        def respond(request):
            self.assertEqual(request.read(), body)
            return httpx.Response(200, content=event, headers={"Content-Type": "text/event-stream"})

        with TestClient(app, base_url=ORIGIN) as client, mock_runtime(respond):
            result = client.post(SESSION + "/messages", content=body, headers={"Content-Type": "application/json"})
            self.assertEqual(result.content, event)
            self.assertEqual(client.get("/observe.js").status_code, 200)

    def test_offline_runtime(self):
        def fail(request):
            raise httpx.ConnectError("private details")

        with TestClient(app, base_url=ORIGIN) as client, mock_runtime(fail):
            response = client.get("/api/health")
            self.assertEqual(response.status_code, 502)
            self.assertNotIn("private details", response.json()["error"])


class StreamTest(unittest.IsolatedAsyncioTestCase):
    async def test_first_event_arrives_before_end_and_disconnect_closes_upstream(self):
        first_event = b'data: {"type":"token","text":"Hi"}\n\n'
        closed = asyncio.Event()
        incoming = asyncio.Queue()
        incoming.put_nowait({"type": "http.request", "body": b"{}"})
        outgoing = []

        class EventStream(httpx.AsyncByteStream):
            async def __aiter__(self):
                yield first_event
                await asyncio.Event().wait()  # 后续事件暂时不返回

            async def aclose(self):
                closed.set()

        def respond(request):
            return httpx.Response(200, headers={"Content-Type": "text/event-stream"}, stream=EventStream())

        async def send(message):
            outgoing.append(message)
            if message.get("body") == first_event:
                incoming.put_nowait({"type": "http.disconnect"})

        scope = {"type": "http", "method": "POST", "path": SESSION + "/messages",
                 "headers": [(b"host", b"127.0.0.1:8765"), (b"content-type", b"application/json")]}
        with mock_runtime(respond):
            await asyncio.wait_for(app(scope, incoming.get, send), timeout=2)
        self.assertEqual(outgoing[0]["status"], 200)
        self.assertEqual(dict(outgoing[0]["headers"])[b"content-type"], b"text/event-stream")
        self.assertEqual(outgoing[1]["body"], first_event)
        self.assertTrue(outgoing[1]["more_body"])
        self.assertTrue(closed.is_set())


if __name__ == "__main__":
    unittest.main()
