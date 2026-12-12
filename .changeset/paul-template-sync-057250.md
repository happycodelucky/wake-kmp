---
title: Bump build toolchain and prune automated dependency-update tooling
change: patch
description: Build-only toolchain refresh from kmp-template; no change to Wake's public API.
---

Routine toolchain sync from `kmp-template`, no public-API change:

- Kotlin 2.4.10 → 2.4.21, AGP 9.4.1 → 9.5.3, SKIE 0.10.14 → 0.10.16, Dokka
  2.2.0 → 2.3.1 (fixes CVE-2026-84939 and CVE-2026-110879), ktlint-gradle
  14.2.0 → 15.0.1, ktlint-cli 1.8.0 → 2.0.0 (moved to
  `io.github.ktlint.core:ktlint-cli`), Gradle wrapper 9.7.1 → 9.9.4,
  `jdx/mise-action` v4 → v5.
- Removed the `ben-manes-versions`, `version-catalog-update`, and
  `com.autonomousapps.dependency-analysis` plugins and their
  `mise run dependencies:*` tasks — dependency bumps are web-searched against
  the real registries (CLAUDE.md §2), and dependency-analysis's AGP-version
  advisory warning fired on every build.
- Added `.github/dependabot.yml` for passive weekly Gradle + GitHub Actions
  update PRs (labelled `no-changeset`), holding the Kotlin version ref since
  it's SKIE-bound.
