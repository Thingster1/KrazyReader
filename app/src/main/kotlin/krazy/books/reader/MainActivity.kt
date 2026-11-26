package krazy.books.reader

import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import krazy.books.reader.ui.library.LibraryActivity

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, LibraryActivity::class.java))
        finish()
    }
}
