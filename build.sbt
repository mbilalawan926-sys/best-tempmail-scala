// JitPack sets GROUP and VERSION (the git tag) while it builds a release.
ThisBuild / organization := sys.env.getOrElse("GROUP", "com.github.mbilalawan926-sys")
ThisBuild / version := sys.env.getOrElse("VERSION", "1.0.0")
ThisBuild / scalaVersion := "3.3.4"
ThisBuild / crossScalaVersions := Seq("3.3.4", "2.13.15")
ThisBuild / licenses := Seq("MIT" -> url("https://opensource.org/licenses/MIT"))
ThisBuild / homepage := Some(url("https://best-tempmail.com/api"))

lazy val root = (project in file("."))
  .settings(
    name := "best-tempmail-scala",
    description := "Disposable email inboxes for automated tests.",
    // The test programs call sys.exit with their result, so they get their own JVM.
    fork := true,
    scalacOptions ++= Seq("-deprecation", "-feature")
  )
