package com.github.gwx90.revenera.deeplink

import android.app.Application
import android.content.Intent
import android.net.Uri
import com.github.gwx90.revenera.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class GalleryLinkTest {
    @Test
    fun acceptedGalleriesReachMainWithTheCompleteSourceId() {
        val app = RuntimeEnvironment.getApplication()
        for ((link, expected) in mapOf(
            "https://nhentai.net/g/1234/" to GalleryLink("nhentai", "1234"),
            "https://e-hentai.org/g/5678/ABCDEF1234/?p=1" to GalleryLink("ehentai", "5678/abcdef1234"),
            "https://exhentai.org/g/5678/abcdef1234#top" to GalleryLink("ehentai", "5678/abcdef1234"),
        )) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(app.packageName)
                .addCategory(Intent.CATEGORY_BROWSABLE)
            assertEquals(link, MainActivity::class.java.name, intent.resolveActivity(app.packageManager)?.className)
            assertEquals(link, expected, parseGalleryLink(intent.data))
        }
    }

    @Test
    fun rejectsForeignAuthoritiesAndIncompleteOrAmbiguousGalleryIds() {
        assertNull(parseGalleryLink(null))
        for (uri in listOf(
            "http://nhentai.net/g/12", "https://nhentai.net.evil.org/g/12",
            "https://user@nhentai.net/g/12", "https://nhentai.net:8080/g/12", "https://nhentai.net/g/0",
            "https://nhentai.net/g/12/more", "https://nhentai.net/g/%31", "https://e-hentai.org/g/123",
            "https://e-hentai.org/g/123%2F012345abcd", "https://exhentai.org/g/123/abcdefg123",
            "https://exhentai.org/s/abcd/123-1", "content://nhentai.net/g/12", "https:invalid",
        )) assertNull(uri, parseGalleryLink(Uri.parse(uri)))
    }
}
