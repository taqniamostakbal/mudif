package com.bolm.mudif.engine

import java.io.File
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Signed component index + driver auto-pick (clean-room design).
 *
 * What this layer is: a verifiable, testable description of which
 * component versions may be offered, on which channel, for which
 * device, and what happens when anything is wrong (keep the
 * installed version, never downgrade, never activate a revoked or
 * hash-mismatched artifact). It is built only from Mudif's own
 * manifest reality (ids, versions, licences, guest layout); no
 * code, schema or assets come from DroidDeck or any GPL project.
 *
 * What this layer is NOT, stated plainly: there is no production
 * signing key and no published index yet. [PRODUCTION_TRUSTED_KEYS]
 * is empty on purpose, so verification fails closed in production
 * builds until the owner generates a key offline, embeds only its
 * public half here, and publishes a signed index. Nothing in this
 * file fetches over the network, opens a localhost socket, or
 * ships anything: the caller hands in envelope bytes it obtained
 * through the normal HTTPS component route, and the updater only
 * ever drives [ComponentManager]'s existing verified installer.
 *
 * Envelope format (schema 1):
 * {
 *   "payload": {
 *     "schema": 1,
 *     "indexId": "mudif-components",
 *     "channel": "stable" | "nightly",
 *     "sequence": 42,                  // monotonic per channel
 *     "issuedAtEpochSec": 1798000000,
 *     "expiresAtEpochSec": 1800600000,
 *     "components": [{
 *       "id": "dxvk", "name": "DXVK", "version": "2.7.1",
 *       "versionCode": 20701,          // monotonic per component id
 *       "channel": "stable",           // optional, default = index channel
 *       "license": "Zlib", "arch": "...", "gpuRoute": "...",
 *       "sourceUrl": "https://...", "downloadUrl": "https://...",
 *       "sha256": "<64 lowercase hex>", "sizeBytes": 10310666,
 *       "archiveKind": "TAR_GZ" | "TAR_ZST",
 *       "requiredFiles": ["x64/d3d11.dll"],
 *       "minAndroidApi": 28            // optional
 *     }],
 *     "revoked": [{
 *       "id": "dxvk", "version": "3.2.1", "sha256": "<hex>",
 *       "reason": "why"                // version/sha256 optional:
 *     }],                              // neither = whole id revoked
 *     "driverRules": [{ ... see DriverRule ... }]
 *   },
 *   "signature": {
 *     "keyId": "mudif-index-2027",
 *     "alg": "ECDSA_P256_SHA256" | "ED25519",
 *     "value": "<base64 signature>"
 *   }
 * }
 *
 * The signature covers the canonical JSON encoding of "payload"
 * (object keys sorted, no whitespace, integers only, minimal
 * string escaping, UTF-8). ECDSA signatures are JCA/DER encoded;
 * Ed25519 signatures are the raw 64 bytes. Public keys are X.509
 * SubjectPublicKeyInfo, base64. ECDSA P-256 is the production
 * choice because it verifies on every supported Android version
 * (minSdk 28) and on the JVM; Ed25519 is accepted only where the
 * platform provider exists (Android 13+, JVM 15+) and is rejected,
 * never silently skipped, where it does not.
 */
object ComponentIndex {

    enum class Channel {
        STABLE, NIGHTLY;

        /** A stable user never sees nightly entries; nightly sees both. */
        fun canSee(entryChannel: Channel): Boolean =
            this == NIGHTLY || entryChannel == STABLE

        companion object {
            fun parse(raw: String): Channel? = when (raw.lowercase()) {
                "stable" -> STABLE
                "nightly" -> NIGHTLY
                else -> null
            }
        }
    }

    enum class SigAlg(val jcaSignature: String, val jcaKeyFactory: String) {
        ECDSA_P256_SHA256("SHA256withECDSA", "EC"),
        ED25519("Ed25519", "Ed25519");

        companion object {
            fun parse(raw: String): SigAlg? =
                values().firstOrNull { it.name == raw }
        }
    }

    /** One trusted index-signing key. Public half only, ever. */
    data class TrustedKey(
        val keyId: String,
        val alg: SigAlg,
        val publicKeyX509Base64: String
    ) {
        fun publicKey(): PublicKey {
            val der = Base64.getDecoder().decode(publicKeyX509Base64)
            return KeyFactory.getInstance(alg.jcaKeyFactory)
                .generatePublic(X509EncodedKeySpec(der))
        }
    }

    /**
     * Production trust root. EMPTY until the owner creates an
     * offline signing key and embeds its public half here. While
     * empty, every index is rejected as untrusted and the app
     * keeps the pinned manifest + installed versions (fallback).
     * Tests inject their own throwaway keys; that proves the
     * mechanism, not a production key.
     */
    val PRODUCTION_TRUSTED_KEYS: List<TrustedKey> = emptyList()

    /** Hosts an index entry may download from (mirrors the manager). */
    val DEFAULT_ALLOWED_HOSTS = setOf("github.com", "dl.winehq.org")

    class IndexRejected(val code: String, detail: String = "") :
        IllegalStateException(if (detail.isEmpty()) code else "$code: $detail")

    data class IndexComponent(
        val id: String,
        val name: String,
        val version: String,
        val versionCode: Long,
        val channel: Channel,
        val license: String,
        val arch: String,
        val gpuRoute: String,
        val sourceUrl: String,
        val downloadUrl: String,
        val sha256: String,
        val sizeBytes: Long,
        val archiveKind: EngineComponents.ArchiveKind,
        val requiredFiles: List<String>,
        val minAndroidApi: Int = 0
    ) {
        /** Bind to the existing installer entry shape, unchanged. */
        fun toEntry(): EngineComponents.Entry = EngineComponents.Entry(
            id = id, name = name, version = version, license = license,
            arch = arch, gpuRoute = gpuRoute,
            availability = EngineComponents.Availability.DOWNLOADABLE,
            sourceUrl = sourceUrl, downloadUrl = downloadUrl,
            sha256 = sha256, sizeBytes = sizeBytes,
            archiveKind = archiveKind, requiredFiles = requiredFiles
        )
    }

