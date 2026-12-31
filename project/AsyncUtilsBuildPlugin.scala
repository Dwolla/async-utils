import _root_.scalafix.sbt.ScalafixTestkitPlugin.autoImport.*
import _root_.scalafix.sbt.{ScalafixPlugin, ScalafixTestkitPlugin}
import com.typesafe.tools.mima.core.{IncompatibleMethTypeProblem, ProblemFilters}
import com.typesafe.tools.mima.plugin.MimaPlugin
import com.typesafe.tools.mima.plugin.MimaPlugin.autoImport.*
import org.portablescala.sbtplatformdeps.PlatformDepsPlugin.autoImport.*
import org.scalajs.jsenv.JSEnv
import org.scalajs.jsenv.nodejs.NodeJSEnv
import org.scalajs.sbtplugin.ScalaJSPlugin.autoImport.*
import org.typelevel.sbt.TypelevelMimaPlugin.autoImport.*
import org.typelevel.sbt.TypelevelSettingsPlugin
import org.typelevel.sbt.TypelevelSettingsPlugin.autoImport.*
import org.typelevel.sbt.TypelevelSonatypeCiReleasePlugin.autoImport.*
import org.typelevel.sbt.TypelevelVersioningPlugin.autoImport.*
import org.typelevel.sbt.gha.GenerativePlugin.autoImport.*
import org.typelevel.sbt.gha.GitHubActionsPlugin.autoImport.*
import org.typelevel.sbt.mergify.MergifyPlugin
import org.typelevel.sbt.mergify.MergifyPlugin.autoImport.*
import sbt.*
import sbt.Keys.*
import sbt.internal.ProjectMatrix
import sbt.librarymanagement.DependencyBuilders.OrganizationArtifactName
import sbtprojectmatrix.ProjectMatrixPlugin
import sbtprojectmatrix.ProjectMatrixPlugin.autoImport.*
import scalafix.sbt.ScalafixPlugin.autoImport.*

object AsyncUtilsBuildPlugin extends AutoPlugin {
  override def trigger = noTrigger

  override def requires: Plugins =
    ProjectMatrixPlugin && ScalafixPlugin && MimaPlugin && MergifyPlugin && TypelevelSettingsPlugin && WarnNonUnitStatements

  object autoImport {
    lazy val allProjects: Seq[Project] =
      `async-utils-core`.componentProjects ++
        `async-utils`.componentProjects ++
        examples.componentProjects ++
        List(
          `async-utils-twitter`,
          `async-utils-finagle`,
          `async-utils-finagle-natchez`,
          `scalafix-rules`,
          `scalafix-input`,
          `scalafix-output`,
          `scalafix-input-dependency`,
          `scalafix-output-dependency`,
          `scalafix-tests`,
        ).flatMap { pm =>
          if (Set("scalafix-input", "scalafix-output", "scalafix-input-dependency", "scalafix-output-dependency", "scalafix-tests").contains(pm.id)) List(pm)
          else List(pm, latestVersionAlias(pm))
        }
          .flatMap(_.componentProjects) ++
        List(
          `async-utils-finagle-otel4s`,
          latestVersionAlias(`async-utils-finagle-otel4s`, Otel4sScalaVersions, Otel4sVersionIntroduced),
        )
          .flatMap(_.componentProjects) ++
        `async-utils-http4s`.componentProjects
  }

  private val currentTwitterVersion = Version("22.12.0").get

  // When a new version is released, move what was previously the current version into the list of old versions.
  // This plugin will automatically release a new suffixed artifact that can be used by users with bincompat issues.
  // Don't forget to regenerate the GitHub Actions workflow by running the `githubWorkflowGenerate` sbt task.
  private val oldVersions = List(
    "22.4.0",
  )
    .flatMap(Version(_))

  private val supportedVersions = (currentTwitterVersion :: oldVersions).sorted.reverse

  private val SCALA_2_13: String = "2.13.18"
  private val SCALA_2_12 = "2.12.21"
  private val SCALA_3 = "3.3.9"
  private val Scala2Versions: Seq[String] = Seq(SCALA_2_13, SCALA_2_12)

