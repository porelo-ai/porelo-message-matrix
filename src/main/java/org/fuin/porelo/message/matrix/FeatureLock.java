package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;

/**
 * A shared {@code flock(2)} on a feature's lock file under {@code /run/porelo-features}, taken as
 * Porelo's feature locks define it: never waiting, refused while a removal holds the lock
 * exclusively. Java's own {@code FileChannel.lock} is an {@code fcntl} lock, which a removal's
 * {@code flock} never sees, so the lock is taken through the C library.
 */
final class FeatureLock implements AutoCloseable {

    /** The Matrix homeserver's feature lock. */
    static final Path MATRIX = Path.of("/run/porelo-features/matrix.lock");

    // Linux values, the same on x86-64 and arm64.
    private static final int O_RDONLY = 0;
    private static final int O_CLOEXEC = 0x80000;
    private static final int LOCK_SH = 1;
    private static final int LOCK_NB = 4;
    private static final int ENOENT = 2;
    private static final int EINTR = 4;
    private static final int EWOULDBLOCK = 11;

    private static final Linker LINKER = Linker.nativeLinker();
    private static final MemoryLayout ERRNO_LAYOUT = Linker.Option.captureStateLayout();
    private static final VarHandle ERRNO =
            ERRNO_LAYOUT.varHandle(MemoryLayout.PathElement.groupElement("errno"));
    private static final MethodHandle OPEN =
            LINKER.downcallHandle(
                    LINKER.defaultLookup().find("open").orElseThrow(),
                    FunctionDescriptor.of(
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT),
                    Linker.Option.captureCallState("errno"));
    private static final MethodHandle FLOCK =
            LINKER.downcallHandle(
                    LINKER.defaultLookup().find("flock").orElseThrow(),
                    FunctionDescriptor.of(
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT),
                    Linker.Option.captureCallState("errno"));
    private static final MethodHandle FSTAT =
            LINKER.downcallHandle(
                    LINKER.defaultLookup().find("fstat").orElseThrow(),
                    FunctionDescriptor.of(
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
    // struct stat: st_dev at 0 and st_ino at 8 on both; 144 bytes on x86-64, 128 on arm64.
    private static final long STAT_SIZE = 144;
    private static final MethodHandle CLOSE =
            LINKER.downcallHandle(
                    LINKER.defaultLookup().find("close").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));

    private final String feature;
    private final int descriptor;
    private boolean closed;

    private FeatureLock(final String feature, final int descriptor) {
        this.feature = feature;
        this.descriptor = descriptor;
    }

    /**
     * Takes {@code lock} shared without waiting. Refused with 75 while a removal holds it, with 69
     * when the feature is not installed or the lock cannot be checked; nothing is held then.
     */
    static FeatureLock share(final Path lock) throws Failure {
        final String feature = feature(lock);
        int descriptor = -1;
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment errno = arena.allocate(ERRNO_LAYOUT);
            descriptor =
                    (int)
                            OPEN.invokeExact(
                                    errno,
                                    arena.allocateFrom(lock.toString()),
                                    openFlags(System.getProperty("os.arch", "")));
            if (descriptor < 0) {
                final int error = (int) ERRNO.get(errno, 0L);
                throw error == ENOENT
                        ? notInstalled(feature)
                        : new Failure(
                                Exit.UNAVAILABLE,
                                "cannot check the lock of "
                                        + feature
                                        + ": open failed, errno "
                                        + error);
            }
            int result;
            int error;
            do {
                result = (int) FLOCK.invokeExact(errno, descriptor, LOCK_SH | LOCK_NB);
                error = result == 0 ? 0 : (int) ERRNO.get(errno, 0L);
            } while (result != 0 && error == EINTR);
            if (result != 0) {
                close(descriptor);
                throw error == EWOULDBLOCK
                        ? new Failure(
                                Exit.TEMPORARY,
                                feature + " is being taken out of this machine's installation")
                        : new Failure(
                                Exit.UNAVAILABLE,
                                "cannot check the lock of "
                                        + feature
                                        + ": flock failed, errno "
                                        + error);
            }
        } catch (final Failure failure) {
            throw failure;
        } catch (final Throwable ex) {
            if (descriptor >= 0) {
                close(descriptor);
            }
            throw new Failure(Exit.UNAVAILABLE, "cannot check the lock of " + feature + ": " + ex);
        }
        final FeatureLock held = new FeatureLock(feature, descriptor);
        // A removal that ended between the open and the lock left this descriptor on a file that
        // is no longer the feature's lock.
        if (!held.samefile(lock)) {
            held.close();
            throw new NotInstalled(feature, "its lock file was replaced while it was taken");
        }
        return held;
    }