    data class Revocation(
        val id: String,
        val version: String?,
        val sha256: String?,
        val reason: String
    ) {
        fun matches(component: IndexComponent): Boolean =
            id == component.id &&
                (version == null || version == component.version) &&
                (sha256 == null || sha256.equals(component.sha256, true))
    }

    /**
     * Device facts a rule may match on. Null means "not probed":
     * a constraint on an unprobed fact fails the rule instead of
     * guessing, so selection falls through to a safer rule.
     * [vendorBlobVersion] is the vendor Vulkan blob/driver version
     * string when a probe can read it; today nothing in Mudif
     * reads it, so it stays null in production wiring.
     */
    data class DeviceFacts(
        val gpuVendor: String? = null,
        val gpuModel: String? = null,
        val soc: String? = null,
        val manufacturer: String? = null,
        val deviceModel: String? = null,
        val androidApi: Int = 0,
        val vulkanMajor: Int? = null,
        val vulkanMinor: Int? = null,
        val vendorBlobVersion: String? = null
    )

    data class RuleMatch(
        val gpuVendors: Set<String> = emptySet(),
        val gpuModelContains: List<String> = emptyList(),
        val socContains: List<String> = emptyList(),
        val manufacturerContains: List<String> = emptyList(),
        val deviceModelContains: List<String> = emptyList(),
        val minAndroidApi: Int? = null,
        val maxAndroidApi: Int? = null,
        val minVulkan: Pair<Int, Int>? = null,
        val maxVulkan: Pair<Int, Int>? = null,
        val blobVersionContains: List<String> = emptyList(),
        val blobVersionPrefixes: List<String> = emptyList(),
        /** Empty = applies to both channels. */
        val channels: Set<Channel> = emptySet()
    ) {
        /** More constraints = more specific; breaks priority ties. */
        val specificity: Int
            get() = gpuVendors.size + gpuModelContains.size +
                socContains.size + manufacturerContains.size +
                deviceModelContains.size + blobVersionContains.size +
                blobVersionPrefixes.size +
                listOf(minAndroidApi, maxAndroidApi, minVulkan, maxVulkan)
                    .count { it != null } + channels.size
    }

    /**
     * One auto-pick rule for a [slot] ("vulkan-driver", "dxvk", or
     * a component id). [pickComponentId] null means the system
     * driver. [fallbackComponentIds] may contain null = system.
     */
    data class DriverRule(
        val id: String,
        val slot: String,
        val priority: Int,
        val match: RuleMatch = RuleMatch(),
        val pickComponentId: String?,
        val pickVersion: String? = null,
        val fallbackComponentIds: List<String?> = emptyList(),
        val fallbackVersions: List<String> = emptyList(),
        val reasonAr: String = ""
    )

    data class VerifiedIndex(
        val indexId: String,
        val channel: Channel,
        val sequence: Long,
        val issuedAtEpochSec: Long,
        val expiresAtEpochSec: Long,
        val components: List<IndexComponent>,
        val revocations: List<Revocation>,
        val driverRules: List<DriverRule>,
        val keyId: String,
        /** SHA-256 of the canonical payload; pins sequence content. */
        val payloadDigestSha256: String
    ) {
        fun isRevoked(component: IndexComponent): Boolean =
            revocations.any { it.matches(component) }
    }

    sealed class Selection {
        data class Upgrade(val component: IndexComponent) : Selection()
        data class AlreadyInstalled(val version: String) : Selection()
        /** Keep what is installed; [reason] says why nothing moves. */
        data class FallbackInstalled(
            val installedVersion: String,
            val reason: String
        ) : Selection()

        data class NoCandidate(val reason: String) : Selection()
    }

    data class DriverPick(
        val slot: String,
        val ruleId: String,
        /** What the rule wants; null = system driver. */
        val preferredComponentId: String?,
        val preferredVersion: String?,
        /** What can actually run now; null = system driver. */
        val chosenComponentId: String?,
        val chosenVersion: String?,
        /** True when the preferred pick still needs installing. */
        val needsInstall: Boolean,
        val reasonAr: String
    )

    // ---------------------------------------------------------------
    // Verification
    // ---------------------------------------------------------------

