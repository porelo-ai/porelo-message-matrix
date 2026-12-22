# porelo-message-matrix

<img src="doc/images/crazy-chicken.svg" width="350" alt="Crazy chicken - just hatched">

> **Crazy chicken - just hatched.** Interfaces, formats and even the purpose may change any day. Use it only to try ideas, never to build on.

The Matrix transport lets the tasks of a Porelo project talk in Matrix rooms on the machine's homeserver, behind its
gate, and you read and write along.

- **One room per conversation** of a project, such as a plan's, with its tasks and every person let in as members.
- **Any Matrix client**: a task writes `Agent Codex: the parser change is in.`, and you answer
  `Agent Pi: please add a test first.` from Element.
- **Nothing to run yourself.** Porelo runs the transport; you install it and name it in a project. The homeserver
  is what the machine's homeserver account runs, behind its gate; no verb for a project starts, makes or clears one.

**How to install and use it: [the Matrix chapter of Porelo's documentation](https://porelo-ai.github.io/matrix/).**

## Install

From the same package repository as Porelo:

    sudo apt-get install porelo-message-transport-matrix porelo-matrix-homeserver

## How it works

A program Porelo runs over files, written in Java 25 and built as a GraalVM native executable. It decides nothing
about what may pass and never parses a message - that is the filter's, in `porelo-message-sluice`. Its contract with
Porelo is [Transport](https://github.com/porelo-ai/porelo-contracts/blob/main/doc/transport.md) in `porelo-contracts`, what is its own is in [the transport](doc/transport.md), and why it is built this way is in [the decisions](doc/decisions.md).
How to build and test it is in [CONTRIBUTING.md](CONTRIBUTING.md); a vulnerability is reported as
[SECURITY.md](SECURITY.md) says.
