# Phone and email lookup

**Current version: 1.2.0**

The app prints this on startup and returns it from `GET /api/v1/version`. The number is stored in code:

```java
public static final String CURRENT = "1.2.0";
```

| Version | What it added |
|---|---|
| 1.2.0 | Connect timeout and read timeout on every provider call |
| 1.1.1 | In-memory waiter sharing (`CompletableFuture`) so same-server waiters do zero MongoDB polling |
| 1.1.0 | One provider call per phone number or email, even when many users ask at once |
| 1.0.0 | Phone lookup, email lookup, fake providers, MongoDB saved rows, test page |

File: `src/main/java/com/example/phonelookup/AppVersion.java`

## Open this file in IntelliJ

1. Open `README.md` from the project root.
2. In the top-right of the editor, click the preview icon (two panes, or the Markdown mark).
3. Choose **Editor and Preview**.

The Markdown plugin is already installed, and this project is trusted, so the preview is allowed. If the right-hand pane stays blank, the preview browser has stopped. Close the file, restart IntelliJ, and open the preview again. IntelliJ's log has recorded that browser disconnecting before (`JCEF process was disconnected`).

## How to record the next version

1. Change `AppVersion.CURRENT`.
   - `1.1.0` for a new feature.
   - `1.2.1` style (third number) for a small fix or hardening change that keeps the same behavior for callers.
   - `2.0.0` when a request or a response changes in a breaking way.
   Also add a row to the version table at the top of this file.
2. Add a new version section at the top of the history below.
   Write what was added, which files changed, and the code that does the work.
3. Leave the older sections in place.

---

## Version 1.2.0

Every call to a provider (Twilio for phones, the mail API for emails) now has two time limits. When a provider is slow, hung, or unreachable, the call fails after a few seconds with a normal `502 Bad Gateway`, instead of holding a server thread and the number's claim for as long as the provider wants.

The request and the response are unchanged. The only visible difference is that a broken provider now produces a fast 502.

### The two limits

| Limit | Meaning | Default |
|---|---|---|
| Connect timeout | Longest wait to open a connection to the provider. Covers a provider that is down or an address that never answers. | 2 seconds |
| Read timeout | Longest wait for the provider's response after the request is sent. Covers a provider that accepts the request and never replies, or stops partway through its reply. | 5 seconds |

Before this version neither limit was set, so a provider that never answered could keep a request thread waiting indefinitely.

### Flow

```mermaid
flowchart TD
    call["Request that won the claim calls the provider"] --> connect{"Connection opens within the connect timeout?"}
    connect -->|No| failConnect["Call fails: connect timeout"]
    connect -->|Yes| answer{"Full response within the read timeout?"}
    answer -->|No| failRead["Call fails: read timeout"]
    answer -->|Yes| save["Save row and return source TWILIO or EMAIL_API"]
    failConnect --> release["Release the claim"]
    failRead --> release
    release --> bad["Caller gets 502 Bad Gateway"]
    bad --> next["A waiting request may claim the value and try once"]
```

### Example

Twilio accepts connections but never replies. Asha sends `9812345678` and wins the claim.

| Time | What happens |
|---|---|
| 0 s | Asha's request calls Twilio. Ravi's and Meera's requests for the same number wait on the row. |
| 5 s | The read timeout passes. The call fails, the claim is released, and Asha gets `502` with `Twilio Lookup API call failed`. Her server thread is free again. |
| 5 s onward | Ravi's next re-read finds no claim, so Ravi claims the number and calls Twilio once. Meera keeps waiting. |

Without the timeout, Asha's thread would still be waiting at 5 s and at 5 minutes, and every new number that reached Twilio would use up another thread.

Measured against a fake provider that never replied:

| Case | Result |
|---|---|
| Phone lookup, provider accepts and never replies | `502` after 5.2 s |
| Same phone again straight after | `502` after 5.0 s (the claim was released, so it did not wait 30 s) |
| Email lookup, provider never replies | `502` after 5.0 s |
| Phone and email, connection never opens | `502` after 2.2 s and 2.0 s |
| A number already saved in MongoDB, provider still hung | `200` in 0.02 s, source `DATABASE` |

Saved rows never touch the provider, so a hung provider does not slow them down.

### What was added

| Piece | Change |
|---|---|
| `ProviderRequestFactory` (new, in `config`) | Builds the HTTP request factory with a connect timeout and a read timeout. Rejects a value of 0 or less at startup. |
| `TwilioClientConfig` | Uses that factory for the Twilio `RestClient`. |
| `EmailProxyService` | Uses that factory for the mail `RestClient`. |
| `application.yml` | Four new settings, listed below. |
| `AppVersion` | `1.2.0` |

