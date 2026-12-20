# The transport

`porelo-message-transport-matrix` is a program Porelo runs on the host, over files. It carries a message the
filter let through into the project's room, and brings the room's messages back for Porelo to deliver. It
never reads a message: what may pass is the filter's, and who gets what is Porelo's. This page is the
contract, for whoever works on Porelo or on the transport.

## Configuration

On stdin, never from an argument. A Porelo whose transport's `describe` says `"secrets": "input"` hands every
verb it gives secrets or settings one JSON object on stdin and closes it:

    {"settings": {...}, "secrets": {...}}

- **`secrets`**:
  - Is the whole map the transport printed under `secrets` and Porelo kept, key for key, those below
    that are no secrets included.
  - None of them is then in the environment, which the kernel shows in `/proc/<pid>/environ` from the moment
    of `exec`, before the transport can make itself unreadable.
- **`settings`** comes to the lifecycle verbs and `settings`; a lifecycle verb without it has empty settings.
- **Reading stdin:**
  - The lifecycle verbs, `settings`, `check`, `send`, `poll`, `read`, `receipt` and `rename` read to its end,
    at most 1 MiB, before the first step, so a stdin left open makes the verb wait.
  - A terminal on stdin is not read: there a person runs a verb by hand, with the environment.
  - `describe`, `room`, `homeserver-token`, `gate`, `backup` and `restore` read nothing there.
  - `expel` reads only `secrets`.
- **No mixing:**
  - With `secrets` on stdin, no `PORELO_MATRIX_*` variable of the environment is read, not even one stdin lacks.
  - A key of `secrets` that does not start with `PORELO_MATRIX_`, a value that is not a string, a key twice,
    or another shape is refused (78; `check` answers 2), naming the key and never the value.
- **Bare settings and environment secrets:**
  - Porelo can hand the bare settings on stdin and the secrets as the environment.
  - Anything on stdin but an object with `settings` or `secrets` is treated as bare settings for a lifecycle
    verb and ignored by the others, and leaves the environment as it is.
  - An object with either beside any other key, or that does not parse strictly, is refused (78),
    with where it broke and never what.

The keys, on stdin or in the environment when secrets are passed there:

| Variable | What |
|---|---|
| `PORELO_MATRIX_HOMESERVER` | The homeserver's URL: `https`, `http` only on this machine's loopback (78 otherwise), or `unix:<absolute path>` for a Unix socket; with no user-info, query or fragment (78), and no message shows them |
| `PORELO_MATRIX_ACCESS_TOKEN` | The account the transport acts as: a task's, or for `poll` the project's relay |
| `PORELO_MATRIX_CA_FILE` | PEM certificates trusted besides the built-in authorities |
| `PORELO_MATRIX_TLS_VERIFY` | `on` (default) or `off`, for development only; `off` warns on stderr at every start |
| `PORELO_MATRIX_LOGIN` | The person's login on a central homeserver; empty or absent on the account's own. Set, `poll` and `send` take only a person's own account for a person |
| `XDG_STATE_HOME`, else `HOME` | From the environment, in either way: where `poll` keeps its position: `…/porelo/transports/matrix/`; people's room positions are under `room/` |

- **Unix sockets speak HTTP/1.1**, with `Host: localhost`:
  - Socket file permissions guard access, and TCP listener ownership is not checked.
  - A project's `unix:` homeserver is a host's gate and is handed no registration token.
  - Only `gate --prepare` sends the gate's own homeserver its token, over a socket whose listener it checks.
  - An unreachable socket is temporary (75), as an unreachable TCP homeserver is.
  - `setup` answers the socket's path in `reaches`.
- **Names ending in `.localhost` are loopback**, as are `localhost`, `127.0.0.1`, and `::1`.
  A `*.localhost` URL connects to `127.0.0.1` on the same port without DNS; plain HTTP checks that
  listener's owner before sending a token. A name such as `foo.localhost.example.org` is remote.
- **No redirect is followed** (76), so the token reaches no other server.
- **A plain-`http` loopback port another uid listens on is 78**, before any request, so no other account of the
  machine receives a token while the account's own homeserver is down.
- **A certificate that is not trusted is 78**, before any request. The built-in authorities are fixed
  when the executable is built: a CA added to the machine's store changes nothing, `PORELO_MATRIX_CA_FILE`
  does. A CA file together with `off` is refused.

### Time limits

`--limits <line>`, before the verb, carries Porelo's four time factors in the limits line of Porelo's
`doc/limits.md` (`services=1.0,machines=1.0,polling=1.0,retries=1.0`); every verb takes it, and without it all
four are 1.0. A line that breaks its grammar is 64 with `--limits: <what is wrong>`, before anything is done.

- **`services`**:
  - Each answer from the homeserver: 10 s to connect, 60 s per request.
  - The admin room's answer: 20 s.
  - The vault's credential for `room`: 10 s, 1 s to read it.
  - The gate's request: 2 minutes; its login token: 120 s.
  - A backup waiting for the other runs' locks: 180 s; `clear` waiting for the relay's poll: 45 s.
  - One probe of a starting homeserver: 2 s.
  - A request's limit, a backup's wait for the locks and `clear`'s wait for the poll never drop below 45 s,
    the longest held sync and a margin, so a small factor cannot cut off `poll --wait` or `room wait`,
    nor give up on a poll still holding its sync.
- **`machines`**: the local homeserver's start (180 s), its backup (60 s), a `podman run` (300 s) and gathering
  why a start or a run failed (4 s, 3 s).
- **`polling`**: how often the admin room (250 ms), a lock (250 ms, 100 ms), a backup (100 ms) and a starting
  homeserver (200 ms) are looked at again.
- **`retries`**: the rounds of `expel` and `keep-room` (5) and the writes of `m.direct` (5).

