package smoke

import software.amazon.awssdk.auth.credentials.{AwsBasicCredentials, StaticCredentialsProvider}
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder
import software.amazon.awssdk.http.urlconnection.{ProxyConfiguration, UrlConnectionHttpClient}
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.cloudformation.CloudFormationClient
import software.amazon.awssdk.services.cloudformation.model.{Parameter, StackStatus}
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.{AttributeValue, TableStatus}

import java.net.URI
import java.nio.file.{Files, Path}
import java.time.{Duration => JavaDuration}
import scala.concurrent.duration._
import scala.util.Using

private[smoke] object PlatformTables {
  val stage = "CODE"
  private val stack = "path-manager-smoke"
  private val endpoint = URI.create("http://127.0.0.1:10005")

  def provision(source: Path, within: FiniteDuration => FiniteDuration): Unit = {
    val template = Using.resource(Files.newBufferedReader(source))(SliceTemplate.apply)
    Using.Manager { use =>
      val http = use(
        UrlConnectionHttpClient
          .builder()
          .connectionTimeout(JavaDuration.ofSeconds(2))
          .socketTimeout(JavaDuration.ofSeconds(25))
          .proxyConfiguration(
            ProxyConfiguration
              .builder()
              .useSystemPropertyValues(false)
              .useEnvironmentVariablesValues(false)
              .build()
          )
          .build()
      )
      val cloudFormation = use(local(CloudFormationClient.builder()).httpClient(http).build())
      val dynamo = use(local(DynamoDbClient.builder()).httpClient(http).build())

      val stackId = cloudFormation
        .createStack(
          _.stackName(stack)
            .templateBody(template)
            .parameters(Parameter.builder().parameterKey("Stage").parameterValue(stage).build())
            .overrideConfiguration(requestTimeout(within(30.seconds)))
        )
        .stackId()
      require(Option(stackId).exists(_.nonEmpty), s"$stack: CreateStack returned no stack ID")
      awaitStack(cloudFormation, stackId, within)

      val paths = s"$stage-pathManager-paths"
      val sequence = s"$stage-pathManager-sequence"
      Seq(paths, sequence).foreach { name =>
        val table = dynamo
          .describeTable(_.tableName(name).overrideConfiguration(requestTimeout(within(30.seconds))))
          .table()
        require(
          table.tableStatus() == TableStatus.ACTIVE,
          s"$name is not ACTIVE: ${table.tableStatusAsString()}"
        )
      }
      dynamo.putItem(
        _.tableName(sequence)
          .item(
            java.util.Map.of(
              "sequenceName",
              AttributeValue.fromS("ids"),
              "value",
              AttributeValue.fromN(Registration.platformSeed.toString)
            )
          )
          .conditionExpression("attribute_not_exists(#key)")
          .expressionAttributeNames(java.util.Map.of("#key", "sequenceName"))
          .overrideConfiguration(requestTimeout(within(30.seconds)))
      )
      println(s"CloudFormation created $paths and $sequence; seeded ids at ${Registration.platformSeed}")
    }.get
  }

  private def awaitStack(
      client: CloudFormationClient,
      stackId: String,
      within: FiniteDuration => FiniteDuration
  ): Unit = {
    val deadline = within(60.seconds).fromNow
    while (deadline.hasTimeLeft()) {
      val matches = client
        .describeStacks(_.stackName(stackId).overrideConfiguration(requestTimeout(within(30.seconds))))
        .stacks()
      require(matches.size() == 1 && matches.get(0).stackId() == stackId, s"Expected stack $stackId")
      val result = matches.get(0)
      result.stackStatus() match {
        case StackStatus.CREATE_COMPLETE    => return
        case StackStatus.CREATE_IN_PROGRESS => Thread.sleep(deadline.timeLeft.min(500.millis).toMillis.max(0))
        case _ => sys.error(s"$stack: ${result.stackStatusAsString()} ${result.stackStatusReason()}")
      }
    }
    sys.error(s"$stack did not reach CREATE_COMPLETE within 60 seconds")
  }

  private def requestTimeout(timeout: FiniteDuration): AwsRequestOverrideConfiguration =
    AwsRequestOverrideConfiguration.builder().apiCallTimeout(JavaDuration.ofNanos(timeout.toNanos)).build()

  private def local[B <: AwsClientBuilder[B, C], C](builder: AwsClientBuilder[B, C]): B =
    builder
      .endpointOverride(endpoint)
      .region(Region.EU_WEST_1)
      .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")))
      .overrideConfiguration(_.retryStrategy(_.maxAttempts(1)))
}
