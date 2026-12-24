package app.tally.security

import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import org.junit.Assert.assertEquals
import org.junit.Test

/** FX-6：只认指纹级（“强”）生物识别；“弱”级的人脸识别不能解锁。真手机上的实际效果要在手机上验证。 */
class BiometricGateTest {
    @Test
    fun `only strong biometrics are accepted`() {
        assertEquals(BIOMETRIC_STRONG, BiometricGate.AUTHENTICATORS)
    }
}