`PhoneLookupService`, `EmailLookupService`, `LookupClaimStore`, the controllers, and the page are unchanged. A timeout is a `RestClientException`, which the proxy services already turn into `UpstreamProviderException`, so the 502 response and the claim release from 1.1.0 handle it with no new code.

### How the code does it

`ProviderRequestFactory.create` sets both limits on a JDK HTTP client:

```java
HttpClient httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofMillis(connectTimeoutMillis))
        .build();

JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
factory.setReadTimeout(Duration.ofMillis(readTimeoutMillis));
return factory;
```

`TwilioClientConfig` passes it to the builder:

```java
return builder
        .requestFactory(ProviderRequestFactory.create(connectTimeoutMs, readTimeoutMs))
        .baseUrl(baseUrl)
        ...
        .build();
```

`EmailProxyService` does the same with `mail.connect-timeout-ms` and `mail.read-timeout-ms`.

When a limit is passed, the call throws. `TwilioProxyService` and `EmailProxyService` already catch `RestClientException`:

```java
} catch (RestClientException ex) {
    throw new UpstreamProviderException("Twilio Lookup API call failed", ex);
}
```

Then the claim code from 1.1.0 runs:

```java
} catch (RuntimeException ex) {
    lookupClaimStore.releasePhone(e164, claim.get());
    throw ex;
}
```

`GlobalExceptionHandler` turns `UpstreamProviderException` into 502.

### Settings

| Setting | Default | Environment variable |
|---|---|---|
| `twilio.connect-timeout-ms` | `2000` | `TWILIO_CONNECT_TIMEOUT_MS` |
| `twilio.read-timeout-ms` | `5000` | `TWILIO_READ_TIMEOUT_MS` |
| `mail.connect-timeout-ms` | `2000` | `MAIL_CONNECT_TIMEOUT_MS` |
| `mail.read-timeout-ms` | `5000` | `MAIL_READ_TIMEOUT_MS` |

Phone and email have separate settings, because the two providers can differ in speed.

### Choosing values

- Keep the connect timeout short. Opening a connection to a healthy provider takes milliseconds.
- Set the read timeout above the provider's normal response time, with room for a slow moment. Measure the real Twilio response time first. Too low a value turns slow-but-working calls into errors.
- Keep connect plus read well below `lookup.claim-seconds` (30). A claim expires after 30 seconds, and another request may then take the number over. If a provider call could last longer than the claim, two requests could call the provider for the same number.

### Behavior with a failing provider

A timed-out call fails only the request that made it. Requests waiting on the same number are not failed by it. One of them claims the number and tries the provider, so with a dead provider a number sees one attempt at a time, each ending at the read timeout. A waiting request that reaches the end of its 30-second wait returns 502 with `Timed out waiting for phone lookup` or `Timed out waiting for email lookup`.

This version does not limit how many different numbers can be sent to the provider at once, and it does not stop calling a provider that keeps failing. Those need a concurrency cap and a circuit breaker, which are separate changes.

### Try it

Start a fake provider that accepts connections and never replies:

```bash
python3 -c "
import socket
s = socket.socket()
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.bind(('127.0.0.1', 9999))
s.listen(100)
conns = []
while True:
    conns.append(s.accept()[0])
"
```

In another terminal, start the app against it:

```bash
TWILIO_BASE_URL=http://127.0.0.1:9999 MAIL_BASE_URL=http://127.0.0.1:9999 \
  mvn spring-boot:run -Dspring-boot.run.arguments=--server.port=8099
```

Then look up a phone number and time it:

```bash
curl -s -o /dev/null -w 'status=%{http_code} time=%{time_total}s\n' \
  -X POST http://localhost:8099/api/v1/lookup/phone \
  -H 'Content-Type: application/json' -d '{"phoneNumber":"9812345678"}'
```

Expected: `status=502 time=5.0s` or a little more. To see the connect timeout, point both base URLs at `http://10.255.255.1:81` instead. That address does not answer, and the call fails after about 2 seconds.

### Tests

`ProviderTimeoutTest` runs the real proxy services against a local server:

| Test | Checks |
|---|---|
| Twilio and email, server never answers | Fails with `UpstreamProviderException` in about the read timeout |
| Twilio and email, server stops halfway through the body | Same |
| Provider unreachable | Fails fast with `UpstreamProviderException` |
| Healthy provider | Normal answers are not affected by the limits |
| Zero or negative timeout | Rejected with `IllegalArgumentException` |

---

## Version 1.1.1

Refines Version 1.1.0 by adding **in-memory waiter sharing (`CompletableFuture`)** inside `PhoneLookupService` and `EmailLookupService` on top of the MongoDB claim.

