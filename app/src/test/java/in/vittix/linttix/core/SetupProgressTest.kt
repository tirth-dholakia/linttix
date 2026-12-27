package `in`.vittix.linttix.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SetupProgressTest {
    private val start = SetupProgress()

    @Test
    fun `markers and apt status lines move through the stages`() {
        val lists = start.after(listOf("@@linttix lists", "dlstatus:1:50.0000:Retrieving file 1 of 2"))
        assertEquals(SetupStage.PACKAGE_LISTS, lists.stage)

        val fetching = lists.after(listOf("@@linttix packages", "dlstatus:3:50.0000:Retrieving file 3 of 6"))
        assertEquals(SetupStage.FETCH_PACKAGES, fetching.stage)
        assertEquals("Retrieving file 3 of 6", fetching.detail)

        // A package name may carry its architecture.
        val installing = fetching.after(listOf("pmstatus:libx11-6:arm64:50.5:Unpacking libx11-6 (arm64)"))
        assertEquals(SetupStage.INSTALL_PACKAGES, installing.stage)
        assertEquals("Unpacking libx11-6 (arm64)", installing.detail)

        val finishing = installing.after(listOf("@@linttix finish", "pmstatus:x:10:Removing x"))
        assertEquals(SetupStage.FINISH, finishing.stage)
    }

    @Test
    fun `counted installs of apk and dnf move the bar`() {
        val packages = start.after(listOf("@@linttix packages"))
        for (line in listOf("(50/100) Installing xfwm4 (4.20)", "[ 50/100] Installing xfwm4-0:4.20")) {
            val installing = packages.after(listOf(line))
            assertEquals(line, SetupStage.INSTALL_PACKAGES, installing.stage)
        }
    }

    @Test
    fun `progress never goes backwards`() {
        val installing = start.after(listOf("@@linttix packages", "pmstatus:a:80:Setting up a"))
        assertEquals(installing, installing.after(listOf("@@linttix lists", "dlstatus:1:5:again")))
        assertEquals(installing.fraction, installing.after(listOf("pmstatus:b:10:Setting up b")).fraction)
    }

    @Test
    fun `status lines are kept out of what is shown`() {
        val lines = listOf("@@linttix lists", "Get:1 http://deb.debian.org trixie", "dlstatus:1:0:x", "pmstatus:a:1:y")
        assertEquals(listOf("Get:1 http://deb.debian.org trixie"), SetupProgress.readable(lines))
    }

    @Test
    fun `known failures are recognised`() {
        assertEquals(SetupProblem.NETWORK, SetupProblem.find(listOf("W: Temporary failure resolving 'deb.debian.org'")))
        assertEquals(SetupProblem.STORAGE, SetupProblem.find(listOf("dpkg: error: No space left on device")))
        assertNull(SetupProblem.find(listOf("E: something else")))
    }
}