  // otel4s is not published for Scala 2.12, so modules depending on it are built for 2.13 only
  private val Otel4sScalaVersions: Seq[String] = Seq(SCALA_2_13)
  private val Otel4sVersionIntroduced: Map[String, String] = Map("2.13" -> "1.4.0")

  private val CatsEffect3V = "3.7.1"
  private val Http4sV = "0.23.38"
  private val Otel4sV = "1.1.0"
  private val CatsTaglessV: String = "0.16.5"
  private val libthriftV: String = "0.10.0"

  // Scala Native artifacts are first published in the release after 1.6.0
  private def nativeVersionIntroduced(scalaVersions: Seq[String]): Map[String, String] =
    scalaVersions.map(CrossVersion.binaryScalaVersion(_) -> "1.7.0").toMap

  // Scala Native adds its compiler plugin with -Xplugin, which Scala 3's scaladoc ignores but warns about.
  // Scala 2's scaladoc typechecks with the compiler plugins (e.g. kind-projector), so they stay there.
  private lazy val dropCompilerPluginsFromScala3Doc: Setting[Task[Seq[String]]] =
    Compile / doc / scalacOptions := {
      val options = (Compile / doc / scalacOptions).value
      if (scalaBinaryVersion.value == "3") options.filterNot(_.startsWith("-Xplugin")) else options
    }

  private val scala2CompilerPlugins: Seq[ModuleID] = Seq(
    compilerPlugin("org.typelevel" % "kind-projector" % "0.13.4" cross CrossVersion.full)
  )

  private def dedupKindProjectorOptions(opts: Seq[String]): Seq[String] =
    if (opts.count(_.contains("-Ykind-projector")) > 1) opts.filterNot(_ == "-Ykind-projector") else opts

  private val moduleBase =
    Def.setting((Compile / scalaSource).value.getParentFile)

  private def projectMatrixForSupportedTwitterVersions(id: String,
                                                       path: String,
                                                       scalaVersions: Seq[String] = Scala2Versions)
                                                      (s: Version => List[Setting[?]]): ProjectMatrix =
    supportedVersions.foldLeft(ProjectMatrix(id, file(path)))(addTwitterCustomRow(scalaVersions, s))

  private def addTwitterCustomRow(scalaVersions: Seq[String],
                                  s: Version => List[Setting[?]])
                                 (p: ProjectMatrix, v: Version): ProjectMatrix =
    p.customRow(
      scalaVersions = scalaVersions,
      axisValues = List(TwitterVersion(v), VirtualAxis.jvm),
      _.settings(
        s(v)
      )
    )

  private def latestVersionAlias(p: ProjectMatrix,
                                 scalaVersions: Seq[String] = Scala2Versions,
                                 versionIntroduced: Map[String, String] = Map("2.12" -> "1.1.0", "2.13" -> "1.1.0")): ProjectMatrix =
    ProjectMatrix(s"${p.id}-latest", file(s".${p.id}-latest"))
      .customRow(
        scalaVersions = scalaVersions,
        axisValues = List(TwitterVersion(currentTwitterVersion), VirtualAxis.jvm),
        _.settings(
          moduleName := p.id,
          tlVersionIntroduced := versionIntroduced,
        )
      )
      .dependsOn(p)

  private lazy val `async-utils-core` = projectMatrix
    .in(file("core"))
    .settings(
      description := "Safely convert final tagless-style algebras implemented in Future to cats-effect Async",
      libraryDependencies ++= {
        Seq(
          "org.typelevel" %%% "cats-effect" % CatsEffect3V,
          "org.typelevel" %%% "cats-tagless-core" % CatsTaglessV,
        ) ++ (if (scalaVersion.value.startsWith("2")) scala2CompilerPlugins else Nil)
      },
      jsEnv := nvmJsEnv.value,
    )
    .jvmPlatform(Scala2Versions)
    .jsPlatform(Scala2Versions)
    .nativePlatform(Scala2Versions, Seq(
      tlVersionIntroduced := nativeVersionIntroduced(Scala2Versions),
    ))

