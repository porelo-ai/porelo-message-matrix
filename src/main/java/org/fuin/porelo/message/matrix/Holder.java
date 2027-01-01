package org.fuin.porelo.message.matrix;

import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Clock;
import org.jspecify.annotations.Nullable;

/**
 * Holds the homeserver's feature exactly while it keeps a conversation room: given each count of
 * rooms, it takes the shared lock and writes its record, rewrites the reason, or lets both go at
 * zero. Safe to call from the shutdown hook beside the holder's own thread. One descriptor and one
 * record for the whole process, as Porelo's feature locks define a holder with several reasons.
 */
final class Holder implements AutoCloseable {

    /** The count of a hold taken before the rooms were counted. */
    static final int UNCOUNTED = Integer.MAX_VALUE;

    private final Path lock;
    private final Clock clock;
    private final PrintStream err;
    private @Nullable FeatureLock held;
    private @Nullable HolderRecord record;
    private int rooms;
    private boolean closed;

    Holder(final Path lock, final Clock clock, final PrintStream err) {
        this.lock = lock;
        this.clock = clock;
        this.err = err;
    }

    /**
     * Brings the hold in line with {@code count} rooms kept. A feature being taken out or not
     * installed holds nothing and says so; the next count tries again. A record that cannot be
     * written keeps the lock held and is said, since the lock alone keeps a removal out; the next
     * count writes it again. A lock that cannot be checked fails.
     */
    synchronized void count(final int count) throws Failure {
        if (closed || count <= 0) {
            release();
            return;
        }
        FeatureLock current = held;
        if (current == null) {
            final FeatureLock taken;
            try {
                taken = FeatureLock.share(lock);
            } catch (final Failure failure) {
                if (failure.exitCode() == Exit.TEMPORARY
                        || failure instanceof FeatureLock.NotInstalled) {
                    err.println(
                            Main.NAME
                                    + ": hold: "
                                    + failure.getMessage()
                                    + "; "
                                    + (count == UNCOUNTED
                                            ? "conversation rooms not counted yet"
                                            : count + " kept")
                                    + ", held from the next count on");
                    return;
                }
                throw failure;
            }
            held = taken;
            current = taken;
            rooms = 0;
        }
        if (count != rooms) {
            try {
                HolderRecord named = record;
                if (named == null) {
                    named = HolderRecord.ofThisProcess(lock, current.feature(), clock.instant());
                    record = named;
                }
                named.write(why(count));
                rooms = count;
            } catch (final Failure failure) {
                err.println(
                        Main.NAME
                                + ": hold: "
                                + failure.getMessage()
                                + "; the lock stays held, the record is written at the next count");
            }
        }
    }

    /**
     * Holds before anything is counted: at the holder's start, and before a verb makes a room, so a
     * room never stands while nothing holds. Only a counted zero lets it go again.
     */
    synchronized void provisional() throws Failure {
        if (held == null) {
            count(UNCOUNTED);
        }
    }

    /** Whether the feature's lock is held now. */
    synchronized boolean holds() {
        return held != null;
    }

    /** The reason in general words: a count, never a room's or project's name. */
    static String why(final int count) {
        if (count == UNCOUNTED) {
            return "keeps conversation rooms not counted yet";
        }
        return "keeps " + count + (count == 1 ? " conversation room" : " conversation rooms");
    }

    /** Removes the record, then lets the lock go; a count after holds nothing. */
    @Override
    public synchronized void close() throws Failure {
        closed = true;
        release();
    }

    private void release() throws Failure {
        final FeatureLock lockHeld = held;
        if (lockHeld == null) {
            return;
        }
        try {
            if (record != null) {
                record.remove();
            }
        } finally {
            lockHeld.close();
            held = null;
            record = null;
            rooms = 0;
        }
    }
}
