"""浏览器同源入口，只连接本机 agent-runtime 的会话接口。"""
import asyncio
import os
import re
from pathlib import Path

import httpx
from starlette.applications import Starlette
from starlette.middleware import Middleware
from starlette.middleware.trustedhost import TrustedHostMiddleware
from starlette.requests import ClientDisconnect, Request
from starlette.responses import JSONResponse, StreamingResponse
from starlette.routing import Mount, Route
from starlette.staticfiles import StaticFiles

RUNTIME = f"http://127.0.0.1:{int(os.environ.get('TRIP_RUNTIME_PORT', '8766'))}"
STATIC = Path(__file__).resolve().parent / "static"


async def forward(request, body, send):
    headers = {k: request.headers[k] for k in ("accept", "content-type") if k in request.headers}
    headers["accept-encoding"] = "identity"
    # 每次请求独立管理连接，浏览器取消时也会退出两个上下文。
    timeout = httpx.Timeout(240, connect=2)
    started = False
    try:
        async with httpx.AsyncClient(trust_env=False, timeout=timeout) as client:
            async with client.stream(request.method, RUNTIME + request.scope["path"],
                                     headers=headers, content=body) as upstream:
                result = StreamingResponse(upstream.aiter_bytes(), status_code=upstream.status_code, headers={
                    "Content-Type": upstream.headers.get("content-type", "application/json"),
                    "Cache-Control": "no-store",
                })
                started = True
                await result.stream_response(send)
    except httpx.HTTPError:
        if started:
            # HTTP 状态已经发送。让浏览器识别中断，不能把半条 SSE 当作正常完成。
            raise
        error = JSONResponse({"error": "旅行助手暂时无法连接，请稍后重试。"}, status_code=502)
        await error(request.scope, request.receive, send)


async def disconnected(receive):
    while (await receive())["type"] != "http.disconnect":
        pass


class SessionAPI:
    async def __call__(self, scope, receive, send):
        request = Request(scope, receive)
        origin = request.headers.get("origin")
        site = request.headers.get("sec-fetch-site")
        if origin not in (None, "http://" + request.headers["host"]) or site not in (None, "same-origin", "none"):
            return await JSONResponse({"error": "仅允许同源请求。"}, 403)(scope, receive, send)
        sid = request.path_params.get("sid")
        if sid is not None and not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", sid):
            return await JSONResponse({"error": "无效的会话 ID。"}, 400)(scope, receive, send)
        if request.method == "POST" and request.headers.get("content-type", "").split(";")[0].strip().lower() != "application/json":
            return await JSONResponse({"error": "请使用 JSON 请求。"}, 415)(scope, receive, send)
        try:
            body = await request.body()
        except ClientDisconnect:
            return
        # 等待运行时响应头或首个事件期间也要监听断开，避免遗留后台请求。
        async with asyncio.TaskGroup() as tasks:
            relay = tasks.create_task(forward(request, body, send))
            watch = tasks.create_task(disconnected(receive))
            _, pending = await asyncio.wait((relay, watch), return_when=asyncio.FIRST_COMPLETED)
            for task in pending:
                task.cancel()


api = SessionAPI()
app = Starlette(
    middleware=[Middleware(TrustedHostMiddleware, allowed_hosts=["127.0.0.1", "localhost"])],
    max_body_size=1024 * 1024,
    routes=[
        Route("/api/health", api, methods=["GET"]),
        Route("/api/sessions", api, methods=["GET", "POST"]),
        Route("/api/sessions/{sid}", api, methods=["GET", "DELETE"]),
        Route("/api/sessions/{sid}/messages", api, methods=["POST"]),
        Route("/api/sessions/{sid}/run", api, methods=["GET", "DELETE"]),
        Route("/api/sessions/{sid}/decision", api, methods=["POST"]),
        Mount("/", StaticFiles(directory=STATIC, html=True)),
    ],
)
