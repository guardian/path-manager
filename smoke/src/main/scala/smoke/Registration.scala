package smoke

import com.fasterxml.jackson.databind.{DeserializationFeature, ObjectMapper}

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import scala.jdk.CollectionConverters._

private[smoke] case class Response(
    status: Int,
    contentType: String,
    body: String
) {
  def expectStatus(expected: Int): Unit =
    if (status != expected)
      sys.error(s"Expected HTTP $expected, got $status")

  def expectBody(expected: String): Unit =
    if (body != expected)
      sys.error(s"Expected response body: $expected")
}

private[smoke] object Registration {
  val platformSeed = 3000000L
  val identifier = platformSeed + 1
  val shortPath = "p/5hb64"
  val path = "smoke/registered-path"
  val system = "release-smoke"
  val pathLookup = s"/paths?path=${encode(path)}"
  val idLookup = s"/paths/$identifier"

  private val argoType = "application/vnd.argo+json"
  private val json = new ObjectMapper()
    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)

  def form(origin: String): String =
    s"path=${encode(path)}&system=${encode(origin)}"

  // A partial result may omit a whole group while the index catches up.
  // Any returned record still has to match the independent fixture.
  def recordsComplete(response: Response, byId: Boolean): Boolean = {
    response.expectStatus(200)
    if (response.contentType.takeWhile(_ != ';').trim != argoType)
      sys.error(s"Expected content type $argoType, got ${response.contentType}")

    val expectedPaths =
      if (byId) Map("canonical" -> path, "short" -> shortPath)
      else Map("canonical" -> path)
    val data = json.readTree(response.body).path("data")
    if (!data.isObject || data.isEmpty)
      sys.error("Expected non-empty Argo data")
    val groups = data.properties().asScala.toList
    groups.foreach { group =>
      val kind = group.getKey
      val expectedPath =
        expectedPaths.getOrElse(
          kind,
          sys.error(s"Unexpected record group: $kind")
        )
      val records = group.getValue
      if (!records.isArray || records.size() != 1)
        sys.error(s"Expected exactly one $kind record")
      val record = records.get(0)
      val id = record.path("identifier")
      if (
        record.path("type").textValue() != kind ||
        record.path("path").textValue() != expectedPath ||
        record.path("system").textValue() != system ||
        !id.isIntegralNumber || !id.canConvertToLong || id
          .longValue() != identifier
      )
        sys.error(
          s"Expected $kind path $expectedPath with ID $identifier and system $system"
        )
    }
    groups.size == expectedPaths.size
  }

  def expectRecords(response: Response, byId: Boolean): Unit =
    if (!recordsComplete(response, byId))
      sys.error(s"Expected complete records for ID $identifier")

  private def encode(value: String): String = URLEncoder.encode(value, UTF_8)
}
