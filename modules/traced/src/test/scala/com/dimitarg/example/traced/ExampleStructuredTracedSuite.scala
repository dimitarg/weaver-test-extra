package com.dimitarg.example.traced

import scala.jdk.CollectionConverters._

import scala.concurrent.duration._
import cats.implicits._
import cats.effect.{IO, Temporal, Resource}
import org.typelevel.otel4s.trace.Tracer
import org.typelevel.otel4s.Attribute
import org.typelevel.otel4s.oteljava.OtelJava

import weaver.pure.structured._
import weaver.pure.structured.traced._
import com.dimitarg.example.util.IntegrationTestConfig

object ExampleStructuredTracedSuite extends Suite {

  sealed trait SomeTracedService[F[_]] {
    val foo: F[Unit]
    val bar: F[Unit]
  }

  object SomeTracedService {
    def apply[F[_]: Tracer: Temporal] = new SomeTracedService[F] {

      override val foo: F[Unit] = Tracer[F].span("SomeTracedService.foo").surround {
        for {
          _ <- Temporal[F].sleep(10.millis)
        } yield ()
      }

      override val bar: F[Unit] = Tracer[F].span("SomeTracedService.bar").surround {
        for {
          _ <- Temporal[F].sleep(50.millis)
        } yield ()
      }
    }
  }

  final case class TestApp[F[_]](
      service: SomeTracedService[F],
      tracer: Tracer[F]
  )

  final case class OtlpConfig(
      endpoint: String,
      headers: Map[String, String]
  )

  def makeTracer: Resource[IO, Tracer[IO]] = for {
    testConfig <- Resource.eval(IntegrationTestConfig.load)
    tracer <- testConfig match {
      case config: IntegrationTestConfig.CI =>
        mkHoneycombTracer(config)
      case IntegrationTestConfig.NotCI =>
        Tracer.noop[IO].pure[Resource[IO, *]]
    }
  } yield tracer

  def makeTestApp: Resource[IO, TestApp[IO]] = makeTracer.map { implicit tracer =>
    val service = SomeTracedService.apply[IO]
    TestApp(service, tracer)
  }

  val serviceTests: SuiteComponent[SomeTracedService[IO]] = namedParGroup("Service tests")(
    test("SomeTracedService.foo test") { service =>
      service.foo
        .as(success)
    },
    test("SomeTracedService.bar test") { service =>
      service.bar
        .as(success)
    }
  )

  val someOtherTests: SuiteComponent[TestApp[IO]] = namedGroup("Some other tests")(
    simple
      .test("some other test 1") {
        expect(1 === 1).pure[IO]
      }
      .contramapUnit,
    test("some other test 2") { testApp =>
      testApp.tracer.currentSpanOrThrow
        .flatMap(_.addAttribute(Attribute("app.important.info", 42.toLong)))
        .as(expect(2 === 2))
    }
  )

  def suite: SuiteComponent[Unit] = provide(makeTestApp)(
    tracedSuite[TestApp[IO]]("ExampleStructuredTracedSuite")(
      testGroup(
        serviceTests.contramap(_.service),
        someOtherTests
      )
    )(_.tracer)
  )

  def mkTracer(
      serviceName: String,
      staticFields: Map[String, String],
      otlpConfig: OtlpConfig
  ): Resource[IO, Tracer[IO]] = {

    OtelJava
      .autoConfigured[IO] { builder =>
        builder.addPropertiesSupplier { () =>
          Map(
            // this one is probably redundant - should be the case we're not using the global otel instance
            "otel.java.global-autoconfigure.enabled" -> true.show,
            "otel.service.name" -> serviceName,
            "otel.resource.attributes" -> renderAttributes(staticFields),
            "otel.exporter.otlp.endpoint" -> otlpConfig.endpoint,
            "otel.exporter.otlp.headers" -> renderAttributes(otlpConfig.headers),
            // default configuration of otel uses BatchSpanProcessor which keeps spans in a bounded queue
            // the default is 2048 elements which will cause span loss
            "otel.bsp.max.queue.size" -> 67108864.show // 2 ^ 26

          ).asJava
        }
      }
      .evalMap { otel =>
        otel.tracerProvider.get("com.dimitarg.example.traced")
      }
  }

  def mkHoneycombTracer(
      config: IntegrationTestConfig.CI
  ): Resource[IO, Tracer[IO]] = {
    val otlpConfig = OtlpConfig(
      endpoint = "https://api.honeycomb.io",
      headers = Map(
        "x-honeycomb-team" -> config.honeycombWriteKey
      )
    )
    mkTracer(
      serviceName = config.serviceName,
      staticFields = Map(),
      otlpConfig = otlpConfig
    )
  }

  private def renderAttributes(attrs: Map[String, String]): String =
    attrs.toList
      .map { case (k, v) => s"$k=$v" }
      .mkString(",")

}
