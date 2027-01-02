package com.github.gwx90.revenera.core.datastore

import com.github.gwx90.revenera.core.rustbridge.RvpException
import com.github.gwx90.revenera.core.rustbridge.RvpHost
import com.github.gwx90.revenera.core.rustbridge.RvpManifest
import com.github.gwx90.revenera.core.rustbridge.rvpCapabilities
import com.github.gwx90.revenera.core.rustbridge.rvpManifest
import com.github.gwx90.revenera.core.rustbridge.rvpVerify

// Limit the document read before allocating the byte array. The core rechecks
// the limit and verifies the exact same bytes on both review and install.
internal const val MAX_RVP_BYTES = 32 * 1024
internal data class VerifiedPackage(val manifest: HomeManifest, val fingerprint: String, val digest: String)

// Both Android flavors ship the full set of native v1 renderers.
private val androidHost by lazy { RvpHost(externalAllowed = true, capabilities = rvpCapabilities()) }

internal inline fun <T> packageCheck(block: () -> T): T = try {
    block()
} catch (failure: RvpException) {
    throw HomePackageProblem(when (failure) {
        is RvpException.Channel -> "此版本不支持安装外部模块"
        is RvpException.Size -> "模块包超过 32 KiB"
        is RvpException.Format -> "请选择完整且带发布者签名的 .rvp 模块包"
        is RvpException.Key -> "发布者公钥不符合要求"
        is RvpException.Signature -> "模块签名验证失败"
        is RvpException.Host -> "模块格式或宿主版本不兼容"
        is RvpException.Identity -> "模块标识无效、重复或使用了保留名称"
        is RvpException.Version -> "模块版本号无效"
        is RvpException.Capability -> "模块需要当前版本不支持的能力"
        is RvpException.Provider -> "模块请求了不支持的数据或操作"
        is RvpException.Component -> "模块缺少与数据匹配的展示组件"
        is RvpException.Publisher -> "同名模块的发布者指纹不一致"
        is RvpException.Downgrade -> "版本过旧、已安装或同版本内容不一致"
    })
}

private fun RvpManifest.android() = HomeManifest(
    manifestVersion, pluginId, pluginVersion, hostApiVersion, requiredCapabilities, optionalCapabilities,
    providers.map { HomeProvider(it.providerId, it.capability, it.actions) },
    components.map { HomeComponent(it.componentId, it.capability) },
)

internal fun parseHomeManifest(bytes: ByteArray) = packageCheck { rvpManifest(bytes, androidHost).android() }

internal fun verifyPackage(bytes: ByteArray) = packageCheck {
    val verified = rvpVerify(bytes, androidHost)
    VerifiedPackage(verified.manifest.android(), verified.fingerprint, verified.digest)
}
