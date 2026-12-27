package com.rootfiles.app

import com.rootfiles.app.data.PasswordForm
import com.rootfiles.app.data.Prefs
import com.rootfiles.app.data.Store
import com.rootfiles.app.data.StoredPassword
import com.rootfiles.app.fs.ArchiveFs
import com.rootfiles.app.fs.EntryComparator
import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Format
import com.rootfiles.app.fs.Ids
import com.rootfiles.app.theme.Colours
import com.rootfiles.app.fs.KnownFolders
import com.rootfiles.app.fs.Mounts
import com.rootfiles.app.fs.Paths
import com.rootfiles.app.fs.RootFs
import com.rootfiles.app.fs.SpaceBudget
import com.rootfiles.app.fs.SmbFs
import com.rootfiles.app.fs.SortOrder
import com.rootfiles.app.ops.ArchiveKind
import com.rootfiles.app.shell.LsParser
import com.rootfiles.app.shell.Root
import com.rootfiles.app.shell.RootManager
import com.rootfiles.app.shell.ShellResult
import com.rootfiles.app.shell.ShellSession
import com.rootfiles.app.shell.quote
import com.rootfiles.app.ui.Opener
import com.rootfiles.app.ui.PropertiesDialogs
import com.rootfiles.app.ui.Search
import com.hierynomus.smbj.session.SMB2GuestSigningRequiredException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

class LogicTest {
    // --- listing ------------------------------------------------------------------------

    @Test fun parsesAndroidListing() {
        val lines = listOf(
            "total 120",
            "drwxrwx--x   4 system cache       4096 2009-01-01 05:30 cache",
            "lrw-r--r--   1 root   root          11 2009-01-01 05:30 bin -> /system/bin",
            "-rwsr-x---   1 root   shell      12345 2024-05-02 10:11:12 su",
            "crw-rw-rw-   1 root   root      1,   3 2024-05-02 10:00 null",
            "-rw-r--r--   1 u0_a12 u0_a12         0 2024-05-02 10:00 two  spaces --x",
            "ls: ./secret: Permission denied",
        )
        val entries = LsParser.parse(lines, "/dev")
        assertEquals(listOf("cache", "bin", "su", "null", "two  spaces --x"), entries.map { it.name })
        assertTrue(entries[0].isDir)
        assertEquals("rwxrwx--x", entries[0].perms)
        assertEquals("/system/bin", entries[1].linkTarget)
        assertEquals("/dev/bin", entries[1].path)
        assertEquals(12345L, entries[2].size)
        assertEquals("rwsr-x---", entries[2].perms)
        assertEquals(-1L, entries[3].size)
        assertEquals("/dev/two  spaces --x", entries[4].path)
        assertEquals("u0_a12", entries[4].owner)
    }

    @Test fun parsesListingOfASinglePath() {
        val e = LsParser.parseLine("-rw-r--r-- 1 root root 5 2024-05-02 10:00 /system/build.prop", "/system")!!
        assertEquals("build.prop", e.name)
        assertEquals("/system/build.prop", e.path)
    }

    /** Answers each command with the output the phone gave for the first key it contains. */
    private fun phone(vararg outputs: Pair<String, List<String>>): (String) -> ShellResult = { command ->
        ShellResult(outputs.firstOrNull { command.contains(it.first) }?.second.orEmpty(), emptyList(), 0)
    }

    // "ls -lA" and "ls -lAb" output from an Android 12 phone (toybox 0.8.4)
    private val fakedByName = """a\n-rw-r--r--\ 1\ root\ root\ 5\ 2024-05-02\ 10:00\ fake"""

    @Test fun aNameWithALineBreakIsOneEntry() {
        val entries = LsParser.list("/t", phone(
            "-1Ab" to listOf(fakedByName),
            "-lAb" to listOf("total 0", "-rw-rw-rw- 1 shell shell  0 2026-12-07 00:12 $fakedByName"),
            "ls -lA '" to listOf(
                "total 0",
                "-rw-rw-rw- 1 shell shell  0 2026-12-06 23:58 a",
                "-rw-r--r-- 1 root root 5 2024-05-02 10:00 fake",
            ),
        ))
        assertEquals(listOf("a\n-rw-r--r-- 1 root root 5 2024-05-02 10:00 fake"), entries.map { it.name })
        assertEquals("shell", entries.single().owner)
    }

    @Test fun aLinkTargetWithALineBreakCantFakeOrDisguiseEntries() {
        val details = listOf(
            "total 0",
            "lrwxrwxrwx 1 shell shell 50 2026-12-07 00:12 lnk -> t",
            "-rw-rw-rw- 1 root root 9 2024-05-02 10:00 zz",
            "-rw-rw-rw- 1 root root 9 2024-05-02 10:00 fake2",
            "-rw-rw-rw- 1 shell shell  0 2026-12-07 00:12 zz",
        )
        var statCommand = ""
        val entries = LsParser.list("/t") { command ->
            if (command.contains("stat")) statCommand = command
            phone(
                "-1Ab" to listOf("lnk", "zz"),
                "-lAb" to details,
                "stat" to listOf("-rw-rw-rw- 1 shell shell 0 1796582546"),
                "ls -lA '" to details,
            )(command)
        }
        assertEquals(listOf("lnk", "zz"), entries.map { it.name })
        assertTrue(entries[0].isLink)
        assertEquals("", entries[0].linkTarget)
        // the real details, not the ones the link's target pretends
        assertEquals("shell", entries[1].owner)
        assertEquals(0L, entries[1].size)
        assertEquals("rw-rw-rw-", entries[1].perms)
        assertEquals(1796582546000L, entries[1].modified)
        assertTrue(statCommand.contains("for f in 'zz';"))
    }

    @Test fun aNameStatCantCheckStaysWithItsDetailsUnknown() {
        val details = listOf(
            "total 0",
            "lrwxrwxrwx 1 shell shell 50 2026-12-07 00:12 lnk -> t",
            "-rw-rw-rw- 1 root root 9 2024-05-02 10:00 zz",
            "-rw-rw-rw- 1 shell shell  0 2026-12-07 00:12 zz",
        )
        val entries = LsParser.list("/t", phone("-1Ab" to listOf("lnk", "zz"), "-lAb" to details, "stat" to listOf("-")))
        assertEquals(listOf("lnk", "zz"), entries.map { it.name })
        assertEquals("/t/zz", entries[1].path)
        assertNull(entries[1].owner)
        assertEquals(-1L, entries[1].size)
    }

    @Test fun entriesThatComeOrGoBetweenTheTwoReadsAreLeftOut() {
        // as in /proc, where each "ls" is itself a new process
        val entries = LsParser.list("/proc", phone(
            "-1Ab" to listOf("1", "4001"),
            "-lAb" to listOf(
                "total 0",
                "dr-xr-xr-x   9 root           root               0 1970-07-04 06:12 1",
                "dr-xr-xr-x   9 shell          shell              0 2026-12-07 00:16 4002",
            ),
        ))
        assertEquals(listOf("1"), entries.map { it.name })
    }

    @Test fun escapedNamesReadBackExactly() {
        val names = listOf(
            """arrow\ ->\ y""", """back\\slash""", """c\001d\ee\rf""", """li\ nk""", """tab\tx""", "ünï", """dir\ 📁""",
        )
        val details = listOf(
            "total 0",
            """-rw-rw-rw- 1 shell shell  0 2026-12-07 00:12 arrow\ ->\ y""",
            """-rw-rw-rw- 1 shell shell  0 2026-12-07 00:12 back\\slash""",
            """-rw-rw-rw- 1 shell shell  0 2026-12-07 00:12 c\001d\ee\rf""",
            """lrwxrwxrwx 1 shell shell 18 2026-12-07 00:12 li\ nk -> back\slash""",
            """-rw-rw-rw- 1 shell shell  0 2026-12-07 00:12 tab\tx""",
            "-rw-rw-rw- 1 shell shell  0 2026-12-07 00:12 ünï",
            """-rw-rw-rw- 1 shell shell  0 2026-12-07 00:12 dir\ 📁""",
        )
        val entries = LsParser.list("/t", phone("-1Ab" to names, "-lAb" to details, "ls -lA '" to details))
        assertEquals(
            listOf("arrow -> y", "back\\slash", "c\u0001d\u001be\rf", "li nk", "tab\tx", "ünï", "dir 📁"),
            entries.map { it.name },
        )
        assertFalse(entries[0].isLink)
        assertEquals("/t/li nk", entries[3].path)
        assertEquals("back\\slash", entries[3].linkTarget)
    }

    @Test fun aSingleEscapedPathReadsBack() {
        val e = LsParser.parseLine("""lrwxrwxrwx 1 shell shell 18 2026-12-07 00:12 /data/local/tmp/li\ nk -> back\slash""", "/data/local/tmp")!!
        assertEquals("li nk", e.name)
        assertEquals("/data/local/tmp/li nk", e.path)
    }

    // --- shell (run against this computer's /bin/sh) --------------------------------------

