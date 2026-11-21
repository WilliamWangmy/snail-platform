"""响应信封与全局异常处理。

对外 HTTP 响应统一为 {code, message, data}：
- 成功：code=0，data 为业务数据
- 失败：data=None，code/message 见方案 §5.2

业务代码不直接构造响应体：要么 return 数据（由路由包一层 ok），
要么 raise（由这里统一转信封）。
"""

import logging

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException as StarletteHTTPException

from app.core.errors import (
    CODE_TO_MESSAGE,
    ERR_BAD_REQUEST,
    ERR_INTERNAL,
    AgentError,
)

LOG = logging.getLogger("snail-agent")


def ok(data=None) -> dict:
    """成功信封。data=None 时序列化为 null，列表给 []，空串给 ""（方案 §5 通用约定）。"""
    return {"code": 0, "message": "ok", "data": data}


def fail(code: int, message: str) -> dict:
    """失败信封：失败一律 data=None。"""
    return {"code": code, "message": message, "data": None}


def install_exception_handlers(app: FastAPI) -> None:
    """把四类异常的转换逻辑挂到 FastAPI 应用上。

    注册顺序无关紧要，匹配靠异常类型；AgentError 的子类
    （JavaBusinessError/AuthExpiredError）会自动命中基类处理器。
    """

    @app.exception_handler(AgentError)
    async def _handle_agent_error(request: Request, exc: AgentError) -> JSONResponse:
        # 业务错误属预期内：warning 级别，带 path 便于定位是哪个接口
        LOG.warning(
            "agent_error code=%s path=%s message=%s",
            exc.code,
            request.url.path,
            exc.message,
        )
        return JSONResponse(
            status_code=exc.http_status,
            content=fail(exc.code, exc.message),
        )

    @app.exception_handler(RequestValidationError)
    async def _handle_validation_error(
        request: Request, exc: RequestValidationError
    ) -> JSONResponse:
        # FastAPI 默认返回 422 + {"detail": [...]}，与我们的契约不符，必须改写。
        # 取第一条错误拼成"字段: 原因"，前端可以直接展示。
        first = exc.errors()[0]
        loc = first.get("loc", ())
        field = ".".join(str(part) for part in loc[1:])  # 去掉首段的 body/query/path
        msg = str(first.get("msg", "参数不合法"))
        message = f"{field}: {msg}" if field else msg
        return JSONResponse(
            status_code=400,
            content=fail(ERR_BAD_REQUEST, message),
        )

    @app.exception_handler(StarletteHTTPException)
    async def _handle_http_error(
        request: Request, exc: StarletteHTTPException
    ) -> JSONResponse:
        # 兜底：未匹配的路由 404、框架内部抛的 HTTPException 也走同一信封，
        # 避免前端既看到 {code,...} 又看到 {"detail": ...} 两种形状。
        return JSONResponse(
            status_code=exc.status_code,
            content=fail(exc.status_code, str(exc.detail)),
        )

    @app.exception_handler(Exception)
    async def _handle_unexpected(request: Request, exc: Exception) -> JSONResponse:
        # 未预期异常：日志留完整堆栈（trace 号在分册 05 接入），
        # 但响应绝不能带堆栈、SQL、密钥等内部信息。
        LOG.exception("unhandled_error path=%s", request.url.path)
        return JSONResponse(
            status_code=500,
            content=fail(ERR_INTERNAL, CODE_TO_MESSAGE[ERR_INTERNAL]),
        )
