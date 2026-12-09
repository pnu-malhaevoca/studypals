"""비동기 테스트를 asyncio.run으로 돌리는 데코레이터 (pytest 플러그인 없이)."""
import asyncio
import functools


def run_async(fn):
    @functools.wraps(fn)
    def wrapper(*args, **kwargs):
        return asyncio.run(fn(*args, **kwargs))

    return wrapper
