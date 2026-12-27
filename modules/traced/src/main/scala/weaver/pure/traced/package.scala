package weaver.pure

import cats.effect.IO
import fs2.Stream

import weaver.{SourceLocation, Expectations, TestName}
import util._
import org.typelevel.otel4s.trace.{Span, Tracer}
import org.typelevel.otel4s.Attribute
import org.typelevel.otel4s.trace.SpanOps

package object traced {

  def tracedTest(name: String)(
      run: IO[Expectations]
  )(implicit loc: SourceLocation, tracer: Tracer[IO]): IO[Test] =
    tracer
      .span(name)
      .use(span => test(name)(run).flatTap(x => traceExpectationFailures(span, x.name, x.run)))

  private[pure] def traceExpectationFailures(span: Span[IO], name: TestName, result: Expectations): IO[Unit] =
    result.run.fold(
      _ => span.addAttribute(Attribute("test.expectation.error", outcomeToString(toTestOutcome(Test(name, result))))),
      _ => IO.unit
    )

  def tracedParSuite(name: String)(suite: List[IO[Test]])(implicit
      tracer: Tracer[IO]
  ): Stream[IO, Test] =
    tracedSuite(weaver.pure.parSuite)(name)(suite)

  def tracedSeqSuite(name: String)(suite: List[IO[Test]])(implicit
      tracer: Tracer[IO]
  ): Stream[IO, Test] =
    tracedSuite(weaver.pure.seqSuite)(name)(suite)

  def tracedSuite(
      toStream: List[IO[Test]] => Stream[IO, Test]
  )(name: String)(suite: List[IO[Test]])(implicit tracer: Tracer[IO]): Stream[IO, Test] =
    Stream.resource(tracer.span(name).resource).flatMap { case SpanOps.Res(_, trace) =>
      toStream(suite.map(trace(_)))
    }

  def rootTracedSuite(name: String)(suite: Stream[IO, Test])(implicit tracer: Tracer[IO]): Stream[IO, Test] =
    Stream.resource(tracer.rootSpan(name).resource).flatMap { case SpanOps.Res(_, trace) =>
      suite.translate(trace)
    }

}
