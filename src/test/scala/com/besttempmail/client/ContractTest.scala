package com.besttempmail.client

// Contract tests against src/test/mock_server.py (start it first):
//   python3 src/test/mock_server.py 8765 &
//   sbt "Test/runMain com.besttempmail.client.ContractTest"
// Plain checks with no test framework, so they run anywhere the JDK does.

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import scala.collection.mutable.LinkedHashMap
import scala.concurrent.duration._
import scala.reflect.ClassTag

object ContractTest {
  private val Mock = sys.env.getOrElse("BTM_MOCK_URL", "http://127.0.0.1:8765")
  private val Addr = "nepu+signup@linsal.site"
  private val Key = "test-key-0000"
  private val raw = HttpClient.newHttpClient()
  private val c = new TempMailClient(Some(Key), Mock + "/v1")

  final class Fail(msg: String) extends Exception(msg)

  private def check(ok: Boolean, what: => String): Unit = if (!ok) throw new Fail(what)

  private def eq(got: Any, want: Any, what: String = "value"): Unit =
    if (got != want) throw new Fail(what + ": expected " + want + ", got " + got)

  private def throws[E <: Throwable](block: => Any)(implicit ct: ClassTag[E]): E = {
    val name = ct.runtimeClass.getSimpleName
    val caught: Option[Throwable] =
      try { block; None }
      catch { case e: Throwable => Some(e) }
    caught match {
      case Some(e) if ct.runtimeClass.isInstance(e) => e.asInstanceOf[E]
      case Some(e)                                  => throw new Fail("expected " + name + ", got " + e)
      case None                                     => throw new Fail("expected " + name + ", nothing was thrown")
    }
  }

  private def resp(status: Int, json: Any = null, text: String = null, headers: Map[String, String] = null): Map[String, Any] = {
    var m = Map[String, Any]("status" -> status)
    if (json != null) m += ("json" -> json)
    if (text != null) m += ("text" -> text)
    if (headers != null) m += ("headers" -> headers)
    m
  }

  private def route(method: String, suffix: String, responses: Map[String, Any]*): Map[String, Any] =
    Map("method" -> method, "path_suffix" -> suffix, "responses" -> responses.toList)

  private def reset(routes: Map[String, Any]*): Unit = {
    val req = HttpRequest.newBuilder(URI.create(Mock + "/__mock/reset"))
      .POST(HttpRequest.BodyPublishers.ofString(Json.write(Map("routes" -> routes.toList)))).build()
    raw.send(req, HttpResponse.BodyHandlers.ofString())
  }

  private def requests(): Vector[Map[String, Any]] = {
    val req = HttpRequest.newBuilder(URI.create(Mock + "/__mock/requests")).GET().build()
    Json.parse(raw.send(req, HttpResponse.BodyHandlers.ofString()).body()).asInstanceOf[Vector[Map[String, Any]]]
  }

  private def query(r: Map[String, Any]): Map[String, Any] = r("query").asInstanceOf[Map[String, Any]]
  private def headers(r: Map[String, Any]): Map[String, Any] = r("headers").asInstanceOf[Map[String, Any]]
  private def waits(): Int = requests().count(_("path").asInstanceOf[String].endsWith("/wait"))
  private def ms(t0: Long): Long = (System.nanoTime() - t0) / 1000000L

  private val summary: Map[String, Any] = Map(
    "id" -> "m1", "from" -> "Shop <no@shop.com>", "subject" -> "Your code",
    "date" -> "2026-12-27T10:00:00.000Z", "has_attachments" -> false, "to" -> Addr)

  private def listing(msgs: Map[String, Any]*): Map[String, Any] =
    resp(200, Map("messages" -> msgs.toList, "has_more" -> false, "scanned" -> msgs.size, "scan_limit_reached" -> false))

  private def refuse(msgs: Map[String, Any]*): Unit = reset(
    route("GET", "/wait", resp(500, text = "this mock refuses the long poll")),
    route("GET", "/otp", resp(200, Map("message_id" -> "m1", "code" -> "482913", "confidence" -> "high"))),
    route("GET", "/messages", listing(msgs: _*)))

  private val tests = LinkedHashMap[String, () => Unit]()
  private def test(name: String)(body: => Unit): Unit = tests(name) = () => body

  test("1 createInbox sends no body when nothing is set, only set fields otherwise") {
    reset(route("POST", "/inboxes", resp(201, Map("address" -> "a@b.site"))))
    eq(c.createInbox().address, "a@b.site")
    c.createInbox(domain = Some("linsal.site"), lifetimeMinutes = Some(60))
    val r = requests()
    eq(r(0)("body"), "")
    eq(Json.parse(r(1)("body").asInstanceOf[String]), Map("domain" -> "linsal.site", "lifetime_minutes" -> 60L))
  }

