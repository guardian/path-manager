package smoke

import java.io.IOException
import java.net.{
  ConnectException,
  InetSocketAddress,
  Proxy,
  ProxySelector,
  Socket,
  SocketTimeoutException,
  URI
}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.net.http.HttpRequest.BodyPublishers
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.time.{Duration => JavaDuration}
import java.util.concurrent.{ExecutionException, TimeUnit, TimeoutException}
import scala.concurrent.duration._
import scala.jdk.CollectionConverters._
import scala.util.{Try, Using}
import scala.util.control.NonFatal

object Smoke {
  def main(args: Array[String]): Unit = args match {
    case Array(candidate, scratch, template) =>
      require(
        Runtime.version().feature() == 21,
        "The packaged smoke needs Java 21"
      )
      System.setProperty("jdk.httpclient.disableRetryConnect", "true")
      new Smoke(
        Path.of(candidate).toAbsolutePath,
        Path.of(scratch).toAbsolutePath,
        Path.of(template).toAbsolutePath
      ).run()
    case _ =>
      sys.error("Usage: smoke.Smoke PACKAGE.deb SCRATCH_DIRECTORY PLATFORM_TEMPLATE")
  }
}

private final class Smoke(candidate: Path, scratch: Path, template: Path) {
  import Registration._

  private val started = System.nanoTime()
  // Leave time for diagnostics and shutdown before run.sh's five-minute timeout.
  private val overallTimeout = 4.minutes
  private val deadline = overallTimeout.fromNow
  private val release = scratch.resolve("package/usr/share/path-manager")
  private val appLog = scratch.resolve("launcher.log")
  private val logDirectory = Path.of("/var/log/path-manager")
  private val appUrl = "http://127.0.0.1:10000"
  private var phase = "package setup"
  private var lastResponse: Option[Response] = None
  @volatile private var app: Option[Process] = None

  def run(): Unit = {
    val stopOnShutdown = new Thread(() => app.foreach(stop))
    Runtime.getRuntime.addShutdownHook(stopOnShutdown)
    try {
      setupPackage()
      awaitBackend()
      phase = "CloudFormation tables and sequence seed"
      PlatformTables.provision(template, within)
      Using.resource(
        HttpClient
          .newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(JavaDuration.ofSeconds(2))
          .proxy(ProxySelector.of(null))
          .build()
      ) { http =>
        exercise(http)
      }
      within(overallTimeout)
      println(
        s"Packaged smoke passed in ${elapsed}s: $path and $shortPath registered as $identifier; duplicate rejected."
      )
    } catch {
      case NonFatal(error) =>
        reportFailure(error)
        throw error
    } finally {
      app.foreach(stop)
      Runtime.getRuntime.removeShutdownHook(stopOnShutdown)
    }
  }

  private def setupPackage(): Unit = {
    if (Files.exists(Path.of("/etc/gu/path-manager.private.conf")))
      sys.error("Expected the deployment-only Play config to be absent")
    val extract = new ProcessBuilder(
      "dpkg-deb",
      "-x",
      candidate.toString,
      scratch.resolve("package").toString
    )
      .inheritIO()
      .start()
    try {
      if (!extract.waitFor(within(30.seconds).toNanos, TimeUnit.NANOSECONDS))
        sys.error("dpkg-deb did not finish within 30 seconds")
      if (extract.exitValue() != 0)
        sys.error(s"dpkg-deb exited with status ${extract.exitValue()}")
    } finally {
      if (extract.isAlive) extract.destroyForcibly()
    }
    if (!Files.isExecutable(release.resolve("bin/path-manager")))
      sys.error(s"Expected an executable packaged launcher in $release/bin")
  }

  private def awaitBackend(): Unit = {
    phase = "MiniStack readiness"
    val interfaces =
      Files.readAllLines(Path.of("/proc/net/dev")).asScala.drop(2)
    if (interfaces.map(_.takeWhile(_ != ':').trim).toList != List("lo"))
      sys.error("Expected an isolated network namespace with only loopback")
    val address = new InetSocketAddress("127.0.0.1", 10005)
    await(60.seconds) { remaining =>
      retryConnection {
        Using.resource(new Socket(Proxy.NO_PROXY)) { socket =>
          socket.connect(address, remaining.min(1.second).toMillis.toInt.max(1))
        }
        true
      }
    }
  }

  private def exercise(http: HttpClient): Unit = {
    phase = "Play readiness"
    launch()
    await(60.seconds) { remaining =>
      retryConnection {
        val health =
          request(http, "/management/healthcheck", remaining.min(2.seconds))
        health.expectStatus(200)
        health.expectBody("OK")
        true
      }
    }

    phase = "absent path"
    request(http, pathLookup, 30.seconds).expectStatus(404)

    phase = "registration"
    expectRecords(
      request(http, "/paths", 10.seconds, Some(form(system))),
      byId = true
    )

    phase = "duplicate rejection"
    val duplicate =
      request(http, "/paths", 10.seconds, Some(form(s"$system-conflict")))
    duplicate.expectStatus(400)
    duplicate.expectBody("path already in use")

    phase = "readback by ID after duplicate"
    await(10.seconds) { remaining =>
      val response = request(http, idLookup, remaining)
      response.status != 404 && recordsComplete(response, byId = true)
    }

    phase = "readback by path after duplicate"
    expectRecords(request(http, pathLookup, 5.seconds), byId = false)
  }

