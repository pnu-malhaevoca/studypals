"""config.py 단위 테스트."""
import pytest

from config import SettingsError, load_settings

SECRET = "test-only-admin-session-secret-0123456789"


@pytest.fixture
def base_env(monkeypatch: pytest.MonkeyPatch) -> pytest.MonkeyPatch:
    for name in ("ADMIN_COOKIE_SECURE", "ADMIN_ACTIONS_ENABLED", "ADMIN_SESSION_TTL_SECONDS", "APP_ENV"):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setenv("ADMIN_USERNAME", "admin")
    monkeypatch.setenv("ADMIN_PASSWORD", "pw")
    monkeypatch.setenv("ADMIN_SESSION_SECRET", SECRET)
    return monkeypatch


def test_defaults_are_safe(base_env: pytest.MonkeyPatch) -> None:
    settings = load_settings()
    assert settings.cookie_secure is True
    assert settings.actions_enabled is False
    assert settings.app_env == "local"


def test_flags_from_env(base_env: pytest.MonkeyPatch) -> None:
    base_env.setenv("ADMIN_ACTIONS_ENABLED", "true")
    base_env.setenv("ADMIN_COOKIE_SECURE", "false")
    base_env.setenv("APP_ENV", "dev")
    settings = load_settings()
    assert settings.actions_enabled is True
    assert settings.cookie_secure is False
    assert settings.app_env == "dev"


def test_invalid_flag_fails(base_env: pytest.MonkeyPatch) -> None:
    base_env.setenv("ADMIN_ACTIONS_ENABLED", "maybe")
    with pytest.raises(SettingsError):
        load_settings()


def test_missing_password_fails(base_env: pytest.MonkeyPatch) -> None:
    base_env.delenv("ADMIN_PASSWORD")
    with pytest.raises(SettingsError):
        load_settings()


def test_short_session_secret_fails(base_env: pytest.MonkeyPatch) -> None:
    base_env.setenv("ADMIN_SESSION_SECRET", "short")
    with pytest.raises(SettingsError):
        load_settings()