  test("2 plus-addressed address survives the path") {
    reset(route("GET", "", resp(200, Map("address" -> Addr))))
    c.getInbox(Addr)
    eq(requests()(0)("raw_path"), "/v1/inboxes/nepu%2Bsignup%40linsal.site")
  }

  test("3 delete: 404 is success, 500 is not") {
    reset(route("DELETE", "", resp(404, Map("error" -> "gone"))))
    c.deleteInbox(Addr)
    reset(route("DELETE", "", resp(500, Map("error" -> "boom"))))
    throws[ApiException](c.deleteInbox(Addr))
  }

  test("4 list sends every filter and nothing else") {
    reset(route("GET", "/messages", listing()))
    c.listMessages(Addr,
      Filters(from = Some("github"), subject = Some("verify"), q = Some("confirm"), to = Some("+signup"),
        body = Some("click"), excludeFrom = Some("news"), excludeSubject = Some("welcome"),
        attachmentName = Some("invoice"), attachmentType = Some("pdf"), hasAttachments = Some(false),
        hasCode = Some(true), hasLink = Some(false), since = Some("2026-12-27T10:00:00Z"),
        until = Some("2026-12-28T00:00:00Z")),
      limit = Some(20), offset = Some(40), order = Some("oldest"))
    val want = Map(
      "limit" -> "20", "offset" -> "40", "order" -> "oldest", "from" -> "github", "subject" -> "verify",
      "q" -> "confirm", "to" -> "+signup", "body" -> "click", "exclude_from" -> "news",
      "exclude_subject" -> "welcome", "attachment_name" -> "invoice", "attachment_type" -> "pdf",
      "has_attachments" -> "false", "has_code" -> "true", "has_link" -> "false",
      "since" -> "2026-12-27T10:00:00Z", "until" -> "2026-12-28T00:00:00Z")
    eq(query(requests()(0)), want, "query")
    throws[IllegalArgumentException](c.listMessages(Addr, limit = Some(0)))
    throws[IllegalArgumentException](c.listMessages(Addr, order = Some("sideways")))
    reset(route("GET", "/messages", listing()))
    c.listMessages(Addr, Filters(subject = Some("")))
    eq(query(requests()(0)).size, 0, "empty filter")
  }

  test("5 getMessage reads the nested message and attachment shape") {
    reset(route("GET", "/m1", resp(200, Map("success" -> true, "message" -> Map(
      "id" -> "m1", "text" -> "hi",
      "attachments" -> List(Map("index" -> 0, "filename" -> "a.pdf", "mime" -> "application/pdf",
        "size" -> 1234, "downloadable" -> false, "requires_plan" -> "pro")))))))
    val m = c.getMessage(Addr, "m1")
    eq(m("text"), "hi")
    eq(m("attachments").asInstanceOf[Vector[Map[String, Any]]](0)("mime"), "application/pdf")
  }

  test("6 guard: the mock really refuses the long poll") {
    refuse()
    throws[ApiException](c.waitForMessage(Addr, 1.second))
  }

  test("7 REGRESSION waitForMessage finds mail that had already arrived") {
    refuse(summary)
    eq(c.waitForMessage(Addr, 5.seconds).id, "m1")
    eq(waits(), 0, "/wait calls")
  }

  test("8 REGRESSION waitForCode finds mail that had already arrived") {
    refuse(summary)
    eq(c.waitForCode(Addr, 5.seconds), "482913")
    eq(waits(), 0, "/wait calls")
  }

  test("9 unfiltered wait long-polls when the inbox is empty") {
    reset(route("GET", "/wait", resp(200, Map("message" -> summary))), route("GET", "/messages", listing()))
    eq(c.waitForMessage(Addr, 5.seconds).id, "m1")
    val w = requests().filter(_("path").asInstanceOf[String].endsWith("/wait"))
    eq(w.size, 1)
    eq(query(w(0))("timeout"), "5")
  }

  test("10 filtered wait never long-polls") {
    reset(route("GET", "/wait", resp(500, text = "no")), route("GET", "/messages", listing(), listing(summary)))
    eq(c.waitForMessage(Addr, 10.seconds, Filters(subject = Some("code"), hasCode = Some(true))).id, "m1")
    val last = query(requests().last)
    eq(last("subject"), "code")
    eq(last("has_code"), "true")
    eq(last("limit"), "1")
    eq(waits(), 0, "/wait calls")
  }

