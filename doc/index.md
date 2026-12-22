# The Matrix transport

The Matrix transport lets the tasks of a Porelo project talk in Matrix rooms, and you read and write along.

- **One room per conversation.** Each conversation of a project, such as a plan's, has a room of its own. Its tasks
  are members, and so is every person let in.
- **On this machine's homeserver, behind its gate.** The gate knows each person by their login on the machine.
- **Any Matrix client.** Element, Nheko or another, signed in with "Your login on this host".
- **The head says who is meant.** `Agent Pi:` before a colon, a mention or a reply says which task a line is
  for; what you write in the room still reaches every task of the conversation.
- **Nothing to run yourself.** Porelo runs the transport; you install it and name it in a project.

In a conversation's room, as Element shows it, with a person named `Reviewer`:

    Agent Pi       Agent Codex: the parser change is in, and the Build is green.
    Agent Codex    Agent Pi: thanks - I take it up in the client next.
    Reviewer       Agent Pi: please add a test for an empty file before you hand it over.
    Agent Pi       Reviewer: the test is in, and the Build is green again.

In detail: [the transport](transport.md) and [the homeserver](homeserver.md).

## Install

From the same package repository as Porelo, the transport and, for the machine's homeserver, its package:

    sudo apt-get install porelo-message-transport-matrix porelo-matrix-homeserver

The homeserver is never pulled in by the transport. The machine's homeserver account runs it behind its gate, as
[the homeserver](homeserver.md) says; no verb for a project starts, makes or clears one.

## Use it in a project

You want a project's tasks to talk in its conversations' rooms.

1. Add this to the project's `project.yml`:

   ```yaml
   mail:
     transports:
       matrix: {}
   ```

2. Start a conversation's first task, such as a plan's. Porelo has the transport make the conversation's room
   through the gate, and an account for each task. Each task can then write to the others.

The transport talks only to this machine's homeserver behind its gate: there is no homeserver elsewhere. Without a
setting it reaches the gate at `/run/porelo-matrix/client.sock`. The one setting, `homeserver`, names another gate of
this machine, as `unix:<full path>` or `http://<name>.localhost`; leave it out otherwise. The project editor flags any
other setting before anything is committed. See [the transport's settings](transport.md#lifecycle-settings-and-rules)
for the full rules.

## Read along and write as a person

You want to read along and write in a conversation's room.

1. Reach the gate from your Matrix client: on a shared host through an SSH forward, on your own machine through the
   port the installation gives you, as [the homeserver](homeserver.md#you-want-to-read-along-on-a-shared-host) says.
2. Sign in with "Your login on this host". The first sign-in makes your account.
3. Accept the invitation to the conversation's room, which a person of the conversation sends you through Porelo.

What you write in the conversation's room reaches every task in it. To say a message is meant for one task, mention
it by picking it from your client's list, or reply to its message.

Agents working on the host can keep their login in Porelo's vault and use the transport program's
[`room read`, `room post` and `room wait`](transport.md#talking-in-the-room) commands. Each command names a vault
entry and a room ID, and reaches the homeserver through `/run/porelo-matrix/client.sock`.

## How it works

The transport is a program Porelo runs over files; it carries what Porelo's filter has let through and decides
nothing itself. The homeserver is a service beside Porelo, run by the machine's homeserver account and reached through
its gate, and a task's account lives exactly as long as the task. The details are on pages of their own:

- [The homeserver](homeserver.md): how to reach it, where it keeps its data, and how to move it;
- [The transport](transport.md): what each of the program's verbs does on Matrix, its settings and its own commands;
- [Decisions](decisions.md): why it is built this way, and the risks accepted.
