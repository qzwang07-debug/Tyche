package com.example.giftbag.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DouyinHostResolverTest {
    @Test
    fun extractsStreamerSecUserIdAndIgnoresSharerJsonSecuid() {
        val sampleSecUid = "MS4wLjABAAAASampleStreamerSecUserId1234567890"
        val redirectUrl =
            "https://webcast.amemv.com/douyin/webcast/reflow/1000000000000000001?" +
                "u_code=sample_ucode&with_sec_did=1&" +
                "sec_user_id=$sampleSecUid&" +
                "ecom_share_track_params=%7B%22secuid%22%3A%22MS4wLjABAAAASampleSharerOnly1234567890%22%7D"

        assertEquals(
            sampleSecUid,
            DouyinHostResolver.extractSecUserId(redirectUrl),
        )
        assertEquals(
            "snssdk1128://user/profile?sec_uid=$sampleSecUid",
            DouyinHostResolver.buildProfileUri(sampleSecUid),
        )
    }

    @Test
    fun validatesAllowedDouyinDomainsAndRejectsNonDouyinHosts() {
        assertTrue(DouyinHostResolver.isAllowedDouyinUrl("https://v.douyin.com/sampleCode1/"))
        assertTrue(DouyinHostResolver.isAllowedDouyinUrl("https://webcast.amemv.com/douyin/webcast/reflow/123"))
        assertTrue(DouyinHostResolver.isAllowedDouyinUrl("https://www.iesdouyin.com/share/user/abc"))
        assertFalse(DouyinHostResolver.isAllowedDouyinUrl("https://evil-douyin.com.attacker.test/x"))
        assertFalse(DouyinHostResolver.isAllowedDouyinUrl("javascript:alert(1)"))
        assertNull(DouyinHostResolver.extractSecUserId("https://v.douyin.com/sampleCode1/"))
    }
}
