"""auth.py 단위 테스트."""
import time

import jwt
import pytest

from auth import SESSION_AUDIENCE, AuthError, credentials_match, issue_session_token, verify_session_token

SECRET = "test-only-admin-session-secret-0123456789"


def test_credentials_match() -> None:
    assert credentials_match("admin", "pw", "admin", "pw")
    assert not credentials_match("admin", "wrong", "admin", "pw")
    assert not credentials_match("other", "pw", "admin", "pw")
    assert not credentials_match("", "", "admin", "pw")


def test_issue_and_verify_session_token() -> None:
    token = issue_session_token("admin", SECRET, ttl_seconds=60)
    assert verify_session_token(token, SECRET, "admin") == "admin"


def test_verify_rejects_missing_token() -> None:
    with pytest.raises(AuthError):
        verify_session_token(None, SECRET, "admin")


def test_verify_rejects_expired_token() -> None:
    token = issue_session_token("admin", SECRET, ttl_seconds=60, now=time.time() - 120)
    with pytest.raises(AuthError):
        verify_session_token(token, SECRET, "admin")


def test_verify_rejects_other_secret() -> None:
    token = issue_session_token("admin", "another-secret-0123456789-abcdefghij", ttl_seconds=60)
    with pytest.raises(AuthError):
        verify_session_token(token, SECRET, "admin")


def test_verify_rejects_token_without_admin_audience() -> None:
    # 일반 사용자 토큰처럼 audience가 없는 토큰은 키가 같아도 받지 않는다.
    token = jwt.encode({"sub": "admin", "exp": int(time.time()) + 60}, SECRET, algorithm="HS256")
    with pytest.raises(AuthError):
        verify_session_token(token, SECRET, "admin")


def test_verify_rejects_session_of_previous_username() -> None:
    token = issue_session_token("old-admin", SECRET, ttl_seconds=60)
    with pytest.raises(AuthError):
        verify_session_token(token, SECRET, "admin")


def test_session_token_has_audience() -> None:
    token = issue_session_token("admin", SECRET, ttl_seconds=60)
    payload = jwt.decode(token, SECRET, algorithms=["HS256"], audience=SESSION_AUDIENCE)
    assert payload["aud"] == SESSION_AUDIENCE
