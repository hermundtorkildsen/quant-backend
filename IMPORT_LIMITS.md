# Quant AI import limits

These limits cover the authenticated recipe text, image and file endpoints.
URLs are source metadata. They are never fetched or resolved by the backend.
The provider is a fixed HTTPS endpoint and redirects are disabled.

| Environment variable | Default |
| --- | --- |
| QUANT_IMPORT_ACCOUNT_PER_MINUTE | 4 requests in a rolling minute |
| QUANT_IMPORT_ACCOUNT_PER_DAY | 25 requests in a rolling 24 hours |
| QUANT_IMPORT_GLOBAL_PER_DAY | 120 requests per instance in a rolling 24 hours |
| QUANT_IMPORT_MAX_CONCURRENT | 3 per instance and at most 1 per account |
| QUANT_IMPORT_PROVIDER_TIMEOUT | 40 seconds |

Limits use the authenticated account ID. Forwarded headers play no role.
Admitted attempts count even when the payload cannot be parsed or the provider
fails. An over-limit response includes HTTP 429, a stable error code and
Retry-After. Requests rejected by the admission gate do not consume quota.
There are no application-level retries of paid provider calls.

Text transport is capped at 320 KiB and recipe text at 50,000 characters.
Multipart is capped at 5 MiB per file and 6 MiB per request. PDFs are capped at
25 pages. DOCX preflight bounds ZIP entries and expanded bytes. Document
extraction has two worker threads, no queue and an eight-second wait deadline.
An uninterruptible parser can occupy one worker until it returns.

These limits are per process and reset on restart or redeploy. They bound
attempts, not the Anthropic bill, and depend on retaining a single instance
for the stated service-wide budget. Set a provider-side spend cap separately
if you require a hard financial ceiling. No schema migration or new service
is needed.
