package cn.limpu.hita.data.repository

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.web.eas.BenbuEASWebSource
import cn.limpu.hita.data.source.web.eas.EASWebSource
import cn.limpu.hita.data.source.web.eas.WeihaiEASWebSource
import cn.limpu.hita.data.source.web.service.EASService
import cn.limpu.hita.data.source.web.service.EASShenzhenService

internal object LegacyEasRepositorySourceFactory {
    fun shenzhen(
        onTokenRefreshed: (EASToken) -> Unit,
        credentialProvider: (EASToken.Campus, String?) ->
            cn.limpu.hita.data.source.preference.EasCredential?,
        onApiSessionChanged: (EASToken, String?, Map<String, String>) -> Unit,
    ): EASShenzhenService = EASWebSource(
        onApiSessionChanged = onApiSessionChanged,
        onTokenRefreshed = onTokenRefreshed,
        credentialProvider = credentialProvider,
    )

    fun benbu(onTokenRefreshed: (EASToken) -> Unit): EASService =
        BenbuEASWebSource(onTokenRefreshed)

    fun weihai(onTokenRefreshed: (EASToken) -> Unit): EASService =
        WeihaiEASWebSource(onTokenRefreshed)
}

