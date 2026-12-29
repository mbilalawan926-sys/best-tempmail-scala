package com.besttempmail.client

// Checks this library against the real API. Needs BTM_API_KEY. Exits 1 on any failure.
//   sbt "Test/runMain com.besttempmail.client.LiveCheck"

import scala.concurrent.duration._

object LiveCheck {
  private var fails = 0

  private def live(name: String)(block: => Option[String]): Unit =
    try {
      val d = block
      println("PASS  " + name + d.map(x => "  (" + x + ")").getOrElse(""))
    } catch {
      case e: Throwable =>
        fails += 1
        println("FAIL  " + name + ": " + e)
    }

  private def timesOut(block: => Any): Unit = {
    val timedOut =
      try { block; false }
      catch { case _: NoMessageException => true }
    if (!timedOut) throw new IllegalStateException("no timeout")
  }

  def main(args: Array[String]): Unit = {
    val key = sys.env.getOrElse("BTM_API_KEY", "")
    if (key.isEmpty) {
      System.err.println("BTM_API_KEY is not set; refusing to run a live check that would test nothing.")
      sys.exit(1)
    }
    val c = new TempMailClient(Some(key))
    live("usage")(Some("plan " + c.getUsage().getOrElse("plan", "?")))
    live("key not printable") { if (c.toString.contains(key)) throw new IllegalStateException("leaked"); None }
    val addr = c.createInbox().address
    live("create inbox")(Some(addr))
    live("domains") { if (c.getDomains().isEmpty) throw new IllegalStateException("empty"); None }
    live("every filter accepted") {
      c.listMessages(addr, Filters(from = Some("a"), to = Some("+x"), hasCode = Some(true)), limit = Some(5), order = Some("oldest"))
      None
    }
    live("filtered wait times out") { timesOut(c.waitForMessage(addr, 3.seconds, Filters(subject = Some("never")))); None }
    live("unfiltered wait honours 60s") {
      val t = System.nanoTime()
      timesOut(c.waitForMessage(addr, 60.seconds))
      val s = (System.nanoTime() - t) / 1e9
      if (s < 59) throw new IllegalStateException("gave up early")
      Some("waited " + s.toInt + "s")
    }
    live("delete") { c.deleteInbox(addr); None }
    live("delete again") { c.deleteInbox(addr); None }
    println(if (fails > 0) "\n" + fails + " FAILED" else "\nALL PASSED")
    sys.exit(if (fails > 0) 1 else 0)
  }
}