    @Test fun shellSeparatesOutputErrorsAndExitCode() {
        assumeTrue(File("/bin/sh").exists())
        val shell = ShellSession(listOf("/bin/sh"), timeoutMillis = 10_000)
        val a = shell.run("echo one; echo two; echo oops >&2; false")
        assertEquals(listOf("one", "two"), a.out)
        assertEquals(listOf("oops"), a.err)
        assertEquals(1, a.code)
        // no newline at the end, and a command that tries to read the input
        val b = shell.run("printf 'three'; cat")
        assertEquals(listOf("three"), b.out)
        assertEquals(0, b.code)
        val c = shell.run("printf 'a\\n\\n'")
        assertEquals(listOf("a", ""), c.out)
        shell.close()
    }

    @Test fun quotingKeepsEveryCharacter() {
        assumeTrue(File("/bin/sh").exists())
        val folder = Files.createTempDirectory("rf").toFile()
        val nasty = "it's \$HOME `id` \"q\" ; & *.txt"
        val shell = ShellSession(listOf("/bin/sh"), timeoutMillis = 10_000)
        val target = File(folder, nasty).path
        assertTrue(shell.run("touch ${quote(target)}").ok)
        assertEquals(listOf(nasty), folder.list()!!.toList())
        assertEquals(listOf(nasty), shell.run("echo ${quote(nasty)}").out)
        shell.close()
        folder.deleteRecursively()
    }

    /** Runs the root save on this computer, with this user standing in for root. */
    private fun save(file: File, text: String, fakeBin: File? = null): Boolean {
        val me = ShellSession(listOf("/bin/sh"), timeoutMillis = 10_000).run { run("id -u").out.single().also { close() } }
        return save(file, text, me, fakeBin)
    }

    private fun save(file: File, text: String, root: String, fakeBin: File? = null): Boolean {
        val process = ProcessBuilder("/bin/sh", "-c", RootFs.saveScript(file.path, root)).apply {
            if (fakeBin != null) environment()["PATH"] = "${fakeBin.path}:${environment()["PATH"]}"
        }.start()
        process.outputStream.use { it.write(text.toByteArray()) }
        return process.waitFor() == 0
    }

    private fun inode(file: File) = Files.getAttribute(file.toPath(), "unix:ino")

