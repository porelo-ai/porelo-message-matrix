# Changelog

All notable changes to this project are documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Added

- The transport is built, tested and published for arm64 beside x86-64, as `arm64` in the `.deb` and `aarch64` in the
  `.rpm`, from the same repositories and at the same version. Its executable starts on every `armv8-a` CPU.
- Where a host has a telemetry collector, each run of a verb is a span in the trace of the Porelo that started it, over
  one span for each of its requests to the homeserver, named by the request's route. No token, room, user, event id,
  query, body or full address is recorded, and the gate, `hold` and `room wait` record nothing.
- The gate's sign-in also goes back to a listener on the person's computer at `http://localhost:<port>` or
  `http://127.0.0.1:<port>` on any port, so Matrix clients such as Nheko and FluffyChat sign in through it.
- At each sign-in through the gate, it marks recovery and key storage off in the person's account data
  (`io.element.recovery`, `m.key_backup`, `m.org.matrix.custom.backup_disabled`), so Element asks nothing about them
  in a project's chat. A refusal of the homeserver ends that sign-in with its answer.
- A project's conversations, such as its plans', each have a room and a relay of their own on the machine's homeserver
  behind its gate: `setup`, `enroll`, `retire`, `join`, `part` and `members` take `--conversation <name>`, and the new
  verb `close` ends one, its room kept to read. The gate makes and closes the room for the login it reads from the
  socket. `clear --project` takes Porelo's own accounts out of them and leaves their rooms and content standing. `describe` answers
  `"conversations": true`.
- On a machine whose installation carries the feature `matrix`, the homeserver's package runs the user unit
  `porelo-matrix-hold.service` beside the homeserver behind the gate: `hold` keeps a shared lock on
  `/run/porelo-features/matrix.lock`, with a record naming how many conversation rooms the homeserver keeps, from
  its start until a counted zero, so the feature is not taken out from under them. The verbs that reach that
  homeserver, and the gate for each request, end 75 (the gate answers 503) while the feature is being taken out and
  69 without its lock file; `restore` has the holder hold before it changes anything.
  `settings` answers `"feature": "matrix"` for a draft on the installation's gate socket, so porelod holds the
  feature for the conversations there.

- The transport's packages ship the system templates `porelo-matrix-client@.socket` and
  `porelo-matrix-client@.service`: on a person's own machine the installation names the port in a drop-in and enables
  the instance for the person's login, the system manager holds that port on `127.0.0.1` and `[::1]` from boot, and
  each connection reaches the gate's socket through `systemd-socket-proxyd` running as the person. The packages name
  no port and enable nothing.

### Changed

- `setup` names who made a room that stands under a conversation's alias and is not Porelo's: a first run answers not
  admitted with the reason as `refused`, and every repeat ends with 78 and that reason, where it ended with 75 as if
  the gate were in trouble. The gate answers such a room with 403 and `ORG.FUIN.PORELO.FOREIGN_ROOM`.
- An empty name, `.` or `..` is no longer sent to the homeserver as part of an address: a person's reply to such an id is
  delivered as a message that replies to nobody, and a verb that needs the name fails with nothing sent for it.
- `describe` names the contract's version as the text `"1.0"` instead of the number 1, which a Porelo that reads the
  number refuses. Every document Porelo reads from the transport is written through the records of `porelo-contracts`,
  where contract Transport is described now; apart from the version and the order of its members, no document changes.
- A `homeserver.conf` in gate mode that leaves the homeserver's loopback port open is refused: the verbs run in the
  homeserver's account, `expel` and `hold` end with 78, and the gate forbids every caller (403), until
  `gate --prepare`, which always writes the closed inner port `8009`, closes it and the homeserver's unit is started
  again. Rooms, accounts and the administrator's token stay.
- `build/rehearse-busy-room.sh` takes the conversation after the project and rehearses its room,
  `#porelo-<project>+<conversation>`; its rented-host step `busy-room` passes `REHEARSAL_CONVERSATION` and stops (2)
  without it.