In `1.1.0`, if 200 users on the same server checked the same new phone number while Twilio took 600 ms:
- User 1 called Twilio.
- Users 2–200 each slept every `200 ms` and polled MongoDB (~600 extra database reads).

With `1.1.1`, Users 2–200 on the same server attach directly to User 1's `CompletableFuture` in memory — **0 extra MongoDB reads**, **0 polling sleeps**, and they wake up the exact millisecond User 1 finishes. Meanwhile, the `1.1.0` MongoDB claim stays in place so multiple app servers still never duplicate a paid Twilio or email call.

The HTTP endpoints, request bodies, and response JSON are unchanged.

### Flow

```mermaid
flowchart TD
    req["200 users ask for +919876543210 on Server A"] --> clean["Clean & validate input"]
    clean --> map{"Already in flight in ConcurrentHashMap?"}
    map -->|No - User 1 becomes leader| leader["Run 1.1.0 MongoDB check + claim + Twilio"]
    leader --> complete["Complete CompletableFuture & remove map entry"]
    complete --> u1["User 1 gets source TWILIO"]
    map -->|Yes - Users 2..200 become followers| waitMem["Wait on User 1's CompletableFuture in memory<br/>(0 MongoDB reads, 0 polling)"]
    complete -.->|Wakes instantly| waitMem
    waitMem --> followers["Users 2..200 get source DATABASE"]
```

### Multi-server behavior (1.1.1 + 1.1.0 working together)

Suppose 200 users hit **Server A** and 200 users hit **Server B** for `+919876543210` at the same millisecond:
1. **Server A:** 1 leader talks to MongoDB; 199 followers wait on Server A's `CompletableFuture` (0 DB reads).
2. **Server B:** 1 leader talks to MongoDB; 199 followers wait on Server B's `CompletableFuture` (0 DB reads).
3. Between the 2 leaders, `LookupClaimStore` (`1.1.0`) lets **only 1** win `IN_PROGRESS` and call Twilio. The other server's single leader polls MongoDB and wakes all 199 followers on its server when `COMPLETED` appears.
4. Result across 400 users on 2 servers: **1 Twilio call total**, and **1 poller instead of 399 pollers**.

### What was added

| Piece | Change |
|---|---|
| `InFlightLookupCoordinator` (new, in `service`) | Generic `ConcurrentHashMap<String, CompletableFuture<R>>` coordinator for in-flight keys |
| `PhoneLookupService` | Wraps `lookupAsLeader` in `inFlight.execute(...)` keyed by `phoneE164` |
| `EmailLookupService` | Wraps `lookupAsLeader` in `inFlight.execute(...)` keyed by cleaned `email` |

### How the code does it

`InFlightLookupCoordinator.execute` uses `putIfAbsent` so the first thread for a key becomes the leader and always removes its entry in `finally` (so the map never leaks memory or caches stale data):

```java
CompletableFuture<R> ownFuture = new CompletableFuture<>();
CompletableFuture<R> existing = inFlight.putIfAbsent(key, ownFuture);

if (existing == null) {
    try {
        R result = leaderWork.get();
        ownFuture.complete(result);
        return result;
    } catch (RuntimeException | Error ex) {
        ownFuture.completeExceptionally(ex);
        throw ex;
    } finally {
        inFlight.remove(key, ownFuture);
    }
}

R shared = existing.get(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
return followerMapper.apply(shared);
```

- When the leader finishes, followers receive a copy mapped with `source: "DATABASE"` (`asDatabaseCopy`), matching `1.1.0` where only the caller that invoked Twilio/Email API receives `TWILIO` / `EMAIL_API`.
- If the leader fails (for example, a `1.2.0` provider timeout throws `UpstreamProviderException`), `completeExceptionally` wakes every waiting follower immediately with that same `502` error and clears the map entry.
- Different phone numbers or emails have different keys in the `ConcurrentHashMap`, so they never block each other.

### Tests

- `InFlightLookupCoordinatorTest`: 200 concurrent callers for `+919876543210` run leader work once (`1` `TWILIO`, `199` `DATABASE`, `0` map entries left afterward); leader failure wakes followers with `UpstreamProviderException`; different numbers run in parallel.
- `PhoneLookupServiceTest` & `EmailLookupServiceTest`: 25 concurrent service calls on one server verify `findByPhoneE164` / `findByEmail`, `tryClaim`, and provider fetch each run **exactly 1 time**.

---

## Version 1.1.0

Many users can look up the same phone number, or the same email, at the same time. MongoDB lets one of those requests call the provider. The others keep their original request open, read that row again, and receive the saved answer.

The request and the response are unchanged. `POST /api/v1/lookup/phone` and `POST /api/v1/lookup/email` still return the same JSON.

