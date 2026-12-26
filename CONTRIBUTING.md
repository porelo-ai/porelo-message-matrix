# Contributing

Changes to this repository follow the Porelo project's guide for contributors: how Porelo is worked on, and the
rules a change follows, which hold for a person as for an agent. Read it first:
[Contributing to Porelo](https://porelo-ai.github.io/porelo-project/contributing/).

## In this repository

- **Build and test** as [Build](#build) says; podman is needed because the integration tests start the pinned
  Matrix homeserver in a container.
- **What the transport is to Porelo** is contract [Transport](https://github.com/porelo-ai/porelo-contracts/blob/main/doc/transport.md),
  written in `porelo-contracts` alone; a change to it is made there first. What is this transport's own is in
  [the transport](doc/transport.md).
- **Why it is built as it is**, accepted risks included, is in [the decisions](doc/decisions.md).

## Build

Java 25 (GraalVM for the native executable) and podman; `mvnw` brings the pinned Maven.

    ./mvnw -s settings.xml verify            # unit and integration tests, against the homeserver in podman
    ./mvnw -s settings.xml -Pnative verify   # also the executable, its tests, and the .deb and .rpm packages

`-Pnative` also needs `zlib1g-dev` and `rpmbuild`.

Mutation testing runs by hand, never in the default build or CI, and only on a VM: a mutant is real code, and the tests
call real `podman` and `systemctl`, so it could hit a homeserver of the same account. Tests that start a child JVM need
the class path Surefire would name, and those children run unmutated code:

    ./mvnw -s settings.xml test-compile dependency:build-classpath -Dmdep.outputFile=target/deps.cp
    ./mvnw -s settings.xml -Ppit -Dpit.test.class.path="$PWD/target/test-classes:$PWD/target/classes:$(cat target/deps.cp)" \
        test-compile org.pitest:pitest-maven:mutationCoverage

`-Dpit.classes=<classes>` limits it to a change's own classes. The report lands in `target/pit-reports/`. The
integration tests do not run under it, so what only they reach counts as not covered.

## Finishing a release whose upload broke off

A release's packages are uploaded one after the other. When that breaks off, *Re-run failed jobs* of the same run on
GitHub uploads what is missing, with the packages that run built, as long as GitHub still offers it. Once a package is
published, *Re-run all jobs*, which builds them anew, is refused, since a published package is never replaced by
another; so is a version whose packages are all published.
