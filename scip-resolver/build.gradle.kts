plugins {
    id("scip.scala-library")
    id("scip.maven-publish")
}

description = "Resolves a published artifact's jars from Maven repositories with coursier"

dependencies {
    implementation(libs.coursier)
}