### Example

Asha sends `9876543210`. Ravi sends `+91 98765 43210`. Meera sends `00919876543210`. Cleaning turns all three into `+919876543210`. There is no fresh row.

```mermaid
flowchart TD
    arrive["Asha, Ravi, and Meera ask for +919876543210"] --> read{"Fresh finished row?"}
    read -->|Yes| database["Return source DATABASE"]
    read -->|No| claim{"One request sets IN_PROGRESS"}
    claim -->|Asha wins| twilio["Asha calls Twilio once"]
    twilio --> save["Save carrier and set COMPLETED"]
    save --> asha["Asha gets source TWILIO"]
    claim -->|Ravi and Meera lose| wait["Their requests read the row again"]
    wait --> done{"Status COMPLETED?"}
    done -->|Yes| database
    done -->|No| wait
```

1. Only Asha's write sets `status` to `IN_PROGRESS`. The unique index on `phoneE164` rejects the other two.
2. Asha calls Twilio once and saves India, `91`, mobile, and Airtel. The row becomes `COMPLETED`. Her response source is `TWILIO`.
3. Ravi and Meera do not type the number again. The server reads `phone_lookups` for them until `status` is `COMPLETED`, then returns Airtel with source `DATABASE`.
4. The next day Priya sends `9876543210`. The row is inside 90 days, so she gets the saved answer. There is no claim and no Twilio call.

The same steps apply to email. Asha sends `User@Gmail.com`, Ravi sends `user@gmail.com`, and Meera sends `mailto:USER@gmail.com`. All three become `user@gmail.com`. One mail-API call runs. The winner's source is `EMAIL_API`. The others receive source `DATABASE`. A later request inside 60 days reads the saved row.

### What was added

| Piece | Change |
|---|---|
| `PhoneLookupDocument`, `EmailLookupDocument` | `status` and `claimedAt` |
| `LookupStatus` | `IN_PROGRESS` and `COMPLETED` |
| `LookupClaimStore` | Inserts the claim, or takes over a stale row, and releases a failed claim |
| `PhoneLookupService`, `EmailLookupService` | Claim, one provider call, or wait and re-read |
| `application.yml` | `lookup.claim-seconds` and `lookup.claim-poll-millis` |

`PhoneLookupController`, `EmailLookupController`, both request classes, both response classes, and the test page are unchanged.

### How the code does it

After cleaning, both services loop until `lookup.claim-seconds` (30 seconds):

```java
PhoneLookupDocument existing = phoneLookupRepository.findByPhoneE164(e164).orElse(null);
if (isReady(existing)) {
    return toResponse(existing, "DATABASE");
}
var claim = lookupClaimStore.tryClaimPhone(e164, freshnessDays, claimSeconds);
if (claim.isPresent()) {
    try {
        return fetchFromTwilioAndUpsert(e164);
    } catch (RuntimeException ex) {
        lookupClaimStore.releasePhone(e164, claim.get());
        throw ex;
    }
}
pause();
```

Email uses `findByEmail`, `tryClaimEmail`, and `releaseEmail`. The provider call is `EmailProxyService`, and the winner's source is `EMAIL_API`.

A row is ready when it has a saved result, `status` is missing or `COMPLETED`, and `updatedAt` is still fresh. `IN_PROGRESS` is never returned as a finished answer.

`LookupClaimStore.tryClaim` first inserts `{ status: IN_PROGRESS, claimedAt }`. The unique key makes every other insert fail. The loser then tries one atomic update, and only when the row is not a fresh finished result and not a live claim. A live claim is `IN_PROGRESS` whose `claimedAt` is inside 30 seconds.

The save sets `status` to `COMPLETED` and clears `claimedAt`:

```java
.set("status", LookupStatus.COMPLETED)
.unset("claimedAt")
.set("updatedAt", now)
```

If Twilio or the mail API throws, `release` runs. A placeholder with no saved result is deleted. A refresh of an older row drops `IN_PROGRESS` and leaves the previous carrier or provider fields in place. The caller still receives 502. The next loop of a waiting request can claim the number or address and try the provider once.

If the winner's server dies, `claimedAt` ages past 30 seconds. The next request is allowed to claim it.

Waiting requests pause `lookup.claim-poll-millis` (200 milliseconds) between reads. If the row is still not `COMPLETED` when the 30 seconds end, the request returns 502 with message `Timed out waiting for phone lookup` or `Timed out waiting for email lookup`.

### Fields added to both collections

| Field | Type | Meaning |
|---|---|---|
| `status` | string | `IN_PROGRESS` while one request owns the provider call. `COMPLETED` after a successful save. Missing on rows saved before 1.1.0; those rows are treated as finished. |
| `claimedAt` | timestamp | Start of the current claim, stored to the millisecond. Removed when the claim completes or is released. |

