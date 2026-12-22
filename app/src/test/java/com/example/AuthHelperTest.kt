package com.example

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import com.example.auth.getFirebaseAuthOrNull
import com.example.auth.resolveDefaultWebClientId
import com.google.firebase.FirebaseApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuthHelperTest {

    @Test
    fun resolveDefaultWebClientId_returnsNullWhenResourceMissing() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val missingRes = object : Resources(base.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getIdentifier(name: String?, defType: String?, defPackage: String?): Int = 0
        }
        val wrapped = object : ContextWrapper(base) {
            override fun getResources(): Resources = missingRes
        }

        assertNull(resolveDefaultWebClientId(wrapped))
    }

    @Test
    fun resolveDefaultWebClientId_returnsNullWhenResourceBlank() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val blankRes = object : Resources(base.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getIdentifier(name: String?, defType: String?, defPackage: String?): Int = 12345
            override fun getString(id: Int): String = "   "
        }
        val wrapped = object : ContextWrapper(base) {
            override fun getResources(): Resources = blankRes
        }

        assertNull(resolveDefaultWebClientId(wrapped))
    }

    @Test
    fun resolveDefaultWebClientId_returnsTrimmedValueWhenConfigured() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val validRes = object : Resources(base.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getIdentifier(name: String?, defType: String?, defPackage: String?): Int = 12345
            override fun getString(id: Int): String = "  test-client-id.example  "
        }
        val wrapped = object : ContextWrapper(base) {
            override fun getResources(): Resources = validRes
        }

        assertEquals("test-client-id.example", resolveDefaultWebClientId(wrapped))
    }

    @Test
    fun getFirebaseAuthOrNull_handlesUninitializedFirebaseSafely() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        // Ensure no crash regardless of whether google-services.json is bundled in test resources.
        val existingApps = FirebaseApp.getApps(base)
        if (existingApps.isEmpty()) {
            val result = getFirebaseAuthOrNull(base)
            // Either initializes cleanly from bundled google-services.json or safely returns null.
            assertEquals(FirebaseApp.getApps(base).isNotEmpty(), result != null)
        } else {
            val result = getFirebaseAuthOrNull(base)
            assertEquals(true, result != null)
        }
    }
}
