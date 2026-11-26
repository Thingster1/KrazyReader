package krazy.books.reader

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app name and books strings from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Krazy Reader", context.getString(R.string.app_name))
        assertEquals("Books", context.getString(R.string.shelves_title))
        assertEquals("Books", context.getString(R.string.library_title))
    }
}