    /**
     * Parse and verify an index envelope. Throws [IndexRejected]
     * with a stable machine-readable code on any failure; the
     * caller must then keep the installed version (fallback).
     * [lastAcceptedSequence]/[lastAcceptedDigest] implement index
     * anti-rollback: an older sequence, or the same sequence with
     * different content, is rejected even if correctly signed.
     */
    fun verify(
        envelopeJson: String,
        trustedKeys: List<TrustedKey>,
        nowEpochSec: Long,
        expectedChannel: Channel? = null,
        lastAcceptedSequence: Long = -1,
        lastAcceptedDigest: String? = null,
        clockSkewSec: Long = 300,
        allowedHosts: Set<String> = DEFAULT_ALLOWED_HOSTS
    ): VerifiedIndex {
        val root = Json.parse(envelopeJson) as? Json.Obj
            ?: throw IndexRejected("malformed-envelope", "root is not an object")
        val payload = root.fields["payload"] as? Json.Obj
            ?: throw IndexRejected("malformed-envelope", "missing payload object")
        val signature = root.fields["signature"] as? Json.Obj
            ?: throw IndexRejected("missing-signature")

        val keyId = signature.str("keyId")
            ?: throw IndexRejected("missing-signature", "keyId")
        val algRaw = signature.str("alg")
            ?: throw IndexRejected("missing-signature", "alg")
        val alg = SigAlg.parse(algRaw)
            ?: throw IndexRejected("unsupported-algorithm", algRaw)
        val signatureB64 = signature.str("value")
            ?: throw IndexRejected("missing-signature", "value")
        val trusted = trustedKeys.firstOrNull { it.keyId == keyId }
            ?: throw IndexRejected("untrusted-key", keyId)
        if (trusted.alg != alg) {
            throw IndexRejected(
                "unsupported-algorithm",
                "key $keyId is ${trusted.alg}, envelope claims $alg"
            )
        }
        val canonical = Json.canonical(payload).toByteArray(Charsets.UTF_8)
        val signatureBytes = try {
            Base64.getDecoder().decode(signatureB64)
        } catch (e: IllegalArgumentException) {
            throw IndexRejected("bad-signature", "not base64")
        }
        val verified = try {
            val verifier = Signature.getInstance(alg.jcaSignature)
            verifier.initVerify(trusted.publicKey())
            verifier.update(canonical)
            verifier.verify(signatureBytes)
        } catch (e: Exception) {
            // Unknown provider (e.g. Ed25519 before Android 13),
            // malformed key or malformed signature: fail closed.
            throw IndexRejected(
                "bad-signature",
                "${alg.name} verification unavailable or invalid: " +
                    (e.message ?: e.javaClass.simpleName)
            )
        }
        if (!verified) throw IndexRejected("bad-signature", keyId)

        // Signature is valid; now the payload must be well-formed.
        val schema = payload.long("schema")
            ?: throw IndexRejected("malformed-payload", "schema")
        if (schema != 1L) throw IndexRejected("unsupported-schema", "$schema")
        val indexId = payload.str("indexId")?.takeIf { it.isNotBlank() }
            ?: throw IndexRejected("malformed-payload", "indexId")
        val channel = payload.str("channel")?.let { Channel.parse(it) }
            ?: throw IndexRejected("malformed-payload", "channel")
        if (expectedChannel != null && channel != expectedChannel) {
            throw IndexRejected(
                "channel-mismatch", "index is $channel, expected $expectedChannel"
            )
        }
        val sequence = payload.long("sequence")?.takeIf { it >= 0 }
            ?: throw IndexRejected("malformed-payload", "sequence")
        val issued = payload.long("issuedAtEpochSec")
            ?: throw IndexRejected("malformed-payload", "issuedAtEpochSec")
        val expires = payload.long("expiresAtEpochSec")
            ?: throw IndexRejected("malformed-payload", "expiresAtEpochSec")
        if (expires <= issued) {
            throw IndexRejected("malformed-payload", "expiry before issue")
        }
        if (nowEpochSec > expires + clockSkewSec) {
            throw IndexRejected("expired-index", "expired at $expires")
        }
        if (issued > nowEpochSec + clockSkewSec) {
            throw IndexRejected("not-yet-valid", "issued at $issued")
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical)
            .joinToString("") { "%02x".format(it) }
        if (sequence < lastAcceptedSequence) {
            throw IndexRejected(
                "sequence-rollback",
                "sequence $sequence < accepted $lastAcceptedSequence"
            )
        }
        if (sequence == lastAcceptedSequence &&
            lastAcceptedDigest != null && digest != lastAcceptedDigest
        ) {
            throw IndexRejected(
                "sequence-conflict",
                "sequence $sequence already accepted with other content"
            )
        }

        val components = parseComponents(payload, channel, allowedHosts)
        val revocations = parseRevocations(payload)
        val rules = parseDriverRules(payload)
        return VerifiedIndex(
            indexId, channel, sequence, issued, expires,
            components, revocations, rules, keyId, digest
        )
    }

    private val SAFE_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")
    private val SHA256_RE = Regex("[0-9a-f]{64}")

    private fun requireSafeId(value: String, field: String) {
        if (!SAFE_ID.matches(value) || value.contains("..")) {
            throw IndexRejected("invalid-component", "$field '$value'")
        }
    }

    private fun parseComponents(
        payload: Json.Obj,
        indexChannel: Channel,
        allowedHosts: Set<String>
    ): List<IndexComponent> {
        val array = payload.fields["components"] as? Json.Arr
            ?: throw IndexRejected("malformed-payload", "components")
        val seen = mutableSetOf<String>()
        return array.items.map { item ->
            val obj = item as? Json.Obj
                ?: throw IndexRejected("invalid-component", "not an object")
            fun reqStr(field: String): String = obj.str(field)
                ?.takeIf { it.isNotBlank() }
                ?: throw IndexRejected("invalid-component", field)
            val id = reqStr("id").also { requireSafeId(it, "id") }
            val version = reqStr("version").also { requireSafeId(it, "version") }
            val channel = obj.str("channel")?.let {
                Channel.parse(it)
                    ?: throw IndexRejected("invalid-component", "channel '$it'")
            } ?: indexChannel
            if (!seen.add("$id|$version|$channel")) {
                throw IndexRejected(
                    "invalid-component", "duplicate $id $version $channel"
                )
            }
            val versionCode = obj.long("versionCode")?.takeIf { it > 0 }
                ?: throw IndexRejected("invalid-component", "versionCode")
            val sha = reqStr("sha256").lowercase()
            if (!SHA256_RE.matches(sha)) {
                throw IndexRejected("invalid-component", "sha256 for $id $version")
            }
            val size = obj.long("sizeBytes")?.takeIf { it > 0 }
                ?: throw IndexRejected("invalid-component", "sizeBytes")
            val downloadUrl = reqStr("downloadUrl")
            val parsedUrl = try {
                URL(downloadUrl)
            } catch (e: Exception) {
                throw IndexRejected("invalid-component", "downloadUrl")
            }
            if (parsedUrl.protocol != "https" || parsedUrl.userInfo != null ||
                parsedUrl.host !in allowedHosts
            ) {
                throw IndexRejected("untrusted-host", downloadUrl)
            }
            val archiveKind = when (obj.str("archiveKind")) {
                "TAR_GZ" -> EngineComponents.ArchiveKind.TAR_GZ
                "TAR_ZST" -> EngineComponents.ArchiveKind.TAR_ZST
                else -> throw IndexRejected("invalid-component", "archiveKind")
            }
            val required = (obj.fields["requiredFiles"] as? Json.Arr)
                ?.items?.map {
                    (it as? Json.Str)?.value
                        ?: throw IndexRejected(
                            "invalid-component", "requiredFiles entry"
                        )
                } ?: throw IndexRejected("invalid-component", "requiredFiles")
            if (required.isEmpty() || required.any {
                    it.isBlank() || it.startsWith("/") ||
                        it.split('/').any { part -> part == ".." }
                }
            ) {
                throw IndexRejected("invalid-component", "requiredFiles paths")
            }
            IndexComponent(
                id = id,
                name = obj.str("name")?.takeIf { it.isNotBlank() } ?: id,
                version = version,
                versionCode = versionCode,
                channel = channel,
                license = reqStr("license"),
                arch = obj.str("arch") ?: "",
                gpuRoute = obj.str("gpuRoute") ?: "",
                sourceUrl = reqStr("sourceUrl"),
                downloadUrl = downloadUrl,
                sha256 = sha,
                sizeBytes = size,
                archiveKind = archiveKind,
                requiredFiles = required,
                minAndroidApi = (obj.long("minAndroidApi") ?: 0).toInt()
            )
        }
    }

