# 선착순 판매 사이트 제작 도구 · 아키텍처 v7

## 1. 제품과 독립성의 단위

사이트 소유자는 공통 도구로 자신의 서버에 선착순 판매 사이트 하나를 설치한다. 설치 주소로 들어온 방문자는 그 사이트에 가입하고 구매한다. 사이트 운영자는 같은 주소의 `/admin`에서 판매를 관리한다. 영화관은 좌석형 판매를 보여 주는 기본 예시다. 수량형 템플릿도 동일한 거래 엔진을 사용한다.

공유하는 것은 소스·배포 이미지·템플릿 계약이다. 사이트마다 실행 프로세스, HTTP 세션, 회원과 운영자, DB·볼륨, Redis·대기열, 주문·발급, 네트워크와 배포 수명을 각각 소유한다. 동일한 아이디로 두 곳에 가입해도 계정과 주문은 각 설치에 귀속된다. 관리 도구에 접속하거나 중앙 카탈로그를 조회해야 하는 구매 단계는 없다.

## 2. 선택을 좌우한 품질 요구

| 상황 | 구조 결정 | 확인 방법 |
|---|---|---|
| A 서버가 정지한 동안 B 고객이 구매한다 | 사이트마다 독립적인 앱·PostgreSQL·Redis를 배치한다 | A의 전체 스택을 중지하고 B에서 입장 → 선점 → 결제 → 발급을 완료한다. A를 다시 시작하면 이전 설정과 재고가 보존된다. |
| 운영자가 두 번째 좌석형 사이트를 연다 | 같은 이미지에서 사이트 식별자와 템플릿으로 초기화한다. 일정 관리 기능은 템플릿에 따라 제공한다. | 빈 좌석형 설치에서 작품·회차를 등록하고 게시한다. 생성 직후 공개 목록은 비공개이고 게시 후 새 작품과 좌석이 보인다. |
| 마지막 한 개를 구매하는 동안 운영자가 총량을 줄인다 | 사이트 내부의 DB 트랜잭션과 재고 행 잠금으로 순서를 결정한다. 관리자의 총량 변경과 감사도 같은 트랜잭션으로 묶는다 | 선점량과 판매량의 합이 총량을 넘지 않으며 도중 실패 시 변경과 감사 기록이 함께 취소된다. |
| 발급 직전에 앱이 재시작된다 | 승인 주문과 발급 요청을 함께 저장하고 처리기가 미완료 요청을 읽는다 | 재실행 후 주문당 발급 결과가 1건이다. |
| 운영자가 공개를 중지한다 | 새 판매 진입에는 게시 상태가 필요하다. 기존 선점의 후속 처리는 소유권·소속·만료 시각을 확인한다 | 게시 중지 뒤 새 선점은 거절되고 이전 유효 선점은 원래 가격으로 결제된다. |

공유 서버에 사이트 ID를 붙이는 v6 방식은 한 번 배포해 여러 사이트를 운영하기 쉬웠지만 서버의 정지·업데이트와 데이터 복구가 모든 사이트에 영향을 주었다. v7은 사이트당 자원과 백업·업데이트 비용을 더 부담하고 독립 배포를 보장한다. 한 사이트 안에서는 모듈러 모놀리스를 유지한다. 재고와 주문에 같은 트랜잭션이 필요하고, 별도로 확장할 모듈은 운영 측정에 따라 결정할 수 있다.

## 3. 배치 구조

```mermaid
flowchart TB
    M["관리자 PC · Windows 관리 앱 / Linux CLI"]
    R["관리 PC의 설치 목록 · 호스트, 주소, 초기 설정"]
    M -->|로컬 저장| R
    M -. Docker context로 빌드·기동·중지 .-> HA
    M -. Docker context로 빌드·기동·중지 .-> HB
    BA["사이트 A 방문자·운영자 브라우저"] -->|사이트 A의 주소| A
    BB["사이트 B 방문자·운영자 브라우저"] -->|사이트 B의 주소| B
    subgraph HA["A 서버 · Compose 프로젝트 A"]
        A["A 앱 · React + Spring Boot"] -->|JDBC| DA[("PostgreSQL A")]
        A -->|입장 순번·토큰| QA[("Redis A")]
        DA --> VA[("A 볼륨")]
    end
    subgraph HB["B 서버 · Compose 프로젝트 B"]
        B["B 앱 · React + Spring Boot"] -->|JDBC| DB[("PostgreSQL B")]
        B -->|입장 순번·토큰| QB[("Redis B")]
        DB --> VB[("B 볼륨")]
    end
```