- `room read`, `room post` and `room wait` reach the machine's homeserver through its gate's client socket
  `/run/porelo-matrix/client.sock`, ending with 78 where it is missing, and ask the vault for the entry's token with
  `protocol=http` and `host=localhost`. A room position is kept per homeserver address, so one kept for a loopback
  port is not used: the first read through the socket starts a new one.
- `settings` answers `instance` `own` for the machine's homeserver behind its gate, whether the settings name no
  homeserver or its socket `/run/porelo-matrix/client.sock`, so an account that already has a conversation there keeps
  its secrets. An account whose first conversation was set up by a snapshot that answered the socket's address is
  refused with `exists on … with another password`: Porelo no longer finds its secrets, and the person returns under a
  new login once the host has expelled the old one.
- `clear --project` takes this login's relays and tasks out of the project's conversations, on the homeserver the
  settings name or else the gate `setup` kept; it deletes no room and deactivates no account of the project.
- `restore` alone has the homeserver's holder hold before it changes anything, and count again after.
- The transport answers what Porelo used to read from its settings or know by its name. `settings` prints `lent`, the
  credential instance the registration token is lent from, and `person`, where a person's own credential for the
  conversation is held, for a draft nothing refused; `enroll` prints `leaves: true` on a central homeserver, where
  `retire` frees the account's name; `describe` prints `sockets`, the host's client socket, and `keeps`, the backup
  and restore commands. `describe` no longer prints `scheme`: the transport's name is its `adapter`.
- `settings` prints `instance` for every draft nothing refused: the server the settings point at, `own` for the
  account's own homeserver, so Porelo keeps a provisioning account per server, and a project on a central homeserver
  or a host's gate no longer hands its account to a project on the account's own homeserver.
- A verb reaches the account's own homeserver only through the user session it is given: `systemctl --user` and
  `podman` start from the verb's environment, never the transport's inherited one, and without an absolute
  `XDG_RUNTIME_DIR` a bare `clear` or any other verb that reaches the unit ends 78 before it touches anything. Porelo
  already hands that variable to a transport, so nothing changes for it.
