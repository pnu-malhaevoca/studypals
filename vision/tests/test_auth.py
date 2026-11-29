"""auth.py 단위 테스트."""
import time

import jwt
import pytest

from auth import AuthError, decode_jwt_secret, verify_jwt_token

TEST_SECRET = "c3R1ZHlwYWxzLWRldi1vbmx5LWp3dC1zZWNyZXQta2V5LTI1Ni1iaXRzLWxvbmc="


def test_verify_jwt_token_success() -> None:
    key = decode_jwt_secret(TEST_SECRET)
    token = jwt.encode(
        {"sub": "42", "name": "테스터", "exp": int(time.time()) + 3600},
        key,
        algorithm="HS256",
    )
    assert verify_jwt_token(token, TEST_SECRET) == 42


def test_verify_jwt_token_expired() -> None:
    key = decode_jwt_secret(TEST_SECRET)
    token = jwt.encode(
        {"sub": "42", "exp": int(time.time()) - 10},
        key,
        algorithm="HS256",
    )
    with pytest.raises(AuthError):
        verify_jwt_token(token, TEST_SECRET)


def test_verify_jwt_token_invalid_signature() -> None:
    token = jwt.encode(
        {"sub": "42", "exp": int(time.time()) + 3600},
        b"wrong-secret-key-at-least-32-bytes-long",
        algorithm="HS256",
    )
    with pytest.raises(AuthError):
        verify_jwt_token(token, TEST_SECRET)


def test_verify_jwt_token_missing_sub() -> None:
    key = decode_jwt_secret(TEST_SECRET)
    token = jwt.encode(
        {"name": "테스터", "exp": int(time.time()) + 3600},
        key,
        algorithm="HS256",
    )
    with pytest.raises(AuthError):
        verify_jwt_token(token, TEST_SECRET)


def test_verify_jwt_token_non_numeric_sub() -> None:
    key = decode_jwt_secret(TEST_SECRET)
    token = jwt.encode(
        {"sub": "not-an-int", "exp": int(time.time()) + 3600},
        key,
        algorithm="HS256",
    )
    with pytest.raises(AuthError):
        verify_jwt_token(token, TEST_SECRET)
