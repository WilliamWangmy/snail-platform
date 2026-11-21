"""错误体系与信封的单测。

技巧：不启动真实服务，用 build_app() 现场造一个只含测试路由的应用，
避免测试耦合到 main.py 里不断增长的正式路由。
"""

from fastapi import FastAPI
from fastapi.testclient import TestClient

from app.core.envelope import install_exception_handlers
from app.core.errors import (
    CODE_TO_HTTP,
    ERR_FORBIDDEN,
    ERR_INTERNAL,
    ERR_RATE_LIMITED,
    AgentError,
    JavaBusinessError,
)


def build_app() -> FastAPI:
    """测试专用应用：同样的异常处理器 + 三个会出错的端点。"""
    app = FastAPI()
    install_exception_handlers(app)

    @app.get("/boom")
    async def boom():
        # 只给错误码，不传 message：验证默认文案
        raise AgentError(ERR_RATE_LIMITED)

    @app.get("/crash")
    async def crash():
        raise RuntimeError("secret123 不应出现在响应里")

    @app.get("/items/{item_id}")
    async def item(item_id: int):
        # 类型标注 int：传 "abc" 会触发 RequestValidationError
        return {"item_id": item_id}

    return app


def test_code_to_http_full_table() -> None:
    """15 个错误码都要有 HTTP 映射（漏一个就会在运行时 fallback 到 500）。"""
    assert CODE_TO_HTTP[401] == 401
    assert CODE_TO_HTTP[ERR_FORBIDDEN] == 403
    assert CODE_TO_HTTP[40001] == 400
    assert CODE_TO_HTTP[40401] == 404
    assert CODE_TO_HTTP[40901] == 409
    assert CODE_TO_HTTP[42901] == 429
    assert CODE_TO_HTTP[42201] == 422
    assert CODE_TO_HTTP[42202] == 422
    assert CODE_TO_HTTP[50201] == 502
    assert CODE_TO_HTTP[50202] == 504
    assert CODE_TO_HTTP[50301] == 502
    assert CODE_TO_HTTP[50302] == 504
    assert CODE_TO_HTTP[50303] == 502
    assert CODE_TO_HTTP[50401] == 504
    assert CODE_TO_HTTP[ERR_INTERNAL] == 500


def test_agent_error_envelope() -> None:
    client = TestClient(build_app())
    resp = client.get("/boom")
    assert resp.status_code == 429
    assert resp.json() == {
        "code": 42901,
        "message": "请求过于频繁,请稍后再试",
        "data": None,
    }


def test_java_business_error_passthrough() -> None:
    """Java code≠0：对外 50201 + 透传 message，Java 原码留在异常属性上。"""
    app = build_app()

    @app.get("/java")
    async def java_fail():
        raise JavaBusinessError(10086, "用户不存在")

    resp = TestClient(app).get("/java")
    assert resp.status_code == 502
    body = resp.json()
    assert body["code"] == 50201
    assert body["message"] == "用户不存在"


def test_validation_error_maps_to_40001() -> None:
    client = TestClient(build_app())
    resp = client.get("/items/abc")
    assert resp.status_code == 400
    body = resp.json()
    assert body["code"] == 40001
    assert body["data"] is None
    assert "item_id" in body["message"]  # 字段级定位，前端可直接提示


def test_unexpected_error_hides_internals() -> None:
    # raise_server_exceptions=False：否则 TestClient 会把异常重新抛出，拿不到响应
    client = TestClient(build_app(), raise_server_exceptions=False)
    resp = client.get("/crash")
    assert resp.status_code == 500
    assert resp.json()["code"] == ERR_INTERNAL
    assert "secret123" not in resp.text
    assert "Traceback" not in resp.text
