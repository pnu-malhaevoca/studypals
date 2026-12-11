"""대시보드 상태 모으기: 버전(api), 배포 · 파드 · HPA(Kubernetes API), 앱 지표(Prometheus).

한 출처가 실패해도 나머지는 그대로 보여 준다. 실패한 출처는 `errors`에 짧게 남기고 값은 null로 둔다.
여러 탭이 동시에 새로 고쳐도 출처에 부담이 없도록 짧게 캐시한다.
"""
import asyncio
import logging
import time
from datetime import datetime, timezone
from typing import Any, Awaitable

import httpx

from kube import KubeClient
from prometheus import PrometheusClient, app_queries

COMPONENTS = ("web", "api", "vision")

logger = logging.getLogger("admin.status")


def summarize_deployment(deployment: dict[str, Any]) -> dict[str, Any]:
    spec = deployment.get("spec", {})
    status = deployment.get("status", {})
    generation = deployment.get("metadata", {}).get("generation", 0)
    desired = spec.get("replicas", 1)
    replicas = status.get("replicas", 0)
    updated = status.get("updatedReplicas", 0)
    ready = status.get("readyReplicas", 0)
    available = status.get("availableReplicas", 0)
    # kubectl rollout status와 같은 완료 조건
    rolling_out = (
        status.get("observedGeneration", 0) < generation
        or updated < desired
        or replicas > updated
        or available < updated
    )
    return {
        "desired": desired,
        "ready": ready,
        "updated": updated,
        "available": available,
        "rollingOut": rolling_out,
        "image": _image_tag(spec),
        "lastRolloutAt": _last_rollout_at(status),
    }


def _image_tag(spec: dict[str, Any]) -> str | None:
    containers = spec.get("template", {}).get("spec", {}).get("containers", [])
    if not containers:
        return None
    image = containers[0].get("image", "")
    return image.rsplit(":", 1)[1] if ":" in image.rsplit("/", 1)[-1] else None


def _last_rollout_at(status: dict[str, Any]) -> str | None:
    """롤링 업데이트가 끝난 시각 (Progressing 조건이 NewReplicaSetAvailable로 바뀐 때)."""
    for condition in status.get("conditions", []):
        if condition.get("type") == "Progressing" and condition.get("reason") == "NewReplicaSetAvailable":
            return condition.get("lastUpdateTime")
    return None


def summarize_hpa(hpa: dict[str, Any]) -> dict[str, Any]:
    spec = hpa.get("spec", {})
    status = hpa.get("status", {})
    cpu_target = None
    for metric in spec.get("metrics", []):
        resource = metric.get("resource", {})
        if metric.get("type") == "Resource" and resource.get("name") == "cpu":
            cpu_target = resource.get("target", {}).get("averageUtilization")
    cpu_current = None
    for metric in status.get("currentMetrics") or []:
        resource = metric.get("resource", {})
        if metric.get("type") == "Resource" and resource.get("name") == "cpu":
            cpu_current = resource.get("current", {}).get("averageUtilization")
    return {
        "min": spec.get("minReplicas", 1),
        "max": spec.get("maxReplicas"),
        "current": status.get("currentReplicas"),
        "desired": status.get("desiredReplicas"),
        "cpuCurrent": cpu_current,
        "cpuTarget": cpu_target,
    }


class StatusCollector:
    def __init__(
        self,
        *,
        app_env: str,
        namespace: str,
        http: httpx.AsyncClient,
        version_url: str,
        prometheus: PrometheusClient | None,
        kube: KubeClient | None,
        cache_seconds: float = 2.0,
    ) -> None:
        self.app_env = app_env
        self.namespace = namespace
        self.http = http
        self.version_url = version_url
        self.prometheus = prometheus
        self.kube = kube
        self.cache_seconds = cache_seconds
        self._cached: dict[str, Any] | None = None
        self._cached_at = 0.0
        self._lock = asyncio.Lock()

    async def aclose(self) -> None:
        await self.http.aclose()
        if self.kube is not None:
            await self.kube.client.aclose()

    async def snapshot(self) -> dict[str, Any]:
        async with self._lock:
            now = time.monotonic()
            if self._cached is None or now - self._cached_at >= self.cache_seconds:
                self._cached = await self._collect()
                self._cached_at = time.monotonic()
            return self._cached

    async def _collect(self) -> dict[str, Any]:
        errors: list[str] = []
        version, kube_state, metrics = await asyncio.gather(
            self._guard("api 버전", self._version(), errors),
            self._guard("Kubernetes API", self._kube_state(), errors),
            self._guard("Prometheus", self._metrics(), errors),
        )
        components = (kube_state or {}).get("components") or {}
        rollout_times = [c["lastRolloutAt"] for c in components.values() if c.get("lastRolloutAt")]
        if self.kube is None:
            errors.append("Kubernetes API: 클러스터 밖에서 실행 중이라 파드 · HPA 정보가 없어요")
        if self.prometheus is None:
            errors.append("Prometheus: PROMETHEUS_URL이 비어 있어요")
        return {
            "env": self.app_env,
            "namespace": self.namespace,
            "generatedAt": datetime.now(timezone.utc).isoformat(timespec="seconds"),
            "version": version,
            "lastRolloutAt": max(rollout_times) if rollout_times else None,
            "rollingOut": any(c.get("rollingOut") for c in components.values()),
            "components": components,
            "metrics": metrics,
            "errors": errors,
        }

    async def _guard(self, source: str, task: Awaitable[Any], errors: list[str]) -> Any:
        try:
            return await task
        except Exception as exc:  # noqa: BLE001 - 출처 하나의 실패가 화면 전체를 막지 않게 한다
            logger.warning("%s 조회 실패: %s", source, type(exc).__name__)
            errors.append(f"{source} 조회 실패 ({type(exc).__name__})")
            return None

    async def _version(self) -> dict[str, str]:
        response = await self.http.get(self.version_url)
        response.raise_for_status()
        body = response.json()
        return {"appVersion": str(body.get("appVersion")), "gitSha": str(body.get("gitSha"))}

    async def _kube_state(self) -> dict[str, Any] | None:
        if self.kube is None:
            return None
        deployments, hpas = await asyncio.gather(self.kube.deployments(), self.kube.hpas())
        hpa_by_target = {
            item.get("spec", {}).get("scaleTargetRef", {}).get("name"): summarize_hpa(item) for item in hpas
        }
        components: dict[str, Any] = {}
        for item in deployments:
            name = item.get("metadata", {}).get("name", "")
            component = name.removeprefix("studyroom-")
            if component not in COMPONENTS:
                continue
            summary = summarize_deployment(item)
            summary["hpa"] = hpa_by_target.get(name)
            components[component] = summary
        return {"components": {name: components[name] for name in COMPONENTS if name in components}}

    async def _metrics(self) -> dict[str, float | None] | None:
        if self.prometheus is None:
            return None
        queries = app_queries(self.namespace)
        values = await asyncio.gather(*(self.prometheus.scalar(expr) for expr in queries.values()))
        return dict(zip(queries.keys(), values))
