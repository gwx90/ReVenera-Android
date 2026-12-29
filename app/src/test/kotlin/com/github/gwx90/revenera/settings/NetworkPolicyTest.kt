package com.github.gwx90.revenera.settings

import android.app.Application
import android.content.pm.PackageManager
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class NetworkPolicyTest {
    @Test
    fun localNetworkPermissionAndPolicyAreDeclared() {
        val app = RuntimeEnvironment.getApplication()
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
        val permissions = app.packageManager.getPackageInfo(app.packageName, flags).requestedPermissions.orEmpty()
        assertTrue("android.permission.ACCESS_LOCAL_NETWORK" in permissions)
        val application = xml("main/AndroidManifest.xml").getElementsByTagName("application").item(0) as Element
        assertEquals(
            "@xml/network_security_config",
            application.getAttributeNS("http://schemas.android.com/apk/res/android", "networkSecurityConfig"),
        )
    }

    @Test
    fun onlyDebugCanUseTheEmulatorHostOverHttp() {
        val local = mapOf("localhost" to false, "127.0.0.1" to false, "local" to true, "lan" to true, "home.arpa" to true)
        for (variant in listOf("main", "debug")) {
            val root = xml("$variant/res/xml/network_security_config.xml")
            val base = root.getElementsByTagName("base-config")
            val rules = root.getElementsByTagName("domain-config")
            assertEquals(1, base.length)
            assertEquals(1, rules.length)
            assertEquals("false", (base.item(0) as Element).getAttribute("cleartextTrafficPermitted"))
            val rule = rules.item(0) as Element
            assertEquals("true", rule.getAttribute("cleartextTrafficPermitted"))
            val domains = rule.getElementsByTagName("domain")
            val expected = if (variant == "debug") local + ("10.0.2.2" to false) else local
            assertEquals(expected.size, domains.length)
            assertEquals(expected, (0 until domains.length).associate {
                val domain = domains.item(it) as Element
                domain.textContent.trim() to domain.getAttribute("includeSubdomains").toBooleanStrict()
            })
        }
    }

    private fun xml(path: String): Element = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
    }.newDocumentBuilder().parse(File("src/$path")).documentElement
}