- When `podman` or `systemctl --user` fails while the transport starts, stops, backs up, restores or clears the
  homeserver, the error and the clear's report carry the program's exit code and the last lines it wrote, at most
  8 lines and 2 KiB with the cut said, each secret it could repeat (the registration token, the administrator's
  new password, the run's own values) replaced by `<withheld>`. Before, they said only that it failed.
- The packages install the transport as `/usr/libexec/porelo/adapters/matrix/adapter`, where Porelo finds an adapter
  by the name its `describe` answers, instead of `/usr/libexec/porelo/transports/porelo-message-transport-matrix`,
  which Porelo no longer reads; the homeserver's unit runs `homeserver-token` from the new path. The package names
  stay.
- `describe` answers Porelo's transport contract `Transport` 1: it prints `adapter: "matrix"` and one service,
  `transport`, with the functions it runs (`send`, `poll`, `receipt`, `read` and the lifecycle verbs) and the credential
  kind `token`, beside every member it printed before. A Porelo that reads the new describe refuses a transport whose
  description names no service.
- The homeserver guides store an external homeserver's registration token as a credential at the homeserver, with
  `porelo credentials declare --instance matrix@<homeserver>/ --service chat:register --kind token`, instead of a
  vault entry named after the server, which Porelo no longer reads. Porelo lends it to `setup` and `enroll` alone.
- `keep-room` keeps a room for more than 500 logins in `--persons`: the cap of 500 and its refusal (64) are gone, so a
  project with more persons has its room kept too, up to the system's limit on one command-line argument. Each
  account is still invited on its own.
- `enroll --project P --task T` refuses (78) a `T` that is not `porelo-P-<task>`, before any account is made: `members`
  would read such an account as a person or not at all, so the task would get no line meant for it.
- `retire --project P --task T` on the account's own homeserver refuses (78) a `T` that is not `porelo-P-<task>`,
  before anything is asked of the homeserver: it deactivated whatever account `T` named, a person's, the relay's or
  the administrator's among them. On a central homeserver retire already took only a task's account.
- `send --to <person>` answers only into a direct chat the task is still in: one it left or was taken out of is passed
  over, where the answer failed with 77 before although another chat was open. A chat whose members the task may not
  see (403, 404) is passed over too, instead of stopping the send before the other chats were looked at.
- `send --to <person>` answers in the direct chat the person last wrote in, when they keep more than one open with
  the task; before, the answer went into the oldest, where the person was not waiting for it.
- The local homeserver's container, and its run for `backup` and `restore`, open at most 65536 files
  (`--ulimit=nofile=65536:65536`) instead of whatever the host allows.
- A person's line in the room headed `Agent Pi: …`, typed as the agents write it, is meant for the member shown as
  Agent Pi: the person file's `to` names that account beside the client's mentions and the replied-to sender.
- A person's line in the room headed `All agents: …` is marked `"all": true` in its person file, meant for every task of
  the project.
- A person's line in the room that mentions the whole room (`@room`, `m.mentions.room`) is marked `"all": true` too.
- A head names a member by its whole display, `Agent Pi` or `Agent Pi (fix)`: `Agent Pi:` names only the member shown
  `Agent Pi`, never `Agent Pi (fix)`, and `Agent Pi (fix):` only the member shown so, for a person's line and the room
  tool alike. An agent's name may hold hyphens, as in `Agent Claude-Code`, read whole.
- `setup`, `backup` and `restore` say on stderr what they wait for when a wait starts, and how long they have waited
  every 10 s, through the same filter as the homeserver's last error; stdout keeps its one JSON answer. A wait names
  the time it has left, and its last line never more.
- `join` of a person whose account is already in another project's room on the account's own homeserver invites that
  account into this project's room instead of refusing it with 77: no password is set, no session ends, and the answer
  carries `"invited":true` and no password. With `--token` it is still refused, since a token needs the password.
- `backup` lets a snapshot an earlier backup asked for finish before it copies the positions, and copies a later one, so a
  late snapshot is not taken for its own; a target another backup filled in the meantime is refused with 78 and left as it is. The unit keeps 96 snapshots
  instead of 48, since each backup leaves two.
- A homeserver elsewhere's registration token reaches the transport only among the secrets on its input: `describe`
  asks Porelo to lend `PORELO_MATRIX_REGISTRATION_TOKEN` to `setup` and `enroll`, and the setting
  `registration_token_file` is refused like any unknown one.
- `setup`, `enroll` and `join` refuse the project `default` with 78, so a task of that project never joins a
  room, whatever settings reach the transport.
- A person's accounts on a central homeserver are named by their login (`--login`, `PORELO_MATRIX_LOGIN`), and
  `setup` answers `login`; `describe` lists `login` among `takes`. Logins have at most
  32 lower-case letters, digits and `-`, start with a letter, and exclude `porelo` and `porelo-` names.
- A host's gate handles registration without a client-held registration token; external homeservers keep
  the token flow.
- The host's gate hands an SSO login token only to Element Desktop's `element://vector/…` callback or to an `http`
  page at the forward the request came in on; any other `redirectUrl`, and a sign-in request with an `Origin`, is
  refused with 400.

### Removed

- Direct chats: `poll --direct` and `send --to @user` end with 64, a person's file has no `direct`, and `describe`
  no longer answers `"direct": true`.
- A homeserver elsewhere: `https`, a project's `room`, `ca_file` and `tls_verify` settings, and
  `PORELO_MATRIX_CA_FILE`, `PORELO_MATRIX_TLS_VERIFY` and `PORELO_MATRIX_REGISTRATION_TOKEN`, which are no longer
  read. The settings name only `homeserver`, the machine's behind its gate as `unix:<absolute path>` or
  `http://<name>.localhost[:<port>]`, for a conversation; any other is refused with 78, and `settings` no longer
  answers `lent` or `person`. `describe` lends no registration token to `setup` and `enroll`.
- The homeserver of a person's own account: no verb for a project starts, makes or clears a homeserver, and every
  conversation is on the machine's homeserver behind its gate. `clear` without `--project`, which removed the
  account's own homeserver, ends with 64.
- A project's room `#porelo-<project>`: `setup`, `enroll`, `retire`, `join`, `part` and `members` need
  `--conversation` and end with 64 without it. `join` takes no `--reset` (64), and `part` answers no `kept`.
- A `poll` on the gate whose secrets name no login ends with 78.

### Added

- Every verb takes `--limits <line>` before it, Porelo's four time factors: each time limit of the transport is its
  default times its group's factor (`services`, `machines`, `polling`, `retries`), so a slow homeserver or machine is
  met by one setting rather than a new build. Without it all four are 1.0; a wrong line is 64. A request's limit and
  every wait for a poll never drop below 45 s, so a held sync is never cut off.
- The transport's packages ship the license and notice texts, in full, of everything compiled into its executable
  (Jackson, with the parser jackson-core embeds, jspecify, porelo-wire, and the GraalVM runtime) as
  `THIRD-PARTY-NOTICES`: in the .deb beside its `copyright`, which names it and now follows Debian's copyright
  format, in the .rpm under `/usr/share/licenses/porelo-message-transport-matrix/`. The build makes it with porelo-buildtools' generator and
  refuses a jar whose bill names no license.
- `members --project P [--login L]` says who is in the project's room: every joined or invited member with the name
  the room shows for it and whether it is a task (with the task's name, and its login on a central homeserver), a
  person, one of the room's helpers or something else, so the window can show who is in and which name reaches a task.
  It changes nothing; a missing room, a room the login left, or no setup yet answer an empty list.
- A host homeserver can run behind a Unix-socket gate that admits host logins, binds their Matrix accounts, handles registration and SSO, and protects project room aliases. `gate --prepare` keeps the administrator token private and configures the container without a reachable host TCP listener.
- The host's gate serves Element Desktop and other browser clients: it answers their CORS preflight, names an
  allowed origin in its own answers, refuses requests from a foreign origin, and passes sign-in discovery
  to the homeserver. Its sign-in list offers SSO and token login only.
- `poll` takes words as a person's only from a person's own account, a valid login name alone, so another person's
  tasks and relays no longer speak as a person. The `secrets` of a conversation's account name `PORELO_MATRIX_LOGIN`.
- A person's file from `poll` names the person's login in `account` when the sender is a login's own account;
  from any other account it is absent.
- Central homeservers accept `unix:<absolute path>` for HTTP over a Unix socket; `*.localhost` names reach loopback without DNS and retain the listener ownership check.
- `expel <login>` deactivates a person's bare account and every account with that final login suffix,
  provisioning first, and records the login under `expelled-logins` for the host's gate. Unknown logins stay
  available, repeated calls exit 0, and other logins' accounts remain active. Behind the host's gate it reaches
  the homeserver through the gate's private socket, with the gate's administrator token among the secrets on stdin.
- Every verb that takes a token reads the secrets Porelo kept from stdin, as `{"settings": {...}, "secrets": {...}}`,
  and `describe` says so with `"secrets": "input"`. A token handed so is never in the transport's environment, which
  another process of the account could read in `/proc` in the moment before the transport makes itself unreadable.
  With secrets on stdin, no `PORELO_MATRIX_*` variable of the environment is read. A Porelo that still hands the
  bare settings on stdin and the secrets as the environment works as before.
- `settings` takes `--loopback-only` for an offline project.
- `room read [--all]`, `room post <file>`, and `room wait`, with `--entry <vault entry> --room <room id>`,
  let a person or agent converse on the local homeserver with a login read only from Porelo's vault.
  A line is meant for an agent its head names, by display name or pill, or for everybody (`All agents`,
  `@room`, or nobody named); an agent reads and wakes only for those, and they hold its post until read.
  Positions are per person and room, truncated timelines are paged so no line is lost, edits are not
  new lines, and a backup neither waits on nor refuses a room command. The login is read through the
  `porelo` the search path finds first, so an account's own install is the one asked.
- `part --project P --person N [--loopback-only]` removes a person from the project's room, keeping the
  account's password and sessions when another project uses it; otherwise it replaces the password and
  logs out every session without deactivating the account. `join` takes an account `part` locked back
  without `--reset`, but never a retired task's account. On a central homeserver, `part` is refused with 77.
- `poll` hands over no event the polling account sent itself, in the room as in a direct chat, so Porelo's
  answer through the relay never reaches the tasks.
- A person file carries `"helpers": true` with an empty `to` exactly when the line names only the room's
  helper accounts, so Porelo can answer through the relay without waking a task.
- `describe` names what a start waits on as `"waitsOn": "the room's homeserver"`.
- Several persons of one project share one conversation on a central homeserver (`homeserver` and `room` in the
  project's settings): `describe` announces `"takes": ["login"]`, every lifecycle verb takes `--login <login>`,
  and each person's Porelo registers only its own accounts (`@porelo.<login>`,
  `@porelo-relay-<project>.<login>`, `@<task>.<login>`) with passwords derived from a secret of its own
  (`PORELO_MATRIX_MACHINE_SECRET` in `account`), so no person's Porelo holds an administrator token or acts on another login's accounts.
- On a central homeserver, `setup` prints `"admitted": false` until a person in `room` invites `@porelo.<login>`,
  then joins the room (checking that it is invite-only and forbids guests) and admits its relay; `retire`
  and `clear --project` have only this login's accounts leave the room and log out every session, as themselves,
  so their names can be set up or enrolled again, and `join` answers 77 because people are managed at the
  homeserver itself.

- `backup <dir>` and `restore <dir>`, for a host's playbook: the local homeserver's conversation copied into a
  directory and put back on another machine, its rooms, messages and people's accounts as they were. The
  homeserver package keeps up to 96 online backups in `$XDG_STATE_HOME/porelo/matrix/backups`, made on
  `SIGUSR2`; a restored relay hands over only what it had not, and the first `setup` after a restore takes the
  administrator back, though Porelo's vault did not come with the copy. A `poll` while a backup copies the
  positions answers 75 at once, so a backup that hangs never hangs the polls.


### Security

- A homeserver URL, in `PORELO_MATRIX_HOMESERVER` or a project's `homeserver` setting, with user-info, a query or a
  fragment is refused with 78, since a credential written there would travel along, and no refusal or error shows
  the URL with them or quotes text that is not a URL; before, such a URL was accepted and every message printed it
  whole. The two settings are checked by one rule.

- No text of the transport's own values shows a credential any more, so a log line or a failed test report never
  carries one: the local homeserver's start result names its registration token only as set or blank, a verb's
  input names its variables without their values, an admin-room reply names its events without the body that may
  quote a password, and a configuration names its homeserver without the URL's user-info, query or fragment.
- The transport is built by GraalVM CE 25.6.5.1 (Java 25.0.5.1), whose Base64 decoder is fixed against
  CVE-2026-114938; the transport decodes a Matrix event's signature field with it. A Porelo task's image installs
  that archive by its digest, and the busy-room rehearsal step takes the same JDK.
- The host's gate lets only a page at the forward the request came in on, `http://` and its `Host`, or Element
  Desktop's `vector://vector` read its answers; a page on another local port or name, such as the forge's web
  through the same tunnel, is refused with 403 and can no longer register a name of the person's. An SSO sign-in whose
  `Sec-Fetch-Site` is other than `none` or `same-origin` is refused with 400 and makes no account.
- A token goes to a plain-`http` loopback homeserver only when the port is the account's own: another uid listening
  there - another account, while the account's own homeserver is down - gets 78 before any request.
- An account the transport takes back with a new password - one whose token Porelo lost, or one restored
  from a copy - has every other session logged out, so no token it had before stays valid.

- The running transport is not dumpable, so no other process of the account reads its tokens from `/proc`
  while it runs; a machine that refuses that gets 78.
- The transport reads JSON with jackson 2.22.3, which fixes the denial-of-service and deserialization advisories
  published against 2.22.1 at the end of September 2026.

### Changed

- Every `setup` sets the administrator's display name to `Porelo (administrator)` and the relay's to
  `Porelo (delivery)`, on new and existing rooms, including this machine's accounts on a central homeserver.
- When the local homeserver does not answer within the start limit, its last `Error: ` summary, else last
  `ERROR` message, else unit state explains why; after ANSI and control stripping, messages allow only ASCII
  letters, digits, space and ``. , : ; ( ) [ ] { } ` ' " _ - / ! ?``, reject runs of at least 8
  `[A-Za-z0-9_-]` characters containing both a letter and a digit, credential words and every 8-character
  window of known secrets (whole secrets when shorter) across composed decodings, and otherwise say
  `the homeserver's last error was withheld: it held a secret`;
  diagnostics including parsing and filtering take at most four seconds, each command has a three-second
  budget and a 1 MiB output cap with oversized reads discarded, messages over 4096 characters are skipped
  whole, and safe causes are limited to 300 characters. Diagnostic commands use their own session and process
  group when a root-owned, protected `/usr/bin/setsid` is available; cleanup kills the whole group and sampled
  descendants after normal completion or timeout.
- A `homeserver` in the project's settings is now always a central homeserver and needs `room` (a room alias or a
  room id; `room` without `homeserver` is refused too). A project on a homeserver elsewhere names its room as
  room id; `room` without `homeserver` is refused too). A project on a homeserver elsewhere names its room as
  `room`, invites each person's `@porelo.<login>` into it, and enrolls its tasks again; the earlier accounts stay
