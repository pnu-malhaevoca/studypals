"""인증 책임: HttpOnly 쿠키의 JWT(HS256)를 DB 조회 없이 검증한다."""
import base64
import binascii

import jwt
from fastapi import Request


class AuthError(Exception):
    def __init__(self, message: str = "로그인이 필요해요") -> None:
        super().__init__(message)
        self.message = message


def decode_jwt_secret(secret: str) -> bytes:
    """Spring JwtProvider와 동일하게 Base64 디코딩을 우선 시도한다."""
    try:
        return base64.b64decode(secret, validate=True)
    except (binascii.Error, ValueError):
        return secret.encode("utf-8")


def extract_token_from_request(request: Request, cookie_name: str) -> str:
    token = request.cookies.get(cookie_name)
    if not token:
        raise AuthError()
    return token


def verify_jwt_token(token: str, secret: str) -> int:
    """서명·만료를 검증하고 memberId(sub)를 반환한다."""
    key = decode_jwt_secret(secret)
    try:
        payload = jwt.decode(token, key, algorithms=["HS256"])
        return int(payload["sub"])
    except (jwt.PyJWTError, KeyError, TypeError, ValueError) as exc:
        raise AuthError() from exc


def authenticate_request(request: Request, cookie_name: str, secret: str) -> int:
    token = extract_token_from_request(request, cookie_name)
    return verify_jwt_token(token, secret)
