 ![Build status](https://github.com/dimitarg/weaver-test-extra/workflows/Continuous%20Integration/badge.svg?branch=master)


**Versions of this library prior to 0.5.0 work incorrectly and should not be used, see https://github.com/dimitarg/weaver-test-extra/pull/152**
# weaver-test-extra

> "Constraints liberate, liberties constrain." - Rúnar Bjarnason

Provides extra functionality to https://github.com/disneystreaming/weaver-test

Currently, the following functionality is provided

## package `weaver.pure`

Provides minimal, ready-to-use API to `weaver-test`, that does not perform side effects
in order to compute the tests in a test suite (i.e. "register" a test).

# Why this library exists

Registration of a test to be run by vanilla `weaver-test` roughly takes the form:

```scala
def register(test: Test): Unit
```

If we instead assume that it's always the suite which assembles and returns the `fs2.Stream` of
tests to be run, our test suite becomes a referentially transparent expression, and we can reap the benefits of that.

One very practical benefit of that is principled resource sharing and suite setup / teardown, which in a referentially transparent world are simply achieved via `Resource` / `Stream` and passing parameters to functions.

See also [this article](https://dimitarg.github.io/pure-testing-scala/) for a more verbose treatment of why purely functional testing is a good idea. 
*(The above article is outdated as it uses an old version of this library which had an unnecessarily complicated API, but the principles still apply.)*


# Getting started 

0. Obtain the current version number by looking for the latest [release](https://github.com/dimitarg/weaver-test-extra/tags) of this library

1. Add the following dependency to your build

```
"io.github.dimitarg"  %%  "weaver-test-extra"     % <latestVersion> % "test"
```

2. (Not specific to this library, this is a WeaverTest requirement). If you haven't already,
add the following to your project settings

```
    testFrameworks += new TestFramework("weaver.framework.CatsEffect")
```

# Base concepts (`weaver.pure.structured`)

> This section explains the library design. If you instead prefer to get started coding, feel free to skip this and jump to usage examples.

In general, tests can perform IO, be composed in groups, and require some input type. This is encoded by the following datatype (slightly trimmed down of implementation details for explanation sake)

```scala mdoc:compile-only
import cats.effect.{IO, Resource}
import weaver.{TestName, Expectations}

sealed trait SuiteComponent[A]

object SuiteComponent {

  // a test has a name, can perform IO, and can require input of some type
  final case class Test[A](name: TestName, run: A => IO[Expectations]) extends SuiteComponent[A]

  // tests can be grouped in suites, subSuites
  final case class Group[A](tests: Seq[SuiteComponent[A]]) extends SuiteComponent[A]

  // we can provide the input of tests / suites via cats.effect.Resource
  final case class Provide[A, B](acquire: A => Resource[IO, B], tests: SuiteComponent[B]) extends SuiteComponent[A]
}
```

Convenience functions are provided to instantiate `SuiteComponent` values:
- `test` vs `pureTest` for tests that need to perform IO versus not;
- `simple.test` and `simple.pureTest` when your tests don't require input (e.g. `A` is fixed to `Unit`)
- grouping is performed via `testGroup` and `namedGroup`
  - the latter gives a name to a group, which is useful when filtering tests in `sbt`, e.g. `sbt 'testOnly *YourExampleSuite -- -o "*.some group name.*"'`
- groups can be made to execute in parallel via `parGroup` and `namedParGroup`
- resources are provided via `provide`

Finally, `SuiteComponent[A]` has a `Contravariant` instance, which allows to compose a suite providing a top-level resource with a suite which only requires a part of that resource.

# Usage example (`weaver.pure.structured`)

## Hello world

Here is a simple suite. You create one by extending `weaver.pure.structured.Suite`:

```scala mdoc:compile-only
import java.time.Instant

import cats.effect.IO
import weaver.pure.structured.{Suite, SuiteComponent}
import weaver.pure.structured.simple._

object ExampleStructuredSuite extends Suite {

  override def suite: SuiteComponent[Unit] = testGroup(
    pureTest("a pure test") {
      val x = 1
      expect(x == 1)
    },
    pureTest("another pure test") {
      val xs = List()
      expect(xs == List())
    },
    test("an effectful test") {
      for {
        now <- IO(Instant.now())
        _ <- IO(println(s"current time: $now"))
      } yield expect(1 == 1)
    }
  )
}
```

## Suite of tests that share a common resource

```scala mdoc:compile-only
import cats.effect.{IO, Resource}
import weaver.pure.structured._

object ExampleStructuredResSuite extends Suite {

  // shared resource
  final case class TextFile(lines: List[String])

  // Describe how to acquire shared resource
  val sharedResource: Resource[IO, TextFile] = {
    val xs = fs2.io.readInputStream(
      IO(getClass().getResourceAsStream("/foo.txt")),
      1024,
      closeAfterUse = true
    )
    Resource
      .eval(
        xs.through(fs2.text.utf8.decode).through(fs2.text.lines).compile.toList
      )
      .map(TextFile(_))
  }

  // A group of tests which uses shared resource
  val tests: SuiteComponent[TextFile] = testGroup(
    pureTest("the file has one line") { textFile =>
      expect(textFile.lines.size == 1)
    },
    pureTest("the file has the expected content") { textFile =>
      expect(textFile.lines == List("Hello, there!"))
    }
  )

  // Construct `suite` by acquiring resource and passing that to your tests
  // `provide` provides the `TextFile` requirement of `tests`, and you're left with no requirements (Unit)
  // The top-level type of a runnable suite is SuiteComponent[Unit], which can be run directly.
  override def suite: SuiteComponent[Unit] = provide(sharedResource)(tests)

}
```

## Using subsets of a shared resource across multiple modules

Imagine the following use case

- You have a module of database tests requiring, say `transactor: Transactor[IO]`
- You have a module of http integration tests requiring, say `client: Client[IO]`
- You have a module of end-to-end tests, requiring an access to a multitude of resources,
say
```scala
final case class TestResources(transactor: Transactor[IO], client: Client[IO], config: Config, ....)
```

Furthermore, you want to initialise the resources common to multiple test modules (in this example `Transactor[IO]` and `Client[IO]`) only once.

A way to achieve this in this example is to
- Construct a value `dbTests: SuiteComponent[Transactor[IO]]` for the database tests
- Construct a value `httpTests: SuiteComponent[Client[IO]]` for the http tests
- Construct a value `e2eTests: SuiteComponent[TestResources]` for the end to end tests
- Combine the resulting components into a single suite with type `SuiteComponent[Unit]`,
by using `provide` and `contramap`:


### Example

```scala mdoc:compile-only
import cats.implicits._
import cats.effect.{IO, Resource}
import weaver.pure.structured._

object ExampleStructuredSharedResSuite extends Suite {

  final case class FooResource()
  final case class BarResource(value: Int)
  final case class SharedResource(foo: FooResource, bar: BarResource)

  object FooSuite {

    val all: SuiteComponent[FooResource] = testGroup(
      pureTest("the foo foos") { foo =>
        expect(foo == FooResource())
      }
    )
  }

  object BarSuite {
    val all: SuiteComponent[BarResource] = testGroup(
      pureTest("a barsuite test") { bar =>
        expect(bar.value == 42)
      }
    )
  }

  val mkSharedResource: Resource[IO, SharedResource] = for {
    _ <- Resource.eval(IO.println("acquiring shared resource"))
    res <- Resource.eval(
      IO.pure(
        SharedResource(FooResource(), BarResource(42))
      )
    )
  } yield res

  val suiteUsingAllResources: SuiteComponent[SharedResource] = testGroup(
    pureTest("some test") { res =>
      expect(res.bar.value == 42)
    },
    test("some another test") { res =>
      IO.println(s"res.bar.value: ${res.bar.value}")
        .as(success)
    }
  )

  override def suite: SuiteComponent[Unit] =
    provide(mkSharedResource)(
      testGroup(
        suiteUsingAllResources,
        FooSuite.all.contramap(_.foo),
        BarSuite.all.contramap(_.bar),
      )
    )
}
```

Notes:
- `FooSuite` and `BarSuite` do not need to extend anything from `weaver-test` or `weaver-test-extra`, they are just containers of `SuiteComponent[A]` values. This of course also means they would not be auto-discoverable or runnable on their own.

# Base concepts (`weaver.pure`)

> The API in `weaver.pure` is the original design of this library, which is minimal, focused on `fs2.Stream` and allows arbitrary stream combinators in suite composition. However, this trades off suite introspection and makes test filtering inside a suite impossible.

> This section explains the library design, motivation and implications. If you instead prefer to get started coding, feel free to skip this and jump to usage examples.


A pure test, i.e. a test that does not perform `IO`, is instantiated via:

```
def pureTest(name: String)(run: => Expectations)(implicit loc: SourceLocation): Test
```
, where `Test` is defined as

```scala
final case class Test(name: TestName, run: Expectations)
```

A test that performs `IO` is instantiated via

```scala
def test(name: String)(run: IO[Expectations])(implicit loc: SourceLocation): IO[Test]
```

Note the return type, `IO[Test]`.

A test suite is a runnable collection of tests and has type
```scala
def suitesStream: Stream[IO, Test]
```

To construct a suite runnable by `sbt` / `bsp` / `code`, extend `weaver.pure.Suite`:

```scala
object ExampleSuite extends Suite {

  override def suitesStream: Stream[IO, Test] = ???
}
```

Two convenience methods are provided to go from `List[IO[Test]]` to `Stream[IO, Test]`, running the tests in your suite either parallel, or sequentially.

```scala
  def parSuite[F[_]: Parallel](tests: List[F[Test]]): Stream[F, Test] =
    Stream.evals(tests.parTraverse(identity))

  def seqSuite[F[_]: Applicative](tests: List[F[Test]]): Stream[F, Test] =
    Stream.evals(tests.sequence[F, Test])
```

## Implications 

All the above is to say, a test suite or its comprising tests can **only perform `IO` as part of their corresponding `Stream[IO, *]`**.

This is a design choice with positive and negative implications:

- Because `IO` is only ever performed as part of the surrounding stream, it is safe to provide test fixtures and resources inside the `Stream` scope, for example

```scala
Stream.resource(makeTestContainers).flatMap { containersUp =>
  yourSuitesStreamHere(containersUp)
}
```

- Because suites have type `Stream[IO, Test]`, you can compose suites together, control parallelism, 
control test execution order, impose determinism or lack thereof, etc, via regular stream combinators, for example `parJoin`, `++`, `map`, `flatMap`, `evals` etc. That is to say, suite-level control flow and parallelism is achieved via regular programming and you don't have to mess with test DSLs, build tool flags and such.

- On the downside, the expression type `Stream[IO, Test]` and the fact that `Test` by itself cannot perform `IO`, means that there is no separation between "constructing a suite" and "running tests". Said another way, we cannot compute the collection of tests to be run separately from actually running the tests.
- Specifically, this means that filtering of tests inside a test suite **is not supported**. While test filtering is unsupported, it's still possible to filter across `Suite`s, via the standard `sbt` / `bsp` means.

## Should I be using `weaver.pure` or `weaver.pure.structured`?

Constraints liberate, liberties constrain.

Users should in general default to the more constrained API `weaver.pure.structured` since it supports suite introspection and filtering.

If filtering within a suite is not important for your use case, and you want to use arbitrary stream combinators in suite composition, you should use vanilla `weaver.pure`.

Another advantage of `weaver.pure` is it has a more minimal API / smaller test DSL, since you're working with `Stream` directly.


# Usage example (`weaver.pure`)

## Hello world

Here is a simple suite. You create one by extending `weaver.pure.Suite`:

```scala mdoc:compile-only
import java.time.Instant

import cats.effect.IO
import fs2.Stream
import weaver.pure._

object ExampleSuite extends Suite {

  override def suitesStream: Stream[IO, Test] = Stream(
    pureTest("a pure test") {
      val x = 1  
      expect(x == 1)
    },
    pureTest("another pure test") {
      val xs = List()
      expect(xs == List())
    }
  ) ++ Stream.eval(
    test("an effectful test") {
      for {
        now <- IO(Instant.now())
        _ <- IO(println(s"current time: $now"))
      } yield expect(1 == 1)
    }
  )
}
```

## Suite of tests that share a common resource

I.e. like `beforeAll`, but not hideous.

Since a suite (or sub-suite) of tests has type `Stream[IO, Test]`, and [sharing a resource is just passing a parameter](https://youtu.be/bCcEHRkFfbY?t=1946), a suite that uses some suite-wide "resource" of type `R` has type `R => Stream[IO, Test]`.

### Example

```scala mdoc:compile-only
import java.util.concurrent.Executors

import scala.concurrent.ExecutionContext

import cats.effect.{IO, Resource}
import fs2.Stream
import weaver.pure._

object ExampleResSuite extends Suite {

  // shared resource
  final case class TextFile(lines: List[String])

  // describe how to acquire shared resource
  val sharedResource: Resource[IO, TextFile] = for {
    ec <- Resource.make(
        IO(ExecutionContext.fromExecutorService(Executors.newCachedThreadPool()))
    )( x =>
        IO(x.shutdown)
    )
    xs = fs2.io.readInputStream(
        IO(getClass().getResourceAsStream("/foo.txt")),
        1024, closeAfterUse = true
    ) 
    lines <- Resource.eval(
        xs.through(fs2.text.utf8.decode).through(fs2.text.lines).compile.toList
    )
  } yield TextFile(lines)


  // suite which uses shared resource
  val suites: TextFile => Stream[IO, Test] = textFile => Stream(
    pureTest("the file has one line") {
      expect(textFile.lines.size == 1)
    },
    pureTest("the file has the expected content") {
      expect(textFile.lines == List("Hello, there!"))    
    }
  )

  // construct `suitesStream` by acquiring resource and passing that to your `suite` via `flatMap`
  override def suitesStream: Stream[IO, Test] =
    Stream.resource(sharedResource).flatMap { res =>
      suites(res)
    }
  
}
```

No magic!

## Using subsets of a shared resource across multiple modules

Imagine the following use case

- You have a module of database tests requiring, say `transactor: Transactor[IO]`
- You have a module of http integration tests requiring, say `client: Client[IO]`
- You have a module of end-to-end tests, requiring an access to a multitude of resources,
say
```scala
final case class TestResources(transactor: Transactor[IO], client: Client[IO], config: Config, ....)
```

Furthermore, you want to initialise the resources common to multiple test modules (in this example `Transactor[IO]` and `Client[IO]`) only once.

A way to achieve this in this example is to
- Construct a value `dbTests: Transactor[IO] => Stream[IO, Test]` for the database tests
- Construct a value `httpTests: Client[IO] => Stream[IO, Test]` for the http tests
- Construct a value `e2eTests: TestResources => Stream[IO, Test]` for the end to end tests
- Combine the resulting streams into a single stream with type `Stream[IO, Test]`,
by `flatMap`-ping over the shared resource, and providing the necessary resources to individual suites:


### Example

```scala mdoc:compile-only
import cats.effect.{IO, Resource}
import fs2.Stream
import weaver.pure._

final case class FooResource()
final case class BarResource(value: Int)
final case class SharedResource(foo: FooResource, bar: BarResource)

object FooSuite {

  val all: FooResource => Stream[IO, Test] = foo => Stream(
    pureTest("the foo foos") {
        expect(foo == FooResource())
    }
  )
}

object BarSuite {
  val all: BarResource => Stream[IO, Test] = bar => Stream(
    pureTest("a barsuite test") {
      expect(bar.value == 42)
    }
  )
}

object ExampleSharedResSuite extends Suite {

  val mkSharedResource: Resource[IO, SharedResource] = for {
    _ <- Resource.eval(IO.pure(println("acquiring shared resource")))
    res <- Resource.eval(IO.pure(
      SharedResource(FooResource(), BarResource(42))
    ))
  } yield res

  val suiteUsingAllResources: SharedResource => Stream[IO, Test] = res => Stream(
    pureTest("some test"){
      expect(res.bar.value == 42)
  })

  override def suitesStream: Stream[IO, Test] =
    Stream.resource(mkSharedResource).flatMap { r =>
      suiteUsingAllResources(r) ++
      FooSuite.all(r.foo) ++
      BarSuite.all(r.bar)
    }
}
```

Notes:
- `FooSuite` and `BarSuite` do not need to extend anything from `weaver-test` or `weaver-test-extra`, they are just containers of `A => Stream[IO, Test]` values. This of course also means they would not be auto-discoverable or runnable on their own.

# Tracing

`weaver.pure.traced` / `weaver.pure.structured.traced` supports test tracing via `otel4s`. The example uses the honeycomb backend.

Current limitations:

- Only tracing in `IO` is supported
- Only `jvm` backend is supported.

## With `weaver.pure.structured.traced`

```scala mdoc:compile-only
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

  def makeTracer: Resource[IO, Tracer[IO]] =  for {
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
    simple.test("some other test 1") {
      expect(1 === 1).pure[IO]
    }.contramapUnit,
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
```

## With `weaver.pure.traced`
```scala mdoc:compile-only
import scala.jdk.CollectionConverters._

import scala.concurrent.duration._
import cats.implicits._
import cats.effect.{IO, Temporal, Resource}
import fs2._
import org.typelevel.otel4s.trace.Tracer
import org.typelevel.otel4s.Attribute
import org.typelevel.otel4s.oteljava.OtelJava

import weaver.pure._
import weaver.pure.traced._
import com.dimitarg.example.util.IntegrationTestConfig

object ExampleTracedSuite extends Suite {

  override def suitesStream: Stream[IO, Test] =
    Stream
      .resource {
        for {
          testConfig <- Resource.eval(IntegrationTestConfig.load)
          tracer <- testConfig match {
            case config: IntegrationTestConfig.CI =>
              mkHoneycombTracer(config)
            case IntegrationTestConfig.NotCI =>
              Tracer.noop[IO].pure[Resource[IO, *]]
          }
        } yield tracer
      }
      .flatMap { implicit tracer =>
        val service = SomeTracedService.apply[IO]

        rootTracedSuite("ExampleTracedSuite") {
          tracedParSuite("Service tests")(serviceTests(service)) ++
            tracedSeqSuite("Some other tests")(someOtherTests)
        }
      }

  def serviceTests(service: SomeTracedService[IO])(implicit tracer: Tracer[IO]): List[IO[Test]] = List(
    tracedTest("SomeTracedService.foo test") {
      service.foo
        .as(success)
    },
    tracedTest("SomeTracedService.bar test") {
      service.bar
        .as(success)
    }
  )

  def someOtherTests(implicit tracer: Tracer[IO]): List[IO[Test]] = List(
    tracedTest("some other test 1") {
      expect(1 === 1).pure[IO]
    },
    tracedTest("some other test 2") {
      tracer.currentSpanOrThrow
        .flatMap(_.addAttribute(Attribute("app.important.info", 42.toLong)))
        .as(expect(2 === 2))
    }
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

final case class OtlpConfig(
    endpoint: String,
    headers: Map[String, String]
)
```

Example trace generated by this test:

![Sample trace](assets/sample-trace.png)
