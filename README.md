# p-14181-2 : 스프링부트, 인증, 인가

게시글/댓글 REST API(기반 프로젝트 `p-14172-2` 068)에 **인증·인가**를 붙여 나가는 프로젝트입니다.
현재 **122강까지** 진행한 상태입니다.

- Java 25 / Spring Boot 4.2.0 / Spring Data JPA / H2 / Lombok / Swagger(springdoc) / jjwt 0.13.0 / Spring Security

## 요청 흐름 한눈에 보기

### 공통 규칙
- 모든 응답은 `RsData { resultCode, msg, data }` 형식이다.
- 어디서든 `ServiceException`이 나면 `GlobalExceptionHandler`가 받아서 `RsData`로 바꿔 응답한다.
  - 단, 컨트롤러보다 앞에서 도는 `CustomAuthenticationFilter`의 예외는 필터가 직접 JSON(`resultCode`, `msg`)으로 응답한다. (16번 참고)
- **URL별 접근 규칙은 `SecurityConfig`가 정한다.** (18번 참고)
  - 공개: 글·댓글 조회(GET), 로그인·로그아웃, 회원가입(POST `/api/*/members`)
  - `/api/*/adm/**`: `ROLE_ADMIN`만
  - 그 밖의 `/api/*/**`: 로그인 필요 / API가 아닌 경로는 전부 허용
  - 로그인 안 함 → `401-1` "로그인 후 이용해주세요.", 권한 없음 → `403-1` "권한이 없습니다." (시큐리티가 직접 JSON 응답)
- `resultCode`의 앞 3자리(`200`, `401`, `403` …)가 그대로 HTTP 상태 코드가 된다.
- 로그인이 필요한 API는 인증정보를 둘 중 하나로 보내면 된다.
  - `Authorization: Bearer {apiKey} {accessToken}` 헤더 (우선, accessToken은 생략 가능)
  - 헤더가 없으면 로그인 때 받은 `apiKey`, `accessToken` **쿠키**
- 서버는 **accessToken(JWT)을 먼저** 확인하고, 없거나 만료·위조됐으면 **apiKey로 대체** 인증한다.
  - accessToken이 유효하면 **DB 조회 없이** 토큰 내용만으로 요청자를 만든다.
  - accessToken을 보냈는데 무효였다면, apiKey로 찾은 회원에게 **새 accessToken을 재발급**해 `accessToken` 쿠키와 `Authorization` 응답 헤더로 돌려준다.

### 1. 회원가입 `POST /api/v1/members`
`ApiV1MemberController.join` → `MemberService.join` (중복 아이디면 `409-1`) → `MemberRepository.save` → `201-1` + `MemberDto`

### 2. 로그인 `POST /api/v1/members/login`
`ApiV1MemberController.login` → `MemberService.findByUsername` (없으면 `401-1`) → `MemberService.checkPassword`로 **BCrypt 비교** (다르면 `401-1`) → `MemberService.genAccessToken`으로 **accessToken(JWT) 발급** → `apiKey`, `accessToken` **쿠키 발급** → `200-1` + `MemberDto` + **apiKey** + **accessToken**

### 3. 내 정보 조회 `GET /api/v1/members/me`
`ApiV1MemberController.me` → `rq.getActor()` (헤더 또는 쿠키로 인증, 실패하면 `401-x`) → `MemberService.findById(actor.getId())`로 **DB에서 다시 조회** → `MemberWithUsernameDto` (RsData로 감싸지 않음)
- 토큰으로 만든 actor에는 `id`, `username`, `name`만 있고 생성일·수정일이 없으므로, 전체 정보가 필요한 곳에서는 DB에서 다시 읽는다.
- 본인 정보이므로 로그인 아이디(`username`)까지 보여준다.

### 4. 로그아웃 `DELETE /api/v1/members/logout`
`ApiV1MemberController.logout` → `rq.deleteCookie("apiKey")`, `rq.deleteCookie("accessToken")` (빈 값 + `maxAge 0` 쿠키를 내려 브라우저가 지우게 함) → `200-1` "로그아웃 되었습니다."