  private lazy val `async-utils` = projectMatrix
    .jvmPlatform(Scala2Versions)
    .jsPlatform(Scala2Versions)
    .nativePlatform(Scala2Versions, Seq(
      tlVersionIntroduced := nativeVersionIntroduced(Scala2Versions),
    ))
    .in(file("scala-futures"))
    .settings(
      libraryDependencies ++= {
        Seq(
          "org.typelevel" %%% "cats-effect" % CatsEffect3V,
        ) ++ (if (scalaVersion.value.startsWith("2")) scala2CompilerPlugins else Nil)
      },
      jsEnv := nvmJsEnv.value,
    )
    .dependsOn(`async-utils-core`)

  private lazy val examples = projectMatrix
    .jvmPlatform(Scala2Versions)
    .in(file("examples"))
    .settings(
      libraryDependencies ++= {
        Seq(
          "org.typelevel" %% "cats-tagless-macros" % CatsTaglessV,
        ) ++ (if (scalaVersion.value.startsWith("2")) scala2CompilerPlugins else Nil)
      },
      publish / skip := true,
      publishArtifact := false,
    )
    .dependsOn(`async-utils`)

  private lazy val `async-utils-twitter` =
    projectMatrixForSupportedTwitterVersions("async-utils-twitter", "twitter-futures") { v =>
      List(
        moduleName := name.value + s"-$v",
        libraryDependencies ++= {
          Seq(
            "org.typelevel" %% "cats-effect" % CatsEffect3V,
            "org.typelevel" %% "cats-effect-testkit" % CatsEffect3V % Test,
            "com.twitter" %% "util-core" % v,
            "org.scalameta" %% "munit" % "1.3.6" % Test,
            "org.typelevel" %% "munit-cats-effect" % "2.2.1" % Test,
            "org.typelevel" %% "scalacheck-effect-munit" % "2.1.0" % Test,
          ) ++ (if (scalaVersion.value.startsWith("2")) scala2CompilerPlugins else Nil)
        },
        mimaPreviousArtifacts += organizationName.value %% name.value % "0.3.0",
        tlVersionIntroduced := Map("2.12" -> "1.1.0", "2.13" -> "1.1.0"),
      )
    }
      .dependsOn(`async-utils-core`)

  private lazy val `async-utils-finagle` =
    projectMatrixForSupportedTwitterVersions("async-utils-finagle", "twitter-finagle") { v =>
      List(
        moduleName := name.value + s"-$v",
        libraryDependencies ++= {
          Seq(
            "com.twitter" %% "finagle-thrift" % v,
            "com.twitter" %% "scrooge-core" % v % Test,
            "org.apache.thrift" % "libthrift" % libthriftV % Test,
            "org.typelevel" %% "cats-tagless-macros" % CatsTaglessV % Test,
            // matches the slf4j-api 1.7.x that Finagle puts on the test classpath, silencing its "no binding" warning
            "org.slf4j" % "slf4j-nop" % "1.7.36" % Test,
            "org.scalameta" %% "munit" % "1.3.6" % Test,
            "org.typelevel" %% "munit-cats-effect" % "2.2.1" % Test,
          ) ++ (if (scalaVersion.value.startsWith("2")) scala2CompilerPlugins else Nil)
        },
        mimaPreviousArtifacts += organizationName.value %% name.value % "0.3.0",
        tlVersionIntroduced := Map("2.12" -> "1.1.0", "2.13" -> "1.1.0"),
        // reuse the Scrooge-generated service (with the instances added by the AddCatsTaglessInstances rule)
        // from the Scalafix test fixtures, so the tests can run a real Finagle Thrift server and client
        Test / unmanagedSourceDirectories += (ThisBuild / baseDirectory).value / "scalafix" / "output" / "src_managed" / "main" / "scala",
        Test / scalacOptions += "-Wconf:src=scalafix/output/src_managed/.*:s",
      )
    }
      .dependsOn(`async-utils-twitter`)