- The code follows the shared style of every Porelo repository: one `.editorconfig`, and `google-java-format`
  in its AOSP style checked by the build, which refuses code that does not match it. The build takes
  `porelo-parent` 0.2.2 and the shared tools 0.5.2, and its checkouts keep no token for later steps.
- `setup` names the scheme's port in `reaches` when the homeserver's URL names none, as the contract says.
- The homeserver package runs Tuwunel 1.9.4, pinned by its digest.
- The homeserver's unit reads its port and registration token under `$XDG_CONFIG_HOME` when it is set, where
  the transport writes them.

### Fixed

- `hold` says on stderr that the conversation rooms are not counted yet when the feature cannot be held before its first
  count. Before, it named 2147483647 rooms.
- A write whose answer is lost no longer ends a verb whose work is done: what a second try does not change is tried
  again like a read, and a room, an account, an invitation, a kick or the end of all sessions is looked up instead. A
  `setup` or a `clear` that ended on such a failure finishes on its second run.
- `retire` acts with the task's own token and signs in only where that has ended, and `enroll`, `setup`, `retire` and
  `clear` sign an account in once instead of twice. Before, the homeserver's limit on sign-ins could refuse the second
  one, which left Porelo with an ended token: every later call answered 401 `M_UNKNOWN_TOKEN`, and the account was never
  taken out of its room.
