ThisBuild / organization := "org.scip-code"
ThisBuild / version := "1.0-SNAPSHOT"
ThisBuild / scalaVersion := "3.7.4"

lazy val root = (project in file("."))
  .aggregate(libJVM, libJS, front)
  .settings(name := "root")

// What sbt-crossproject sets up: one module, a project for each platform, and
// a source directory both compile.
val shared = Compile / unmanagedSourceDirectories +=
  (ThisBuild / baseDirectory).value / "shared" / "src" / "main" / "scala"

lazy val libJVM = (project in file("jvm")).settings(name := "lib", shared)

// The Scala.js plugin's part, without the plugin: `platform` keeps the
// project's output apart from the JVM one's and names its artifact
// `lib_sjs1_3`.
lazy val libJS = (project in file("js")).settings(name := "lib", platform := "sjs1", shared)

// A module of the other platform only, using that platform's build of `lib`.
lazy val front = (project in file("front"))
  .dependsOn(libJS)
  .settings(name := "front", platform := "sjs1")
