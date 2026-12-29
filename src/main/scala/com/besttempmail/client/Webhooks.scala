package com.besttempmail.client

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Webhook signature checks. */
object Webhooks {
  val SignatureHeader = "X-BTM-Signature"
  val TimestampHeader = "X-BTM-Timestamp"

  /**
   * Verifies a webhook delivery and returns the decoded event. body MUST be
   * the raw body exactly as received. toleranceSeconds 0 skips the replay
   * check (tests only); the default is 300 seconds.
   */
  def verify(secret: String, timestamp: String, signature: String, body: Array[Byte], toleranceSeconds: Long): Map[String, Any] = {
    require(secret != null && secret.nonEmpty, "a signing secret is required")
    if (timestamp == null || timestamp.isEmpty || signature == null || signature.isEmpty)
      throw new InvalidSignatureException("best-tempmail: missing timestamp or signature")
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"))
    mac.update((timestamp + ".").getBytes(UTF_8))
    val expected = Base64.getEncoder.encodeToString(mac.doFinal(body))
    val comma = signature.indexOf(',')
    val provided = (if (comma >= 0) signature.substring(comma + 1) else signature).trim
    // Constant time: MessageDigest.isEqual does not stop at the first difference.
    if (!MessageDigest.isEqual(expected.getBytes(UTF_8), provided.getBytes(UTF_8)))
      throw new InvalidSignatureException("best-tempmail: webhook signature does not match")
    if (toleranceSeconds > 0) {
      val t =
        try timestamp.trim.toLong
        catch { case _: NumberFormatException => throw new InvalidSignatureException("best-tempmail: timestamp is not a unix time") }
      if (math.abs(System.currentTimeMillis() / 1000 - t) > toleranceSeconds)
        throw new InvalidSignatureException("best-tempmail: timestamp outside the tolerance")
    }
    try Json.parse(new String(body, UTF_8)).asInstanceOf[Map[String, Any]]
    catch { case _: Exception => throw new InvalidSignatureException("best-tempmail: body is not JSON") }
  }

  def verify(secret: String, timestamp: String, signature: String, body: Array[Byte]): Map[String, Any] =
    verify(secret, timestamp, signature, body, 300L)

  def verify(secret: String, timestamp: String, signature: String, body: String, toleranceSeconds: Long): Map[String, Any] =
    verify(secret, timestamp, signature, body.getBytes(UTF_8), toleranceSeconds)

  def verify(secret: String, timestamp: String, signature: String, body: String): Map[String, Any] =
    verify(secret, timestamp, signature, body.getBytes(UTF_8), 300L)
}