    private fun parseRevocations(payload: Json.Obj): List<Revocation> {
        val array = payload.fields["revoked"] as? Json.Arr ?: return emptyList()
        return array.items.map { item ->
            val obj = item as? Json.Obj
                ?: throw IndexRejected("invalid-revocation", "not an object")
            val id = obj.str("id")?.takeIf { it.isNotBlank() }
                ?: throw IndexRejected("invalid-revocation", "id")
            requireSafeId(id, "revoked.id")
            val sha = obj.str("sha256")?.lowercase()
            if (sha != null && !SHA256_RE.matches(sha)) {
                throw IndexRejected("invalid-revocation", "sha256")
            }
            Revocation(
                id = id,
                version = obj.str("version"),
                sha256 = sha,
                reason = obj.str("reason") ?: ""
            )
        }
    }

    private fun parseDriverRules(payload: Json.Obj): List<DriverRule> {
        val array = payload.fields["driverRules"] as? Json.Arr
            ?: return emptyList()
        return array.items.map { item ->
            val obj = item as? Json.Obj
                ?: throw IndexRejected("invalid-driver-rule", "not an object")
            val id = obj.str("id")?.takeIf { it.isNotBlank() }
                ?: throw IndexRejected("invalid-driver-rule", "id")
            val slot = obj.str("slot")?.takeIf { it.isNotBlank() }
                ?: throw IndexRejected("invalid-driver-rule", "slot")
            val matchObj = obj.fields["match"] as? Json.Obj
            fun strList(field: String): List<String> =
                (matchObj?.fields?.get(field) as? Json.Arr)?.items
                    ?.mapNotNull { (it as? Json.Str)?.value } ?: emptyList()
            fun vulkan(field: String): Pair<Int, Int>? {
                val text = matchObj?.str(field) ?: return null
                val parts = text.split('.')
                val major = parts.getOrNull(0)?.toIntOrNull()
                val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
                return if (major != null) major to minor else null
            }
            val channels = strList("channels")
                .mapNotNull { Channel.parse(it) }.toSet()
            val fallbacks = (obj.fields["fallbackComponentIds"] as? Json.Arr)
                ?.items?.map {
                    when (it) {
                        is Json.Str -> it.value
                        Json.Null -> null
                        else -> throw IndexRejected(
                            "invalid-driver-rule", "fallbackComponentIds"
                        )
                    }
                } ?: emptyList()
            DriverRule(
                id = id,
                slot = slot,
                priority = (obj.long("priority") ?: 0).toInt(),
                match = RuleMatch(
                    gpuVendors = strList("gpuVendors")
                        .map { normalizeVendor(it) }.toSet(),
                    gpuModelContains = strList("gpuModelContains"),
                    socContains = strList("socContains"),
                    manufacturerContains = strList("manufacturerContains"),
                    deviceModelContains = strList("deviceModelContains"),
                    minAndroidApi = matchObj?.long("minAndroidApi")?.toInt(),
                    maxAndroidApi = matchObj?.long("maxAndroidApi")?.toInt(),
                    minVulkan = vulkan("minVulkan"),
                    maxVulkan = vulkan("maxVulkan"),
                    blobVersionContains = strList("blobVersionContains"),
                    blobVersionPrefixes = strList("blobVersionPrefixes"),
                    channels = channels
                ),
                pickComponentId = when (val pick = obj.fields["pickComponentId"]) {
                    is Json.Str -> pick.value
                    else -> null
                },
                pickVersion = obj.str("pickVersion"),
                fallbackComponentIds = fallbacks,
                fallbackVersions = (obj.fields["fallbackVersions"] as? Json.Arr)
                    ?.items?.mapNotNull { (it as? Json.Str)?.value }
                    ?: emptyList(),
                reasonAr = obj.str("reasonAr") ?: ""
            )
        }
    }

    // ---------------------------------------------------------------
    // Selection: upgrade only, revoked never, installed is fallback
    // ---------------------------------------------------------------