### 5. 관리자 API `/api/v1/adm/**`
- `GET /api/v1/adm/members` → 회원 전체 `List<MemberWithUsernameDto>`
- `GET /api/v1/adm/members/{id}` → 회원 단건 `MemberWithUsernameDto`
- `GET /api/v1/adm/posts/count` → `{ "all": 전체 글 수 }`
- 공통: 컨트롤러에 들어오기 전에 시큐리티가 막는다. 로그인 안 했으면 `401-1`, `ROLE_ADMIN`이 없으면 `403-1` "권한이 없습니다." (컨트롤러에는 권한 체크 코드가 없다)

### 6. 글·댓글 수정·삭제
- 글: `PUT|DELETE /api/v1/posts/{id}`
- 댓글: `PUT|DELETE /api/v1/posts/{postId}/comments/{id}`

```mermaid
sequenceDiagram
    participant C as Client
    participant F as CustomAuthenticationFilter
    participant MS as MemberService
    participant Rq as Rq (요청 스코프)
    participant SC as SecurityConfig 인가
    participant Ctrl as 글/댓글 컨트롤러
    participant PS as PostService
    participant E as Post / PostComment
    participant EH as GlobalExceptionHandler

    C->>F: 요청 + Authorization: Bearer {apiKey} {accessToken} 또는 쿠키
    alt accessToken 검증 성공
        F->>MS: payload(accessToken)
        MS-->>F: {id, username, name}
        Note over F: new Member(id, username, name) (DB 조회 없음)
    else accessToken 없음·만료·위조
        F->>MS: findByApiKey(apiKey)
        MS-->>F: Member
        opt accessToken을 보냈는데 무효였다면
            F->>MS: genAccessToken(member)
            Note over F: 새 토큰을 accessToken 쿠키 + Authorization 응답 헤더로
        end
    end
    F->>Rq: setActor(member)
    Note over F: SecurityUser(권한: 관리자면 ROLE_ADMIN) → SecurityContext 저장
    Note over F,C: 필터 예외는 필터가 직접 JSON 응답 (Bearer 아님 401-2 / 키 없음 401-3)
    F->>SC: 다음 단계로
    Note over SC,C: 로그인 필요인데 인증 없음 401-1 / 권한 없음 403-1 (시큐리티가 직접 JSON 응답)
    SC->>Ctrl: 통과
    Ctrl->>Rq: getActor() (저장된 값만 꺼냄, 인증 재실행 없음)
    Rq-->>Ctrl: actor
    Ctrl->>PS: findById (댓글은 findCommentById까지)
    PS-->>Ctrl: Post / PostComment
    Ctrl->>E: checkActorCanModify / checkActorCanDelete(actor)
    Ctrl->>PS: modify / delete
    Ctrl-->>C: 200-1 RsData

    Note over E,EH: 수정 권한 없음 403-1 / 삭제 권한 없음 403-2
    EH-->>C: 실패 시 RsData(resultCode, msg)
```

- 글·댓글 **작성**도 같은 방식으로 `rq.getActor()`로 작성자를 구한다. (권한 체크만 없음)
- 인증은 **필터에서 딱 한 번**만 한다. 컨트롤러의 `rq.getActor()`는 필터가 넣어둔 회원을 꺼내기만 한다. (19번 참고)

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
- 비밀번호는 **BCrypt로 암호화**해서 저장한다. (15번 참고)
- 응답에는 `MemberDto`(id, 생성/수정일, 이름)만 담고, 비밀번호와 apiKey는 노출하지 않는다.

### 5. apiKey를 Authorization 헤더로 전달
- 처음에는 `apiKey`를 URL 파라미터(`?apiKey=...`)로 보냈지만, 주소에 인증정보가 드러나는 문제가 있다.
- 그래서 `Authorization: Bearer {apiKey}` **헤더**로 보내도록 바꿨다.
- 처음에는 컨트롤러마다 `@RequestHeader`로 헤더를 받았지만, 지금은 `Rq`가 대신 읽는다. (8번 참고)

### 6. 로그인 / 내 정보
- **로그인**: `username`, `password`를 받아 확인한다.
  - 아이디가 없으면 `401-1`, 비밀번호가 틀려도 `401-1` (104강부터 `checkPassword`가 던짐)
  - 성공하면 회원 정보와 함께 **apiKey와 accessToken을 돌려주고, 같은 값을 쿠키로도 내려준다.** (10번, 12번 참고)
