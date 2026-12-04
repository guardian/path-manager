import com.typesafe.sbt.packager.universal.UniversalPlugin.autoImport.{
  stagingDirectory => universalStagingDirectory
}

name := "path-manager-smoke"
scalaVersion := "2.13.18"

enablePlugins(JavaAppPackaging)

Universal / universalStagingDirectory := {
  val default = (Universal / target).value / "stage"
  sys.env.get("PATH_MANAGER_SMOKE_STAGE").fold(default)(file)
}

val awsSdkVersion = "2.59.15"

libraryDependencies ++= Seq(
  "com.fasterxml.jackson.core" % "jackson-databind" % "2.21.7",
  "org.yaml" % "snakeyaml" % "2.7",
  "software.amazon.awssdk" % "cloudformation" % awsSdkVersion,
  "software.amazon.awssdk" % "dynamodb" % awsSdkVersion,
  "software.amazon.awssdk" % "url-connection-client" % awsSdkVersion,
  "org.slf4j" % "slf4j-simple" % "1.7.36" % Runtime,
  "org.scalatest" %% "scalatest-funsuite" % "3.2.19" % Test
)
