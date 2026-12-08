# p-14181-2 : 스프링부트, 인증, 인가

게시글/댓글 REST API(기반 프로젝트 `p-14172-2` 068)에 **인증·인가**를 붙여 나가는 프로젝트입니다.
현재 **33강까지** 진행한 상태입니다.

- Java 25 / Spring Boot 4.2.0 / Spring Data JPA / H2 / Lombok / Swagger(springdoc)

## 요청 흐름 한눈에 보기

### 공통 규칙
- 모든 응답은 `RsData { resultCode, msg, data }` 형식이다.
- 어디서든 `ServiceException`이 나면 `GlobalExceptionHandler`가 받아서 `RsData`로 바꿔 응답한다.
- `resultCode`의 앞 3자리(`200`, `401`, `403` …)가 그대로 HTTP 상태 코드가 된다.

### 1. 회원가입 `POST /api/v1/members`
`ApiV1MemberController.join` → `MemberService.join` (중복 아이디면 `409-1`) → `MemberRepository.save` → `201-1` + `MemberDto`

### 2. 로그인 `POST /api/v1/members/login`
`ApiV1MemberController.login` → `MemberService.findByUsername` (없으면 `401-1`) → 비밀번호 비교 (다르면 `401-2`) → `200-1` + `MemberDto` + **apiKey**

### 3. 댓글 수정·삭제 `PUT|DELETE /api/v1/posts/{postId}/comments/{id}`

```mermaid
sequenceDiagram
    participant C as Client
    participant Ctrl as ApiV1PostCommentController
    participant Rq as Rq (@RequestScope)
    participant MS as MemberService
    participant PS as PostService
    participant EH as GlobalExceptionHandler

    C->>Ctrl: 요청 + Authorization: Bearer {apiKey}
    Ctrl->>Rq: getActor()
    Rq->>MS: findByApiKey(apiKey)
    MS-->>Rq: Member
    Rq-->>Ctrl: actor
    Ctrl->>PS: findById(postId) → findCommentById(id)
    PS-->>Ctrl: PostComment
    Ctrl->>Ctrl: actor.equals(작성자)?
    Ctrl->>PS: modifyComment / deleteComment
    Ctrl-->>C: 200-1 RsData

    Note over Rq,EH: 헤더 없음 401-1 / Bearer 아님 401-2 / 키 없음 401-3
    Note over Ctrl,EH: 작성자 아님 403-1
    EH-->>C: 실패 시 RsData(resultCode, msg)
```

### 4. 글 작성·수정·삭제 `/api/v1/posts`
- 흐름은 댓글과 같다. (인증 → 권한 체크 → `PostService` 처리)
- 차이점: 아직 `Rq`를 쓰지 않고, 컨트롤러가 `@RequestHeader("Authorization")`에서 apiKey를 직접 꺼내 `MemberService.findByApiKey`를 호출한다.

## 구현 순서와 핵심 로직

### 1. 회원(Member) 도입
- 인증·인가를 하려면 먼저 "누가" 요청했는지 알아야 하므로 `Member` 엔티티를 만들었다.
- 필드: `username`, `password`, `nickname`, `apiKey`
- 회원이 생성될 때 `apiKey`를 **UUID로 자동 발급**한다.
- 서버 시작 시 샘플 회원 5명(`system`, `admin`, `user1~3`)을 생성한다.

### 2. 글·댓글에 작성자 연결
- `Post`, `PostComment`에 `author`(Member)를 `@ManyToOne`으로 추가했다.
- 응답 DTO에는 꼭 필요한 정보(`authorId`, `authorName`, 댓글은 `postId`)만 담는다. → **최소 공개 원칙**

### 3. 작성자 식별 방식의 발전
글을 쓸 때 "누가 썼는지"를 서버에 알려주는 방법을 단계적으로 바꿨다.

| 단계 | 방식 | 문제점 |
|---|---|---|
| ① | `username`만 전달 | 다른 사람인 척(사칭) 가능 |
| ② | `username` + `password` 전달 | 매 요청마다 개인정보가 네트워크로 오가고, 앱에도 저장해야 함 |
| ③ | **`apiKey`만 전달** | 현재 방식 |