실제 설치에서는 각 서버의 Docker context와 방문자용 도메인을 지정한다. 로컬 시연은 하나의 WSL Docker 엔진 안에 두 배치를 두고 포트를 구분한다. 이 경우 프로세스·DB·네트워크·볼륨은 분리되지만 PC 전원, Docker 데몬, CPU와 메모리는 공유한다. 브라우저 쿠키는 호스트 기준이므로 로컬에서는 사이트별 쿠키 이름을 사용하고, 독립 운영 시에는 사이트별 호스트 이름을 사용한다.

## 4. 책임과 상태 소유권

| 요소 | 책임과 저장 상태 |
|---|---|
| 설치 관리 도구 | 사이트의 배포 대상·포트·주소·초기 설정을 관리 PC에 저장한다. 동일한 빌드 결과를 사용해 선택한 Docker 호스트에 해당 사이트의 Compose 프로젝트를 배포한다. 관리 PC의 OS 사용자와 Docker context 접근 권한이 배포 권한이다. |
| 사이트 웹 앱 | 하나의 공개 사이트와 운영 페이지를 제공한다. 운영 권한은 이 설치의 계정과 멤버십에서 검사한다. 사이트를 공개하거나 중지하는 작업은 로컬 운영 데이터 변경이다. 서버 자체의 기동·중지는 설치 관리 작업이다. |
| 설치 식별과 이관 | 빈 DB에 식별자·템플릿·시연 여부를 기록하고 사이트 행을 하나로 제한한다. 재기동 때 저장된 식별 정보를 비교한다. 기존 공유 DB 또는 다른 사이트의 DB 연결은 거절한다. |
| 공통 거래 엔진 | 대기열, 선점, 주문, 재고 조정, 발급 요청을 처리한다. 템플릿은 공개 표현·카탈로그·발급 유형을 공급한다. 새 좌석형 사이트도 자신의 설치 ID로 일정을 관리한다. |
| 사이트 PostgreSQL | 회원, 권한, 공개 설정, 판매 일정, 재고, 선점, 주문, 멱등 응답, 발급 요청·결과, 감사의 원장이다. 이름 있는 볼륨에 보존한다. |
| 사이트 Redis | 이벤트별 대기열과 단기 입장권을 소유한다. 서버 접수 순으로 입장하며 입장 후 재고 확보는 DB 잠금 순서를 따른다. Redis 데이터 유실 때 새 세대로 입장권을 재발급한다. |

## 5. 설치에서 첫 판매까지

1. 관리자가 이름·식별자·템플릿·초기 운영자 비밀번호·배포 호스트를 선택한다. 기본 영화관만 공개 시연 데이터로 시작하고 새 사이트는 비공개 초안으로 시작한다.
2. 배포 도구가 전용 프로젝트를 기동한다. DB에는 해당 설치의 운영 계정이 생긴다. 관리 도구는 운영할 서버의 주소를 반환한다.
3. 운영자가 해당 사이트의 `/admin`에서 작품·회차 또는 이벤트·상품·수량을 등록하고 게시한다. 고객은 사이트 루트 주소로 들어간다.
4. 구매자가 입장권을 받은 뒤 상품을 선점한다. 결제 승인 시 판매량 전환, 주문 상태, 발급 요청이 한 번에 커밋된다. 발급 처리기는 주문 고유 키로 결과를 저장한다.
5. 운영자가 A를 중지하거나 갱신하더라도 B는 자기 앱과 원장으로 주문을 계속 처리한다. 고객·재고·주문을 여러 설치에 걸쳐 동기화하는 작업은 없다.

## 6. 배포와 검증 범위

기본 영화관용 실행 파일과 다른 사이트의 공개 주소는 서버의 준비 상태와 구분한다. 사이트가 준비되어도 운영자가 게시하기 전에는 판매에 참여할 수 없다. 신규 설치에는 기존 공유 시연 볼륨을 자동 연결하지 않는다. 과거 거래를 옮겨야 한다면 원본 백업과 별도 대상 DB를 마련하고 계정·선점·주문·재고·발급의 참조와 잔액을 사이트별로 대조해야 한다.

거래 회귀 시험과 독립 배포 시험은 별도 환경에서 실행한다. [독립 배포 인수 시험](../test/independent_sites.py)은 실제 관리 도구를 이용해 빈 좌석형·수량형 설치를 만든다. [부하 시험](../test/load.js)은 입장과 선점 지연을 분리하며, 두 사이트를 비교할 때는 서로 다른 서버 주소를 받는다. 환경별 성능 수치와 물리 호스트 장애 복구 시간은 해당 호스트에서 측정한다.

## 7. 클래스와 의존 방향

