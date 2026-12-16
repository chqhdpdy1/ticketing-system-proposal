# Ticketing System 진행 현황

2026년 12월 16일 기준으로 공통 판매 엔진과 사이트별 독립 설치가 동작한다. [실행 방법](README.md)과 [설계 변경 이력](CHANGELOG.md)에서 시작할 수 있다.

## 현재 배포 구조

관리자가 Windows 실행기로 여는 웹 관리 콘솔 또는 Linux CLI에서 배포 대상을 지정한다. 각 사이트는 독립 Docker Compose 프로젝트에 Spring Boot·정적 React, PostgreSQL, Redis를 갖는다. 설치별 회원과 운영자, 재고, 주문과 발급 기록을 해당 사이트에서 관리한다. 기본 영화관과 새 사이트의 데이터도 분리된다.

- [제품 목표와 검증 범위](design/current/01-project-proposal.md)
- [아키텍처 결정과 배치 뷰](docs/Architecture-v7.md)
- [데이터와 API](design/current/03-domain-model.md)
- [기술 구성과 측정](design/current/04-tech-stack.md)

## 검증 범위

Windows의 WSL Ubuntu에서 각각 분리된 앱과 저장소를 동시에 기동했다. A 사이트를 중지한 뒤 B에서 주문과 발급을 완료했고, 재기동한 A의 좌석 수가 보존됐다. 빈 좌석형 사이트를 운영자 화면에서 구성하고 실제 브라우저에서 신규 회원의 A1 예매와 발급을 확인했다. 물리 서버 두 대의 전원·회선 장애는 별도 환경에서 검증해야 한다.

관리 콘솔에서 앱 버전과 내부 서비스 상태, 로컬 방문자 주소 응답을 따로 확인할 수 있다. 두 예시 사이트의 결제 재개와 취소, 판매 중지 후 영수증, 상영 마감 및 대기열 동작은 `test/checkout_recovery.py`로 검증한다. 국민 마켓은 [예시 설치 절차](README.md#국민-마켓-예시-설치)로 재현한다.

## 이력과 재현

저장소 초기 버전의 제안서는 `report/`와 `design/versions/v1.0-2026-09-29/`에 있다. 이전 공유 서버 설계는 `docs/Architecture-v6.md`에, 현재 배포의 결정은 `docs/Architecture-v7.md`에 기록했다. `design/current/`의 변경 내용을 브라우저용 문서로 만들려면 `python tools/build_html.py`를 실행한다. 각 사이트의 배포 정보와 비밀번호, 실제 데이터 볼륨은 버전 관리 대상에서 제외한다.