- 작성 로직: `apiKey`로 회원을 찾는다 → 없으면 `401-1` 예외 → 있으면 그 회원을 작성자로 저장한다.
- 글과 댓글 모두 이 방식으로 작성자를 정한다. (예전에는 댓글 작성자를 임시로 `user1`로 고정했었다.)

### 4. 회원가입
- `POST /api/v1/members`로 `username`, `password`, `nickname`을 받아 회원을 만든다.
- 같은 `username`이 이미 있으면 `409-1` 예외로 막는다.
- 응답에는 `MemberDto`(id, 생성/수정일, 이름)만 담고, 비밀번호와 apiKey는 노출하지 않는다.

### 5. apiKey를 Authorization 헤더로 전달
- 처음에는 `apiKey`를 URL 파라미터(`?apiKey=...`)로 보냈지만, 주소에 인증정보가 드러나는 문제가 있다.
- 이제 `Authorization: Bearer {apiKey}` **헤더**로 보낸다.
- 서버는 헤더 값에서 `Bearer `를 떼어 내고 apiKey로 회원을 찾는다.
- 헤더 값의 길이는 30~50자로 검증하고, 헤더가 아예 없으면 `400-1`(`MissingRequestHeaderException`)로 응답한다.

### 6. 로그인
- `POST /api/v1/members/login`으로 `username`, `password`를 받는다.
- 아이디가 없으면 `401-1`, 비밀번호가 틀리면 `401-2` 예외를 낸다.
- 성공하면 회원 정보와 함께 **apiKey를 돌려준다.** 클라이언트는 이 값을 저장해 두고 이후 요청의 `Authorization` 헤더에 담는다.

### 7. 인가(권한 체크): 내 글·댓글만 수정·삭제
- **인증**은 "요청한 사람이 누구인가"를, **인가**는 "그 사람이 이 일을 해도 되는가"를 확인하는 것이다.
- 글 수정·삭제와 댓글 수정·삭제 모두 같은 흐름이다.
  1. 헤더의 apiKey로 요청한 회원(`actor`)을 찾는다. → 없으면 `401-1`
  2. 대상 글·댓글의 작성자와 `actor`가 같은지 비교한다. → 다르면 `403-1`
  3. 같을 때만 수정·삭제한다.
- 작성자 비교에는 `equals()`를 쓴다. `BaseEntity.equals()`는 **id가 같으면 같은 엔티티**로 판단하도록 바꿨다.

### 8. Rq: 컨트롤러의 중복 인증 코드 모으기
- 컨트롤러마다 "헤더에서 apiKey를 꺼내 회원 찾기" 코드가 반복돼서, 이걸 `Rq` 클래스로 옮겼다.
- `Rq`는 `@RequestScope` 빈이라 **HTTP 요청마다 새로 만들어진다.** 그래서 요청별 정보(현재 요청자)를 안전하게 다룰 수 있다.
  - 한 요청 안에서는 `rq`에 여러 번 접근해도 같은 객체를 쓴다.
- `rq.getActor()` 로직
  1. `Authorization` 헤더가 없으면 → `401-1`
  2. `Bearer `로 시작하지 않으면 → `401-2`
  3. apiKey로 회원을 찾지 못하면 → `401-3`
  4. 찾으면 그 회원을 돌려준다.
- 현재 **댓글 컨트롤러**는 `rq.getActor()` 한 줄로 요청자를 구한다. (글 컨트롤러는 아직 기존 방식)

### 9. 오류 응답 통일
- `ServiceException(resultCode, msg)`을 도입해서, 어디서 예외가 나도 같은 형식으로 응답한다.
- `GlobalExceptionHandler`가 예외를 받아 `RsData`(`resultCode`, `msg`, `data`)로 변환한다.
- `resultCode` 앞자리(예: `401`, `400`)를 실제 HTTP 상태 코드로 사용한다.
- 파라미터 검증 실패(`ConstraintViolationException`)도 `필드-규칙-메시지` 형식으로 통일했다.

## 실행

```bash
./gradlew bootRun
```

- Swagger: http://localhost:8080/swagger-ui/index.html
- H2 콘솔: http://localhost:8080/h2-console (JDBC URL `jdbc:h2:./db_dev`, 사용자 `sa`)
