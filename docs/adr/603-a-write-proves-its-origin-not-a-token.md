# 603 a-write-proves-its-origin-not-a-token
epic: none · pr: none · supersedes: 041, 022, 059 @csrf @origin

## Decisions
- @csrf @origin — An unsafe-method request is admitted only when its `Origin` header equals one of the configured SPA origins exactly; there is no CSRF token, cookie or echoed header. The double-submit cookie had to be minted on any request that lacked it, so the cached published read answered with `Set-Cookie` and the edge stopped caching it, and the browser already attaches an `Origin` that page script cannot forge. The same origin list drives CORS, so the two cannot disagree.
  REJECTED: keeping the keyed double-submit token and minting it only on an uncached endpoint — fixes the cache but keeps a signing key, a cookie, the SPA's echo and its retry, all to prove what the `Origin` header already states.
  REJECTED: `Sec-Fetch-Site` alone — the SPA and the API are sibling hosts under one registrable domain, so a request from any other subdomain also reads `same-site`.
  INVARIANT: a write whose `Origin` is not on the list is refused with 403 before any handler runs and writes nothing: an origin from another host (a sibling subdomain) is refused first by the CORS filter with a plain-text `Invalid CORS request`, and a write with no `Origin` or with the API's own origin reaches the write filter and gets `CROSS_ORIGIN_WRITE_REFUSED`; safe methods pass untouched — `CrossOriginWriteIT` through the assembled chain, and the decision table of `CrossOriginWriteFilterTest` for the filter alone (`Origin: null`, another scheme or port, a trailing slash).
  INVARIANT: the write filter never sets a cookie, and the published content read answers without `Set-Cookie` — `CrossOriginWriteFilterTest` and `PublishedPlannerDeviceCookieIT`.
  INVARIANT: no CORS allowed-header list names `X-CSRF-Token`; a preflight that asks for it is refused — `SecurityIT` for the application, unenforced for the reverse proxy.
  NON-GOAL: protecting a non-browser client that carries the auth cookie — it must send the allowed `Origin` itself; no production caller writes to the API outside a browser.
  NON-GOAL: protecting mutating GETs — the OAuth callback is the only one and its state parameter guards it.

## Superseded
- @csrf @origin → fulfilled — INVARIANT: the change ships in three steps, each only after the previous one is live: the backend that checks `Origin` in every region; then the SPA that stops sending `X-CSRF-Token`, since the SPA deploys on merge and a region still running the token filter refuses every write that lacks the header; then `X-CSRF-Token` leaves the CORS allowed headers (application and reverse proxy), once open tabs of the old SPA have reloaded, since their preflight asks for it and every write would break — unenforced, a deploy-order condition.

## Takeaway
- takeaway: prefer a fact the platform already attests over a token the server must mint, store and have echoed back; every minted artifact is one more thing that leaks into a response that should carry none.