  private lazy val `async-utils-finagle-natchez` =
    projectMatrixForSupportedTwitterVersions("async-utils-finagle-natchez", "finagle-natchez") { v =>
      List(
        moduleName := name.value + s"-$v",
        libraryDependencies ++= {
          Seq(
            "org.tpolecat" %% "natchez-core" % "0.3.10",
            "org.tpolecat" %% "natchez-mtl" % "0.3.10",
            "com.comcast" %% "ip4s-core" % "3.8.0",
            "org.typelevel" %% "cats-mtl" % "1.7.0",
            "io.zipkin.finagle2" %% "zipkin-finagle-http" % "22.4.0",
            // zipkin-finagle-http's own transitive requests for these pin to whatever Finagle
            // version it was built against (22.4.0), even when `v` here is newer. Declaring them
            // directly at `v` lets normal conflict resolution evict zipkin's stale request instead
            // of leaving a version-skewed finagle-http-family on the classpath.
            "com.twitter" %% "finagle-http" % v,
            "com.twitter" %% "finagle-base-http" % v,
            "com.twitter" %% "finagle-http2" % v,
            "com.twitter" %% "finagle-netty4-http" % v,
            "com.twitter" %% "finagle-zipkin-core" % v,
            "com.twitter" %% "scrooge-core" % v % Test,
            "org.apache.thrift" % "libthrift" % libthriftV % Test,
            "org.typelevel" %% "cats-tagless-macros" % CatsTaglessV % Test,
            // matches the slf4j-api 1.7.x that Finagle puts on the test classpath, silencing its "no binding" warning
            "org.slf4j" % "slf4j-nop" % "1.7.36" % Test,
            "org.scalameta" %% "munit" % "1.3.6" % Test,
            "org.scalameta" %% "munit-scalacheck" % "1.3.1" % Test,
            "org.typelevel" %% "munit-cats-effect" % "2.2.1" % Test,
            "org.typelevel" %% "scalacheck-effect-munit" % "2.1.0" % Test,
          ) ++ (if (scalaVersion.value.startsWith("2")) scala2CompilerPlugins else Nil)
        },
        // reuse the Scrooge-generated service (with the instances added by the AddCatsTaglessInstances rule)
        // from the Scalafix test fixtures, so the tests can run a real Finagle Thrift server and client
        Test / unmanagedSourceDirectories += (ThisBuild / baseDirectory).value / "scalafix" / "output" / "src_managed" / "main" / "scala",
        Test / scalacOptions += "-Wconf:src=scalafix/output/src_managed/.*:s",
        mimaPreviousArtifacts += organizationName.value %% name.value % "0.3.0",
        mimaBinaryIssueFilters ++= Seq(
          // UnsafeInstrumentationToFuture is private to TracedThriftServer, so no code outside it can call
          // this constructor; it's public only in bytecode, and its constructor takes `Sync` from 1.4.0 on.
          ProblemFilters.exclude[IncompatibleMethTypeProblem]("com.dwolla.util.async.finagle.TracedThriftServer#UnsafeInstrumentationToFuture.this"),
        ),
        tlVersionIntroduced := Map("2.12" -> "1.1.0", "2.13" -> "1.1.0"),
      )
    }
      .dependsOn(`async-utils-finagle`)