    @Test fun savingSwapsInTheWholeFileAndKeepsItsMode() {
        assumeTrue(File("/bin/sh").exists())
        val folder = Files.createTempDirectory("rf").toFile()
        val file = File(folder, "it's a file").apply { writeText("old") }
        Files.setPosixFilePermissions(file.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-r-----"))
        val before = inode(file)
        assertTrue(save(file, "new"))
        assertEquals("new", file.readText())
        assertTrue(before != inode(file))
        assertEquals("rw-r-----", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())))
        assertEquals(listOf("it's a file"), folder.list()!!.toList())
        // a step that fails leaves the file as it was
        folder.setWritable(false)
        assertFalse(save(file, "newer"))
        assertEquals("new", file.readText())
        folder.setWritable(true)
        folder.deleteRecursively()
    }

    @Test fun savingNeverWritesThroughALinkPlantedNextToTheFile() {
        assumeTrue(File("/bin/sh").exists())
        val folder = Files.createTempDirectory("rf").toFile()
        val file = File(folder, "it's a file").apply { writeText("old") }
        val elsewhere = File(folder, "elsewhere").apply { writeText("keep") }
        Files.createSymbolicLink(File(folder, "it's a file.rf-new").toPath(), elsewhere.toPath())
        assertTrue(save(file, "new"))
        assertEquals("new", file.readText())
        assertEquals("keep", elsewhere.readText())
        folder.deleteRecursively()
    }

    @Test fun inAFolderOthersCanChangeTheSaveWritesInPlace() {
        // another app could swap a new file there for a link before its owner is set
        assumeTrue(File("/bin/sh").exists())
        val folder = Files.createTempDirectory("rf").toFile()
        folder.setWritable(true, false)
        val file = File(folder, "f").apply { writeText("old") }
        val before = inode(file)
        assertTrue(save(file, "new"))
        assertEquals("new", file.readText())
        assertEquals(before, inode(file))
        assertEquals(listOf("f"), folder.list()!!.toList())
        folder.deleteRecursively()
    }

    @Test fun withoutRootTheSaveWritesInPlace() {
        // Shizuku's shell user can't give a new file another app's owner
        assumeTrue(File("/bin/sh").exists())
        val folder = Files.createTempDirectory("rf").toFile()
        val file = File(folder, "f").apply { writeText("old") }
        val before = inode(file)
        assertTrue(save(file, "new", root = "0"))
        assertEquals("new", file.readText())
        assertEquals(before, inode(file))
        folder.deleteRecursively()
    }

    @Test fun aFileThatCantBeReplacedIsWrittenInPlace() {
        // a file a Magisk module mounts over refuses "mv" with "busy"
        assumeTrue(File("/bin/sh").exists())
        val folder = Files.createTempDirectory("rf").toFile()
        val bin = File(folder, "bin").apply { mkdir() }
        File(bin, "mv").apply { writeText("#!/bin/sh\necho busy >&2\nexit 1\n"); setExecutable(true) }
        val file = File(folder, "f").apply { writeText("old") }
        assertTrue(save(file, "new", bin))
        assertEquals("new", file.readText())
        assertEquals(listOf("bin", "f"), folder.list()!!.sorted())
        folder.deleteRecursively()
    }

    @Test fun permissionCommandsRunAsWritten() {
        assumeTrue(File("/bin/sh").exists())
        val folder = Files.createTempDirectory("rf").toFile()
        val inner = File(folder, "in ner").apply { mkdir() }
        val file = File(inner, "f").apply { writeText("x") }
        val shell = ShellSession(listOf("/bin/sh"), timeoutMillis = 10_000)
        assertTrue(shell.run(PropertiesDialogs.chmodScript(folder.path, Format.mode("rwxr-x---"), true, true)).ok)
        assertEquals("750", shell.run("stat -c %a ${quote(inner.path)}").out.single())
        assertEquals("640", shell.run("stat -c %a ${quote(file.path)}").out.single())
        shell.close()
        folder.deleteRecursively()
    }

    @Test fun ownerCommandUsesThePosixForm() {
        assertEquals("chown -R 'system:shell' '/a b'", PropertiesDialogs.chownScript("/a b", "system", "shell", true))
    }

    @Test fun checksumsMatchKnownValues() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", PropertiesDialogs.checksum("abc".byteInputStream(), "MD5"))
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            PropertiesDialogs.checksum("abc".byteInputStream(), "SHA-256"),
        )
    }

    // --- formatting and sorting -------------------------------------------------------------

    @Test fun permissionsRoundTrip() {
        for (mode in listOf(0, 420, 493, 511, 2541, 1517, 1023, 4095)) {
            assertEquals(mode, Format.mode(Format.perms(mode)))
        }
        assertEquals("rwsr-xr-x", Format.perms("4755".toInt(8)))
        assertEquals("rwxrwxrwt", Format.perms("1777".toInt(8)))
        assertEquals("644", Format.octal("644".toInt(8)))
        assertEquals("4755", Format.octal("4755".toInt(8)))
    }

    @Test fun androidUserNames() {
        assertEquals("root", Ids.name(0))
        assertEquals("media_rw", Ids.name(1023))
        assertEquals("u0_a219", Ids.name(10219))
        assertEquals("u10_a5", Ids.name(1_010_005))
        assertEquals("all_a7", Ids.name(50007))
        for (id in listOf(0, 1023, 2000, 10219, 1_010_005, 50007)) assertEquals(id, Ids.number(Ids.name(id)))
    }

    private fun e(name: String, dir: Boolean = false, size: Long = 0, time: Long = 0) =
        FileEntry(name, "/x/$name", dir, size, time)

    private val files = listOf(e("b.txt", size = 5, time = 3), e("Zed", true, -1, 1), e("a.zip", size = 9, time = 2), FileEntry.parent("/"))

    private fun sorted(order: SortOrder, foldersFirst: Boolean) =
        files.sortedWith(EntryComparator(order, foldersFirst)).map { it.name }

    @Test fun sorting() {
        assertEquals(listOf("..", "a.zip", "b.txt", "Zed"), sorted(SortOrder.NAME_ASC, false))
        assertEquals(listOf("..", "Zed", "a.zip", "b.txt"), sorted(SortOrder.NAME_ASC, true))
        assertEquals(listOf("..", "Zed", "b.txt", "a.zip"), sorted(SortOrder.NAME_DESC, true))
        assertEquals(listOf("..", "Zed", "a.zip", "b.txt"), sorted(SortOrder.DATE_ASC, false))
        assertEquals(listOf("..", "Zed", "b.txt", "a.zip"), sorted(SortOrder.SIZE_ASC, false))
        assertEquals(listOf("..", "a.zip", "b.txt", "Zed"), sorted(SortOrder.SIZE_DESC, false))
        assertEquals(listOf("..", "Zed", "a.zip", "b.txt"), sorted(SortOrder.SIZE_DESC, true))
        // by type: folders, then names without an ending, then endings
        assertEquals(
            listOf("zz", "aa", "b.a"),
            listOf(e("b.a"), e("aa"), e("zz", true)).sortedWith(EntryComparator(SortOrder.TYPE_ASC, false)).map { it.name },
        )
    }

    // --- paths, mounts, archives, search ------------------------------------------------------

    @Test fun parents() {
        assertNull(Paths.parent("/"))
        assertEquals("/", Paths.parent("/system"))
        assertEquals("/a/b", Paths.parent("/a/b/c/"))
        assertNull(Paths.parent("smb://id/share"))
        assertEquals("smb://id/share", Paths.parent("smb://id/share/dir"))
        assertEquals("/sd", Paths.parent("arc:///sd/a.zip!/"))
        assertEquals("arc:///sd/a.zip!/", Paths.parent("arc:///sd/a.zip!/dir"))
        assertEquals("arc:///sd/a.zip!/dir", Paths.parent("arc:///sd/a.zip!/dir/f"))
        assertEquals("/sd/a.zip" to "dir/f", Paths.splitArchive("arc:///sd/a.zip!/dir/f"))
        assertTrue(Paths.isWithin("/a/b", "/a"))
        assertFalse(Paths.isWithin("/ab", "/a"))
        assertFalse(Paths.isValidName(".."))
        assertFalse(Paths.isValidName("a/b"))
    }

    @Test fun mountsPickTheLongestPoint() {
        val mounts = Mounts.parse(
            listOf(
                "/dev/root / ext4 ro,seclabel 0 0",
                "/dev/block/dm-1 /system ext4 ro 0 0",
                "/dev/block/dm-9 /data f2fs rw,noatime 0 0",
                "/dev/x /mnt/my\\040card vfat rw 0 0",
            ),
        )
        assertEquals("/system", Mounts.find("/system/etc", mounts)!!.point)
        assertEquals("/", Mounts.find("/sbin", mounts)!!.point)
        assertFalse(Mounts.find("/data/app", mounts)!!.readOnly)
        assertEquals("/mnt/my card", Mounts.find("/mnt/my card/f", mounts)!!.point)
        assertEquals("mount -o rw,remount '/system'", Mounts.remountCommand(mounts[1], true))
        val data = Mounts.find("/data", mounts)!!
        assertFalse(Mounts.offersRemount(data, emptySet()))
        assertTrue(Mounts.offersRemount(data, setOf("/data")))
        assertTrue(Mounts.offersRemount(mounts[1], emptySet()))
        val kernel = Mounts.parse(listOf("proc /proc proc rw 0 0", "x /sys sysfs rw 0 0", "/dev/y /data f2fs rw 0 0"))
        assertEquals(listOf("/proc", "/sys"), Mounts.kernelPoints(kernel))
    }

    @Test fun archiveNamesCannotEscape() {
        assertEquals("a/b", ArchiveFs.safeName("./a//b/"))
        assertNull(ArchiveFs.safeName("../etc/passwd"))
        assertNull(ArchiveFs.safeName("a/../../b"))
        assertEquals("etc/passwd", ArchiveFs.safeName("/etc/passwd"))
        assertEquals("a/b", ArchiveFs.safeName("a\\b"))
        assertEquals(ArchiveKind.TAR, ArchiveKind.of("x.TAR.GZ"))
        assertEquals("backup", ArchiveKind.baseName("backup.tar.gz"))
    }

    @Test fun hiddenFoldersAreNamedFromMountPoints() {
        val paths = listOf("/", "/system", "/system/vendor", "/data", "/proc", "/storage/emulated", "/sdcard")
        assertEquals(listOf("data", "proc", "sdcard", "storage", "system"), KnownFolders.topNames(paths))
    }

    @Test fun themeColours() {
        assertEquals(0xFF22D3EE.toInt(), Colours.parse(" #22d3ee "))
        assertNull(Colours.parse("#22D3E"))
        assertNull(Colours.parse("#-2D3EE"))
        assertEquals("#22D3EE", Colours.hex(0xFF22D3EE.toInt()))
        assertEquals(21.0, Colours.contrast(0xFFFFFFFF.toInt(), 0xFF000000.toInt()), 0.01)
        assertTrue(Colours.isDark(0xFF000000.toInt()))
        assertFalse(Colours.isDark(0xFF22D3EE.toInt()))
    }

    @Test fun searchWildcards() {
        assertTrue(Search.matcher("port")("Report.pdf"))
        assertTrue(Search.matcher("*.PDF")("report.pdf"))
        assertFalse(Search.matcher("*.pdf")("report.pdf.bak"))
        assertTrue(Search.matcher("a?c(1)*")("abc(1).txt"))
        assertTrue(Search.skipped("/sys/class", listOf("/proc", "/sys")))
        assertFalse(Search.skipped("/system", listOf("/proc", "/sys")))
        assertEquals("/a/c", Search.resolved(FileEntry("l", "/a/b/l", true, linkTarget = "../c")))
    }

    // --- saved passwords ---------------------------------------------------------------------

    @Test fun tellsHowAPasswordIsSaved() {
        assertEquals(PasswordForm.CURRENT, PasswordForm.of(setOf("id", "secret256")))
        assertEquals(PasswordForm.OLD, PasswordForm.of(setOf("id", "secret")))
        assertEquals(PasswordForm.PLAIN, PasswordForm.of(setOf("id", "password")))
        assertNull(PasswordForm.of(setOf("id", "user")))
        assertEquals(PasswordForm.CURRENT, PasswordForm.of(setOf("secret", "secret256")))
    }

    @Test fun movesOnlyOutdatedPasswords() {
        assertTrue(PasswordForm.OLD.outdated)
        assertTrue(PasswordForm.PLAIN.outdated)
        assertFalse(PasswordForm.CURRENT.outdated)
    }

    @Test fun keepsOnlySealedPasswordsThatCantBeRead() {
        assertTrue(PasswordForm.CURRENT.sealed)
        assertTrue(PasswordForm.OLD.sealed)
        assertFalse(PasswordForm.PLAIN.sealed)
    }

    private val refuses: (String) -> String = { throw java.security.KeyStoreException("keystore refused") }
    private val seals: (String) -> String = { "sealed:$it" }

    @Test fun anUnchangedPasswordIsntSealedAgain() {
        val stored = StoredPassword(PasswordForm.CURRENT, "T", "x")
        assertEquals("secret256" to "T", Store.keptPassword("x", stored, refuses))
    }

    @Test fun anOutdatedPasswordStaysAsItIsWhenTheKeystoreRefuses() {
        assertEquals("password" to "x", Store.keptPassword("x", StoredPassword(PasswordForm.PLAIN, "x", "x"), refuses))
        assertEquals("secret" to "T", Store.keptPassword("x", StoredPassword(PasswordForm.OLD, "T", "x"), refuses))
    }

    @Test fun outdatedAndChangedPasswordsAreSealed() {
        assertEquals("secret256" to "sealed:x", Store.keptPassword("x", StoredPassword(PasswordForm.OLD, "T", "x"), seals))
        assertEquals("secret256" to "sealed:y", Store.keptPassword("y", StoredPassword(PasswordForm.CURRENT, "T", "x"), seals))
        assertEquals("secret256" to "sealed:y", Store.keptPassword("y", null, seals))
    }

    @Test fun aPasswordThatCantBeReadIsKeptUntilEnteredAgain() {
        val unreadable = StoredPassword(PasswordForm.OLD, "T", null)
        assertEquals("secret" to "T", Store.keptPassword(null, unreadable, refuses))
        // the edit form shows it empty, so leaving it empty isn't removing it
        assertEquals("secret" to "T", Store.keptPassword("", unreadable, refuses))
        assertNull(Store.keptPassword("", StoredPassword(PasswordForm.CURRENT, "T", "x"), refuses))
    }

    // --- network shares ----------------------------------------------------------------------

    @Test fun offersEncryptionToSmbServers() {
        // without it no cipher is negotiated, so servers that encrypt or require encryption are ignored
        assertTrue(SmbFs.config.isEncryptData)
    }

    @Test fun signsLoginsWithAUserButNotGuests() {
        // guest sessions have no key to sign with, so requiring it would lock them out
        assertFalse(SmbFs.config.isSigningRequired)
        assertTrue(SmbFs.signedConfig.isSigningRequired)
        assertTrue(SmbFs.signedConfig.isEncryptData)
    }

    @Test fun aUserTheServerTurnsIntoAGuestIsToldToConnectAsAGuest() {
        val tries = mutableListOf<Boolean>()
        val error = runCatching {
            SmbFs.login("NAS", guest = false) { signed ->
                tries += signed
                if (signed) throw SMB2GuestSigningRequiredException() else "share"
            }
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("NAS let you in as a guest. Leave the user name blank to connect as a guest (Edit the server).", error!!.message)
        // never again unsigned: the guest flag isn't signed, so someone on the network could fake it
        assertEquals(listOf(true), tries)
    }

    @Test fun guestsConnectUnsigned() {
        val tries = mutableListOf<Boolean>()
        assertEquals("share", SmbFs.login("NAS", guest = true) { signed -> tries += signed; "share" })
        assertEquals(listOf(false), tries)
    }

    // --- requests from other apps ------------------------------------------------------------

    @Test fun trustsOnlyShortcutsWithTheKey() {
        assertTrue(Prefs.sameKey("k-123", "k-123"))
        assertFalse(Prefs.sameKey("k-999", "k-123"))
        assertFalse(Prefs.sameKey(null, "k-123"))
        assertFalse(Prefs.sameKey("", "k-123"))
    }

    // --- archives ----------------------------------------------------------------------------

    @Test fun stopsUnpackingBeforeTheSpaceRunsOut() {
        val budget = SpaceBudget(10)
        val first = ByteArrayOutputStream()
        budget.wrap(first).use { it.write(ByteArray(6)); it.write(ByteArray(4)) }
        assertEquals(10, first.size())
        // the limit covers every file of the unpack, not each file on its own
        val second = ByteArrayOutputStream()
        val error = runCatching { budget.wrap(second).use { it.write(1) } }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals(0, second.size())
    }

    // --- root managers -----------------------------------------------------------------------

    @Test fun findsTheInstalledRootManager() {
        assertEquals(RootManager.MAGISK to "com.topjohnwu.magisk", RootManager.find { it == "com.topjohnwu.magisk" })
        // Magisk forks install under their own names
        assertEquals(RootManager.MAGISK to "io.github.vvb2060.magisk", RootManager.find { it == "io.github.vvb2060.magisk" })
        assertEquals(RootManager.KERNELSU to "me.weishu.kernelsu", RootManager.find { it == "me.weishu.kernelsu" })
        assertEquals(RootManager.KERNELSU_NEXT to "com.rifsxd.ksunext", RootManager.find { it == "com.rifsxd.ksunext" })
        assertEquals(RootManager.SUKISU to "com.sukisu.ultra", RootManager.find { it == "com.sukisu.ultra" })
        assertEquals(RootManager.APATCH to "me.bmax.apatch", RootManager.find { it == "me.bmax.apatch" })
        assertNull(RootManager.find { false })
        // each one says where Root Files is turned on
        RootManager.entries.forEach { assertTrue(it.steps.startsWith("Open ${it.label}") && "Superuser" in it.steps) }
    }

    // --- resource bounds & cleanup -----------------------------------------------------------

    @Test fun evictsOldestArchiveEntriesAndZerosEvictedPasswords() {
        val secret1 = "first".toCharArray()
        val secret2 = "second".toCharArray()
        val secret3 = "third".toCharArray()
        val map = ArchiveFs.lruMap<String, CharArray>(2) { it.fill('\u0000') }
        map["a"] = secret1
        map["b"] = secret2
        map["c"] = secret3
        assertFalse("a" in map)
        assertTrue(secret1.all { it == '\u0000' })
        assertTrue("b" in map && "c" in map)
    }

    @Test fun prunesOldUnpackedArchiveDirectoriesWhileKeepingCurrent() {
        val root = Files.createTempDirectory("rf-unpacked-test").toFile()
        try {
            val d1 = File(root, "1").apply { mkdirs(); setLastModified(1_000L) }
            val d2 = File(root, "2").apply { mkdirs(); setLastModified(2_000L) }
            val d3 = File(root, "3").apply { mkdirs(); setLastModified(3_000L) }
            val keep = File(root, "keep").apply { mkdirs(); setLastModified(500L) }
            ArchiveFs.pruneOldDirs(root, keep, maxDirs = 2)
            assertTrue(keep.exists())
            assertTrue(d3.exists())
            assertFalse(d1.exists())
            assertFalse(d2.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun destroysRootStreamProcessEvenOnCloseOrExitFailure() {
        fun fakeProcess(exitCode: Int, destroyed: MutableList<Boolean>) = object : Process() {
            override fun getOutputStream() = ByteArrayOutputStream()
            override fun getInputStream() = ByteArray(0).inputStream()
            override fun getErrorStream() = "boom".byteInputStream()
            override fun waitFor() = exitCode
            override fun exitValue() = exitCode
            override fun destroy() { destroyed += true }
        }
        val d1 = mutableListOf<Boolean>()
        val err1 = runCatching {
            RootFs.finishStreamWrite(fakeProcess(1, d1), "/x") {}
        }.exceptionOrNull()
        assertTrue(err1 is IOException)
        assertEquals(listOf(true), d1)

        val d2 = mutableListOf<Boolean>()
        val err2 = runCatching {
            RootFs.finishStreamWrite(fakeProcess(0, d2), "/x") { throw IOException("write failed") }
        }.exceptionOrNull()
        assertTrue(err2 is IOException)
        assertEquals(listOf(true), d2)
    }

    @Test fun closesAllSmbSharesEvenWhenOneThrows() {
        val closed = mutableListOf<String>()
        val shares = linkedMapOf(
            "a" to java.io.Closeable { closed += "a"; throw IOException("reset") },
            "b" to java.io.Closeable { closed += "b" },
        )
        SmbFs.closeShares(shares) { it.close() }
        assertEquals(listOf("a", "b"), closed)
        assertTrue(shares.isEmpty())
    }

    // --- SAF paths ---------------------------------------------------------------------------

    @Test fun parsesAndNavigatesSafPaths() {
        val root = Paths.safRoot("abc123")
        assertEquals("saf://abc123", root)
        assertTrue(Paths.isSaf(root))
        assertFalse(Paths.isLocal(root))
        assertEquals("abc123" to "", Paths.splitSaf(root))
        assertNull(Paths.parent(root))

        val sub = Paths.child(root, "Docs")
        val file = Paths.child(sub, "notes.txt")
        assertEquals("saf://abc123/Docs", sub)
        assertEquals("saf://abc123/Docs/notes.txt", file)
        assertEquals("abc123" to "Docs/notes.txt", Paths.splitSaf(file))
        assertEquals("notes.txt", Paths.name(file))
        assertEquals(sub, Paths.parent(file))
        assertEquals(root, Paths.parent(sub))
        assertTrue(Paths.isWithin(file, root))
        assertTrue(Paths.isWithin(file, sub))
        assertFalse(Paths.isWithin(root, sub))
    }

    // --- Picker -------------------------------------------------------------------------------

    @Test fun aFileTheAppCanReadIsNotRootOnly() {
        val file = File(Files.createTempDirectory("rf").toFile(), "a.txt").apply { writeText("a") }
        assertFalse(Opener.rootOnly(file.path))
        assertFalse(Opener.rootOnly(Paths.child(Paths.archiveRoot(file.path), "inner.txt")))
    }

    @Test fun aFileOnlyRootCanReadIsRootOnly() {
        val file = File(Files.createTempDirectory("rf").toFile(), "secret.zip").apply { writeText("a") }
        file.setReadable(false, false)
        assumeTrue("running as root, every file is readable", !file.canRead())
        assertTrue(Opener.rootOnly(file.path))
        assertTrue(Opener.rootOnly(Paths.child(Paths.archiveRoot(file.path), "inner.txt")))
    }

    @Test fun aMissingLocalFileIsRootOnly() {
        assertTrue(Opener.rootOnly("/data/data/some.app/missing"))
    }

    @Test fun networkAndSafFilesAreNotRootOnly() {
        assertFalse(Opener.rootOnly("smb://host/share/a.txt"))
        assertFalse(Opener.rootOnly(Paths.child(Paths.safRoot("abc"), "a.txt")))
        assertFalse(Opener.rootOnly(Paths.child(Paths.archiveRoot("smb://host/share/a.zip"), "b.txt")))
    }

    @Test fun filesInTheAppsOwnDataNeedConsent() {
        val top = Files.createTempDirectory("rf").toFile()
        val own = File(top, "data/app.pkg").apply { mkdirs() }
        val prefs = File(own, "shared_prefs/store.xml").apply { parentFile!!.mkdirs(); writeText("x") }
        val link = File(top, "user0").also { Files.createSymbolicLink(it.toPath(), File(top, "data").toPath()) }
        val sibling = File(top, "data/app.pkg.other/a.txt").apply { parentFile!!.mkdirs(); writeText("x") }

        assertTrue(Opener.needsConsent(prefs.path, listOf(own)))
        assertTrue(Opener.needsConsent(own.path, listOf(own)))
        assertTrue(Opener.needsConsent(File(link, "app.pkg/shared_prefs/store.xml").path, listOf(own)))
        assertTrue(Opener.needsConsent(Paths.child(Paths.archiveRoot(File(own, "a.zip").path), "b.txt"), listOf(own)))
        assertFalse(Opener.needsConsent(sibling.path, listOf(own)))
        assertFalse(Opener.needsConsent("smb://host/share/a.txt", listOf(own)))
    }

    @Test fun rootOnlyFilesNeedConsent() {
        val own = Files.createTempDirectory("rf").toFile()
        val file = File(Files.createTempDirectory("rf").toFile(), "secret.txt").apply { writeText("a") }
        assertFalse(Opener.needsConsent(file.path, listOf(own)))
        file.setReadable(false, false)
        assumeTrue("running as root, every file is readable", !file.canRead())
        assertTrue(Opener.needsConsent(file.path, listOf(own)))
    }

    @Test fun ownDataAndUnreachableFilesAreCopiedBeforeSharing() {
        val own = Files.createTempDirectory("rf").toFile()
        val mine = File(own, "shared_prefs/store.xml").apply { parentFile!!.mkdirs(); writeText("x") }
        val shared = File(Files.createTempDirectory("rf").toFile(), "a.txt").apply { writeText("x") }
        assertTrue(Opener.needsCopy(mine.path, listOf(own)))
        assertTrue(Opener.needsCopy("smb://host/share/a.txt", listOf(own)))
        assertTrue(Opener.needsCopy(File(shared.parentFile, "missing").path, listOf(own)))
        assertFalse(Opener.needsCopy(shared.path, listOf(own)))
    }

    @Test fun everyOwnFolderCountsAsOwnData() {
        val internal = Files.createTempDirectory("rf").toFile()
        val external = Files.createTempDirectory("rf").toFile()
        val file = File(external, "files/a.txt").apply { parentFile!!.mkdirs(); writeText("x") }
        assertFalse(Opener.needsConsent(file.path, listOf(internal)))
        assertTrue(Opener.needsConsent(file.path, listOf(internal, external)))
        assertTrue(Opener.needsCopy(file.path, listOf(internal, external)))
    }

    @Test fun rawStoragePathsMapToTheirStorageForm() {
        assertEquals("/storage/emulated/0/Android/data/p/a", Opener.storageForm("/data/media/0/Android/data/p/a"))
        assertEquals("/storage/emulated/10/x", Opener.storageForm("/mnt/user/10/emulated/10/x"))
        assertEquals("/storage/emulated/0", Opener.storageForm("/mnt/pass_through/0/emulated/0"))
        assertEquals("/storage/emulated/0/x", Opener.storageForm("/mnt/runtime/write/emulated/0/x"))
        assertEquals("/data/media/obb/x", Opener.storageForm("/data/media/obb/x"))
        assertEquals("/data/data/p", Opener.storageForm("/data/data/p"))
    }

    @Test fun anOwnFolderThatCantBeResolvedIsSkipped() {
        val own = Files.createTempDirectory("rf").toFile()
        val bad = File("/bad\u0000name")
        val shared = File(Files.createTempDirectory("rf").toFile(), "a.txt").apply { writeText("x") }
        assertFalse(Opener.needsConsent(shared.path, listOf(bad, own)))
    }

    @Test fun everyRootedStorageMountMapsToStorageForm() {
        assertEquals("/storage/emulated/0/x", Opener.storageForm("/mnt/installer/0/emulated/0/x"))
        assertEquals("/storage/emulated/0/x", Opener.storageForm("/mnt/androidwritable/0/emulated/0/x"))
        assertEquals("/mnt/media_rw/ABCD-1234/x", Opener.storageForm("/mnt/media_rw/ABCD-1234/x"))
    }

    @Test fun sharedStorageMatchesOwnFoldersInAnyLetterCase() {
        val own = listOf(File("/storage/emulated/0/Android/data/app.pkg"))
        assertTrue(Opener.isOwnPath("/storage/emulated/0/android/DATA/app.pkg/files/x", own))
        assertTrue(Opener.isOwnPath("/data/media/0/ANDROID/data/app.pkg/x", own))
        assertFalse(Opener.isOwnPath("/storage/emulated/0/Android/data/app.pkg.other/x", own))
        assertFalse(Opener.isOwnPath("/data/data/APP.PKG/x", listOf(File("/data/data/app.pkg"))))
    }

    @Test fun remoteEntryNamesAndCopyTargetsCannotEscape() {
        assertTrue(Paths.isSafeEntryName("report.pdf"))
        assertFalse(Paths.isSafeEntryName(".."))
        assertFalse(Paths.isSafeEntryName("a/b"))
        assertFalse(Paths.isSafeEntryName("a\\b"))

        val folder = Files.createTempDirectory("rf").toFile()
        assertEquals(File(folder, "photo.jpg").canonicalFile, Opener.safeChild(folder, "photo.jpg").canonicalFile)
        assertTrue(runCatching { Opener.safeChild(folder, "../store.xml") }.exceptionOrNull() is java.io.IOException)
        assertTrue(runCatching { Opener.safeChild(folder, "a/b.txt") }.exceptionOrNull() is java.io.IOException)

        assertEquals("/dest/file.txt", com.rootfiles.app.ops.Transfer.targetPath("/dest", "file.txt"))
        assertTrue(runCatching { com.rootfiles.app.ops.Transfer.targetPath("/dest", "../evil") }.exceptionOrNull() is java.io.IOException)
        assertTrue(runCatching { com.rootfiles.app.ops.Transfer.targetPath("smb://id/share", "a\\b") }.exceptionOrNull() is java.io.IOException)
    }

    @Test fun writeScriptRefusesSymlinkTarget() {
        assumeTrue(File("/bin/sh").exists())
        val folder = Files.createTempDirectory("rf").toFile()
        val real = File(folder, "real").apply { writeText("keep") }
        val link = File(folder, "out.rfpart").also { Files.createSymbolicLink(it.toPath(), real.toPath()) }
        val p = ProcessBuilder("/bin/sh", "-c", RootFs.writeScript(link.path)).start()
        runCatching { p.outputStream.use { it.write("overwrite".toByteArray()) } }
        assertTrue(p.waitFor() != 0)
        assertEquals("keep", real.readText())
        folder.deleteRecursively()
    }

    @Test fun localDeleteDoesNotFollowSymlinkedDir() {
        val folder = Files.createTempDirectory("rf").toFile()
        val target = File(folder, "target").apply { mkdirs() }
        val secret = File(target, "secret.txt").apply { writeText("keep") }
        val link = File(folder, "link").also { Files.createSymbolicLink(it.toPath(), target.toPath()) }
        com.rootfiles.app.fs.LocalFs.delete(link.path)
        assertFalse(Files.exists(link.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertTrue(secret.exists())
        folder.deleteRecursively()
    }

    @Test fun replacingSymlinkedDirUnlinksBeforeMkdir() {
        val folder = Files.createTempDirectory("rf").toFile()
        val target = File(folder, "target").apply { mkdirs() }
        val link = File(folder, "dir").also { Files.createSymbolicLink(it.toPath(), target.toPath()) }
        com.rootfiles.app.ops.Transfer.prepareDir(com.rootfiles.app.fs.LocalFs, link.path, merging = false, existingLink = true)
        assertFalse(Files.isSymbolicLink(link.toPath()))
        assertTrue(Files.isDirectory(link.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        folder.deleteRecursively()
    }

    @Test fun archiveStreamAndTarLimitsStopBombs() {
        val raw = ByteArray(2048) { 'a'.code.toByte() }
        val bounded = ArchiveFs.bounded(raw.inputStream(), 100)
        assertTrue(runCatching { bounded.readBytes() }.exceptionOrNull() is java.io.IOException)

        val tarBytes = java.io.ByteArrayOutputStream().also { out ->
            org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream(out).use { gz ->
                org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(gz).use { tar ->
                    val entry = org.apache.commons.compress.archivers.tar.TarArchiveEntry("big.txt")
                    entry.size = raw.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(raw)
                    tar.closeArchiveEntry()
                }
            }
        }.toByteArray()
        assertTrue(
            runCatching {
                ArchiveKind.openTar("bomb.tar.gz", tarBytes.inputStream(), maxBytes = 100).use { tar ->
                    while (tar.nextEntry != null) { /* skip */ }
                }
            }.exceptionOrNull() is java.io.IOException,
        )
    }

    @Test fun shizukuPathAndPackageLabelsAndThumbTempCleanup() {
        assertTrue(com.rootfiles.app.shell.ShizukuAccess.isShizukuPath("/storage/emulated/0/Android/data"))
        assertTrue(com.rootfiles.app.shell.ShizukuAccess.isShizukuPath("/storage/emulated/0/android/OBB/com.game"))
        assertFalse(com.rootfiles.app.shell.ShizukuAccess.isShizukuPath("/storage/emulated/0/Download"))

        assertTrue(com.rootfiles.app.ui.FileAdapter.isPackageParent("/storage/emulated/0/Android/data"))
        assertTrue(com.rootfiles.app.ui.FileAdapter.isPackageParent("/sdcard/android/obb/"))
        assertFalse(com.rootfiles.app.ui.FileAdapter.isPackageParent("/storage/emulated/0/Android/data/com.pkg"))

        assertEquals("com.pkg (My App)", com.rootfiles.app.ui.FileAdapter.packageDisplayName("com.pkg", "My App"))
        assertEquals("com.pkg", com.rootfiles.app.ui.FileAdapter.packageDisplayName("com.pkg", null))
        assertEquals("com.pkg", com.rootfiles.app.ui.FileAdapter.packageDisplayName("com.pkg", "com.pkg"))

        val dir = Files.createTempDirectory("thumbs").toFile()
        var seenFile: File? = null
        runCatching {
            com.rootfiles.app.ui.Icons.withTempFile(dir, ".jpg") { f ->
                seenFile = f
                f.writeText("x")
                throw java.io.IOException("decode failed")
            }
        }
        assertTrue(seenFile != null)
        assertFalse(seenFile!!.exists())
        dir.deleteRecursively()
    }

    @Test fun createAesZipAndArchiveFormatsAndLevels() {
        val dir = Files.createTempDirectory("pack").toFile()
        val payload = "RootFiles compressible payload 1234567890 ".repeat(500)
        val src = File(dir, "sample.txt").apply { writeText(payload) }
        val entry = FileEntry(src.name, src.path, isDir = false, size = src.length(), modified = src.lastModified())

        // R8: AES-encrypted zip opens only with the right password
        val zipOut = File(dir, "secret.zip")
        com.rootfiles.app.ops.Transfer.packToFile(
            listOf(entry), zipOut, com.rootfiles.app.ops.Transfer.Pack.ZIP,
            com.rootfiles.app.ops.Transfer.Level.NORMAL, "hunter2".toCharArray(),
        )
        val zf = net.lingala.zip4j.ZipFile(zipOut, "hunter2".toCharArray())
        val header = zf.fileHeaders.single()
        assertEquals(net.lingala.zip4j.model.enums.EncryptionMethod.AES, header.encryptionMethod)
        assertEquals(payload, zf.getInputStream(header).bufferedReader().readText())
        assertTrue(
            runCatching {
                net.lingala.zip4j.ZipFile(zipOut, "wrong".toCharArray()).getInputStream(header).readBytes()
            }.isFailure,
        )

        // R9: 7z, tar.xz, tar.bz2, tar.zst, and single-file .gz/.bz2/.xz round-trip
        val formats = listOf(
            com.rootfiles.app.ops.Transfer.Pack.SEVEN_Z,
            com.rootfiles.app.ops.Transfer.Pack.TAR_XZ,
            com.rootfiles.app.ops.Transfer.Pack.TAR_BZ2,
            com.rootfiles.app.ops.Transfer.Pack.TAR_ZST,
            com.rootfiles.app.ops.Transfer.Pack.GZ,
            com.rootfiles.app.ops.Transfer.Pack.BZ2,
            com.rootfiles.app.ops.Transfer.Pack.XZ,
        )
        for (fmt in formats) {
            val out = File(dir, "out${fmt.ending}")
            com.rootfiles.app.ops.Transfer.packToFile(listOf(entry), out, fmt)
            assertTrue("${fmt.ending} should be non-empty", out.length() > 0)
            val extracted = when (fmt) {
                com.rootfiles.app.ops.Transfer.Pack.SEVEN_Z -> org.apache.commons.compress.archivers.sevenz.SevenZFile.builder().setFile(out).get().use { sz ->
                    sz.nextEntry
                    sz.getInputStream(sz.entries.first()).readBytes()
                }
                com.rootfiles.app.ops.Transfer.Pack.TAR_XZ,
                com.rootfiles.app.ops.Transfer.Pack.TAR_BZ2,
                com.rootfiles.app.ops.Transfer.Pack.TAR_ZST -> ArchiveKind.openTar(out.name, out.inputStream()).use { tar ->
                    tar.nextEntry
                    tar.readBytes()
                }
                com.rootfiles.app.ops.Transfer.Pack.GZ -> org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream(out.inputStream()).use { it.readBytes() }
                com.rootfiles.app.ops.Transfer.Pack.BZ2 -> org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(out.inputStream()).use { it.readBytes() }
                com.rootfiles.app.ops.Transfer.Pack.XZ -> org.apache.commons.compress.compressors.xz.XZCompressorInputStream(out.inputStream()).use { it.readBytes() }
                else -> error("unexpected")
            }
            assertEquals("mismatch for ${fmt.ending}", payload, String(extracted))
        }

        // R10: compression level changes output size
        val storeZip = File(dir, "store.zip")
        val maxZip = File(dir, "max.zip")
        com.rootfiles.app.ops.Transfer.packToFile(listOf(entry), storeZip, com.rootfiles.app.ops.Transfer.Pack.ZIP, com.rootfiles.app.ops.Transfer.Level.STORE)
        com.rootfiles.app.ops.Transfer.packToFile(listOf(entry), maxZip, com.rootfiles.app.ops.Transfer.Pack.ZIP, com.rootfiles.app.ops.Transfer.Level.MAXIMUM)
        assertTrue(maxZip.length() < storeZip.length())

        dir.deleteRecursively()
    }

    @Test fun archiveReadingFormatsEncodingTestAndSplit() {
        // R11: format detection
        for (ext in listOf("a.iso", "a.cab", "a.cpio", "a.deb", "a.rpm", "a.lzh", "a.zipx")) {
            assertEquals(ext, ArchiveKind.LIBARCHIVE, ArchiveKind.of(ext))
        }
        assertEquals(ArchiveKind.ARJ, ArchiveKind.of("a.arj"))
        for (ext in listOf("a.gz", "a.bz2", "a.xz", "a.zst", "a.lz4")) {
            assertEquals(ext, ArchiveKind.SINGLE, ArchiveKind.of(ext))
        }

        val dir = Files.createTempDirectory("arc4").toFile()

        // R12: zip filename encoding (CP437 / Shift-JIS)
        val sjisName = "テスト.txt"
        val sjisZip = File(dir, "sjis.zip")
        java.util.zip.ZipOutputStream(sjisZip.outputStream(), java.nio.charset.Charset.forName("Shift_JIS")).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry(sjisName))
            zos.write("hello".toByteArray())
            zos.closeEntry()
        }
        ArchiveFs.setCharset(sjisZip.path, "Shift_JIS")
        assertEquals(listOf(sjisName), ArchiveFs.list(Paths.archiveRoot(sjisZip.path)).map { it.name })

        // R13: test archive OK vs corrupt entry name
        val goodZip = File(dir, "good.zip")
        java.util.zip.ZipOutputStream(goodZip.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("ok.txt"))
            zos.write("valid data".toByteArray())
            zos.closeEntry()
        }
        assertNull(ArchiveFs.test(goodZip.path))

        val badZip = File(dir, "bad.zip").apply { writeBytes(goodZip.readBytes()) }
        val bytes = badZip.readBytes()
        // corrupt a byte inside the compressed payload
        bytes[bytes.size / 3] = (bytes[bytes.size / 3].toInt() xor 0xFF).toByte()
        badZip.writeBytes(bytes)
        assertEquals("ok.txt", ArchiveFs.test(badZip.path))

        // R15: split parts discovery
        val p1 = File(dir, "set.7z.001").apply { writeText("1") }
        val p2 = File(dir, "set.7z.002").apply { writeText("2") }
        assertEquals(listOf(p1, p2), ArchiveFs.splitParts(p1))

        val r1 = File(dir, "arc.part1.rar").apply { writeText("1") }
        val r2 = File(dir, "arc.part2.rar").apply { writeText("2") }
        assertEquals(listOf(r1, r2), ArchiveFs.splitParts(r1))

        dir.deleteRecursively()
    }

    @Test fun editZipInPlaceAddsRenamesAndDeletes() {
        val dir = Files.createTempDirectory("editzip").toFile()
        val zip = File(dir, "box.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("old.txt"))
            zos.write("hello".toByteArray())
            zos.closeEntry()
        }
        assertTrue(ArchiveFs.isEditableZip(zip.path))
        assertFalse(ArchiveFs.isEditableZip(File(dir, "a.7z").path))

        // Add file & folder
        ArchiveFs.mkdir(Paths.archiveRoot(zip.path) + "docs")
        ArchiveFs.write(Paths.archiveRoot(zip.path) + "docs/note.txt").use { it.write("world".toByteArray()) }
        assertEquals(setOf("old.txt", "docs"), ArchiveFs.list(Paths.archiveRoot(zip.path)).map { it.name }.toSet())

        // Rename file & folder
        ArchiveFs.rename(Paths.archiveRoot(zip.path) + "old.txt", Paths.archiveRoot(zip.path) + "new.txt")
        ArchiveFs.rename(Paths.archiveRoot(zip.path) + "docs", Paths.archiveRoot(zip.path) + "notes")
        assertEquals(setOf("new.txt", "notes"), ArchiveFs.list(Paths.archiveRoot(zip.path)).map { it.name }.toSet())
        assertEquals("world", ArchiveFs.read(Paths.archiveRoot(zip.path) + "notes/note.txt").bufferedReader().readText())

        // Delete folder & file
        ArchiveFs.delete(Paths.archiveRoot(zip.path) + "notes")
        assertEquals(listOf("new.txt"), ArchiveFs.list(Paths.archiveRoot(zip.path)).map { it.name })

        // Opens cleanly in standard java.util.zip.ZipFile
        java.util.zip.ZipFile(zip).use { std ->
            assertEquals("hello", std.getInputStream(std.getEntry("new.txt")).bufferedReader().readText())
        }

        dir.deleteRecursively()
    }

    @Test fun reviewP1FixesHold() {
        val dir = Files.createTempDirectory("p1fixes").toFile()

        // B1: moving/copying an archive into itself is rejected
        val arc = File(dir, "self.zip")
        java.util.zip.ZipOutputStream(arc.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("a.txt"))
            zos.write("1".toByteArray())
            zos.closeEntry()
        }
        val arcEntry = FileEntry(arc.name, arc.path, isDir = false, size = arc.length())
        assertTrue(
            runCatching {
                com.rootfiles.app.ops.Transfer.validateCopyTarget(arcEntry, Paths.archiveRoot(arc.path))
            }.exceptionOrNull() is java.io.IOException,
        )

        // B3: rename collision inside zip is rejected
        ArchiveFs.write(Paths.archiveRoot(arc.path) + "b.txt").use { it.write("2".toByteArray()) }
        assertTrue(
            runCatching {
                ArchiveFs.rename(Paths.archiveRoot(arc.path) + "a.txt", Paths.archiveRoot(arc.path) + "b.txt")
            }.exceptionOrNull() is java.io.IOException,
        )

        // B4: test() on locked zip throws PasswordRequired instead of returning corrupt entry
        val locked = File(dir, "locked.zip")
        val lockedEntry = File(dir, "secret.txt").apply { writeText("secret") }
        com.rootfiles.app.ops.Transfer.packToFile(
            listOf(FileEntry(lockedEntry.name, lockedEntry.path, false, lockedEntry.length())),
            locked,
            com.rootfiles.app.ops.Transfer.Pack.ZIP,
            com.rootfiles.app.ops.Transfer.Level.NORMAL,
            "pw".toCharArray(),
        )
        assertTrue(runCatching { ArchiveFs.test(locked.path) }.exceptionOrNull() is com.rootfiles.app.fs.PasswordRequired)

        dir.deleteRecursively()
    }

    @Test fun reviewP2FixesHold() {
        // B6: oversized or unknown-size remote thumbnails are skipped
        assertFalse(com.rootfiles.app.ui.Icons.shouldLoadRemoteThumb(100L * 1024 * 1024))
        assertFalse(com.rootfiles.app.ui.Icons.shouldLoadRemoteThumb(-1L))
        assertTrue(com.rootfiles.app.ui.Icons.shouldLoadRemoteThumb(1024L))

        // B9: openSingle closes raw stream if compressor header fails in constructor
        var closed = false
        val badGzip = object : java.io.ByteArrayInputStream(byteArrayOf(0x00, 0x00, 0x00, 0x00)) {
            override fun close() {
                closed = true
                super.close()
            }
        }
        assertTrue(runCatching { ArchiveKind.openSingle("bad.gz", badGzip) }.isFailure)
        assertTrue("raw stream should be closed on openSingle failure", closed)
    }

    @Test fun networkUriAndPaths() {
        val sftp = com.rootfiles.app.fs.NetworkUri.parse("sftp://alice@example.com:2222/home/alice")
        assertEquals(com.rootfiles.app.data.ServerProtocol.SFTP, sftp?.protocol)
        assertEquals("alice", sftp?.user)
        assertEquals("example.com", sftp?.host)
        assertEquals(2222, sftp?.port)
        assertEquals("home/alice", sftp?.share)

        val smb = com.rootfiles.app.fs.NetworkUri.parse("smb://WORK;bob@nas.local/media/movies")
        assertEquals(com.rootfiles.app.data.ServerProtocol.SMB, smb?.protocol)
        assertEquals("WORK", smb?.domain)
        assertEquals("bob", smb?.user)
        assertEquals("nas.local", smb?.host)
        assertEquals(445, smb?.port)
        assertEquals("media/movies", smb?.share)

        val davs = com.rootfiles.app.fs.NetworkUri.parse("https://dav.example.com/files")
        assertEquals(com.rootfiles.app.data.ServerProtocol.WEBDAVS, davs?.protocol)
        assertEquals(443, davs?.port)
        assertEquals("files", davs?.share)

        assertNull(com.rootfiles.app.fs.NetworkUri.parse("not-a-uri"))
        assertNull(com.rootfiles.app.fs.NetworkUri.parse("sftp://"))
        assertNull(com.rootfiles.app.fs.NetworkUri.parse("smb://bad host"))

        assertEquals("abc", Paths.networkServerId("sftp://abc/home"))
        assertEquals("sftp://", Paths.networkScheme("sftp://abc/home"))
        assertTrue(Paths.isNetwork("dav://id1/docs"))
        assertNull(Paths.parent("sftp://abc"))
        assertEquals("sftp://abc", Paths.parent("sftp://abc/home"))
        assertEquals("sftp://abc/home", Paths.parent("sftp://abc/home/docs"))
    }

    @Test fun serverPathAndSubtitle() {
        val smb = com.rootfiles.app.data.Server("id1", "NAS", "nas", "media", "", "bob", "")
        assertEquals("smb://id1/media", smb.path)
        assertEquals("SMB · //nas/media", smb.subtitle)

        val sftp = com.rootfiles.app.data.Server(
            "id2", "Box", "box.local", "var/www", "", "alice", "",
            protocol = com.rootfiles.app.data.ServerProtocol.SFTP,
            port = 2222,
        )
        assertEquals("sftp://id2/var/www", sftp.path)
        assertEquals("SFTP · alice@box.local:2222/var/www", sftp.subtitle)
    }

    @Test fun finishStreamWritePrefersStderrOverBrokenPipe() {
        val fake = object : Process() {
            override fun getOutputStream() = java.io.ByteArrayOutputStream()
            override fun getInputStream() = java.io.ByteArrayInputStream(ByteArray(0))
            override fun getErrorStream() = java.io.ByteArrayInputStream("Refusing to write through a link\n".toByteArray())
            override fun waitFor() = 1
            override fun exitValue() = 1
            override fun destroy() {}
        }
        val err = runCatching {
            com.rootfiles.app.fs.RootFs.finishStreamWrite(fake, "/tmp/link") {
                throw java.io.IOException("Broken pipe")
            }
        }.exceptionOrNull()
        assertEquals("Refusing to write through a link", err?.message)
    }

    @Test fun networkSecurityGuards() {
        // SFTP host-key check rejects blank and mismatched fingerprints
        assertFalse(com.rootfiles.app.fs.SftpFs.verifyHostKey("", "SHA256:abc"))
        assertFalse(com.rootfiles.app.fs.SftpFs.verifyHostKey("SHA256:abc", "SHA256:xyz"))
        assertTrue(com.rootfiles.app.fs.SftpFs.verifyHostKey("SHA256:abc", "SHA256:abc"))

        // WebDAV formats raw IPv6 literals with brackets
        assertEquals("[::1]", com.rootfiles.app.fs.WebDavFs.formatHost("::1"))
        assertEquals("[::1]", com.rootfiles.app.fs.WebDavFs.formatHost("[::1]"))
        assertEquals("dav.example.com", com.rootfiles.app.fs.WebDavFs.formatHost("dav.example.com"))

        // WebDAV PROPFIND stream rejects payloads exceeding limit
        val over = com.rootfiles.app.fs.WebDavFs.boundedStream(java.io.ByteArrayInputStream(ByteArray(10)), 4)
        assertEquals(4, over.read(ByteArray(4)))
        assertTrue(runCatching { over.read() }.exceptionOrNull() is java.io.IOException)

        // Store.keptPassword preserves unreadable stored ciphertext when edit form passes empty/null
        val unreadable = com.rootfiles.app.data.StoredPassword(
            com.rootfiles.app.data.PasswordForm.CURRENT, "cipher-bytes", null,
        )
        assertEquals(
            "secret256" to "cipher-bytes",
            com.rootfiles.app.data.Store.keptPassword("", unreadable) { error("should not reseal") },
        )
        assertEquals(
            "secret256" to "cipher-bytes",
            com.rootfiles.app.data.Store.keptPassword(null, unreadable) { error("should not reseal") },
        )

        // Host validation blocks URL authority/path/header injection characters
        assertTrue(com.rootfiles.app.fs.NetworkUri.isValidHost("nas.local"))
        assertTrue(com.rootfiles.app.fs.NetworkUri.isValidHost("::1"))
        assertFalse(com.rootfiles.app.fs.NetworkUri.isValidHost("evil.com#@good.com"))
        assertFalse(com.rootfiles.app.fs.NetworkUri.isValidHost("good.com/evil"))
        assertFalse(com.rootfiles.app.fs.NetworkUri.isValidHost("good.com?a=1"))
        assertFalse(com.rootfiles.app.fs.NetworkUri.isValidHost("good.com\r\nX-Test: 1"))

        // WebDAV bearer token rejects CR/LF and NUL injection
        assertTrue(com.rootfiles.app.fs.WebDavFs.isSafeToken("abc.def-123"))
        assertFalse(com.rootfiles.app.fs.WebDavFs.isSafeToken("abc\r\nX-Evil: 1"))
        assertFalse(com.rootfiles.app.fs.WebDavFs.isSafeToken("abc\u0000def"))

        // WebDAV readChunked rejects integer-overflow chunk sizes
        val overflowChunk = java.io.ByteArrayInputStream("1\r\na\r\n7fffffff\r\n".toByteArray(Charsets.US_ASCII))
        assertTrue(runCatching { com.rootfiles.app.fs.WebDavFs.readChunked(overflowChunk, 16) }.exceptionOrNull() is java.io.IOException)

        // WebDAV readLineAscii rejects oversized header lines
        val longLine = java.io.ByteArrayInputStream(("X-Big: " + "a".repeat(9000) + "\r\n").toByteArray(Charsets.US_ASCII))
        assertTrue(runCatching { com.rootfiles.app.fs.WebDavFs.readLineAscii(longLine) }.exceptionOrNull() is java.io.IOException)
    }

    @Test fun encryptedSevenZAndSplitArchiveCreation() {
        val dir = Files.createTempDirectory("zarchiver-parity").toFile()
        try {
            val payload = "secret-7z-content-".repeat(200).toByteArray()
            val src = File(dir, "secret.txt").apply { writeBytes(payload) }
            val entry = FileEntry(src.name, src.path, isDir = false, size = src.length())
            val out7z = File(dir, "locked.7z")

            com.rootfiles.app.ops.Transfer.packToFile(
                listOf(entry),
                out7z,
                com.rootfiles.app.ops.Transfer.Pack.SEVEN_Z,
                com.rootfiles.app.ops.Transfer.Level.NORMAL,
                "s3cr3t!".toCharArray(),
            )
            assertTrue(out7z.exists() && out7z.length() > 0)

            // Fails without password
            assertTrue(
                runCatching {
                    org.apache.commons.compress.archivers.sevenz.SevenZFile.builder().setFile(out7z).get().use { z ->
                        val item = z.nextEntry
                        val buf = ByteArray(item.size.toInt())
                        z.read(buf)
                    }
                }.exceptionOrNull() is org.apache.commons.compress.PasswordRequiredException,
            )

            // Fails with wrong password (read to EOF so CRC / LZMA checks run)
            assertTrue(
                runCatching {
                    org.apache.commons.compress.archivers.sevenz.SevenZFile.builder().setFile(out7z).setPassword("wrong".toCharArray()).get().use { z ->
                        z.nextEntry
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(1024)
                        while (true) {
                            val n = z.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                        if (payload.contentEquals(out.toByteArray())) error("decrypted with wrong password")
                    }
                }.isFailure,
            )

            // Round-trips cleanly with right password
            org.apache.commons.compress.archivers.sevenz.SevenZFile.builder().setFile(out7z).setPassword("s3cr3t!".toCharArray()).get().use { z ->
                val item = z.nextEntry
                assertEquals("secret.txt", item.name)
                val buf = ByteArray(item.size.toInt())
                var offset = 0
                while (offset < buf.size) {
                    val n = z.read(buf, offset, buf.size - offset)
                    if (n < 0) break
                    offset += n
                }
                assertTrue(payload.contentEquals(buf))
            }

            // Split archive creation produces .001, .002, ... parts that reassemble identically
            val big = File(dir, "big.bin").apply { writeBytes(ByteArray(10_000) { (it % 251).toByte() }) }
            val parts = com.rootfiles.app.ops.Transfer.splitFile(big, 4096L)
            assertEquals(3, parts.size)
            assertFalse(big.exists())
            assertEquals("big.bin.001", parts[0].name)
            assertEquals("big.bin.003", parts[2].name)
            val reassembled = parts.flatMap { it.readBytes().toList() }.toByteArray()
            assertEquals(10_000, reassembled.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun checksumVerifyAndFreedesktopTrash() {
        // Constant-time hash comparison
        val sample = "hello world".byteInputStream()
        val sha256 = com.rootfiles.app.ui.PropertiesDialogs.checksum(sample, "SHA-256")
        assertTrue(com.rootfiles.app.ui.PropertiesDialogs.hashesMatch(sha256.uppercase(), sha256))
        assertTrue(com.rootfiles.app.ui.PropertiesDialogs.hashesMatch("  $sha256  ", sha256))
        assertFalse(com.rootfiles.app.ui.PropertiesDialogs.hashesMatch("0".repeat(64), sha256))
        assertFalse(com.rootfiles.app.ui.PropertiesDialogs.hashesMatch("", sha256))

        // SHA-1 and SHA-512 supported
        assertEquals(40, com.rootfiles.app.ui.PropertiesDialogs.checksum("abc".byteInputStream(), "SHA-1").length)
        assertEquals(128, com.rootfiles.app.ui.PropertiesDialogs.checksum("abc".byteInputStream(), "SHA-512").length)

        // Freedesktop.org Trash spec round-trip
        val storage = Files.createTempDirectory("trash-test").toFile()
        try {
            val trashRoot = File(storage, ".Trash")
            val encoded = com.rootfiles.app.fs.Trash.encodePath("/storage/emulated/0/My Files/a+b%c.txt")
            assertEquals("/storage/emulated/0/My%20Files/a%2Bb%25c.txt", encoded)
            assertEquals("/storage/emulated/0/My Files/a+b%c.txt", com.rootfiles.app.fs.Trash.decodePath(encoded))

            assertTrue(com.rootfiles.app.fs.Trash.canTrash("${storage.path}/doc.txt", storage.path))
            assertFalse(com.rootfiles.app.fs.Trash.canTrash(storage.path, storage.path))
            assertFalse(com.rootfiles.app.fs.Trash.canTrash("${trashRoot.path}/files/x", storage.path))
            assertFalse(com.rootfiles.app.fs.Trash.canTrash("sftp://srv/doc.txt", storage.path))

            val f1 = File(storage, "note 1.txt").apply { writeText("first") }
            val t1 = com.rootfiles.app.fs.Trash.trash(f1.path, trashRoot)
            assertFalse(f1.exists())
            assertTrue(t1.infoFile.readText().startsWith("[Trash Info]\nPath="))
            assertTrue(t1.infoFile.readText().contains("DeletionDate="))

            // Second file with same name gets .2 suffix
            val f2 = File(storage, "note 1.txt").apply { writeText("second") }
            val t2 = com.rootfiles.app.fs.Trash.trash(f2.path, trashRoot)
            assertEquals("note 1.txt.2", t2.id)
            assertEquals(2, com.rootfiles.app.fs.Trash.count(trashRoot))

            // Restore first succeeds; restoring second refuses to overwrite
            com.rootfiles.app.fs.Trash.restore(t1, trashRoot)
            assertEquals("first", f1.readText())
            assertFalse(t1.infoFile.exists())
            assertTrue(runCatching { com.rootfiles.app.fs.Trash.restore(t2, trashRoot) }.exceptionOrNull() is java.io.IOException)

            // Empty cleans remaining items
            com.rootfiles.app.fs.Trash.empty(trashRoot)
            assertEquals(0, com.rootfiles.app.fs.Trash.count(trashRoot))
            assertEquals(0, com.rootfiles.app.fs.Trash.list(trashRoot).size)
        } finally {
            storage.deleteRecursively()
        }
    }

    @Test fun tlsTrustPinsSelfSignedAndRejectsChangedCert() {
        fun fakeCert(bytes: ByteArray, cn: String): java.security.cert.X509Certificate {
            val now = java.util.Date(1798000000000L)
            val later = java.util.Date(1829536000000L)
            val principal = javax.security.auth.x500.X500Principal("CN=$cn")
            return object : java.security.cert.X509Certificate() {
                override fun getEncoded(): ByteArray = bytes
                override fun getSubjectX500Principal() = principal
                override fun getIssuerX500Principal() = principal
                override fun getNotBefore() = now
                override fun getNotAfter() = later
                override fun checkValidity() {}
                override fun checkValidity(date: java.util.Date?) {}
                override fun getVersion() = 3
                override fun getSerialNumber() = java.math.BigInteger.ONE
                override fun getIssuerDN() = principal
                override fun getSubjectDN() = principal
                override fun getSigAlgName() = "SHA256withRSA"
                override fun getSigAlgOID() = "1.2.840.113549.1.1.11"
                override fun getSigAlgParams(): ByteArray? = null
                override fun getIssuerUniqueID(): BooleanArray? = null
                override fun getSubjectUniqueID(): BooleanArray? = null
                override fun getKeyUsage(): BooleanArray? = null
                override fun getBasicConstraints() = -1
                override fun getTBSCertificate() = bytes
                override fun getSignature() = bytes
                override fun verify(key: java.security.PublicKey?) {}
                override fun verify(key: java.security.PublicKey?, sigProvider: String?) {}
                override fun toString() = "FakeCert($cn)"
                override fun getPublicKey(): java.security.PublicKey = throw UnsupportedOperationException()
                override fun hasUnsupportedCriticalExtension() = false
                override fun getCriticalExtensionOIDs(): MutableSet<String>? = null
                override fun getNonCriticalExtensionOIDs(): MutableSet<String>? = null
                override fun getExtensionValue(oid: String?): ByteArray? = null
            }
        }

        val untrustedDelegate = object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) {
                throw java.security.cert.CertificateException("Trust anchor not found")
            }
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
        }

        val certA = fakeCert("cert-a".toByteArray(), "localhost")
        val certB = fakeCert("cert-b".toByteArray(), "localhost")
        val fpA = com.rootfiles.app.fs.TlsTrust.fingerprint(certA)
        val fpB = com.rootfiles.app.fs.TlsTrust.fingerprint(certB)

        val unpinned = com.rootfiles.app.data.Server(
            id = "s1", name = "nas", host = "192.168.0.10", share = "", domain = "", user = "u",
            password = "p", protocol = com.rootfiles.app.data.ServerProtocol.WEBDAVS, port = 443,
        )
        val unknownErr = runCatching {
            com.rootfiles.app.fs.TlsTrust.trustManager(unpinned, untrustedDelegate).checkServerTrusted(arrayOf(certA), "RSA")
        }.exceptionOrNull()!!
        val unwrappedUnknown = com.rootfiles.app.fs.TlsTrust.unwrap(javax.net.ssl.SSLHandshakeException("hs").initCause(unknownErr))
        assertTrue(unwrappedUnknown is com.rootfiles.app.fs.TlsCertUnknown)
        val ask = unwrappedUnknown as com.rootfiles.app.fs.TlsCertUnknown
        assertEquals(fpA, ask.fingerprint)
        assertTrue(ask.hostnameMismatch)

        val pinned = unpinned.copy(hostFingerprint = fpA)
        com.rootfiles.app.fs.TlsTrust.trustManager(pinned, untrustedDelegate).checkServerTrusted(arrayOf(certA), "RSA")

        val changedErr = runCatching {
            com.rootfiles.app.fs.TlsTrust.trustManager(pinned, untrustedDelegate).checkServerTrusted(arrayOf(certB), "RSA")
        }.exceptionOrNull()!!
        val unwrappedChanged = com.rootfiles.app.fs.TlsTrust.unwrap(javax.net.ssl.SSLHandshakeException("hs").initCause(changedErr))
        assertTrue(unwrappedChanged is com.rootfiles.app.fs.TlsCertChanged)
        val changed = unwrappedChanged as com.rootfiles.app.fs.TlsCertChanged
        assertEquals(fpA, changed.expected)
        assertEquals(fpB, changed.actual)
    }
}