Older rows do not need a migration. A missing `status` with a fresh `updatedAt` still returns source `DATABASE`.

---

## Version 1.0.0

Version 1.1.0 is the path used for a missing or stale row when several requests arrive together. This section is the first release: one request cleans the value, reads MongoDB, and calls the provider when the row is missing or old.

One phone number, or one email address, is looked up in a single request. The value is cleaned first. A fresh saved row is returned from MongoDB. A missing or old row is fetched from a fake provider, saved, and returned.

Phone rows stay fresh for **90 days**. Email rows stay fresh for **60 days**.

### Flow

```mermaid
flowchart TD
    request["Request arrives"] --> kind{"Phone or email?"}
    kind -->|Phone| cleanPhone["Clean to E.164"]
    kind -->|Email| cleanEmail["Clean email"]
    cleanPhone --> valid{"Valid?"}
    cleanEmail --> valid
    valid -->|No| bad["400 Bad Request"]
    valid -->|Yes| mongo["Read MongoDB"]
    mongo --> fresh{"Row still fresh?"}
    fresh -->|Yes| fromDb["Return source DATABASE"]
    fresh -->|Phone, missing or older than 90 days| twilio["One fake Twilio call"]
    fresh -->|Email, missing or older than 60 days| mail["One fake email call"]
    twilio --> providerOk{"Provider answered?"}
    mail --> providerOk
    providerOk -->|No| upstream["502 Bad Gateway"]
    providerOk -->|Yes| save["Upsert the one row"]
    save --> fromProvider["Return source TWILIO or EMAIL_API"]
```

The same number or the same email always updates one row. `phoneE164` and `email` are unique.

### Phone

`POST /api/v1/lookup/phone`

```json
{ "phoneNumber": "9876543210" }
```

`PhoneLookupController` hands the body to `PhoneLookupService`:

```java
return ResponseEntity.ok(phoneLookupService.lookup(request));
```

The service cleans the number, then reads or fetches:

```java
String e164 = phoneSanitizerService.sanitizeAndFormatE164(
        request.getPhoneNumber(),
        request.getDefaultRegion());

return phoneLookupRepository.findByPhoneE164(e164)
        .filter(this::isFresh)
        .map(doc -> toResponse(doc, "DATABASE"))
        .orElseGet(() -> fetchFromTwilioAndUpsert(e164));
```

| Step | What the code does |
|---|---|
| Clean | `PhoneSanitizerService` strips spaces, punctuation, and an extension. A leading `00` becomes `+`. libphonenumber checks the number. Empty region means `IN`. `9876543210` becomes `+919876543210`. |
| Reject | An invalid number throws `InvalidPhoneException`. MongoDB and Twilio are not called. |
| Fresh | `updatedAt` is within 90 days (`lookup.freshness-days`). Response source is `DATABASE`. |
| Fetch | `TwilioProxyService` calls `GET /v2/PhoneNumbers/{number}`. `MockTwilioController` answers with a valid Indian number and a carrier: Jio, Airtel, Vi India, or BSNL. |
| Save | `mongoTemplate.upsert` on `phoneE164` in collection `phone_lookups`. `createdAt` is set only the first time. Response source is `TWILIO`. |

The fake phone API is active only when the profile is not `prod`. `twilio.base-url` is `http://localhost:8082`.

Request body, class `PhoneLookupRequest`:

| Field | Required | Meaning |
|---|---|---|
| `phoneNumber` | yes | Raw number. Blank is rejected before cleaning. |
| `defaultRegion` | no | Region used when the number has no country code. Empty means `IN`. |

Response body, class `PhoneLookupResponse`. `source` is chosen in code and is not a column in MongoDB.

| Field | Type | Meaning |
|---|---|---|
| `phoneE164` | string | Cleaned number, such as `+919876543210`. |
| `valid` | boolean | Provider says the number is valid. |
| `countryCode` | string | ISO country, such as `IN`. |
| `callingCountryCode` | string | Calling code, such as `91`. |
| `nationalFormat` | string | Number as returned by the provider. |
| `lineType` | string | `mobile`, `landline`, or `voip` from the fake API. |
| `carrierName` | string | `Jio`, `Airtel`, `Vi India`, or `BSNL` from the fake API. |
| `source` | string | `DATABASE` or `TWILIO`. |
| `createdAt` | timestamp | First time this number was saved. |
| `updatedAt` | timestamp | Last time this number was saved or refreshed. |

