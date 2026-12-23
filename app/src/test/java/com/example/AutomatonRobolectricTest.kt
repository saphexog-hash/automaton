package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.domain.ConstitutionGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutomatonRobolectricTest {

    @Test
    fun verifyAppResourcesAndConstitutionKernel() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Automaton", context.getString(R.string.app_name))
        assertTrue(context.getString(R.string.firestore_database_id).isNotBlank())
        assertEquals(5, ConstitutionGuard.rules.size)
        assertTrue(ConstitutionGuard.systemPromptClause().contains("SANDBOX"))
    }
}
