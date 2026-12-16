#!/usr/bin/env python3
"""web 정적 파일 이름에 내용 해시를 붙여 오래 캐시할 수 있게 한다 (web/Containerfile 빌드 단계에서 실행).

사용법: python3 hash_assets.py <원본 폴더> <출력 폴더>

- *.js · *.css: 원래 이름 그대로 한 벌, `이름.<해시 10자>.확장자`로 한 벌 복사한다.
- *.html: 로컬 CSS `<link href>` · 모듈 `<script src>`를 해시 이름으로 바꾸고, importmap에
  `"/scene.js": "/scene.<해시>.js"` 같은 대응표를 넣는다.

JS 안의 `import './scene.js'`는 고치지 않는다. 브라우저가 importmap을 보고 해시 이름으로 받는다.
그래서 파일 하나가 바뀌면 그 파일 이름만 바뀌고, 그 파일을 import하는 다른 파일은 그대로 캐시에서 쓴다.

원래 이름 파일도 남기는 이유: 롤링 배포 중 index.html과 JS가 서로 다른 버전 파드에서 오면 해시 이름이 없을 수 있다.
그때 nginx가 원래 이름 파일로 대신 응답한다 (nginx/api-proxy.conf).

원본 파일 이름 · import 경로가 이 규칙에 맞지 않으면 실패해서 이미지 빌드를 멈춘다.
"""

import hashlib
import json
import re
import shutil
import sys
from pathlib import Path

HASH_LEN = 10
# nginx/api-proxy.conf의 해시 location과 같은 규칙이어야 한다.
ASSET_NAME = re.compile(r"^[\w-]+\.(js|css)$")
ALREADY_HASHED = re.compile(r"\.[0-9a-f]{%d}\.(js|css)$" % HASH_LEN)
# from './x.js' · import './x.js' · import('./x.js')
LOCAL_IMPORT = re.compile(r"""\b(?:from|import)\s*\(?\s*['"](\.{1,2}/[^'"]*)['"]""")
# href="base.css" · src="app.js" (http:// · data: 같은 바깥 주소는 건드리지 않는다)
LOCAL_REF = re.compile(r"""\b(href|src)="([^"/:]+\.(?:js|css))\"""")
IMPORTMAP = re.compile(r"""(<script type="importmap">)(.*?)(</script>)""", re.S)
MODULE_SCRIPT = re.compile(r"""<script\b[^>]*\btype="module"[^>]*\bsrc="([^"/:]+\.js)\"""")


def fail(msg):
    sys.exit(f"hash_assets: {msg}")


def hash_assets(src, dist):
    hashed = {}
    for path in sorted(src.glob("*.js")) + sorted(src.glob("*.css")):
        if not ASSET_NAME.match(path.name) or ALREADY_HASHED.search(path.name):
            fail(f"{path.name}: 파일 이름은 영문 · 숫자 · _ · -만 쓰고, 해시처럼 보이는 꼬리를 붙이지 않는다")
        digest = hashlib.sha256(path.read_bytes()).hexdigest()[:HASH_LEN]
        hashed[path.name] = f"{path.stem}.{digest}{path.suffix}"
        shutil.copyfile(path, dist / path.name)
        shutil.copyfile(path, dist / hashed[path.name])
    return hashed


def check_imports(src, hashed):
    for path in sorted(src.glob("*.js")):
        for spec in LOCAL_IMPORT.findall(path.read_text(encoding="utf-8")):
            name = spec[2:]
            if not spec.startswith("./") or name not in hashed:
                fail(f"{path.name}: import '{spec}'는 같은 폴더의 .js 파일이어야 한다")


def rewrite_html(text, name, hashed):
    def ref(match):
        attr, target = match.groups()
        if target not in hashed:
            fail(f"{name}: {attr}=\"{target}\" 파일이 없다")
        return f'{attr}="{hashed[target]}"'

    has_module = bool(MODULE_SCRIPT.search(text))
    text = LOCAL_REF.sub(ref, text)

    found = IMPORTMAP.search(text)
    if not found:
        if has_module:
            fail(f"{name}: 로컬 모듈을 불러오는데 importmap이 없다")
        return text
    importmap = json.loads(found.group(2))
    imports = importmap.setdefault("imports", {})
    for source, target in sorted(hashed.items()):
        if not source.endswith(".js"):
            continue
        key = f"/{source}"
        if key in imports:
            fail(f"{name}: importmap에 {key}가 이미 있다")
        imports[key] = f"/{target}"
    # 원래 importmap의 들여쓰기(<script> 다음 줄 4칸)에 맞춘다.
    body = json.dumps(importmap, indent=2, ensure_ascii=False).replace("\n", "\n    ")
    return text[: found.start(2)] + "\n    " + body + "\n  " + text[found.end(2):]


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    src, dist = Path(sys.argv[1]), Path(sys.argv[2])
    dist.mkdir(parents=True, exist_ok=True)

    hashed = hash_assets(src, dist)
    check_imports(src, hashed)
    pages = sorted(src.glob("*.html"))
    if not pages:
        fail(f"{src}에 html이 없다")
    for page in pages:
        text = rewrite_html(page.read_text(encoding="utf-8"), page.name, hashed)
        (dist / page.name).write_text(text, encoding="utf-8")

    print(f"hash_assets: html {len(pages)}개, js · css {len(hashed)}개에 해시를 붙였다")


if __name__ == "__main__":
    main()
