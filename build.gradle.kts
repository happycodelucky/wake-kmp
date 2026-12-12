/*
 * Wake — root build script.
 *
 * Plugins are declared here with `apply false`; they're applied in :wake
 * and :wake-testing (via the convention plugins). This keeps
 * `gradle/libs.versions.toml` as the single source of truth for versions
 * (CLAUDE.md §10).
 */

plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    // kotlin.jvm is applied by the :apps:cli sample only. Declared here (apply
    // false) so its version is pinned once from the catalog and the leaf module
    // can apply it without re-resolving — applying `kotlin.jvm` with a version in
    // a build that already has the Kotlin Gradle plugin on the classpath (via
    // kotlin.multiplatform) otherwise fails the version-compatibility check.
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.skie) apply false
    alias(libs.plugins.kmmbridge.github) apply false
    // vanniktech maven-publish — declared here `apply false` so its shared
    // MavenCentralBuildService loads once into the root classloader scope. Both
    // :wake and :wake-testing apply it via `wake.publish`; without this each
    // loads its own copy and `prepareMavenCentralPublishing` fails to type-check
    // the cross-project build-service under parallel + configuration-cache.
    alias(libs.plugins.maven.publish) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.detekt) apply false

    // Dokka v2: Kotlin API doc generator. Produces browsable HTML for the
    // public API of every source set (run `./gradlew dokkaGenerate`; output
    // lands in build/dokka/html). Standalone — there is no docs site.
    alias(libs.plugins.dokka)

    // (Gradle Doctor was removed: its JAVA_HOME/daemon checks were switched off
    // here, Gradle's problems report and `--profile` cover the rest, and it
    // blocked Gradle 10 — `mise run build:profile` replaces `build:doctor`.
    // ben-manes/version-catalog-update/dependency-analysis were removed too:
    // dependencies are bumped agentically — web-search the latest stable,
    // CLAUDE.md §2 — not via an automated catalog rewrite, and
    // dependency-analysis's AGP-version advisory warning fired on every
    // invocation. Public ABI hygiene is still enforced by KGP's
    // `checkKotlinAbi`.)
}

allprojects {
    group = "com.happycodelucky.wake"
    // `version` lives in gradle.properties: the last version released from
    // main, bumped only by the release PR (scripts/changeset.py). CI stamps
    // non-release builds with `-Pversion=…-ci.N`; a pre-release passes its own
    // `-Pversion`. Nothing ever writes an override back.
    version = providers.gradleProperty("version").get()
}

subprojects {
    // ktlint + detekt wire onto the KMP plugin — i.e. onto the published
    // library modules only. CLAUDE.md §3: "ktlint + detekt must pass."
    //
    // Deliberate scope: sample apps (deferred for the initial scaffold) are
    // demo scaffolding, not shipped code, and will be excluded from Kotlin
    // lint and from CI's check task. Don't widen this hook to cover them — if
    // a sample stops compiling, the fix is in the sample, not the gate.
    pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
        apply(plugin = "org.jlleitschuh.gradle.ktlint")
        apply(plugin = "io.gitlab.arturbosch.detekt")
    }

    plugins.withId("org.jlleitschuh.gradle.ktlint") {
        configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
            version.set(libs.versions.ktlint.cli.get())
            android.set(false)
            outputToConsole.set(true)
            ignoreFailures.set(false)
            filter {
                exclude { element -> element.file.path.contains("/build/generated/") }
                exclude("**/build/**")
                exclude("**/generated/**")
            }
        }

        tasks.withType<org.jlleitschuh.gradle.ktlint.tasks.BaseKtLintCheckTask>().configureEach {
            exclude { element -> element.file.path.contains("/build/generated/") }
        }
    }

    plugins.withId("io.gitlab.arturbosch.detekt") {
        configure<io.gitlab.arturbosch.detekt.extensions.DetektExtension> {
            buildUponDefaultConfig = true
            // Shared override file at the repo root records only deviations
            // from detekt's defaults (test-source relaxations). See
            // config/detekt/detekt.yml.
            config.setFrom(rootProject.files("config/detekt/detekt.yml"))
            // detekt's default source resolution only knows JVM layouts
            // (src/main/kotlin); point it at the module root so every KMP
            // source set (commonMain, appleMain, androidHostTest, …) is
            // scanned. The task itself filters to *.kt, and build/ output
            // is excluded by default.
            source.setFrom(files("src"))
        }
    }
}

// Aggregate Dokka HTML from the published modules into one site at the root.
dokka {
    moduleName.set("Wake")
}

dependencies {
    // Aggregate Dokka HTML from the published modules into the root build
    // (Dokka v2 pattern). `:wake-testing` is a public-API module too —
    // consumers writing tests want to see the FakeWake surface documented
    // next to the main library. `./gradlew dokkaGenerate` builds the HTML
    // under build/dokka/html.
    dokka(project(":wake"))
    dokka(project(":wake-testing"))
}
