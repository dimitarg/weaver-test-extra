package weaver.pure.structured

import cats.effect.IO
import org.typelevel.otel4s.trace.Tracer
import weaver.pure.traced.traceExpectationFailures

import SuiteComponent._

package object traced {

  def tracedSuite[A](rootSpan: String)(tests: SuiteComponent[A])(tracer: A => Tracer[IO]): SuiteComponent[A] =
    Provide(
      (a: A) => tracer(a).rootSpan(rootSpan).resource.map(span => Traced(a, tracer(a), span.trace)),
      traceComponent(tests)
    )

  private def traceComponent[A](component: SuiteComponent[A]): SuiteComponent[Traced[A]] = component match {
    case Test(name, run) =>
      Test(
        name,
        (x: Traced[A]) =>
          x.trace(
            x.tracer
              .span(name.name)
              .use(span => run(x.value).flatTap(traceExpectationFailures(span, name, _)))
          )
      )
    case Group(tests, mode, name) =>
      val group = Group(tests.map(traceComponent(_)), mode, name)
      name.fold[SuiteComponent[Traced[A]]](group) { name =>
        Provide(
          (x: Traced[A]) => x.tracer.span(name).resource.mapK(x.trace).map(span => x.copy(trace = span.trace)),
          group
        )
      }
    case Provide(acquire, tests) =>
      Provide(
        (x: Traced[A]) => acquire(x.value).mapK(x.trace).map(b => Traced(b, x.tracer, x.trace)),
        traceComponent(tests)
      )
  }
}
