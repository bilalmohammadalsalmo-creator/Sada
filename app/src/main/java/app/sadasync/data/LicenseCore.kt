package app.sadasync.data

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

// منطق الترخيص الصرف (بلا أندرويد) حتى يمكن اختباره وحده.

enum class Plan { TRIAL, PAID, NONE, REVOKED }

data class LicenseData(val serial: String, val plan: Plan, val expMs: Long, val serverNowMs: Long)

sealed interface LicStatus {
    data class Active(val plan: Plan, val expMs: Long, val daysLeft: Int) : LicStatus
    object Expired : LicStatus
    object Revoked : LicStatus
    /** مرّ أكثر من المهلة دون اتصال ناجح بالخادم. */
    object NeedsCheck : LicStatus
    /** لا ترخيص محفوظًا بعد. */
    object Unknown : LicStatus
}

object LicenseCore {
    const val DAY_MS = 24L * 3600 * 1000
    /** أقصى مدة يعمل فيها الترخيص دون أن يصل الجهاز إلى الخادم. */
    const val GRACE_MS = 7 * DAY_MS

    private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

    /** سيريال مقروء من معرّف الجهاز: SADA-XXXX-XXXX (بلا حروف ملتبسة مثل O وI). */
    fun serialFrom(rawId: String): String {
        val h = MessageDigest.getInstance("SHA-256").digest("sada|$rawId".toByteArray(Charsets.UTF_8))
        val sb = StringBuilder()
        for (i in 0 until 8) sb.append(ALPHABET[(h[i].toInt() and 0xFF) % ALPHABET.length])
        return "SADA-${sb.substring(0, 4)}-${sb.substring(4, 8)}"
    }

    /** يحوّل توقيع ECDSA من صيغة r||s (64 بايت، كما يخرج من WebCrypto) إلى DER الذي تفهمه جافا. */
    fun p1363ToDer(sig: ByteArray): ByteArray {
        require(sig.size == 64) { "bad signature length" }
        fun enc(part: ByteArray): ByteArray {
            var i = 0
            while (i < part.size - 1 && part[i] == 0.toByte()) i++
            var v = part.copyOfRange(i, part.size)
            if (v[0] < 0) v = byteArrayOf(0) + v
            return byteArrayOf(0x02, v.size.toByte()) + v
        }
        val r = enc(sig.copyOfRange(0, 32))
        val s = enc(sig.copyOfRange(32, 64))
        return byteArrayOf(0x30, (r.size + s.size).toByte()) + r + s
    }

    fun verify(pubKeyB64: String, payload: String, sigB64: String): Boolean = try {
        val pub = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(pubKeyB64.trim())))
        val der = p1363ToDer(Base64.getDecoder().decode(sigB64.trim()))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(pub)
            update(payload.toByteArray(Charsets.UTF_8))
            verify(der)
        }
    } catch (e: Exception) {
        false
    }

    /** يقرأ الحمولة (موقّعة ومتحقَّق منها قبل هذه الخطوة). يرفض ترخيصًا لسيريال آخر. */
    fun parse(payload: String, expectSerial: String): LicenseData? {
        fun str(k: String) = Regex("\"$k\"\\s*:\\s*\"([^\"]*)\"").find(payload)?.groupValues?.get(1)
        fun num(k: String) = Regex("\"$k\"\\s*:\\s*(-?\\d+)").find(payload)?.groupValues?.get(1)?.toLongOrNull()
        val serial = str("serial") ?: return null
        if (serial != expectSerial) return null
        val plan = when (str("plan")) {
            "paid" -> Plan.PAID
            "trial" -> Plan.TRIAL
            "revoked" -> Plan.REVOKED
            "none" -> Plan.NONE
            else -> return null
        }
        return LicenseData(serial, plan, num("exp") ?: return null, num("now") ?: return null)
    }

    /**
     * الوقت الموثوق: ساعة الجهاز مصحّحة بفرق آخر اتصال ناجح (ريسيفرات كثيرة ساعتها غير مضبوطة)،
     * ولا يرجع للخلف أبدًا (حماية من إرجاع الساعة للتحايل).
     */
    fun trustedNow(clientNowMs: Long, offsetMs: Long, lastSeenMs: Long): Long = maxOf(clientNowMs + offsetMs, lastSeenMs)

    fun evaluate(lic: LicenseData?, trustedNowMs: Long): LicStatus {
        if (lic == null) return LicStatus.Unknown
        if (lic.plan == Plan.REVOKED) return LicStatus.Revoked
        if (lic.plan == Plan.NONE || trustedNowMs >= lic.expMs) return LicStatus.Expired
        if (trustedNowMs - lic.serverNowMs > GRACE_MS) return LicStatus.NeedsCheck
        val days = ((lic.expMs - trustedNowMs + DAY_MS - 1) / DAY_MS).toInt()
        return LicStatus.Active(lic.plan, lic.expMs, days)
    }
}
