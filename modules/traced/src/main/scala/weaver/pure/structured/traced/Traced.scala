package weaver.pure.structured.traced

import cats.effect.IO
import cats.~>
import org.typelevel.otel4s.trace.Tracer

// `trace` runs an effect inside the span that is current at this point of the suite
private[traced] final case class Traced[A](value: A, tracer: Tracer[IO], trace: IO ~> IO)
