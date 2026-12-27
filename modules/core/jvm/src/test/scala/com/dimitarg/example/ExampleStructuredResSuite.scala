package com.dimitarg.example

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
  override def suite: SuiteComponent[Unit] = provide(sharedResource)(tests)

}
