# Messagio Android CDP SDK (`msgmcp`)

[설치 안내 · Installation](../README.md)

`POST /v1/client/batch` 계약을 구현하는 Android용
이벤트 수집 SDK입니다. / An Android SDK for the client batch route of the Messagio CRM ingest
contract.

| Module | What it is | Verified here |
| --- | --- | --- |
| `core/` | Pure Kotlin/JVM: JSON, validation, clock rule, batch splitting, identity token inspection, backoff, transport, queue, `MsgmcpCdp` client | Yes, `Gradle` (JUnit 5) |
| `android/` | Thin wrapper: filesDir queue, SharedPreferences stores, ProcessLifecycleOwner flush, push service, notification builder, tap trampoline | `Gradle` (Robolectric, JUnit 4); never run on a device |

> **중요 / Important:** `android/` 모듈은 Android SDK가 있는 환경에서 `-PwithAndroid=true`로
> **컴파일, AAR 빌드, Robolectric 단위 테스트까지 확인**되었습니다. 실제 기기 동작은
> 검증되지 않았습니다. 기본 빌드에서는 제외되며, `-PwithAndroid=true`를 줄 때만 포함됩니다.
>
> The `android/` module **compiles and assembles** with `-PwithAndroid=true` on a machine with an
> Android SDK (ANDROID_HOME or local.properties `sdk.dir`), and its Robolectric unit tests pass
> (`Gradle`). Real-device behaviour is unverified. It is excluded from the default build and is included only
> with `-PwithAndroid=true`.
>
> ```sh
> ANDROID_HOME=/path/to/sdk ./gradlew :android:assembleDebug -PwithAndroid=true
> ```

## 한국어 빠른 시작

1. 위 설치 안내에서 앱에 SDK를 추가하세요.
2. `Application.onCreate`에서 한 번 초기화합니다. `baseUrl`은 배포마다 다르므로 필수입니다.

   ```kotlin
   class App : Application() {
       lateinit var cdp: MsgmcpCdp
       override fun onCreate() {
           super.onCreate()
           cdp = MsgmcpCdpAndroid.create(this, publishableKey = "pk_...", baseUrl = "https://api.messag.io")
       }
   }
   ```

3. 동의: 기본값은 `PENDING`입니다. 이 동안 이벤트는 메모리에만 있고 저장·전송되지 않습니다.
   `cdp.setConsent(true)`는 동의를 저장하고 전송을 시작하며, `setConsent(false)`는 대기열을 버립니다.

4. 이벤트: `cdp.track("checkout:step_2", mapOf("plan" to "pro"))`. 잘못된 이벤트는 기기에서 버리고
   `MsgmcpCallbacks.onError`로 알립니다. 이벤트 이름·속성 키가 개인정보처럼 보이면 `onWarning`만 호출합니다.

5. 로그인 사용자: 앱 **백엔드**가 워크스페이스 identity secret으로 서명한 HS256 identity token을 발급하고,
   앱은 그것을 그대로 넘깁니다. 시크릿은 절대 앱에 넣지 마세요.

   ```kotlin
   cdp.identify(userId = "user-42", identityToken = tokenFromYourBackend, traits = mapOf("plan" to "pro"))
   cdp.reset() // 로그아웃
   ```

   `user_id`는 토큰 만료까지 30초 넘게 남았을 때만 붙고, 모든 항목에는 항상 `anonymous_id`가 붙습니다.
   서버가 `401 identity_token_invalid`를 주면 토큰을 잊고 `user_id`/`traits`를 뺀 뒤 한 번만 다시 보냅니다.

## 선택 기능 · 제품 행동 분석

`Application.onCreate`에서 한 번 생성하면 `ProcessLifecycleOwner`로 앱 전경 진입과 배경 전환을 감지합니다. JVM 코어만 쓰는 앱은 `MsgmcpConfig`에서 같은 옵션을 켜고 직접 `appOpened()`, `appBackgrounded()`를 호출하세요. 이미 전경에 있을 때 분석 동의를 처음 받았다면 동의 직후에 `appOpened()`를 호출할 수 있습니다.

