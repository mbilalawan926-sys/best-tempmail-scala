# best-tempmail for Scala

Disposable email inboxes for automated tests. Create a throwaway address, wait for the email, and get the verification code or the link to click.

Scala 3 and 2.13, Java 11 or newer. No dependencies outside the Scala standard library and the JDK.

## Install

With [JitPack](https://jitpack.io/#mbilalawan926-sys/best-tempmail-scala), in `build.sbt`:

```scala
resolvers += "jitpack" at "https://jitpack.io"
libraryDependencies += "com.github.mbilalawan926-sys.best-tempmail-scala" %% "best-tempmail-scala" % "v1.0.0" % Test
```

## Use

```scala
import com.besttempmail.client._
import scala.concurrent.duration._

val client = new TempMailClient(sys.env.get("BTM_API_KEY"))

client.withInbox() { inbox =>                 // deleted afterwards, even if this throws
  signUp(inbox.address)
  val code = client.waitForCode(inbox.address, filters = Filters(subject = Some("verify")))
  submitCode(code)
}
```

Get a key at [best-tempmail.com/api](https://best-tempmail.com/api). Without one the free tier applies.

These are real addresses on real domains that receive genuine internet mail, so a test can sign up to a third-party service and get through its email verification. Not an SMTP sandbox.

## Waiting for mail

```scala
val msg  = client.waitForMessage(address, 90.seconds, Filters(from = Some("github"), hasCode = Some(true)))
val code = client.waitForCode(address)
val url  = client.waitForActionUrl(address, filters = Filters(subject = Some("confirm")))
```

What the waits do right:

1. **They look at mail that already arrived before waiting.** The long-poll endpoint signals mail *arriving* and cannot see a message that landed before the call. The tests use a mock that refuses the long poll and fail if this check is removed.
2. **With a filter they poll the listing instead**, because the long poll cannot filter.
3. **The timeout is yours.** A 120-second timeout makes as many 50-second polls as it takes.
4. **A brief "too busy" (429 with a short Retry-After) pauses and keeps waiting.** A long Retry-After, such as a daily limit, is thrown at once.

`waitForCode` throws `ExtractionException` if the mail held no code, rather than returning an empty string.

## Searching an inbox

```scala
val page = client.listMessages(
  address,
  Filters(
    from = Some("github"), subject = Some("verify"), q = Some("confirm your email"),
    to = Some("+signup"), body = Some("click below"),
    excludeFrom = Some("newsletter"), excludeSubject = Some("welcome"),
    attachmentName = Some("invoice"), attachmentType = Some("pdf"),
    hasAttachments = Some(true), hasCode = Some(true), hasLink = Some(true),
    since = Some("2026-12-27T10:00:00Z")),
  limit = Some(50), order = Some("oldest"))
```

Filters run on the server and combine with AND. Empty values are left out.

## Everything else

```scala
client.createInbox(domain = Some("linsal.site"), lifetimeMinutes = Some(120))
client.createInboxes(20)                    // paid plans, one per parallel test
client.getInbox(address)
client.deleteInbox(address)                 // safe to call twice
client.getDomains()
client.getMessage(address, id)              // text, html, attachments
client.downloadAttachment(address, id, 0)   // Array[Byte]
client.getOtp(address, id)                  // code, confidence, candidates
client.getLinks(address, id)
client.getUsage()
```

Typed results keep every field the API sent in `raw`.

## Webhooks

```scala
val event = Webhooks.verify(secret,
  request.getHeader(Webhooks.TimestampHeader),
  request.getHeader(Webhooks.SignatureHeader),
  rawBodyBytes)
```

Pass the raw body exactly as received. It throws `InvalidSignatureException` on a bad signature or a timestamp more than five minutes off.

## Errors

All under `TempMailException`. `ApiException` has `status`, `serverMessage`, `requestId`, `retryAfter`, `isNotFound` and `isRateLimited`. `NoMessageException` means nothing matched in time. Printing the client never shows your key.

## Development

```bash
python3 src/test/mock_server.py 8765 &
sbt "Test/runMain com.besttempmail.client.ContractTest"     # against the mock
sbt "Test/runMain com.besttempmail.client.LiveCheck"        # real API, needs BTM_API_KEY
```

MIT licensed.
