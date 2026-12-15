# 선착순 판매 사이트 제작 도구

공통 판매 엔진으로 각각 독립 배포되는 사이트를 만든다. 기본 예시는 스텔라 시네마다. 사이트 A와 B는 앱 서버, PostgreSQL, Redis, 운영자·회원 계정과 주문을 따로 가진다. 배포 도구를 사용하는 관리자 PC에는 설치 목록을 저장한다. 구조와 상태 소유권은 [아키텍처 v7](docs/Architecture-v7.md)에 정리했다.

## Windows에서 실행

1. **[Start-Admin.cmd](Start-Admin.cmd)**를 더블클릭한다. Windows 관리 앱이 열리고 WSL Ubuntu의 Docker에서 기본 영화관을 준비한다.
2. 영화관을 선택해 **운영자 페이지**를 누르면 그 사이트의 `/admin`이 열린다. 기본 시연 계정은 `admin` / `admin`이다. **[Start-Ticketing.cmd](Start-Ticketing.cmd)**를 더블클릭하면 기본 영화관의 방문자 화면이 열린다. 주소는 기본적으로 `http://127.0.0.1:8080/`이며 포트가 이미 사용 중이면 관리 앱에 표시된 주소를 따른다.
3. 관리 앱에서 새 사이트의 이름·식별자·템플릿·관리자 비밀번호를 입력한다. 같은 PC 시연은 빈 포트를 사용한다. 생성된 사이트의 `/admin`에는 `admin`과 **생성할 때 입력한 비밀번호**로 로그인한다.
4. 좌석형은 **상영 일정**에서 작품·회차·좌석을 만들고, 수량형은 **상품·재고**에서 이벤트·상품을 만든 뒤 판매 중으로 전환한다. **사이트 설정**에서 게시하고 방문자에게 해당 사이트의 루트 주소를 전달한다. 공개 중지는 신규 판매 진입을 닫는다. 서버 **중지**는 해당 사이트 전체를 멈추며 DB 볼륨은 보관한다.

관리 앱은 Windows PowerShell·WinForms, WSL Ubuntu의 Python 3, Docker Engine과 Compose v2를 사용한다. 관리자 PC에서 개별 사이트 서버의 Docker를 제어한다. 사이트 운영자의 웹 로그인은 각 사이트의 DB에서 확인한다.

## 서로 다른 서버에 설치

A 서버와 B 서버에는 각각 Docker Engine이 필요하다. 관리 도구를 실행하는 Linux 또는 WSL 계정에 각 서버의 **Docker SSH context**를 설정한다. 아래 호스트 이름과 계정은 실제 환경의 값으로 바꾼다. Windows 실행기는 WSL Ubuntu의 `root` 계정으로 실행하므로 GUI로 사용할 context도 그 계정에 설정한다.

```sh
docker context create host-a --docker host=ssh://operator@server-a.example
docker context create host-b --docker host=ssh://operator@server-b.example
python3 scripts/site_manager.py create site-a --name "A 티켓" --template cinema --context host-a --port 8080 --url https://a.example
python3 scripts/site_manager.py create site-b --name "B 스토어" --template goods --context host-b --port 8080 --url https://b.example
```

관리자 비밀번호는 실행 중 입력한다. 각 호스트에 같은 포트를 사용해도 된다. 기본 바인딩은 해당 서버의 `127.0.0.1`이다. 예시의 HTTPS 주소를 사용하려면 각 도메인의 DNS와 HTTPS 리버스 프록시가 해당 사이트의 포트로 연결되어 있어야 한다. 시험용 사설망에서는 관리 앱이나 CLI의 `--bind`에 서버의 사설 IP를 지정하고 대응하는 HTTP 주소를 쓸 수 있다.

```sh
python3 scripts/site_manager.py list
python3 scripts/site_manager.py status site-a
python3 scripts/site_manager.py stop site-a
python3 scripts/site_manager.py start site-a
```

각 설치의 프로젝트 이름은 `ticketing-site-<식별자>`다. 공통 [배포 구성](compose.site.yaml)은 앱 포트만 노출하고 전용 네트워크와 PostgreSQL 볼륨을 만든다. 설치 목록과 사이트별 DB 접속 정보는 관리 계정의 `~/.local/state/ticketing-tool/`에 저장한다(`XDG_STATE_HOME` 지정 가능). 신규 사이트의 초기 운영자 비밀번호는 첫 기동이 성공하면 설치 목록과 실행 컨테이너에서 제거한다. 설치 목록과 각 서버의 DB는 별도로 백업한다.

**이전 버전의 데이터.** 새 기본 영화관은 새 전용 볼륨에서 시작한다. 이전 공유 설치의 `ticketing-system_postgres-data`는 보존된다. 기존 주문과 운영자를 새 설치로 자동 복사하지 않는다. 잘못 연결된 기존 DB는 앱이 기동 전에 거부한다. 이전 구조는 [v6 설계 기록](docs/Architecture-v6.md)에 남아 있다.

## 검증

프로젝트 루트에서 Linux 또는 WSL로 실행한다. Docker 프로젝트 이름을 구분해 시연 DB와 시험 DB를 분리한다.

```sh
python3 -m unittest discover -s scripts -p test_site_manager.py
python3 test/independent_sites.py
docker compose -p ticketing-engine-tests -f compose.yaml -f compose.test.yaml run --rm --build acceptance
docker compose -p ticketing-engine-tests -f compose.yaml -f compose.test.yaml down
```

설치 도구 단위 시험에 이어 두 개의 임시 사이트를 실제로 기동한다. A를 중지하고 B에서 입장·선점·결제·발급을 수행한 뒤 A의 데이터를 다시 확인한다. 독립 배포 시험은 실행 중 생성한 두 프로젝트의 컨테이너·네트워크·볼륨을 정리한다. Gradle 인수 테스트는 시험 거래 테이블을 초기화하므로 별도 프로젝트에서 실행한다.

기본 영화관을 명령줄로만 기동할 때는 `docker compose up -d --build --wait`를 사용한다. 이 구성은 `demo.env`의 기본 포트를 사용한다. 기본 배치의 부하 시험은 `docker compose run --rm load`로 실행한다. 다른 두 설치를 비교할 때는 [부하 스크립트](test/load.js)에 서로 다른 `BASE_URL`과 `PROBE_BASE_URL`, 각 사이트의 이벤트·상품·시험 계정을 지정한다. `FLOW=checkout`은 실제로 시험 원장에 판매를 확정하므로 전용 시험 사이트에서 실행한다.

2026년 12월 15일 WSL 시연 환경에서 Java 인수 시험 20건과 설치 관리 도구 단위 시험 3건이 통과했다. 가상 사용자 20명이 좌석 A1 한 개를 선점하고 즉시 해제하는 45초 시험에서 처음 5초를 제외한 1,497건 중 666건은 성공했고 831건은 예상한 업무 거절이었다. 예상 밖 응답은 0건, 선점 응답 p95는 31.1ms, 입장 대기 p95는 1.05초였다. 종료 후 선점과 판매 수량은 모두 0이었다.

별도의 수량형 사이트에서 6명이 20초 동안 시연 결제와 발급을 114건 완료했다. 주문 생성부터 발급 확인까지 p95는 774.94ms였다. DB에서 판매량, 결제 확정, 발급 결과가 각각 114건이었고 미완료 발급 요청은 0건이었다.

[설계 변경 이유](CHANGELOG.md) · [현재 구현과 검증 범위](PROJECT_STATE.md) · [초기 제안서](report/proposal-submit.md)