```kotlin
val cdp = MsgmcpCdpAndroid.create(
    context = applicationContext,
    publishableKey = "pk_0123456789abcdef0123456789abcdef",
    baseUrl = "https://api.messag.io",
    productAnalytics = true,
)
// Only after the user grants analytics consent.
cdp.setConsent(analytics = true)
cdp.appOpened()
// At the corresponding navigation and click callbacks.
cdp.screenViewed("checkout")
cdp.elementClicked("pay_button")
```

분석 동의가 있고 `productAnalytics`를 켰을 때만 아래 신호를 기존 이벤트 큐에 넣습니다. 기본값은 꺼짐입니다. 동의 전에 발생한 신호를 나중에 보내지 않습니다. 화면과 버튼은 직접 연결합니다. URL, 화면 제목, 버튼 문구, 사용자 ID, 입력값은 넘기지 마세요. 코드에 정한 고정 키를 사용하세요. 소문자로 시작하는 영문 소문자, 숫자, 밑줄, 점, 하이픈 조합만 64자까지 허용하며 연속된 숫자 6개 이상은 거부합니다.

| 이벤트 | 기록 시점 |
|---|---|
| `session.started` | 첫 활성 신호 직전 및 마지막 활성 신호로부터 30분 이상 지난 다음 활성 신호 직전 |
| `app.opened` | 전경 진입 |
| `app.backgrounded` | 활성 신호가 있었던 앱의 배경 전환 |
| `screen.viewed` | `screenViewed` 호출 시 `screen_key` 기록. 같은 세션에서 동일 화면이 연속되면 생략하고 배경에서 돌아오면 다시 기록 |
| `element.clicked` | `elementClicked` 호출마다 `element_key` 기록 |

활성 신호는 전경 진입, 화면 조회, 버튼 클릭입니다. 일반 `track` 호출은 세션 기준을 바꾸지 않습니다. 세션은 메모리에서만 유지하며 프로세스 재시작, 동의 철회, 로그아웃 시 `reset()`으로 초기화합니다. 배경 전환만으로 새 세션이 시작되지는 않습니다.

분석 동의를 철회하거나 `reset()`을 호출하면 이미 전송을 시작한 요청은 회수할 수 없지만, 남은 배치는 전송하지 않습니다. 바로 다시 동의해도 이전 배치는 재개되지 않습니다.

예를 들어 전경 진입 → 화면 조회 → 버튼 클릭 → 배경 전환은 세션 시작을 포함하여 최대 5건입니다. 수집된 이벤트는 기존 사용량에 포함될 수 있습니다. 같은 행동을 `track`으로 다시 보내지 마세요. 엄격한 스키마를 쓰는 워크스페이스라면 이벤트명과 속성을 먼저 등록하세요.

## English quick start

1. Add the SDK using the installation guide above.
2. Initialise once in `Application.onCreate` with `MsgmcpCdpAndroid.create(context, "pk_...", baseUrl)`.
   `baseUrl` is required because the ingest host differs per deployment.
3. Consent starts `PENDING`: events stay in memory only, nothing is persisted or sent. `setConsent(true)`
   persists the decision, the anonymous id and the queue and starts sending (and records
   `consent.analytics = GRANTED` on the profile); `setConsent(false)` drops the queue, the stored
   anonymous id and the stored token, and later events are ignored.
4. `track(event, properties)` validates locally against the contract; invalid items are dropped and
   reported via `MsgmcpCallbacks.onError`; PII-looking names and keys only trigger `onWarning`.
5. `identify(userId, identityToken, traits)` takes a token your **backend** signs (HS256, the workspace
   identity secret never ships in the app). The SDK only inspects shape, `alg` and `exp`; `user_id`
   is attached only while `exp > now + 30 s` and the token subject equals the item's user id.
   `reset()` on logout forgets the token, rotates the anonymous id and clears the queue (memory and disk).

Sending: every 5 s or at 20 queued items, batches of at most 100 items / 65 536 bytes, queue capped
at 500 (oldest dropped). Retries on 5xx, network errors and 429 except `profile_cap_reached` with
`min(60 s, 1 s * 2^attempt)` equal jitter, raised by `Retry-After`; other statuses drop the batch.
Items older than the server's 30-day window are dropped before sending. Items the server rejects
inside a 200 are never retried: `event_name_unregistered`, `invalid_event_id`, `dropped_consent` and
`too_old` go to `MsgmcpCallbacks.onDebug` once per code, any other code to `onError`. The android module flushes
when the process goes to the background (`ProcessLifecycleOwner` `onStop`).

