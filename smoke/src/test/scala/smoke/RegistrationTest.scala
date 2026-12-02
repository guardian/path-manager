package smoke

import com.fasterxml.jackson.core.JacksonException
import org.scalatest.funsuite.AnyFunSuite

class RegistrationTest extends AnyFunSuite {
  private val registration = Registration
  private val canonical =
    """{"type":"canonical","path":"smoke/registered-path","system":"release-smoke","identifier":3000001}"""
  private val short =
    """{"type":"short","path":"p/5hb64","system":"release-smoke","identifier":3000001}"""
  private val complete =
    s"""{"data":{"short":[$short],"canonical":[$canonical]}}"""
  private val canonicalOnly = s"""{"data":{"canonical":[$canonical]}}"""

  private def argo(body: String) =
    Response(200, "application/vnd.argo+json", body)

  test(
    "recognizes canonical path and complete ID lookups regardless of group order"
  ) {
    registration.expectRecords(argo(canonicalOnly), byId = false)
    registration.expectRecords(argo(complete), byId = true)
  }

  test(
    "recognizes a correct partial index result without accepting it as complete"
  ) {
    assert(!registration.recordsComplete(argo(canonicalOnly), byId = true))
    intercept[RuntimeException](
      registration.expectRecords(argo(canonicalOnly), byId = true)
    )
  }

  test(
    "rejects missing or extra records, wrong fields and identifiers encoded as strings"
  ) {
    val invalid = List(
      """{"data":{}}""",
      s"""{"data":{"canonical":[$canonical,$canonical],"short":[$short]}}""",
      s"""{"data":{"canonical":[$canonical],"alias":[$short]}}""",
      complete.replace("3000001", "\"3000001\""),
      complete.replace("release-smoke", "wrong-system"),
      complete.replace("p/5hb64", "p/wrong")
    )
    invalid.foreach { body =>
      intercept[RuntimeException](
        registration.recordsComplete(argo(body), byId = true)
      )
    }
    intercept[RuntimeException](
      registration.expectRecords(argo(complete), byId = false)
    )
  }

  test("rejects malformed JSON and multiple JSON documents") {
    intercept[JacksonException](
      registration.recordsComplete(argo("""{"data":"""), byId = true)
    )
    intercept[JacksonException](
      registration.recordsComplete(argo(s"$complete $complete"), byId = true)
    )
  }

  test("checks the HTTP status and Argo content type") {
    intercept[RuntimeException](
      registration.expectRecords(argo(complete).copy(status = 500), byId = true)
    )
    intercept[RuntimeException](
      registration.expectRecords(
        argo(complete).copy(contentType = "application/json"),
        byId = true
      )
    )
  }
}