The held sync itself (`poll --wait`, at most 30 s, and `room wait`'s 30 s) follows no factor, nor does the unit's
`TimeoutStartSec`, which a systemd drop-in sets.

## The lifecycle

Porelo runs these to make a project's conversation, and keeps what they print without reading it. Each
takes the project's settings (`mail.transports.matrix`) and the secrets Porelo kept on stdin, as
[Configuration](#configuration) says; each prints one JSON object.

| Verb | What it does | What it prints |
|---|---|---|
| `setup --project P [--login L] [--loopback-only]` | Prepares the project's room and its administrator or provisioning account and relay | Prints account, relay and conversation details, or the central admission status |
| `enroll --project P --task T [--display N] [--login L] [--loopback-only]` | Enrolls a task's account in the project's room | Prints `secrets` and `address`, and `leaves` on a central homeserver |
| `retire --project P --task T [--login L]` | Retires a task's account | Prints `{}` |
| `join --project P --person N [--reset] [--token] [--display N] [--login L] [--loopback-only]` | Brings a person's account into the project's room on the account's own homeserver | Prints login details with an invitation, password or token as applicable |
| `part --project P --person N [--loopback-only]` | Takes a person out of the project's room on the account's own homeserver | Prints `removed`, `kept` with a reason, or `{}` |
| `members --project P [--login L] [--loopback-only]` | Lists the project's room members without changing anything | Prints the room and its members, or an empty member list |
| `clear --project P [--login L]` | Clears the project's conversation and accounts as the homeserver permits | Prints `removed` and `kept`, each kept entry with `what` and `why` |
| `close --project P --conversation N [--login L] [--loopback-only]` | Ends a conversation within the project; its room stays to read | Prints `{"closed":"<alias>"}` |
| `clear [--login L]` | Removes the account's own homeserver once no project uses it | Prints the same `removed` and `kept` fields |
| `settings [--loopback-only]` | Checks the settings as a draft, with no network and no environment; with `--loopback-only`, for an offline project, a `homeserver` that is not loopback is one of the findings | `{"refused": […], "warnings": […]}`, and for a draft nothing refused `instance`, `lent` and `person` |

### settings

- Prints `refused` and `warnings`, every finding at once, in the order of the keys.
- Where nothing is refused and the settings name a `homeserver`, it also prints the credential instances Porelo
  holds the homeserver's credentials at, each as Porelo's records name an instance:
  - `lent`: `{"PORELO_MATRIX_REGISTRATION_TOKEN": "<instance>"}`, where the registration token lent to `setup` and
    `enroll` is held: `https://<host>/` for https, `http://<host>:<port>/` for plain http on this machine's loopback
    (`127.0.0.1`, `localhost` or `[::1]`, port 80 when none is named). A host's gate, a `unix:` socket or a name
    under `.localhost`, is lent nothing, and the key is left out.
  - `person`: `"<instance>"`, where a person's own credential for the conversation is held: as `lent`, and for a
    gate reached by its https name under `.localhost`, `https://<name>/`. Left out for a `unix:` socket and for a
    gate on plain http.
  - The host is in lower case; an https port is not part of the instance.
  - An address spelled in a form a client could read as another host names no instance, and nothing is lent for it:
    a port of 0 or above 65535, an IPv6 literal other than `[::1]`, a host ending in a dot, or an IPv4 address with a
    leading zero.
- Neither is printed for the account's own homeserver (no `homeserver`), nor while anything is refused. Porelo asks
  `settings` right before a verb it lends to and before a person's credential is placed, and reads no setting itself.
- Where nothing is refused, it prints `instance`: the server the settings point at, which Porelo keeps the
  provisioning account that `setup` prints under `account` per, so no setup is handed another server's account.
  - `own` for the account's own homeserver (no `homeserver`).
  - `unix:<path>` for a host's gate socket.
  - `<scheme>://<host>:<port><path>` for http and https, the host in lower case and the scheme's default port written
    out, so one server spelled two ways gives one value: `https://matrix.example.org:443/`.
  - A value over 128 characters is given as `sha256:` and the hex digest of that form.
  - It is 1 to 128 characters, with no control character.
- Where nothing is refused and `instance` is the installation's gate socket `unix:/run/porelo-matrix/client.sock`, it
  also prints `"feature": "matrix"`: the installation feature a conversation there needs, which porelod holds while
  it polls or enrolls in that conversation. No other draft prints `feature`.

With `--conversation N`, `setup`, `enroll`, `retire`, `join`, `part` and `members` act in a conversation of its own
within the project, as [A conversation within a project](#a-conversation-within-a-project) says.

### setup

- On the account's own homeserver:
  - Starts the local homeserver.
  - Registers `@porelo`, the administrator.
  - Makes the room `#porelo-<P>` (invite-only, unlisted) and the relay `@porelo-relay-<P>`.
- On a central homeserver (`--login L` required):
  - Registers `@porelo.<login>`.
  - Once `@porelo.<login>` is invited into `room`, joins it and admits the relay `@porelo-relay-<P>.<login>`.
  - This includes an invitation before it registered, which the first `setup` already takes up.
  - A first `setup` that cannot be admitted answers not admitted, never losing the secret it made.
- Prints:
  - `account`: on the account's own homeserver, the administrator's token; on a central one,
    `@porelo.<login>`'s token, the person's secret as `PORELO_MATRIX_MACHINE_SECRET`, and `PORELO_MATRIX_LOGIN`.
  - `secrets`: the relay's environment, for `poll`; on a central homeserver with `PORELO_MATRIX_LOGIN`.
  - `conversation`: the room id.
  - `reaches`: a JSON array of `"host:port"`, e.g. `["127.0.0.1:8008"]`.
  - On a central homeserver, also `login` (`"L"`) and `admitted`.
  - Until `@porelo.<login>` is invited, `admitted` is `false`, with `address`
    (`@porelo.<login>:<server>`) and `room` for Porelo to name, and no `secrets`, `conversation` or `reaches`.

On a start timeout of the local homeserver, its last error is filtered:

- The last stderr line gives the last `Error: ` summary, else the last `ERROR` message,
  else `the homeserver's unit is <state>`.
- After ANSI and control stripping, a whole message must meet all these checks:
  - It may contain only ASCII letters, digits, space and ``. , : ; ( ) [ ] { } ` ' " _ - / ! ?``.
  - It may contain no run of at least 8 `[A-Za-z0-9_-]` characters containing both a letter and a digit.
  - It may contain no credential words.
  - It may contain no 8-character window of a known secret (the whole secret when shorter), across composed
    stripping, whitespace removal, URL decoding, JSON unescaping and NFKC normalization.
- A message that fails any check is withheld as `the homeserver's last error was withheld: it held a secret`.
- Even a secret-free line containing `token` is withheld to fail closed; the journal holds the full line.
- Diagnostics including parsing and filtering take at most four seconds.
- Each command has a three-second budget and a 1 MiB output cap with oversized reads discarded.
- Messages over 4096 characters are skipped whole.
- Safe causes are limited to 300 characters.

### enroll

- On the account's own homeserver, enrolls the account `@<T>` in the room.
- On a central homeserver, enrolls `@<T>.<login>`, invited by `@porelo.<login>`.
- `T` is `porelo-P-<task>`, as `members` reads a task; any other name is refused (78) before anything is made.
- The account is shown as the nickname `N` (1 to 64 characters, no control characters, `@` or `:`), or else as `T`.
- Enrolled again with another nickname, it is renamed, its id kept.
- A task account in another project's room is refused (78) and left as it is.
- Prints:
  - `secrets`: the task's environment; on a central homeserver with `PORELO_MATRIX_LOGIN`.
  - `address`: its user id.
  - `leaves`: `true` exactly on a central homeserver, where `retire` takes the account out of the room and frees its
    name, so Porelo retires the task's account when the task stops. Absent on the account's own homeserver, where
    `retire` ends the account for good.

### retire

- On the account's own homeserver, deactivates `@<T>`.
- On a central homeserver, `@<T>.<login>` leaves the room and logs out every session, so the name can be used again.
- One in another project's room is refused (78) and left active.
- Prints `{}`.

### join

- On the account's own homeserver, brings a person's account into the room with a new password.
- An existing account joined or invited in another project's room:
  - Is invited into this one by the administrator, once, keeping its password, its sessions and its display name.
  - With `--token`, is refused (77), since a token needs the password.
- Any other existing account is refused (77) without `--reset`, except:
  - One `part` took out of this project's room that is joined or invited in no project's room is taken back
    without `--reset`.
- An account that left by itself, such as a retired task's, is never taken back without `--reset`.
- `--display` sets the display name with the same validation as `enroll`.
- `--token` logs out every earlier session, including on reset and when taking back a parted account,
  and keeps the password private.
- On a central homeserver, is refused (77); people are managed at the homeserver itself.
- Prints:
  - Invited: `{"login":{"homeserver":…,"user":"@N:server","room":"#porelo-P:server","loopback":…},"invited":true,"shown":…}`,
    with no password.
  - `shown` says to accept the invitation in the person's own client.
  - Otherwise without `--token`: `login` and `shown`; the password is printed once, and the admin-room command
    that set it and its reply are redacted at once.
  - With `--token`: exactly
    `{"login":{"user":"@N:server","room":"!room-id"},"secrets":{"PORELO_MATRIX_ACCESS_TOKEN":"<token>"}}`;
    no password or `shown`, and no other secret.

### part

- On the account's own homeserver, the administrator kicks a joined or invited person out of the project's room.
- In no other project's room:
  - The account gets a fresh password nobody is shown and logs out every session through the client API.
  - It is never deactivated, so `join` without `--reset` can take it back.
- In another project's room too, its password and sessions stay valid.
- No account or no membership: nothing to do.
- On a central homeserver, is refused (77).
- Prints, with exit 0 in all three cases:
  - `{"removed":"@N:server"}` when locked.
  - `{"kept":"@N:server","why":"a member of #porelo-Q:server too"}` when another project keeps it.
  - `{}` when nothing was done.

### members

- Says who is in the project's room, and changes nothing:
  - No join, leave, invite, kick or profile write.
  - No homeserver started, no file written, no session logged in or out.
- On the account's own homeserver, the room is `#porelo-P:server`, read as its administrator.
- On a central homeserver, reads the configured room as the login:
  - The room must be invite-only with guests forbidden and hold this project's relay `@porelo-relay-P.<login>`
    joined, else 78.
- Only members joined or invited count, each once.
- Each `kind` is read from the id alone, helpers first:
  - `@porelo`, `@porelo.<login>` and `@porelo-relay-…` on the room's server are `helper`.
  - `@porelo-P-<task>` (own homeserver) or `@porelo-P-<task>.<login>` (central) is a `task`.
  - A `person` on a central homeserver follows the rule below, "On a central homeserver only a person's own
    account is a person"; on the account's own, it is any other name not starting `porelo`.
  - A task's or a local person's name outside the name rule below, or another server's after the id's first `:`,
    is `other`.
  - An id outside Matrix's syntax (printable ASCII, at most 255 bytes) is left out.
- `shown` is the member's display name in the room with control and format characters removed,
  cut to 64 code points, or the id when nothing is left.
- A missing room, on a central homeserver a room the login is not in, and no secrets from `setup` yet
  answer an empty list.
- Prints `{"room":"<alias>","members":[{"id":"@…","shown":"…","state":"join"|"invite","kind":"task"|"person"|"helper"|"other"}]}`:
  - Ordered task, person, helper, other, then by `shown` and `id`.
  - A `task` also carries `"task":"<the name enroll was given>"`, and on a central homeserver `"login":"<login>"`.
  - Porelo maps a member to its task by `task`, never by `shown`, which can change and repeat.
- Before `setup` on the account's own homeserver, where no room has a name yet, prints `{"members":[]}`.
- On a central homeserver, the login is checked first (78 as for every verb) and the configured room is named.
- A homeserver naming no room for an alias is 76; exit 0 in all the others.

### clear

- With `--project P`:
  - On the account's own homeserver:
    - Deactivates every account in the project's room (its tasks', its relay's, its people's) that is in no
      other project's room.
    - Deletes the room with its alias, and forgets the relay's poll position.
  - On a central homeserver:
    - This login's relay `@porelo-relay-<P>.<login>` and its tasks `@<T>.<login>` in the room leave the room and
      log out every session, so their names can be used again.
    - The relay's poll position is forgotten.
    - `@porelo.<login>`, the room, people and other logins' accounts stay.
    - A homeserver that no longer knows the login's token has let it go already: `clear` ends 0 and says so in `kept`.
  - A homeserver not reached is 75.
  - An account in another project's room too stays active there and is named in `kept`.
- Without `--project`, removes the account's own homeserver once no project uses it:
  - Stops and disables it.
  - Removes its container, database and backups, its port, registration token and environment file.
  - Removes every poll and room position, the expelled logins, the gate's administrator token and login tokens,
    and the gate's socket directory.
  - The login is validated and changes nothing.
  - Reads no settings.
- Both forms print `removed` (what went) and `kept` (each `what` and `why`).

### A conversation within a project

`--conversation N` names a conversation within the project, such as a plan's: a room of its own with a relay of its own,
apart from the project's room and from every other conversation. `N` is a lower-case letter, then up to 47 lower-case
letters, digits or hyphens; any other is a usage error (64). Without the option every verb stays as it is above.

- **Only on the machine's homeserver behind its gate.** Settings that name no homeserver mean the one at
  `/run/porelo-matrix/client.sock`; where that socket is missing the verb ends 78 naming the feature `matrix`. Any
  other homeserver is refused (78). The settings' `room` is not used, and the project may be `default`.
  `--login L` is needed, as on a central homeserver. A socket is not loopback, so an offline project
  (`--loopback-only`) is refused.
- **Names:** the room is `#porelo-P+N:<server>`, the relay `@porelo-relay-P+N.<login>`. No project's and no
  conversation's name holds a `+`.
- **`setup`** has the gate make the room, invite-only and unlisted, with `@L` and `@porelo.L` as its only members, and
  admits the relay. Run again it keeps all of it. `conversation` is the room's id and `admitted` is `true`. A
  conversation that has ended, and one this login is not in, are refused (78); only where Porelo kept no secret of the
  person yet, `setup` answers not admitted instead, as on a central homeserver, so the secret it made is not lost. A
  login let in by `join` runs `setup` itself before it enrolls its tasks.
- **`enroll`** refuses (78) a task that is in or invited to another of Porelo's rooms, and leaves it and its token as they are: a
  task is in one conversation. **`retire`** refuses the same.
- **`join --person X`**, by a login that is in the conversation, invites `@X` and `@porelo.X`, a login of this
  machine, where they are not in or invited already, and prints `login`, `invited` and `shown`; `--reset`, `--token` and `--display` are refused (64), since a
  person signs in with their own login. X may be the login itself, which `setup`
  invited: the first sign-in with "Your login on this host" makes the account, and the invitation stands.
  **`part --person X`**, by the login that made the conversation, takes every account
  of X out of it. It refuses the login itself (78). No task can let anybody in.
- **`members`** lists this conversation's members alone.
- **`close`** ends the conversation for good: nobody writes, invites or changes anything in it any more. Its people stay
  and read all of it; the relays leave and their accounts are deactivated. Only the login that made the conversation
  closes it. While a task is in it, `close` is refused (78) and changes nothing. Run again it changes nothing.
- **`clear --project P`** takes this login's relays and tasks out of the project's conversations and logs them out, and
  leaves every one of their rooms standing, named in `kept`: what was said there is archived nowhere, and its people
  stay and read it. `@porelo.L` stays too.
- **`keep-room --project P`** also takes a login it no longer names out of the project's conversations, and names its
  accounts under `removed`; it invites nobody there. `drop-room` leaves their rooms standing.
- A gate that does not know conversations ends the verb with 78 and says so.

### The installation's feature behind the gate

On a machine whose installation carries the feature `matrix`, the homeserver behind the gate is that feature, and a
removal of it is refused while anybody holds its lock `/run/porelo-features/matrix.lock` (Porelo's feature locks).

- **`setup`, `enroll`, `retire`, `join`, `part`, `clear`, `members`, `close`, `expel`, `keep-room`, `drop-room`,
  `backup` and `restore`, on a homeserver behind the gate, hold the feature for their own run**: a shared `flock` taken without
  waiting before anything reaches the homeserver, with no record. While a removal holds the lock they end 75 saying
  the feature is being taken out; without the lock file they end 69. On any other homeserver they do not look at it.
- **The gate holds it for each request** and answers 503 `M_UNAVAILABLE` while the feature is being taken out or
  not installed, before the request reaches the homeserver.
- **`keep-room` and `restore` first ask the homeserver's holder to hold** and do not start (69) when it does not
  answer, and so does the gate before it makes a conversation's room; after them, and after `drop-room` and a whole `clear`, the holder counts again. A homeserver adopted with
  `gate --prepare --adopt` has no holder, and none is asked.

### Lifecycle settings and rules

- **Settings:**
  - `homeserver`: a central homeserver; requires `room`; `https`, loopback `http`, or `unix:<absolute path>`;
    a relative socket path, and a URL with user-info, a query or a fragment, are refused with 78, and no
    message shows them.
  - `room`: an alias `#local:server` or a room id, required with `homeserver` and refused without it.
  - `ca_file`: absolute, or `~/…` in the running account's home.
  - `tls_verify`: `on`/`off`.
  - `ca_certificate` and anything else is refused (78).
- **The printed `secrets` from `setup` and `enroll` name `PORELO_MATRIX_CA_FILE`, `PORELO_MATRIX_TLS_VERIFY` and
  `PORELO_MATRIX_LOGIN`** (empty on the account's own homeserver), so an inherited value never outweighs what the
  project configured.
- **The project `default` has no room:** `setup`, `enroll`, `join` and `members` with `--project default` are refused
  (78) before any settings are read or any request is made, whatever the settings name. `retire`, `part` and `clear`
  stay open, so a leftover can still go.
- **The account's own homeserver is reached only through the user session the verb is given.** `systemctl --user`
  and `podman` start from the verb's environment alone, `PATH`, `HOME`, the locale, `TMPDIR`, the `XDG_*` folders and
  `DBUS_SESSION_BUS_ADDRESS`, never from what the transport's process inherited, and never with the secrets on its
  input. A verb that reaches the unit, a bare `clear` among them, without an absolute `XDG_RUNTIME_DIR` ends 78 before
  it asks or deletes anything. Porelo hands both variables to a transport.
- **Run again, each keeps what exists.** `part` twice is harmless: the second prints `{}`. `retire` twice
  is harmless, and so is `clear`: it says what it removed and what it could not, with why, exits 0,
  and the second time finds nothing. Porelo removes its own entries for the transport beside it.
  A project cleared can be set up again.
- **`--loopback-only`**, for an offline project: a `homeserver` that is not loopback, including a
  `unix:` socket, is refused (78) before any request.
- **A central homeserver** (`homeserver` set):
  - Requires `--login L`, or `PORELO_MATRIX_LOGIN` kept from `setup`; an option that differs from the kept login
    is refused with 78.
  - A login begins with a lower-case letter, contains only lower-case letters, digits and `-`, has no dot,
    and is at most 32 characters.
  - `porelo` and names starting with `porelo-` are reserved.
  - Every other value is refused with 78, naming the rule.
  - A `unix:` or `*.localhost` homeserver is a host's gate: it registers by the dummy stage, a token lent for it
    is dropped and never sent, and a socket whose challenge offers no dummy stage alone stops `setup` and
    `enroll` with 78.
  - Elsewhere the token is `PORELO_MATRIX_REGISTRATION_TOKEN` among the secrets on the input (78 without it).
    Porelo lends it to `setup` and `enroll` alone, from the person's registration credential at the homeserver's
    instance.
  - `PORELO_MATRIX_MACHINE_SECRET` keeps its existing key and derives passwords for the login's accounts.
- **The project's room is checked:**
  - On the account's own homeserver:
    - It is taken only if it is Porelo's — made by its administrator, invite-only, guests forbidden.
    - A room under the alias that is anybody else's, or was opened since, is refused (78) by `setup`, `enroll`,
      `join`, `part` and `members`, while `clear` leaves it and its members alone.
  - On a central homeserver the room named by `room` must be invite-only with guests forbidden;
    otherwise `setup` leaves it and refuses (78), and `enroll` refuses (78).
- **Never a second administrator or a taken machine name:** on the account's own homeserver, an `@porelo`
  Porelo holds no token for is refused (78), except by the first `setup` after a `restore`, which takes it
  back. If its token is refused and no `@porelo` exists, the homeserver was reset (78, saying so). On a
  central homeserver, a login's provisioning account with another password is refused (78).
- Project, task and local person names use lower-case letters, digits and `. _ = -`; a local person's
  name may not begin with `porelo`. Central account suffixes follow the stricter login rule above.

## Expelling a login

`expel <login>` is run by the host's helper as the homeserver's account, with the administrator's token
on stdin under `secrets.PORELO_MATRIX_ADMIN_TOKEN`. It is a host command, outside `describe`'s lifecycle.
It records a known login in `expelled-logins/<login>` beside `homeserver.conf` before deactivating
`@<login>:<server>` and every `@<name>.<login>:<server>`, `@porelo.<login>` first. Deactivation ends its
sessions and removes it from every room. The gate uses the record to refuse new registrations; a
returning person needs a new login because deactivated account names remain taken.

It prints `{"login":"…","known":true|false,"expelled":[…]}` with full account ids. Running it again exits 0,
with `known: true` and an empty `expelled` list once all accounts are gone. An unknown login, with no record
and no account, is left available and answers `known: false`. It needs and changes no registration
token. Accounts of other logins, including `@task.x-bob` when expelling `bob`, are never touched.

## Keeping a project's room behind the gate

The host's helper keeps a project's room, as the homeserver's account, with the gate's administrator token on stdin
under `secrets.PORELO_MATRIX_ADMIN_TOKEN` and the homeserver reached only through its private socket. These are host
commands, outside `describe`'s lifecycle. Where no gate is prepared they are refused (77) and start nothing; the token
missing or not the administrator's is 78; a room under the alias the administrator did not make is refused (78) and
left as it is. Each ends 75 when the homeserver is not reached or five rounds leave someone in, so the helper tries
again at its next follow.

- **`keep-room --project P --persons A,B,…`**:
  - Makes `#porelo-<P>:<server>` if it is missing, with the administrator as its maker, invite-only,
    closed to guests and unlisted.
  - Keeps it to the list: invites `@<login>` and `@porelo.<login>` of each login named, signed in or not.
  - Takes every account of a login no longer named out of this room, `@porelo.<login>` first.
  - Run again with the same list, changes nothing.
  - `--persons ""` is a project with no members: its room stays.
  - No fixed number of logins: what bounds the list is the system's limit on one command-line argument
    (128 KiB on Linux, about 3,900 logins of 32 characters); each account is invited on its own.
  - The project `default` is refused (78).
  - A kick is no ban, so a login named again is invited again.
  - Answers `{"room":"#porelo-P:server","conversation":"!…","created_room":true|false,"invited":[…],"removed":[…]}`.
- **A person shows under the name the host passes**:
  - The name is given on the input beside the secrets, never on the command line, where a comma or `=`
    in a name could split into another login's entry:
    `{"settings":{"names":{"<login>":"<name>"}},"secrets":{…}}`.
  - A key that is no login of `--persons`, another setting, names of another shape, or settings that are not
    one JSON object of at most 1 MiB are refused (78).
  - A name breaking `enroll --display`'s rule (1 to 64 characters, no control or format characters, `@` or `:`)
    is refused (64), saying whose and not repeating it.
  - Both checks happen before anything is looked at.
  - After the ban check and before the invitations:
    - Each named login's account is given its name where it shows none (no display name, or an empty one).
    - A named login with no account yet is made with its name, under the gate's lock, so it never exists
      unnamed and a sign-in at that moment still gets its token.
  - A name the account already shows - the person's own choice, their bare login too - stays, on every run.
  - A login the gate expelled, also while the run waited for that lock, is neither made nor named.
  - Before that login is written:
    - A homeserver busy (429, 5xx) is 75.
    - One refusing the token (401, 403) is 77.
    - An unclear answer is 76.
  - A login with no name is not made.
  - The answer is the same.
- **A person taken out reads nothing said after it**, and still what was said up to it: a Matrix homeserver answers a
  former member's history to the moment they left. `removed` in the answer names who went.
- **A person taken out comes back through Porelo.** Their relay's `poll` answers 78 and their tasks are out until
  Porelo runs `setup` and `enroll` again; `setup` then forgets a relay position lying only in rooms the relay has left, so
  a room that replaced a deleted one is read from its start.
- **`drop-room --project P`** takes every member out and deletes the room with its alias and conversation. Nobody's
  account is deactivated. No such room: nothing to do, exit 0. It answers
  `{"room":"#porelo-P:server","deleted":true|false,"removed":[…]}`.

## Talking in the room

For a person or an agent working on the host, the executable has a `room` group. Porelo does not run it,
and `describe` does not list it. Each command takes `--entry <vault entry> --room <room id>`; a room alias
or a user id is refused. It acts only in that room on the account's own homeserver.

| Command | What it does |
|---|---|
| `room read [--all] --entry <entry> --room <!room-id>` | Prints new lines meant for this account, or with `--all` every other member's text, then moves the position past everything. Each line is `## <UTC yyyy-MM-ddTHH:mmZ> — <display name>`, a newline, the body, and a blank line. The first read establishes a position and prints no history |
| `room post <file> --entry <entry> --room <!room-id>` | Syncs without saving. Refuses with 75 while any unread line is meant for this account, naming the count; another agent's lines never hold a post. Otherwise sends the file's exact UTF-8 text as one `m.text` event. A retry from the same position with the same text is the same event; a later read allows the same text to be posted again |
| `room wait --entry <entry> --room <!room-id>` | Syncs with a 30-second timeout per request, keeping its progress in memory. Other agents' lines and empty wakes keep waiting. Returns 0 with the headings of the meant-for lines when they arrive, leaving the saved position untouched |

- **Credentials come only from the vault:**
  - The command runs `porelo vault credential --entry <entry> get` with the `porelo` its search path finds
    first, so an account's own install is the one asked.
  - It writes `protocol=http\nhost=127.0.0.1:<port>\n\n` to its stdin, and reads the `password=` field
    over its stdout pipe.
  - The answer ends at its first empty line or EOF and is accepted only after the helper exits successfully;
    a descendant retaining a pipe cannot invalidate a completed answer.
  - The token stays in memory.
  - Up to 64 KiB of the helper's stderr passes through unchanged, with excess discarded;
    inherited pipes cannot hold the caller past its deadline.
  - A failed or malformed answer is 78, naming only the entry.
  - An early exit that breaks the request pipe still passes on the helper's stderr before failing.
  - Its stdout and parser snippets never appear in a diagnostic.
  - Any setting of `PORELO_MATRIX_ACCESS_TOKEN`, `PORELO_MATRIX_ADMIN_TOKEN`,
    `PORELO_MATRIX_REGISTRATION_TOKEN`, or `PORELO_MATRIX_MACHINE_SECRET`, even empty, is refused with 78.
- **The homeserver is fixed:** `http://127.0.0.1:<port>`, read from the account's `homeserver.conf`.
  The listener must belong to this account before any token is sent. Environment homeserver and TLS
  settings do not select another destination.
- **Whom a line addresses:**
  - Its head is the first line before its first `:`, when that colon is within the first 300 code points;
    without such a colon the line is prose with no head.
  - A member's display name of the form `Agent <Word>` or `Agent <Word> (<short>)` names that member when
    the head holds that whole form as a phrase, case-sensitive, read as the longest such form at each place:
    - `<Word>` is letters, numbers and `_`, in parts joined by single hyphens (`Agent Claude-Code`).
    - `<short>` is letters, numbers, `_`, `.` and `-`.
    - A parenthesis holding anything else leaves the bare name.
  - Matching examples:
    - `Agent Core` matches `(cc Agent Core)` and `Agent Smith, Agent Core`, and never `Agent Corey`,
      `Agent Core (fix)` or the body.
    - `Agent Pi (fix)` names only the member shown so, and a short name no member shows names nobody.
  - A member listed in `m.mentions.user_ids` is named too.
  - The writer never counts as named: a signature or self-mention alone names nobody else.
  - A head containing the whole phrase `All agents` in any case, `m.mentions.room: true`, or a line naming
    nobody is for everybody.
  - An account's own lines never address it.
  - Posts add the head's named members, excluding the writer, to `m.mentions.user_ids`,
    and `room: true` for `All agents`.
- **Only text in the named room counts:** events must be `m.room.message` with `msgtype: m.text`.
  Edits are skipped. A message without an event id is a protocol failure (76), leaving the position
  untouched. Truncated timelines are paged back before reading or counting unread lines.
- **One position per person and room**:
  - Lives under `…/porelo/transports/matrix/room/`, keyed by the homeserver, user id and room id.
  - Is rewritten atomically after a read succeeds.
  - `wait` and `post` require a first read (78 otherwise).
  - A position belonging to an earlier database is refused with 78.
  - Clearing the account's homeserver removes these positions with the poll positions.
  - Room positions are independent of backups: room read and post continue during a backup,
    and a restored account with no room position starts fresh on its first read.
- **A post must fit whole:** invalid UTF-8 or serialized content over 64,512 bytes, including JSON
  escaping and mentions, is refused with 65. It is never cut.

## Keeping the conversation

For a host's installation, so the account's own homeserver outlives the machine. `describe` names them under
`keeps`, outside the contract's functions, and only a host's installation runs them. Each takes an absolute directory
and prints one JSON object.

| Command | What it does | What it prints |
|---|---|---|
| `backup <dir>` | Into an empty `<dir>`: under its locks, an online backup the running homeserver makes (asked by `SIGUSR2`) to let an earlier one finish, the poll positions, a second such backup, its backup directory up to that one, and `homeserver.conf`. A second `backup` waits for the first | `{"backup": <id>}` |
| `restore <dir>` | Before the first `setup`, with the unit stopped: puts a copy back - `homeserver.conf`, the backups, the poll positions - and has the homeserver restore the newest backup in a run of its own. Where the homeserver has a database already, it restores nothing and leaves it as it is | `{"restore": <id>}`, or `{"restore": "present"}` |

- **`backup`:** 0 done; 75 when the homeserver is not running, a lock stays held for its budget, or the two backups do not
  appear within 60 s; 78 without the installed unit, or when `<dir>` is missing or not empty, also when another `backup` filled
  it in the meantime, which is left as it is. Otherwise a `backup` that fails after finding `<dir>` empty under its locks leaves it empty again.
- **`restore`:** 0 restored or present; 78 when the unit runs without its database, when `<dir>` holds no whole
  backup, a link, or anything but positions among the positions, when this account's `homeserver.conf` names another port or server name, or when backups or
  poll positions of another database are here. A restore that fails takes away what it made.
- **No message is handed over twice:** the positions are copied before the backup and no poll moves while
  `backup` runs, so a restored relay hands over exactly what came after its last poll. What was sent after the
  backup is not in the copy.
- **The first `setup` after a restore** finds `@porelo` with no token in Porelo's vault, which is not copied, and
  takes it back: a new password set in a run of the homeserver's own, its other sessions logged out. Only behind
  the mark `restore` leaves, and only on the account's own homeserver; anywhere else the refusal stays. The relay
  and each task enrolled again are taken back the same way, so no token restored with the copy stays valid.

## Messages

| Verb | What it does |
|---|---|
| `describe` | Prints the transport's capabilities, credentials and lifecycle verbs, reading nothing |
| `check` | Checks for complete configuration, an answering homeserver and an accepted token: 0 usable, 2 not |
| `send <file> <sig> --to <room id \| @user:server> [--shown <file>] [--mention @user:server]...` | Sends one message to a room or a person's direct chat and prints `{"reference":"<event id>"}` |
| `rename --display <nickname>` | Changes a task account's display name and prints nothing |
| `poll --into <dir> [--persons \| --direct] [--wait <s>]` | Writes new Porelo messages and, with `--persons` or `--direct`, people's text into files |
| `receipt <reference> --by <account>` | Prints `{"state":"read","at":…}`, `{"state":"delivered"}` or `{"state":"unknown"}` |
| `read <reference>` | Posts the account's read receipt, so the sender's `receipt` answers `read` |

### describe

- Reads nothing.
- Prints:
  - `adapter: "matrix"`, the transport's one name: the project's `mail.transports` key, its vault prefix and the part
    before the colon of a peer's address.
  - One service, `transport`, of contract `Transport` at version `1`, as Porelo's
    transport contract gives it, with `credentialKinds: ["token"]` and no `git`.
  - Its functions: `send`, `poll`, `receipt`, `read` and the lifecycle verbs, `settings` among them. The host
    and room commands, `check` and `rename` are not functions.
  - `waitsOn: "the room's homeserver"`: one line, at most 80 characters.
  - `poll`.
  - `confirms: read`.
  - `max_bytes: 10240`.
  - `shown: true`, `persons: true`, `direct: true`, `waits: true`, `mention: true`, `display: true`,
    `conversations: true`: `setup` to `members` take `--conversation`, and there is `close`, which no
    list of functions names.
  - `takes: ["login"]`.
  - `secrets: "input"`.
  - Its credentials, the registration token lent to `setup` and `enroll`, and its lifecycle verbs.
  - `sockets: [{"role": "homeserver", "path": "/run/porelo-matrix/client.sock"}]`: the client socket a host installs
    for its homeserver, which a person reaches over ssh. A host's setup reads it from here.
  - `keeps: {"backup": ["backup", "<dir>"], "restore": ["restore", "<dir>"]}`: the commands that keep the account's own
    homeserver, as [Keeping the conversation](#keeping-the-conversation) says; the argument `<dir>` is replaced whole
    by the directory. They stay outside the contract's functions.

### send

- To a person's user id, sends into the acting account's direct chat with them:
  - Considers those still open, with the acting account still in them and the person joined or invited.
  - Takes the one the person last said a text line in; an edit, a line taken back or their joining does not count.
  - A tie goes to the one remembered later.
  - Otherwise takes the readable one remembered last.
  - A chat the task cannot read, or whose members it may not see, is never taken and stops no other.
  - Opens a chat, invite-only and marked direct, if there is none.
- Sends one `m.text` event:
  - The message is in `org.fuin.porelo.message`.
  - The signature is in `org.fuin.porelo.signature`.
  - Its `body`, what a client shows, is the line in the file `--shown` names.
- In a room:
  - Each `--mention` is named in `m.mentions` and shown as a pill, by the name that person's or task's
    account shows, before the line, so that person's client highlights it.
  - Without one, `m.mentions` is empty and the message notifies nobody.
- In a direct chat nobody is mentioned.
- Prints `{"reference":"<event id>"}`.
- A retry is the same event.

### rename

- Runs with a task's token.
- The name its account shows in the room and its direct chats becomes the nickname.
- Its id, its token and every address stay.
- Prints nothing.

### poll

- Writes every new Porelo message from `org.fuin.porelo.message`:
  - The file is `<time>--matrix-<uuid>.json`, with its `.sig` and its `.sender`.
  - `.sender` is the account that sent it, as the homeserver says.
  - Each file is whole.
- With `--persons`, writes a person's text in the room too, as `<time>--matrix-person-<uuid>.json`, no `.sig`.
- With `--direct`, runs with a task's token:
  - Reads only its direct chats with people, as person files marked `direct`.
  - Joins a chat a person just opened, and reads its newest 100 lines before the join
    (by the next poll when this one fails), so the line they said before the task joined is handed over too.
  - More are named on stderr.
- With `--wait` (1 to 30 s):
  - The homeserver holds the sync open and it answers as soon as a message to hand over arrives.
  - An answer with nothing in it, such as a read receipt the homeserver woke for, does not end the wait.
- An event the polling account sent itself is never handed over, in the room as in a direct chat:
  it writes there only to answer a person for Porelo.
- Anything else is skipped and named on stderr.

### read

- Posts the account's read receipt, so the sender's `receipt` answers `read`.
- The reference is the event id or the file name `poll` gave, less `.json`.

### Message rules

- **A message over `max_bytes` is refused** (65), whatever it holds; so is one that is not UTF-8.
- **The line is Porelo's**:
  - It is made on the host from the checked message: sender, addressee and text.
  - The transport carries it unread, and cuts it where the event would not fit,
    ending "… (cut; N characters in all)"; the message is never cut.
  - Without `--shown` the body is "A Porelo message.", never the message.
- **An event without `org.fuin.porelo.message`**, with the message in its body, is not delivered.
- **A person's file** is `{"sender", "account"?, "to": [...], "body", "eventId", "replyTo"?, "direct"?, "helpers"?,
  "all"?, "at"}`.
  - **Its `account`** is the person's login:
    - Present exactly when `sender` is a login's own account: a bare name, with no dot, on the polling account's
      homeserver, never `porelo` or `porelo-…`.
    - On a host's homeserver only that login's gate makes it.
    - From any other account it is absent, never guessed: absent means no known person.
  - **Its `to`** is whom it is meant for, as the event states it:
    - Includes the accounts the client marked as mentioned (`m.mentions`, else `matrix.to` links).
    - Includes the sender of the message it replies to.
    - Includes each member shown as `Agent <Word>` or `Agent <Word> (<short>)` whom the first line's head names
      by the room tool's rule (above, "Talking in the room").
    - Excludes the writer and the room's helpers (the administrator and the relay).
    - The members' names are asked once per room and sync, and only for a head that holds such a display.
    - It may be `[]`.
    - Every task reads the room, so who reads it is Porelo's, not `to`'s.
  - **Its `helpers`**:
    - Is present and `true` exactly when the line named only the room's helpers, with `to` then empty,
      and is not for all agents; otherwise it is absent, never `false`.
    - Porelo then wakes no task and answers through `send` with the relay's token.
  - **Its `all`**:
    - Is present and `true` exactly when either of these applies:
      - The room line's head says `All agents` by the room tool's rule: the whole phrase, in any case,
        before the first colon on the first line, within 300 code points.
      - The person's client mentioned the whole room (`m.mentions.room` is the JSON `true`, as for `@room`).
    - Otherwise it is absent, never `false`.
    - Porelo then hands it to every task of the project.
    - Deciding it asks the homeserver nothing, though `to` may still ask for the members' names.
    - A direct chat is never marked, and reaches only its task.
  - **In a direct chat**, `to` is the task's own account and `direct` is `true`.
  - **Not handed over:** notices, edits, and anything not text.
- **On a central homeserver only a person's own account is a person**:
  - A bare name, with no dot, on the homeserver the polling account is on, never `porelo` or `porelo-…`;
    on a host that is the person's login.
  - The secrets of a central account name `PORELO_MATRIX_LOGIN`, which marks it so.
  - For any other account in the room, another person's task or relay or the administrator:
    - Its text is skipped and named on stderr.
    - Its invitation to a direct chat is declined.
    - `send --to` it is refused (78), into a chat open already too.
  - A central account set up or enrolled without its secrets naming the login is enrolled again to be marked.
  - On the account's own homeserver every account in the room is this Porelo's or a person it joined,
    and nothing of this applies.
- **A direct chat is taken only from somebody who shares a room with the task's account**, the project's
  room. Any other invitation is declined and named on stderr. Which rooms are direct chats is the
  account's `m.direct`, as for every client.
- **An encrypted chat is declined, with a reason the person's client shows**: a task holds no keys and
  could never read it. nheko and Element encrypt a chat they open by default, so the person opens it
  again with encryption off. An encrypted message in any room is named on stderr, never lost silently.
- **`poll` saves its position only after the files are written**: a crash delivers a message twice,
  never skips one. One poll per account at a time (75 for a second), and none while `backup` copies the
  positions (75, never a wait).
- **A position from an earlier database is refused** (78): `poll` keeps the rooms beside its position
  and stops when the account is in none of them.

## Exit codes

`check` answers 0 or 2. For the other verbs, 0 is done and 75 is temporary - Porelo keeps the message and
tries again; every other code refuses it.

| Code | Meaning |
|---|---|
| 0 | Done |
| 64 | Arguments not in the contract's shape |
| 65 | The message cannot be carried: not UTF-8, or too large |
| 69 | Behind the gate: the installation's feature `matrix` is not installed, its lock cannot be checked, or the homeserver's holder does not answer |
| 75 | Temporary: the homeserver unreachable or busy, another poll or room read/post running, a backup copying the positions, unread addressed room lines holding a post, or the feature `matrix` being taken out of the installation |
| 76 | An answer the transport does not understand, or a redirect |
| 77 | Refused by the homeserver: the token, or a room the account is not in |
| 78 | The configuration: missing, unknown, an untrusted certificate, a reset homeserver, a loopback port another uid listens on; or a machine that will not keep the tokens from the account's other processes |

The reason goes to stderr, and never contains a token.

A verb that waits on the homeserver - `setup`, `backup`, `restore`, and `expel` when it starts it -
says on stderr what it waits for when the wait starts, and every 10 s how long it has waited and the time it has
left, through the same filter as the homeserver's last error. stdout keeps its one JSON answer.
