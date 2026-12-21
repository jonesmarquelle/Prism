package com.prism.music

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.memory.MemoryCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * C23 (1.8.9.6 §4): Prism caps Coil's in-memory image cache at 12% of the app's memory class
 * instead of Coil's 20% default, cutting ~20 MB of hardware-bitmap graphics memory on a 256 MB
 * memory-class phone (such as the Galaxy A16) during cover-heavy album browsing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CoverCacheCapTest {

    @Test
    fun imageLoaderCapsMemoryCacheBelowCoilDefault() {
        val context = RuntimeEnvironment.getApplication()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        shadowOf(am).setMemoryClass(256)

        val defaultLoader = ImageLoader.Builder(context).build()
        val prismLoader = PrismApp().newImageLoader(context)
        try {
            val defaultMax = defaultLoader.memoryCache?.maxSize
            val prismMax = prismLoader.memoryCache?.maxSize
            assertNotNull("default memory cache", defaultMax)
            assertNotNull("prism memory cache", prismMax)

            val expectedCap = MemoryCache.Builder().maxSizePercent(context, 0.12).build().maxSize
            assertEquals("12% of 256 MB memory class", expectedCap, prismMax!!)
            assertTrue(
                "Prism cover cache ($prismMax) should be strictly below Coil's 20% default ($defaultMax)",
                prismMax < defaultMax!!,
            )
            // On a 256 MB memory class (A16), default is ~51.2 MB and capped is ~30.7 MB (>= 20 MB saved).
            val savedBytes = defaultMax - prismMax
            assertTrue(
                "Expected at least 20 MB saved on 256 MB memory class, got ${savedBytes / (1024 * 1024)} MB",
                savedBytes >= 20L * 1024 * 1024,
            )
        } finally {
            defaultLoader.shutdown()
            prismLoader.shutdown()
        }
    }

    @Test
    fun imageLoaderMemoryCacheScalesWithLowerMemoryClass() {
        val context = RuntimeEnvironment.getApplication()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        shadowOf(am).setMemoryClass(128)

        val prismLoader = PrismApp().newImageLoader(context)
        try {
            val prismMax = prismLoader.memoryCache?.maxSize
            assertNotNull("prism memory cache", prismMax)
            val expectedCap = MemoryCache.Builder().maxSizePercent(context, 0.12).build().maxSize
            assertEquals("12% of 128 MB memory class", expectedCap, prismMax!!)
            assertTrue("128 MB class cap should stay under 16 MB", prismMax <= 16L * 1024 * 1024)
        } finally {
            prismLoader.shutdown()
        }
    }
}
