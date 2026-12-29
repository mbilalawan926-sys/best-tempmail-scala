# Changelog

## 1.0.0 (29 Dec 2026)

First release. Scala 3 and 2.13, Java 11 or newer, no dependencies outside the standard library.

- Inboxes: create, bulk create, read, delete (idempotent), and `withInbox() { }`, which deletes the inbox afterwards even if the block throws.
- Messages: list with every server-side filter, read, attachments, code and link extraction.
- Waits that look at mail already arrived first, honour the caller's full timeout, poll the listing when filtered, and pause on a short 429.
- Webhook signature verification with a replay window.