- `clear` signs a login's own account in again when only its token has ended, and takes its relays and tasks out. Before,
  it called the login gone and ended with 0, while the tokens of its relays and tasks went on working. A login
  the gate refuses is called gone only when it is expelled, which the gate now answers with an `errcode` of its own,
  `ORG.FUIN.PORELO.EXPELLED`, and the login's name. A relay or task that could not be taken out fails the `clear` and
  is named; before, it was only listed in `kept`.
- `clear` ends an account's token before the account leaves its room. Before, a `clear` cut short between the two left
  its tokens valid for good.
- `gate --prepare` keeps the administrator whose registration was not answered, and a busy homeserver no longer has it
  advise to restore a token that is right.
- A read that fails on a lost connection or a 5xx is tried again, up to 4 tries within the time limit of one request,
  and each failed try that another follows is one line on stderr; a `poll` writes them only when it fails. A 429 ends
  the verb at once with 75 and the wait. Before, one moment's failure of the homeserver ended the verb.
- The gate's password login and the requests it passes on have time limits. Before, a homeserver that accepted a
  connection and said nothing held them for good, and an answer that broke off was followed by the gate's own 502.
- A refusal of the homeserver is told whole, on stderr and in the gate's log: its status, `errcode`, `error` and the
  wait it asks for, with every token and password of the request replaced by `***`. Before, some failures named the
  status alone, `room` named only the exit code, and a wait was never told. A gate that answers 502 says why in its log,
  a homeserver that does not come up is told with what its last answer was, and `gate --prepare` says why there is no
  administrator yet.