- **내 정보**: `GET /api/v1/members/me`로 요청자(헤더 또는 쿠키의 인증정보)의 회원 정보를 `MemberWithUsernameDto`로 돌려준다. (14번 참고)

### 7. 인가(권한 체크): 내 글·댓글만 수정·삭제
- **인증**은 "요청한 사람이 누구인가"를, **인가**는 "그 사람이 이 일을 해도 되는가"를 확인하는 것이다.
- 권한 체크는 처음에 컨트롤러에 있었지만, 지금은 **엔티티 메서드**로 옮겼다.
  - `Post`, `PostComment`의 `checkActorCanModify(actor)` → 작성자가 아니면 `403-1`
  - `Post`, `PostComment`의 `checkActorCanDelete(actor)` → 작성자가 아니면 `403-2`
- 덕분에 컨트롤러는 "요청자 구하기 → 권한 체크 호출 → 처리"만 하면 된다.
- 작성자 비교에는 `equals()`를 쓴다. `BaseEntity.equals()`는 **id가 같으면 같은 엔티티**로 판단하도록 바꿨다.

### 8. Rq: 컨트롤러의 중복 인증 코드 모으기
> 107강부터 아래 인증 로직은 `CustomAuthenticationFilter`로 옮겨졌고, 122강부터 `Rq`는 회원을 **보관만** 한다. (16, 19번 참고) 아래는 그 당시 `getActor()`의 흐름이다.

- 컨트롤러마다 "헤더에서 apiKey를 꺼내 회원 찾기" 코드가 반복돼서, 이걸 `Rq` 클래스로 옮겼다.
- `rq.getActor()` 로직
  1. `Authorization` 헤더가 있으면 → `Bearer `로 시작하지 않을 때 `401-2`, 맞으면 `split(" ", 3)`으로 나눠 두 번째 칸은 apiKey, 세 번째 칸(있으면)은 accessToken으로 쓴다.
  2. 헤더가 없으면 → `apiKey`, `accessToken` 쿠키 값을 쓴다.
  3. apiKey가 비어 있으면 → `401-1` "로그인 후 이용해주세요."
  4. accessToken이 있고 검증에 성공하면 → payload의 `id`, `username`, `name`으로 `new Member(id, username, name)`을 만든다. **DB 조회 없음**
  5. accessToken이 없거나 실패하면 → apiKey로 회원을 찾고, 못 찾으면 `401-3`
  6. accessToken을 **보냈는데 무효**였다면(만료 등) → 새 accessToken을 발급해 `accessToken` 쿠키와 `Authorization` 응답 헤더에 담는다.
- 지금은 회원·글·댓글 컨트롤러 모두 `rq.getActor()` 한 줄로 요청자를 구한다.
- 빈 스코프
  - 처음에는 `@RequestScope`(요청마다 새 객체)로 만들었다.
  - 40강에서 **싱글톤**(객체 1개)으로 바꿨다. `Rq`가 주입받는 `HttpServletRequest`는 스프링이 **프록시**로 넣어주기 때문에, 싱글톤이어도 매번 "현재 요청"을 가리킨다. (그때는 `Rq`가 필드에 상태를 저장하지 않았다)
  - 122강에서 `actor` 필드를 갖게 되면서 다시 `@RequestScope`가 됐다. (19번 참고)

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

### 12. JWT accessToken
- **왜?** apiKey 방식은 요청마다 `findByApiKey`로 DB를 조회해야 한다. JWT는 회원 정보(`id`, `username`)를 토큰 안에 담고 **서버 비밀키로 서명**하므로, 서명만 검증하면 DB 없이도 요청자를 알 수 있다.
  - 형식: `헤더.페이로드.서명`. 페이로드는 암호화가 아닌 Base64라 **누구나 읽을 수 있으니** 비밀번호 같은 민감 정보는 넣지 않는다.