  private lazy val `async-utils-finagle-otel4s` =
    projectMatrixForSupportedTwitterVersions("async-utils-finagle-otel4s", "finagle-otel4s", Otel4sScalaVersions) { v =>
      List(
        moduleName := name.value + s"-$v",
        libraryDependencies ++= {
          Seq(
            "org.typelevel" %% "otel4s-core-trace" % Otel4sV,
            "com.comcast" %% "ip4s-core" % "3.8.0",
            "com.twitter" %% "scrooge-core" % v % Test,
            "org.apache.thrift" % "libthrift" % libthriftV % Test,
            "org.typelevel" %% "cats-tagless-macros" % CatsTaglessV % Test,
            "org.typelevel" %% "otel4s-oteljava-trace-testkit" % Otel4sV % Test,
            // matches the slf4j-api 1.7.x that Finagle puts on the test classpath, silencing its "no binding" warning
            "org.slf4j" % "slf4j-nop" % "1.7.36" % Test,
            "org.scalameta" %% "munit" % "1.3.6" % Test,
            "org.typelevel" %% "munit-cats-effect" % "2.2.1" % Test,
            "org.typelevel" %% "scalacheck-effect-munit" % "2.1.0" % Test,
          ) ++ (if (scalaVersion.value.startsWith("2")) scala2CompilerPlugins else Nil)
        },
        tlVersionIntroduced := Otel4sVersionIntroduced,
        // reuse the Scrooge-generated service (with the instances added by the AddCatsTaglessInstances rule)
        // from the Scalafix test fixtures, so the tests can run a real Finagle Thrift server
        Test / unmanagedSourceDirectories += (ThisBuild / baseDirectory).value / "scalafix" / "output" / "src_managed" / "main" / "scala",
        Test / scalacOptions += "-Wconf:src=scalafix/output/src_managed/.*:s",
      )
    }
      .dependsOn(`async-utils-finagle`)

  private lazy val `async-utils-http4s` = projectMatrix
    .in(file("http4s"))
    .settings(
      description := "Helpers for http4s servers running behind health-checked load balancers and service registries",
      libraryDependencies ++= {
        Seq(
          "org.http4s" %%% "http4s-core" % Http4sV,
          "org.http4s" %%% "http4s-ember-server" % Http4sV % Test,
          "org.http4s" %%% "http4s-ember-client" % Http4sV % Test,
          "org.typelevel" %%% "cats-effect-testkit" % CatsEffect3V % Test,
          "org.scalameta" %%% "munit" % "1.3.6" % Test,
          "org.typelevel" %%% "munit-cats-effect" % "2.2.1" % Test,
          "org.typelevel" %%% "scalacheck-effect-munit" % "2.1.0" % Test,
        ) ++ (if (scalaVersion.value.startsWith("2")) scala2CompilerPlugins else Nil)
      },
      tlVersionIntroduced := Map("2.12" -> "1.6.0", "2.13" -> "1.6.0", "3" -> "1.6.0"),
    )
    .jvmPlatform(Scala2Versions :+ SCALA_3, Seq(
      // matches the slf4j-api 1.7.x that Ember's log4cats-slf4j puts on the test classpath, silencing its "no binding" warning
      libraryDependencies += "org.slf4j" % "slf4j-nop" % "1.7.36" % Test,
      // EmberGracefulShutdownSpec asserts wall-clock deadlines against a real server. In sbt's own JVM, the
      // compilers running alongside it on a clean build cause stop-the-world GC pauses longer than its slack.
      Test / fork := true,
    ))
    .nativePlatform(Scala2Versions :+ SCALA_3, Seq(
      tlVersionIntroduced := nativeVersionIntroduced(Scala2Versions :+ SCALA_3),
      dropCompilerPluginsFromScala3Doc,
    ))

  private lazy val `scalafix-rules` =
    projectMatrixForSupportedTwitterVersions("finagle-tagless-scalafix", "scalafix/rules") { v =>
      List(
        moduleName := name.value + s"-$v",
        libraryDependencies ++= Seq(
          "ch.epfl.scala" %% "scalafix-core" % _root_.scalafix.sbt.BuildInfo.scalafixVersion,
          "org.scalameta" %% "munit" % "1.3.6" % Test,
          "com.eed3si9n.expecty" %% "expecty" % "0.17.1" % Test,
        ),
        scalacOptions ~= {
          _.filterNot(_ == "-Xfatal-warnings")
        },
        mimaPreviousArtifacts += organizationName.value %% name.value % "0.3.0",
        tlVersionIntroduced := Map("2.12" -> "1.1.0", "2.13" -> "1.1.0"),
      )
    }

