package weaver.pure

import cats.effect.{IO, Resource}
import weaver.{TestName, Expectations}

package object structured {

  def provide[A](
      acquire: Resource[IO, A]
  )(tests: SuiteComponent[A]): SuiteComponent[Unit] = SuiteComponent.Provide[Unit, A](
    _ => acquire,
    tests
  )

  def provideWith[A, B](
      acquire: A => Resource[IO, B]
  )(tests: SuiteComponent[B]): SuiteComponent[A] = SuiteComponent.Provide(acquire, tests)

  def testGroup[A](tests: SuiteComponent[A]*): SuiteComponent[A] =
    SuiteComponent.Group(tests)

  def parGroup[A](tests: SuiteComponent[A]*): SuiteComponent[A] =
    SuiteComponent.Group(tests, SuiteComponent.Mode.Parallel)

  def test[A](name: TestName)(run: A => IO[Expectations]): SuiteComponent[A] =
    SuiteComponent.Test(name, run)

  def pureTest[A](name: TestName)(run: A => Expectations): SuiteComponent[A] =
    test(name)(a => IO.pure(run(a)))

  object simple {
    def testGroup(tests: SuiteComponent[Unit]*): SuiteComponent[Unit] = structured.testGroup(tests: _*)
    def parGroup(tests: SuiteComponent[Unit]*): SuiteComponent[Unit] = structured.parGroup(tests: _*)
    def test(name: TestName)(run: IO[Expectations]): SuiteComponent[Unit] = structured.test(name)(_ => run)
    def pureTest(name: TestName)(run: => Expectations): SuiteComponent[Unit] = structured.pureTest[Unit](name)(_ => run)
  }
}
