package cz.marek.kinosal

import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import java.util.Properties

/** Seznam sdílených složek na serveru (jcifs-ng umí výpis sdílení přes SRVSVC, smbj ne). */
object Shares {
    private fun context(user: String, password: String, domain: String): CIFSContext {
        val p = Properties()
        p.setProperty("jcifs.smb.client.minVersion", "SMB202")
        p.setProperty("jcifs.smb.client.maxVersion", "SMB311")
        p.setProperty("jcifs.resolveOrder", "DNS,BCAST")
        p.setProperty("jcifs.smb.client.responseTimeout", "8000")
        p.setProperty("jcifs.smb.client.soTimeout", "10000")
        p.setProperty("jcifs.smb.client.connTimeout", "5000")
        val base = BaseContext(PropertyConfiguration(p))
        return if (user.isBlank()) base.withGuestCrendentials()
        else base.withCredentials(NtlmPasswordAuthenticator(domain.ifBlank { null }, user, password))
    }

    /** Vrátí názvy sdílení (bez administrativních IPC$, ADMIN$, C$…). Při chybě vyhodí výjimku. */
    fun list(host: String, user: String, password: String, domain: String = ""): List<String> {
        val ctx = context(user, password, domain)
        val root = SmbFile("smb://$host/", ctx)
        val names: Array<String> = try {
            root.list()
        } finally {
            root.close()
        }
        return names.map { it.trimEnd('/') }
            .filter { it.isNotBlank() && !it.endsWith("$") }
            .sortedBy { it.lowercase() }
    }

    /** Podsložky ve sdílení (přes smbj – stejná knihovna, jakou pak čte přehrávač). */
    fun folders(host: String, share: String, path: String, user: String, password: String, domain: String): List<String> {
        val src = SmbSource("_browse", "", host, share, "", user, password, domain)
        return SmbPool.list(src, path).filter { it.isDir && !it.name.startsWith(".") && !it.name.endsWith("$") }
            .map { it.name }.sortedBy { it.lowercase() }
    }
}
