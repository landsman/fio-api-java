import com.vanniktech.maven.publish.DeploymentValidation
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone

plugins {
    id("com.diffplug.spotless") version "8.12.0"
    id("com.autonomousapps.dependency-analysis") version "3.21.0"
    id("net.ltgt.errorprone") version "5.2.0" apply false
    id("com.vanniktech.maven.publish") version "0.37.0" apply false
}

// Compiled once, for release 21, on whatever JDK runs Gradle; the tests run on the JDK -PtestsJdk names, so CI's
// matrix checks the jar on each JDK it supports. Without it they run on Gradle's own.
val testsJdk = providers.gradleProperty("testsJdk")

// A tag vX.Y.Z releases X.Y.Z (-PreleaseVersion, set by `make publish`); anything else is the next snapshot.
val releaseVersion = providers.gradleProperty("releaseVersion").orElse("0.1.0-SNAPSHOT")

allprojects {
    group = "cz.insuit"
    version = releaseVersion.get()

    repositories {
        mavenCentral()
    }
    tasks.withType<JavaCompile>().configureEach {
        // Built on any current JDK, usable from Java 21.
        options.release = 21
    }
    plugins.withType<JavaPlugin> {
        val toolchains = extensions.getByType<JavaToolchainService>()
        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            if (testsJdk.isPresent) {
                javaLauncher = toolchains.launcherFor { languageVersion = JavaLanguageVersion.of(testsJdk.get()) }
            }
        }
    }
}

// What ships is held to the strictest checks: every warning fails, and the JSpecify annotations are enforced by
// NullAway rather than left as documentation.
subprojects {
    if (path.startsWith(":modules:")) {
        apply(plugin = "net.ltgt.errorprone")
        apply(plugin = "com.autonomousapps.dependency-analysis")
        dependencies {
            "errorprone"("com.google.errorprone:error_prone_core:2.53.0")
            "errorprone"("com.uber.nullaway:nullaway:0.14.4")
        }
        tasks.withType<JavaCompile>().configureEach {
            options.compilerArgs.addAll(listOf("-Xlint:all,-serial,-processing", "-Werror"))
            options.errorprone {
                check("NullAway", CheckSeverity.ERROR)
                option("NullAway:JSpecifyMode", "true")
                option("NullAway:OnlyNullMarked", "true")
            }
        }

        tasks.withType<Javadoc>().configureEach {
            // An @param per record component would only repeat its name; broken links still fail.
            (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:all,-missing", "-quiet")
            // JDK 23+ bundles about 4 MB of DejaVu fonts into every javadoc jar, which counts against Central's monthly
            // release size; the browser's own fonts read the same.
            (options as StandardJavadocDocletOptions).addBooleanOption("-no-fonts", true)
        }

        // Published to Maven Central through the Central Portal; .docs/development.md says how a release is cut.
        apply(plugin = "com.vanniktech.maven.publish")
        configure<MavenPublishBaseExtension> {
            // Released as soon as the Portal has validated it: the tag was the decision. The job waits for that
            // validation, so a refused deployment fails the release run and no webhook is needed. Not for PUBLISHED:
            // publishing once took Central over the plugin's 15 minutes and turned a good release red.
            publishToMavenCentral(automaticRelease = true, validateDeployment = DeploymentValidation.VALIDATED)
            // Central refuses unsigned artifacts. The key comes from the environment (.docs/development.md);
            // without one, publishToMavenLocal still works, unsigned.
            if (providers.gradleProperty("signingInMemoryKey").isPresent) {
                signAllPublications()
            }
            pom {
                name = project.name
                // Lazily: the module sets its description after this block has run.
                description = provider { project.description }
                url = "https://github.com/landsman/fio-api-java"
                licenses {
                    license {
                        name = "Apache License 2.0"
                        url = "https://www.apache.org/licenses/LICENSE-2.0"
                    }
                }
                developers {
                    developer {
                        id = "landsman"
                        name = "Michal Landsman"
                        url = "https://www.insuit.cz"
                    }
                }
                scm {
                    url = "https://github.com/landsman/fio-api-java"
                    connection = "scm:git:https://github.com/landsman/fio-api-java.git"
                    developerConnection = "scm:git:ssh://git@github.com/landsman/fio-api-java.git"
                }
            }
        }
    }
}

// make build fails on a dependency a module declares and does not use, or uses without declaring: the first ships
// in the POM to every caller for nothing, the second breaks the day the dependency that brought it drops it.
dependencyAnalysis {
    structure {
        // junit-jupiter is the aggregate that brings the engine; the advice to declare -api instead would leave the
        // tests compiling and none of them running.
        bundle("junit-jupiter") { includeGroup("org.junit.jupiter") }
    }
    issues { all { onAny { severity("fail") } } }
}

spotless {
    java {
        target("modules/*/src/**/*.java")
        palantirJavaFormat("2.103.0")
    }
    kotlinGradle {
        target("*.gradle.kts", "modules/*/*.gradle.kts")
        ktlint()
    }
}
