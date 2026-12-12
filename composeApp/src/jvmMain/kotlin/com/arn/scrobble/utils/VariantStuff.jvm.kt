package com.arn.scrobble.utils

import com.arn.scrobble.VariantStuffInterface
import com.arn.scrobble.billing.BaseBillingRepository
import com.arn.scrobble.billing.BillingRepository
import com.arn.scrobble.review.BaseReviewPrompter
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

actual val VariantStuff = object : VariantStuffInterface {
    override val billingRepository: BaseBillingRepository = BillingRepository(
        context = null,
        scope = Stuff.appScope,
        lastCheckTime = flow {
            emitAll(PlatformStuff.mainPrefs.data.map { it.lastLicenseCheckTime }
                .distinctUntilChanged())
        },
        setLastCheckTime = { time ->
            PlatformStuff.mainPrefs.updateData { it.copy(lastLicenseCheckTime = time) }
        },
        receipt = flow { emitAll(Stuff.receiptFlow) },
        setReceipt = Stuff::setReceipt,
        httpPost = Stuff::httpPost,
        deviceIdentifier = PlatformStuff::getDeviceIdentifier,
        openInBrowser = PlatformStuff::openInBrowser,
    )

    override val reviewPrompter: BaseReviewPrompter = BaseReviewPrompter(
        lastCheckTime = flowOf(-1L),
        setLastCheckTime = { }
    )

    // 指向个人 Fork 仓库的发布检查地址，防止桌面端自动更新误下载原作者上游原版安装包覆盖 MusicMark 等定制功能
    override val githubApiUrl: String =
        "https://api.github.com/repos/xiong071411/pano-scrobbler/releases/latest"
}