"""admin 서비스 설정: 환경변수에서 읽는다. 계정 · 세션 키는 Secret으로 주입한다."""
import os
from dataclasses import dataclass

MIN_SESSION_SECRET_BYTES = 32


class SettingsError(Exception):
    pass


@dataclass(frozen=True)
class AdminSettings:
    username: str
    password: str
    session_secret: str
    session_ttl_seconds: int
    cookie_secure: bool
    actions_enabled: bool
    app_env: str


def _flag(name: str, default: bool) -> bool:
    raw = os.environ.get(name)
    if raw is None or raw.strip() == "":
        return default
    value = raw.strip().lower()
    if value in ("true", "1", "yes", "on"):
        return True
    if value in ("false", "0", "no", "off"):
        return False
    raise SettingsError(f"{name}은 true 또는 false여야 해요: {raw!r}")


def _required(name: str) -> str:
    value = os.environ.get(name, "")
    if not value:
        raise SettingsError(f"{name} 환경변수가 필요해요")
    return value


def load_settings() -> AdminSettings:
    session_secret = _required("ADMIN_SESSION_SECRET")
    if len(session_secret.encode("utf-8")) < MIN_SESSION_SECRET_BYTES:
        raise SettingsError(f"ADMIN_SESSION_SECRET은 {MIN_SESSION_SECRET_BYTES}바이트 이상이어야 해요")
    return AdminSettings(
        username=_required("ADMIN_USERNAME"),
        password=_required("ADMIN_PASSWORD"),
        session_secret=session_secret,
        session_ttl_seconds=int(os.environ.get("ADMIN_SESSION_TTL_SECONDS", str(8 * 60 * 60))),
        # 클러스터는 HTTPS(Route)라 기본값은 Secure. 로컬 http에서만 false로 둔다.
        cookie_secure=_flag("ADMIN_COOKIE_SECURE", True),
        # 부하 · 장애 버튼(접속 폭증 · 방 죽이기 등)은 시연 때만 켠다.
        actions_enabled=_flag("ADMIN_ACTIONS_ENABLED", False),
        app_env=os.environ.get("APP_ENV", "local"),
    )