- The gate answers 502 `M_UNKNOWN` when the administrator's API refuses to sign a login in. Before, it passed that
  answer on to the client.
- `setup` keeps every session of an account when the homeserver is briefly unavailable or limits requests while it is
  asked whose the kept token is: the verb ends 75. Before, any answer but a yes counted as a lost token, and every
  session of the account was signed out. Only a token the homeserver no longer knows, or knows as another account's, is
  taken for lost.
- Settings that name the gate at `http://<name>.localhost:<port>` work for the person whose own client port that is,
  though the system manager holds it as root. Before, they were refused with 78. Any other port root holds, another
  person's client port among them, is still refused before anything is sent.
- `poll --wait` takes every whole number of seconds from 1 and holds the homeserver's answer open for at most 30. Before,
  a number above 30 was refused with 64, so with Porelo's time factor `services` above 1.0 no waiting poll brought a
  message in.
- `join` answers in the form Porelo reads: `where` with `homeserver`, `loopback` as a boolean and, on the loopback, `port`
  as a number, 80 where the address names none; beside it `user`, `room` and `shown`. Before, it answered `login` and
  `invited`, so Porelo let the person in but neither listed them nor said what to do.
- `describe` names `close` among its functions and in `lifecycle`, so Porelo closes a conversation when its last task is
  removed. Before, Porelo took the transport for one without `close` and left the conversation open.
