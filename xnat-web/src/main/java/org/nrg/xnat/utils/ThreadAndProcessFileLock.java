package org.nrg.xnat.utils;

import com.google.common.base.MoreObjects;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.DigestUtils;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.preferences.SiteConfigPreferences;

import javax.annotation.Nullable;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Provides a class that locks a file so that only a single thread or
 * process may access it.  Note that all the classes have to try to get the
 * fileLock, this is simply a synchronization tool and will not work if some
 * threads or processes do not first try to acquire the fileLock.
 *
 * <p>
 * <p>
 * The inter-process locking is done using Java NIO file locks on a dummy file (so we
 * don't have to open a channel prior to having the lock). Because "file
 * locks are held on behalf of the entire Java virtual machine. They are not
 * suitable for controlling access to a file by multiple threads within the same
 * virtual machine", we need another solution for intra-process (aka inter-thread) locking.
 *
 * <p>
 * <p>
 * The intra-process (aka inter-thread) locking is done with a Java ReadWriteLock,
 * shared between instances of this ThreadAndProcessFileLock class. In order to achieve
 * this sharing, a static mapping of files -> ThreadAndProcessFileLock instances has to
 * be maintained and synchronized on.
 *
 * <p>
 * <p>
 * See SunLabsAST's
 * <a href="https://github.com/SunLabsAST/Minion/blob/master/src/com/sun/labs/minion/util/FileLock.java">FileLock.java</a>
 */
@Slf4j
public class ThreadAndProcessFileLock {

    // Associates a File with the ThreadAndProcessFileLock whose ReadWriteLock is shared by everything accessing that
    // file, along with the number of current accessors. Entries are only created, updated, and removed through the
    // atomic ConcurrentHashMap compute methods, so concurrent access to different files can't corrupt the map and the
    // lock and its accessor count can't get out of sync.
    //
    // ConcurrentHashMap locks per table bin, and the table grows with the number of entries. The initial capacity makes
    // sure it starts with at least as many bins as the 128-stripe lock this map replaced, so there's no more contention
    // between unrelated files than before while only a few files are locked.
    private final static int INITIAL_CAPACITY = 128;
    private final static ConcurrentMap<File, LockEntry> FILE_LOCKS = new ConcurrentHashMap<>(INITIAL_CAPACITY);

    private static SiteConfigPreferences PREFERENCES;

    public static final String LOCKFILE_PREFIX = "lock-";

    public static ThreadAndProcessFileLock getThreadAndProcessFileLock(File file,
                                                                       boolean readOnly)
            throws IOException {
        final ThreadAndProcessFileLock[] lock = new ThreadAndProcessFileLock[1];
        try {
            FILE_LOCKS.compute(file, (key, entry) -> {
                try {
                    if (entry == null) {
                        lock[0] = new ThreadAndProcessFileLock(key, readOnly);
                        return new LockEntry(lock[0]);
                    }
                    // Another thread is accessing this file, too. Use its ReadWriteLock
                    lock[0] = new ThreadAndProcessFileLock(entry.lock, key, readOnly);
                    entry.accessors++;
                    return entry;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        return lock[0];
    }

    public static void removeThreadAndProcessFileLock(File file) {
        FILE_LOCKS.computeIfPresent(file, (key, entry) -> {
            if (--entry.accessors > 0) {
                return entry;
            }
            try {
                Files.deleteIfExists(entry.lock.dummyFile.toPath());
            } catch (IOException e) {
                log.error("Unable to delete dummy file", e);
            }
            // Returning null removes the entry from the map
            return null;
        });
    }

    /**
     * Holds the shared lock for a file and the number of current accessors. Only read or modified inside the
     * {@link #FILE_LOCKS} compute methods, which serialize access per key, so the count doesn't need to be atomic.
     */
    private static final class LockEntry {
        private final ThreadAndProcessFileLock lock;
        private int accessors = 1;

        private LockEntry(final ThreadAndProcessFileLock lock) {
            this.lock = lock;
        }
    }

    /**
     * Recursively deletes empty parent directories up to (but not including) the top-level directory.
     *
     * @param directory the directory to check and potentially delete
     * @param topLevelPath the top-level path to stop at (e.g., the cache path)
     */
    private static void deleteEmptyParentDirectories(Path directory, String topLevelPath) {
        if (directory == null) {
            return;
        }

        Path topLevel = Paths.get(topLevelPath, "file-locks");

        // Stop if we've reached or gone above the top-level directory
        if (!directory.startsWith(topLevel) || directory.equals(topLevel)) {
            return;
        }

        try {
            // Try to delete the directory - this will only succeed if it's empty
            if (Files.isDirectory(directory) && Files.deleteIfExists(directory)) {
                // If successful, recursively try to delete the parent
                deleteEmptyParentDirectories(directory.getParent(), topLevelPath);
            }
        } catch (IOException e) {
            // Directory is not empty or cannot be deleted, stop here
            log.debug("Could not delete directory {}: {}", directory, e.getMessage());
        }
    }

    // The file this lock is for, named when the lock times out
    private final File file;
    // The dummy file on which we synchronize for inter-process reading & writing
    private File dummyFile;
    private RandomAccessFile dummyRAF;
    private FileChannel channel;

    // Are we just trying to read?
    private boolean readOnly;

    // For managing inter-process reading & writing
    @Nullable
    private FileLock fileLock;

    // For managing inter-thread reading & writing, shared between instances
    private final ReadWriteLock mutex;

    // The ReadLock or WriteLock for the current instance
    private final Lock threadLock;

    /**
     * Creates a ThreadAndProcessFileLock that will wait timeout units to acquire the read or write
     * (per readOnly parameter) java.nio.channels.FileLock on the channel. This <em><b>does not</b></em>
     * fileLock the file; use the <code>acquireLock</code> method for that.
     *
     * @param file     the file
     * @param readOnly Is this a readonly lock?
     */
    private ThreadAndProcessFileLock(File file, boolean readOnly) throws IOException {
        this(null, file, readOnly);
    }

    /**
     * Creates a ThreadAndProcessFileLock that will share a ReadWriteLock with another ThreadAndProcessFileLock instance
     *
     * @param file     the file
     * @param l        the ThreadAndProcessFileLock whose ReadWriteLock we want to share
     * @param readOnly Is this a readonly lock?
     */
    private ThreadAndProcessFileLock(ThreadAndProcessFileLock l, File file, boolean readOnly) throws IOException {
        // Have to share the mutex for thread locking
        this.mutex = l == null ? new ReentrantReadWriteLock() : l.mutex;
        this.threadLock = readOnly ? mutex.readLock() : mutex.writeLock();
        this.readOnly = readOnly;
        this.file = file;

        // Open channel on the dummy file to synchronize across processes
        this.dummyFile = getLockFileForFile(file);
        openDummyRAF(true);
        this.channel = dummyRAF.getChannel();

        // Store the inter-process file channel file lock so we can unlock it
        this.fileLock = null;
    }

    private String getCachePath() {
        // Reading the preference is a database round trip, and every lock cycle needs the path (twice per
        // catalog at archive time). The path is read once and kept until the cachePath
        // preference changes (CachePathHandlerMethod calls cachePathChanged, on every node when the distributed
        // events plugin relays the change) or the preferences bean is replaced.
        final SiteConfigPreferences preferences = getSiteConfigPreferences();
        final CachedPath            cached      = CACHE_PATH;
        if (cached != null && cached.preferences == preferences) {
            return cached.path;
        }
        final String path = preferences == null ? System.getProperty("java.io.tmpdir") : preferences.getCachePath();
        CACHE_PATH = new CachedPath(preferences, path);
        return path;
    }

    /**
     * Forgets the cache path read from the preferences, so the next lock reads it again.
     */
    public static void cachePathChanged() {
        CACHE_PATH = null;
    }

    private record CachedPath(SiteConfigPreferences preferences, String path) {}

    private static volatile CachedPath CACHE_PATH;

    /**
     * Create the lock-file File corresponding to the provided file.
     *
     * Takes a file path /x/y/z and creates lock file.
     * If length of path /x/y/z is greater than 255
     * lockfile is created at <cache-path>/file-locks/<LOCKFILE_PREFIX><MD5 hash of /x/y/z>
     * else lockfile is created at <cache-path>/file-locks/<LOCKFILE_PREFIX> + hyphen-substituted path.
     * Substitution patterns:
     * Linux /a/b/c → -a-b-c
     * Windows C:\Users\x → -C-Users-x
     * Windows network path \\server\share\a → ---server-share-a
     *
     * @param file Generate the lock file for this file
     * @return the lock file.
     */
    private File getLockFileForFile(File file) throws IOException {
        final String filePathString = file.getCanonicalPath();
        Path path;
        final Path filePath = Paths.get(filePathString);
        final Path root = filePath.getRoot();
        // replaceAll both drops the colon on Windows and removes the leading slash on *nix so it doesn't get two
        // hyphens
        final String safeRoot = root.toString().replaceAll("[:/]", "");
        final String subpath = root.relativize(filePath).toString();
        final String transformedFilePath = "-" + (safeRoot + subpath).replace(File.separator, "-");

        if (LOCKFILE_PREFIX.length() + transformedFilePath.length() < 256) {
            path = Paths.get(getCachePath(), "file-locks", LOCKFILE_PREFIX.concat(transformedFilePath));
        } else {
            path = Paths.get(getCachePath(),"file-locks", LOCKFILE_PREFIX.concat( DigestUtils.md5Hex(filePathString)));
        }
        return path.toFile();
    }

    private SiteConfigPreferences getSiteConfigPreferences() {
        if (PREFERENCES == null) {
            PREFERENCES = XDAT.getSiteConfigPreferences();
        }
        return PREFERENCES;
    }

    /**
     * Open Random Access File for dummyFile, retry once if this fails in case the issue is another process deleting the
     * dummyFile at the exact time we're trying to open it
     *
     * @param retry catch one FNF and retry
     * @throws FileNotFoundException if the given file object does not denote an existing, writable regular file and a new regular file of
     *                               that name cannot be created, or if some other error occurs while opening or creating the file
     */
    private void openDummyRAF(boolean retry) throws FileNotFoundException {
        try {
            final Path parentPath = dummyFile.toPath().getParent();
            if (parentPath != null && !Files.exists(parentPath)) {
                Files.createDirectories(parentPath);
            }
            dummyRAF = new RandomAccessFile(dummyFile, "rw");
        } catch (FileNotFoundException e) {
            if (retry) {
                try {
                    Thread.sleep(100L);
                } catch (InterruptedException e2) {
                    // ignore
                }
                openDummyRAF(false);
            } else {
                throw e;
            }
        } catch (IOException e) {
            if (retry) {
                try {
                    Thread.sleep(100L);
                } catch (InterruptedException e2) {
                    // ignore
                }
                openDummyRAF(false);
            } else {
                throw new RuntimeException("An error occurred trying to create a lock file", e);
            }
        }
    }

    /**
     * Acquires the fileLock on the file.  This code will try repeatedly to
     * acquire the fileLock.
     *
     * @param timeout the timeout to use when trying to acquire the fileLock
     * @param units   the units for the timeout.  This will be converted to milliseconds, so beware of truncation!
     * @throws IOException when the fileLock cannot be acquired within
     *                     the specified timeout or if there is an I/O error while obtaining
     *                     the fileLock
     */
    public void tryLock(long timeout, TimeUnit units) throws IOException {
        long timeoutTime = System.currentTimeMillis() + units.toMillis(timeout);
        do {
            // Try for both the thread lock and the file lock
            try {
                if (threadLock.tryLock(250L, TimeUnit.MILLISECONDS)) {
                    boolean locked = false;
                    try {
                        locked = tryFileLock();
                    } catch (IOException | RuntimeException | Error e) {
                        // The thread lock is shared by every accessor of this file in this JVM. If it isn't released
                        // here, the caller never gets to unlock() and every other accessor waits it out and times out.
                        threadLock.unlock();
                        closeQuietly();
                        throw e;
                    }
                    if (locked) {
                        return;
                    }
                    threadLock.unlock();
                }
            } catch (InterruptedException e) {
                // Ignore
            }
        } while (System.currentTimeMillis() <= timeoutTime);

        dummyRAF.close();
        throw new IOException("Timed out after " + describe(timeout, units) + " waiting for the " + (readOnly ? "read" : "write")
                              + " lock on " + file + "; another thread or process holds it");
    }

    private void closeQuietly() {
        try {
            dummyRAF.close();
        } catch (IOException e) {
            log.debug("Couldn't close the lock file {}", dummyFile, e);
        }
    }

    /** The wait as the caller gave it: "2 minutes", "1 second". */
    private static String describe(final long timeout, final TimeUnit units) {
        final String unit = units.name().toLowerCase(Locale.ROOT);
        return timeout + " " + (timeout == 1 ? unit.substring(0, unit.length() - 1) : unit);
    }

    /**
     * Release the fileLock on the file, if the calling thread currently holds it.
     *
     * @throws IOException when the fileLock cannot be released.
     */
    public void unlock() throws IOException {
        if (fileLock != null) {
            try {
                fileLock.release(); // Is released when we close the channel, but just in case...
                fileLock = null;
            } catch (ClosedChannelException e) {
                fileLock = null;
            } catch (IOException e) {
                throw new IOException("Unable to release fileLock " + fileLock, e);
            }
        }

        try {
            if (channel.isOpen()) channel.close();
            dummyRAF.close();
        } catch (IOException e) {
            // ignore, just trying to cleanup
        }

        threadLock.unlock();
    }

    /**
     * Try to get the fileLock on the channel.
     *
     * @return <code>true</code> if we got the fileLock, <code>false</code>
     * otherwise.
     */
    public boolean tryFileLock() throws IOException {
        if (channel == null) return false;
        try {
            fileLock = channel.tryLock(0L, Long.MAX_VALUE, readOnly);
        } catch (OverlappingFileLockException ole) {
            // we already have the lock in this JVM
            return true;
        } catch (Error err) {
            // XNAT-8495 The java 8 version of sun.nio.ch.FileKey::create catches IOException and wraps it in an Error
            // TODO We can remove this after updating from java 8
            if (err.getCause() instanceof IOException) {
                throw (IOException) err.getCause();
            }
            throw err;
        }
        return fileLock != null;
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("readonly", readOnly)
                .add("fileLock", fileLock)
                .add("mutex", mutex)
                .add("threadlock", threadLock)
                .toString();
    }
}
