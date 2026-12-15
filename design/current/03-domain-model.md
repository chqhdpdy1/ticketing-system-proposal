# 거래 데이터와 인터페이스

## 원장이 지키는 규칙

| 소유자 | 상태와 제약 |
|---|---|
| SiteInstallation | site_installation에 설치 식별자와 유형을 기록하고 site 행을 하나로 제한한다. 기존 DB의 식별자·유형·시연 여부가 다르면 연결을 거부한다. |
| SitePublication | DRAFT에서 PUBLISHED로 게시하고 UNPUBLISHED에서 다시 게시할 수 있다. 저장한 이름과 소개는 게시할 때 공개본에 반영된다. |
| Inventory | 총량 ≥ 선점량 + 판매량이고 각 값이 0 이상이다. 좌석 한 개의 최대 총량은 1이다. |
| HoldService | 단가·수량과 DB 시각으로 정한 만료 시각을 기록한다. 해제·만료·거절은 수량을 한 번만 복원한다. |
| OrderService | hold_id로 주문 중복을 막고 결제 승인과 발급 요청을 함께 저장한다. |
| OutboxDispatcher | 처리 중인 요청을 건너뛰고 재시도한다. 최종 결과는 주문당 한 건이다. |

## 요청 계약

방문자 루트는 해당 설치의 공개 주소로 연결된다. 로그인 후 거래 요청은 `/api/sites/{slug}` 아래에 보낸다. 변경 요청은 현재 세션의 CSRF 헤더를 사용한다. 선점·주문·결제에는 재시도 시 동일한 `Idempotency-Key`를 사용한다.

| 경로 | 역할 |
|---|---|
| GET /catalog | 게시된 설정과 판매 목록 조회 |
| POST /events/{event}/queue, GET /events/{event}/queue/me | 접수와 입장권 확인 |
| POST /events/{event}/holds | X-Queue-Token을 검증하고 유효한 수량을 300초간 선점 |
| POST /orders, POST /orders/{order}/pay | 본인 선점으로 주문을 만들고 승인·거절을 처리 |
| GET /orders/{order}/fulfillment | 발급 준비 중 202, 발급 완료 200 |

사이트 관리 명령은 `/api/admin/sites/{siteId}` 아래에서 해당 운영 권한을 검사한다. 재고 조정은 총량과 버전, 사유를 받는다. 같은 요청을 재전송하면 최초 결과를 반환하고, 오래된 버전이나 이미 확보된 수량을 침해하는 변경은 409로 거부한다.
