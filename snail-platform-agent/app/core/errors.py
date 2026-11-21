"""错误体系：全项目唯一的错误码常量表 + 异常类型。

设计原则：
1. 错误码是跨端契约（方案 §5.2 表），只在这里定义，禁止业务代码写裸数字；
2. 业务代码只 raise AgentError 并给错误码，HTTP 状态码由 CODE_TO_HTTP 统一换算，
   避免"同一种错误在不同接口回不同 HTTP 状态"；
3. 对外响应只由 app/core/envelope.py 生产；本模块只管"错误是什么"。
"""

# ============================================================
# 错误码常量（与方案 §5.2 一一对应）
# 命名 ERR_<语义>，值是给前端/日志看的契约码，不要随意改动
# ============================================================
ERR_UNAUTHORIZED = 401        # 未认证/伪造/过期/已吊销 token
ERR_FORBIDDEN = 403           # 无功能权限（agent:* 入口码缺失）
ERR_BAD_REQUEST = 40001       # 参数校验失败
ERR_NOT_FOUND = 40401         # 资源不存在或越权（不暴露存在性）
ERR_SESSION_BUSY = 40901      # 会话已有进行中的回答
ERR_RATE_LIMITED = 42901      # 触发限流
ERR_FILE_UNSUPPORTED = 42201  # 文件类型/大小不支持
ERR_FILE_PARSE_FAILED = 42202  # 文件解析失败
ERR_JAVA_BUSINESS = 50201     # Java 业务错误（信封 code≠0）透传
ERR_JAVA_UNREACHABLE = 50202  # Java 超时/不可达
ERR_LLM_ERROR = 50301         # LLM 调用错误
ERR_LLM_TIMEOUT = 50302       # 单次 LLM 调用超时
ERR_VECTOR_ERROR = 50303      # 向量库错误
ERR_RUN_TIMEOUT = 50401       # 全链路超时
ERR_INTERNAL = 50001          # 未预期异常

# ============================================================
# 错误码 -> HTTP 状态码
# 只在"流开始前"生效；SSE 流一旦开始，HTTP 状态码不再变化，
# 错误以 error 事件下发（方案 §5.2 末尾约定），那部分在分册 14 处理。
# ============================================================
CODE_TO_HTTP: dict[int, int] = {
    ERR_UNAUTHORIZED: 401,
    ERR_FORBIDDEN: 403,
    ERR_BAD_REQUEST: 400,
    ERR_NOT_FOUND: 404,
    ERR_SESSION_BUSY: 409,
    ERR_RATE_LIMITED: 429,
    ERR_FILE_UNSUPPORTED: 422,
    ERR_FILE_PARSE_FAILED: 422,
    ERR_JAVA_BUSINESS: 502,
    ERR_JAVA_UNREACHABLE: 504,
    ERR_LLM_ERROR: 502,
    ERR_LLM_TIMEOUT: 504,
    ERR_VECTOR_ERROR: 502,
    ERR_RUN_TIMEOUT: 504,
    ERR_INTERNAL: 500,
}

# ============================================================
# 错误码 -> 默认文案
# 前端直接展示 message，所以文案要"说人话"；调用方可以传更具体的 message 覆盖
# ============================================================
CODE_TO_MESSAGE: dict[int, str] = {
    ERR_UNAUTHORIZED: "登录状态无效,请重新登录",
    ERR_FORBIDDEN: "无权限访问",
    ERR_BAD_REQUEST: "参数不合法",
    ERR_NOT_FOUND: "资源不存在",
    ERR_SESSION_BUSY: "当前会话有正在进行的回答,请稍候",
    ERR_RATE_LIMITED: "请求过于频繁,请稍后再试",
    ERR_FILE_UNSUPPORTED: "仅支持 pdf/docx/txt/md,单文件不超过 20MB",
    ERR_FILE_PARSE_FAILED: "文件解析失败",
    ERR_JAVA_BUSINESS: "业务服务返回错误",
    ERR_JAVA_UNREACHABLE: "业务服务暂时不可用,请稍后再试",
    ERR_LLM_ERROR: "模型服务异常,请稍后再试",
    ERR_LLM_TIMEOUT: "模型响应超时,请稍后再试",
    ERR_VECTOR_ERROR: "知识库服务异常,请稍后再试",
    ERR_RUN_TIMEOUT: "处理超时,请简化问题后重试",
    ERR_INTERNAL: "服务内部错误",
}


class AgentError(Exception):
    """业务异常基类：业务代码的唯一 raise 对象。

    用法：
        raise AgentError(ERR_NOT_FOUND, "会话不存在")

    注意文案里不要拼用户输入或内部细节（防注入、防信息泄漏）。
    """

    def __init__(
        self,
        code: int,
        message: str | None = None,       # 不给就用该码的默认文案
        http_status: int | None = None,   # 一般不给，由 CODE_TO_HTTP 换算
    ) -> None:
        self.code = code
        self.message = message or CODE_TO_MESSAGE.get(code, CODE_TO_MESSAGE[ERR_INTERNAL])
        self.http_status = http_status or CODE_TO_HTTP.get(code, 500)
        super().__init__(self.message)


class JavaBusinessError(AgentError):
    """Java 返回信封 code≠0。

    对外统一报 50201 + 透传 Java 的 message；
    Java 原始 code 留在属性上，供日志排查。
    """

    def __init__(self, java_code: int, message: str) -> None:
        self.java_code = java_code
        super().__init__(ERR_JAVA_BUSINESS, message)


class AuthExpiredError(AgentError):
    """Java 侧返回 HTTP 401：token 已失效（含被吊销）。

    调用方需要先删 /me 缓存，再抛出；对外就是标准 401 文案。
    """

    def __init__(self) -> None:
        super().__init__(ERR_UNAUTHORIZED)


class JavaForbiddenError(Exception):
    """Java 侧返回 HTTP 403：功能权限不足。

    这不是链路错误，不需要对外错误码——由工具层捕获后降级成
    {"denied": true, ...} 交给 Agent 继续作答（方案 §5.7）。
    所以它不继承 AgentError，防止被全局处理器转成 403 响应。
    """

    def __init__(self, endpoint: str) -> None:
        self.endpoint = endpoint
        super().__init__(f"Java 403 at {endpoint}")
