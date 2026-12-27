package com.dimitarg.example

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