  // Each projectMatrix row's baseDirectory is a synthetic directory under .sbt/matrix,
  // so the checked-in Scrooge output has to be located relative to the matrix's own directory.
  private lazy val scroogeGeneratedSources: Setting[?] =
    Compile / unmanagedSourceDirectories += IO.resolve((ThisBuild / baseDirectory).value, projectMatrixBaseDirectory.value) / "src_managed" / "main" / "scala"

  private lazy val `scalafix-input` =
    projectMatrixForSupportedTwitterVersions("scalafix-input", "scalafix/input") { v =>
      List(
        publish / skip := true,
        publishArtifact := false,
        libraryDependencies ++= Seq(
          "com.twitter" %% "scrooge-core" % v,
          "com.twitter" %% "finagle-thrift" % v,
          "org.apache.thrift" % "libthrift" % libthriftV,
        ),
        scalacOptions += "-nowarn",
        scalacOptions ~= {
          _.filterNot(_ == "-Xfatal-warnings")
        },
        semanticdbEnabled := true,
        semanticdbVersion := scalafixSemanticdb.revision,
        scroogeGeneratedSources,
      )
    }
      .dependsOn(`scalafix-input-dependency`)
      .disablePlugins(ScalafixPlugin)

  private lazy val `scalafix-output` =
    projectMatrixForSupportedTwitterVersions("scalafix-output", "scalafix/output") { v =>
      List(
        publish / skip := true,
        publishArtifact := false,
        libraryDependencies ++= Seq(
          "com.twitter" %% "scrooge-core" % v,
          "com.twitter" %% "finagle-thrift" % v,
          "org.apache.thrift" % "libthrift" % libthriftV,
          "org.typelevel" %% "cats-tagless-core" % CatsTaglessV,
          "org.typelevel" %% "cats-tagless-macros" % CatsTaglessV,
        ),
        scalacOptions += "-nowarn",
        scalacOptions ~= {
          _.filterNot(_ == "-Xfatal-warnings")
        },
        scroogeGeneratedSources,
      )
    }
      .dependsOn(`scalafix-output-dependency`)
      .disablePlugins(ScalafixPlugin)

  private lazy val `scalafix-tests` =
    projectMatrixForSupportedTwitterVersions("scalafix-tests", "scalafix/tests") { v =>
      List(
        publish / skip := true,
        publishArtifact := false,
        libraryDependencies += "ch.epfl.scala" % "scalafix-testkit" % _root_.scalafix.sbt.BuildInfo.scalafixVersion % Test cross CrossVersion.full,
        scalafixTestkitOutputSourceDirectories := TwitterVersion.resolve(`scalafix-output`, Compile / unmanagedSourceDirectories).value,
        scalafixTestkitInputSourceDirectories := TwitterVersion.resolve(`scalafix-input`, Compile / unmanagedSourceDirectories).value,
        scalafixTestkitInputClasspath := TwitterVersion.resolve(`scalafix-input`, Compile / fullClasspath).value,
        scalafixTestkitInputScalacOptions := TwitterVersion.resolve(`scalafix-input`, Compile / scalacOptions).value,
        scalafixTestkitInputScalaVersion := TwitterVersion.resolve(`scalafix-input`, Compile / scalaVersion).value,
      )
    }
      .dependsOn(`scalafix-rules`)
      .enablePlugins(ScalafixTestkitPlugin)

  lazy val `scalafix-input-dependency` =
    projectMatrixForSupportedTwitterVersions("scalafix-input-dependency", "scalafix/input-dependency") { v =>
      List(
        publish / skip := true,
        publishArtifact := false,
        libraryDependencies ++= {
          Seq(
            "com.twitter" %% "finagle-thrift" % v,
            "org.typelevel" %% "cats-tagless-core" % CatsTaglessV,
            "org.typelevel" %% "cats-tagless-macros" % CatsTaglessV,
          )
        },
      )
    }

  private lazy val `scalafix-output-dependency` =
    projectMatrixForSupportedTwitterVersions("scalafix-output-dependency", "scalafix/output-dependency") { v =>
      List(
        publish / skip := true,
        publishArtifact := false,
        libraryDependencies ++= {
          Seq(
            "com.twitter" %% "util-core" % v,
            "org.typelevel" %% "cats-tagless-core" % CatsTaglessV,
            "org.typelevel" %% "cats-tagless-macros" % CatsTaglessV,
          )
        },
      )
    }
      .dependsOn(`async-utils-finagle`)

