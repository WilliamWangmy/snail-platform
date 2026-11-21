"""配置项加载的单测。

要点：每个用例都显式传 _env_file=None，忽略本机 .env，
保证测试结果只由"默认值 + 本用例设置的环境变量"决定，换台机器也稳定。
"""

from app.core.config import Settings


def test_defaults() -> None:
    """不设任何东西时，默认值符合方案 §4 配置清单。"""
    s = Settings(_env_file=None)
    assert s.app_name == "snail-agent"
    assert s.debug is False
    assert s.java_base_url == "http://localhost:8080"
    assert s.llm_timeout == 60
    assert s.llm_temperature_decision == 0.0
    assert s.llm_temperature_domain == 0.3
    assert s.llm_temperature_summary == 0.5
    # 防死循环与上下文的三个关键上限
    assert s.decision_max_rounds == 3
    assert s.chat_history_tokens == 4000
    assert s.tool_result_max_chars == 8000


def test_env_overrides(monkeypatch) -> None:
    """环境变量优先于默认值；类型按字段注解自动转换（字符串 -> int）。"""
    monkeypatch.setenv("JAVA_BASE_URL", "http://java.internal:8080")
    monkeypatch.setenv("AUTH_CACHE_TTL", "0")  # 0 表示关闭缓存，是合法业务值
    s = Settings(_env_file=None)
    assert s.java_base_url == "http://java.internal:8080"
    assert s.auth_cache_ttl == 0


def test_secret_is_masked() -> None:
    """密钥在 repr 里必须是 ********，原文只能通过 get_secret_value() 取出。"""
    raw = "x" * 40
    s = Settings(_env_file=None, jwt_secret=raw)
    assert raw not in repr(s)                       # 日志里不会泄漏
    assert s.jwt_secret is not None
    assert s.jwt_secret.get_secret_value() == raw   # 真正要用的地方显式取
