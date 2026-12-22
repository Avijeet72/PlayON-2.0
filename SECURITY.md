# Security Policy

## Reporting a vulnerability

Please do not publish exploit details, credentials, playlist access tokens, or private stream URLs in public issues.

If GitHub Private Vulnerability Reporting is enabled for this repository, use the repository's **Security** tab to submit a private report. Otherwise, contact the repository owner privately before sharing technical details.

## Maintainer checklist

- Keep GitHub account two-factor authentication enabled.
- Do not commit API keys, passwords, provider credentials, or private playlist URLs.
- Review changes before merging into `main`.
- Keep deployment secrets in the hosting provider's secret store, not in browser JavaScript or repository files.
- Treat playlist and stream URLs delivered to a browser as discoverable by that browser's user.