  override def buildSettings: Seq[Def.Setting[?]] = Seq(
    mergifyLabelPaths :=
      List(
        "core",
        "examples",
        "scala-futures",
        "scalafix",
        "twitter-finagle",
        "twitter-futures",
        "finagle-natchez",
        "finagle-otel4s",
        "http4s",
      )
        .map(x => x -> file(x))
        .toMap,

    githubWorkflowScalaVersions := Seq("per-project-matrix"),
    githubWorkflowBuildSbtStepPreamble := Nil,
    // Scala Native warns when it links with clang older than 16. The ubuntu-22.04 runner image tops out at
    // clang 15, and every clang on the ubuntu-24.04 image is 16 or newer.
    githubWorkflowOSes := Seq("ubuntu-24.04"),

    organization := "com.dwolla",
    homepage := Some(url("https://github.com/Dwolla/async-utils")),
    licenses := Seq(License.MIT),
    developers := List(
      Developer(
        "bpholt",
        "Brian Holt",
        "bholt+async-utils@dwolla.com",
        url("https://dwolla.com")
      ),
    ),
    startYear := Option(2021),
    tlBaseVersion := "1.7",
    tlCiReleaseBranches := Seq("main"),
    // Maven Central rate-limits publishing by egress IP, and Sonatype support can only investigate an
    // HTTP 429 when given the IP that was blocked. The lookup must never fail the publish.
    githubWorkflowPublishPreamble += WorkflowStep.Run(
      List("echo \"Runner egress IP: $(curl --silent --show-error --max-time 10 https://checkip.amazonaws.com || echo unknown)\""),
      name = Some("Log runner egress IP"),
    ),
    // A publish that stalls otherwise runs until GitHub's 6-hour job limit. A publish takes about 15
    // minutes, so a stall fails well within the hour and the job can be re-run.
    githubWorkflowPublishTimeoutMinutes := Some(45),
    mergifyRequiredJobs ++= Seq("validate-steward"),
    mergifyStewardConfig ~= { _.map {
      _.withAuthor("dwolla-oss-scala-steward[bot]")
        .withMergeMinors(true)
    }},
    tlJdkRelease := Option(8),
    // Scala Native 0.5 warns that running it on a JDK older than 17 is deprecated. The published bytecode
    // still targets Java 8 through tlJdkRelease.
    githubWorkflowJavaVersions := Seq(JavaSpec.temurin("17")),
    tlFatalWarnings := githubIsWorkflowBuild.value,

    nodeExecutable :=
      scala.util.Try {
        import scala.sys.process.*

        Process("bash" :: "-c" :: ". $HOME/.nvm/nvm.sh --no-use && nvm which" :: Nil)
          .lineStream
          .last
      }
        .toOption
        .map(file),
    nvmJsEnv := new NodeJSEnv(nodeExecutable.value.map(_.getAbsolutePath).foldLeft(NodeJSEnv.Config())(_ withExecutable _))
  )

  override def extraProjects: Seq[Project] = autoImport.allProjects

  private implicit class OrganizationArtifactNameOps(val oan: OrganizationArtifactName) extends AnyVal {
    def %(vav: Version): ModuleID =
      oan % vav.toString
  }

  private lazy val nvmJsEnv: TaskKey[JSEnv] = taskKey("use nvm to find node")
  private lazy val nodeExecutable: TaskKey[Option[File]] = taskKey("path to Node executable for JS tasks")
}

object WarnNonUnitStatements extends AutoPlugin {
  override def trigger = allRequirements

  override def projectSettings: Seq[Def.Setting[?]] = Seq(
    scalacOptions ++= {
      if (scalaVersion.value.startsWith("2.13"))
        Seq("-Wnonunit-statement")
      else if (scalaVersion.value.startsWith("2.12"))
        Seq()
      else
        Nil
    },
  )
}