```json
{
  "phoneE164": "+919876543210",
  "valid": true,
  "countryCode": "IN",
  "callingCountryCode": "91",
  "nationalFormat": "+919876543210",
  "lineType": "mobile",
  "carrierName": "Airtel",
  "source": "TWILIO",
  "createdAt": "2026-11-27T06:47:18.058Z",
  "updatedAt": "2026-11-27T06:47:18.058Z"
}
```

### Email

`POST /api/v1/lookup/email`

```json
{ "email": "User@Gmail.com" }
```

`EmailLookupController` calls `EmailLookupService`:

```java
String email = emailSanitizerService.sanitize(request.getEmail());

return emailLookupRepository.findByEmail(email)
        .filter(this::isFresh)
        .map(doc -> toResponse(doc, "DATABASE"))
        .orElseGet(() -> fetchFromProviderAndUpsert(email));
```

| Step | What the code does |
|---|---|
| Clean | `EmailSanitizerService` trims, lowercases, and removes a leading `mailto:`. `User@Gmail.com` becomes `user@gmail.com`. |
| Reject | A blank or malformed address throws `InvalidEmailException`. |
| Fresh | `updatedAt` is within 60 days (`lookup.email-freshness-days`). Response source is `DATABASE`. |
| Fetch | `EmailProxyService` calls `GET /v3/Emails/{email}`. `MockEmailController` returns verdict, provider, free inbox, disposable inbox, and role account. |
| Save | Upsert on `email` in collection `email_lookups`. Response source is `EMAIL_API`. |

Disposable domains such as `mailinator.com` stay syntactically valid and get verdict `Risky`. Role addresses such as `info@` are flagged. The fake mail API is also off in the `prod` profile. `mail.base-url` is `http://localhost:8082`.

Request body, class `EmailLookupRequest`:

| Field | Required | Meaning |
|---|---|---|
| `email` | yes | Raw address. Blank is rejected before cleaning. |

Response body, class `EmailLookupResponse`. `source` is chosen in code and is not a column in MongoDB.

| Field | Type | Meaning |
|---|---|---|
| `email` | string | Cleaned address, lowercase. |
| `valid` | boolean | Address shape is accepted. |
| `verdict` | string | `Valid`, `Risky`, or `Invalid`. |
| `localPart` | string | Text before `@`. |
| `domain` | string | Text after `@`. |
| `provider` | string | `Gmail`, `Yahoo`, `Outlook`, `Rediffmail`, or the domain. |
| `freeProvider` | boolean | Domain is a known free inbox. |
| `disposable` | boolean | Domain is a known disposable inbox. |
| `roleAccount` | boolean | Local part is a shared mailbox such as `info` or `support`. |
| `mxFound` | boolean | True when the address shape is valid. |
| `source` | string | `DATABASE` or `EMAIL_API`. |
| `createdAt` | timestamp | First time this address was saved. |
| `updatedAt` | timestamp | Last time this address was saved or refreshed. |

Free domains in the fake API: `gmail.com`, `googlemail.com`, `yahoo.com`, `yahoo.co.in`, `outlook.com`, `hotmail.com`, `live.com`, `rediffmail.com`.

Disposable domains: `mailinator.com`, `tempmail.com`, `guerrillamail.com`, `10minutemail.com`, `yopmail.com`.

Role local parts: `admin`, `info`, `support`, `sales`, `contact`, `help`, `noreply`, `no-reply`.

```json
{
  "email": "user@gmail.com",
  "valid": true,
  "verdict": "Valid",
  "localPart": "user",
  "domain": "gmail.com",
  "provider": "Gmail",
  "freeProvider": true,
  "disposable": false,
  "roleAccount": false,
  "mxFound": true,
  "source": "EMAIL_API",
  "createdAt": "2026-11-27T06:47:18.058Z",
  "updatedAt": "2026-11-27T06:47:18.058Z"
}
```

### Database schema

Database name: `phone_lookup_db`.

Connection: `mongodb://localhost:27017/phone_lookup_db?maxPoolSize=100`.

`spring.data.mongodb.auto-index-creation` is `true`, so the unique indexes below are created from the Java classes.

There are two collections. A phone and an email are never stored in the same collection. The lookup response does not include `_id` or the raw provider document. Those stay in MongoDB.

#### Collection `phone_lookups`

Java class: `PhoneLookupDocument`.

Lookup: `PhoneLookupRepository.findByPhoneE164`.

Write: `mongoTemplate.upsert` where `phoneE164` matches. A second save for the same number updates the same row.