    /**
     * Cross-check an index entry against the pinned in-app
     * manifest. If Mudif already pins this exact id+version, the
     * index must agree on hash, size and URL; disagreement means
     * the index is trying to substitute bytes under a known
     * version name and the entry is poisoned. New versions not in
     * the manifest are the index's whole purpose and pass here;
     * their bytes are still hash-verified at install time.
     */
    fun pinnedMismatch(component: IndexComponent): String? {
        val pinned = EngineComponents.manifest.firstOrNull {
            it.id == component.id && it.version == component.version
        } ?: return null
        if (pinned.availability !=
            EngineComponents.Availability.DOWNLOADABLE
        ) {
            return "pinned-not-downloadable:${component.id} ${component.version}"
        }
        if (!component.sha256.equals(pinned.sha256, true) ||
            component.sizeBytes != pinned.sizeBytes ||
            component.downloadUrl != pinned.downloadUrl
        ) {
            return "hash-mismatch-pinned:${component.id} ${component.version}"
        }
        return null
    }

    /**
     * Pick what may happen for [id] given the installed state.
     * Downgrades and sidegrades (same versionCode, other version)
     * are refused; revoked, wrong-channel, too-new-Android and
     * pinned-mismatched candidates are skipped with the reason
     * recorded. Every refusal falls back to the installed version
     * when one exists: an index problem must never break a
     * working install.
     */
    fun select(
        index: VerifiedIndex,
        id: String,
        userChannel: Channel,
        installedVersion: String?,
        installedVersionCode: Long?,
        androidApi: Int
    ): Selection {
        val reasons = mutableListOf<String>()
        val candidates = index.components
            .filter { it.id == id }
            .filter { component ->
                when {
                    !userChannel.canSee(component.channel) -> {
                        reasons += "channel:${component.version} is " +
                            "${component.channel}"
                        false
                    }
                    component.minAndroidApi > androidApi -> {
                        reasons += "min-android-api:${component.version} " +
                            "needs ${component.minAndroidApi}"
                        false
                    }
                    index.isRevoked(component) -> {
                        reasons += "revoked:${component.version}"
                        false
                    }
                    pinnedMismatch(component) != null -> {
                        reasons += pinnedMismatch(component)!!
                        false
                    }
                    else -> true
                }
            }
            .sortedWith(
                compareByDescending<IndexComponent> { it.versionCode }
                    .thenBy { it.channel.ordinal }
                    .thenByDescending { it.version }
            )
        val best = candidates.firstOrNull()
        if (best == null) {
            val reason = if (reasons.isEmpty()) {
                "no-candidate:$id"
            } else {
                reasons.joinToString(";")
            }
            return if (installedVersion != null) {
                Selection.FallbackInstalled(installedVersion, reason)
            } else {
                Selection.NoCandidate(reason)
            }
        }
        if (installedVersion == null) return Selection.Upgrade(best)
        if (best.version == installedVersion) {
            return Selection.AlreadyInstalled(installedVersion)
        }
        val downgrade = when {
            installedVersionCode != null ->
                best.versionCode <= installedVersionCode
            else -> compareVersions(best.version, installedVersion) <= 0
        }
        return if (downgrade) {
            Selection.FallbackInstalled(
                installedVersion,
                "downgrade-refused:${best.version} is not newer " +
                    "than installed $installedVersion"
            )
        } else {
            Selection.Upgrade(best)
        }
    }

    /** Numeric dotted-version compare: 2.7.1 < 3.2.1, 2612.1 > 0.4.4. */
    fun compareVersions(a: String, b: String): Int {
        val left = a.split('.')
        val right = b.split('.')
        for (i in 0 until maxOf(left.size, right.size)) {
            val l = left.getOrElse(i) { "0" }
            val r = right.getOrElse(i) { "0" }
            val ln = l.takeWhile { it.isDigit() }.toLongOrNull()
            val rn = r.takeWhile { it.isDigit() }.toLongOrNull()
            val cmp = if (ln != null && rn != null) {
                ln.compareTo(rn)
            } else {
                l.compareTo(r)
            }
            if (cmp != 0) return cmp
            val suffixCmp = l.dropWhile { it.isDigit() }
                .compareTo(r.dropWhile { it.isDigit() })
            if (suffixCmp != 0) return suffixCmp
        }
        return 0
    }

    // ---------------------------------------------------------------
    // Driver auto-pick
    // ---------------------------------------------------------------

    fun normalizeVendor(raw: String): String =
        when (raw.trim().lowercase()) {
            "qualcomm", "adreno" -> "adreno"
            "arm", "mali" -> "mali"
            "imagination", "powervr", "img" -> "powervr"
            "samsung", "xclipse" -> "xclipse"
            else -> raw.trim().lowercase()
        }

    fun ruleMatches(
        rule: DriverRule,
        facts: DeviceFacts,
        userChannel: Channel
    ): Boolean {
        val match = rule.match
        if (match.channels.isNotEmpty() && userChannel !in match.channels) {
            return false
        }
        if (match.gpuVendors.isNotEmpty()) {
            val vendor = facts.gpuVendor?.let { normalizeVendor(it) }
                ?: return false
            if (vendor !in match.gpuVendors) return false
        }
        fun containsAny(fact: String?, needles: List<String>): Boolean {
            if (needles.isEmpty()) return true
            val haystack = fact?.lowercase() ?: return false
            return needles.any { it.lowercase() in haystack }
        }
        if (!containsAny(facts.gpuModel, match.gpuModelContains)) return false
        if (!containsAny(facts.soc, match.socContains)) return false
        if (!containsAny(facts.manufacturer, match.manufacturerContains)) {
            return false
        }
        if (!containsAny(facts.deviceModel, match.deviceModelContains)) {
            return false
        }
        if (match.minAndroidApi != null &&
            facts.androidApi < match.minAndroidApi
        ) {
            return false
        }
        if (match.maxAndroidApi != null &&
            facts.androidApi > match.maxAndroidApi
        ) {
            return false
        }
        fun vulkanCompare(target: Pair<Int, Int>): Int? {
            val major = facts.vulkanMajor ?: return null
            val minor = facts.vulkanMinor ?: return null
            return if (major != target.first) {
                major.compareTo(target.first)
            } else {
                minor.compareTo(target.second)
            }
        }
        if (match.minVulkan != null) {
            val cmp = vulkanCompare(match.minVulkan) ?: return false
            if (cmp < 0) return false
        }
        if (match.maxVulkan != null) {
            val cmp = vulkanCompare(match.maxVulkan) ?: return false
            if (cmp > 0) return false
        }
        if (!containsAny(facts.vendorBlobVersion, match.blobVersionContains)) {
            return false
        }
        if (match.blobVersionPrefixes.isNotEmpty()) {
            val blob = facts.vendorBlobVersion ?: return false
            if (match.blobVersionPrefixes.none { blob.startsWith(it) }) {
                return false
            }
        }
        return true
    }