Storage choice: the identity token is kept in app-private `SharedPreferences`, not
`EncryptedSharedPreferences` (deprecated androidx.security-crypto, known keyset corruption crashes).
The token is short-lived and write-only in effect; pass your own `TokenStore` for Keystore-backed storage.

Known limits: `MsgmcpCdpAndroid.create` reads the queue file when consent was granted earlier, so it
does a small disk read on the calling thread. Requires API 26+ (`java.util.Base64`).

## baseUrl 규칙과 로컬 서버 / The baseUrl rule and a local server

`baseUrl`은 `https://`여야 합니다. 평문 `http://`는 로컬 서버 주소 `localhost`, `127.0.0.1`, `[::1]`과
에뮬레이터가 개발 머신을 가리키는 `10.0.2.2`에만 허용됩니다. 그 밖의 `http://` 주소나 호스트가 없는 값은
`MsgmcpConfig`(`MsgmcpCdpAndroid.create`)에서 바로 `IllegalArgumentException`으로 실패합니다. Android 9
이상은 앱이 허용하지 않은 평문 HTTP를 실행 중에 막기 때문에, 전송할 때마다 실패하는 대신 설정 시점에 알립니다.

- 에뮬레이터에서 개발 머신의 서버(예: 포트 8080)에 붙을 때: `baseUrl = "http://10.0.2.2:8080"`.
- 실기기: `adb reverse tcp:8080 tcp:8080` 뒤 `baseUrl = "http://localhost:8080"`.
- SDK가 http를 받아도 앱의 평문 정책은 그대로입니다. Android 17 미만에서는 호스트 앱이 디버그 빌드의
  network security config로 `10.0.2.2`(그리고 쓰는 다른 로컬 호스트)에 평문 통신을 허용해야 합니다.

