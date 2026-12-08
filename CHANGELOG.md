# Changelog

## 0.1.1

- Fixed: a 401 or 403 from the ingest endpoint no longer retries at every flush. When the token
  provider returns the same token (or the retry with a new token is rejected again), the batch is
  kept and delivery backs off with the same exponential backoff as transient failures (full
  jitter, base 2 s, cap 5 min). A different token still gets one immediate retry. Any 2xx resets
  the backoff.
- Fixed: a 403 no longer drops the batch; consented data is never discarded silently on an auth
  rejection.

## 0.1.0

- Initial release.
