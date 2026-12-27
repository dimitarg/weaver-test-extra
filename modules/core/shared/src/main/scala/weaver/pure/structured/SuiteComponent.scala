package weaver.pure.structured

import scala.concurrent.duration.Duration

import weaver.{Test => WeaverTest, _}
import cats.Contravariant
import cats.data.Chain
import cats.implicits._
import cats.effect.IO
import cats.effect.Resource
import fs2.Stream

sealed trait SuiteComponent[A] {

  import SuiteComponent._

  def testNames: Seq[TestName] = this match {
    case Test(name, _)      => Seq(name)
    case Group(tests, _, _) => tests.flatMap(_.testNames)
    case Provide(_, tests)  => tests.testNames
  }

  def filter(p: TestPath => Boolean): Option[SuiteComponent[A]] = filterWithin(Nil, p)

  private def filterWithin(groups: List[String], p: TestPath => Boolean): Option[SuiteComponent[A]] = this match {
    case Test(name, _)            => if (p(TestPath(groups, name))) Some(this) else None
    case Group(tests, mode, name) =>
      val remaining = tests.flatMap(_.filterWithin(groups ++ name, p))
      if (remaining.isEmpty) None else Some(Group(remaining, mode, name))
    case Provide(acquire, tests) => tests.filterWithin(groups, p).map(Provide(acquire, _))
  }

  def stream(a: A): Stream[IO, TestOutcome] = this match {
    case Test(name, run)                  => Stream.eval(WeaverTest[IO](name.name, (_: Log[IO]) => run(a)))
    case Group(tests, Mode.Sequential, _) => Stream.emits(tests).flatMap(_.stream(a))
    case Group(tests, Mode.Parallel, _)   => Stream.emits(tests).covary[IO].map(_.stream(a)).parJoinUnbounded
    case Provide(acquire, tests)          =>
      Stream.resource(acquire(a).attempt).flatMap {
        case Right(b)    => tests.stream(b)
        case Left(error) => Stream.emits(tests.testNames.map(acquireFailure(_, error)))
      }
  }

  def contramapUnit[B](implicit ev: A =:= Unit): SuiteComponent[B] =
    this.contramap(_ => ev.flip(()))
}

object SuiteComponent {

  implicit val contravariant: Contravariant[SuiteComponent] = new Contravariant[SuiteComponent] {
    override def contramap[A, B](fa: SuiteComponent[A])(f: B => A): SuiteComponent[B] = fa match {
      case Test(name, run)          => Test(name, (b: B) => run(f(b)))
      case Group(tests, mode, name) => Group(tests.map(contramap(_)(f)), mode, name)
      case Provide(acquire, tests)  => Provide((b: B) => acquire(f(b)), tests)
    }
  }

  private def acquireFailure(test: TestName, error: Throwable): TestOutcome =
    TestOutcome(test.name, Duration.Zero, Result.from(error), Chain.empty)

  final case class Test[A](name: TestName, run: A => IO[Expectations]) extends SuiteComponent[A]

  final case class Group[A](tests: Seq[SuiteComponent[A]], mode: Mode, name: Option[String]) extends SuiteComponent[A]

  final case class Provide[A, B](acquire: A => Resource[IO, B], tests: SuiteComponent[B]) extends SuiteComponent[A]

  final case class TestPath(groups: List[String], name: TestName) {
    def qualifiedName: String = (groups :+ name.name).mkString(".")
  }

  sealed trait Mode

  object Mode {
    case object Sequential extends Mode
    case object Parallel extends Mode
  }
}