- The host's gate signs Element in when it is opened at a room by its alias: it refused the return address with 400,
  since Element writes the alias with a `#` of its own behind its page's. Scheme, host and path are judged as before.
- A lifecycle verb given the same flag twice, such as `--project a --project b`, stops with 64 instead of acting on
  the last value.
- When `systemctl` or `journalctl` cannot give the homeserver's state or log for the startup diagnostic, the
  diagnostic names the tool and why: its exit code, no answer within its limit, more than 1 MiB of output, or a
  start that failed; the startup cause adds why the log could not be read. Before, it said a bare `unknown`.
- When `journalctl` answers with output that is not the journal's JSON (a line that is not a JSON object, a
  `MESSAGE` that is neither text nor bytes, a byte outside 0-255), the startup cause says
  `its log could not be read: journalctl's output could not be parsed` after the unit's state, in the transport's
  own words. Before, it read as if the log were empty. A record whose `MESSAGE` `journalctl` leaves out as too long
  (`null`), or that has none, is skipped and the others are kept, and a `MESSAGE` the entry holds more than once
  gives each of its values; before, either dropped the whole log.
- A run of the homeserver's own program (the restore, the administrator reset) that does not end within its limit
  has its container removed before the transport goes on, and the failure says whether it went. Before, only the
  podman client was ended, and the container could keep running on the database the unit was started on again.
- When the homeserver's state cannot be read because the verb has no user session or `systemctl` is not on its
  `PATH`, the startup diagnostic says why after `unknown:` instead of a bare `unknown`.
- When `systemctl --user show` cannot tell whether the homeserver's unit is installed (no user bus, for one), setup,
  restore, backup and a bare `clear` end 78 with systemctl's exit code and words. Before, the unit counted as not
  installed: setup advised installing the package, and `clear` skipped the unit and went on to remove the database.
- `poll --direct` hands over the line a person said in a direct chat they opened before the task joined it, as every
  client opens one: the chat's newest 100 lines before the join are read, by the poll that joins it or, when that poll
  fails, by the next. Before, a chat was read only from after the join, and that first line never reached the task.
- Tasks of one project started at once on a central homeserver no longer end `setup` with 75 while the project's
  relay is being polled: setup waits for the relay's poll only when it must forget the relay's position.
- A connection the gate closes for idling no longer reads as a bad request, with an answer to nobody and an
  exception.
- A person's provisioning account invited into the room before it registered joins at its first `setup`,
  not only at the second. A central `setup` not yet admitted answers `address` and `room`, so Porelo names the account
  a person lets in and the room.
- `clear` on a central homeserver ends 75, saying the homeserver was not reached, where it cannot be reached; it
  answered 78 "not valid" before. A token the homeserver no longer knows means it let the login go already: `clear`
  then ends 0 and says so.
- A first `setup` beside a homeserver that already runs stops it before it chooses the port, so the homeserver keeps
  its port and comes back where the file says, instead of `setup` waiting three minutes on a port nothing listens on.
