package app.tally.security

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * 系统指纹（生物识别）解锁的薄包装。只负责弹系统的验证框；成功后由调用方解锁。
 * 验证框上的“用密码”按钮关掉框，回到密码键盘。电脑端测试里没有指纹硬件，[isAvailable] 为 false。
 */
class BiometricGate(private val activity: FragmentActivity) {
    fun isAvailable(): Boolean =
        BiometricManager.from(activity).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    fun prompt(onSuccess: () -> Unit) {
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("解锁")
            .setNegativeButtonText("用密码")
            .setAllowedAuthenticators(AUTHENTICATORS)
            .build()
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback).authenticate(info)
    }

    companion object {
        /** 只认“强”级生物识别（指纹等）；“弱”级的人脸识别不算。 */
        const val AUTHENTICATORS = BIOMETRIC_STRONG
    }
}
