# Twilio Lookup Service

A Spring Boot service that checks a phone number or an email address. It validates the input locally, reads the stored result from MongoDB, and calls the provider only when there is no fresh record.

This is the single-request architecture, plus a synchronous batch endpoint for 10 to 20 phone numbers. The phone provider is the phone lookup proxy under the `twilio` profile, Veriphone under `veriphone`, and a Twilio-shaped mock when no profile is set.

## Features

- Endpoints: `POST /api/v1/lookups/phone`, `POST /api/v1/lookups/email`, and batch phone lookup at `POST /api/v1/lookups/phones` (JSON) or `POST /api/v1/lookups/phones/upload` (a `.csv` or `.txt` file).
- Batch lookup: 10 to 20 numbers per request, processed in order. Each number gets its own outcome, so one failed number does not fail the batch.
- Local validation before any remote call. Phone numbers go through libphonenumber and are normalized to E.164. Emails are trimmed and lowercased. Invalid input returns `400` and nothing is stored.
- MongoDB persistence, one document per identity (`phone_lookups`, `email_lookups`). A record is fresh for `lookup.staleness-ttl-days` (30 by default).
- Provider calls only on a miss or a stale record. The phone provider is the phone lookup proxy under the `twilio` profile, Veriphone under `veriphone`, and a Twilio-shaped mock when no profile is set. The email provider is still a mock, behind an interface that a SendGrid client will implement.
- Timeout and retry on every provider call: exponential backoff with jitter, and only transient failures are retried.
- Stale fallback: if the provider fails and an older record exists, that record is returned with `stale=true`.
- In-process per-key lock, so concurrent requests for the same number or email trigger one provider call.
- One JSON error shape (`ApiError`) for every failure.
- Simple test pages at `/`, `/phone`, `/email` and `/batch`, plus Actuator `health` and `info`.

## Request flow

```mermaid
flowchart TD
    caller[Client] --> validate[LocalValidation]
    validate -->|invalid| bad[400BadRequest]
    validate -->|valid| normalize[Normalize]
    normalize --> db[(MongoDB)]
    db -->|fresh record| ok[200 source=DATABASE]
    db -->|missing or stale| provider[ProviderWithTimeoutAndRetry]
    provider -->|success| save[SaveRecord]
    save --> ok2[200 source=PROVIDER]
    provider -->|failure, older record| stale[200 stale=true]
    provider -->|failure, no record| err[502 or 503]
```

## API

| Endpoint | Request body |
| --- | --- |
| `POST /api/v1/lookups/phone` | `phoneNumber` (required), `countryCode` (optional, two-letter ISO) |
| `POST /api/v1/lookups/email` | `email` (required) |
| `POST /api/v1/lookups/phones` | `numbers`: a list of 10 to 20 objects, each with `phoneNumber` (required) and `countryCode` (optional) |
| `POST /api/v1/lookups/phones/upload` | multipart `file`: a `.csv` or `.txt` with 10 to 20 lines, each `number` or `number,region` |

A batch returns `count` and `results`, one entry per input in the same order. Each entry has `input`, `outcome` (`SUCCESS` or `ERROR`), and `status`. A `SUCCESS` entry carries `lookup`, the same object the single endpoint returns. An `ERROR` entry carries `message`. Its `status` is 400 for a bad number, 502 for a permanent provider failure, or 503 for a transient one. Provider failures use fixed messages, so no raw provider text reaches the client. A batch that is the wrong size or has an unsupported file type is rejected as a whole with 400.

```bash
curl -X POST http://localhost:8080/api/v1/lookups/phones/upload -F "file=@numbers.csv"
```

| Status | When |
| --- | --- |
| `200` | Lookup succeeded, including a provider verdict of invalid. `source` is `DATABASE` or `PROVIDER`, and `stale` is `true` when an older record was returned because the provider failed. |
| `400` | Bean validation failed, the body is malformed, or the number or email does not normalize. |
| `502` | Permanent provider error and no stored record. |
| `503` | Transient provider error after retries and no stored record. |
| `500` | Anything else. |

```bash
curl -X POST http://localhost:8080/api/v1/lookups/phone \
  -H "Content-Type: application/json" \
  -d '{"phoneNumber": "+14159929960"}'
```

A phone request may also carry `fields`, an array of paid data packages: `line_type_intelligence` and `sms_pumping_risk` (anything else gives 400). Omitting it, or sending `[]`, is the free basic lookup. A stored record is reused only if it already holds every requested package; otherwise the provider is called, and the packages already stored are fetched again with the new ones so none are lost. The default mock fills in only the requested packages, like the proxy. Veriphone ignores `fields`.

The response carries `normalizedNumber`, `status`, `source`, `valid`, `callingCountryCode`, `countryCode`, `nationalFormat`, `validationErrors`, `lineType`, `carrier`, `mobile`, `packages`, `stale` and `checkedAt`. The email response carries `normalizedEmail`, `status`, `source`, `verdict`, `score`, `local`, `host`, `suggestion`, `checks`, `stale` and `checkedAt`. Errors use `timestamp`, `status`, `error`, `message` and `path`.

## Implementation

Java 17, Spring Boot 4.2.0, Maven, Spring Data MongoDB, libphonenumber 9.0.44, Testcontainers.

