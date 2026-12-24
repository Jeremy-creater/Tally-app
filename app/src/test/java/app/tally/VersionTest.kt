package app.tally

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 打进安装包的版本号（M8 WI-12）。版本号只能变大，不然手机上没法覆盖安装。 */
@RunWith(AndroidJUnit4::class)
class VersionTest {
    @Test
    fun `this build is 0_19_0 with version code 34`() {
        val app: Application = ApplicationProvider.getApplicationContext()
        val info = app.packageManager.getPackageInfo(app.packageName, 0)

        assertEquals("0.19.0", info.versionName)
        assertEquals(34L, info.longVersionCode)
    }
}
