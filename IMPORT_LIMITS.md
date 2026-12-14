# Quant AI import limits

These limits cover authenticated recipe text, image, file and URL imports.
Source links submitted with pasted text are metadata only. The dedicated URL
import fetches public HTTPS recipe pages as described below. The AI provider
is a separate fixed HTTPS endpoint and its redirects are disabled.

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

## Website recipes

\`POST /api/recipes/import-url\` accepts \`{"url":"https://example.com/recipe"}\`
and returns an editable preview. It does not save a recipe. Confirmation uses
\`POST /api/recipes/import-url/confirm\` with the edited recipe, assigning a new
ID and rejecting the same source for that account. Existing saved recipes
continue to use the regular save endpoint. No database migration is needed.

The importer accepts HTTPS DNS names on port 443. It validates all DNS answers,
pins approved addresses for the connection, checks the HTTPS certificate
against the original hostname, and repeats the checks on each of at most four
redirects. Its fetch deadline is 12 seconds, with three-second connection
and socket timeouts and a 1.5 MB response body limit. It accepts identity
HTML/XHTML only and does not fetch subresources or execute JavaScript.
Schema.org Recipe JSON-LD and microdata get priority. The fallback looks for
ingredients and instructions in the visible HTML. The extracted text goes
through the existing AI parser and requires review before saving.

Sites that require sign-in, a browser challenge or client-side rendering may
need the separate text importer. Changing a query parameter can change the
identity of a source URL. Cancellation in the Android UI discards the result
locally, but a provider request already sent may still consume quota.