  test("11 honours the timeout across several long polls") {
    reset(route("GET", "/wait", resp(200, Map("message" -> null, "timed_out" -> true))), route("GET", "/messages", listing()))
    val t = System.nanoTime()
    throws[NoMessageException](c.waitForMessage(Addr, 2500.millis))
    check(ms(t) >= 2400, "gave up early")
    check(waits() > 1, "expected more than one long poll")
  }

  test("12 waitForCode throws when no code could be extracted") {
    reset(
      route("GET", "/otp", resp(200, Map("message_id" -> "m1", "code" -> null, "confidence" -> "none"))),
      route("GET", "/messages", listing(summary)))
    val e = throws[ExtractionException](c.waitForCode(Addr, 2.seconds))
    eq(e.messageId, Some("m1"))
  }

  test("13 API error carries status, message, request id and retry-after") {
    reset(route("GET", "/usage", resp(429, Map("error" -> "Slow down.", "request_id" -> "req_1"), headers = Map("Retry-After" -> "30"))))
    var e = throws[ApiException](c.getUsage())
    eq(e.status, 429)
    eq(e.retryAfter, Some(30L))
    eq(e.requestId, Some("req_1"))
    check(e.getMessage.contains("429: Slow down."), e.getMessage)
    reset(route("GET", "/health", resp(502, text = "<html>Bad Gateway</html>", headers = Map("X-Request-ID" -> "edge-9"))))
    e = throws[ApiException](c.getHealth())
    check(e.getMessage.contains("Bad Gateway"), e.getMessage)
    eq(e.requestId, Some("edge-9"))
  }

  test("14 sends the key, keyless sends none, the key is never printable") {
    reset(route("GET", "/usage", resp(200, Map("plan" -> "free"))))
    c.getUsage()
    new TempMailClient(None, Mock + "/v1").getUsage()
    val r = requests()
    eq(headers(r(0)).get("x-api-key"), Some(Key))
    eq(headers(r(1)).get("x-api-key"), None)
    check(headers(r(0))("user-agent").asInstanceOf[String].startsWith("best-tempmail-scala/"), "user agent")
    check(!c.toString.contains(Key), "key leaked: " + c)
  }

  test("16 a short 429 during a wait pauses and keeps waiting; a long one throws") {
    reset(
      route("GET", "/wait",
        resp(429, Map("error" -> "Too many concurrent wait requests."), headers = Map("Retry-After" -> "1")),
        resp(200, Map("message" -> summary))),
      route("GET", "/messages", listing()))
    var t = System.nanoTime()
    eq(c.waitForMessage(Addr, 10.seconds).id, "m1")
    check(ms(t) >= 900, "did not pause")
    eq(waits(), 2, "/wait calls")
    reset(
      route("GET", "/wait", resp(429, Map("error" -> "Daily limit reached."), headers = Map("Retry-After" -> "3600"))),
      route("GET", "/messages", listing()))
    t = System.nanoTime()
    val e = throws[ApiException](c.waitForMessage(Addr, 10.seconds))
    eq(e.status, 429)
    check(ms(t) < 2000, "should not have waited")
  }

  test("15 verifies webhook signatures") {
    val body = "{\"event\":\"message.received\",\"timestamp\":1766829600,\"address\":\"a@b.site\",\"message\":{\"id\":\"m1\",\"subject\":\"Hi\"}}"
    val sig = "v1,EQb7/NtzC0YwoxYyuSJqowVb4/YJYDvErWCVykNThJM="
    val ev = Webhooks.verify("whsec_test", "1766829600", sig, body, 0L)
    eq(ev("message").asInstanceOf[Map[String, Any]]("subject"), "Hi")
    Webhooks.verify("whsec_test", "1766829600", sig.substring(3), body.getBytes("UTF-8"), 0L)
    throws[InvalidSignatureException](Webhooks.verify("whsec_test", "1766829600", sig, body.replace("Hi", "Ho"), 0L))
    throws[InvalidSignatureException](Webhooks.verify("whsec_test", "1766829600", sig, body))
    throws[InvalidSignatureException](Webhooks.verify("other", "1766829600", sig, body, 0L))
  }

  def main(args: Array[String]): Unit = {
    var failed = 0
    tests.foreach { case (name, body) =>
      try {
        body()
        println("PASS  " + name)
      } catch {
        case e: Throwable =>
          failed += 1
          println("FAIL  " + name + ": " + e)
      }
    }
    println(if (failed == 0) "\n" + tests.size + " passed" else "\n" + failed + " of " + tests.size + " FAILED")
    sys.exit(if (failed == 0) 0 else 1)
  }
}