사이트별 프로세스가 아래 객체를 각각 조립한다. 실선은 호출 또는 참조, 점선과 빈 삼각형은 포트 구현 관계다. 판매 서비스는 포트에 의존하고 Spring Boot의 `TicketingApplication`이 실제 어댑터를 제공한다.

```mermaid
classDiagram
    class SalesController
    class QueueService
    class HoldService
    class OrderService
    class InventoryService
    class ProductManagementController
    class Inventory {
        +committedQty()
        +availableQty()
        +reserve(quantity)
        +resize(newTotal)
        +settle(quantity, sold)
    }
    class QueuePort { <<interface>> }
    class SalesStorePort { <<interface>> }
    class PaymentPort { <<interface>> }
    class ManagedInventoryPort { <<interface>> }
    class FulfillmentPort { <<interface>> }
    SalesController --> QueueService : 접수
    SalesController --> HoldService : 선점
    SalesController --> OrderService : 주문과 결제
    ProductManagementController --> InventoryService : 총량 조정
    QueueService --> QueuePort
    HoldService --> QueuePort
    QueuePort <|.. RedisQueueAdapter
    HoldService --> Inventory
    InventoryService --> Inventory
    InventoryService --> ManagedInventoryPort
    ManagedInventoryPort <|.. PostgresManagedInventory
    InventoryService --> SalesStorePort
    HoldService --> SalesStorePort
    OrderService --> SalesStorePort
    SalesStorePort <|.. PostgresSalesAdapter
    OrderService --> PaymentPort
    PaymentPort <|.. MockPaymentAdapter
    OutboxDispatcher --> FulfillmentPort
    FulfillmentPort <|.. CinemaFulfillmentAdapter
    FulfillmentPort <|.. GoodsFulfillmentAdapter
```

## 8. 입장부터 발급까지의 실행 순서

```mermaid
sequenceDiagram
    actor B as 구매자
    participant App as 사이트 앱
    participant Q as 전용 Redis
    participant DB as 전용 PostgreSQL
    participant Job as 같은 앱의 예약 작업
    B->>App: 게시된 판매 이벤트에 입장 요청
    App->>Q: 이벤트와 대기열 세대로 접수
    Job->>Q: 먼저 접수한 순서로 입장 허용
    B->>App: 순번·입장권 조회
    App->>Q: 사용자에게 발급한 입장권 확인
    App-->>B: 입장권과 만료 시각
    B->>App: 입장권과 멱등 키로 선점
    App->>Q: 사용자·이벤트·유효 시간 검사
    App->>DB: 상품과 재고 잠금 후 수량 확인
    alt 재고 확보 성공
        App->>DB: 가격 스냅샷과 만료 시각을 포함한 선점 저장
        App-->>B: 선점 ID
        B->>App: 주문 생성 후 시연 결제
        alt 승인
            App->>DB: 판매량 전환과 결제 확정 및 발급 요청을 함께 커밋
            Job->>DB: 처리할 발급 요청을 잠그고 주문별 결과 기록
            B->>App: 본인의 발급 결과 조회
            App-->>B: 티켓 또는 수령증
        else 거절 또는 만료
            App->>DB: 선점 종료 및 재고 반환
        end
    else 수량 부족
        App-->>B: 409 OUT_OF_STOCK
    end
```

Redis가 중단되면 새 입장과 입장권 검증은 실패한다. 이미 유효한 선점으로 주문을 만들고 결제하는 단계는 PostgreSQL 원장으로 진행할 수 있다. 운영자의 공개 중지와 구매자의 신규 선점은 같은 사이트 행을 잠가 순서를 정한다. 선점이 먼저 완료되면 해당 선점의 유효기간 동안 구매자가 기존 가격으로 결제할 수 있다.

## 9. 관측 결과와 해석

2026년 12월 15일 WSL의 독립 Compose 프로젝트 두 개에서 A를 중지하고 B의 주문·발급을 완료했다. A를 다시 시작하자 등록한 두 좌석이 남아 있었다. 별도 브라우저 시연에서는 A의 첫 좌석을 판매한 뒤 A를 중지했고, B에서 상품 두 개를 결제해 수령증을 발급받았다. A 재시작 후 18석 중 17석이 남고 판매된 A1은 선택할 수 없었다.

입장 지연, 선점 응답과 발급 지연을 구분해 측정했다. 마지막 한 좌석에 20명이 경쟁하는 시험에서 업무 거절을 예상한 것과, 별도의 수량형 사이트에서 결제·발급 114건을 모두 처리한 것은 서로 다른 품질 시나리오다. [시험 조건과 측정 결과](../design/current/04-tech-stack.md)
