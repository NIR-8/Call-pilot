package com.pickup.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SmsDeliveryStatusTest {
    @Test fun completedTpStatusIsDelivered() {
        assertEquals("delivered", SmsDeliveryStatus.fromTpStatus(0x00))
        assertEquals("delivered", SmsDeliveryStatus.fromTpStatus(0x1F))
    }

    @Test fun temporaryTpStatusIsPending() {
        assertEquals("pending", SmsDeliveryStatus.fromTpStatus(0x20))
        assertEquals("pending", SmsDeliveryStatus.fromTpStatus(0x3F))
        assertEquals("pending", SmsDeliveryStatus.fromTpStatus(null))
    }

    @Test fun permanentTpStatusIsFailed() {
        assertEquals("failed", SmsDeliveryStatus.fromTpStatus(0x40))
        assertEquals("failed", SmsDeliveryStatus.fromTpStatus(0x7F))
    }

    @Test fun multipartIsDeliveredOnlyWhenEveryPartIsDelivered() {
        assertEquals("delivered", SmsDeliveryStatus.aggregate(listOf("delivered", "delivered"), 2))
        assertEquals("pending", SmsDeliveryStatus.aggregate(listOf("delivered", null), 2))
    }

    @Test fun anyFailedPartFailsTheWholeMessage() {
        assertEquals("failed", SmsDeliveryStatus.aggregate(listOf("delivered", "failed"), 2))
    }
}
