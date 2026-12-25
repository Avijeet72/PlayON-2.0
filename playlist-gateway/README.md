# PlayON Playlist Gateway

This Worker is separate from the existing PlayON Remote Control Worker and stream proxy.

## Before deployment

1. Keep `Avijeet72/my-playlist` public until the gateway has been deployed and tested.
2. Create a GitHub fine-grained personal access token for `Avijeet72/my-playlist` with **Contents: Read-only** access only.
3. Deploy this directory as a separate Worker named `playon-playlist-gateway`.
4. Add the token as a Worker secret named `GITHUB_TOKEN`. Never put it in source code, Pages variables, or browser JavaScript.
5. Keep the variables in `wrangler.toml`: `GITHUB_OWNER`, `GITHUB_REPO`, and `GITHUB_REF`.

Using Wrangler from this directory:

```sh
wrangler secret put GITHUB_TOKEN
wrangler deploy
```

## Smoke tests

Replace the host with the deployed Worker hostname:

```sh
curl -i https://YOUR-WORKER.workers.dev/health
curl -i https://YOUR-WORKER.workers.dev/playlist?name=PlayON.m3u
```

The playlist test must return HTTP 200 and start with `#EXTM3U`. Test every playlist filename used by the player before changing any player URL.

## Security boundary

- The GitHub token stays on the Worker, not in the browser.
- The filename allowlist prevents arbitrary repository-path reads.
- Edge caching reduces repeated GitHub API requests.
- The browser still receives playlist contents, so this gateway alone does **not** prevent a determined user from copying them. CORS/Origin checks are not authentication.
- Before relying on it against bulk scraping, add and test Cloudflare rate limiting and a human/session challenge. Do not claim complete copy prevention.
- Do not make the playlist repository private or switch the live player until the Worker is deployed, all smoke tests pass, and the player has been updated and tested against the gateway.
