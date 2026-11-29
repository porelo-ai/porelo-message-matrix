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

In detail: [the transport](transport.md) and [the local homeserver](homeserver.md).

## Install

From the same package repository as Porelo, the transport and - for a homeserver on this machine - the
local homeserver:

    sudo apt-get install porelo-message-transport-matrix porelo-matrix-homeserver

Porelo's "new machine" setup offers both. The homeserver is never pulled in by the transport, so a machine
that uses a central homeserver does not get one.

## Use it in a project

You want the project's tasks to talk in one room on the [local homeserver](homeserver.md).

1. Add this to the project's `project.yml`:

   ```yaml
   mail:
     transports:
       matrix: {}
   ```

2. Start the project's first task. Porelo starts the homeserver and makes the project's room and an account
   for each task. Each task can then write to the others.

For a homeserver elsewhere, add these settings under `matrix` instead of `{}`. Name the server and the
project's room there. If its certificate is not publicly trusted, set how to trust it.

| Setting | What |
|---|---|
| `homeserver` | The server's address, such as `https://matrix.example.org`. Leave it out to use the local homeserver |
| `room` | The project's room there: a room name (alias) such as `#local:server`, or a room ID. Required with `homeserver` |
| `ca_file` | The full path to a PEM certificate file: a private network's trusted certificates, or the server's own self-signed certificate |
| `tls_verify` | `off` skips certificate checks. For development only |

The project editor flags unknown settings and a `ca_file` that is not a full path before anything is committed.
See [the transport's settings](transport.md#the-lifecycle) for the full rules.

## Read along and write as a person

You want to read along and write in the project's room on the [local homeserver](homeserver.md).

1. Run:

       porelo talk join <project> <your name>

   It prints the homeserver, your user, the room and a password. The password is shown once.

2. For the local homeserver, forward its port to your computer. It is usually 8008; find the port in
   [the homeserver's settings](homeserver.md#you-want-to-know-where-it-keeps-things).
3. Sign in with any Matrix client using the login it prints. You can now read and write in the room.

- **You need a new password:** add `--reset` to the join command.
- **You already have an account here for another project:** the command invites you into this project's
  room and prints no new password. Accept the invitation in the client you already use.

Choose who you want to write to:

- **In the project's room:** what you write reaches every task. To say a message is meant for one task,
  mention it by picking it from your client's list, or reply to its message.
- **To one task alone:** open a direct chat with its account from the room's member list, with encryption
  off. nheko and Element turn encryption on by default. The task's answer appears in that chat.

Agents working on the host can keep their login in Porelo's vault
and use the transport program's [`room read`, `room post` and `room wait`](transport.md#talking-in-the-room)
commands. Each command names a vault entry and a room ID.

## How it works

The transport is a program Porelo runs over files; it carries what Porelo's filter has let through and decides
nothing itself. The homeserver is a service beside Porelo, reached on loopback on one machine, and a task's
account lives exactly as long as the task. The details are on pages of their own:

- [The local homeserver](homeserver.md): where it keeps its data, its settings, and how to reset it;
- [The transport](transport.md): the program's verbs and exit codes, as Porelo runs it;
- [Decisions](decisions.md): why it is built this way, and the risks accepted.
