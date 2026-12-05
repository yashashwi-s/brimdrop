package com.brimdrop.android

import com.brimdrop.android.service.PhoneActionsExecutor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneActionsExecutorTest {

    @Test
    fun acceptsCleanHttpsAndHttpUrls() {
        assertTrue(PhoneActionsExecutor.isSafeHandoffUrl("https://brimdrop.app/docs"))
        assertTrue(PhoneActionsExecutor.isSafeHandoffUrl("HTTPS://BRIMDROP.APP/release?v=1#top"))
        assertTrue(PhoneActionsExecutor.isSafeHandoffUrl("http://192.168.1.10:8080/health"))
        assertTrue(PhoneActionsExecutor.isSafeHandoffUrl("  https://github.com/yashashwi-s/brimdrop  "))
    }

    @Test
    fun blocksDangerousSchemesCredentialsControlCharsAndOversizedUrls() {
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("javascript:alert(1)"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("file:///etc/passwd"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("data:text/html,<script>alert(1)</script>"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("intent://scan/#Intent;end"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("content://com.android.contacts/contacts"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("tel:+15551234567"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("sms:+15551234567"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("ftp://files.example.com/archive.zip"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("https://user:pass@example.com"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("https://brimdrop.app/\nbad"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("https://"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("https://example.com/" + "a".repeat(4100)))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl(""))
    }
}