- **도구 준비 (64~73강)**
  - `build.gradle.kts`에 jjwt(`api`, `impl`, `jackson`)를 추가했다.
  - `Ut.jwt` (`standard/util`, 프로젝트와 무관한 범용 유틸)
    - `toString(secret, expireSeconds, body)` → 발급 시간·만료 시간을 넣고 서명한 토큰 생성
    - `isValid(secret, jwt)` → 파싱 중 예외(서명 불일치, 만료)가 나면 `false`
    - `payload(secret, jwt)` → 검증 성공 시 내용을 `Map`으로, 실패 시 `null`
  - `AuthTokenService`
    - `genAccessToken(member)` → `{id, username}`을 담은 토큰 발급
    - `payload(accessToken)` → 검증 후 `{id, username}` 추출
  - 비밀키(`custom.jwt.secretKey`)와 만료시간(`custom.accessToken.expirationSeconds`, **20분**)은 `application.yaml`에서 `@Value`로 주입한다.
  - `MemberService`가 `AuthTokenService`를 감싸서, 컨트롤러와 `Rq`는 `MemberService`만 알면 된다.
- **발급 (74강)**: 로그인 성공 시 accessToken을 응답과 `accessToken` 쿠키(`Path=/`, `HttpOnly`)로 내려주고, 로그아웃 때 함께 지운다.
- **사용 (75강)**: `Rq.getActor()`가 accessToken을 먼저 쓰고, 실패하면 apiKey로 대체한다. (8번 참고)
  - accessToken은 짧게(20분) 살아서 탈취돼도 피해가 적다. 만료되면 apiKey가 **예비 인증 수단** 역할을 한다.
- 테스트: `AuthTokenServiceTest`에서 jjwt 직접 사용(`t2`) → `Ut.jwt`(`t3`) → `AuthTokenService`(`t4`) 순서로 검증한다.

### 13. DB 조회 없는 인증과 토큰 재발급 (76~89강)
- **토큰만 믿는 인증 확인 (81강)**: 글 쓰기 테스트 `t14`(헤더), `t15`(쿠키)는 **apiKey가 틀려도 accessToken이 유효하면 성공**하는지 확인한다.
- **토큰으로 회원 객체 만들기 (84~86강)**
  - `Member(int id, String username, String name)` 생성자를 추가했다. DB에서 읽지 않은, 요청 처리용 "가벼운" 회원 객체다.
  - id를 넣으려고 `BaseEntity`의 `id`에 `@Setter(PROTECTED)`를 붙였다. → 자식 엔티티만 바꿀 수 있고 외부에서는 못 바꾼다.
  - 글·댓글 응답에 작성자 이름(`authorName`)이 필요하므로 토큰 payload에 **`name`도 추가**했다. (`id`, `username`, `name`)
  - 그래서 `Rq`는 토큰이 유효하면 `findById` 없이 바로 회원 객체를 만든다.
- **내 정보는 DB에서 다시 조회 (87강)**: 토큰으로 만든 회원에는 생성일·수정일이 없으므로 `me()`는 `findById`로 전체 정보를 읽는다.
- **accessToken 자동 재발급 (88강)**
  - accessToken이 만료되면 매번 apiKey로 DB를 조회하게 된다. 그래서 **apiKey로 찾은 회원에게 새 토큰을 발급**해 돌려준다.
  - 브라우저는 `accessToken` 쿠키가 자동으로 바뀌고, 앱은 응답의 `Authorization` 헤더에서 새 토큰을 꺼내 쓰면 된다.
  - 테스트 `t7`(회원 컨트롤러): 틀린 accessToken + 올바른 apiKey로 `/me`를 요청하면 새 토큰이 쿠키와 헤더에 같은 값으로 온다.
- **만료 실습 (89강)**: 만료시간을 잠깐 10초로 줄여 재발급을 눈으로 확인한 뒤 다시 20분으로 되돌렸다.

### 14. 관리자 기능 (90~94강)
- **보는 사람에 따라 DTO 나누기 (90~91강)**
  - `MemberDto`에는 로그인 아이디(`username`)가 없다. 남의 글 작성자 정보에 아이디까지 보이면 안 되기 때문이다. → **최소 공개 원칙**
  - 관리자와 본인에게는 아이디가 필요하므로 `MemberWithUsernameDto`(`id`, 생성/수정일, `username`, `name`)를 따로 만들었다.
  - `/me`도 이 DTO를 돌려주도록 바꿨다. (91강은 테스트를 먼저 바꾸고, 91-2강에서 컨트롤러를 맞췄다.)
  - 조회 API는 `RsData`로 감싸지 않고 DTO를 그대로 응답한다.