  private def launch(): Unit = {
    val home = Files.createDirectory(scratch.resolve("home"))
    val logs = release.resolve("logs")
    // The Debian package can make this a symlink to the writable log mount.
    if (!Files.isDirectory(logs)) Files.createDirectory(logs)
    val launcher = release.resolve("bin/path-manager")
    println(
      s"Launching $launcher on $appUrl (synthetic Play secret; IMDS disabled)"
    )
    val arguments = Seq(
      launcher.toString,
      "-Dhttp.address=127.0.0.1",
      "-Dhttp.port=10000",
      "-Dplay.http.secret.key=local-packaged-smoke-placeholder-not-for-deployment",
      s"-Dpath-manager.local.existing-stage=${PlatformTables.stage}"
    )
    val builder = new ProcessBuilder(arguments.asJava)
      .directory(release.toFile)
      .redirectErrorStream(true)
      .redirectOutput(appLog.toFile)
    builder.environment().clear()
    builder.environment().put("HOME", home.toString)
    builder.environment().put("PATH", System.getenv("PATH"))
    builder.environment().put("JAVA_HOME", System.getProperty("java.home"))
    builder.environment().put("AWS_EC2_METADATA_DISABLED", "true")
    app = Some(builder.start())
  }

  private def expectAppAlive(): Unit = app.foreach { process =>
    if (!process.isAlive)
      sys.error(
        s"Packaged Play launcher exited with status ${process.exitValue()}"
      )
  }

  private def request(
      http: HttpClient,
      route: String,
      timeout: FiniteDuration,
      form: Option[String] = None
  ): Response = {
    expectAppAlive()
    lastResponse = None
    val builder = HttpRequest.newBuilder(URI.create(s"$appUrl$route"))
    form.foreach(body =>
      builder
        .header("Content-Type", "application/x-www-form-urlencoded")
        .POST(BodyPublishers.ofString(body))
    )
    val requestTimeout = within(timeout)
    val pending =
      http.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString(UTF_8))
    val received =
      try pending.get(requestTimeout.toNanos, TimeUnit.NANOSECONDS)
      catch {
        case error: ExecutionException => throw error.getCause
        case timeout: TimeoutException =>
          pending.cancel(true)
          throw new IOException(s"Timed out waiting for $route", timeout)
      }
    val response = Response(
      received.statusCode(),
      received.headers().firstValue("Content-Type").orElse(""),
      received.body()
    )
    lastResponse = Some(response)
    expectAppAlive()
    response
  }

  private def await(
      timeout: FiniteDuration
  )(attempt: FiniteDuration => Boolean): Unit = {
    val phaseDeadline = within(timeout).fromNow
    var remaining = phaseDeadline.timeLeft
    while (remaining > Duration.Zero) {
      if (attempt(remaining)) return
      remaining = phaseDeadline.timeLeft
      if (remaining > Duration.Zero)
        Thread.sleep(remaining.min(250.millis).toMillis)
      remaining = phaseDeadline.timeLeft
    }
    sys.error(s"$phase did not complete within $timeout")
  }

  private def within(limit: FiniteDuration): FiniteDuration = {
    val remaining = deadline.timeLeft
    if (remaining <= Duration.Zero) sys.error(s"Exceeded the $overallTimeout smoke deadline")
    remaining.min(limit)
  }

  private def retryConnection(attempt: => Boolean): Boolean =
    try attempt
    catch {
      case NonFatal(error) if Iterator.iterate(error)(_.getCause).takeWhile(_ != null).exists {
            case _: ConnectException | _: SocketTimeoutException | _: TimeoutException => true
            case _                                                                     => false
          } =>
        expectAppAlive()
        false
    }

  private def reportFailure(error: Throwable): Unit = {
    val budget = if (deadline.isOverdue()) s" (overall deadline: $overallTimeout)" else ""
    System.err.println(
      s"Smoke failed in $phase after ${elapsed}s$budget: ${error.getMessage}"
    )
    lastResponse.foreach { response =>
      System.err.println(
        s"Last HTTP status: ${response.status}\n${response.body.take(4096)}"
      )
    }
    val gcLogs = diagnostic {
      Using.resource(Files.newDirectoryStream(logDirectory, "gc.log*"))(
        _.iterator().asScala.toList
      )
    }.getOrElse(Nil)
    (List(appLog, release.resolve("logs/application.log")) ++ gcLogs)
      .filter(Files.isRegularFile(_))
      .foreach { log =>
        diagnostic {
          System.err.println(s"--- $log ---")
          Using.resource(Files.lines(log)) { lines =>
            val tail = lines.iterator().asScala.foldLeft(Vector.empty[String]) { (acc, line) =>
              if (acc.size == 60) acc.tail :+ line else acc :+ line
            }
            tail.foreach(System.err.println)
          }
        }
      }
  }

  private def diagnostic[A](read: => A): Option[A] = Try(read).fold(
    error => {
      System.err.println(s"Diagnostic unavailable: ${error.getMessage}")
      None
    },
    Some(_)
  )

  private def stop(process: Process): Unit = {
    if (process.isAlive) {
      process.destroy()
      if (!process.waitFor(2, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        process.waitFor(2, TimeUnit.SECONDS)
      }
    }
  }

  private def elapsed: Long = (System.nanoTime() - started).nanos.toSeconds
}
