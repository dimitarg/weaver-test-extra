package weaver.pure.structured.traced

import scala.jdk.CollectionConverters._

import cats.effect.{IO, Resource}
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.sdk.trace.data.SpanData
import org.typelevel.otel4s.oteljava.testkit.trace.TracesTestkit
import org.typelevel.otel4s.trace.Tracer
import weaver.{TestOutcome, TestStatus}
import weaver.pure.structured._

object TracedSuiteTest extends Suite {

  override def suite: SuiteComponent[Unit] = parGroup(
    simple.test("creates spans for the suite, named groups and tests") {
      runTraced(example).map { case (_, spans) =>
        expect.same(
          Set(
            "root" -> None,
            "group" -> Some("root"),
            "acquire" -> Some("group"),
            "a" -> Some("group"),
            "inside a" -> Some("a"),
            "b" -> Some("group"),
            "release" -> Some("group"),
            "nested group" -> Some("group"),
            "c" -> Some("nested group"),
            "d" -> Some("root")
          ),
          parents(spans)
        )
      }
    },
    simple.test("creates no spans for tests and groups which are filtered out") {
      runTraced(example, "-o", "Example.d").map { case (outcomes, spans) =>
        expect.same(List("d"), outcomes.map(_.name)) and
          expect.same(Set("root" -> None, "d" -> Some("root")), parents(spans))
      }
    },
    simple.test("does not change test outcomes, and records failures in the span of the failed test") {
      val component = namedGroup("group")(
        pureTest[Tracer[IO]]("passed")(_ => success),
        pureTest[Tracer[IO]]("failed")(_ => failure("some failure")),
        test[Tracer[IO]]("raised")(_ => IO.raiseError(new RuntimeException("some error")))
      )
      runTraced(component).map { case (outcomes, spans) =>
        val failures = spans.flatMap(x => Option(x.getAttributes.get(expectationError)).map(x.getName -> _))
        val exceptions = spans.filter(_.getEvents.asScala.exists(_.getName == "exception")).map(_.getName)

        expect(
          outcomes.map(x => (x.name, x.status)) ==
            List(
              ("passed", TestStatus.Success),
              ("failed", TestStatus.Failure),
              ("raised", TestStatus.Exception)
            )
        ) and
          expect.same(List("failed"), failures.map(_._1)) and
          expect(failures.forall(_._2.contains("some failure"))) and
          expect.same(List("raised"), exceptions)
      }
    }
  )

  private val expectationError: AttributeKey[String] = AttributeKey.stringKey("test.expectation.error")

  private val example: SuiteComponent[Tracer[IO]] = testGroup(
    namedParGroup("group")(
      provideWith((tracer: Tracer[IO]) =>
        Resource.make(tracer.span("acquire").surround(IO.pure(tracer)))(_ => tracer.span("release").use_)
      )(
        testGroup(
          test("a")(tracer => tracer.span("inside a").use_.as(success)),
          pureTest("b")(_ => success)
        )
      ),
      namedGroup("nested group")(pureTest("c")(_ => success))
    ),
    pureTest("d")(_ => success)
  )

  private def runTraced(component: SuiteComponent[Tracer[IO]], args: String*): IO[(List[TestOutcome], List[SpanData])] =
    TracesTestkit.inMemory[IO]().use { testkit =>
      val tracedComponent =
        provide(Resource.eval(testkit.tracerProvider.get("test")))(tracedSuite("root")(component)(identity))

      val tracedExample = new Suite {
        override def suite: SuiteComponent[Unit] = tracedComponent
        override def suiteName: String = "Example"
      }

      for {
        outcomes <- tracedExample.spec(args.toList).compile.toList
        spans <- testkit.finishedSpans
      } yield (outcomes, spans)
    }

  private def parents(spans: List[SpanData]): Set[(String, Option[String])] = {
    val names = spans.map(x => x.getSpanId -> x.getName).toMap
    spans.map(x => x.getName -> names.get(x.getParentSpanId)).toSet
  }
}
