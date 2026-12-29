package com.besttempmail.client

import scala.collection.mutable

/**
 * A small JSON reader and writer, so the library needs nothing outside the JDK
 * and the Scala standard library. Objects become Map[String, Any], arrays
 * Vector[Any], numbers Long or Double, JSON null becomes null.
 */
object Json {
  def parse(text: String): Any = {
    val p = new Parser(text)
    p.ws()
    val v = p.value()
    p.ws()
    if (p.i != text.length) throw new IllegalArgumentException("trailing characters at " + p.i)
    v
  }

  def write(value: Any): String = {
    val sb = new StringBuilder
    emit(value, sb)
    sb.toString
  }

  private def emit(v: Any, sb: StringBuilder): Unit = v match {
    case null                                 => sb.append("null")
    case s: String                            => quote(s, sb)
    case b: Boolean                           => sb.append(b)
    case n: Int                               => sb.append(n)
    case n: Long                              => sb.append(n)
    case d: Double if d == math.floor(d) && !d.isInfinite && math.abs(d) < 1e15 => sb.append(d.toLong)
    case d: Double                            => sb.append(d)
    case None                                 => sb.append("null")
    case Some(x)                              => emit(x, sb)
    case m: scala.collection.Map[_, _] =>
      sb.append('{')
      var first = true
      m.foreach { case (k, x) =>
        if (!first) sb.append(',')
        first = false
        quote(k.toString, sb)
        sb.append(':')
        emit(x, sb)
      }
      sb.append('}')
    case xs: Iterable[_] =>
      sb.append('[')
      var first = true
      xs.foreach { x =>
        if (!first) sb.append(',')
        first = false
        emit(x, sb)
      }
      sb.append(']')
    case other => quote(other.toString, sb)
  }

  private def quote(s: String, sb: StringBuilder): Unit = {
    sb.append('"')
    s.foreach {
      case '"'           => sb.append("\\\"")
      case '\\'          => sb.append("\\\\")
      case '\n'          => sb.append("\\n")
      case '\r'          => sb.append("\\r")
      case '\t'          => sb.append("\\t")
      case c if c < ' ' => sb.append("\\u%04x".format(c.toInt))
      case c             => sb.append(c)
    }
    sb.append('"')
  }

  private final class Parser(s: String) {
    var i = 0

    def ws(): Unit =
      while (i < s.length && (s.charAt(i) == ' ' || s.charAt(i) == '\n' || s.charAt(i) == '\r' || s.charAt(i) == '\t')) i += 1

    def fail(what: String): Nothing = throw new IllegalArgumentException(what + " at " + i)

    def value(): Any = {
      if (i >= s.length) fail("unexpected end")
      s.charAt(i) match {
        case '{' => obj()
        case '[' => arr()
        case '"' => str()
        case 't' => word("true", true)
        case 'f' => word("false", false)
        case 'n' => word("null", null)
        case _   => num()
      }
    }

    def word(w: String, v: Any): Any = {
      if (!s.startsWith(w, i)) fail("bad literal")
      i += w.length
      v
    }

    def obj(): Map[String, Any] = {
      val m = mutable.LinkedHashMap[String, Any]()
      i += 1
      ws()
      if (i < s.length && s.charAt(i) == '}') { i += 1; return m.toMap }
      var done = false
      while (!done) {
        ws()
        if (i >= s.length || s.charAt(i) != '"') fail("expected a key")
        val k = str()
        ws()
        if (i >= s.length || s.charAt(i) != ':') fail("expected :")
        i += 1
        ws()
        m(k) = value()
        ws()
        if (i >= s.length) fail("unexpected end")
        s.charAt(i) match {
          case ',' => i += 1
          case '}' => i += 1; done = true
          case _   => fail("expected , or }")
        }
      }
      m.toMap
    }

    def arr(): Vector[Any] = {
      val b = Vector.newBuilder[Any]
      i += 1
      ws()
      if (i < s.length && s.charAt(i) == ']') { i += 1; return b.result() }
      var done = false
      while (!done) {
        ws()
        b += value()
        ws()
        if (i >= s.length) fail("unexpected end")
        s.charAt(i) match {
          case ',' => i += 1
          case ']' => i += 1; done = true
          case _   => fail("expected , or ]")
        }
      }
      b.result()
    }

    def str(): String = {
      val sb = new StringBuilder
      i += 1
      while (true) {
        if (i >= s.length) fail("unterminated string")
        val c = s.charAt(i)
        i += 1
        c match {
          case '"' => return sb.toString
          case '\\' =>
            if (i >= s.length) fail("bad escape")
            val e = s.charAt(i)
            i += 1
            e match {
              case '"'  => sb.append('"')
              case '\\' => sb.append('\\')
              case '/'  => sb.append('/')
              case 'b'  => sb.append('\b')
              case 'f'  => sb.append('\f')
              case 'n'  => sb.append('\n')
              case 'r'  => sb.append('\r')
              case 't'  => sb.append('\t')
              case 'u' =>
                if (i + 4 > s.length) fail("bad unicode escape")
                sb.append(Integer.parseInt(s.substring(i, i + 4), 16).toChar)
                i += 4
              case _ => fail("bad escape")
            }
          case other => sb.append(other)
        }
      }
      sb.toString
    }

    def num(): Any = {
      val start = i
      if (i < s.length && s.charAt(i) == '-') i += 1
      var frac = false
      var go = true
      while (go && i < s.length) {
        val c = s.charAt(i)
        if (c >= '0' && c <= '9') i += 1
        else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') { frac = true; i += 1 }
        else go = false
      }
      val t = s.substring(start, i)
      if (t.isEmpty || t == "-") fail("bad number")
      // Kept as separate returns: an if/else of Long and Double would widen the Long.
      if (!frac) {
        try { return java.lang.Long.valueOf(t) }
        catch { case _: NumberFormatException => () }
      }
      try { java.lang.Double.valueOf(t) }
      catch { case _: NumberFormatException => fail("bad number") }
    }
  }
}