    /**
     * How the lock file is opened on a processor, named as {@code os.arch} names it. {@code
     * O_NOFOLLOW} differs: x86-64's value is {@code O_LARGEFILE} on arm64, where a link would then
     * be followed. An unknown processor is refused with 69.
     */
    static int openFlags(final String arch) throws Failure {
        final int noFollow =
                switch (arch) {
                    case "amd64" -> 0x20000;
                    case "aarch64" -> 0x8000;
                    default ->
                            throw new Failure(
                                    Exit.UNAVAILABLE,
                                    "cannot check a feature's lock on the processor '"
                                            + arch
                                            + "'");
                };
        return O_RDONLY | O_CLOEXEC | noFollow;
    }

    /** The feature's name, from its lock file's. */
    String feature() {
        return feature;
    }

    /**
     * Whether the open descriptor is still the file at {@code lock}, by device and inode. The
     * descriptor's side comes from {@code fstat}, never {@code /proc/self/fd}, which a process made
     * not dumpable may not read.
     */
    private boolean samefile(final Path lock) throws Failure {
        final Map<String, Object> path;
        try {
            path = Files.readAttributes(lock, "unix:dev,ino", LinkOption.NOFOLLOW_LINKS);
        } catch (final NoSuchFileException gone) {
            return false;
        } catch (final IOException ex) {
            close();
            throw new Failure(
                    Exit.UNAVAILABLE,
                    "cannot check the lock of " + feature + ": " + ex.getMessage());
        }
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment stat = arena.allocate(STAT_SIZE, 8);
            if ((int) FSTAT.invokeExact(descriptor, stat) != 0) {
                close();
                throw new Failure(
                        Exit.UNAVAILABLE, "cannot check the lock of " + feature + ": fstat failed");
            }
            return path.get("dev") instanceof Number dev
                    && path.get("ino") instanceof Number ino
                    && dev.longValue() == stat.get(ValueLayout.JAVA_LONG, 0)
                    && ino.longValue() == stat.get(ValueLayout.JAVA_LONG, 8);
        } catch (final Failure failure) {
            throw failure;
        } catch (final Throwable ex) {
            close();
            throw new Failure(Exit.UNAVAILABLE, "cannot check the lock of " + feature + ": " + ex);
        }
    }

    private static Failure notInstalled(final String feature) {
        return new NotInstalled(feature);
    }

    /** The feature's lock file is missing: the feature is not installed, 69. */
    static final class NotInstalled extends Failure {

        private static final long serialVersionUID = 1L;

        NotInstalled(final String feature) {
            super(Exit.UNAVAILABLE, feature + " is not installed on this machine");
        }

        NotInstalled(final String feature, final String why) {
            super(Exit.UNAVAILABLE, feature + " is not installed on this machine: " + why);
        }
    }

    private static String feature(final Path lock) {
        final String name = String.valueOf(lock.getFileName());
        return name.endsWith(".lock") ? name.substring(0, name.length() - ".lock".length()) : name;
    }

    private static void close(final int descriptor) {
        try {
            final int ignored = (int) CLOSE.invokeExact(descriptor);
        } catch (final Throwable ex) {
            // Closing is best effort: the kernel lets the lock go when the process ends anyway.
        }
    }

    /** Lets the lock go. */
    @Override
    public void close() {
        if (!closed) {
            closed = true;
            close(descriptor);
        }
    }
}
