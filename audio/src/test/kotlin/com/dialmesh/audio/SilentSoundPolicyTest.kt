package com.dialmesh.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SilentSoundPolicyTest {

    @Test
    fun policyIsSilentByDefaultAndNeverTriggersOnUnconfirmedEvents() {
        val policy = SoundNotificationPolicy()
        assertTrue(policy.isSilentByDefault)
        assertFalse(policy.isSoundNotificationsEnabled())

        for (event in ConfirmedCallEvent.entries) {
            assertFalse(
                "Must remain silent by default for $event",
                policy.shouldAllowSystemNotificationCue(event, isEventConfirmed = true),
            )
        }

        policy.setSoundNotificationsEnabled(true)
        assertFalse(
            "Unconfirmed event must NEVER trigger notification audio",
            policy.shouldAllowSystemNotificationCue(ConfirmedCallEvent.CALL_ESTABLISHED_E2EE, isEventConfirmed = false),
        )
        assertTrue(
            "Explicitly enabled user setting allows system cue on confirmed call event",
            policy.shouldAllowSystemNotificationCue(ConfirmedCallEvent.CALL_ESTABLISHED_E2EE, isEventConfirmed = true),
        )

        policy.setSoundNotificationsEnabled(false)
        assertFalse(
            policy.shouldAllowSystemNotificationCue(ConfirmedCallEvent.INCOMING_CALL_RINGING, isEventConfirmed = true),
        )
    }
}
