package io.github.madtreasures.slicy.printerlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reading the lines of a directory listing (LIST) of the printers' file server. */
class FtpsListingTest {
    private fun parse(line: String): RemoteFile? = FtpsClient.parseListLine(line)

    @Test
    fun filesWithTheirSizes() {
        assertEquals(
            RemoteFile("halter.gcode.3mf", 1632221, false),
            parse("-rw-r--r--    1 1000     1000      1632221 Jun 17  2025 halter.gcode.3mf"),
        )
        // as the stand-in server of the tests writes it
        assertEquals(RemoteFile("it_upload.gcode.3mf", 5242880, false), parse("-rw-------    1 ftp      ftp       5242880 Dec 16 00:10 it_upload.gcode.3mf"))
        assertEquals(RemoteFile("empty.3mf", 0, false), parse("-rwxrwxrwx 1 root root 0 Jan  1  1970 empty.3mf"))
        // larger than 2 GB
        assertEquals(RemoteFile("timelapse.mp4", 5_000_000_000, false), parse("-rw-r--r-- 1 0 0 5000000000 Mar  3 12:00 timelapse.mp4"))
        // line ends as they come over the network
        assertEquals(RemoteFile("a.3mf", 7, false), parse("-rw-r--r-- 1 0 0 7 Mar  3 12:00 a.3mf\r"))
        assertEquals(RemoteFile("a.3mf", 7, false), parse("-rw-r--r-- 1 0 0 7 Mar  3 12:00 a.3mf\r\n"))
        // access control lists are marked behind the rights
        assertEquals(RemoteFile("a.3mf", 7, false), parse("-rw-r--r--+ 1 0 0 7 Mar  3 12:00 a.3mf"))
    }

    @Test
    fun namesWithSpacesAndOtherCharacters() {
        assertEquals(RemoteFile("name with spaces.3mf", 12, false), parse("-rw-r--r--    1 1000     1000           12 Jun 17  2025 name with spaces.3mf"))
        assertEquals(RemoteFile("Würfel 20 mm.gcode.3mf", 73377, false), parse("-rw-r--r--    1 0        0           73377 Dec 15 22:37 Würfel 20 mm.gcode.3mf"))
        // a name that looks like the columns before it
        assertEquals(RemoteFile("1 2 3 Jan 01 00:00 x", 5, false), parse("-rw-r--r-- 1 0 0 5 Jan 01 00:00 1 2 3 Jan 01 00:00 x"))
        // only the one space after the time belongs to the columns
        assertEquals(RemoteFile(" leading.3mf", 5, false), parse("-rw-r--r-- 1 0 0 5 Jan 01 00:00  leading.3mf"))
        assertEquals(RemoteFile("a -> b.3mf", 5, false), parse("-rw-r--r-- 1 0 0 5 Jan 01 00:00 a -> b.3mf"))
    }

    @Test
    fun directoriesAndLinks() {
        assertEquals(RemoteFile("cache", null, true), parse("drwxr-xr-x    2 0        0            4096 Jan 01 00:00 cache"))
        assertEquals(RemoteFile("my models", null, true), parse("drwxrwxrwx 3 root root 4096 Feb 29  2024 my models"))
        // the name of a link, not what it points to; the number is not the size of the file behind it
        assertEquals(RemoteFile("latest.3mf", null, false), parse("lrwxrwxrwx    1 0        0              11 Jan 01 00:00 latest.3mf -> cache/a.3mf"))
        // the directory itself and the one above are not entries
        assertNull(parse("drwxr-xr-x    2 0        0            4096 Jan 01 00:00 ."))
        assertNull(parse("drwxr-xr-x    2 0        0            4096 Jan 01 00:00 .."))
    }

