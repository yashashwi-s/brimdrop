package com.wayspan.android

import com.wayspan.android.service.PhoneActionsExecutor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneActionsExecutorTest {

    @Test
    fun acceptsCleanHttpsAndHttpUrls() {
        assertTrue(PhoneActionsExecutor.isSafeHandoffUrl("https://wayspan.app/docs"))
        assertTrue(PhoneActionsExecutor.isSafeHandoffUrl("http://192.168.1.10:8080/health"))
        assertTrue(PhoneActionsExecutor.isSafeHandoffUrl("  https://github.com/yashashwi-s/wayspan  "))
    }

    @Test
    fun blocksDangerousSchemesCredentialsAndControlChars() {
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("javascript:alert(1)"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("file:///etc/passwd"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("data:text/html,<script>alert(1)</script>"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("intent://scan/#Intent;end"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("https://user:pass@example.com"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl("https://wayspan.app/\nbad"))
        assertFalse(PhoneActionsExecutor.isSafeHandoffUrl(""))
    }
}
