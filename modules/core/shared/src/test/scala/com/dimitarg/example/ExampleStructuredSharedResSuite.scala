package com.dimitarg.example.sharedres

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
        BarSuite.all.contramap(_.bar)
      )
    )
}
