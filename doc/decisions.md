# Decisions

Settled reasoning, accepted risks included: what was decided, why, and what would change the answer.

| Subject | What holds |
|---|---|
| [Identity by the host's login, registration by the gate](#identity-by-the-hosts-login-registration-by-the-gate) | A Unix-socket gate binds every client request to an admitted host login; only the gate provisions accounts. |
| [A person's own machine holds their Matrix port in the system manager](#a-persons-own-machine-holds-their-matrix-port-in-the-system-manager) | A system socket holds the port on both loopback addresses from boot and carries each connection to the gate as the person; every local process reaches it. |
| [The homeserver holds its feature while it keeps rooms, and lets go only at a counted zero](#the-homeserver-holds-its-feature-while-it-keeps-rooms-and-lets-go-only-at-a-counted-zero) | A holder of the homeserver's account holds `matrix` from its start until it counts no room; room-making verbs have it hold first. |
| [A verb is traced, the gate is not](#a-verb-is-traced-the-gate-is-not) | A verb and its requests are spans that hold routes and numbers alone; the gate, its preparation, `hold` and `room wait` record nothing. |
| [A failed request is tried again only where that is safe, and without a breaker](#a-failed-request-is-tried-again-only-where-that-is-safe-and-without-a-breaker) | Reads and the writes that change nothing more are tried up to 4 times within the time of one request, other writes are looked up; a rate limit goes to the caller at once. |
| [No open port beside the gate](#no-open-port-beside-the-gate) | A gate configured with the homeserver's loopback port open is refused until `gate --prepare` closes it; rooms, accounts and the administrator's token stay. |
| [A backup drains what came before it](#a-backup-drains-what-came-before-it) | `backup` signals twice under its locks and copies the second snapshot, covering one earlier backup that died, not two. |
| [The homeserver is Tuwunel](#the-homeserver-is-tuwunel) | Built and tested against Tuwunel, pinned by digest; Conduit is the measured alternative. |
| [A message is a text event: a line for a person, the message and its signature beside it](#a-message-is-a-text-event-a-line-for-a-person-the-message-and-its-signature-beside-it) | One `m.text` event: the line for a person as its body, the message and its signature in fields of their own. |
| [A person's words reach the tasks; whom they are meant for is what Matrix states](#a-persons-words-reach-the-tasks-whom-they-are-meant-for-is-what-matrix-states) | A person's text in the room reaches the tasks; mentions, replies and a head naming a task's whole display (`Agent Pi:`, `Agent Pi (fix):`) or `All agents:` say whom it is meant for. |
| [The position of a poll is saved after its files](#the-position-of-a-poll-is-saved-after-its-files) | A crash delivers a message twice, never skips one. |
| [A position from an earlier database is refused, by the rooms kept beside it](#a-position-from-an-earlier-database-is-refused-by-the-rooms-kept-beside-it) | A poll whose account is in none of the saved rooms stops with 78. |
| [`max_bytes` is what every message fits, not what most do](#max_bytes-is-what-every-message-fits-not-what-most-do) | 10240 bytes, the worst case of escaping in a 64 KiB event. |
| [A receipt is looked up by the event's own room, and read means read up to](#a-receipt-is-looked-up-by-the-events-own-room-and-read-means-read-up-to) | The room comes from the event; a receipt on a later event means read. |
| [Accepted risk: the homeserver holds the conversation unencrypted](#accepted-risk-the-homeserver-holds-the-conversation-unencrypted) | No end-to-end encryption on a homeserver the operator runs; the filter and Porelo's signatures carry the guarantees. |
| [The packages are built beside the executable, in one module](#the-packages-are-built-beside-the-executable-in-one-module) | All four packages come from the native profile of the executable's module. |
| [The homeserver is chosen, never pulled in](#the-homeserver-is-chosen-never-pulled-in) | `Provides: porelo-homeserver`; the transport neither depends on it nor recommends it. |
| [The transport brings the filter](#the-transport-brings-the-filter) | The transport's package depends on `porelo-message-sluice-filter`. |
| [Only this machine's homeserver](#only-this-machines-homeserver) | The transport reaches the machine's homeserver behind its gate alone, never one of a person's own account or one elsewhere, and so starts none, needs no certificate and lends no registration token. |
| [Tokens and passwords never travel or stay readable](#tokens-and-passwords-never-travel-or-stay-readable) | Plain `http` only on loopback and only to the caller's own listener or client port, the tokens on standard input, the running transport not dumpable. |
| [No administrator for a login's accounts behind the gate](#no-administrator-for-a-logins-accounts-behind-the-gate) | Each person's Porelo acts only as the accounts of its login, with passwords derived by HMAC-SHA256 from the person's secret in `account`. |
| [A conversation within a project has a room of its own, made and ended by the gate](#a-conversation-within-a-project-has-a-room-of-its-own-made-and-ended-by-the-gate) | The gate makes it for the login on the socket, no task lets anybody in, ending it keeps its content, and no verb deletes it. |
| [A task account in another conversation is refused, not renamed](#a-task-account-in-another-conversation-is-refused-not-renamed) | `enroll` and `retire` answer 78 for a task account in another of Porelo's rooms; an account's id stays its task's and login's name. |

## The homeserver is Tuwunel

**Decided:** the minimum arrangement - one machine, the homeserver in rootless podman, reached only through its
gate, no federation - is built and tested against Tuwunel, pinned by digest in `homeserver/Dockerfile`. What
it is configured with and what it was measured to do are in [the homeserver in detail](homeserver-details.md).

**What was weighed.** Three single-binary homeservers with an embedded database, each measured the same
way against the calls the transport depends on:

| | Tuwunel 1.9.3 | Conduit 0.10.14 | Continuwuity 26.9.1 |
|---|---|---|---|
| Image | 107 MB | 66 MB | 105 MB |
| First start | 0.6 - 2.8 s | 3.4 - 6.1 s | 0.6 s |
| Memory at rest | 33 - 56 MB | 8.5 MB | 34 MB |
| Newest client API | v1.19 | v1.12 | v1.18 |
| Configured registration token works from the first start | yes | yes | no |
| Every call the transport depends on | passed | passed | not reached |

Tuwunel was measured, against the pinned image, to do what the transport relies on: loopback only and
federation refused; registration only with the token; a message and a field beside it returned byte for
byte; a repeated transaction answered with the same event; read receipts; an account deactivated, its
messages kept. On a 2-vCPU VM it starts in under three seconds and rests at 33 to 56 MB.

**Continuwuity is out** because it cannot be started and forgotten: it ignores the configured
registration token until a first account exists, and that account needs a one-time token it prints
only in its log, or its interactive console.

**Tuwunel over Conduit.** Both pass every call, and Conduit costs a quarter of the memory. Tuwunel
implements the current client API and states that it is maintained by full-time staff, which counts
for more in a server that holds the whole conversation than tens of megabytes do.

**What would change the answer:** Tuwunel's maintenance stopping, or memory becoming the constraint on
the machines Porelo runs on. Conduit is then the measured alternative, configured the same way with the
prefix `CONDUIT_`, `CONDUIT_CONFIG` set empty and the container port `6167`.

## A message is a text event: a line for a person, the message and its signature beside it

**Decided:** `send` puts the message into the room as one `m.text` event: the message as a JSON string in
`org.fuin.porelo.message`, its detached signature, base64, in `org.fuin.porelo.signature`, and as the
`body` the line Porelo made for a person, `--shown`.
Porelo writes the line from the checked message's text alone, and Matrix says whom it is for: in the room,
each account it names is a mention (`send --mention`: a pill before the line and `m.mentions`), and one
for the whole room mentions nobody.
The transport carries the line unread; only the line is ever cut, saying its full length; `poll` reads
only this form.

**Why:** the room is a conversation of the project, and a person reads it with any Matrix client, which
shows the `body` and ignores a field it does not know. Shown the message itself, a person sees JSON,
correct but not readable. The line is made after the filter, so only of
what it checked, and never by a task. The cut is the transport's because only it knows the event's size.
The signature is bytes, and base64 keeps it byte for byte. Measured against Tuwunel: a message with
non-ASCII text, a tab, a CRLF and a trailing newline comes back from a sync identical, and so does the
field beside it; the largest message escaped at its worst, with a 2 KiB signature and a cut line, is
taken.

**What follows:** a JSON string carries text only, so a message whose bytes are not valid UTF-8 is
refused rather than carried with its bytes silently replaced. Porelo's messages are JSON, so this refuses
nothing Porelo sends. A room with events of the earlier form is reset rather than read.

**What would change the answer:** Porelo sending messages that are not text, or the size of one event
(64 KiB for the whole event) becoming too small for a message and its line.

## A person's words reach the tasks; whom they are meant for is what Matrix states

**Decided:** a person talks with the tasks through messaging alone. A person writes in a conversation's
room, and its tasks get it.
- `poll --persons` (the relay) hands over a person's text in the room, as a file of its own kind beside the
  Porelo messages.
- **Every task reads the whole room.** `to` only
  says whom a message is meant for: the accounts the client marked as mentioned, the sender of what
  it replies to, and a member shown as `Agent <Word>` or `Agent <Word> (<short>)` whom the first line's
  head names by that whole display, as in `Agent Pi: the Build is green`. A head that says `All agents`,
  or the client's mention of the whole room (`@room`), marks the line as meant for every task.
- A person's words are not filtered on the way in. Porelo takes them only from a member of the room.

**Why so:** the transport still reads no meaning into a message. A mention and a reply are structure that
the person's client puts into the event; the text itself is handed over as typed. The head is the one rule read
from the text: it is how the agents name each other in their own room (the room tool's), and a task is shown by its
agent's name, so a person who types `Agent Pi:` as the agents do, with no pill, means that task. Only a task's whole
display (`Agent <Word>`, or `Agent <Word> (<short>)` for a task named apart from its agent) or `All agents` before the
first colon counts, never a word in the message, so two tasks of one agent never wake for each other's lines. Porelo's own messages
are still told by the transport's marks, the message field and the signature beside it. A person's file
has no `.sig`, and its name says whose it is. Whether and how it reaches a task is Porelo's.
In a conversation only a person's own account is a person, so no other person's task speaks as one. A task
holds no keys, so an encrypted message is named on stderr, never lost silently. `describe` announces
`persons`, so a Porelo that does not know such a file never gets one.

**What would change the answer:** a person's words needing a check on the way in after all; the transport
hands them over the same way.

## The position of a poll is saved after its files

**Decided:** `poll` keeps the homeserver's sync position under `$XDG_STATE_HOME/porelo/transports/matrix/`,
one file per homeserver and account, and saves it only once every file of that poll is written.

**Why:** Porelo passes a transport no directory for its state, and drops a message whose id it has
already delivered. So delivering a message twice after a crash costs nothing, while skipping one loses
it: the position is saved late, never early. A lock beside it keeps two polls of one account from
writing the same position.

**What would change the answer:** Porelo giving transports a state directory of their own.

## A position from an earlier database is refused, by the rooms kept beside it

**Decided:** the position file holds, after the position, the rooms the account was in when it was
saved. A poll whose account is in none of them any more stops with 78 and names the file; a file from
before, with the position alone, is taken and gains the rooms.

**Why:** measured on Tuwunel, a position from a database since removed is answered with 200, no events
and the new database's own position - so everything sent there before that poll would be lost without a
word. A position is opaque by the Matrix specification, so comparing it with the server's is not ours
to do; room ids are random, and a reset makes new ones. `poll` repairs nothing: a room the account was taken
out of looks the same from there. Only a conversation's `setup` that has just admitted the relay forgets a position
lying only in rooms the relay has left, deciding under the poll's lock: the poll would refuse it for good, and a
relay still in one of those rooms goes on from its position.

**What would change the answer:** a homeserver refusing a position it did not give out.

## `max_bytes` is what every message fits, not what most do

**Decided:** `describe` declares `max_bytes: 10240`, and `send` refuses a larger message with 65.

**Why:** Matrix limits an event to 64 KiB in all, and a message travels inside it as a JSON string, where
escaping grows it by up to six times. Measured against Tuwunel with a 256-byte signature: plain ASCII
fits 64,397 bytes, three-byte UTF-8 64,401, quotes 32,197, control characters 10,727. A limit is only
something Porelo can rely on if it holds whatever the message contains, so it is the worst case, with room
for the envelope and a signature of up to 2 KiB. `send` keeps the same number rather than trying a larger
message, so what `describe` says and what `send` does never disagree.

**What would change the answer:** Porelo's messages being known never to contain characters that escape
to more than two bytes - Porelo's messages are JSON, whose strings already escape control characters -
which would allow 30 KiB; or messages carried as a file upload instead of an event body.

## A receipt is looked up by the event's own room, and read means read up to

**Decided:** `receipt` finds the event among the rooms the account is in, takes the room from the
event's own `room_id`, and answers `read` when `--by`'s read receipt is on that event or a later one.

**Why:** a Matrix read receipt marks the latest event an account has read, not each one, so a receipt
on a later event is the only sign that an earlier one was read. The room is taken from the event and not
from the path it was asked under because Tuwunel, measured, answers an event asked for under any room the
account is in - so trusting the path picked the admin room, where the addressee is not, whenever that
room happened to be listed first. Porelo names `--by`, because which account a message was for is inside
the message, which the transport does not read.

**What would change the answer:** Porelo handing the room to `receipt` as well; the lookup through the
account's rooms is then no longer needed.

## Accepted risk: the homeserver holds the conversation unencrypted

**Decided:** no end-to-end encryption, on a homeserver the operator runs.

**The exposure.** Every message that passed the filter is stored by the homeserver, readable by whoever
runs it: through its database, and through the server's administrator account, which is the first
account registered on it. Nothing is removed with a task - a deactivated account's messages stay in the
room, measured against Tuwunel - so the room keeps the whole conversation for as long as the homeserver
does. And the confidentiality boundary is the room, not the peer: every participant of the project
receives every message, including the ones addressed to another task, and delivery is filtered only
afterwards, by the receiving host.

**Why it stays.**
- **On one machine the exposure adds nothing.** The homeserver runs in podman beside Porelo, reached only through
  its gate, with federation off - measured: the machine's own address gets no answer, and the federation API
  refuses. The messages stay on the host, where Porelo's own mailboxes already hold them.
- **Authenticity never rested on Matrix.** Porelo signs every message and verifies it against the key
  listed for the peer; what arrives unverified is held, whatever the room says. So a homeserver can read
  messages but cannot forge one - room membership is not authorization.
- **Encryption would buy confidentiality against the operator, who runs the server.** For an unattended
  sender it means device keys, cross-signing and key backup for every task ever started, and a client
  that cannot decrypt shows an empty room rather than an error - a failure that reads as "the chat is
  broken" and is hard to trace.
- **What passes is prose.** The filter lets through only what it judges a message may carry; it is what
  stands between a task's secrets and the room.

**What would change the answer:** a homeserver somewhere the operator does not control - hosted by
somebody else, or federating with servers the operator does not run. Then the filter's guarantee is the
only one left, and the decision is taken again rather than inherited. Two groups of tasks that must not
read each other's messages are two rooms, and therefore two conversations, never two peers in one.

## The packages are built beside the executable, in one module

**Decided:** all four packages - the transport's and the homeserver's, each as `.deb` and `.rpm` -
are built by the native profile of the one module that builds the executable, not by modules of their
own.

**Why:** the repository makes one executable, and the transport's packages carry exactly it, its bill and
its license. The homeserver's packages carry one file, its unit, which the same build writes from the
Dockerfile's pin. Modules of their own would be a second place for what the native profile already
knows - where the executable and the unit are, what they are called, which version they have - and the
second copy is the one that goes stale.

**What would change the answer:** a second program to package, or a package that grows past a file or
two; a module per package then pays for itself.

## The homeserver is chosen, never pulled in

**Decided:** `porelo-matrix-homeserver` declares `Provides: porelo-homeserver`, and the transport's package
neither depends on it nor recommends it. A machine's setup offers it as a kind of its own, beside the
transports.

**Why:** the homeserver is what the machine's homeserver account runs behind its gate, the installation's feature
`matrix`, and a recommendation is installed by default; offered on its own, it is one deliberate choice in the same
place as the transport. A machine without it is told by a conversation's 78, naming the feature `matrix`, what is
missing.

**What would change the answer:** the transport being installed only where the homeserver runs.

## The transport brings the filter

**Decided:** the transport's package depends on
`porelo-message-sluice-filter` (`Depends:`, and `Requires:` in the `.rpm`), where Porelo only recommends it.

**Why:** Porelo sends nothing without the filter, so a transport installed without it, by
`--no-install-recommends` or by a wizard that installs only what was ticked, can carry nothing, and a
person meets "no message filter is installed". Depending on it, every way of installing a transport
brings the filter.

**What would change the answer:** a transport that carries messages Porelo does not filter, which none does.

## Only this machine's homeserver

**Decided:** the transport reaches one homeserver only: the machine's, behind its gate, by its socket or a name under
`.localhost`. No verb for a project starts, makes or clears a homeserver; there is none of a person's own account, and no project
room beside a project's conversations. A project's settings name nothing but `homeserver`, and only the gate. There is
no `https`, no host elsewhere, no CA file, no switch for the certificate check and no registration token Porelo lends.
A person writes to a task in a conversation's room; there is no direct chat.

**Why:** every conversation runs on the machine's homeserver, where the gate knows each person by their login on the
host and registers by it. A homeserver of each account would be a second place for a conversation, with an
administrator in each person's Porelo, a loopback port beside the gate and rooms whose people no login names. A
homeserver elsewhere would need a certificate trusted by hand, a registration token kept in the vault and lent to two
verbs, and a room a person keeps by hand, and each is a way for a token to leave the machine. A direct chat would be a
second way into a task beside the room, with rules of its own for who may open one.

**What would change the answer:** people of one project working on different machines, so the conversation has to
cross the host boundary.

## Tokens and passwords never travel or stay readable

**Decided**, measured against Tuwunel:
- **A homeserver is taken only on this machine: plain `http` on its loopback, or a Unix socket.** Any other,
  `https` among them, is refused (78), in the settings and in the environment, so no token leaves the machine.
- **A token goes to a plain-`http` loopback port only when the caller's own uid listens there, or it is the
  caller's own client port, below.** Before every
  request, the kernel's tables of listening sockets (`/proc/net/tcp`, `/proc/net/tcp6`) name the
  owner of the port, on its own address or a wildcard. Any other listener is refused (78) before any request: while
  a listener is down, another account of the machine can take its port. Measured: a homeserver's loopback port in
  rootless podman belongs to the account that runs it (`pasta`), and a listener in a user namespace of its own shows
  a sub-uid, as another account's would.
- **The one port of uid 0 that gets a token is the caller's own client port**, on `127.0.0.1` under a `*.localhost`
  name. The system manager holds a person's client port as uid 0 and hands each connection to a proxy running as that
  person, so any other person's client port would hand the token to a process of theirs. The port is read from the
  root-owned drop-in of the caller's own instance, found by the process's account and never by a login it is told, at
  each such request. A drop-in outlives its stopped socket, whose port another person's may have taken since, so a
  port two drop-ins name is refused, and so is every port while another's drop-in cannot be read.
- **The tokens come on standard input, never in the environment.** `describe` says `"secrets": "input"`, and
  Porelo then hands the secrets in one object on stdin (`doc/transport.md`), so they are never in
  `/proc/<pid>/environ`, which the kernel fills at `exec`, before the transport runs any code. With `secrets` on
  stdin, no `PORELO_MATRIX_*` variable of the environment is read.
- **The running transport is not dumpable.** A fresh executable is dumpable whatever started it, so any process
  of the account could read its memory while it runs - `poll --wait` up to 30 s. Its first step is
  `prctl(PR_SET_DUMPABLE, 0)`, read back, so its `/proc` files and memory belong to root; a machine that refuses
  it gets 78.

**Risk accepted:** a Porelo of the old way still hands the tokens as the environment, and the transport still
takes them so. Between `exec` and the `prctl` call that environment is readable - 15 to 40 ms under `strace`; a
shell loop reading `/proc/<pid>/environ` right after each start caught the token in 25 of 300 starts. It stays
so that such a Porelo keeps working; a Porelo that reads `"secrets": "input"` leaves no token there.

**Risk accepted:** between the check of the port's owner and the connection there is a window of
milliseconds. Another account cannot bind a port this account holds, so only a homeserver that dies in that
window lets another account take the port before the request. A socket the account alone can open would
close it, which changes porelo's and porelo-frontend's side too.

**What would change the answer:** no Porelo of the old way left to serve; the environment's fallback then goes.

## A backup drains what came before it

**Decided:** under its locks, where no poll moves a position, `backup` signals and waits for a new snapshot, copies the
positions, signals again, and copies the snapshot that appears. The homeserver makes snapshots in signal order and names none
by its signal. So the second one is at worst the first signal's, asked for under the same locks, and holds all the
positions point to.

**Accepted risk:** two snapshots asked for before this backup and still unfinished when it starts would have the second of them
taken for this one, and a restore from it would lose what a poll took between. One backup that gave up during its second wait
leaves two, so it takes a snapshot running past the 60 s bound, then a poll, then the next backup while both still run. On a
database of about 1 MB a snapshot takes about 10 ms; how long one takes at the size a project reaches is not measured.

**What would change the answer:** the homeserver naming the signal a snapshot answers.

## No administrator for a login's accounts behind the gate

**Decided:** in a conversation on the machine's homeserver behind its gate, no person's Porelo registers or uses
the homeserver's administrator account. Each person's Porelo registers `@porelo.<login>`, its relays
`@porelo-relay-<project>+<conversation>.<login>` and its tasks `@<task>.<login>` through the gate, and acts only as
the accounts it made, through the client API.
Every account's password is derived as the HMAC-SHA256 of the person's secret over the account's localpart; `setup` makes the secret once and prints
it in `account` as `PORELO_MATRIX_MACHINE_SECRET`, kept in Porelo's vault as one key of `account` and handed to
every lifecycle verb of that login.

**Why:**
- **No person's Porelo may act on another person's accounts.** `@porelo` is the server's administrator and can
  reset passwords or deactivate accounts through the admin room. On the machine's homeserver, shared by several
  persons, an administrator token in each person's Porelo would let any one of them take over or deactivate another
  person's tasks and accounts.
- **Porelo hands a task's own secrets only to its `retire`.** `enroll` run again for a task receives no
  earlier task map, and `clear --project` receives only `setup`'s maps, never a task's. A random password
  printed in a task's `secrets` would be lost to both, so a task whose token was lost could not be taken back
  by `enroll` and a task Porelo forgot without a `retire` could not be removed by `clear --project`.
  Deriving each password from `PORELO_MATRIX_MACHINE_SECRET` lets `setup`, `enroll`, `retire` and
  `clear --project` log in as any account of that login, leave the conversation's room and log out every session,
  so no administrator is needed and the name can be used again.

**Risk accepted:** whoever holds a person's `account` (`PORELO_MATRIX_MACHINE_SECRET`) can derive the
password of every account of that login - `@porelo.<login>`, its relays and its tasks - and act as any
of them on the machine's homeserver. It gives no reach over another login's accounts, which are derived from
that person's secret, nor over the person's own account. Porelo keeps `account` in the person's vault. A
person whose `account` is lost cannot take the names back; the host's `expel` removes them, and the person comes back
under another login.

**What would change the answer:** Porelo handing every task's kept secrets to `enroll` and `clear --project`
too, so each account could have an independent random password of its own; or Matrix offering scoped
provisioning credentials per login namespace.

## A conversation within a project has a room of its own, made and ended by the gate

**Decided:** each conversation within a project, such as a plan's, is a room of its own with a relay of its own, only on
the machine's homeserver behind its gate. The gate makes the room as the homeserver's administrator for the login it
reads from the socket and invites that login alone; the Porelo of a login in it lets others of the machine in, never a
task, and only the maker's takes them out. The gate also ends it: read-only, its content kept. No verb deletes such a room: `clear --project` takes only
Porelo's own accounts out.

**Why:** what is said about one plan must reach neither another plan's agents nor people who are not in it, and only a
room of its own makes the homeserver hold that. A login alone can make no room under a reserved alias. A request
that named whom to invite would let one login bring
another's account into a room, so it names nobody. The content is archived nowhere, so nothing may delete it.

**The names** join project and conversation with `+`: the gate refuses a `/` in any path, escaped too, and a `-` would
let two pairs share one name.

**Risk accepted:** the gate knows logins, not a project's members, so any login of the host can open a conversation of
a project's name first. It reads nothing by it; the login it took the name from is refused (78) and has to name
another. In an ended room a person can still change the name they show, which the homeserver lets every member do.

**What would change the answer:** an archive of a conversation's content, after which its room may go; a list of a
project's members the gate can read.

## A task account in another conversation is refused, not renamed

**Decided:** a task's account is `@<task>.<login>`, named by the task and the login. When `enroll` or `retire` meets
one that is joined or invited in another of Porelo's rooms, it refuses with 78 before its sessions end, and names the
other room. An account in the conversation's own room, or in none, is taken back.

**Why:** a task is in one conversation. Taking such an account over would log every other session out, so the other
conversation's task would lose its token at once; retiring it would take that task out of its room. Porelo names a
task `porelo-<project>-<task>`, which two pairs never share, so a clash comes only from a Porelo that named tasks
otherwise or a task named by hand. Naming the account by the pair instead would give every enrolled task a new
address Porelo keeps, for a case the names already prevent.

**What would change the answer:** task names that two projects can share again, or several projects' tasks meant
to act as one account.
## Identity by the host's login, registration by the gate

**Decided:** on a shared host, every Matrix client reaches a Unix socket whose gate binds requests
to the host login obtained from `SO_PEERCRED`. The homeserver's socket and administrator token are
private to its own account. The gate registers only that login's available names, creates the
administrator before client registration, binds access tokens with `whoami`, and permits reserved
aliases (`porelo-…`) for no client: the gate makes a conversation's room under its alias as the administrator.
Password sign-in remains available;
SSO trades the host login for a short-lived gate token and an administrator-issued session.

**Why:** a shared TCP loopback port cannot identify the caller and can be taken by another account
while the homeserver is down. A private homeserver socket and a separately admitted client socket
bind both ends to the accounts that own them. The gate reads the admitted group for every request
so locking a login also locks an existing client connection.

**Accepted risks:** another user of a person's own machine can use that person's SSH forward. The
forward is authenticated as the host login that established it; separate machine sessions would
need a further authentication factor to change this exposure. A sync already held open completes
at its own timeout after a group change, because the admission check happens at request time;
immediate cancellation would require tracking and interrupting outstanding syncs. A gate login
token lives up to two minutes in a file only the homeserver account reads, as a hash with its login
and expiry, and is consumed under a shared lock. Processes of that trusted account can read or
alter these records; a separate credential service would be needed to narrow that trust boundary.
The gate reads a request's body whole, up to 64 MiB, before it decides whether the caller may send
it, so one person can make the homeserver's account hold that much per connection. The gate checks
a file of its own and then reads it, and the file can change in between; only the homeserver's
account writes those files. When the session made for a login fails after it was made, the gate
does not log that session out. In gate mode the host's port 8008 stays published, mapped to the
container's 8009, where nothing listens. SSO redirects under `/_matrix/client/r0/` are refused;
clients use `v3`. A size limit before reading, an atomic read, a logout on failure or an unpublished
port would each close one of these; none of them lets a person act as another login.

## A person's own machine holds their Matrix port in the system manager

**Decided:** on a person's own machine the installation names a port for the person, and the system unit
`porelo-matrix-client@<login>.socket` holds it on `127.0.0.1` and `[::1]` from boot until the Matrix feature is
removed. Each connection reaches the gate's socket through `systemd-socket-proxyd` running as the person, so the gate
knows them by `SO_PEERCRED` as it does behind an SSH forward. The package ships the templates without a port and
enables nothing; the installation writes the drop-in and enables the instance.

**Why:** a user socket exists only while the person's user manager runs, so a logout would free the port, and another
account could bind it and receive what the person's client sends, their password included. The system manager binds
both loopback addresses before any login and keeps them; a browser may try `::1` first, and an unheld `[::1]` beside a
held `127.0.0.1` can be bound by anybody. `User=%i` takes the person's groups from the user database when the proxy
starts, so the gate's group admits them without a new login.

**Accepted risk:** every local process, of every account, reaches the port at any time and acts as the person toward
the gate. On a person's own machine the other accounts are the person's own; a shared host keeps the SSH forward,
which ties a connection to the host login that made it. After the feature is removed the port is free again, and a
client still pointed at it is the person's own choice.

**What would change the answer:** a machine whose other accounts belong to other people, or a client that can
authenticate the local socket itself (a Unix socket instead of TCP).

## No open port beside the gate

**Decided:** behind the gate the homeserver's loopback port is closed: `gate --prepare` writes
`PORELO_MATRIX_INNER_PORT=8009`, a container port nothing listens on. A `homeserver.conf` in gate mode that leaves the
port open is refused: the gate forbids every caller, and the verbs run in the homeserver's account, `expel` and `hold`
end 78, until `gate --prepare` closes it and the homeserver's unit is started again. Rooms, accounts and the
administrator's token stay.

**Why:** an open port reaches the homeserver past every rule of the gate: a login outside `porelo-people`, an
expelled login, a name that is not the caller's, a reserved alias. A person whose login is locked would act on with a
token the gate gave them. The unit publishes the port when it starts, so only a start after `gate --prepare` closes
it; refusing until then keeps the gate from serving anybody while the port stands open.

**What would change the answer:** a homeserver unit that publishes no TCP port at all in gate mode.

## The homeserver holds its feature while it keeps rooms, and lets go only at a counted zero

**Decided:** behind the gate, a holder of the homeserver's account holds the installation's feature `matrix` from its
start and lets go only when it has counted no room the administrator is joined to but its own admin room. The gate
asks it to hold before it makes a conversation's room; `restore`, which brings rooms back, has it hold first and count
again after. It is woken on a Unix socket in the account's runtime directory.

**Why:** the rooms live in the homeserver's volume, so they exist while the homeserver is stopped, restarted or
crashed; a hold bound to the running homeserver, or one that lets go when it cannot count, would let a removal take
them away. Counting every joined room, not only those with a conversation's alias, keeps a room a crash left without
its alias. Holding before a room is made closes the gap between the room and the next count. A socket answers when the
hold stands, which a signal cannot; only the account itself can open it.

**Accepted risks:** while the holder restarts after a crash (2 seconds) nothing holds. An account that puts its own
homeserver in gate mode starts a holder of its own and can keep the feature from being removed; every account may
hold a feature, and the removal names it. A holder that keeps the feature for rooms nobody wants is stopped by its
account or by root before the removal is run again.

**What would change the answer:** conversations kept elsewhere than in the homeserver's volume, or a removal that
archives the rooms first.

## A verb is traced, the gate is not

**Decided:** a verb Porelo runs records one span over one client span for each of its requests. A request is named by
its route, and the client takes no path as text, so an address cannot be recorded by mistake. The gate, `gate
--prepare`, `hold` and `room wait` record nothing, and the wait for a starting homeserver is one request as a whole.

**Why:** a message's way through a host is followed in one trace, and a slow homeserver shows as such. Whoever may read
a host's telemetry is not thereby allowed to know who talks in which room: a trace of the gate would show when a
person's Matrix client asks for what, even with every name left out. `room wait` asks without end and is ended by a
signal, so its span would never be sent and its requests would lie under none. A start is tried every 200 ms, so one
restore would send hundreds of failed requests that say nothing.

**What would change the answer:** telemetry only the person themselves can read, or a wait of `room` that ends by
itself.

## A failed request is tried again only where that is safe, and without a breaker

**Decided:** a read that meets a lost connection or a 5xx is tried again, up to 4 tries with a growing wait, all within
the time limit of one request, and so is a write whose second try changes nothing more. Any other write is sent once,
and after a lost answer what it was to make is looked up. A 429 is never tried again: the verb ends with 75 and names the
wait. The gate passes a person's request on once. There is no circuit breaker.

**Why:** a homeserver that is starting or restarting fails for a moment, and a verb that ends there leaves its caller to
repeat everything the verb had done. A read changes nothing, and an event is one by its transaction id, so asking twice is as
good as once. A room, an account or an invitation made twice is not, and one whose answer is lost may stand: without the
look-up the verb would end on work that is done, and a password or a session made for it would be lost. One limit for all tries keeps every caller's own limit true. Porelo calls again after a 75,
so waiting out a rate limit inside the verb would hold it for nothing. A verb ends at its first lasting failure, so a
breaker, which protects a program that keeps asking, would have nothing to do. A person's Matrix client tries again by
itself, and the gate doing so too would multiply its requests.

**What would change the answer:** a verb that runs without end and asks on its own, or a homeserver that answers 5xx to
what it refuses for good.
