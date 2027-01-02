# The transport

`porelo-message-transport-matrix` is a program Porelo runs on the host, over files. It carries a message the
filter let through into a conversation's room on this machine's homeserver, behind its gate, and brings the room's
messages back for Porelo to deliver. No verb for a project starts, makes or clears a homeserver: the homeserver is
what the machine's homeserver account runs. It never reads a message: what may pass is the filter's, and who gets what is
Porelo's.

What Porelo and any transport agree on - the command lines, the documents, the form of stdin and the exit codes - is
[the contract Transport](https://github.com/porelo-ai/porelo-contracts/blob/main/doc/transport.md).
This page holds what is this transport's own, for whoever works on it.

## Configuration

On stdin, never from an argument, in the contract's form: `settings` and `secrets`. This transport's `describe` says
`"secrets": "input"`.

- **None of the secrets is in the environment**, which the kernel shows in `/proc/<pid>/environ` from the moment of
  `exec`, before the transport can make itself unreadable.
- **A lifecycle verb without `settings`** has empty settings.
- **Reading stdin:**
  - The lifecycle verbs, `settings`, `check`, `send`, `poll`, `read`, `receipt` and `rename` read to its end,
    at most 1 MiB, before the first step, so a stdin left open makes the verb wait.
  - A terminal on stdin is not read: there a person runs a verb by hand, with the environment.
  - `describe`, `room`, `homeserver-token`, `gate`, `hold`, `backup` and `restore` read nothing there.
  - `expel` reads only `secrets`.
- **No mixing:**
  - With `secrets` on stdin, no `PORELO_MATRIX_*` variable of the environment is read, not even one stdin lacks.
  - A key of `secrets` that does not start with `PORELO_MATRIX_`, a value that is not a string, a key twice,
    or another shape is refused (78; `check` answers 2), naming the key and never the value.
- **Bare settings and environment secrets**, as a person who runs a verb by hand gives them, are taken too:
  - Anything on stdin but an object with `settings` or `secrets` is treated as bare settings for a lifecycle
    verb and ignored by the others, and leaves the environment as it is.
  - An object with either beside any other key, or that does not parse strictly, is refused (78),
    with where it broke and never what.

The keys, on stdin or in the environment when secrets are passed there:

| Variable | What |
|---|---|
| `PORELO_MATRIX_HOMESERVER` | The homeserver's URL: `http` on this machine's loopback, or `unix:<absolute path>` for a Unix socket; any other, `https` among them, is 78; with no user-info, query or fragment (78), and no message shows them |
| `PORELO_MATRIX_ACCESS_TOKEN` | The account the transport acts as: a task's, or for `poll` the conversation's relay |
| `PORELO_MATRIX_LOGIN` | The person's login in a conversation behind the machine's gate. Set, `poll` takes only a person's own account for a person; a `poll` on the gate whose secrets name no login is 78 |
| `XDG_STATE_HOME`, else `HOME` | From the environment, in either way: where `poll` keeps its position: `…/porelo/transports/matrix/`; people's room positions are under `room/` |

- **Unix sockets speak HTTP/1.1**, with `Host: localhost`:
  - Socket file permissions guard access, and TCP listener ownership is not checked.
  - A project's `unix:` homeserver is a host's gate and is handed no registration token.
  - Only `gate --prepare` sends the gate's own homeserver its token, over a socket whose listener it checks.
  - An unreachable socket is temporary (75), as an unreachable TCP homeserver is.
  - `setup` answers the socket's path in `reaches`.
- **Names ending in `.localhost` are loopback**, as are `localhost`, `127.0.0.1`, and `::1`.
  A `*.localhost` URL connects to `127.0.0.1` on the same port without DNS; plain HTTP checks that
  listener's owner before sending a token, and there alone takes the caller's own client port, below. A name such as `foo.localhost.example.org` is remote.
- **An empty name, `.` or `..` is never put into an address:** where a verb only asks whether something is there, as for
  the message a person's reply names, the answer is that it is not; elsewhere the verb ends with 76, nothing sent for it.
- **No redirect is followed** (76), so the token reaches no other server.
- **A plain-`http` loopback port another uid listens on is 78**, before any request, so no other account of the
  machine receives a token: the caller's own uid must hold the listener, or it is the caller's own client port.
  - One port held by uid 0 is taken: under a `*.localhost` name, `127.0.0.1` at the port that the installation's
    drop-in for the caller's own account names (`doc/homeserver-details.md`).
  - Any other port uid 0 holds, another person's client port among them, is 78, and so is a port that two persons'
    drop-ins name.

### Time limits

`--limits <line>`, before the verb, carries Porelo's four time factors in the limits line of Porelo's
`doc/limits.md` (`services=1.0,machines=1.0,polling=1.0,retries=1.0`); every verb takes it, and without it all
four are 1.0. A line that breaks its grammar is 64 with `--limits: <what is wrong>`, before anything is done.

- **`services`**:
  - Each answer from the homeserver: 10 s to connect, 60 s per request.
  - The admin room's answer: 20 s.
  - The vault's credential for `room`: 10 s, 1 s to read it.
  - The gate's request: 2 minutes; its login token: 120 s.
  - The gate's own connection to the homeserver: 10 s to connect; 60 s for a whole password login; for a request it
    passes on, 60 s until the answer starts, longer by the `timeout` a sync asks for (at most 5 minutes), and 60 s
    between two parts of it. An answer that stops there ends with the connection, and nothing is appended.
  - The wait before a request is tried again: 1 s, growing to at most 60 s.
  - A backup waiting for the other runs' locks: 180 s; `clear` waiting for the relay's poll: 45 s.
  - One probe of a starting homeserver: 2 s.
  - A request's limit, a backup's wait for the locks and `clear`'s wait for the poll never drop below 45 s,
    the longest held sync and a margin, so a small factor cannot cut off `poll --wait` or `room wait`,
    nor give up on a poll still holding its sync.
- **`machines`**: the homeserver's start (180 s), its backup (60 s), a `podman run` (300 s) and gathering
  why a start or a run failed (4 s, 3 s).
- **`polling`**: how often the admin room (250 ms), a lock (250 ms, 100 ms), a backup (100 ms) and a starting
  homeserver (200 ms) are looked at again.
- **`retries`**: the rounds of `expel` (5) and the tries of a request (4).

The held sync itself (`poll --wait`, at most 30 s, and `room wait`'s 30 s) follows no factor, nor does the unit's
`TimeoutStartSec`, which a systemd drop-in sets.

### Requests tried again

- **A read is tried again** when the connection is lost or the homeserver answers 5xx, up to 4 tries, after the wait it
  asks for at least. All tries and waits of one request keep the 60 s of a single one. Over TCP, the JDK's own client
  may ask once more within a try whose connection ended before any answer.
- **So is a write whose second try changes nothing more**: an event, by its transaction id; a room's state, a display
  name, account data and an account set to a value; joining and leaving a room; and a receipt.
- **Any other write is sent once, and looked up** when its answer is lost or a 5xx: a room by its alias, taken only when
  it is this gate's own; an account by signing in with its password; an invitation and a kick by the membership; the end
  of all sessions by the token, which the homeserver must no longer know. What had taken effect is one line on stderr,
  and the verb goes on. Signing in and logging out one session are sent once without a look-up.
- **Never tried again:** a request that ran into its time limit, one answered 429 - the verb ends with 75 at once and
  names the wait -, a sync the homeserver holds open, and a person's request that the gate passes on.
- **Each failed try that another follows is one line on stderr**: method, path without its query, number, duration, what
  the homeserver said or why the connection failed, and the wait. The last failure is the verb's own error. `poll`
  writes these lines only when it fails, since Porelo takes any line of a `poll` for something to report.

### Telemetry

Where a host has a telemetry collector, each run of a verb is one span named by the verb, in the trace of the Porelo
that started it, over one client span for each request to the homeserver.

| Variable | What |
|---|---|
| `TRACEPARENT` | The caller's trace, which the verb's span continues |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | The collector's address; without it, one on `http://127.0.0.1:4318` is used where it answers |
| `OTEL_SDK_DISABLED` | `true` records nothing and asks no collector |

They are read from the environment alone, as the process was given it, before any secret on stdin.

- **Recorded of a verb:** its name (`unknown` for one the transport does not know), its exit code, and a fixed word
  for a failure.
- **Recorded of a request:** its method and route as the Matrix specification writes it, such as
  `/_matrix/client/v3/rooms/{roomId}/send/{eventType}/{txnId}`, the host and port, the status, the time and the bytes
  of both bodies. Over a Unix socket the host is `localhost`, with no port and never the socket's path. The wait for a
  starting homeserver is one request, however often it tries.
- **Never recorded:** a token, a room, a user, an alias, an event or transaction id, a query, a body, a full address,
  or a text of the homeserver.
- **Nothing is recorded, and no collector asked,** by `describe`, `settings`, `gate` (with `--prepare` too), `hold` and
  `room wait`, nor by `check`, `send`, `poll`, `receipt`, `read` and `rename` where the homeserver or its token is not
  configured (78).
- **A verb never depends on a collector:** its output, files and exit code are the same without one, and its end waits
  at most 500 ms for one that does not answer.
- **`podman` and `systemctl`** get neither the trace nor these variables; the `porelo` that `room` starts gets the
  environment as it was given.

## The lifecycle

Porelo runs these to make a project's conversations. Every verb but `clear` and `settings` acts in one conversation and
needs `--conversation N` (64 without it); `clear` acts in all of a project's conversations.

`setup`, `enroll`, `join`, `part`, `members`, `close` and `settings` also take `--loopback-only`, for an offline
project, which the contract does not have.

### settings

- It reads no environment. Every finding comes at once, in the order of the keys, and `refused` and `warnings` are
  both printed, empty where there is none.
- With `--loopback-only`, a homeserver that is not loopback, the socket that no `homeserver` means among them, is one
  of the findings.
- `instance` is printed where nothing is refused:
  - `own` for this machine's homeserver behind its gate, where the settings name no homeserver or its socket
    `/run/porelo-matrix/client.sock`. Porelo finds an account's secrets by this name, so it never changes: under
    another one the homeserver refuses every account that already has a conversation.
  - `unix:<path>` for another gate socket the settings name.
  - `http://<name>.localhost:<port>/` for a gate under `.localhost`, the name in lower case and port 80 written out
    where none is named, so one gate spelled two ways gives one value.
  - A value over 128 characters is given as `sha256:` and the hex digest of that form.
- `feature` is `matrix` where `instance` is `own`, and absent for every other draft. porelod holds that feature while it polls or
  enrolls in a conversation there.

### A conversation

`--conversation N` names a conversation within the project, such as a plan's: a room of its own with a relay of its
own for each login, apart from every other conversation. A name outside the contract's form is a usage error (64).

- **Only on the machine's homeserver behind its gate.** Settings that name no homeserver mean the one at
  `/run/porelo-matrix/client.sock`; where that socket is missing the verb ends 78 naming the feature `matrix`. Any
  other homeserver is refused (78). The project may be `default`.
- **`--loopback-only`**, for an offline project: a homeserver that is not loopback, the socket among them, is
  refused (78) before any request; a gate under `*.localhost` passes.
- **The login:** `--login L` is needed, or `PORELO_MATRIX_LOGIN` kept from `setup`; an option that differs from the
  kept login is refused with 78.
- **Names:** the room is `#porelo-P+N:<server>`, the relay `@porelo-relay-P+N.<login>`, a task `@<T>.<login>` and the
  login's provisioning account `@porelo.<login>`. No project's and no conversation's name holds a `+`.
- **A gate that does not know conversations** ends the verb with 78 and says so.

### setup

- Registers or signs in `@porelo.<login>` through the gate, its password derived from the person's secret; the first
  `setup` makes that secret.
- Has the gate make the room, invite-only and unlisted, with `@L` and `@porelo.L` as its only members, joins it, and
  admits the relay. Run again it keeps all of it.
- A conversation that has ended, and one this login is not in, are refused (78). Only where Porelo kept no secret of
  the person yet, `setup` answers not admitted instead, so the secret it made is not lost.
  - The same where a first `setup` cannot learn whether the login's account was made: `account` then holds the secret
    and the login without a token, stderr says why, and the next `setup` with that secret signs the account in.
    Until then every other verb of a conversation ends with 78, and `clear` with 0, since nothing else was made.
- A room somebody else made under the conversation's alias is left alone and refused (78), the reason naming its maker.
  A first `setup`, where Porelo kept no secret of the person yet, answers not admitted with that reason as `refused`.
- A login let in by `join` runs `setup` itself before it enrolls its tasks.
- `account` holds `@porelo.<login>`'s token as `PORELO_MATRIX_ADMIN_TOKEN`, the person's secret as
  `PORELO_MATRIX_MACHINE_SECRET`, and `PORELO_MATRIX_LOGIN`.
- Admitted, it also prints:
  - `secrets`: the relay's environment, for `poll`, with `PORELO_MATRIX_LOGIN`.
  - `conversation`: the room id.
  - `reaches`: the socket's path, or `host:port` for a gate under `.localhost`.
- Not admitted, `address` is `@porelo.<login>:<server>`, absent where the account is not known to stand, and there are no `secrets`, `conversation` or `reaches`.
  `refused` is there only for somebody else's room, which no later `setup` changes.

### enroll

- Enrolls `@<T>.<login>`, invited by `@porelo.<login>`, its password derived from the person's secret.
- `T` is `porelo-P-<task>`, as `members` reads a task; any other name is refused (78) before anything is made.
- The account is shown as the nickname `S` (1 to 64 characters, no control characters, `@` or `:`), or else as `T`.
- Enrolled again with another nickname, it is renamed, its id kept.
- A task in or invited to another of Porelo's rooms is refused (78) and left as it is, with its token: a task is in
  one conversation.
- A conversation that has ended is refused (78).
- `secrets` is the task's environment, with `PORELO_MATRIX_LOGIN`, and `address` its user id.
- `leaves` is always true: `retire` takes the account out of the room and frees its name.

### retire

- `@<T>.<login>` leaves the room and logs out every session, so the name can be used again.
- It acts with the task's token it is handed, and signs in, once, only where the homeserver no longer knows that token.
  A sign-in refused by the homeserver's limit is 75 and leaves the account as it was; run again, `retire` finishes.
- `T` follows `enroll`'s rule (78 otherwise). No such account: nothing to do.
- One in another of Porelo's rooms is refused (78) and left as it is.

### join

- `join --person X`, by a login that is in the conversation, invites `@X` and `@porelo.X`, a login of this machine,
  where they are not in or invited already. A person signs in with their own login, so no password, token or display
  name is set.
- X may be the login itself, which `setup` invited: the first sign-in with "Your login on this host" makes the
  account, and the invitation stands.
- A conversation that has ended is refused (78).
- No task can let anybody in.
- `user` is `@X:<server>`, `room` the room's alias, and `shown` says to sign in with "Your login on this host" and
  accept the invitation.
- `loopback` is true where the homeserver is a loopback name; its `port` is 80 where the address names none.

### part

- `part --person X`, by the login that made the conversation, takes every account of X out of its room.
- It refuses the login itself (78), and takes `--login L`, which Porelo never passes.
- `removed` is `@X:<server>`.

### members

- Says who is in the conversation's room, and changes nothing:
  - No join, leave, invite, kick or profile write.
  - No file written, no session logged in or out.
- Reads the room as the login:
  - The room must be invite-only with guests forbidden and hold the conversation's relay
    `@porelo-relay-P+N.<login>` joined, else 78.
- Only members joined or invited count, each once.
- Each `kind` is read from the id alone, helpers first:
  - `@porelo`, `@porelo.<login>` and `@porelo-relay-…` on the room's server are `helper`.
  - `@porelo-P-<task>.<login>` is a `task`.
  - A `person` follows the rule below, "In a conversation only a person's own account is a person".
  - Any other name, or another server's after the id's first `:`, is `other`.
  - An id outside Matrix's syntax (printable ASCII, at most 255 bytes) is left out.
- `shown` is the member's display name in the room with control and format characters removed,
  cut to 64 code points, or the id when nothing is left.
- A missing room and a room the login is not in answer an empty list under the room's alias.
- The members are ordered task, person, helper, other, then by `shown` and `id`.
- Before `setup`, with no secrets from it yet, the list is empty and `room` absent.
- The login is checked first (78 as for every verb).
- A homeserver naming no room for an alias is 76; exit 0 in all the others.

### close

- Ends the conversation for good: nobody writes, invites or changes anything in it any more.
- Its people stay and read all of it; the relays leave and their accounts are deactivated.
- Only the login that made the conversation closes it.
- While a task is in it, `close` is refused (78) and changes nothing.
- `closed` is the room's alias.

### clear

- `clear --project P` reaches the homeserver the settings name, or, where they name none, the gate Porelo kept from
  `setup`:
  - This login's relays and tasks in the project's conversations leave their rooms and log out every session, so
    their names can be used again.
  - The relays' poll positions are forgotten.
  - Every conversation's room stays standing and is named in `kept`: what was said there is archived nowhere, and its
    people stay and read it.
  - `@porelo.<login>`, people and other logins' accounts stay.
  - An account in another of Porelo's rooms too stays active there and is named in `kept`.
  - A relay or task that cannot be taken out is 78, after the others, and named: its token may still be valid.
  - Where the homeserver no longer knows the token of `@porelo.<login>`, `clear` signs that account in once with its
    password, takes the relays and tasks out, and ends that one session again. A sign-in refused by the homeserver's limit
    is 75, one refused for the password 78: the relays and tasks are left, and their tokens stay valid.
  - A login the gate says is expelled, or whose account does not exist, was let go already: `clear` ends 0 and says so
    in `kept`. One the gate refuses for another reason is 78: its relays and tasks are left, their tokens valid.
- Where Porelo passed no secrets from `setup`, or what it kept names no gate, nothing is done and `kept` says why.
- A homeserver not reached is 75.

### The installation's feature behind the gate

On a machine whose installation carries the feature `matrix`, the homeserver behind the gate is that feature, and a
removal of it is refused while anybody holds its lock `/run/porelo-features/matrix.lock` (Porelo's feature locks).

- **`setup`, `enroll`, `retire`, `join`, `part`, `clear`, `members`, `close`, `expel`, `backup` and `restore`, run in
  the homeserver's account, hold the feature for their own run**: a shared `flock` taken without waiting before
  anything reaches the homeserver, with no record. While a removal holds the lock they end 75 saying the feature is
  being taken out; without the lock file they end 69. In any other account the gate holds it for them.
- **The gate holds it for each request** and answers 503 `M_UNAVAILABLE` while the feature is being taken out or
  not installed, before the request reaches the homeserver.
- **`restore` first asks the homeserver's holder to hold** and does not start (69) when it does not answer; after it
  the holder counts again. The gate asks the holder to hold before it makes a conversation's room, and makes none when
  it does not answer.
- **A gate configured with the homeserver's loopback port open is refused:** where `homeserver.conf` names gate mode
  (`PORELO_MATRIX_GATE=1`) with `PORELO_MATRIX_INNER_PORT=8008` or no inner port, that port reaches the homeserver
  past every rule of the gate. These verbs, run in the homeserver's account, `expel` and `hold` then end 78, and the
  gate forbids every caller (403), until `gate --prepare` closes the port and the homeserver's unit has started again
  from the closed file. Rooms, accounts and the administrator's token stay.

### Lifecycle settings and rules

- **Settings:**
  - `homeserver`, the only setting: this machine's homeserver behind its gate, as `unix:<absolute path>` or
    `http://<name>.localhost[:<port>]`, written the one way: a socket path with no empty, `.` or `..` element, a
    name of lower-case letters, digits and inner hyphens, a port from 1 to 65535, and no path. Without it, a
    conversation is kept at `/run/porelo-matrix/client.sock`. Any other address, `https` and loopback `http` among
    them, a URL with user-info, a query or a fragment, is refused with 78, and no message shows it.
  - Any other key, `room`, `ca_file` and `tls_verify` among them, is refused (78).
- **The printed `secrets` from `setup` and `enroll` name `PORELO_MATRIX_LOGIN`**, so an inherited value never
  outweighs what the project configured.
- **Run again, each keeps what exists.** `part` twice is harmless: the second prints `{}`. `retire` twice
  is harmless, and so is `clear`: it says what it removed and what it could not, with why, exits 0,
  and the second time finds nothing. Porelo removes its own entries for the transport beside it.
  A project cleared can be set up again.
- **A `setup` or a `clear` that ended on a lost answer finishes when it is run again**, with no second room or account.
  - Porelo's token of an account belongs to one device, `PORELO`, so one sign-in there makes a new token and ends the
    last; the account's other devices are deleted with its password. A homeserver allows an account few sign-ins in a row; where it refuses one, the last token stays valid.
  - `clear`, and a `retire` without a valid token, sign in so before the account leaves its room: a run cut short leaves
    either a member, which the next run finds, or one session whose token nobody keeps.
  - A `retire` with a valid token leaves the room before it ends the sessions. Cut short between the two it has failed,
    and the next `retire` ends them; a `clear` finds accounts by their membership, so it does not.
- **A conversation's login** (`--login L`):
  - A login begins with a lower-case letter, contains only lower-case letters, digits and `-`, has no dot,
    and is at most 32 characters.
  - `porelo` and names starting with `porelo-` are reserved.
  - Every other value is refused with 78, naming the rule.
  - The gate registers by the dummy stage, and a homeserver whose challenge offers no dummy stage alone stops
    `setup` and `enroll` with 78.
  - `PORELO_MATRIX_MACHINE_SECRET` keeps its existing key and derives passwords for the login's accounts.
- **The conversation's room is checked:** it must be invite-only with guests forbidden; otherwise `setup`, `enroll`,
  `join`, `part` and `members` refuse (78).
- **Never a taken machine name:** a login's provisioning account with another password is refused (78).
- Project and task names use lower-case letters, digits and `. _ = -`; a person is named by their login, under the
  login rule above.

## Expelling a login

`expel <login>` is run by the host's helper as the homeserver's account, with the administrator's token
on stdin under `secrets.PORELO_MATRIX_ADMIN_TOKEN`. It is a host command, outside `describe`'s lifecycle.
It runs only where the homeserver stands behind its gate (78 otherwise, and 78 while the gate is configured with the
loopback port open), and reaches it only through its private socket (75 while nothing answers there).
It records a known login in `expelled-logins/<login>` beside `homeserver.conf` before deactivating
`@<login>:<server>` and every `@<name>.<login>:<server>`, `@porelo.<login>` first. Deactivation ends its
sessions and removes it from every room. The gate uses the record to refuse new registrations; a
returning person needs a new login because deactivated account names remain taken.

It prints `{"login":"…","known":true|false,"expelled":[…]}` with full account ids. Running it again exits 0,
with `known: true` and an empty `expelled` list once all accounts are gone. An unknown login, with no record
and no account, is left available and answers `known: false`. It needs and changes no registration
token. Accounts of other logins, including `@task.x-bob` when expelling `bob`, are never touched. Five rounds that
leave an account active end it with 75, so the helper tries again.

## Talking in the room

For a person or an agent working on the host, the executable has a `room` group. Porelo does not run it,
and `describe` does not list it. Each command takes `--entry <vault entry> --room <room id>`; a room alias
or a user id is refused. It acts only in that room on this machine's homeserver, through its gate's client socket
`/run/porelo-matrix/client.sock`; where that socket is missing it ends 78 naming the feature `matrix`.

| Command | What it does |
|---|---|
| `room read [--all] --entry <entry> --room <!room-id>` | Prints new lines meant for this account, or with `--all` every other member's text, then moves the position past everything. Each line is `## <UTC yyyy-MM-ddTHH:mmZ> — <display name>`, a newline, the body, and a blank line. The first read establishes a position and prints no history |
| `room post <file> --entry <entry> --room <!room-id>` | Syncs without saving. Refuses with 75 while any unread line is meant for this account, naming the count; another agent's lines never hold a post. Otherwise sends the file's exact UTF-8 text as one `m.text` event. A retry from the same position with the same text is the same event; a later read allows the same text to be posted again |
| `room wait --entry <entry> --room <!room-id>` | Syncs with a 30-second timeout per request, keeping its progress in memory. Other agents' lines and empty wakes keep waiting. Returns 0 with the headings of the meant-for lines when they arrive, leaving the saved position untouched |

- **Credentials come only from the vault:**
  - The command runs `porelo vault credential --entry <entry> get` with the `porelo` its search path finds
    first, so an account's own install is the one asked.
  - It writes `protocol=http\nhost=localhost\n\n` to its stdin, and reads the `password=` field
    over its stdout pipe.
  - The answer ends at its first empty line or EOF and is accepted only after the helper exits successfully;
    a descendant retaining a pipe cannot invalidate a completed answer.
  - The token stays in memory.
  - Up to 64 KiB of the helper's stderr passes through unchanged, with excess discarded;
    inherited pipes cannot hold the caller past its deadline.
  - A failed or malformed answer is 78, naming only the entry.
  - An early exit that breaks the request pipe still passes on the helper's stderr before failing.
  - Its stdout and parser snippets never appear in a diagnostic.
  - Any setting of `PORELO_MATRIX_ACCESS_TOKEN`, `PORELO_MATRIX_ADMIN_TOKEN` or
    `PORELO_MATRIX_MACHINE_SECRET`, even empty, is refused with 78.
- **The homeserver is fixed:** `unix:/run/porelo-matrix/client.sock`, the gate, which knows the caller by their
  login on the host. The environment's homeserver does not select another destination.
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
  - Lives under `…/porelo/transports/matrix/room/`, keyed by the homeserver's address, user id and room id. A
    position kept under another address, such as a loopback port, is not used: the first read through the socket
    establishes a new one.
  - Is rewritten atomically after a read succeeds.
  - `wait` and `post` require a first read (78 otherwise).
  - A position belonging to an earlier database is refused with 78.
  - Room positions are independent of backups: room read and post continue during a backup,
    and a restored account with no room position starts fresh on its first read.
- **A post must fit whole:** invalid UTF-8 or serialized content over 64,512 bytes, including JSON
  escaping and mentions, is refused with 65. It is never cut.

## Keeping the conversation

For a host's installation, so the machine's homeserver outlives the machine. `describe` names them under `keeps`,
outside the contract's functions, and only a host's installation runs them, as the homeserver's account. Each takes an
absolute directory and prints one JSON object.

| Command | What it does | What it prints |
|---|---|---|
| `backup <dir>` | Into an empty `<dir>`: under its locks, an online backup the running homeserver makes (asked by `SIGUSR2`) to let an earlier one finish, the poll positions, a second such backup, its backup directory up to that one, and `homeserver.conf`. A second `backup` waits for the first | `{"backup": <id>}` |
| `restore <dir>` | Before the homeserver's first start, with the unit stopped: puts a copy back - `homeserver.conf`, the backups, the poll positions - and has the homeserver restore the newest backup in a run of its own. Where the homeserver has a database already, it restores nothing and leaves it as it is | `{"restore": <id>}`, or `{"restore": "present"}` |

- **`backup`:** 0 done; 75 when the homeserver is not running, a lock stays held for its budget, or the two backups do not
  appear within 60 s; 78 without the installed unit, or when `<dir>` is missing or not empty, also when another `backup` filled
  it in the meantime, which is left as it is. Otherwise a `backup` that fails after finding `<dir>` empty under its locks leaves it empty again.
- **`restore`:** 0 restored or present; 78 when the unit runs without its database, when `<dir>` holds no whole
  backup, a link, or anything but positions among the positions, when this account's `homeserver.conf` names another port or server name, or when backups or
  poll positions of another database are here. A restore that fails takes away what it made.
- **No message is handed over twice:** the account's poll positions are copied before the backup and no poll of
  the account moves while `backup` runs, so a poll restored with them hands over exactly what came after it. What was
  sent after the backup is not in the copy.
- **The gate's administrator token is not in the copy:** `gate --prepare` refuses (78) an `@porelo` whose token
  `gate/admin-token` does not hold, so that file comes over beside the copy, mode 0600.
- **The unit is reached only through the user session the command is given:** `systemctl --user` and `podman` start
  from the command's environment alone, `PATH`, `HOME`, the locale, `TMPDIR`, the `XDG_*` folders and
  `DBUS_SESSION_BUS_ADDRESS`, never from what the transport's process inherited. Without an absolute
  `XDG_RUNTIME_DIR` the command ends 78 before it asks or changes anything.

## Messages

Porelo runs `describe`, `send`, `poll`, `receipt` and `read` as the contract says. Two verbs are this transport's own:

| Verb | What it does |
|---|---|
| `check` | Checks for complete configuration, an answering homeserver and an accepted token: 0 usable, 2 not |
| `rename --display <nickname>` | Changes a task account's display name and prints nothing |

### describe

What this transport answers in the contract's members:

- `adapter` is `matrix`: the project's `mail.transports` key, its vault prefix and the part before the colon of a peer's
  address.
- Its functions are `send`, `poll`, `receipt`, `read` and the lifecycle verbs, `settings` among them. The host and room
  commands, `check` and `rename` are not functions.
- `credentialKinds` holds `token`, and there is no `git`.
- `waitsOn` is `the room's homeserver`, `confirms` is `read`, `max_bytes` 10240, and `takes` holds `login`.
- `poll`, `shown`, `persons`, `waits`, `mention`, `display` and `conversations` are true.
- `setup` to `members` need `--conversation`, and `close` ends one.
- No credential is lent to a verb.
- `sockets` names the client socket `/run/porelo-matrix/client.sock` a host installs for its homeserver, which a person
  reaches over ssh. A host's setup reads it from here.
- `keeps` names `backup <dir>` and `restore <dir>`, the commands that keep the machine's homeserver, as
  [Keeping the conversation](#keeping-the-conversation) says.

### send

- Sends one `m.text` event:
  - The message is in `org.fuin.porelo.message`.
  - The signature is in `org.fuin.porelo.signature`.
  - Its `body`, what a client shows, is the line in the file `--shown` names.
- Each `--mention` is named in `m.mentions` and shown as a pill, by the name that person's or task's
  account shows, before the line, so that person's client highlights it.
- Without one, `m.mentions` is empty and the message notifies nobody.
- `reference` is the event's id. A `--to` that is no room id is 64.
- A retry is the same event.

### rename

- Runs with a task's token.
- The name its account shows in its rooms becomes the nickname.
- Its id, its token and every address stay.
- Prints nothing.

### poll

- Writes every new Porelo message from `org.fuin.porelo.message`:
  - The file is `<time>--matrix-<uuid>.json`, with its `.sig` and its `.sender`.
  - `.sender` is the account that sent it, as the homeserver says.
  - Each file is whole.
- With `--persons`, writes a person's text in the room too, as `<time>--matrix-person-<uuid>.json`, no `.sig`.
- `--wait` holds the sync for at most 30 s: a larger number is taken and held for 30 s.
- With `--wait`, an answer with nothing in it, such as a read receipt the homeserver woke for, does not end the wait.
- An event the polling account sent itself is there only to answer a person for Porelo.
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
- **In a person's file**:
  - **Its `account`** is the person's login:
    - Present exactly when `sender` is a login's own account: a valid login name (the rule at `--login L`, above)
      alone, on the polling account's homeserver.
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
  - **Not handed over:** notices, edits, and anything not text.
- **In a conversation only a person's own account is a person**:
  - A valid login name (the rule at `--login L`, above) alone, on the homeserver the polling account is on;
    on a host that is the person's login.
  - The secrets of a conversation's account name `PORELO_MATRIX_LOGIN`, which marks it so; a `poll` on the
    machine's gate whose secrets name no login is refused (78) before any request.
  - For any other account in the room, another person's task or relay or the administrator, its text is skipped
    and named on stderr.
  - A `poll` whose secrets name no login, on a loopback homeserver that is no gate, skips no account by this
    rule.
- **An encrypted message is named on stderr, never lost silently**: a task holds no keys and could never
  read it.
- **`poll` saves its position only after the files are written**: a crash delivers a message twice,
  never skips one. One poll per account at a time (75 for a second), and none while `backup` copies the
  positions (75, never a wait).
- **A position from an earlier database is refused** (78): `poll` keeps the rooms beside its position
  and stops when the account is in none of them.

## Exit codes

`check` answers 0 or 2. The other verbs use the contract's codes; where this transport uses one for more than the
contract says, or for a case of its own, it means:

| Code | Meaning here |
|---|---|
| 65 | The message is not UTF-8, or too large |
| 69 | Behind the gate: the installation's feature `matrix` is not installed, its lock cannot be checked, or the homeserver's holder does not answer |
| 75 | The homeserver unreachable or busy, another poll or room read/post running, a backup copying the positions, unread addressed room lines holding a post, or the feature `matrix` being taken out of the installation |
| 76 | An answer the transport does not understand, or a redirect |
| 77 | The homeserver refuses the token, or a room the account is not in |
| 78 | The configuration: missing, unknown, a homeserver that is not this machine's, a reset homeserver, a loopback port another uid listens on that is not the caller's own client port, a gate configured with the homeserver's loopback port open; or a machine that will not keep the tokens from the account's other processes |

The reason goes to stderr, and never contains a token.

Where the homeserver or its gate refused, the reason holds what it said: the status, its `errcode` and `error`, and the
wait it asks for in whole seconds, the longer of `Retry-After` and, at a 429, `retry_after_ms`. An answer that is no
JSON shows its first line. The tokens and passwords of the request are replaced by `***`, each also as JSON or an address
writes it, control characters by a space, and the text ends after 1000 characters.

The gate's log line is `<login> <method> <path> <status>`, and what follows the status is the reason: the `errcode` of a
refusal it passes on; at a 502, why it could not answer, such as the administrator's token missing, unreadable or
refused, the homeserver's socket not answering, or what the administrator's API said. The client reads `M_UNKNOWN` alone.
`gate --prepare` says on stderr why it answers `"administrator": false`.

A command that waits on the homeserver - `backup` and `restore` - says on stderr what it waits for when the wait
starts, and every 10 s how long it has waited and the time it has left, through the same filter as the homeserver's
last error. stdout keeps its one JSON answer.

The homeserver's last error is filtered before it is said:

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
