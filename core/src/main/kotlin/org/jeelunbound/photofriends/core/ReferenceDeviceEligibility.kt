package org.jeelunbound.photofriends.core

/** Platform capabilities measured separately from the independently reviewed device identity. */
enum class ReferenceKeyProtection {
    UNKNOWN, SOFTWARE, KEYSTORE_WRAPPED_SOFTWARE, HARDWARE_NON_EXPORTABLE, KEYSTORE_NON_EXPORTABLE_UNVERIFIED,
}

class ReferenceDeviceEvidence(
    val device: ReferenceDevice,
    val androidApi: Int,
    val signing: ReferenceKeyProtection,
    val encryption: ReferenceKeyProtection,
)

/** Candidate prerequisites only. The application release gate remains hard-disabled. */
object ReferenceDeviceEligibility {
    fun permits(device: ReferenceDevice, approvedDevice: ReferenceDevice?, evidence: ReferenceDeviceEvidence?): Boolean =
        approvedDevice == device && evidence != null && evidence.device == device && evidence.androidApi >= 31 &&
            evidence.signing == ReferenceKeyProtection.HARDWARE_NON_EXPORTABLE &&
            evidence.encryption == ReferenceKeyProtection.HARDWARE_NON_EXPORTABLE
}