    @Test
    fun otherLinesAreNotEntries() {
        assertNull(parse(""))
        assertNull(parse("total 12"))
        assertNull(parse("halter.gcode.3mf"))
        // listings of other kinds of servers
        assertNull(parse("12-16-26  12:10AM              5242880 halter.gcode.3mf"))
        assertNull(parse("type=file;size=5242880;modify=20261216001000; halter.gcode.3mf"))
        // a device file has two numbers in place of the size
        assertNull(parse("crw-rw-rw- 1 root root 1, 3 Jan  1 00:00 null"))
        assertNull(parse("-rw-r--r-- 1 0 0 many Jan 01 00:00 a.3mf"))
        assertNull(parse("-rw-r--r-- 1 0 0 5 Jan 01 00:00"))
        // a name goes into further commands and onto the screen: none with control characters
        assertNull(parse("-rw-r--r-- 1 0 0 5 Jan 01 00:00 a\tb.3mf"))
        assertNull(parse("-rw-r--r-- 1 0 0 5 Jan 01 00:00 a\u0007.3mf"))
        assertNull(parse("-rw-r--r-- 1 0 0 5 Jan 01 00:00 a\rDELE b.3mf"))
        assertNull(parse("-rw-r--r-- 1 0 0 5 Jan 01 00:00 a\u0085b.3mf"))
    }

    private fun utc(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0): Long =
        java.time.LocalDateTime.of(year, month, day, hour, minute).toEpochSecond(java.time.ZoneOffset.UTC) * 1000

    @Test
    fun timesOfTheEntries() {
        val now = utc(2026, 12, 16, 12, 0)
        fun time(line: String, at: Long = now): Long? = FtpsClient.parseListEntry(line, at)?.modifiedMillis

        // older than about half a year: the day and the year
        assertEquals(utc(2025, 6, 17), time("-rw-r--r--    1 1000     1000      1632221 Jun 17  2025 halter.gcode.3mf"))
        assertEquals(utc(2024, 2, 29), time("drwxrwxrwx 3 root root 4096 Feb 29  2024 my models"))
        // newer ones: the day and the time, in the year that puts them into the past
        assertEquals(utc(2026, 12, 16, 0, 10), time("-rw-------    1 ftp      ftp       5242880 Dec 16 00:10 it_upload.gcode.3mf"))
        assertEquals(utc(2026, 3, 3, 12, 0), time("-rw-r--r-- 1 0 0 5000000000 Mar  3 12:00 timelapse.mp4"))
        assertEquals(utc(2026, 1, 20, 10, 0), time("-rw-r--r-- 1 0 0 5 Jan 20 10:00 a.3mf"))
        // December, seen in January: the year before
        assertEquals(utc(2026, 12, 31, 23, 59), time("-rw-r--r-- 1 0 0 5 Dec 31 23:59 a.3mf", at = utc(2027, 1, 2, 9, 0)))
        // a printer whose clock runs ahead by days, not by months
        assertEquals(utc(2026, 12, 20, 10, 0), time("-rw-r--r-- 1 0 0 5 Dec 20 10:00 a.3mf"))
        assertEquals(utc(2027, 1, 10, 10, 0), time("-rw-r--r-- 1 0 0 5 Jan 10 10:00 a.3mf"))
        // the 29th of February in the clock form only exists in a leap year
        assertEquals(utc(2028, 2, 29, 10, 0), time("-rw-r--r-- 1 0 0 5 Feb 29 10:00 a.3mf", at = utc(2028, 3, 1)))
        assertNull(time("-rw-r--r-- 1 0 0 5 Feb 29 10:00 a.3mf"))
        // the month in other letter cases
        assertEquals(utc(2025, 6, 17), time("-rw-r--r-- 1 0 0 5 JUN 17  2025 a.3mf"))

        // a date that cannot be read: the entry without its time
        for (date in listOf("Foo 17  2025", "Jun 32  2025", "Feb 30  2024", "Feb 29  2025", "Jun 17  1969", "Jun 17 24:00", "Jun 17 10:60", "Jun 17 10h00")) {
            val line = "-rw-r--r-- 1 0 0 5 $date a.3mf"
            assertEquals(line, RemoteFile("a.3mf", 5, false), parse(line))
            assertNull(line, time(line))
        }
        assertNull(FtpsClient.listedTime("Jun", "x", "2025", now))
    }
}
