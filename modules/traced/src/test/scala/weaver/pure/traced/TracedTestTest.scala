package weaver.pure.traced

import cats.effect.IO
import fs2.Stream
import io.opentelemetry.api.common.AttributeKey
import org.typelevel.otel4s.oteljava.testkit.trace.TracesTestkit
import weaver.pure._

object TracedTestTest extends Suite {

  private val expectationError: AttributeKey[String] = AttributeKey.stringKey("test.expectation.error")

  override def suitesStream: Stream[IO, Test] = Stream.eval(
    test("tracedTest records expectation failures in the span of the failed test") {
      TracesTestkit.inMemory[IO]().use { testkit =>
        for {
          tracer <- testkit.tracerProvider.get("test")
          _ <- {
            implicit val t = tracer
            rootTracedSuite("root")(
              seqSuite(
                List(
                  tracedTest("passed")(IO.pure(success)),
                  tracedTest("failed")(IO.pure(failure("some failure")))
                )
              )
            ).compile.drain
          }
          spans <- testkit.finishedSpans
        } yield {
          val failures = spans.flatMap(x => Option(x.getAttributes.get(expectationError)).map(x.getName -> _))
          expect.same(Set("root", "passed", "failed"), spans.map(_.getName).toSet) and
            expect.same(List("failed"), failures.map(_._1)) and
            expect(failures.forall(_._2.contains("some failure")))
        }
      }
    }
  )
}
