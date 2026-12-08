# Upgrade Plan: homework5 (20261207110236)

- **Generated**: 2026-12-07 12:03 Europe/Rome
- **HEAD Branch**: main
- **HEAD Commit ID**: unavailable (status tool did not return commit hash)

## Available Tools

**JDKs**
- JDK 21: not available (baseline will be skipped)
- JDK 25.0.2: C:\Program Files\Eclipse Adoptium\jdk-25.0.2.10-hotspot\bin

**Build Tools**
- Maven: not installed; no Maven Wrapper present. Must install/use Maven before build verification.

## Guidelines

> Note: You can add any specific guidelines or constraints for the upgrade process here if needed, bullet points are preferred.

## Options

- Working branch: appmod/java-upgrade-20261207110236
- Run tests before and after the upgrade: true
- Auto-execution mode: true

## Upgrade Goals

- Java runtime/compiler target 25 (latest LTS)

## Technology Stack

| Technology/Dependency | Current | Min Compatible Version | Why Incompatible |
| --- | --- | --- | --- |
| Java | 21 | 25 | User requested |
| Apache Lucene | 10.6.0 | 10.6.0 | Already targets Java 21+; no dependency change required |
| Maven Compiler Plugin | 3.13.0 | 3.13.0 | Supports Java 25 compiler configuration; keep minimal |
| Maven | not installed | 3.9+ recommended | Needed to compile/test; Maven itself is not currently available |

## Derived Upgrades

- Update both Maven Java release declarations from 21 to 25, preserving dependencies and behavior.

## Impact Analysis

### Dependency Changes

| File | Dependency | Current | Action | Target | Reason |
| --- | --- | --- | --- | --- | --- |
| pom.xml | maven.compiler.release | 21 | upgrade | 25 | Match requested Java LTS |
| pom.xml | maven-compiler-plugin configuration release | 21 | upgrade | 25 | Keep compiler and project release aligned |

### Source Code Changes

No source changes identified; the target JDK is already installed and Lucene 10 is Java 21+ compatible.

### Configuration Changes

| File | Property/Setting | Current | Required Change | Reason |
| --- | --- | --- | --- | --- |
| pom.xml | maven.compiler.release | 21 | Set to 25 | Requested runtime/compiler target |

### CI/CD Changes

No CI/CD files contain Java 21 settings requiring updates.

### Risks & Warnings

- Maven is absent and no wrapper exists. Mitigation: install/use Maven 3.9+ before compilation; if unavailable, record verification limitation.
- JDK 21 is absent, so baseline compilation/tests cannot be run.

## Upgrade Steps

- Step 1: Setup Environment
  - **Rationale**: Confirm target JDK and provide Maven for build validation.
  - **Changes to Make**: Ensure JDK 25 and Maven 3.9+ available.
  - **Verification**: `java -version` and `mvn -version`, target JDK 25.
- Step 2: Setup Baseline
  - **Rationale**: Establish pre-upgrade behavior when the base JDK is available.
  - **Changes to Make**: None; skip because JDK 21 is not installed.
  - **Verification**: Skipped; base JDK unavailable.
- Step 3: Set Java target to 25
  - **Rationale**: Align project and compiler plugin release settings with Java 25.
  - **Changes to Make**: Apply Dependency and Configuration Changes above.
  - **Verification**: `mvn clean test-compile -q` using JDK 25.
- Step 4: Final Validation
  - **Rationale**: Confirm all goals and tests under target JDK.
  - **Changes to Make**: None beyond resolving validation/build issues.
  - **Verification**: `mvn clean test -q` using JDK 25; all tests pass.