| Package (`com.twilio.lookup`) | Contents |
| --- | --- |
| `phone` | Phone feature slice: `api` (controllers and DTOs), `application` (`PhoneLookupService`, `PhoneBatchService`, `PhoneResponseAssembler`), `domain` (`PhoneLookup`, `PhoneResult`, `PhoneNormalizer`), `persistence` (`PhoneLookupRepository`), `provider` (interfaces, mock, resilient wrapper, `twilio/` proxy, and `veriphone/` provider + local mock) |
| `email` | Email feature slice: `api` (controller and DTOs), `application` (`EmailLookupService`), `domain` (`EmailLookup`, `EmailResult`, `EmailNormalizer`), `persistence` (`EmailLookupRepository`), `provider` (interface, mock, mapper, resilient wrapper) |
| `shared` | Cross-cutting primitives: `api` (`ApiError`, `LookupSource`, `LookupStatus`), `web` (`GlobalExceptionHandler`), `concurrency` (`KeyLock`), `freshness` (`StalenessPolicy`), `resilience` (`ResilientCall`), `provider` (`ProviderQualifiers`, `MockFailureSimulator`, lookup and provider exceptions) |
| `config` | Spring configuration (`MongoConfig`, `ClockConfig`, `WebPageConfig`, `LookupLoggingAdvice`) and root configuration properties (`LookupProperties`, `ProviderProperties`) |

Settings are in [application.properties](src/main/resources/application.properties): `lookup.staleness-ttl-days`, `provider.timeout-ms`, `provider.retry.*`, `provider.mock.*` (failure rates and latency of the mock provider) and `veriphone.*`.

Local secrets go in a git-ignored `.env` at the repo root. `application.properties` loads it with `spring.config.import`, so the placeholders below resolve without exporting them. Run the app from the repo root. The file holds `MONGODB_URI`, `VERIPHONE_API_KEY`, `TWILIO_PROXY_BASE_URL` and `TWILIO_PROXY_REF_NUM`.

Veriphone settings come from the environment, with placeholders in `application.properties`:

| Environment variable | Default | Purpose |
| --- | --- | --- |
| `VERIPHONE_BASE_URL` | `https://api.veriphone.io` | Veriphone API base URL. Point it at `http://127.0.0.1:8080` to use the local mock. |
| `VERIPHONE_API_KEY` | empty | Bearer token. Never commit it. |
| `MONGODB_URI` | local `lookup_local` database | MongoDB connection string. |

Veriphone is active only with the `veriphone` profile. The local Veriphone stand-in is active only with `veriphone-mock` on top of `veriphone`, so it never runs by accident:

```bash
# Real Veriphone
VERIPHONE_API_KEY="your_key" SPRING_PROFILES_ACTIVE=veriphone ./mvnw spring-boot:run

# Local Veriphone stand-in, no key needed
SPRING_PROFILES_ACTIVE=veriphone,veriphone-mock VERIPHONE_BASE_URL=http://127.0.0.1:8080 ./mvnw spring-boot:run
```

Veriphone returns less data than the Twilio-shaped response. It has no line status, SIM swap, caller name, call forwarding, reassigned-number or SMS-pumping data, so those fields stay null when Veriphone is the provider. A Veriphone reply with `status` other than `success` is treated as a permanent provider error, which gives 502.

### Phone lookup proxy

The `twilio` profile sends phone lookups to the CRM Messaging lookup proxy (`POST /api/lookup/phone`), which calls Twilio on our behalf. This service is a single tenant: every call sends one configured `x-ph-refNum`. Both values below are required, and startup fails with a clear message if either is missing:

| Environment variable | Default | Purpose |
| --- | --- | --- |
| `TWILIO_PROXY_BASE_URL` | empty | Proxy host of the environment, no path. |
| `TWILIO_PROXY_REF_NUM` | empty | Tenant reference number sent as `x-ph-refNum`. |

```bash
TWILIO_PROXY_BASE_URL="https://..." TWILIO_PROXY_REF_NUM="your_ref" SPRING_PROFILES_ACTIVE=twilio ./mvnw spring-boot:run
```

`provider.twilio-proxy.use-cache` is `false`: this service already caches in its own database, so the proxy is asked for a fresh answer on each miss instead of returning a copy that this service would stamp as fresh. If the proxy response has no `valid`, the stored and returned `valid` is `null` and `status` is omitted, never `false`. A stored record with null `valid` is looked up again whenever a request asks for packages it doesn't hold. Proxy errors map as follows: 429 and 503 `RATE_LIMITED` give 503 and are not retried; 504 `TIMEOUT`, other 5xx and I/O errors are retried and then give 503; 502 `PROVIDER_ERROR` and every 4xx give 502.

## Getting started

Requirements: Java 17 and Docker. Use the bundled `./mvnw`, so no local Maven is needed.

```bash
# Run against a local MongoDB (override the default URI if needed)
MONGODB_URI="mongodb://localhost:27017/lookup_local" ./mvnw spring-boot:run

# Build and run all tests (Docker must be running; Testcontainers starts mongo:8.0)
./mvnw clean verify
```

Then open `http://localhost:8080/`, or check `http://localhost:8080/actuator/health`.

## Documentation

- [docs/DESIGN.md](docs/DESIGN.md): design background, provider details, storage model, error handling, build contracts, developer guide, and future cache / large-file batch notes.
- [docs/UNSUPPORTED_PACKAGES.md](docs/UNSUPPORTED_PACKAGES.md): how a requested data package that Twilio cannot provide (for example, an unsupported country) is stored and reported, and how to verify it.
- [AGENTS.md](AGENTS.md): instructions for coding agents working in this repo.
