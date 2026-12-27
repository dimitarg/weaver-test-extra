package weaver.pure.structured

import scala.concurrent.duration._

import cats.effect.{IO, Ref, Resource}
import cats.syntax.all._
import weaver.{Expectations, TestName, TestOutcome, TestStatus}

import SuiteComponent._

object StructuredSuiteTest extends Suite {

  private type Events = Ref[IO, Vector[String]]

  override def suite: SuiteComponent[Unit] = testGroup(
    check("runs tests in order, holding each resource only while its component runs") { events =>
      run(example(events)) >> events.get.map { xs =>
        expect.same(
          Vector(
            "acquire outer",
            "outer test",
            "acquire inner of outer",
            "inner test 1",
            "inner test 2",
            "release inner of outer",
            "release outer",
            "standalone test"
          ),
          xs
        )
      }
    },
    check("lists tests without running anything") { events =>
      val names = example(events).testNames.map(_.name)
      events.get.map { xs =>
        expect.same(List("outer test", "inner test 1", "inner test 2", "standalone test"), names) and
          expect(xs.isEmpty)
      }
    },
    check("does not acquire resources of tests which are filtered out") { events =>
      (run(example(events), "-o", "Example.standalone*"), events.get).mapN { (outcomes, xs) =>
        expect.same(List("standalone test"), outcomes.map(_.name)) and
          expect.same(Vector("standalone test"), xs)
      }
    },
    check("acquires only the resources needed by the filtered tests") { events =>
      run(example(events), "--only", "*.outer test") >> events.get.map { xs =>
        expect.same(Vector("acquire outer", "outer test", "release outer"), xs)
      }
    },
    check("runs nothing if no test matches the filter") { events =>
      (run(example(events), "-o", "nope"), events.get).mapN { (outcomes, xs) =>
        expect(outcomes.isEmpty) and expect(xs.isEmpty)
      }
    },
    check("supports filtering by line") { _ =>
      val first: TestName = "first"
      val second: TestName = "second"
      run(testGroup(passing(first), passing(second)), "-o", s"Example.line://${second.location.line}")
        .map(outcomes => expect.same(List("second"), outcomes.map(_.name)))
    },
    check("reports failed expectations, raised errors and thrown errors, and continues run on them") { _ =>
      val component = simple.testGroup(
        simple.pureTest("failed")(failure("no")),
        simple.test("raised")(IO.raiseError(new RuntimeException("raised"))),
        test("thrown")(_ => throw new RuntimeException("thrown")),
        passing("passed")
      )
      run(component).map { outcomes =>
        expect(
          outcomes.map(_.status) ==
            List(TestStatus.Failure, TestStatus.Exception, TestStatus.Exception, TestStatus.Success)
        )
      }
    },
    check("releases resources if a test fails") { events =>
      val component = Provide(
        (_: Unit) => resource(events, "res"),
        Test[String]("failed", _ => IO.raiseError(new RuntimeException("boom")))
      )
      run(component) >> events.get.map(xs => expect.same(Vector("acquire res", "release res"), xs))
    },
    check("skips ignored tests") { _ =>
      val component = testGroup(passing("a".ignore), passing("b"), passing("c".only.ignore))
      run(component).map(outcomes => expect.same(List("b"), outcomes.map(_.name)))
    },
    check("runs just the tests tagged `only`, regardless of filters") { _ =>
      val component = testGroup(passing("a".only), passing("b"), passing("c".only.ignore))
      run(component, "-o", "*.b")
        .map(outcomes => expect.same(List("a"), outcomes.map(_.name)))
    },
    check("fails tests tagged `only` in CI, and runs nothing") { events =>
      val component = testGroup(
        Test[Unit]("a".only, _ => record(events, "a").as(success)),
        Test[Unit]("b", _ => record(events, "b").as(success))
      )
      val ciSuite = mkSuite(component, ci = true)
      (ciSuite.spec(Nil).compile.toList, events.get).mapN { (outcomes, xs) =>
        expect(outcomes.map(x => (x.name, x.status)) == List(("a", TestStatus.Failure))) and
          expect(xs.isEmpty)
      }
    },
    check("does not evaluate the body of a pure test until it is run") { _ =>
      var evaluated = false
      val component = simple.pureTest("pure") {
        evaluated = true
        success
      }
      val evaluatedOnConstruction = evaluated
      run(component).map(_ => expect(!evaluatedOnConstruction) and expect(evaluated))
    },
    check("contramap runs tests against a part of a resource") { events =>
      val lengthTests = testGroup(
        pureTest[Int]("length")(length => expect(length == 3)),
        provideWith((length: Int) => resource(events, s"of length $length"))(
          pureTest[String]("nested")(nested => expect(nested == "of length 3"))
        )
      )
      run(provide(resource(events, "res"))(lengthTests.contramap[String](_.length))).map { outcomes =>
        expect(outcomes.map(_.status) == List(TestStatus.Success, TestStatus.Success))
      }
    },
    check("fails the tests which need a resource that cannot be acquired, and runs the rest") { events =>
      val component = testGroup(
        passing("before"),
        provide(resource(events, "outer"))(
          testGroup(
            test[String]("needs outer")(_ => IO.pure(success)),
            provideWith((_: String) => resource(events, "partial") >> failingResource)(
              testGroup(
                test[String]("needs failing 1")(_ => record(events, "should not run").as(success)),
                provideWith((_: String) => resource(events, "nested"))(
                  test[String]("needs failing 2")(_ => record(events, "should not run").as(success))
                )
              )
            )
          )
        ),
        passing("after")
      )
      (run(component), events.get).mapN { (outcomes, xs) =>
        expect(
          outcomes.map(x => (x.name, x.status)) == List(
            ("before", TestStatus.Success),
            ("needs outer", TestStatus.Success),
            ("needs failing 1", TestStatus.Exception),
            ("needs failing 2", TestStatus.Exception),
            ("after", TestStatus.Success)
          )
        ) and
          expect(outcomes.flatMap(_.cause.toList).map(_.getMessage) == List("cannot acquire", "cannot acquire")) and
          expect.same(Vector("acquire outer", "acquire partial", "release partial", "release outer"), xs)
      }
    },
    check("does not swallow errors in releasing a resource") { _ =>
      val component = provide(Resource.make(IO.unit)(_ => IO.raiseError(new RuntimeException("cannot release"))))(
        passing("a")
      )
      run(component).attempt.map(result => expect(clue(result).leftMap(_.getMessage) == Left("cannot release")))
    },
    check("runs the tests of a parallel group concurrently") { _ =>
      meetingTests.flatMap(tests => run(parGroup(tests: _*))).map { outcomes =>
        expect(outcomes.map(_.status) == List(TestStatus.Success, TestStatus.Success))
      }
    },
    check("runs the tests of a parallel group concurrently after filtering") { _ =>
      meetingTests.flatMap(tests => run(parGroup(passing("other") +: tests: _*), "-o", "*.meeting*")).map { outcomes =>
        expect(outcomes.map(_.status) == List(TestStatus.Success, TestStatus.Success))
      }
    },
    check("holds a resource until all tests of a parallel group complete") { events =>
      val component = provide(resource(events, "res"))(
        parGroup(
          test[String]("slow")(_ => IO.sleep(100.millis) >> record(events, "slow").as(success)),
          test[String]("fast")(_ => record(events, "fast").as(success))
        )
      )
      run(component) >> events.get.map(xs => expect.same(Vector("acquire res", "fast", "slow", "release res"), xs))
    },
    check("does not cancel the rest of a parallel group if a resource cannot be acquired") { _ =>
      val component = parGroup(
        provide(failingResource)(test("needs failing")(_ => IO.pure(success))),
        simple.test("slow")(IO.sleep(100.millis).as(success))
      )
      run(component).map { outcomes =>
        expect(
          outcomes.map(x => (x.name, x.status)) ==
            List(("needs failing", TestStatus.Exception), ("slow", TestStatus.Success))
        )
      }
    },
    check("filters by the names of enclosing groups") { _ =>
      val component = testGroup(
        namedGroup("users")(
          passing("create users"),
          provide(Resource.pure[IO, String]("res"))(
            parGroup(namedParGroup("admins")(test("create")(_ => IO.pure(success))))
          )
        ),
        namedGroup("orders")(passing("create")),
        passing("create")
      )
      def selected(pattern: String) = run(component, "-o", pattern).map(_.map(_.name))

      (
        selected("*.users.*"),
        selected("Example.users.admins.create"),
        selected("*.admins.*"),
        selected("Example.orders.create"),
        selected("Example.create"),
        selected("Example.users"),
        selected("Example.admins.create")
      ).mapN { (users, nested, admins, orders, plain, groupOnly, partialPath) =>
        expect.same(List("create users", "create"), users) and
          expect.same(List("create"), nested) and
          expect.same(List("create"), admins) and
          expect.same(List("create"), orders) and
          expect.same(List("create", "create", "create"), plain) and
          expect.same(Nil, groupOnly) and
          expect.same(Nil, partialPath)
      }
    },
    check("group names do not affect test names, and are kept when filtering") { _ =>
      val component = provide(Resource.pure[IO, String]("res"))(
        namedGroup("group")(
          test("a")(res => IO.pure(expect(res.length == 3))),
          parGroup(pureTest("b")(res => expect(res.length == 3)))
        )
      )
      val remaining = namedGroup("group")(passing("a"), passing("b")).filter(_.name.name == "b")
      run(component, "-o", "Example.a").map { outcomes =>
        expect(outcomes.map(x => (x.name, x.status)) == List(("a", TestStatus.Success))) and
          expect(remaining.collect { case Group(_, _, name) => name } == Some(Some("group")))
      }
    }
  )