- A registration token changed while the homeserver runs is read at once. The registration token
  moved into `$XDG_CONFIG_HOME/porelo/matrix/tokens/`, and the unit mounts that directory: a mounted file kept the token
  file the container started with, so a new token got `401 Invalid registration token` until a restart. The
  unit's next start moves an existing token file there, and `setup` restarts
  a homeserver an earlier version started.
- A backup stops trying to acquire its locks when their shared wait budget expires, even when a
  holder releases a lock just after the deadline.
- A backup no longer starves behind Porelo's poll loops; it waits at most about the longest poll
  already running.
- The local homeserver no longer sizes itself from the machine's cores: its database pool is capped at 64
  workers, its read cache at 256 MB and RocksDB at 2 threads, and its container runs with `--pids-limit=512`,
  `--memory=1g` and `--cpus=2`, for backup and restore too. On 32 cores the pool had reached podman's pids limit and
  the homeserver did not start.
- A person in the conversation is shown by the name they joined with: the local homeserver no longer adds its
  default suffix, an emoji, to every new account's display name.
- `clear` for the account takes `--login`, as Porelo passes it, so `porelo vault clear` takes the account's
  homeserver away instead of failing with 64.
- `enroll` and `retire` refuse (78) a task account another project's room has, as two projects whose names run
  together give one task name; before, the second project's `enroll` took that task's account over and its token
  stopped working.
- `clear --project` leaves active an account that is in another project's room too - a person in two projects, or
  a task whose name both give - and names it in `kept`; before, it was deactivated and lost the other project.
- A person's message with a mention link that is no valid escape no longer stops every later poll of the room.
- `enroll`, `join`, `retire` and `clear` refuse the homeserver kept from `setup` in plain http on another host
  (78), and under `--loopback-only` one that is not loopback, before any request.
- An admin command takes as its reply only the one that answers it, so a password reset during another
  lifecycle verb no longer leaves its reply unredacted.
- A direct chat written into `m.direct` while another writer wrote it is written again, so its messages are read.
- `setup`'s wait for the local homeserver ends at its limit on a port that takes the connection and never
  answers.
- `tls_verify: off` in the project's settings is warned of on stderr at every start, as the environment's is.
- An empty registration-token file, left by a start stopped half-way, is made anew, and the token is written
  whole before it takes its name.
- `send` with a mention whose display name fills the event is sent without its pill, instead of ending with 1.
- A `ca_file` that is no path is refused with 78, instead of ending with 1.
- `clear --project` waits for the relay's running poll before it forgets its position, so the poll cannot write
  it back and the project set up again polls; past 45 s it keeps the position and says why.

## [0.5.0] - 2026-10-17

### Changed

- The transport is Porelo's: the packages `porelo-message-transport-matrix` and `porelo-matrix-homeserver`, the
  program under `/usr/libexec/porelo/transports/`, the settings `PORELO_MATRIX_*`, its directories under `porelo/`
  and the accounts and room `@porelo`, `@porelo-relay-<project>` and `#porelo-<project>`. It is installed afresh:
  nothing a machine kept for the earlier transport is read or kept, and a homeserver already provisioned by it is
  set up anew.
- Every run on GitHub is titled with its workflow's name, the branch or tag, and the commit's message; the
  workflow for the shared rules is called the Shared rules check.
- The build takes the snapshot of `porelo-parent`, and with it the snapshot of the shared build tools; a
  release of this repository waits until both are released and pinned.
- A waiting `poll` goes on waiting through an answer that brings nothing to hand over, such as a read receipt,
  so a message that comes just after one is handed over at once, not at Porelo's next look seconds later.

## [0.4.1] - 2026-10-08

### Changed

- Every change is checked with the shared release tools: no page or source cites an issue, and every page
  under `doc/` is in the site's navigation exactly once. A change to documents alone runs only these
  checks and the tests that read a document, not the build.
- A release refuses to build when anything it is built with is a snapshot: a dependency, the BOM's
  managed versions, a plugin or a plugin's dependency.
- Every change is checked for a `README.md` beside the `pom.xml`, saying what the transport is and is not.
- The build takes the shared parent pom as its parent, which holds what every repository of the project shares; it publishes
  nothing to Maven Central.

## [0.4.0] - 2026-10-05

Initial public version.