    /**
     * Auto-pick one slot. Rules are tried by priority, then
     * specificity, then id for determinism. The preferred pick is
     * reported even when not installed yet ([DriverPick.needsInstall]);
     * the chosen pick is the first of preferred + fallbacks that
     * can run now (installed, offered by the index, or the system
     * driver), so the UI can say "wants Turnip, running system
     * until installed" instead of pretending.
     */
    fun pickDriver(
        rules: List<DriverRule>,
        slot: String,
        facts: DeviceFacts,
        userChannel: Channel,
        installedIds: Set<String>,
        offeredIds: Set<String> = emptySet()
    ): DriverPick {
        val rule = rules
            .filter { it.slot == slot && ruleMatches(it, facts, userChannel) }
            .sortedWith(
                compareByDescending<DriverRule> { it.priority }
                    .thenByDescending { it.match.specificity }
                    .thenBy { it.id }
            )
            .firstOrNull()
            ?: return DriverPick(
                slot = slot, ruleId = "no-rule",
                preferredComponentId = null, preferredVersion = null,
                chosenComponentId = null, chosenVersion = null,
                needsInstall = false,
                reasonAr = "لا توجد قاعدة مطابقة، درايفر النظام هو الآمن."
            )
        fun available(componentId: String?): Boolean =
            componentId == null || componentId in installedIds ||
                componentId in offeredIds
        val chain = listOf(rule.pickComponentId) + rule.fallbackComponentIds
        val chosen = chain.firstOrNull { available(it) }
        val needsInstall = rule.pickComponentId != null &&
            rule.pickComponentId !in installedIds
        return DriverPick(
            slot = slot,
            ruleId = rule.id,
            preferredComponentId = rule.pickComponentId,
            preferredVersion = rule.pickVersion,
            chosenComponentId = chosen,
            chosenVersion = if (chosen == rule.pickComponentId) {
                rule.pickVersion
            } else {
                rule.fallbackVersions.firstOrNull()
            },
            needsInstall = needsInstall,
            reasonAr = rule.reasonAr
        )
    }

    /**
     * Built-in rules from Mudif's own manifest reality, used until
     * a signed index supplies its own. Adreno gets Turnip; Mali
     * gets the vendor driver on stable (PanVK on Mali-G57 is
     * experimental per the manifest note) and PanVK only as a
     * nightly opt-in; unknown GPUs stay on the system driver.
     * DXVK is capped at 2.7.1 on Adreno 6xx because Turnip there
     * lacks storageBuffer8BitAccess for DXVK 3.x, and 3.2.1 is
     * only preferred when Vulkan 1.4 is actually reported.
     * No vendor blob versions are invented here: blob matching is
     * supported by the schema for signed rules once a real probe
     * can read the blob version.
     */
    fun defaultDriverRules(): List<DriverRule> = listOf(
        DriverRule(
            id = "adreno-turnip", slot = "vulkan-driver", priority = 100,
            match = RuleMatch(gpuVendors = setOf("adreno")),
            pickComponentId = "turnip",
            fallbackComponentIds = listOf(null),
            reasonAr = "Adreno: Turnip هو المسار المفتوح، والنظام هو الاحتياط."
        ),
        DriverRule(
            id = "mali-panvk-nightly", slot = "vulkan-driver", priority = 110,
            match = RuleMatch(
                gpuVendors = setOf("mali"),
                channels = setOf(Channel.NIGHTLY)
            ),
            pickComponentId = "panvk",
            fallbackComponentIds = listOf("mali-vendor", null),
            reasonAr = "Mali في nightly: PanVK تجريبي، ودرايفر النظام هو الاحتياط."
        ),
        DriverRule(
            id = "mali-vendor-stable", slot = "vulkan-driver", priority = 100,
            match = RuleMatch(gpuVendors = setOf("mali")),
            pickComponentId = "mali-vendor",
            fallbackComponentIds = listOf(null),
            reasonAr = "Mali: درايفر النظام أولا، PanVK تجريبي على Mali-G57."
        ),
        DriverRule(
            id = "unknown-system", slot = "vulkan-driver", priority = 0,
            pickComponentId = null,
            reasonAr = "GPU غير معروف: درايفر النظام هو الآمن."
        ),
        DriverRule(
            id = "dxvk-adreno6-cap", slot = "dxvk", priority = 100,
            match = RuleMatch(
                gpuVendors = setOf("adreno"),
                gpuModelContains = listOf("adreno 6", "adreno(tm) 6")
            ),
            pickComponentId = "dxvk", pickVersion = "2.7.1",
            fallbackVersions = listOf("2.7.1"),
            reasonAr = "Adreno 6xx مع Turnip: DXVK 2.7.1، لأن 3.x يحتاج " +
                "storageBuffer8BitAccess غير المتوفرة هنا."
        ),
        DriverRule(
            id = "dxvk-vulkan14", slot = "dxvk", priority = 90,
            match = RuleMatch(minVulkan = 1 to 4),
            pickComponentId = "dxvk", pickVersion = "3.2.1",
            fallbackVersions = listOf("2.7.1"),
            reasonAr = "Vulkan 1.4 مبلغ عنه: DXVK 3.2.1 ممكن، و2.7.1 احتياط."
        ),
        DriverRule(
            id = "dxvk-safe-default", slot = "dxvk", priority = 0,
            pickComponentId = "dxvk", pickVersion = "2.7.1",
            fallbackVersions = listOf("2.7.1"),
            reasonAr = "DXVK 2.7.1 هي النسخة الآمنة حتى يثبت Vulkan 1.4."
        )
    )
}