- **관리자용 컨트롤러 분리**: 일반 API와 URL을 나눠 `/api/v1/adm/...` 아래에 둔다. → 관리자 경로만 따로 다루기 쉽다.
  - `ApiV1AdmMemberController`: 회원 다건(`MemberService.findAll`)과 단건 조회
  - `ApiV1AdmPostController`: 글 개수(`PostService.count`), 응답은 `AdmPostCountResBody(long all)`
- **관리자 인가 (92~93강)**
  - `Member.isAdmin()` → username이 `system` 또는 `admin`이면 관리자 (임시 방식, 나중에는 권한 필드로 바꾸는 게 보통)
  - 관리자 API는 모두 `getActor()` 후 `isAdmin()`이 아니면 `403-1`
  - `isAdmin()`은 username만 보므로, 토큰으로 만든 가벼운 회원 객체로도 판단할 수 있다.
- 테스트
  - `ApiV1AdmMemberControllerTest`: admin이면 다건(`t1`)·단건(`t2`) 조회 성공, user1이면 `403-1`(`t3`, `t4`)
  - `ApiV1AdmPostControllerTest`: admin으로 `count` 조회(`t1`)

### 15. Spring Security 도입 (96~105강)
- **의존성 (96강)**: `spring-boot-starter-security`(+ 테스트용 `-security-test`). 추가만 하면 기본으로 **모든 요청에 로그인을 요구**한다.
- **SecurityConfig (97강)**: `SecurityFilterChain` 빈으로 기본 설정을 덮어쓴다.
  - 지금은 `/**`를 모두 `permitAll()`로 열어 두고, 인증은 아직 `Rq`가 한다. (시큐리티는 틀만 먼저 깔아 둔 단계)
  - `frameOptions(sameOrigin)` → H2 콘솔이 iframe으로 그려지도록 허용
  - `csrf(disable)` → 세션·폼 기반이 아닌 REST API라서 끈다. (켜 두면 POST/PUT/DELETE가 403)
- **비밀번호 암호화 (104강)**
  - `PasswordEncoder` 빈으로 `BCryptPasswordEncoder`를 등록했다. (108-2강에서 `SecurityConfig` → `AppConfig`로 이동, 16번 참고)
  - 회원가입: `passwordEncoder.encode(password)`로 암호화해서 저장한다.
  - 로그인: `MemberService.checkPassword()`가 `passwordEncoder.matches(평문, 해시)`로 비교한다.
  - BCrypt는 솔트 때문에 같은 비밀번호도 매번 다른 해시가 나오므로 `equals`가 아니라 **`matches`로 비교**해야 한다. 해시는 되돌릴 수 없다(단방향).
- **CustomAuthenticationFilter (105강)**
  - `OncePerRequestFilter`를 상속한 필터. 요청당 한 번 실행되고, 지금은 요청 URI를 debug 로그로 찍고 다음으로 넘기기만 한다.
  - `addFilterBefore(..., UsernamePasswordAuthenticationFilter.class)`로 시큐리티 기본 로그인 필터 **앞에** 등록했다.
  - 107강부터 `Rq.getActor()`가 하던 인증(apiKey, accessToken 읽기)을 이 필터로 옮겼다. (16번 참고)
  - `logging.level.com.back: DEBUG`로 우리 패키지의 debug 로그를 출력한다.

### 16. 인증 필터로 인증 옮기기 (107~112강)
- `Rq.getActor()`에 있던 인증 로직을 `CustomAuthenticationFilter.work()`로 **그대로 옮겼다.** 요청이 컨트롤러에 닿기 전에 필터에서 인증이 끝난다.
  1. `/api/`로 시작하지 않는 요청(Swagger, H2 콘솔 등)은 그냥 통과
  2. 로그인·로그아웃·회원가입처럼 인증이 필요 없는 API도 통과
  3. 헤더(`Bearer {apiKey} {accessToken}`) 또는 쿠키에서 apiKey와 accessToken을 읽는다. Bearer 형식이 아니면 `401-2`
  4. 둘 다 없으면 **그냥 통과** (비로그인 요청. 로그인이 꼭 필요한 API는 나중에 인가 단계에서 막는다)
  5. accessToken이 유효하면 DB 조회 없이 `new Member(id, username, name)`, 아니면 `findByApiKey` (없으면 `401-3`)
  6. accessToken을 보냈는데 무효였다면 새 토큰을 쿠키와 `Authorization` 응답 헤더로 재발급
