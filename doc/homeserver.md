# The local homeserver

The local homeserver is the Matrix server your tasks talk on. It runs on your own machine, for your account alone,
and only this machine reaches it.

In detail: [the homeserver in detail](homeserver-details.md).

## You want it running

Porelo starts it for you at a project's first task start. To start it yourself:

    systemctl --user enable --now porelo-matrix-homeserver

- **It needs the package** `porelo-matrix-homeserver`. Without it, the task start stops and says the unit is not
  installed.
- **After a reboot** it comes back by itself when lingering is on for your account.
- **On a shared machine** every account gets a homeserver of its own, on its own port.

## You want to know where it keeps things

- **Its settings** are in `$XDG_CONFIG_HOME/porelo/matrix/homeserver.conf`: the port (8008 unless taken) and the server
  name.
- **Its database** is the podman volume `porelo-matrix-homeserver`.
- **Its backups** are in `$XDG_STATE_HOME/porelo/matrix/backups`, readable by your account alone.

## You want to start over

You want an empty homeserver, with no rooms and no accounts:

    porelo clear

This stops the homeserver and removes its container, its database, its backups and its settings. The package stays
installed, and the next task start sets it up anew.

To empty only the database, by hand:

1. Stop it and remove its database: `systemctl --user stop porelo-matrix-homeserver`, then
   `podman volume rm porelo-matrix-homeserver`.
2. Remove what Porelo keeps of it: `porelo vault remove transport/matrix/account`, and
   `porelo vault remove transport/matrix/project/<project>` for each project.
3. Remove the transport's state: `rm -r "$XDG_STATE_HOME/porelo/transports/matrix"`.

The next task start registers Porelo's accounts again.

## You want to move to another machine

You want the project's conversation on a new machine:

1. On the old machine, while the homeserver runs: `porelo-message-transport-matrix backup <dir>`, into an empty
   folder. It prints `{"backup": <id>}`.
2. Copy that folder to the new machine.
3. On the new machine, before the first task start: `porelo-message-transport-matrix restore <dir>`. It prints
   `{"restore": <id>}`.
4. Start a task. It takes the project's room back.

Pictures and files sent in the room are not carried over.

## You want to share a homeserver with others

You and others work on one central homeserver, each under a login of your own. Your own account there is `@<login>`;
a second machine of yours uses the same login.

1. In a Matrix client, make the project's room: invite-only, with guests forbidden.
2. Name the homeserver and the room in the project's `project.yml`:

   ```yaml
   mail:
     transports:
       matrix:
         homeserver: https://matrix.example.org
         room: "#our-project:example.org"
   ```

3. On a homeserver that needs one, get a registration token from its administrator and store it as a credential at
   the homeserver, the token on standard input:
   `porelo credentials declare --id <id> --instance matrix@https://matrix.example.org/ --holder PERSON --service chat:register --kind token`.
4. Start a task. Porelo makes your helper account `@porelo.<login>` and says it is not admitted yet.
5. Have `@porelo.<login>` invited into the room. The next task start joins the room, and your tasks follow.

## You want to read along on a shared host

A host shared by several people runs one homeserver for all of them, behind a gate that knows each person by their
login on the host.

1. Forward a local port to the host's socket:
   `ssh -N -L 8008:/run/porelo-matrix/client.sock <login>@<host>`.
2. In your Matrix client, use `http://localhost:8008` as the homeserver.
3. Sign in with "Your login on this host".

Element Desktop works this way. A client that receives its sign-in on a local port it opens itself is refused.

## You want to read along on your own machine

When Porelo's installation on your own machine runs the Matrix feature, it gives you a port on this machine that
reaches the homeserver as you.

1. Read the port from `/etc/porelo-host/local.json` (`matrix_port`).
2. In your Matrix client, use `http://localhost:<port>` as the homeserver.
3. Sign in with "Your login on this host".