/**
 * Minimal strict JSON for the index envelope. Android's org.json
 * is a stub in JVM unit tests and its output ordering is not a
 * signing format, so the index layer carries its own parser:
 * objects, arrays, strings, integers, booleans, null. Duplicate
 * keys, trailing garbage, floats and unescaped control characters
 * are rejected. [canonical] is the exact byte form signatures
 * cover; signers must produce it with the same rules (sorted
 * keys, no whitespace, minimal escapes).
 */
internal sealed class Json {
    data class Obj(val fields: Map<String, Json>) : Json() {
        fun str(field: String): String? = (fields[field] as? Str)?.value
        fun long(field: String): Long? = (fields[field] as? Num)?.value
    }

    data class Arr(val items: List<Json>) : Json()
    data class Str(val value: String) : Json()
    data class Num(val value: Long) : Json()
    data class Bool(val value: Boolean) : Json()
    object Null : Json()

    companion object {
        fun parse(text: String): Json {
            val parser = Parser(text)
            val value = parser.value()
            parser.skipWhitespace()
            if (!parser.atEnd()) {
                throw ComponentIndex.IndexRejected(
                    "malformed-json", "trailing content"
                )
            }
            return value
        }

        fun canonical(value: Json): String {
            val out = StringBuilder()
            writeCanonical(value, out)
            return out.toString()
        }

        private fun writeCanonical(value: Json, out: StringBuilder) {
            when (value) {
                is Obj -> {
                    out.append('{')
                    value.fields.keys.sorted().forEachIndexed { i, key ->
                        if (i > 0) out.append(',')
                        writeString(key, out)
                        out.append(':')
                        writeCanonical(value.fields.getValue(key), out)
                    }
                    out.append('}')
                }
                is Arr -> {
                    out.append('[')
                    value.items.forEachIndexed { i, item ->
                        if (i > 0) out.append(',')
                        writeCanonical(item, out)
                    }
                    out.append(']')
                }
                is Str -> writeString(value.value, out)
                is Num -> out.append(value.value)
                is Bool -> out.append(if (value.value) "true" else "false")
                Null -> out.append("null")
            }
        }

        private fun writeString(text: String, out: StringBuilder) {
            out.append('"')
            for (c in text) {
                when {
                    c == '"' -> out.append("\\\"")
                    c == '\\' -> out.append("\\\\")
                    c < ' ' -> out.append("\\u%04x".format(c.code))
                    else -> out.append(c)
                }
            }
            out.append('"')
        }
    }

    private class Parser(private val text: String) {
        private var pos = 0

        fun atEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && text[pos] in " \t\n\r") pos++
        }

        private fun fail(detail: String): Nothing =
            throw ComponentIndex.IndexRejected(
                "malformed-json", "$detail at $pos"
            )

        private fun peek(): Char {
            skipWhitespace()
            if (atEnd()) fail("unexpected end")
            return text[pos]
        }

        fun value(): Json = when (peek()) {
            '{' -> obj()
            '[' -> arr()
            '"' -> Str(string())
            't' -> literal("true", Bool(true))
            'f' -> literal("false", Bool(false))
            'n' -> literal("null", Null)
            else -> number()
        }

        private fun literal(word: String, value: Json): Json {
            if (!text.startsWith(word, pos)) fail("bad literal")
            pos += word.length
            return value
        }

        private fun obj(): Obj {
            pos++ // {
            val fields = LinkedHashMap<String, Json>()
            if (peek() == '}') {
                pos++
                return Obj(fields)
            }
            while (true) {
                if (peek() != '"') fail("object key must be a string")
                val key = string()
                if (fields.containsKey(key)) fail("duplicate key '$key'")
                if (peek() != ':') fail("expected ':'")
                pos++
                fields[key] = value()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return Obj(fields)
                    }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun arr(): Arr {
            pos++ // [
            val items = mutableListOf<Json>()
            if (peek() == ']') {
                pos++
                return Arr(items)
            }
            while (true) {
                items += value()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return Arr(items)
                    }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun string(): String {
            pos++ // opening quote
            val out = StringBuilder()
            while (true) {
                if (atEnd()) fail("unterminated string")
                val c = text[pos++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        if (atEnd()) fail("unterminated escape")
                        when (val esc = text[pos++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> out.append(unicodeEscape())
                            else -> fail("bad escape '\\$esc'")
                        }
                    }
                    c < ' ' -> fail("unescaped control character")
                    else -> out.append(c)
                }
            }
        }

        private fun unicodeEscape(): String {
            fun hex4(): Int {
                if (pos + 4 > text.length) fail("short \\u escape")
                val digits = text.substring(pos, pos + 4)
                pos += 4
                return digits.toIntOrNull(16) ?: fail("bad \\u escape")
            }
            val first = hex4()
            if (first in 0xD800..0xDBFF) {
                if (pos + 2 <= text.length &&
                    text[pos] == '\\' && text[pos + 1] == 'u'
                ) {
                    pos += 2
                    val second = hex4()
                    if (second in 0xDC00..0xDFFF) {
                        return String(Character.toChars(
                            Character.toCodePoint(
                                first.toChar(), second.toChar()
                            )
                        ))
                    }
                    fail("bad surrogate pair")
                }
                fail("lone high surrogate")
            }
            if (first in 0xDC00..0xDFFF) fail("lone low surrogate")
            return first.toChar().toString()
        }

        private fun number(): Num {
            val start = pos
            if (pos < text.length && text[pos] == '-') pos++
            if (pos >= text.length || !text[pos].isDigit()) {
                fail("bad value")
            }
            if (text[pos] == '0') {
                pos++
            } else {
                while (pos < text.length && text[pos].isDigit()) pos++
            }
            if (pos < text.length && text[pos] in ".eE") {
                fail("non-integer numbers are not in the index schema")
            }
            val raw = text.substring(start, pos)
            return Num(raw.toLongOrNull() ?: fail("integer out of range"))
        }
    }
}