`baseUrl` must be `https://`. Plain `http://` is accepted only for a local server at `localhost`,
`127.0.0.1`, `[::1]` or `10.0.2.2` (the emulator's alias for your development machine). Any other
`http://` URL, or a value without a host, fails in `MsgmcpConfig` (`MsgmcpCdpAndroid.create`) with an
`IllegalArgumentException`: Android 9+ blocks cleartext HTTP the app has not allowed, so failing at
configuration time beats failing on every flush.

- Emulator to a server on your machine (say port 8080): `baseUrl = "http://10.0.2.2:8080"`.
- Physical device: `adb reverse tcp:8080 tcp:8080`, then `baseUrl = "http://localhost:8080"`.
- Accepting http does not change the app's cleartext policy. Below Android 17 the host app still
  needs a debug-only network security config that permits cleartext to `10.0.2.2` (and any other
  local host it uses):

```xml
<!-- app/src/debug/res/xml/network_security_config.xml -->
<network-security-config>
    <domain-config cleartextTrafficPermitted="true">
        <domain includeSubdomains="false">10.0.2.2</domain>
        <domain includeSubdomains="false">localhost</domain>
    </domain-config>
</network-security-config>
<!-- app/src/debug/AndroidManifest.xml:
     <application android:networkSecurityConfig="@xml/network_security_config" /> -->
```

The rule covers the URLs the SDK calls itself, which all derive from `baseUrl` (client batch, push
registration, receipts and consent). Push links are not checked: a tap or button URL is handed to
the OS (browser or the app's deep-link handler), never fetched by the SDK. The push image is the one
URL from a payload the SDK downloads, and it stays https only, with no local exception.

## 앱 푸시 (메시지오 Push)

같은 publishable key(`pk_…`)와 같은 CRM 클라이언트로 동작합니다. 두 번째 키나 두 번째 사용자 모델은 없습니다.
앱 푸시의 동작은 [Messagio developer guide](https://messag.io/developers)에서 확인하세요.

| 위치 | 내용 | 검증 |
| --- | --- | --- |
| `core/…/push/` | 페이로드 해석, 등록, 수신 확인 대기열, 동의 API, 문구 해시·결과 고지 | `Gradle`(공유 벡터 포함) |
| `android/…/push/` | `MsgmcpFirebaseMessagingService`, 알림 빌더, `POST_NOTIFICATIONS` 도우미, `MsgmcpConsentActivity` | `Gradle`(Robolectric). **실기기에서 실행된 적 없음** |

1. 앱에 Firebase를 붙입니다(`google-services` 플러그인과 앱의 `google-services.json`). FCM 서비스 계정 JSON은
   콘솔의 푸시 앱에 올립니다. SDK는 `firebase-messaging`을 `api`로 가져옵니다.
2. `Application.onCreate`에서 CRM 클라이언트 다음에 설치합니다.

   ```kotlin
   cdp = MsgmcpCdpAndroid.create(this, publishableKey = "pk_...", baseUrl = "https://api.messag.io")
   push = MsgmcpPushAndroid.install(
       this, cdp,
       PushConfig(appId = "pap_...", senderName = "메시지오"), // senderName: 결과 고지에 쓰는 전송자 명칭
       smallIcon = R.drawable.ic_stat_notify,
       deepLinkHandler = { context, link, data -> router.open(link); true },
   )
   ```

   FCM 토큰을 가져와 등록하고, 앱이 앞으로 올 때마다 알림 권한을 다시 읽어 바뀌면 다시 등록합니다.
   토큰·권한·사용자·앱 버전이 바뀌거나 24시간이 지나면 등록하며, OS가 토큰을 바꾸면 `previous_token`을 함께 보냅니다.
3. 로그인·로그아웃은 **푸시 객체로** 호출합니다. CRM 클라이언트로 전달하면서 기기도 프로필 사이로 옮깁니다.

   ```kotlin
   push.identify("user-42", identityTokenFromYourBackend) // 기기를 식별된 프로필로 이동
   push.reset()                                           // 로그아웃: 새 익명 프로필로 이동(reset: true)
   ```

   identity token이 만료되면 `user_id` 없이 등록하므로 기기가 로그아웃되지 않습니다.
4. 알림 권한(Android 13+): `MsgmcpPushPermission.shouldRequest(activity)`이면 `request(activity)`를 부르고,
   `onRequestPermissionsResult`에서 `MsgmcpPushPermission.onRequestPermissionsResult(this)`를 부릅니다.
   **OS 알림 권한은 광고 수신 동의가 아닙니다**(KISA Q&A 02-03).
5. 광고 수신 동의: 설정 메뉴에서 `startActivity(MsgmcpConsentActivity.intent(this))`를 엽니다. 앱 푸시 광고와
   야간(21시~08시) 광고 토글이 있고, 저장하면 "메시지오 / 2026-10-14 / 앱 푸시 광고 수신 동의 / 처리 완료" 형식의
   처리 결과를 보여 줍니다(시행령 제62조의2). 직접 만든 화면이라면 다음을 부릅니다.

   ```kotlin
   val result = push.setPushConsent(ad = true, night = false, wording = "광고성 정보 수신 동의 (앱 푸시)")
   showDialog(result.notices.joinToString("\n"))
   ```

   기본 문구는 `광고성 정보 수신 동의 (앱 푸시)`입니다. 바꾼 문구에 `광고`가 없으면 경고를 남기고 기본 문구를
   기록합니다("혜택 알림 동의"는 광고 동의가 아닙니다). 동의는 보여 준 문구의 SHA-256(`wording_hash`)과
   화면 id(`msgmcp.consent.v1`)를 증빙으로 붙여 배치의 identify 항목으로 가며, 기기 등록이 끝나
   `device_id`가 생긴 뒤에 전송됩니다. 로그인 상태면 프로필에도 함께 기록됩니다.
6. 수신: Android 푸시는 data 메시지이고 SDK가 알림을 그립니다(`system` 표시 방식은 아래 참고)(채널 기본값 `msgmcp_default`, https 이미지,
   고객 버튼 최대 2개, 광고면 마지막에 `수신거부`). 본문 탭은 `deep_link`(앱 콜백)를 `url`보다 먼저 열고,
   http(s)가 아닌 `url`도 딥 링크로 넘깁니다. `수신거부`는 로그인 없이 동의 화면을 바로 엽니다. 제목·본문은
   서버가 넣은 `(광고)`·명칭·수신거부 안내를 그대로 그립니다. `msgmcp_v`가 없는 메시지는 앱의 것이므로 건드리지 않습니다.
7. 수신 확인: 알림을 띄우면 `delivered`, 본문·버튼 탭은 `opened`, 밀어서 지우면 `dismissed`를 기록합니다.
   대기열(최대 500건, 저장소에 보존)은 CRM 배치와 같은 타이머로 `POST /v1/client/push/receipts`에 100건씩 보내며,
   CRM 수집 한도나 분석 동의에 묶이지 않습니다. `수신거부` 탭은 수신 확인을 보내지 않습니다.

### 표시 방식: `sdk`(기본) 또는 `system`

콘솔의 푸시 앱 설정에서 Android 표시 방식을 고릅니다(API: PAP01/PAP04의 `android_display`). 바꾼 값은
그 뒤에 접수하는 푸시부터 적용되고, 이미 예약·발송 중인 푸시는 접수 때의 방식을 유지합니다. 앱 코드는 바꿀
필요가 없습니다(SDK가 두 방식을 모두 처리합니다).

| | `sdk` (기본) | `system` |
| --- | --- | --- |
| 전송 형태 | data 메시지, SDK가 그림 | 광고가 아닌 푸시는 FCM `notification` + data. 앱이 백그라운드면 시스템이 그림 |
| 앱이 앞에 있을 때 | SDK가 그림, `delivered` 기록 | 같음(FCM이 `onMessageReceived`로 넘기면 SDK가 그리고 `delivered` 기록) |
| 앱이 뒤에 있거나 종료됐을 때 | 앱 프로세스가 깨어나야 표시됨 | 시스템이 표시. `delivered`는 기록되지 않음(콘솔: "측정 불가(시스템 표시)") |
| 탭(`opened`) | 기록 | 기록(아래 트램펄린) |
| 밀어서 지움(`dismissed`) | 기록 | 시스템이 그린 알림은 기록 안 됨 |
| 버튼 | 최대 2개 | 앱이 앞에 있을 때만(경고 `android_buttons_foreground_only`) |
| `not_delivered:*` 대체 발송 | 사용 가능 | 거부됨(`fallback_invalid`, `not_delivered_unmeasurable`). `no_device`·`no_consent`·`unregistered`는 그대로 |
| 광고 푸시 | data | **항상 data**(SDK만 `수신거부` 버튼과 로그인 없는 동의 화면을 붙일 수 있음) |

언제 `system`을 고르나: 앱이 백그라운드에서 SDK 코드를 안정적으로 실행하지 못해(느린 콜드 스타트, 초기화 실패 등)
정보성 푸시가 빠지는 앱. 사용자가 앱을 **강제 종료**하면 Android는 어떤 FCM 메시지도 전달하지 않으므로 어느 방식도
그 경우를 해결하지 못합니다(그때는 대체 발송이 답입니다). 도달률 지표와 "미도달 시 대체 발송"이 중요하면 `sdk`를
유지하세요. 광고 푸시는 어느 쪽이든 data 메시지라 이 차이가 없습니다.

`system`에서 SDK가 하는 일:
- `install`이 `msgmcp_default` 채널을 미리 만듭니다(서버는 `channel_id`로 이 채널을 지정). `install`은
  `Application.onCreate`에서 불러야 시스템이 그리기 전에 채널이 있습니다. 다른 채널을 지정하려면 앱이 그
  채널을 먼저 만들어 두세요.
- 시스템이 그린 알림을 누르면 FCM이 `click_action` `com.msgmcp.push.OPEN` 인텐트를 엽니다. SDK manifest의
  `MsgmcpPushTrampolineActivity`가 이 액션을 받아, 인텐트 extra의 `msgmcp_*` 값으로 푸시를 다시 읽고
  `msgmcp_rt`로 `opened`를 기록한 뒤 `deep_link`(앱 콜백) → `url` → 앱 순서로 엽니다. 액티비티는
  export되지 않습니다(FCM의 클릭 인텐트는 앱 자신의 PendingIntent).
- 탭을 직접 처리하려는 앱은 트램펄린의 인텐트 필터를 지우고(아래처럼 항목을 `tools:node="replace"`로 다시
  선언), 자기 액티비티에 같은 액션 필터를 달고 `onCreate`·`onNewIntent`에서 다음을 부릅니다. 인텐트마다 한 번만
  `opened`를 기록하고(화면 회전·최근 앱 목록에서 다시 열기는 무시), 라우팅할 푸시를 돌려줍니다.

  ```xml
  <activity android:name="com.msgmcp.cdp.android.push.MsgmcpPushTrampolineActivity"
      android:exported="false" android:excludeFromRecents="true" android:noHistory="true"
      android:taskAffinity="" android:theme="@android:style/Theme.Translucent.NoTitleBar"
      tools:node="replace" />
  ```

  ```kotlin
  MsgmcpPushAndroid.handleLaunchIntent(intent)?.let { push -> router.open(push.tap, push.data) }
  ```

확인되지 않은 것: 백그라운드(프로세스 종료 상태) 시스템 표시와 탭의 `opened` 기록은 실기기 확인 항목(go-live)이며 여기서 실행되지
않았습니다. Robolectric 테스트(`MsgmcpPushSystemDisplayTest`)가 클릭 인텐트 해석, 수신 확인, 라우팅, 앞 화면
그리기, 기본 채널을 다룹니다.

**이미 자체 `FirebaseMessagingService`가 있는 앱**은 SDK 서비스를 manifest에서 지우고 콜백을 넘깁니다.

```xml
<service android:name="com.msgmcp.cdp.android.push.MsgmcpFirebaseMessagingService" tools:node="remove" />
```

```kotlin
override fun onNewToken(token: String) = MsgmcpPushDelegate.onNewToken(this, token)
// Only after opting in to FirebaseMessaging.register() (see below):
override fun onRegistered(token: String) = MsgmcpPushDelegate.onNewToken(this, token)
override fun onMessageReceived(message: RemoteMessage) {
    if (!MsgmcpPushDelegate.onMessageReceived(this, message)) handleOwn(message)
}
```

FCM 토큰: `firebase-messaging` 25는 `getToken()`/`onNewToken`을 deprecated로 두고 `register()`/`onRegistered`를
권하지만, 새 방식은 앱 manifest에 `<meta-data android:name="firebase_messaging_installation_id_enabled"
android:value="true" />`를 넣은 앱에서만 동작합니다. SDK는 이 값을 읽어, 켜져 있으면 `register()`를 부르고 토큰을
`onRegistered`로 받으며, 꺼져 있으면(기본) 기존 `getToken()`을 씁니다. 두 경로 모두 실기기에서 확인되지 않았습니다.

주의: CRM 분석 동의가 `PENDING`인 동안 CRM SDK는 익명 id를 저장하지 않으므로 앱을 다시 켤 때마다 새 익명 id로
등록됩니다(기기 자체 동의는 기기에 남습니다). 푸시를 쓰는 앱은 분석 동의를 먼저 정해 두는 것이 좋습니다.

English summary: `MsgmcpPushAndroid.install(context, cdp, PushConfig(appId, senderName), smallIcon)` registers the
FCM token (with `previous_token` on rotation), renders every data push itself (default channel
`msgmcp_default`, image, up to two customer buttons plus `수신거부` on ads, deep link before url), queues
`delivered`/`opened`/`dismissed` receipts in batches of 100, and records consent through
`MsgmcpConsentActivity` or `push.setPushConsent` with the wording hash and screen id. Use `push.identify` and
`push.reset` instead of the CRM client's. Display mode `system` (console app setting `android_display`): non-ad pushes
also carry an FCM notification block, so the system draws them while the app is in the background (no `delivered`,
no `dismissed`, buttons only in the foreground, `not_delivered:*` fallback refused); in the foreground the SDK draws
them and posts `delivered` as usual. Taps arrive as `com.msgmcp.push.OPEN` at `MsgmcpPushTrampolineActivity`, which
posts `opened` and routes; apps that route themselves call `MsgmcpPushAndroid.handleLaunchIntent(intent)`. Ads are
always data messages. The android push files have Robolectric unit tests but have not run on a device.