| Field | Type | Rule | Meaning |
|---|---|---|---|
| `_id` | string | MongoDB id | Created by MongoDB. Not returned by the API. |
| `phoneE164` | string | unique index | One row per cleaned number. |
| `status` | string | added in 1.1.0 | `IN_PROGRESS` or `COMPLETED`. Missing on older rows. |
| `claimedAt` | timestamp | added in 1.1.0 | Start of the current claim. Cleared when the claim ends. |
| `valid` | boolean | | Copied from the provider. |
| `countryCode` | string | | ISO country. |
| `callingCountryCode` | string | | Calling code without `+`. |
| `nationalFormat` | string | | Provider's display form of the number. |
| `lineType` | string | | Taken from `line_type_intelligence.type`. |
| `carrierName` | string | | Taken from `line_type_intelligence.carrier_name`. |
| `rawTwilioPayload` | object | | Full fake Twilio JSON, unchanged. |
| `createdAt` | timestamp | set only on insert | First save. |
| `updatedAt` | timestamp | set on every save | Used for the 90-day freshness check. A null `updatedAt` is treated as stale. |

```json
{
  "_id": "6746c0a1e1b2c3d4e5f60718",
  "phoneE164": "+919876543210",
  "status": "COMPLETED",
  "valid": true,
  "countryCode": "IN",
  "callingCountryCode": "91",
  "nationalFormat": "+919876543210",
  "lineType": "mobile",
  "carrierName": "Airtel",
  "rawTwilioPayload": {
    "phone_number": "+919876543210",
    "valid": true,
    "country_code": "IN",
    "calling_country_code": "91",
    "national_format": "+919876543210",
    "line_type_intelligence": {
      "type": "mobile",
      "carrier_name": "Airtel"
    }
  },
  "createdAt": "2026-11-27T06:47:18.058Z",
  "updatedAt": "2026-11-27T06:47:18.058Z"
}
```

#### Collection `email_lookups`

Java class: `EmailLookupDocument`.

Lookup: `EmailLookupRepository.findByEmail`.

Write: `mongoTemplate.upsert` where `email` matches.

| Field | Type | Rule | Meaning |
|---|---|---|---|
| `_id` | string | MongoDB id | Not returned by the API. |
| `email` | string | unique index | One row per cleaned address. |
| `status` | string | added in 1.1.0 | `IN_PROGRESS` or `COMPLETED`. Missing on older rows. |
| `claimedAt` | timestamp | added in 1.1.0 | Start of the current claim. Cleared when the claim ends. |
| `valid` | boolean | | Address shape was accepted. |
| `verdict` | string | | `Valid`, `Risky`, or `Invalid`. |
| `localPart` | string | | Text before `@`. |
| `domain` | string | | Text after `@`. |
| `provider` | string | | Named inbox or the domain. |
| `freeProvider` | boolean | | Free inbox flag. |
| `disposable` | boolean | | Disposable inbox flag. |
| `roleAccount` | boolean | | Shared mailbox flag. |
| `mxFound` | boolean | | Shape-valid flag from the fake API. |
| `rawEmailPayload` | object | | Full fake email JSON, snake_case keys. |
| `createdAt` | timestamp | set only on insert | First save. |
| `updatedAt` | timestamp | set on every save | Used for the 60-day freshness check. A null `updatedAt` is treated as stale. |

```json
{
  "_id": "6746c0a1e1b2c3d4e5f60719",
  "email": "user@gmail.com",
  "status": "COMPLETED",
  "valid": true,
  "verdict": "Valid",
  "localPart": "user",
  "domain": "gmail.com",
  "provider": "Gmail",
  "freeProvider": true,
  "disposable": false,
  "roleAccount": false,
  "mxFound": true,
  "rawEmailPayload": {
    "email": "user@gmail.com",
    "valid": true,
    "verdict": "Valid",
    "local_part": "user",
    "domain": "gmail.com",
    "provider": "Gmail",
    "free_provider": true,
    "disposable": false,
    "role_account": false,
    "mx_found": true
  },
  "createdAt": "2026-11-27T06:47:18.058Z",
  "updatedAt": "2026-11-27T06:47:18.058Z"
}
```

The API renames the snake_case provider fields to camelCase. `local_part` is stored and returned as `localPart`. `free_provider` becomes `freeProvider`. `role_account` becomes `roleAccount`. `mx_found` becomes `mxFound`.

### Errors

`GlobalExceptionHandler` returns one shape for every handled failure:

| Field | Type | Meaning |
|---|---|---|
| `timestamp` | string | UTC time of the error. |
| `status` | number | HTTP status. |
| `error` | string | Reason phrase, such as `Bad Request`. |
| `message` | string | First validation error, or the exception message. |

```json
{
  "timestamp": "2026-11-27T06:47:18.145Z",
  "status": 400,
  "error": "Bad Request",
  "message": "Invalid email address: not-an-email"
}
```