- **필터 예외는 직접 응답**: 필터는 `DispatcherServlet`(컨트롤러) 바깥이라 `GlobalExceptionHandler`가 잡지 못한다. 그래서 `doFilterInternal`에서 `ServiceException`을 잡아 상태 코드와 JSON 본문을 직접 써 준다.
  - 그래서 잘못된 apiKey 테스트는 컨트롤러까지 가지 않으므로 `handler()` 검증을 빼고 `401-3` 응답만 확인한다. (112강)
- **Rq 메서드 공개 (108, 111강)**: 필터가 헤더·쿠키를 다루도록 `getHeader`, `setHeader`, `getCookieValue`를 `public`으로 바꿨다. `setHeader`는 빈 값이면 응답 헤더를 빈 문자열로 덮어쓴다.
- **순환 참조 해결 (108-2강)**: `SecurityConfig` → 필터 → `MemberService` → `PasswordEncoder`(SecurityConfig 안의 빈)로 의존이 한 바퀴 돈다. 그래서 `PasswordEncoder` 빈을 `AppConfig`로 옮겼다.

### 17. 인증 결과를 SecurityContext에 저장 (114~115강)
- **문제**: 필터가 회원을 찾고도 어디에도 저장하지 않아, 컨트롤러가 `rq.getActor()`로 인증을 한 번 더 했다.
- **`SecurityContextHolder`**: 요청(스레드)마다 하나씩 있는 "로그인 정보 보관함". 구조는 `SecurityContext` → `Authentication` → principal(`UserDetails`). 보관함에 `Authentication`이 있으면 시큐리티는 그 요청을 **인증된 요청**으로 본다.
- **필터 끝에서 저장 (114강)**: `work()`의 `filterChain.doFilter()` 직전에
  1. `UserDetails` 생성 (비밀번호는 `""` — 이미 apiKey/토큰으로 인증했으므로, 권한은 아직 `List.of()`)
  2. `new UsernamePasswordAuthenticationToken(user, password, authorities)` — 권한을 받는 생성자라 **인증 완료** 상태로 만들어진다.
  3. `SecurityContextHolder.getContext().setAuthentication(authentication)`
  - 공개 경로나 인증 정보 없는 요청은 앞에서 return 하므로 보관함이 비어 있다.
- **`SecurityUser` (115강)**: 기본 `User`를 상속해 `id`, `name` 필드를 더했다. 보관함에서 꺼냈을 때 DB 조회 없이 id·이름을 쓸 수 있게 하려는 것. 생성자는 `super(username, "", authorities)`로 비밀번호를 비워 둔다.
- 이 시점까지는 컨트롤러가 `rq.getActor()`로 한 번 더 인증했다. 122강에서 해결 (19번 참고)

### 18. 인가를 시큐리티로 옮기기 (118~120강)
- **문제**: 관리자 컨트롤러마다 `rq.getActor()` → `isAdmin()` → `403-1` 코드가 반복됐다. 어떤 URL이 로그인이 필요한지도 코드 곳곳에 흩어져 있었다.
- **권한 부여 (118강)** `CustomAuthenticationFilter`: `member.isAdmin()`이면 `SimpleGrantedAuthority("ROLE_ADMIN")`을 `SecurityUser`의 권한 목록에 넣는다.
- **URL 규칙 (119, 120강)** `SecurityConfig.authorizeHttpRequests`: 위에서부터 **처음 맞는 규칙**이 적용된다.
  1. GET 글·댓글 목록/단건 → `permitAll()` (`{id:\d+}`처럼 숫자만 받게 제한)
  2. 로그인·로그아웃, POST 회원가입 → `permitAll()`
  3. `/api/*/adm/**` → `hasRole("ADMIN")` (`ROLE_` 접두사는 자동으로 붙는다)
  4. 나머지 `/api/*/**` → `authenticated()`
  5. 그 외(Swagger, H2 콘솔 등) → `permitAll()`
- **401/403 응답 (119-3강)** `exceptionHandling`
  - `authenticationEntryPoint`: 인증 안 된 요청이 막히면 `401` + `{"resultCode":"401-1","msg":"로그인 후 이용해주세요."}`
  - `accessDeniedHandler`: 인증은 됐지만 권한이 없으면 `403` + `{"resultCode":"403-1","msg":"권한이 없습니다."}`
