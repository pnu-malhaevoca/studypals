"""Kubernetes API 읽기: 파드 안에서 ServiceAccount 토큰으로 자기 네임스페이스만 조회한다 (Role `studyroom-admin`)."""
import os
from pathlib import Path
from typing import Any

import httpx

SERVICE_ACCOUNT_DIR = Path("/var/run/secrets/kubernetes.io/serviceaccount")
APP_LABEL_SELECTOR = "app=studyroom"


class KubeClient:
    def __init__(self, base_url: str, namespace: str, token_path: Path, client: httpx.AsyncClient) -> None:
        self.base_url = base_url.rstrip("/")
        self.namespace = namespace
        self.token_path = token_path
        self.client = client

    def _token(self) -> str:
        # 투영된 토큰은 kubelet이 주기적으로 바꿔 쓰므로 요청마다 다시 읽는다.
        return self.token_path.read_text(encoding="utf-8").strip()

    async def request(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, str] | None = None,
        json: Any = None,
        content_type: str | None = None,
    ) -> dict[str, Any]:
        headers = {"Authorization": f"Bearer {self._token()}"}
        if content_type:
            # PATCH는 패치 형식을 Content-Type으로 알려야 한다 (application/json은 415).
            headers["Content-Type"] = content_type
        response = await self.client.request(
            method,
            f"{self.base_url}{path}",
            params=params,
            json=json,
            headers=headers,
        )
        response.raise_for_status()
        return response.json()

    async def get(self, path: str, params: dict[str, str] | None = None) -> dict[str, Any]:
        return await self.request("GET", path, params=params)

    async def get_text(self, path: str, params: dict[str, str] | None = None) -> str:
        response = await self.client.get(
            f"{self.base_url}{path}", params=params, headers={"Authorization": f"Bearer {self._token()}"}
        )
        response.raise_for_status()
        return response.text

    async def deployments(self) -> list[dict[str, Any]]:
        data = await self.get(
            f"/apis/apps/v1/namespaces/{self.namespace}/deployments",
            params={"labelSelector": APP_LABEL_SELECTOR},
        )
        return data.get("items", [])

    async def hpas(self) -> list[dict[str, Any]]:
        data = await self.get(
            f"/apis/autoscaling/v2/namespaces/{self.namespace}/horizontalpodautoscalers",
            params={"labelSelector": APP_LABEL_SELECTOR},
        )
        return data.get("items", [])


def in_cluster_namespace() -> str | None:
    path = SERVICE_ACCOUNT_DIR / "namespace"
    if path.is_file():
        return path.read_text(encoding="utf-8").strip() or None
    return None


def kube_from_environment(namespace: str, timeout: float) -> KubeClient | None:
    """파드 안이 아니면(로컬 실행) None: 화면에는 파드 · HPA 정보 없이 표시한다."""
    host = os.environ.get("KUBERNETES_SERVICE_HOST")
    port = os.environ.get("KUBERNETES_SERVICE_PORT", "443")
    token_path = SERVICE_ACCOUNT_DIR / "token"
    ca_path = SERVICE_ACCOUNT_DIR / "ca.crt"
    if not host or not namespace or not token_path.is_file() or not ca_path.is_file():
        return None
    if ":" in host:
        host = f"[{host}]"
    client = httpx.AsyncClient(verify=str(ca_path), timeout=timeout)
    return KubeClient(f"https://{host}:{port}", namespace, token_path, client)
