package io.legado.app.ui.file;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/**
 * Test-only bridge for the actual Linux fixture. Robolectric 4.14.1's ShadowLinux
 * returns inode zero for stat/lstat, aliases lstat to stat, returns stat(null)
 * for fstat and cannot open a directory via RandomAccessFile. Production is
 * deliberately fail-closed in those circumstances.
 *
 * Every scoped operation below is a real host syscall; opaque Java descriptor
 * tokens refer to live kernel descriptors owned by the single, short-lived
 * Python helper. In particular fstat never reopens the path after rename.
 * No production API, content access, synthetic success/stamp or storage grant.
 */
@Implements(value = Os.class, minSdk = 26)
public final class HostFileManageOs {
    private static final Map<FileDescriptor, Integer> descriptors = new IdentityHashMap<>();
    private static String root;
    private static Process process;
    private static BufferedWriter input;
    private static BufferedReader output;

    private static final String WORKER = """
        import base64, errno, os, sys
        root = sys.argv[1]
        fds = set()
        flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC
        def path(token):
            p = os.fsdecode(base64.b64decode(token, validate=True))
            if os.path.normpath(p) != p or not (p == root or p.startswith(root + os.sep)):
                raise OSError(errno.EACCES, 'outside fixture')
            return p
        def stat(s):
            return [s.st_dev, s.st_ino, s.st_mode, s.st_nlink, s.st_uid, s.st_gid,
                    s.st_rdev, s.st_size, int(s.st_atime), int(s.st_mtime), int(s.st_ctime),
                    s.st_blksize, s.st_blocks]
        print('READY', flags, flush=True)
        try:
            for line in sys.stdin:
                parts = line.strip().split()
                try:
                    op, arg = parts[:2]
                    if op == 'lstat':
                        result = stat(os.lstat(path(arg)))
                    elif op == 'open':
                        if int(parts[2]) != flags or int(parts[3]) != 0:
                            raise OSError(errno.EINVAL, 'unexpected read-only flags')
                        fd = os.open(path(arg), flags)
                        fds.add(fd)
                        result = [fd]
                    elif op in ('fstat', 'close'):
                        fd = int(arg)
                        if fd not in fds:
                            raise OSError(errno.EBADF, 'unknown descriptor')
                        if op == 'fstat':
                            result = stat(os.fstat(fd))
                        else:
                            os.close(fd)
                            fds.remove(fd)
                            result = []
                    else:
                        raise OSError(errno.EINVAL, 'unknown operation')
                    print('OK', *result, flush=True)
                except OSError as exc:
                    print('ERR', exc.errno or errno.EIO, flush=True)
        finally:
            for fd in fds:
                os.close(fd)
        """;

    static synchronized void start(File fixtureRoot) throws IOException {
        if (process != null) throw new IllegalStateException("fixture bridge already active");
        if (!"Linux".equals(System.getProperty("os.name"))) {
            throw new IllegalStateException("native file fixture requires Linux kernel syscalls");
        }
        root = fixtureRoot.getCanonicalPath();
        process = new ProcessBuilder("python3", "-u", "-c", WORKER, root)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        input = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.US_ASCII));
        output = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.US_ASCII));
        int expected = OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK | OsConstants.O_CLOEXEC;
        String greeting = output.readLine();
        if (!("READY " + expected).equals(greeting)) {
            throw new IllegalStateException("Linux fixture helper unavailable or flag ABI mismatch: " + greeting);
        }
    }

    static synchronized void stop() throws Exception {
        Process active = process;
        if (active == null) return;
        int unclosed = descriptors.size();
        try {
            input.close();
            if (!active.waitFor(5, TimeUnit.SECONDS)) {
                active.destroyForcibly();
                throw new IllegalStateException("Linux fixture helper did not terminate");
            }
            if (active.exitValue() != 0) throw new IllegalStateException("Linux fixture helper failed");
            if (unclosed != 0) throw new IllegalStateException("file browser leaked " + unclosed + " descriptor leases");
        } finally {
            output.close();
            descriptors.clear();
            process = null;
            root = null;
            input = null;
            output = null;
        }
    }

    private static boolean scoped(String path) {
        return root != null && path != null && (path.equals(root) || path.startsWith(root + File.separator));
    }

    private static String encode(String path) {
        return Base64.getEncoder().encodeToString(path.getBytes(StandardCharsets.UTF_8));
    }

    private static long[] request(String operation, String argument) throws ErrnoException {
        try {
            input.write(operation + " " + argument);
            input.newLine();
            input.flush();
            String line = output.readLine();
            if (line == null) throw new IOException("fixture helper terminated");
            String[] fields = line.split(" ");
            if ("ERR".equals(fields[0]) && fields.length == 2)
                throw new ErrnoException(operation, Integer.parseInt(fields[1]));
            if (!"OK".equals(fields[0])) throw new IOException("invalid fixture syscall response");
            long[] values = new long[fields.length - 1];
            for (int i = 1; i < fields.length; i++) values[i - 1] = Long.parseLong(fields[i]);
            return values;
        } catch (IOException | NumberFormatException error) {
            // Bad fixture transport is an explicit test failure, not a fake
            // successful syscall or a misleading product error.
            throw new AssertionError("Linux fixture syscall transport failed", error);
        }
    }

    private static StructStat struct(long[] s) {
        if (s.length != 13) throw new AssertionError("invalid fixture stat field count");
        return new StructStat(s[0], s[1], Math.toIntExact(s[2]), s[3], Math.toIntExact(s[4]),
                Math.toIntExact(s[5]), s[6], s[7], s[8], s[9], s[10], s[11], s[12]);
    }

    // Match ShadowOs's default when this scoped test replaces its shadow;
    // these tests never configure a custom sysconf value.
    @Implementation
    protected static long sysconf(int name) {
        return -1;
    }

    @Implementation
    protected static synchronized StructStat lstat(String path) throws ErrnoException {
        if (!scoped(path)) return Shadow.directlyOn(Os.class, "lstat", ClassParameter.from(String.class, path));
        return struct(request("lstat", encode(path)));
    }

    @Implementation
    protected static synchronized FileDescriptor open(String path, int flags, int mode) throws ErrnoException {
        if (!scoped(path)) return Shadow.directlyOn(Os.class, "open", ClassParameter.from(String.class, path),
                ClassParameter.from(int.class, flags), ClassParameter.from(int.class, mode));
        long[] result = request("open", encode(path) + " " + flags + " " + mode);
        if (result.length != 1) throw new AssertionError("invalid open response");
        FileDescriptor token = new FileDescriptor();
        descriptors.put(token, Math.toIntExact(result[0]));
        return token;
    }

    @Implementation
    protected static synchronized StructStat fstat(FileDescriptor fd) throws ErrnoException {
        Integer handle = descriptors.get(fd);
        if (handle == null) return Shadow.directlyOn(Os.class, "fstat", ClassParameter.from(FileDescriptor.class, fd));
        return struct(request("fstat", handle.toString()));
    }

    @Implementation
    protected static synchronized void close(FileDescriptor fd) throws ErrnoException {
        Integer handle = descriptors.get(fd);
        if (handle == null) {
            Shadow.directlyOn(Os.class, "close", ClassParameter.from(FileDescriptor.class, fd));
            return;
        }
        request("close", handle.toString());
        descriptors.remove(fd);
    }
}
