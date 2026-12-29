package com.besttempmail.client

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration._

/** Base class of every error this library throws. */
class TempMailException(message: String, cause: Throwable = null) extends RuntimeException(message, cause)

/** The API answered with a non-2xx status. retryAfter is in seconds, from the Retry-After header. */
final class ApiException(
    val status: Int,
    val serverMessage: String,
    val requestId: Option[String],
    val retryAfter: Option[Long],
    val upgrade: Option[String]
) extends TempMailException(ApiException.describe(status, serverMessage, requestId, retryAfter, upgrade)) {
  def isNotFound: Boolean = status == 404
  def isRateLimited: Boolean = status == 429
}

object ApiException {
  private def describe(status: Int, msg: String, rid: Option[String], retry: Option[Long], upgrade: Option[String]): String = {
    val sb = new StringBuilder("best-tempmail: ").append(status)
    if (msg.nonEmpty) sb.append(": ").append(msg)
    retry.foreach(r => sb.append(" (retry after ").append(r).append("s)"))
    upgrade.foreach(u => sb.append(" (see ").append(u).append(")"))
    rid.foreach(r => sb.append(" [request ").append(r).append("]"))
    sb.toString
  }
}

/** No matching message arrived within the timeout. */
final class NoMessageException(message: String) extends TempMailException(message)

/** A message arrived, but no code or action link could be found in it. */
final class ExtractionException(message: String, val messageId: Option[String], val confidence: Option[String])
    extends TempMailException(message)

/** A webhook delivery failed verification. */
final class InvalidSignatureException(message: String) extends TempMailException(message)

/** Search filters, all optional. Strings match case-insensitively. Empty strings are left out. */
final case class Filters(
    from: Option[String] = None,
    subject: Option[String] = None,
    q: Option[String] = None,
    to: Option[String] = None,
    body: Option[String] = None,
    excludeFrom: Option[String] = None,
    excludeSubject: Option[String] = None,
    attachmentName: Option[String] = None,
    attachmentType: Option[String] = None,
    hasAttachments: Option[Boolean] = None,
    hasCode: Option[Boolean] = None,
    hasLink: Option[Boolean] = None,
    /** ISO 8601 time, or a message id: only mail newer than it. */
    since: Option[String] = None,
    until: Option[String] = None
) {
  private[client] def toQuery: ListBuffer[(String, String)] = {
    val out = ListBuffer[(String, String)]()
    def text(k: String, v: Option[String]): Unit = v.filter(_.nonEmpty).foreach { s =>
      if (s.length > 200) throw new IllegalArgumentException(k + " is longer than 200 characters")
      out += (k -> s)
    }
    def flag(k: String, v: Option[Boolean]): Unit = v.foreach(b => out += (k -> b.toString))
    text("from", from)
    text("subject", subject)
    text("q", q)
    text("to", to)
    text("body", body)
    text("exclude_from", excludeFrom)
    text("exclude_subject", excludeSubject)
    text("attachment_name", attachmentName)
    text("attachment_type", attachmentType)
    flag("has_attachments", hasAttachments)
    flag("has_code", hasCode)
    flag("has_link", hasLink)
    text("since", since)
    text("until", until)
    out
  }
}

/** An inbox. raw holds every field the API returned. */
final case class Inbox(address: String, createdAt: Option[String], expiresAt: Option[String], raw: Map[String, Any])

/** One message in a listing. raw holds every field the API returned. */
final case class MessageSummary(
    id: String,
    from: Option[String],
    to: Option[String],
    subject: Option[String],
    date: Option[String],
    hasAttachments: Boolean,
    raw: Map[String, Any]
)

final case class MessageList(messages: Vector[MessageSummary], hasMore: Boolean, raw: Map[String, Any])

object TempMailClient {
  val Version = "1.0.0"
  val DefaultBaseUrl = "https://api.best-tempmail.com/v1"

  private val MaxServerWait = 50L
  private val PollIntervalMs = 2000L
  private val DefaultBackoff = 5L // seconds, when a 429 inside a wait gives no Retry-After
  private val MaxBackoff = 30L // a longer Retry-After is a real limit: it is thrown
  private val Hex = "0123456789ABCDEF"

