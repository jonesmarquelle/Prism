package desktop.signin.connect

import com.prism.music.connect.Handoff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The desktop's Handoff stand-in keeps the phone's constants (connect/Handoff.kt is Android only, so it isn't copied). */
class HandoffConstantsTest {
    private val phone = File("../app/src/main/java/com/prism/music/connect/Handoff.kt").readText()

    /** The phone still waits when "Switch account?" is answered at its last second, with time for the answer itself. */
    @Test fun thePhoneWaitsLongerThanTheSwitchQuestion() {
        assertTrue(com.prism.music.connect.HandoffPeer.COMPUTER_SIGN_IN_MS >= ConnectReceiver.SWITCH_WAIT_MS + ConnectReceiver.FINISH_MS)
    }

    @Test fun sameAsThePhone() {
        assertEquals(Regex("""const val VERSION = (\d+)""").find(phone)!!.groupValues[1].toInt(), Handoff.VERSION)
        assertEquals(Regex("""const val PORT = (\d+)""").find(phone)!!.groupValues[1].toInt(), Handoff.PORT)
        val keys = Regex("""val SIGN_IN_KEYS = setOf\(([^)]*)\)""").find(phone)!!.groupValues[1]
            .split(',').map { it.trim().trim('"') }.filter { it.isNotEmpty() }.toSet()
        assertEquals(keys, Handoff.SIGN_IN_KEYS)
    }
}
