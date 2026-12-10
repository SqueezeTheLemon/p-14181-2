# p-14181-2 : 스프링부트, 인증, 인가

게시글/댓글 REST API(기반 프로젝트 `p-14172-2` 068)에 **인증·인가**를 붙여 나가는 프로젝트입니다.
현재 **59강까지** 진행한 상태입니다.

- Java 25 / Spring Boot 4.2.0 / Spring Data JPA / H2 / Lombok / Swagger(springdoc)

## 요청 흐름 한눈에 보기

### 공통 규칙
- 모든 응답은 `RsData { resultCode, msg, data }` 형식이다.
- 어디서든 `ServiceException`이 나면 `GlobalExceptionHandler`가 받아서 `RsData`로 바꿔 응답한다.
- `resultCode`의 앞 3자리(`200`, `401`, `403` …)가 그대로 HTTP 상태 코드가 된다.
- 로그인이 필요한 API는 apiKey를 둘 중 하나로 보내면 된다.
  - `Authorization: Bearer {apiKey}` 헤더 (우선)
  - 헤더가 없으면 로그인 때 받은 `apiKey` **쿠키**

### 1. 회원가입 `POST /api/v1/members`
`ApiV1MemberController.join` → `MemberService.join` (중복 아이디면 `409-1`) → `MemberRepository.save` → `201-1` + `MemberDto`

### 2. 로그인 `POST /api/v1/members/login`
`ApiV1MemberController.login` → `MemberService.findByUsername` (없으면 `401-1`) → 비밀번호 비교 (다르면 `401-2`) → `rq.setCookie("apiKey", ...)`로 **apiKey 쿠키 발급** → `200-1` + `MemberDto` + **apiKey**

### 3. 내 정보 조회 `GET /api/v1/members/me`
`ApiV1MemberController.me` → `rq.getActor()` (헤더 또는 쿠키로 인증, 실패하면 `401-x`) → `200-1` + `MemberDto`

### 4. 로그아웃 `DELETE /api/v1/members/logout`
`ApiV1MemberController.logout` → `rq.deleteCookie("apiKey")` (빈 값 + `maxAge 0` 쿠키를 내려 브라우저가 지우게 함) → `200-1` "로그아웃 되었습니다."

### 5. 글·댓글 수정·삭제
- 글: `PUT|DELETE /api/v1/posts/{id}`
- 댓글: `PUT|DELETE /api/v1/posts/{postId}/comments/{id}`

```mermaid
sequenceDiagram
    participant C as Client
    participant Ctrl as 글/댓글 컨트롤러
    participant Rq as Rq
    participant MS as MemberService
    participant PS as PostService
    participant E as Post / PostComment
    participant EH as GlobalExceptionHandler

    C->>Ctrl: 요청 + Authorization: Bearer {apiKey} 또는 apiKey 쿠키
    Ctrl->>Rq: getActor()
    Rq->>MS: findByApiKey(apiKey)
    MS-->>Rq: Member
    Rq-->>Ctrl: actor
    Ctrl->>PS: findById (댓글은 findCommentById까지)
    PS-->>Ctrl: Post / PostComment
    Ctrl->>E: checkActorCanModify / checkActorCanDelete(actor)
    Ctrl->>PS: modify / delete
    Ctrl-->>C: 200-1 RsData

    Note over Rq,EH: 헤더·쿠키 둘 다 없음 401-1 / Bearer 아님 401-2 / 키 없음 401-3
    Note over E,EH: 수정 권한 없음 403-1 / 삭제 권한 없음 403-2
    EH-->>C: 실패 시 RsData(resultCode, msg)
```

- 글·댓글 **작성**도 같은 방식으로 `rq.getActor()`로 작성자를 구한다. (권한 체크만 없음)

## 구현 순서와 핵심 로직

### 1. 회원(Member) 도입
- 인증·인가를 하려면 먼저 "누가" 요청했는지 알아야 하므로 `Member` 엔티티를 만들었다.
- 필드: `username`, `password`, `nickname`, `apiKey`
- 회원이 생성될 때 `apiKey`를 **UUID로 자동 발급**한다.
- 서버 시작 시 샘플 회원 5명(`system`, `admin`, `user1~3`)을 생성한다.
  - 운영(`prod`)이 아니면 샘플 회원의 apiKey를 **username과 같게** 바꾼다. (예: `Bearer user1`) → 테스트할 때 UUID를 찾아볼 필요가 없다. (11번 참고)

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

### 4. 회원가입
- `POST /api/v1/members`로 `username`, `password`, `nickname`을 받아 회원을 만든다.
- 같은 `username`이 이미 있으면 `409-1` 예외로 막는다.
- 응답에는 `MemberDto`(id, 생성/수정일, 이름)만 담고, 비밀번호와 apiKey는 노출하지 않는다.

### 5. apiKey를 Authorization 헤더로 전달
- 처음에는 `apiKey`를 URL 파라미터(`?apiKey=...`)로 보냈지만, 주소에 인증정보가 드러나는 문제가 있다.
- 그래서 `Authorization: Bearer {apiKey}` **헤더**로 보내도록 바꿨다.
- 처음에는 컨트롤러마다 `@RequestHeader`로 헤더를 받았지만, 지금은 `Rq`가 대신 읽는다. (8번 참고)

### 6. 로그인 / 내 정보
- **로그인**: `username`, `password`를 받아 확인한다.
  - 아이디가 없으면 `401-1`, 비밀번호가 틀리면 `401-2`
  - 성공하면 회원 정보와 함께 **apiKey를 돌려주고, 같은 값을 `apiKey` 쿠키로도 내려준다.** (10번 참고)