  /** Percent-encodes all but unreserved characters, so @ and + survive a path. */
  def esc(value: String): String = {
    val sb = new StringBuilder
    value.getBytes(UTF_8).foreach { b =>
      val c = b & 0xff
      val ch = c.toChar
      if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') ||
          ch == '-' || ch == '.' || ch == '_' || ch == '~') sb.append(ch)
      else sb.append('%').append(Hex.charAt(c >> 4)).append(Hex.charAt(c & 15))
    }
    sb.toString
  }

  private[client] def str(o: Map[String, Any], k: String): Option[String] = o.get(k) match {
    case Some(s: String) => Some(s)
    case _               => None
  }

  private def obj(v: Any): Option[Map[String, Any]] = v match {
    case m: Map[_, _] => Some(m.asInstanceOf[Map[String, Any]])
    case _            => None
  }

  private def sleepMs(ms: Long): Unit =
    if (ms > 0) {
      try Thread.sleep(ms)
      catch {
        case e: InterruptedException =>
          Thread.currentThread().interrupt()
          throw new TempMailException("best-tempmail: interrupted while waiting", e)
      }
    }

  private def toSummary(m: Map[String, Any]): Option[MessageSummary] =
    str(m, "id").map { id =>
      MessageSummary(id, str(m, "from"), str(m, "to"), str(m, "subject"), str(m, "date"),
        m.get("has_attachments").contains(true), m)
    }

  private def toList(j: Map[String, Any]): MessageList = {
    val msgs = j.get("messages") match {
      case Some(xs: Iterable[_]) => xs.toVector.flatMap(x => obj(x).flatMap(toSummary))
      case _                     => Vector.empty[MessageSummary]
    }
    MessageList(msgs, j.get("has_more").contains(true), j)
  }
}

/**
 * Client for the best-tempmail API.
 *
 * {{{
 * val client = new TempMailClient(sys.env.get("BTM_API_KEY"))
 * client.withInbox() { inbox =>
 *   signUp(inbox.address)
 *   val code = client.waitForCode(inbox.address, filters = Filters(subject = Some("verify")))
 * }
 * }}}
 *
 * @param requestTimeout one HTTP request. Keep it above 55 seconds, the longest a long poll holds.
 */
