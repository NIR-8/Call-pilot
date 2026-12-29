package com.pickup.app

/** Pure GSM/UMTS TP-Status decoding and multipart aggregation. */
internal object SmsDeliveryStatus {
    fun fromTpStatus(status: Int?): String = when {
        status == null -> "pending"
        status in 0x00..0x1F -> "delivered"
        status in 0x20..0x3F -> "pending"
        else -> "failed"
    }

    fun aggregate(partStates: List<String?>, partCount: Int): String {
        val states = (0 until partCount.coerceAtLeast(1)).map { partStates.getOrNull(it) }
        return when {
            states.any { it == "failed" } -> "failed"
            states.all { it == "delivered" } -> "delivered"
            else -> "pending"
        }
    }
}