- **컨트롤러 정리 (119-4강)**: `ApiV1AdmMemberController`, `ApiV1AdmPostController`에서 `Rq`와 수동 권한 체크를 지웠다.
- **테스트 (119-2, 120-2강)**: 권한 없음(관리자 API)·로그인 안 함(글 쓰기) 요청은 컨트롤러까지 가지 않으므로 `handler()` 검증을 뺐다.

### 19. Rq는 보관만: 이중 인증 없애기 (121~122강)
- **문제**: 필터가 이미 회원을 찾았는데, 컨트롤러의 `rq.getActor()`가 헤더 파싱·토큰 검증·DB 조회를 **처음부터 다시** 했다. 같은 인증 로직이 필터와 `Rq` 두 군데에 있었다.
- **121강 (실습)**: `SecurityConfig`에서 글 단건 조회(`GET /api/*/posts/{id:\d+}`) 공개 규칙을 빼 보고(비로그인 → `401-1`) 다시 넣는다. 최종 코드 변화는 없다.
- **`Rq` (122강)**
  - `getActor()`의 인증 로직을 모두 지우고 `actor` 필드 + getter/setter만 남겼다. 컨트롤러 쪽 `rq.getActor()` 호출은 그대로다.
  - `MemberService`, `ServiceException` 의존이 사라졌다.
  - **`@RequestScope`를 다시 붙였다.** 이제 `Rq`가 필드(`actor`)에 상태를 저장하므로, 싱글톤이면 동시에 들어온 요청들이 같은 `actor`를 덮어쓰게 된다. 요청마다 새 `Rq`가 있어야 안전하다.
- **`CustomAuthenticationFilter` (122강)**: 회원을 확정한 뒤(재발급 처리 다음) `rq.setActor(member)`로 넘겨 준다.
- 결과: 인증은 **필터에서 한 번만**, 컨트롤러는 꺼내 쓰기만 한다. 테스트 변화는 없다.

## 실행

```bash
./gradlew bootRun
```

- Swagger: http://localhost:8080/swagger-ui/index.html
- H2 콘솔: http://localhost:8080/h2-console (JDBC URL `jdbc:h2:./db_dev`, 사용자 `sa`)
- 104강 이전에 만든 `db_dev`에는 암호화되지 않은 비밀번호가 남아 있어 로그인이 실패한다. 서버를 끄고 `db_dev.mv.db`를 지운 뒤 다시 실행하면 샘플 회원이 새로 만들어진다.

## /lec 스킬로 공부하는 법
이 README와 커밋은 Claude Code의 개인 스킬 `/lec`(`~/.claude/skills/lec`)로 관리한다. **코드는 내가 직접 구현하고**, 스킬은 설명·리뷰·기록만 맡는다.

1. **예습**: 구현 전에 `/lec`(다음 1~3강) 또는 `/lec 125`(125강까지)를 실행한다.
   - 강사 레포(`jhs512/p-14181-2`)의 강의 태그를 읽어 "무엇을 하려는지 / 어떤 파일에서 어떻게 구현하는지"를 강의처럼 설명하고, 파일별 과제 목록을 준다.
2. **직접 구현**: 과제대로 코드를 작성한다.
3. **리뷰·기록**: 다시 `/lec 125`를 실행한다.
   - 강사 코드와 비교해 **동작이 다른 곳만** 위치와 이유로 짚는다. (스타일 차이는 넘어감, 고친 코드는 주지 않음)
   - 전체 테스트를 돌린다.
   - 문제가 없으면 내 코드를 **수정 없이** 기능 단위로 커밋하고, README를 업데이트해 따로 커밋한다.
   - 문제가 있으면 커밋하지 않고 멈춘다.
4. **push**: 기본은 하지 않는다. `/lec 125 push`처럼 `push`를 붙였을 때만 한다.

- 스킬은 **코드 파일을 절대 수정하지 않는다.** (README와 git 작업만)
- 직접 고치기 어려우면 `/edy`(범위를 정해 수정 허용), 정답이 궁금하면 `/ans`(정답만 공개)를 쓴다.
