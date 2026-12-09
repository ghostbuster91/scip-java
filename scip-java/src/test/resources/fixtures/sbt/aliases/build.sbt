ThisBuild / organization := "org.scip-code"
ThisBuild / version := "1.0-SNAPSHOT"
ThisBuild / scalaVersion := "3.7.4"

lazy val root = (project in file("."))
  .aggregate(lib, libNative, app)
  .settings(name := "root", crossScalaVersions := Nil)

// Published as `lib_3` and `lib_2.13`. The index is built at the first.
lazy val lib = (project in file("lib"))
  .settings(
    name := "lib",
    crossScalaVersions := Seq("2.13.16", "3.7.4"),
  )

// The same module for another platform, as sbt-crossproject and the Scala
// Native plugin set one up, without the plugin: `platform` is what keeps its
// output apart from `lib`'s and puts `native0.5` into its artifact name.
lazy val libNative = (project in file("lib-native"))
  .settings(
    name := "lib",
    platform := "native0.5",
  )

// Published under one name, so it has no alias to write.
lazy val app = (project in file("app")).settings(name := "app")
