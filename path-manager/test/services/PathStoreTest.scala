package services

import model.PathRecord
import org.scalatest.matchers.should.Matchers._
import org.scalatestplus.play._
import org.scalatest.BeforeAndAfterEach

import java.util.UUID
import scala.concurrent.duration._
import scala.concurrent.{Await, Future, blocking}

class PathStoreTest extends PlaySpec with BeforeAndAfterEach {

  val CANONICAL = "canonical"
  val ALIAS = "alias"

  val system = "test"
  val firstPath = "test/first/path"

  override protected def beforeEach(): Unit = {
    super.beforeEach()
    // delete any existing instance of firstPath
    PathStore.getPathDetails(firstPath).map(_.identifier).foreach(PathStore.deleteRecord)
  }

  "Path Store" must {

    "support creating a new path entry" in {

      PathStore.registerNew(firstPath, system) shouldBe Symbol("right")

      PathStore.getPathDetails(firstPath).fold(
        fail("newly created path not there after supposedly successful creation")
      )(
        _.path shouldBe firstPath
      )

    }

    "leave both existing mappings intact when an allocated ID is already registered" in {
      val id = IdentifierSequence.getCurrentId + 1
      val existing = PathRecord(firstPath, id, CANONICAL, system)
      PathStore.registerCanonical(existing) shouldBe Symbol("right")
      val shortPath = ShortUrlEncoder.generateShortUrlPath(id)
      val short = PathRecord(shortPath, id, "short", system)
      val rejectedPath = s"test/collision/${UUID.randomUUID()}"

      PathStore.registerNew(rejectedPath, "other-system") shouldBe Left("generated short path already in use")

      PathStore.getPathDetails(firstPath) shouldBe Some(existing)
      PathStore.getPathDetails(shortPath) shouldBe Some(short)
      PathStore.getPathDetails(rejectedPath) shouldBe None
      PathStore.getPathsById(id) shouldBe Map(CANONICAL -> List(existing), "short" -> List(short))
    }

    "leave no short path behind when the canonical path is already registered" in {
      PathStore.registerNew(firstPath, system) shouldBe Symbol("right")
      val existing = PathStore.getPathDetails(firstPath)
      val nextShortPath = ShortUrlEncoder.generateShortUrlPath(IdentifierSequence.getCurrentId + 1)

      PathStore.registerNew(firstPath, "other-system") shouldBe Left("path already in use")

      PathStore.getPathDetails(firstPath) shouldBe existing
      PathStore.getPathDetails(nextShortPath) shouldBe None
    }

    "register distinct IDs and complete mappings under concurrent allocation" in {
      import scala.concurrent.ExecutionContext.Implicits.global

      val prefix = s"test/concurrent/${UUID.randomUUID()}"
      val registrations = (1 to 8).map { number =>
        Future(blocking(PathStore.registerNew(s"$prefix/$number", system)))
      }
      val records = Await.result(Future.sequence(registrations), 30.seconds).map {
        _.fold(error => fail(error), identity)
      }
      val ids = records.map(_("canonical").head.identifier)
      ids.distinct should have size registrations.size
      records.foreach { byType =>
        val canonical = byType("canonical").head
        val short = byType("short").head
        short.path shouldBe ShortUrlEncoder.generateShortUrlPath(canonical.identifier)
        short.identifier shouldBe canonical.identifier
        PathStore.getPathDetails(canonical.path) shouldBe Some(canonical)
        PathStore.getPathDetails(short.path) shouldBe Some(short)
      }
    }

    "support updating an existing path entry with a new canonical path" in {

      PathStore.registerNew(firstPath, system) shouldBe Symbol("right")

      val newPath = "test/new/path"
      PathStore.getPathDetails(newPath).map(_.identifier).foreach(PathStore.deleteRecord)

      val someReservedPath = "test/reserved/path"
      PathStore.getPathDetails(someReservedPath).map(_.identifier).foreach(PathStore.deleteRecord)
      PathStore.registerNew(someReservedPath, system) // to simulate existing

      PathStore.getPathDetails(firstPath).map(_.identifier).fold(

        fail("first path wasn't actually created so can't test 'PathStore.updateCanonical'")

      )(id => {

        PathStore.updateCanonical(someReservedPath, id) shouldBe Left("path already in use")

        PathStore.updateCanonical(newPath, id) shouldBe Symbol("right")

        PathStore.getPathDetails(firstPath) shouldBe None

        PathStore.getPathDetails(newPath) shouldBe Some(PathRecord(newPath, id, CANONICAL, system))

      })

    }

    "support adding an alias to an existing path" in {

      PathStore.registerNew(firstPath, system) shouldBe Symbol("right")

      val newPath = "test/new/path"
      PathStore.getPathDetails(newPath).map(_.identifier).foreach(PathStore.deleteRecord)

      PathStore.getPathDetails(firstPath).map(_.identifier).fold(

        fail("first path wasn't actually created so can't test 'PathStore.registerAlias'")

      )(id => {

        PathStore.registerAlias(PathRecord(newPath, id, ALIAS, system))

        val paths = PathStore.getPathsById(id)

        paths.get(ALIAS).flatMap(_.headOption) shouldBe Some(PathRecord(newPath, id, ALIAS, system))

        paths.get(CANONICAL).flatMap(_.headOption) shouldBe Some(PathRecord(firstPath, id, CANONICAL, system))

      })

    }


    "support updating an existing path entry with a new canonical path and adding an alias" in {

      PathStore.registerNew(firstPath, system) shouldBe Symbol("right")

      val newPath = "test/new/path"
      PathStore.getPathDetails(newPath).map(_.identifier).foreach(PathStore.deleteRecord)

      val someReservedPath = "test/reserved/path"
      PathStore.getPathDetails(someReservedPath).map(_.identifier).foreach(PathStore.deleteRecord)
      PathStore.registerNew(someReservedPath, system) // to simulate existing

      PathStore.getPathDetails(firstPath).map(_.identifier).fold(

        fail("first path wasn't actually created so can't test 'PathStore.updateCanonicalWithAlias'")

      )(id => {

        PathStore.updateCanonicalWithAlias(someReservedPath, id) shouldBe Left("path already in use")

        PathStore.updateCanonicalWithAlias(newPath, id) shouldBe Symbol("right")

        PathStore.getPathDetails(firstPath).fold(

          fail("first path couldn't be found after re-looking it up")

        ) { pathRecord =>

          pathRecord.path shouldBe firstPath
          pathRecord.identifier shouldBe id
          pathRecord.`type` shouldBe ALIAS
          pathRecord.system shouldBe system
          withClue("alias records should have a ceasedToBeCanonicalAt"){ pathRecord.ceasedToBeCanonicalAt.isDefined shouldBe true }

        }

        PathStore.getPathDetails(newPath) shouldBe Some(PathRecord(newPath, id, CANONICAL, system))


      })

    }


    "support deleting all path entries" in {

      val pathsForDeletion = PathStore.registerNew(firstPath, system).fold(errorMessage => {
        fail(s"PathStore.registerNew resulted in a Left($errorMessage)")
        List()
      }, _.values.flatten)

      pathsForDeletion.size shouldBe 2 // one canonical and one short

      pathsForDeletion.map(_.path).map(PathStore.getPathDetails).foreach {
        _ should not be None
      }

      PathStore.getPathDetails(firstPath).map(_.identifier).fold(

        fail("newly created path not there after supposedly successful creation")

      ){id =>

        PathStore.deleteRecord(id)

        pathsForDeletion.map(_.path).map(PathStore.getPathDetails).foreach(
          _ shouldBe None
        )

      }

    }

  }

}
