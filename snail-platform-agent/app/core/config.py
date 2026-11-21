"""全局配置。

≈ Spring Boot 的 @ConfigurationProperties：
- 字段 = 配置项，字段名小写下划线对应同名大写环境变量
- 取值优先级：环境变量 > .env 文件 > 字段默认值

全项目只允许从这里取配置，禁止业务代码里出现 os.getenv()。
"""

from pathlib import Path

from pydantic import SecretStr  # 密钥专用类型：repr/日志里只显 ********
from pydantic_settings import BaseSettings, SettingsConfigDict

# 以"本文件位置"反推项目根目录：config.py 在 app/core/ 下，往上三层就是根。
# 这样无论从哪个目录启动进程，.env 都能被正确找到。
BASE_DIR = Path(__file__).resolve().parent.parent.parent


class Settings(BaseSettings):
    """全部配置项。新增配置只在这里加字段。"""

    # ---------------- 应用 ----------------
    app_name: str = "snail-agent"   # 服务名，用于 FastAPI title
    debug: bool = False             # 调试开关：控制日志级别，并决定 /docs 是否暴露

    # ---------------- 鉴权 ----------------
    # 与 Java 端 SNAIL_JWT_SECRET 同值；None = 尚未配置，鉴权中间件会拒绝所有业务请求
    jwt_secret: SecretStr | None = None
    # /me 身份与权限快照的缓存秒数；0 = 每请求回源 Java（牺牲性能换实时性）
    auth_cache_ttl: int = 60

    # ---------------- Java 后端 ----------------
    java_base_url: str = "http://localhost:8080"  # Java 根路径（无 context-path）
    java_timeout_connect: float = 3.0             # 建连超时（秒）
    java_timeout_read: float = 30.0               # 读超时（秒）

    # ---------------- 自有持久化 ----------------
    mysql_url: str | None = None                  # mysql+asyncmy://.../snail_agent
    redis_url: str = "redis://localhost:6379/0"   # 与 Java 共用实例，键加 agent: 前缀隔离
    qdrant_url: str = "http://localhost:6333"     # 向量库地址

    # ---------------- 大模型 ----------------
    llm_base_url: str | None = None               # OpenAI 兼容端点
    llm_api_key: SecretStr | None = None
    llm_model: str | None = None
    llm_timeout: int = 60                         # 单次调用超时（秒），超时转 50302
    # 温度按角色分层：决策要稳定可复现，领域回答略灵活，总结更自然
    llm_temperature_decision: float = 0.0         # 路由/充分性判断
    llm_temperature_domain: float = 0.3           # user/workflow/stats/knowledge
    llm_temperature_summary: float = 0.5          # 总结 Agent

    # ---------------- Embedding（向量化） ----------------
    # 主厂商不提供 embeddings 时配第二端点
    embedding_base_url: str | None = None
    embedding_key: SecretStr | None = None
    embedding_model: str | None = None
    embedding_dim: int = 1024                     # 向量维度，必须与 Qdrant collection 一致

    # ---------------- 运行约束（防死循环/防超时） ----------------
    rate_limit_per_min: int = 30      # 每用户每分钟推理请求上限
    decision_max_rounds: int = 3      # 决策 Agent 最大轮次，超限强制总结
    agent_tool_budget: int = 6        # 单个 Agent 工具调用次数上限
    run_timeout: int = 180            # 单次问答全链路超时（秒）
    chat_history_turns: int = 10      # 拼历史上下文的最大轮数
    chat_history_tokens: int = 4000   # 拼历史上下文的最大 token 数（整条丢弃，不切半条）
    tool_result_max_chars: int = 8000  # 工具结果进模型前的字符上限（超出截断并标记 truncated）

    # ---------------- 知识库 ----------------
    kb_top_k: int = 5                 # 每次检索返回的片段数
    kb_min_score: float = 0.3         # 相似度下限，低于此分数视为无命中

    # ---------------- 文件 ----------------
    file_max_mb: int = 20             # 单文件大小上限（MB）
    file_ttl: int = 7200              # 解析文本在 Redis 的保留秒数（2 小时）
    file_inject_chars: int = 50000    # 注入模型的文件文本字符上限

    # 配置来源声明：
    # - env_file 指向项目根 .env（按文件位置锚定，不依赖启动目录）
    # - 环境变量天然优先于文件
    # - extra="ignore"：.env 里多出的键（比如给 docker-compose 用的）不报错
    model_config = SettingsConfigDict(
        env_file=BASE_DIR / ".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )


# 模块级单例：全项目 import 同一份配置对象。
# 注意：测试里要构造"不同配置"，用 Settings(_env_file=None, **overrides)，不要改这个单例。
settings = Settings()
