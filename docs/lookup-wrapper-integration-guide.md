# Phone Lookup API — integration guide (for consuming teams)

This API lets **internal Phenom services** check phone numbers using **Twilio Lookup** without holding Twilio credentials. CRM Messaging (`candidates-sms-services`) calls Twilio on your behalf and returns the result.

**You do not need** Twilio API keys or a Twilio account to integrate.

---

## Base URLs

Use the SMS service host for your environment. Example:

| Environment | Base URL (example) |
|-------------|-------------------|
| Int QA | `https://sms-service-intqa.phenompro.com` |

**API path (same in every environment):** `POST /api/lookup/phone`

**Full URL example:** `https://sms-service-intqa.phenompro.com/api/lookup/phone`

(Confirm the exact hostname for QA / Staging / Prod with the Messaging team before go-live.)

---

## What you must send

### Required header

| Header | Required | Description |
|--------|----------|-------------|
| `x-ph-refNum` | **Yes** | Tenant identifier (same meaning as other CRM SMS APIs). Lookups are stored **per tenant**. |

### Required body field

| Field | Required | Description |
|--------|----------|-------------|
| `phoneNumber` | **Yes** | Number to look up. Prefer international format, e.g. `+14155552671`. For numbers without `+`, also send `countryCode` (e.g. `US`). |

### Optional body fields

| Field | Default | Description |
|--------|---------|-------------|
| `fields` | *(empty)* | Extra paid Twilio data packages, comma-separated. If omitted, a **free Basic** lookup runs (format + light validation). |
| `countryCode` | — | Use when `phoneNumber` is **not** in `+` format (e.g. `4155552671` with `countryCode: "US"`). |
| `useCache` | `true` | `true` = may return a recent stored result and may return older data if Twilio is temporarily down. `false` = always ask Twilio, short timeout, **no** stale fallback (use on tight latency paths). |
| `partnerSubId` | Same as `x-ph-refNum` | Optional tag sent to Twilio for billing/reporting (max 64 characters). |

### Allowed `fields` values (today)

Only these package names are accepted (anything else returns **400**):

- `sms_pumping_risk`
- `line_type_intelligence`

Example: `"fields": "sms_pumping_risk"` or `"fields": "line_type_intelligence,sms_pumping_risk"`.

---

## Example requests (cURL)

Replace `YOUR_REFNUM` with your tenant ref number.

**Basic lookup (free tier fields):**

```bash
curl -sS -X POST 'https://sms-service-intqa.phenompro.com/api/lookup/phone' \
  -H 'Content-Type: application/json' \
  -H 'x-ph-refNum: YOUR_REFNUM' \
  -d '{
    "phoneNumber": "+14155552671"
  }'
```

**With risk / line-type packages:**

```bash
curl -sS -X POST 'https://sms-service-intqa.phenompro.com/api/lookup/phone' \
  -H 'Content-Type: application/json' \
  -H 'x-ph-refNum: YOUR_REFNUM' \
  -d '{
    "phoneNumber": "+14155552671",
    "fields": "sms_pumping_risk,line_type_intelligence"
  }'
```

**National number (no `+`):**

```bash
curl -sS -X POST 'https://sms-service-intqa.phenompro.com/api/lookup/phone' \
  -H 'Content-Type: application/json' \
  -H 'x-ph-refNum: YOUR_REFNUM' \
  -d '{
    "phoneNumber": "4155552671",
    "countryCode": "US"
  }'
```

**Low-latency call (no cache, no stale fallback):**

```bash
curl -sS -X POST 'https://sms-service-intqa.phenompro.com/api/lookup/phone' \
  -H 'Content-Type: application/json' \
  -H 'x-ph-refNum: YOUR_REFNUM' \
  -d '{
    "phoneNumber": "+14155552671",
    "fields": "sms_pumping_risk",
    "useCache": false
  }'
```

---

## Successful response

HTTP **200**. Body is mostly **Twilio Lookup v2 JSON**, plus a few extra fields from our service:

| Extra field | Meaning |
|-------------|---------|
| `checked_at` | When this result was last fetched from Twilio (UTC timestamp). |
| `fields` | List of lookup packages used (empty for Basic). |
| `cached` | `true` if the answer came from our stored copy, `false` if we just called Twilio. |
| `stale` | Present and `true` only if Twilio failed temporarily and we returned the last stored copy for **your tenant**. |

Twilio’s `url` field is **not** included.

Example shape (values will vary):

```json
{
  "phone_number": "+14155552671",
  "national_format": "(415) 555-2671",
  "country_code": "US",
  "checked_at": "2026-12-01T12:00:00Z",
  "fields": ["sms_pumping_risk"],
  "cached": false
}
```

---

## Error responses

Errors use a simple JSON shape:

```json
{
  "code": "ERROR_CODE",
  "message": "Human-readable explanation"
}
```

| HTTP status | Typical `code` | What it usually means |
|-------------|----------------|------------------------|
| 400 | `MISSING_REF_NUM` | Header `x-ph-refNum` missing or empty. |
| 400 | `INVALID_PHONE_NUMBER` | Number could not be parsed or is not dialable. |
| 400 | `FIELD_NOT_ALLOWED` | A value in `fields` is not on the allowlist. |
| 400 | `INVALID_REQUEST_BODY` | Missing `phoneNumber` or invalid JSON. |
| 502 | `PROVIDER_ERROR` | Twilio rejected or failed the request. |
| 503 | `RATE_LIMITED` | Twilio rate limit; no usable cached copy for your tenant. |
| 504 | `TIMEOUT` | Twilio did not respond in time; no usable cached copy (or `useCache` was `false`). |

---

## Caching (what integrators should know)

- Results for the same **tenant** + **phone** + **fields** may be reused for up to **30 days** (default).
- Two different tenants with the same phone number **do not** share cache.
- For interactive or send-time checks where you need a **fresh** Twilio answer, set `"useCache": false`.

---

## Security and access

- Intended for **internal** Phenom services (same network / VPN patterns as other SMS service APIs).
- Send **`x-ph-refNum`** for every call so data stays tenant-scoped.
- Do **not** log full phone numbers in your service logs if your team’s privacy policy restricts it.

---

## Support and change control

- **Jira (Messaging):** PHEM-2642247 (Twilio Lookup wrapper).
- **Technical contract (engineering):** `docs/lookup-wrapper-contract.md` in `candidates-sms-services`.
- **Questions:** CRM Messaging / `candidates-sms-services` owners.

---

## Quick checklist before you integrate

1. You have the correct **base URL** for your environment.
2. Every request includes **`x-ph-refNum`** and **`phoneNumber`**.
3. You only request **`fields`** that are on the allowlist (or omit `fields` for Basic).
4. You chose **`useCache`** intentionally (`true` for most UI/reporting, `false` for strict real-time sends).
5. You handle **400 / 502 / 503 / 504** without retrying blindly on rate limits.