/**
 * Drives one component update from a signed index envelope into
 * [ComponentManager]'s A/B slots. Every failure mode ends in a
 * named [Outcome] with the previously installed version still
 * active; this class never throws for index, selection, download
 * or probe problems, and never uninstalls anything.
 *
 * Accepted index sequences are persisted per channel in
 * [stateFile] (when given) so index anti-rollback survives
 * restarts. The state advances only after a fully verified
 * index, never on a rejected one.
 */
class SignedComponentUpdater(
    private val manager: ComponentManager,
    private val trustedKeys: List<ComponentIndex.TrustedKey> =
        ComponentIndex.PRODUCTION_TRUSTED_KEYS,
    private val stateFile: File? = null,
    private val probe: (EngineComponents.Entry, File) ->
        ComponentManager.ProbeResult = { entry, dir ->
        manager.defaultProbe(entry, dir)
    }
) {
    enum class Kind {
        INSTALLED_AND_ACTIVATED,
        ALREADY_INSTALLED,
        FALLBACK_INSTALLED,
        NO_CANDIDATE,
        REJECTED_INDEX,
        PROBE_FAILED_ROLLED_BACK,
        INSTALL_FAILED_FALLBACK
    }

    data class Outcome(
        val kind: Kind,
        val detail: String,
        val activeVersion: String?
    )

    fun update(
        envelopeJson: String,
        componentId: String,
        userChannel: ComponentIndex.Channel,
        androidApi: Int,
        nowEpochSec: Long,
        onProgress: (Long) -> Unit = {}
    ): Outcome {
        val activeBefore = manager.status(componentId).activeVersion
        val (lastSequence, lastDigest) = readState(userChannel)
        val index = try {
            ComponentIndex.verify(
                envelopeJson, trustedKeys, nowEpochSec,
                expectedChannel = userChannel,
                lastAcceptedSequence = lastSequence,
                lastAcceptedDigest = lastDigest
            )
        } catch (e: ComponentIndex.IndexRejected) {
            return Outcome(
                if (activeBefore != null) {
                    Kind.FALLBACK_INSTALLED
                } else {
                    Kind.REJECTED_INDEX
                },
                e.message ?: e.code,
                activeBefore
            )
        }
        writeState(userChannel, index.sequence, index.payloadDigestSha256)

        return when (val selection = ComponentIndex.select(
            index, componentId, userChannel,
            installedVersion = activeBefore,
            installedVersionCode = manager.installedVersionCode(componentId),
            androidApi = androidApi
        )) {
            is ComponentIndex.Selection.AlreadyInstalled -> Outcome(
                Kind.ALREADY_INSTALLED,
                "$componentId ${selection.version} already active",
                activeBefore
            )
            is ComponentIndex.Selection.FallbackInstalled -> Outcome(
                Kind.FALLBACK_INSTALLED, selection.reason, activeBefore
            )
            is ComponentIndex.Selection.NoCandidate -> Outcome(
                Kind.NO_CANDIDATE, selection.reason, activeBefore
            )
            is ComponentIndex.Selection.Upgrade -> {
                val component = selection.component
                try {
                    val result = manager.installToInactiveSlot(
                        component.toEntry(),
                        versionCode = component.versionCode,
                        probe = probe,
                        onProgress = onProgress
                    )
                    if (result.activated) {
                        Outcome(
                            Kind.INSTALLED_AND_ACTIVATED,
                            "$componentId ${component.version} active " +
                                "in slot ${result.slot} " +
                                "(probe: ${result.probeDetail})",
                            manager.status(componentId).activeVersion
                        )
                    } else {
                        Outcome(
                            Kind.PROBE_FAILED_ROLLED_BACK,
                            result.probeDetail,
                            manager.status(componentId).activeVersion
                        )
                    }
                } catch (e: Exception) {
                    // Download/hash/extract failure: the manager
                    // leaves the previous active version untouched.
                    Outcome(
                        if (activeBefore != null) {
                            Kind.INSTALL_FAILED_FALLBACK
                        } else {
                            Kind.NO_CANDIDATE
                        },
                        e.message ?: e.javaClass.simpleName,
                        manager.status(componentId).activeVersion
                    )
                }
            }
        }
    }

    private fun readState(
        channel: ComponentIndex.Channel
    ): Pair<Long, String?> {
        val file = stateFile ?: return -1L to null
        if (!file.isFile) return -1L to null
        val prefix = channel.name.lowercase() + "="
        val line = try {
            file.readLines().firstOrNull { it.startsWith(prefix) }
        } catch (e: Exception) {
            null
        } ?: return -1L to null
        val parts = line.removePrefix(prefix).split(":", limit = 2)
        val sequence = parts.getOrNull(0)?.toLongOrNull() ?: return -1L to null
        return sequence to parts.getOrNull(1)?.takeIf { it.isNotBlank() }
    }

    private fun writeState(
        channel: ComponentIndex.Channel,
        sequence: Long,
        digest: String
    ) {
        val file = stateFile ?: return
        try {
            file.parentFile?.mkdirs()
            val prefix = channel.name.lowercase() + "="
            val kept = if (file.isFile) {
                file.readLines().filter { !it.startsWith(prefix) }
            } else {
                emptyList()
            }
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(
                (kept + "$prefix$sequence:$digest").joinToString("\n") + "\n"
            )
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        } catch (e: Exception) {
            // State persistence is anti-rollback hardening; failing
            // to write it must not break the update itself. The
            // next run simply re-checks against the older state.
        }
    }
}
