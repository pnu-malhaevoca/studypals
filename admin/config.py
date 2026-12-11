"""admin 서비스 설정: 환경변수에서 읽는다. 계정 · 세션 키는 Secret으로 주입한다."""
import os
from dataclasses import dataclass

from kube import in_cluster_namespace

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
    # 지표 · 상태 출처. 앱 지표를 거를 네임스페이스는 파드 자신의 네임스페이스(ServiceAccount)가 기본이다.
    namespace: str = ""
    prometheus_url: str = ""
    version_url: str = ""
    request_timeout_seconds: float = 3.0
    # 부하 버튼 (k6 Job)
    k6_image: str = "image-registry.openshift-image-registry.svc:5000/team1/k6:2.4.0"
    k6_scripts_configmap: str = "studyroom-k6-scripts"
    loadtest_target: str = "http://studyroom-web:8080"
    # 배포 파이프라인 표시 (읽기 전용). Tekton은 dev 네임스페이스 밖(team1)에 있다.
    pipeline_namespace: str = "team1"
    pipeline_name: str = "studypals-main"
    # 채팅 전송 방식 스위치: api 내부 API와 두 서비스만 아는 토큰 (앱 Secret의 INTERNAL_API_TOKEN). 비면 스위치를 쓸 수 없다.
    chat_transport_url: str = "http://studyroom-api:8080/api/internal/chat-transport"
    internal_token: str = ""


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
        namespace=os.environ.get("METRICS_NAMESPACE") or in_cluster_namespace() or "",
        prometheus_url=os.environ.get("PROMETHEUS_URL", "http://studypals-prometheus.team1.svc:9090"),
        version_url=os.environ.get("API_VERSION_URL", "http://studyroom-api:8080/api/version"),
        request_timeout_seconds=float(os.environ.get("ADMIN_REQUEST_TIMEOUT_SECONDS", "3")),
        k6_image=os.environ.get("K6_IMAGE", "image-registry.openshift-image-registry.svc:5000/team1/k6:2.4.0"),
        k6_scripts_configmap=os.environ.get("K6_SCRIPTS_CONFIGMAP", "studyroom-k6-scripts"),
        # 공용 Router를 거치지 않고 같은 네임스페이스의 web Service로 바로 보낸다.
        loadtest_target=os.environ.get("LOADTEST_TARGET", "http://studyroom-web:8080"),
        pipeline_namespace=os.environ.get("PIPELINE_NAMESPACE", "team1"),
        pipeline_name=os.environ.get("PIPELINE_NAME", "studypals-main"),
        chat_transport_url=os.environ.get(
            "CHAT_TRANSPORT_URL", "http://studyroom-api:8080/api/internal/chat-transport"
        ),
        internal_token=os.environ.get("INTERNAL_API_TOKEN", "").strip(),
    )