- **내 정보**: `GET /api/v1/members/me`로 요청자(헤더 또는 쿠키의 apiKey)의 회원 정보를 돌려준다.

### 7. 인가(권한 체크): 내 글·댓글만 수정·삭제
- **인증**은 "요청한 사람이 누구인가"를, **인가**는 "그 사람이 이 일을 해도 되는가"를 확인하는 것이다.
- 권한 체크는 처음에 컨트롤러에 있었지만, 지금은 **엔티티 메서드**로 옮겼다.
  - `Post`, `PostComment`의 `checkActorCanModify(actor)` → 작성자가 아니면 `403-1`
  - `Post`, `PostComment`의 `checkActorCanDelete(actor)` → 작성자가 아니면 `403-2`
- 덕분에 컨트롤러는 "요청자 구하기 → 권한 체크 호출 → 처리"만 하면 된다.
- 작성자 비교에는 `equals()`를 쓴다. `BaseEntity.equals()`는 **id가 같으면 같은 엔티티**로 판단하도록 바꿨다.

### 8. Rq: 컨트롤러의 중복 인증 코드 모으기
- 컨트롤러마다 "헤더에서 apiKey를 꺼내 회원 찾기" 코드가 반복돼서, 이걸 `Rq` 클래스로 옮겼다.
- `rq.getActor()` 로직
  1. `Authorization` 헤더가 있으면 → `Bearer `로 시작하지 않을 때 `401-2`, 맞으면 뒤의 값을 apiKey로 쓴다.
  2. 헤더가 없으면 → `apiKey` 쿠키 값을 apiKey로 쓴다.
  3. 둘 다 없어서 apiKey가 비어 있으면 → `401-1` "로그인 후 이용해주세요."
  4. apiKey로 회원을 찾지 못하면 → `401-3`, 찾으면 그 회원을 돌려준다.
- 지금은 회원·글·댓글 컨트롤러 모두 `rq.getActor()` 한 줄로 요청자를 구한다.
- 빈 스코프
  - 처음에는 `@RequestScope`(요청마다 새 객체)로 만들었다.
  - 지금은 **싱글톤**(객체 1개)이다. `Rq`가 주입받는 `HttpServletRequest`는 스프링이 **프록시**로 넣어주기 때문에, 싱글톤이어도 매번 "현재 요청"을 가리킨다.

### 9. 오류 응답 통일
- `ServiceException(resultCode, msg)`을 도입해서, 어디서 예외가 나도 같은 형식으로 응답한다.
- `GlobalExceptionHandler`가 예외를 받아 `RsData`(`resultCode`, `msg`, `data`)로 변환한다.
- `resultCode` 앞자리(예: `401`, `400`)를 실제 HTTP 상태 코드로 사용한다.
- 파라미터 검증 실패(`ConstraintViolationException`)도 `필드-규칙-메시지` 형식으로 통일했다.

### 10. 쿠키 인증
- 헤더 방식은 클라이언트가 apiKey를 직접 저장하고 매 요청마다 헤더에 넣어야 한다.
- 쿠키는 **브라우저가 알아서 저장하고, 요청할 때마다 자동으로 보내준다.**
- 로그인 성공 시 `rq.setCookie("apiKey", apiKey)`로 쿠키를 내려준다.
  - `Path=/` → 사이트의 모든 경로 요청에 쿠키가 붙는다.
  - `HttpOnly` → 자바스크립트로 읽을 수 없어서 XSS로 apiKey를 훔치기 어렵다.
- `Rq`는 응답 쿠키를 쓰기 위해 `HttpServletResponse`도 주입받는다. (요청과 마찬가지로 프록시)
- `getActor()`는 **헤더를 먼저** 보고, 없을 때만 쿠키를 본다. → 앱(헤더)과 브라우저(쿠키)를 함께 지원한다.
- **로그아웃**은 서버가 쿠키를 직접 지울 수 없으므로, 같은 이름·경로의 쿠키를 **빈 값 + `maxAge 0`**으로 다시 내려서 브라우저가 지우게 한다.
  - `setCookie(name, value)`는 값이 비어 있으면 자동으로 `maxAge 0`(삭제)으로 만든다.
  - `deleteCookie(name)`는 `setCookie(name, null)`을 부르기만 한다. → 쿠키 생성 로직이 한 곳에만 있다.

### 11. 개발 편의 기능
- **AppConfig**: 현재 실행 프로필(`dev`, `test`, `prod`)을 어디서든 `AppConfig.isNotProd()`처럼 `static` 메서드로 확인할 수 있게 했다.
  - 스프링이 `Environment`를 주입할 때 `static` 필드에 저장해 둔다.
- **샘플 회원 apiKey 고정**: `Member.modifyApiKey()`를 추가하고, 운영이 아닐 때만 샘플 회원의 apiKey를 username으로 바꾼다.
- **Swagger 인증**: `SpringDocConfig`에 `bearerAuth` 보안 스킴을 등록하고, 회원·글·댓글 컨트롤러에 `@SecurityRequirement(name = "bearerAuth")`를 붙였다.
  - Swagger 화면의 **Authorize** 버튼에 apiKey(예: `user1`)를 넣으면 이후 요청에 `Authorization: Bearer ...` 헤더가 자동으로 붙는다.

## 실행

```bash
./gradlew bootRun
```

- Swagger: http://localhost:8080/swagger-ui/index.html
- H2 콘솔: http://localhost:8080/h2-console (JDBC URL `jdbc:h2:./db_dev`, 사용자 `sa`)