final class TempMailClient(
    apiKey: Option[String] = None,
    baseUrl: String = TempMailClient.DefaultBaseUrl,
    val requestTimeout: FiniteDuration = 90.seconds
) {
  import TempMailClient._

  private val key: Option[String] = apiKey.filter(_.nonEmpty)
  val url: String = baseUrl.replaceAll("/+$", "")
  private val http: HttpClient = HttpClient.newBuilder()
    .followRedirects(HttpClient.Redirect.NEVER)
    .connectTimeout(java.time.Duration.ofSeconds(30))
    .build()

  /** Never contains the key: test output and CI logs are not private. */
  override def toString: String = "TempMailClient(" + url + ", key=" + (if (key.isDefined) "set" else "none") + ")"

  // ------------------------------------------------------------------- http

  /** The plain HTTP layer. Throws ApiException for any non-2xx answer. */
  def request(
      method: String,
      path: String,
      query: Seq[(String, String)] = Nil,
      body: Option[Map[String, Any]] = None
  ): HttpResponse[Array[Byte]] = {
    var u = url + path
    if (query.nonEmpty) u += "?" + query.map { case (k, v) => esc(k) + "=" + esc(v) }.mkString("&")
    val b = HttpRequest.newBuilder(URI.create(u))
      .timeout(java.time.Duration.ofMillis(requestTimeout.toMillis))
      .header("Accept", "application/json")
      .header("User-Agent", "best-tempmail-scala/" + Version)
    key.foreach(k => b.header("x-api-key", k))
    body match {
      case Some(m) =>
        b.header("Content-Type", "application/json")
        b.method(method, HttpRequest.BodyPublishers.ofString(Json.write(m), UTF_8))
      case None =>
        b.method(method, HttpRequest.BodyPublishers.noBody())
    }
    val res =
      try http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray())
      catch {
        case e: InterruptedException =>
          Thread.currentThread().interrupt()
          throw new TempMailException("best-tempmail: " + method + " " + path + ": interrupted", e)
        case e: Exception =>
          val m = Option(e.getMessage).getOrElse(e.getClass.getSimpleName)
          throw new TempMailException("best-tempmail: " + method + " " + path + ": " + m, e)
      }
    val status = res.statusCode()
    if (status < 200 || status > 299) {
      val raw = new String(res.body(), UTF_8)
      val p: Map[String, Any] =
        try obj(Json.parse(raw)).getOrElse(Map.empty)
        catch { case _: Exception => Map.empty }
      val msg = str(p, "error").orElse(str(p, "message")).getOrElse {
        val t = raw.trim
        if (t.length > 200) t.substring(0, 200) + "..." else t
      }
      val hdr = (n: String) => { val o = res.headers().firstValue(n); if (o.isPresent) Some(o.get) else None }
      val rid = str(p, "request_id").orElse(hdr("x-request-id"))
      val retry = hdr("retry-after").map(_.trim).filter(s => s.nonEmpty && s.forall(_.isDigit)).map(_.toLong)
      throw new ApiException(status, msg, rid, retry, str(p, "upgrade"))
    }
    res
  }

  private def call(
      method: String,
      path: String,
      query: Seq[(String, String)] = Nil,
      body: Option[Map[String, Any]] = None
  ): Map[String, Any] = {
    val raw = new String(request(method, path, query, body).body(), UTF_8)
    if (raw.trim.isEmpty) Map.empty
    else {
      val v =
        try Json.parse(raw)
        catch {
          case _: Exception =>
            throw new TempMailException("best-tempmail: " + method + " " + path + " returned something that is not JSON")
        }
      obj(v).getOrElse(throw new TempMailException("best-tempmail: " + method + " " + path + " did not return an object"))
    }
  }

  // ---------------------------------------------------------------- inboxes

  def createInbox(username: Option[String] = None, domain: Option[String] = None, lifetimeMinutes: Option[Int] = None): Inbox = {
    val body = scala.collection.mutable.LinkedHashMap[String, Any]()
    username.filter(_.nonEmpty).foreach(u => body("username") = u)
    domain.filter(_.nonEmpty).foreach(d => body("domain") = d)
    lifetimeMinutes.filter(_ > 0).foreach(m => body("lifetime_minutes") = m)
    val j = call("POST", "/inboxes", body = if (body.isEmpty) None else Some(body.toMap))
    str(j, "address").filter(_.nonEmpty) match {
      case Some(a) => Inbox(a, str(j, "created_at"), str(j, "expires_at"), j)
      case None    => throw new TempMailException("best-tempmail: inbox created but the response carried no address")
    }
  }

  def createInboxes(count: Int, domain: Option[String] = None): Map[String, Any] = {
    require(count >= 1 && count <= 50, "count must be between 1 and 50")
    val body: Map[String, Any] = domain.filter(_.nonEmpty) match {
      case Some(d) => Map("count" -> count, "domain" -> d)
      case None    => Map("count" -> count)
    }
    call("POST", "/inboxes/bulk", body = Some(body))
  }

  def getInbox(address: String): Map[String, Any] = call("GET", "/inboxes/" + esc(address))

  /** Deleting an inbox that is already gone is not an error. */
  def deleteInbox(address: String): Unit =
    try { call("DELETE", "/inboxes/" + esc(address)); () }
    catch { case e: ApiException if e.status == 404 => () }

  def getDomains(): Vector[String] = call("GET", "/domains").get("domains") match {
    case Some(xs: Iterable[_]) => xs.toVector.collect { case s: String => s }
    case _                     => Vector.empty
  }

  /** Creates an inbox, runs f, and deletes the inbox afterwards even if f throws. */
  def withInbox[T](username: Option[String] = None, domain: Option[String] = None)(f: Inbox => T): T = {
    val inbox = createInbox(username, domain)
    try f(inbox)
    finally {
      try deleteInbox(inbox.address)
      catch { case _: Exception => () }
    }
  }

  // --------------------------------------------------------------- messages

  def listMessages(
      address: String,
      filters: Filters = Filters(),
      limit: Option[Int] = None,
      offset: Option[Int] = None,
      order: Option[String] = None
  ): MessageList = {
    val q = ListBuffer[(String, String)]()
    limit.foreach { l =>
      require(l >= 1 && l <= 200, "limit must be between 1 and 200")
      q += ("limit" -> l.toString)
    }
    offset.foreach { o =>
      require(o >= 0 && o <= 5000, "offset must be between 0 and 5000")
      q += ("offset" -> o.toString)
    }
    order.filter(_.nonEmpty).foreach { o =>
      require(o == "newest" || o == "oldest", "order must be newest or oldest")
      q += ("order" -> o)
    }
    q ++= filters.toQuery
    toList(call("GET", "/inboxes/" + esc(address) + "/messages", q.toList))
  }

  /** The full message: text, html, headers, attachments. */
  def getMessage(address: String, id: String): Map[String, Any] = {
    val j = call("GET", "/inboxes/" + esc(address) + "/messages/" + esc(id))
    j.get("message").flatMap(obj).getOrElse(j)
  }

  def getOtp(address: String, id: String): Map[String, Any] =
    call("GET", "/inboxes/" + esc(address) + "/messages/" + esc(id) + "/otp")

  def getLinks(address: String, id: String): Map[String, Any] =
    call("GET", "/inboxes/" + esc(address) + "/messages/" + esc(id) + "/links")

  def downloadAttachment(address: String, id: String, index: Int): Array[Byte] = {
    require(index >= 0, "attachment index must not be negative")
    request("GET", "/inboxes/" + esc(address) + "/messages/" + esc(id) + "/attachments/" + index).body()
  }

  // ------------------------------------------------------------------ waits

  /**
   * Waits for a message. Looks at mail that ALREADY arrived first: the long
   * poll signals mail arriving and cannot see a message that landed before
   * the call. With a filter it polls the listing, because the long poll cannot
   * filter. The timeout is the caller's, across as many requests as it takes.
   */
  def waitForMessage(address: String, timeout: FiniteDuration = 60.seconds, filters: Filters = Filters()): MessageSummary = {
    val q = filters.toQuery
    val filtered = q.nonEmpty
    q += ("limit" -> "1")
    val query = q.toList
    val path = "/inboxes/" + esc(address)
    val start = System.nanoTime()
    val deadline = start + timeout.toNanos
    def leftMs: Long = (deadline - System.nanoTime()) / 1000000L

    // A short 429 inside a wait (for example too many waits open on one key)
    // means "try again in a moment", not "give up". Longer limits still throw.
    // None after pausing when the server said it was busy.
    def attempt(p: String, qs: Seq[(String, String)]): Option[Map[String, Any]] =
      try Some(call("GET", p, qs))
      catch {
        case e: ApiException if e.status == 429 && e.retryAfter.getOrElse(DefaultBackoff) <= MaxBackoff =>
          val left = leftMs
          if (left > 0) sleepMs(math.min(left, e.retryAfter.getOrElse(DefaultBackoff) * 1000L))
          None
      }

    val first = attempt(path + "/messages", query).map(toList)
    first.flatMap(_.messages.headOption) match {
      case Some(m) => return m
      case None    => ()
    }

    while (System.nanoTime() < deadline) {
      val left = leftMs
      if (filtered) {
        sleepMs(math.min(math.max(left, 0L), PollIntervalMs))
        attempt(path + "/messages", query).map(toList).flatMap(_.messages.headOption) match {
          case Some(m) => return m
          case None    => ()
        }
      } else {
        val secs = math.max(1L, math.min(MaxServerWait, math.ceil(left / 1000.0).toLong))
        attempt(path + "/wait", List("timeout" -> secs.toString)) match {
          case Some(w) if !w.get("timed_out").contains(true) =>
            w.get("message").flatMap(obj).flatMap(toSummary) match {
              case Some(m) => return m
              case None    => ()
            }
          case _ => ()
        }
      }
    }
    val waited = "%.1f".formatLocal(java.util.Locale.ROOT, (System.nanoTime() - start) / 1e9)
    throw new NoMessageException("best-tempmail: no matching message arrived at " + address + " within " + waited + "s")
  }

  def waitForOtp(address: String, timeout: FiniteDuration = 60.seconds, filters: Filters = Filters()): Map[String, Any] =
    getOtp(address, waitForMessage(address, timeout, filters).id)

  /** Throws ExtractionException rather than returning an empty code. */
  def waitForCode(address: String, timeout: FiniteDuration = 60.seconds, filters: Filters = Filters()): String = {
    val r = waitForOtp(address, timeout, filters)
    str(r, "code").filter(_.nonEmpty).getOrElse {
      val id = str(r, "message_id")
      throw new ExtractionException(
        "best-tempmail: message " + id.getOrElse("?") + " arrived but no verification code could be extracted from it",
        id, str(r, "confidence"))
    }
  }

  def waitForActionUrl(address: String, timeout: FiniteDuration = 60.seconds, filters: Filters = Filters()): String = {
    val m = waitForMessage(address, timeout, filters)
    val l = getLinks(address, m.id)
    str(l, "action_url").filter(_.nonEmpty).getOrElse {
      val id = str(l, "message_id")
      throw new ExtractionException(
        "best-tempmail: message " + id.getOrElse("?") + " arrived but no clear call-to-action link was found in it",
        id, str(l, "confidence"))
    }
  }

  def getUsage(): Map[String, Any] = call("GET", "/usage")

  def getHealth(): Map[String, Any] = call("GET", "/health")
}
