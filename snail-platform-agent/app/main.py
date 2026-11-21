"""FastAPI 应用入口。uvicorn 按模块路径 app.main 找到下方名为 app 的实例启动服务。"""

import logging

from fastapi import FastAPI

from app.core.config import settings      # 绝对导入，永远从 app. 起
from app.core.envelope import install_exception_handlers

# 日志按 debug 开关定级：上线前先把日志骨架立好，异常面扩大前可观测
logging.basicConfig(
    level=logging.DEBUG if settings.debug else logging.INFO,
    format="%(asctime)s %(levelname)s %(name)s %(message)s",
)
LOG = logging.getLogger("snail-agent")

# 交互式文档只在 debug 暴露：FastAPI 不读 settings.debug，
# 不显式关闭的话生产环境 /openapi.json 会把全部路由结构暴露出去。
app = FastAPI(
    title=settings.app_name,
    docs_url="/docs" if settings.debug else None,
    redoc_url="/redoc" if settings.debug else None,
    openapi_url="/openapi.json" if settings.debug else None,
)

# 统一错误出口：这一步之后，任何 AgentError/参数错误/未预期异常都返回信封
install_exception_handlers(app)


@app.get("/health")                                  # 注册 GET /health
async def health() -> dict[str, str]:                # 全项目统一 async
    # 运维探针只关心"进程活着"，不需要业务信封，保持最简
    return {"status": "ok"}
