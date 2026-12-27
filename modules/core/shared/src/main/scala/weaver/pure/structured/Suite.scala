package weaver.pure.structured

import scala.concurrent.duration.Duration

import cats.data.Chain
import cats.effect.IO
import fs2.Stream
import weaver._
import weaver.pure.structured.SuiteComponent.TestPath

trait Suite extends BaseIOSuite with Expectations.Helpers {

  def suite: SuiteComponent[Unit]

  def isCI: Boolean = System.getenv("CI") == "true"

  // Mirrors the filtering semantics of `weaver.SharedResourceSuite`, whose implementation we cannot reuse
  override def spec(args: List[String]): Stream[IO, TestOutcome] = {
    val names = suite.testNames
    val only = names.filter(isOnly)

    if (isCI && only.nonEmpty) Stream.emits(only.map(onlyNotAllowedInCI))
    else {
      val matchesArgs = Filters.filterTests(suiteName)(args)
      def matchesArgsOrPath(path: TestPath): Boolean = {
        matchesArgs(path.name) || matchesArgs(path.name.copy(name = path.qualifiedName))
      }

      // `only` takes precedence over command line filters
      val hasOnly = only.exists(!isIgnored(_))

      suite
        .filter { path =>
          val notIgnored = !isIgnored(path.name)

          val matches = if (hasOnly) {
            isOnly(path.name)
          } else {
            matchesArgsOrPath(path)
          }

          notIgnored && matches
        }
        .fold[Stream[IO, TestOutcome]](Stream.empty)(_.stream(()))
    }
  }

  private def isOnly: TestName => Boolean = _.tags(TestName.Tag.Only)
  private def isIgnored: TestName => Boolean = _.tags(TestName.Tag.Ignore)

  private def onlyNotAllowedInCI(test: TestName): TestOutcome =
    TestOutcome(test.name, Duration.Zero, Result.OnlyTagNotAllowedInCI(test.location), Chain.empty)
}
