package io.legado.app.lib.webdav

import io.legado.app.data.appDb
import io.legado.app.data.entities.Server.WebDavConfig
import okhttp3.Credentials
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

data class Authorization(
    val username: String,
    val password: String,
    val charset: Charset = StandardCharsets.ISO_8859_1
) {

    internal var defaultAuthority:DefaultWebDavAuthority.Snapshot?=null
        private set

    companion object{
        /** Bind only the app-wide default account, not separate explicit servers. */
        internal fun fromDefault(snapshot:DefaultWebDavAuthority.Snapshot)=
            Authorization(snapshot.account,snapshot.password).apply{defaultAuthority=snapshot}
    }

    var name = "Authorization"
        private set

    var data: String = Credentials.basic(username, password, charset)
        private set

    override fun toString(): String {
        return if(defaultAuthority!=null)"Default WebDAV authorization" else "$username:$password"
    }

    constructor(serverID: Long) : this(
        appDb.serverDao.get(serverID)?.getWebDavConfig()
            ?: throw WebDavException("Unexpected WebDav Authorization")
    )

    constructor(webDavConfig: WebDavConfig) : this(webDavConfig.username, webDavConfig.password)

}