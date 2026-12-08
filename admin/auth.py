"""관리자 인증: 일반 사용자 JWT(`sid`)와 키 · 쿠키 이름 · audience를 모두 분리한 세션 토큰."""
import hmac
import time

import jwt

SESSION_COOKIE_NAME = "admin_sid"
SESSION_AUDIENCE = "studypals-admin"


class AuthError(Exception):
    def __init__(self, message: str = "관리자 로그인이 필요해요") -> None:
        super().__init__(message)
        self.message = message


def credentials_match(username: str, password: str, expected_username: str, expected_password: str) -> bool:
    """아이디 · 비밀번호를 둘 다 상수 시간으로 비교한다 (어느 쪽이 틀렸는지 응답 시간으로 드러나지 않게)."""
    user_ok = hmac.compare_digest(username.encode("utf-8"), expected_username.encode("utf-8"))
    password_ok = hmac.compare_digest(password.encode("utf-8"), expected_password.encode("utf-8"))
    return user_ok and password_ok


def issue_session_token(username: str, secret: str, ttl_seconds: int, now: float | None = None) -> str:
    issued_at = int(now if now is not None else time.time())
    payload = {
        "sub": username,
        "aud": SESSION_AUDIENCE,
        "iat": issued_at,
        "exp": issued_at + ttl_seconds,
    }
    return jwt.encode(payload, secret, algorithm="HS256")


def verify_session_token(token: str | None, secret: str, expected_username: str) -> str:
    """서명 · 만료 · audience를 확인하고, 계정이 바뀌었으면 예전 세션을 거절한다."""
    if not token:
        raise AuthError()
    try:
        payload = jwt.decode(token, secret, algorithms=["HS256"], audience=SESSION_AUDIENCE)
    except jwt.PyJWTError as exc:
        raise AuthError() from exc
    username = payload.get("sub")
    if not isinstance(username, str) or not hmac.compare_digest(
        username.encode("utf-8"), expected_username.encode("utf-8")
    ):
        raise AuthError()
    return username