  // two tests which only succeed if they run at the same time
  private val meetingTests: IO[List[SuiteComponent[Unit]]] =
    (IO.deferred[Unit], IO.deferred[Unit]).mapN { (first, second) =>
      List(
        simple.test("meeting 1")((first.complete(()) >> second.get).timeout(5.seconds).as(success)),
        simple.test("meeting 2")((second.complete(()) >> first.get).timeout(5.seconds).as(success))
      )
    }

  // outer resource, and an inner one which depends on it
  private def example(events: Events): SuiteComponent[Unit] = {
    def recording[A](name: TestName): SuiteComponent[A] =
      Test(name, _ => record(events, name.name).as(success))

    testGroup(
      provide(
        resource(events, "outer")
      )(
        testGroup(
          recording[String]("outer test"),
          provideWith((outer: String) => resource(events, s"inner of $outer"))(
            testGroup(recording[String]("inner test 1"), recording[String]("inner test 2"))
          )
        )
      ),
      recording[Unit]("standalone test")
    )
  }

  private def check(name: TestName)(run: Events => IO[Expectations]): SuiteComponent[Unit] =
    Test(name, _ => Ref.of[IO, Vector[String]](Vector.empty).flatMap(run))

  private def passing(name: TestName): SuiteComponent[Unit] = test(name)(_ => IO.pure(success))

  private def record(events: Events, event: String): IO[Unit] = events.update(_ :+ event)

  private def resource(events: Events, name: String): Resource[IO, String] =
    Resource.make(record(events, s"acquire $name").as(name))(_ => record(events, s"release $name"))

  private val failingResource: Resource[IO, String] =
    Resource.eval(IO.raiseError(new RuntimeException("cannot acquire")))

  private def mkSuite(component: SuiteComponent[Unit], ci: Boolean): Suite = new Suite {
    override def suite: SuiteComponent[Unit] = component
    override def suiteName: String = "Example"
    override def isCI: Boolean = ci
  }

  private def run(component: SuiteComponent[Unit], args: String*): IO[List[TestOutcome]] =
    mkSuite(component, ci = false).spec(args.toList).compile.toList
}