| Case | Status | Message examples |
|---|---|---|
| Blank `phoneNumber` or `email` | 400 | `phoneNumber: must not be blank` |
| Number fails libphonenumber | 400 | `Invalid phone number: ...` or `Unparseable phone number: ...` |
| Email shape is wrong | 400 | `Invalid email address: ...` |
| Provider connection failure, connect timeout, read timeout, or an empty body | 502 | `Twilio Lookup API call failed` or `Email lookup API call failed` |
| Waited the full 30 seconds for another request's lookup to finish | 502 | `Timed out waiting for phone lookup: ...` or `Timed out waiting for email lookup: ...` |

### Settings

From `src/main/resources/application.yml`:

| Setting | Value in this version | Used for |
|---|---|---|
| `server.port` | `8082` | App and test page. |
| `server.tomcat.threads.max` | `300` | Request threads. |
| `spring.data.mongodb.uri` | `mongodb://localhost:27017/phone_lookup_db?maxPoolSize=100` | Database and pool size. |
| `spring.data.mongodb.auto-index-creation` | `true` | Creates the unique indexes. |
| `twilio.base-url` | `http://localhost:8082`, overridable with `TWILIO_BASE_URL` | Fake phone API. |
| `twilio.account-sid` | `test_sid`, overridable with `TWILIO_ACCOUNT_SID` | Basic auth sent to the phone API. |
| `twilio.auth-token` | `test_token`, overridable with `TWILIO_AUTH_TOKEN` | Basic auth sent to the phone API. |
| `twilio.connect-timeout-ms` | `2000`, overridable with `TWILIO_CONNECT_TIMEOUT_MS` | Longest wait to open a connection to the phone API. Added in 1.2.0. |
| `twilio.read-timeout-ms` | `5000`, overridable with `TWILIO_READ_TIMEOUT_MS` | Longest wait for the phone API's response. Added in 1.2.0. |
| `mail.base-url` | `http://localhost:8082`, overridable with `MAIL_BASE_URL` | Fake email API. |
| `mail.connect-timeout-ms` | `2000`, overridable with `MAIL_CONNECT_TIMEOUT_MS` | Longest wait to open a connection to the email API. Added in 1.2.0. |
| `mail.read-timeout-ms` | `5000`, overridable with `MAIL_READ_TIMEOUT_MS` | Longest wait for the email API's response. Added in 1.2.0. |
| `lookup.freshness-days` | `90` | Phone row age. |
| `lookup.email-freshness-days` | `60` | Email row age. |
| `lookup.claim-seconds` | `30` | How long one `IN_PROGRESS` claim is kept. Added in 1.1.0. |
| `lookup.claim-poll-millis` | `200` | Pause between re-reads while waiting for `COMPLETED`. Added in 1.1.0. |

### Test page

`src/main/resources/static/index.html` is served by this app at http://localhost:8082/index.html

The phone form posts to `/api/v1/lookup/phone`. The email form posts to `/api/v1/lookup/email`. The result is shown on that same page.

### Run

```bash
docker compose up -d
export JAVA_HOME=/usr/lib/jvm/java-1.17.0-openjdk-amd64
mvn spring-boot:run
```

The server port is **8082**. MongoDB is `mongodb://localhost:27017/phone_lookup_db`.

```bash
curl http://localhost:8082/api/v1/version
```

### Files

| Piece | File |
|---|---|
| Version | `AppVersion`, `VersionController` |
| Phone API | `PhoneLookupController`, `PhoneLookupService` |
| Phone cleaning | `PhoneSanitizerService` |
| Fake phone provider | `MockTwilioController`, `TwilioProxyService` |
| Email API | `EmailLookupController`, `EmailLookupService` |
| Email cleaning | `EmailSanitizerService` |
| Fake email provider | `MockEmailController`, `EmailProxyService` |
| Saved rows | `PhoneLookupDocument`, `EmailLookupDocument` |
| One provider call per value | `LookupClaimStore`, `LookupStatus`, `InFlightLookupCoordinator` |
| Provider timeouts | `ProviderRequestFactory`, `TwilioClientConfig`, `EmailProxyService` |
| Settings | `src/main/resources/application.yml` |
| Page | `src/main/resources/static/index.html` |

### Tests

`mvn test` checks that an invalid value stops before the database, a fresh row does not call the provider, a missing or old row claims the row and calls the provider once, a request that loses the claim returns the saved row, concurrent callers on the same server share one `CompletableFuture` with zero extra MongoDB reads (`InFlightLookupCoordinatorTest`), a provider failure releases the claim, a provider that never answers or stalls fails after the read timeout (`ProviderTimeoutTest`), and the fake email rules mark Gmail, disposable, and role addresses.
