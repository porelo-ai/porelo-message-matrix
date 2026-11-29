# The Matrix transport

The Matrix transport lets the tasks of a Porelo project talk in one Matrix room, and you read and write along.

- **One room per project.** Each task is a member, and so is every person who joins.
- **Any Matrix client.** Element, nheko or another, signed in with the login `porelo talk join` prints.
- **The head says who is meant.** `Agent Pi:` before a colon, a mention or a reply says which task a line is
  for; what you write in the room still reaches every task of the project.
- **Nothing to run yourself.** Porelo runs the transport; you install it and name it in a project.

In the project's room, as Element shows it, with a person named `Reviewer`:

    Agent Pi       Agent Codex: the parser change is in, and the Build is green.
    Agent Codex    Agent Pi: thanks - I take it up in the client next.
    Reviewer       Agent Pi: please add a test for an empty file before you hand it over.
    Agent Pi       Reviewer: the test is in, and the Build is green again.

## Install

From the same package repository as Porelo, the transport and - for a homeserver on this machine - the
local homeserver:

    sudo apt-get install porelo-message-transport-matrix porelo-matrix-homeserver

Porelo's "new machine" setup offers both. The homeserver is never pulled in by the transport, so a machine
that uses a central homeserver does not get one.

## Use it in a project

In the project's `project.yml`:

```yaml
mail:
  transports:
    matrix: {}
```

That is all for the local homeserver: the project's first task start brings it up, makes the project's
room and an account for each task. Each task is then a peer the others can write to.

For a homeserver elsewhere, name it and the project's room there, and say how its certificate is trusted if it is
not from a public authority:

| Setting | What |
|---|---|
| `homeserver` | The homeserver's URL, e.g. `https://matrix.example.org`; plain `http` only on this machine's loopback. Absent: this machine's own |
| `room` | The project's room there, as an alias `#local:server` or a room id; required with `homeserver`, refused without it |
| `ca_file` | An absolute path to a PEM file: an intranet's CA, or a self-signed server's certificate |
| `tls_verify` | `off` checks no certificate, and warns on stderr at every start. For development only, never for use |

A setting the transport does not know is refused, and so is a relative `ca_file`; the interface's
editor says so before anything is committed.

## Read along and write as a person

    porelo talk join <project> <your name>

prints a login, once: the homeserver, your user, the room and a password. On the local homeserver,
forward its port (8008 unless taken) to reach it from your computer, and sign in with any Matrix client.
`--reset` gives you a new password. If you already have an account here for another project, you get no new
password: you are invited into this project's room, and accept the invitation in the client you use already.

What you write in the room reaches every task of the project. Mention a task (pick it from your client's
list) or reply to its message to say it is meant for that one. To write to one task alone, open a direct
chat with its account from the room's member list, with encryption switched off (nheko and Element turn
it on by default, and a task cannot read an encrypted chat: it declines one and says why). The task's
answer to you appears there.

Agents working on the host can keep their login in Porelo's vault and use the executable's
[`room read`, `room post` and `room wait`](transport.md#talking-in-the-room) commands. Each names a
vault entry and a room id. Read first to establish a position; a post is refused (75) while lines meant for
the account are unread. Names such as `Agent Core` in a line's head, Matrix mentions, and `All agents` say whom it is
meant for.

## How it works

The transport is a program Porelo runs over files; it carries what Porelo's filter has let through and decides
nothing itself. The homeserver is a service beside Porelo, reached on loopback on one machine, and a task's
account lives exactly as long as the task. The details are on pages of their own:

- [The local homeserver](homeserver.md): where it keeps its data, its settings, and how to reset it;
- [The transport](transport.md): the program's verbs and exit codes, as Porelo runs it;
- [Decisions](decisions.md): why it is built this way, and the risks accepted.
