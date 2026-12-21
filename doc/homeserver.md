# The homeserver

The homeserver is the Matrix server your tasks talk on. One runs on the machine, as an account of its own, behind a
gate that knows each person by their login on the machine; only this machine reaches it. No verb for a project starts,
makes or clears it.

In detail: [the homeserver in detail](homeserver-details.md).

## You want it running

The machine's installation sets it up in the homeserver's account, as
[the homeserver in detail](homeserver-details.md#preparing-the-gate) says: `gate --prepare`, then the user unit
`porelo-matrix-homeserver`, then `gate --prepare` again.

- **It needs the package** `porelo-matrix-homeserver`. Without the gate's socket `/run/porelo-matrix/client.sock`, a
  conversation's verbs stop with 78 and name the feature `matrix`.
- **After a reboot** it comes back by itself when lingering is on for the homeserver's account.
- **A gate configured with the homeserver's loopback port open is refused** until `gate --prepare` closes the port
  and the unit is started again.

## You want to know where it keeps things

In the homeserver's account:

- **Its settings** are in `$XDG_CONFIG_HOME/porelo/matrix/homeserver.conf`: the port (8008 where none is named), the
  server name, and gate mode.
- **Its database** is the podman volume `porelo-matrix-homeserver`.
- **Its backups** are in `$XDG_STATE_HOME/porelo/matrix/backups`, readable by that account alone.
- **The gate's files** are in `$XDG_CONFIG_HOME/porelo/matrix/gate`, the administrator's token among them.

## You want to move to another machine

You want the conversations on a new machine:

1. On the old machine, as the homeserver's account, while the homeserver runs:
   `porelo-message-transport-matrix backup <dir>`, into an empty folder. It prints `{"backup": <id>}`.
2. Copy that folder to the new machine, and the gate's `gate/admin-token` beside it.
3. On the new machine, as the homeserver's account, before the homeserver's first start:
   `porelo-message-transport-matrix restore <dir>`. It prints `{"restore": <id>}`.
4. Put `gate/admin-token` back, mode 0600, and prepare the gate as on any machine.

Pictures and files sent in the rooms are not carried over.

## You want to read along on a shared host

A host shared by several people runs one homeserver for all of them, behind a gate that knows each person by their
login on the host.

1. Forward a local port to the host's socket:
   `ssh -N -L 8008:/run/porelo-matrix/client.sock <login>@<host>`.
2. In your Matrix client, use `http://127.0.0.1:8008` as the homeserver.
3. Sign in with "Your login on this host".

Element Desktop works this way, and so do clients such as Nheko and FluffyChat, which receive the sign-in on a local
port they open themselves.

## You want to read along on your own machine

When Porelo's installation on your own machine runs the Matrix feature, it gives you a port on this machine that
reaches the homeserver as you.

1. Read the port from `/etc/porelo-host/local.json` (`matrix_port`).
2. In your Matrix client, use `http://127.0.0.1:<port>` as the homeserver.
3. Sign in with "Your login on this host".

## What the gate does at a sign-in

- **The sign-in goes back to Element Desktop, to the gate's own page, or to a listener on your computer.** The last
  is `http://localhost:<port>` or `http://127.0.0.1:<port>` on any port, where Nheko, FluffyChat and other clients
  receive it. The accepted risk: a program listening on your computer could receive a login token if it lures you
  into a sign-in. That includes a web page served from another port of this computer, such as another service's web
  page reached through the same forward, if a link you open sends you to the gate's sign-in.
- **The gate marks recovery and key storage off in your account at each sign-in through it.** It sets
  `io.element.recovery` `{"enabled":false}`, `m.key_backup` `{"enabled":false}` and
  `m.org.matrix.custom.backup_disabled` `{"disabled":true}`, so Element asks nothing about recovery or key backup in
  a project's chat, whose rooms are not encrypted. The first sign-in is the first moment any client holds the
  account, so a new account is marked before a client reads it. Other clients such as Nheko and FluffyChat ignore
  these marks and still ask once about keys; that question can be passed.
