package com.bolm.mudif.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.GZIPOutputStream

/**
 * Signed index + driver auto-pick + A/B rollback tests.
 * Keys here are throwaway test keys generated in-process; they
 * prove the mechanism only. Production has no key and no
 * published index yet, and one test pins that fact.
 */
class SignedComponentIndexTest {
    @get:Rule val tmp = TemporaryFolder()

    private val now = 1_800_000_000L

    private fun ecKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

    private fun trusted(
        pair: KeyPair,
        alg: ComponentIndex.SigAlg =
            ComponentIndex.SigAlg.ECDSA_P256_SHA256,
        keyId: String = "test-key-1"
    ) = ComponentIndex.TrustedKey(
        keyId, alg,
        Base64.getEncoder().encodeToString(pair.public.encoded)
    )

    /** Component JSON with keys already in canonical (sorted) order. */
    private fun componentJson(
        id: String = "dxvk",
        version: String = "9.9",
        versionCode: Long = 90900,
        channel: String = "stable",
        sha256: String = "a".repeat(64),
        sizeBytes: Long = 1234,
        downloadUrl: String =
            "https://github.com/taqniamostakbal/mudif/releases/download/x/$id-$version.tar.gz",
        minAndroidApi: Int? = null
    ): String {
        val fields = mutableListOf(
            "\"archiveKind\":\"TAR_GZ\"",
            "\"channel\":\"$channel\"",
            "\"downloadUrl\":\"$downloadUrl\"",
            "\"id\":\"$id\"",
            "\"license\":\"Zlib\""
        )
        if (minAndroidApi != null) {
            fields += "\"minAndroidApi\":$minAndroidApi"
        }
        fields += listOf(
            "\"name\":\"$id\"",
            "\"requiredFiles\":[\"x64/d3d11.dll\"]",
            "\"sha256\":\"$sha256\"",
            "\"sizeBytes\":$sizeBytes",
            "\"sourceUrl\":\"https://github.com/example/$id\"",
            "\"version\":\"$version\"",
            "\"versionCode\":$versionCode"
        )
        return fields.joinToString(",", "{", "}")
    }

    /** Payload JSON in canonical order; sign exactly this string. */
    private fun payloadJson(
        channel: String = "stable",
        sequence: Long = 7,
        issued: Long = now - 3600,
        expires: Long = now + 86400,
        components: List<String> = listOf(componentJson()),
        revoked: List<String> = emptyList(),
        driverRules: List<String> = emptyList()
    ): String = "{" +
        "\"channel\":\"$channel\"," +
        "\"components\":[${components.joinToString(",")}]," +
        "\"driverRules\":[${driverRules.joinToString(",")}]," +
        "\"expiresAtEpochSec\":$expires," +
        "\"indexId\":\"mudif-components-test\"," +
        "\"issuedAtEpochSec\":$issued," +
        "\"revoked\":[${revoked.joinToString(",")}]," +
        "\"schema\":1," +
        "\"sequence\":$sequence" +
        "}"

    private fun envelope(
        payload: String,
        pair: KeyPair,
        alg: ComponentIndex.SigAlg =
            ComponentIndex.SigAlg.ECDSA_P256_SHA256,
        keyId: String = "test-key-1",
        payloadInEnvelope: String = payload
    ): String {
        val signer = Signature.getInstance(alg.jcaSignature)
        signer.initSign(pair.private)
        signer.update(payload.toByteArray(Charsets.UTF_8))
        val value = Base64.getEncoder().encodeToString(signer.sign())
        return "{\"payload\":$payloadInEnvelope,\"signature\":{" +
            "\"alg\":\"${alg.name}\",\"keyId\":\"$keyId\"," +
            "\"value\":\"$value\"}}"
    }

    private fun expectRejected(code: String, block: () -> Unit) {
        try {
            block()
            fail("expected IndexRejected $code")
        } catch (e: ComponentIndex.IndexRejected) {
            assertEquals(code, e.code)
        }
    }

    @Test fun `valid ecdsa index verifies even with shuffled keys`() {
        val pair = ecKeyPair()
        val payload = payloadJson()
        // Same payload, keys in another order inside the envelope:
        // canonicalization must make the signature still verify.
        val shuffled = payload
            .replaceFirst("\"channel\":\"stable\",", "")
            .replaceFirst("{", "{\"channel\":\"stable\",")
            .replace("\"schema\":1,", "")
            .replaceFirst("{", "{\"schema\":1,")
        val index = ComponentIndex.verify(
            envelope(payload, pair, payloadInEnvelope = shuffled),
            listOf(trusted(pair)), now,
            expectedChannel = ComponentIndex.Channel.STABLE
        )
        assertEquals(7L, index.sequence)
        assertEquals("dxvk", index.components.single().id)
        assertEquals(90900L, index.components.single().versionCode)
        assertEquals("test-key-1", index.keyId)
    }

    @Test fun `tampered payload and wrong key are rejected`() {
        val pair = ecKeyPair()
        val other = ecKeyPair()
        val payload = payloadJson()
        val tampered = payload.replace("\"9.9\"", "\"9.8\"")
        expectRejected("bad-signature") {
            ComponentIndex.verify(
                envelope(payload, pair, payloadInEnvelope = tampered),
                listOf(trusted(pair)), now
            )
        }
        expectRejected("untrusted-key") {
            ComponentIndex.verify(
                envelope(payload, pair, keyId = "unknown-key"),
                listOf(trusted(pair)), now
            )
        }
        // Signed by a different key under the trusted key id.
        expectRejected("bad-signature") {
            ComponentIndex.verify(
                envelope(payload, other),
                listOf(trusted(pair)), now
            )
        }
    }

    @Test fun `production trust root is empty and fails closed`() {
        assertTrue(ComponentIndex.PRODUCTION_TRUSTED_KEYS.isEmpty())
        val pair = ecKeyPair()
        expectRejected("untrusted-key") {
            ComponentIndex.verify(
                envelope(payloadJson(), pair),
                ComponentIndex.PRODUCTION_TRUSTED_KEYS, now
            )
        }
    }

    @Test fun `ed25519 index verifies where provider exists`() {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val alg = ComponentIndex.SigAlg.ED25519
        val index = ComponentIndex.verify(
            envelope(payloadJson(), pair, alg = alg),
            listOf(trusted(pair, alg)), now
        )
        assertEquals(1, index.components.size)
    }

    @Test fun `expired future channel and sequence rules reject`() {
        val pair = ecKeyPair()
        val keys = listOf(trusted(pair))
        expectRejected("expired-index") {
            ComponentIndex.verify(
                envelope(
                    payloadJson(issued = now - 90000, expires = now - 3600),
                    pair
                ), keys, now
            )
        }
        expectRejected("not-yet-valid") {
            ComponentIndex.verify(
                envelope(
                    payloadJson(issued = now + 86400, expires = now + 90000),
                    pair
                ), keys, now
            )
        }
        expectRejected("channel-mismatch") {
            ComponentIndex.verify(
                envelope(payloadJson(channel = "nightly"), pair), keys, now,
                expectedChannel = ComponentIndex.Channel.STABLE
            )
        }
        expectRejected("sequence-rollback") {
            ComponentIndex.verify(
                envelope(payloadJson(sequence = 6), pair), keys, now,
                lastAcceptedSequence = 7
            )
        }
        val accepted = ComponentIndex.verify(
            envelope(payloadJson(sequence = 7), pair), keys, now
        )
        // Same sequence, same content: idempotent, allowed.
        ComponentIndex.verify(
            envelope(payloadJson(sequence = 7), pair), keys, now,
            lastAcceptedSequence = 7,
            lastAcceptedDigest = accepted.payloadDigestSha256
        )
        // Same sequence, different content: conflict.
        expectRejected("sequence-conflict") {
            ComponentIndex.verify(
                envelope(
                    payloadJson(
                        sequence = 7,
                        components = listOf(componentJson(version = "9.10"))
                    ), pair
                ), keys, now,
                lastAcceptedSequence = 7,
                lastAcceptedDigest = accepted.payloadDigestSha256
            )
        }
    }

    @Test fun `malformed json duplicate keys floats and bad hosts reject`() {
        val pair = ecKeyPair()
        val keys = listOf(trusted(pair))
        expectRejected("malformed-json") {
            ComponentIndex.verify("{\"payload\":{}} trailing", keys, now)
        }
        expectRejected("malformed-json") {
            ComponentIndex.verify(
                "{\"payload\":{\"schema\":1,\"schema\":1}," +
                    "\"signature\":{}}", keys, now
            )
        }
        expectRejected("malformed-json") {
            ComponentIndex.verify(
                "{\"payload\":{\"schema\":1.5},\"signature\":{}}",
                keys, now
            )
        }
        val evilHost = payloadJson(
            components = listOf(
                componentJson(downloadUrl = "https://example.com/dxvk.tar.gz")
            )
        )
        expectRejected("untrusted-host") {
            ComponentIndex.verify(envelope(evilHost, pair), keys, now)
        }
    }

    private fun verifiedIndex(
        components: List<String>,
        revoked: List<String> = emptyList()
    ): ComponentIndex.VerifiedIndex {
        val pair = ecKeyPair()
        return ComponentIndex.verify(
            envelope(
                payloadJson(components = components, revoked = revoked),
                pair
            ),
            listOf(trusted(pair)), now
        )
    }

    @Test fun `selection upgrades newest visible and skips revoked`() {
        val index = verifiedIndex(
            components = listOf(
                componentJson(version = "9.9", versionCode = 90900),
                componentJson(
                    version = "9.10", versionCode = 91000,
                    channel = "nightly"
                ),
                componentJson(version = "9.11", versionCode = 91100)
            ),
            revoked = listOf(
                "{\"id\":\"dxvk\",\"reason\":\"bad build\"," +
                    "\"version\":\"9.11\"}"
            )
        )
        val stable = ComponentIndex.select(
            index, "dxvk", ComponentIndex.Channel.STABLE,
            installedVersion = "2.7.1", installedVersionCode = 20701,
            androidApi = 34
        )
        assertTrue(stable is ComponentIndex.Selection.Upgrade)
        assertEquals(
            "9.9",
            (stable as ComponentIndex.Selection.Upgrade).component.version
        )
        val nightly = ComponentIndex.select(
            index, "dxvk", ComponentIndex.Channel.NIGHTLY,
            installedVersion = "2.7.1", installedVersionCode = 20701,
            androidApi = 34
        )
        assertEquals(
            "9.10",
            (nightly as ComponentIndex.Selection.Upgrade).component.version
        )
    }

    @Test fun `selection refuses downgrade and falls back to installed`() {
        val index = verifiedIndex(
            components = listOf(
                componentJson(version = "2.7.0", versionCode = 20700)
            )
        )
        val selection = ComponentIndex.select(
            index, "dxvk", ComponentIndex.Channel.STABLE,
            installedVersion = "2.7.1", installedVersionCode = 20701,
            androidApi = 34
        )
        assertTrue(selection is ComponentIndex.Selection.FallbackInstalled)
        selection as ComponentIndex.Selection.FallbackInstalled
        assertEquals("2.7.1", selection.installedVersion)
        assertTrue(selection.reason.startsWith("downgrade-refused"))

        val already = ComponentIndex.select(
            verifiedIndex(
                listOf(componentJson(version = "2.7.1", versionCode = 20701,
                    sha256 = EngineComponents.manifest
                        .first { it.id == "dxvk" && it.version == "2.7.1" }
                        .sha256!!,
                    sizeBytes = EngineComponents.manifest
                        .first { it.id == "dxvk" && it.version == "2.7.1" }
                        .sizeBytes,
                    downloadUrl = EngineComponents.manifest
                        .first { it.id == "dxvk" && it.version == "2.7.1" }
                        .downloadUrl!!))
            ),
            "dxvk", ComponentIndex.Channel.STABLE,
            installedVersion = "2.7.1", installedVersionCode = 20701,
            androidApi = 34
        )
        assertTrue(already is ComponentIndex.Selection.AlreadyInstalled)
    }

    @Test fun `pinned substitution and min api candidates are skipped`() {
        // dxvk 2.7.1 is pinned in the manifest; an index offering
        // the same version name with other bytes is poisoned.
        val index = verifiedIndex(
            components = listOf(
                componentJson(
                    version = "2.7.1", versionCode = 99999,
                    sha256 = "b".repeat(64)
                ),
                componentJson(
                    version = "9.9", versionCode = 90900, minAndroidApi = 99
                )
            )
        )
        val selection = ComponentIndex.select(
            index, "dxvk", ComponentIndex.Channel.STABLE,
            installedVersion = "2.7.1", installedVersionCode = 20701,
            androidApi = 34
        )
        assertTrue(selection is ComponentIndex.Selection.FallbackInstalled)
        val reason =
            (selection as ComponentIndex.Selection.FallbackInstalled).reason
        assertTrue(reason.contains("hash-mismatch-pinned"))
        assertTrue(reason.contains("min-android-api"))
    }

    @Test fun `driver pick follows vendor channel and dxvk cap rules`() {
        val rules = ComponentIndex.defaultDriverRules()
        val nova9 = ComponentIndex.DeviceFacts(
            gpuVendor = "qualcomm", gpuModel = "Adreno 642L",
            soc = "SM7325", manufacturer = "HUAWEI",
            deviceModel = "Nova 9", androidApi = 34,
            vulkanMajor = 1, vulkanMinor = 4
        )
        val adreno = ComponentIndex.pickDriver(
            rules, "vulkan-driver", nova9,
            ComponentIndex.Channel.STABLE, installedIds = emptySet()
        )
        assertEquals("turnip", adreno.preferredComponentId)
        assertNull(adreno.chosenComponentId) // system until installed
        assertTrue(adreno.needsInstall)
        val adrenoInstalled = ComponentIndex.pickDriver(
            rules, "vulkan-driver", nova9,
            ComponentIndex.Channel.STABLE, installedIds = setOf("turnip")
        )
        assertEquals("turnip", adrenoInstalled.chosenComponentId)
        assertFalse(adrenoInstalled.needsInstall)
        // Adreno 6xx cap beats the Vulkan 1.4 rule.
        val dxvk = ComponentIndex.pickDriver(
            rules, "dxvk", nova9, ComponentIndex.Channel.STABLE,
            installedIds = setOf("dxvk")
        )
        assertEquals("2.7.1", dxvk.preferredVersion)

        val mali = ComponentIndex.DeviceFacts(
            gpuVendor = "arm", gpuModel = "Mali-G57",
            manufacturer = "samsung", androidApi = 34,
            vulkanMajor = 1, vulkanMinor = 3
        )
        val maliStable = ComponentIndex.pickDriver(
            rules, "vulkan-driver", mali, ComponentIndex.Channel.STABLE,
            installedIds = setOf("panvk")
        )
        assertEquals("mali-vendor", maliStable.preferredComponentId)
        val maliNightly = ComponentIndex.pickDriver(
            rules, "vulkan-driver", mali, ComponentIndex.Channel.NIGHTLY,
            installedIds = setOf("panvk")
        )
        assertEquals("panvk", maliNightly.chosenComponentId)

        val unknown = ComponentIndex.pickDriver(
            rules, "vulkan-driver",
            ComponentIndex.DeviceFacts(androidApi = 34),
            ComponentIndex.Channel.STABLE, installedIds = emptySet()
        )
        assertNull(unknown.preferredComponentId)
        assertNull(unknown.chosenComponentId)
    }

    @Test fun `driver rules match api blob and unknown facts fail safe`() {
        val blobRule = ComponentIndex.DriverRule(
            id = "known-bad-blob", slot = "vulkan-driver", priority = 200,
            match = ComponentIndex.RuleMatch(
                gpuVendors = setOf("mali"),
                blobVersionPrefixes = listOf("r32p1"),
                minAndroidApi = 30, maxAndroidApi = 34
            ),
            pickComponentId = "panvk",
            fallbackComponentIds = listOf("mali-vendor", null)
        )
        val rules = listOf(blobRule) + ComponentIndex.defaultDriverRules()
        val withBlob = ComponentIndex.DeviceFacts(
            gpuVendor = "mali", androidApi = 34,
            vendorBlobVersion = "r32p1-00rel0"
        )
        assertEquals(
            "panvk",
            ComponentIndex.pickDriver(
                rules, "vulkan-driver", withBlob,
                ComponentIndex.Channel.STABLE,
                installedIds = setOf("panvk")
            ).preferredComponentId
        )
        // Blob unprobed: the specific rule must not fire.
        val noBlob = withBlob.copy(vendorBlobVersion = null)
        assertEquals(
            "mali-vendor",
            ComponentIndex.pickDriver(
                rules, "vulkan-driver", noBlob,
                ComponentIndex.Channel.STABLE,
                installedIds = setOf("panvk")
            ).preferredComponentId
        )
        // API outside the rule range: falls through too.
        val newerApi = withBlob.copy(androidApi = 35)
        assertEquals(
            "mali-vendor",
            ComponentIndex.pickDriver(
                rules, "vulkan-driver", newerApi,
                ComponentIndex.Channel.STABLE,
                installedIds = setOf("panvk")
            ).preferredComponentId
        )
    }

    // ---------------------------------------------------------------
    // A/B slots and the updater, against real fixture archives
    // ---------------------------------------------------------------

    private fun tarGz(content: String): File {
        val archive = tmp.newFile("fixture-${System.nanoTime()}.tar.gz")
        val path = "pkg/x64/d3d11.dll"
        val data = content.toByteArray()
        GZIPOutputStream(FileOutputStream(archive)).use { gz ->
            val header = ByteArray(512)
            fun put(offset: Int, text: String) {
                text.toByteArray().copyInto(header, offset)
            }
            put(0, path)
            put(100, "0000644\u0000")
            put(124, "%011o\u0000".format(data.size))
            put(136, "%011o\u0000".format(0))
            for (i in 148 until 156) header[i] = ' '.code.toByte()
            header[156] = '0'.code.toByte()
            put(257, "ustar\u0000")
            put(148, "%06o\u0000 ".format(header.sumOf { it.toInt() and 0xFF }))
            gz.write(header)
            gz.write(data)
            gz.write(ByteArray((512 - data.size % 512) % 512))
            gz.write(ByteArray(1024))
        }
        return archive
    }

    private fun entry(version: String, archive: File) =
        EngineComponents.Entry(
            id = "dxvk", name = "DXVK", version = version, license = "Zlib",
            arch = "test", gpuRoute = "test",
            availability = EngineComponents.Availability.DOWNLOADABLE,
            sourceUrl = "https://github.com/doitsujin/dxvk",
            downloadUrl =
                "https://github.com/taqniamostakbal/mudif/releases/download/x/dxvk-$version.tar.gz",
            sha256 = ComponentManager.sha256(archive),
            sizeBytes = archive.length(),
            archiveKind = EngineComponents.ArchiveKind.TAR_GZ,
            requiredFiles = listOf("x64/d3d11.dll")
        )

    private fun manager(root: File, archive: File) = ComponentManager(
        root,
        downloader = { _, dest, onBytes ->
            archive.copyTo(dest, overwrite = true)
            onBytes(dest.length())
        }
    )

    @Test fun `ab slots flip on probe success and roll back on failure`() {
        val root = tmp.newFolder("slots")
        val a1 = tarGz("v1")
        val a2 = tarGz("v2-longer")
        val a3 = tarGz("v3-even-longer")
        manager(root, a1).install(entry("1.0", a1))
        var mgr = manager(root, a2)
        assertEquals(ComponentManager.Slot.A, mgr.slotStatus("dxvk").activeSlot)
        assertEquals("1.0", mgr.slotStatus("dxvk").slotAVersion)

        val ok = mgr.installToInactiveSlot(entry("2.0", a2), versionCode = 200)
        assertTrue(ok.activated)
        assertEquals(ComponentManager.Slot.B, ok.slot)
        assertEquals("2.0", mgr.status("dxvk").activeVersion)
        assertEquals(200L, mgr.installedVersionCode("dxvk"))
        assertEquals("1.0", mgr.slotStatus("dxvk").slotAVersion)
        assertEquals("/opt/mudif-engine/dxvk/2.0", mgr.guestPath("dxvk"))

        // Probe failure: v3 lands in slot A but never goes live.
        mgr = manager(root, a3)
        val failed = mgr.installToInactiveSlot(
            entry("3.0", a3), versionCode = 300,
            probe = { _, _ ->
                ComponentManager.ProbeResult(false, "probe-failed: no Vulkan")
            }
        )
        assertFalse(failed.activated)
        assertEquals("2.0", mgr.status("dxvk").activeVersion)
        assertEquals(ComponentManager.Slot.A, mgr.slotStatus("dxvk").badSlot)
        // The bad version is not a rollback target; 1.0 still is.
        assertEquals("1.0", mgr.status("dxvk").previousVersion)
        assertEquals("1.0", mgr.rollback("dxvk"))
        assertEquals(ComponentManager.Slot.A, mgr.slotStatus("dxvk").activeSlot)
    }

    @Test fun `activate slot rolls back when live probe fails`() {
        val root = tmp.newFolder("activate")
        val a1 = tarGz("v1")
        val a2 = tarGz("v2-longer")
        manager(root, a1).install(entry("1.0", a1))
        val mgr = manager(root, a2)
        assertTrue(
            mgr.installToInactiveSlot(entry("2.0", a2), versionCode = 200)
                .activated
        )
        val stayed = mgr.activateSlot(
            entry("1.0", a1), ComponentManager.Slot.A,
            probe = { _, _ ->
                ComponentManager.ProbeResult(false, "probe-failed: crash")
            }
        )
        assertFalse(stayed)
        assertEquals("2.0", mgr.status("dxvk").activeVersion)
        assertEquals(ComponentManager.Slot.B, mgr.slotStatus("dxvk").activeSlot)
        assertEquals(ComponentManager.Slot.A, mgr.slotStatus("dxvk").badSlot)
    }

    @Test fun `updater installs signed upgrade then refuses bad indexes`() {
        val root = tmp.newFolder("updater")
        val a1 = tarGz("v1")
        val a2 = tarGz("v2-longer")
        manager(root, a1).install(entry("1.0", a1))
        val pair = ecKeyPair()
        val stateFile = File(root, "index-state.txt")
        val mgr = manager(root, a2)
        val updater = SignedComponentUpdater(
            mgr, listOf(trusted(pair)), stateFile
        )
        fun indexEnvelope(
            sequence: Long,
            version: String,
            versionCode: Long,
            archive: File,
            revoked: List<String> = emptyList(),
            signer: KeyPair = pair
        ) = envelope(
            payloadJson(
                sequence = sequence,
                components = listOf(
                    componentJson(
                        version = version, versionCode = versionCode,
                        sha256 = ComponentManager.sha256(archive),
                        sizeBytes = archive.length(),
                        downloadUrl = entry(version, archive).downloadUrl!!
                    )
                ),
                revoked = revoked
            ), signer
        )

        val upgraded = updater.update(
            indexEnvelope(1, "9.9", 90900, a2), "dxvk",
            ComponentIndex.Channel.STABLE, androidApi = 34, nowEpochSec = now
        )
        assertEquals(
            SignedComponentUpdater.Kind.INSTALLED_AND_ACTIVATED,
            upgraded.kind
        )
        assertEquals("9.9", mgr.status("dxvk").activeVersion)
        assertEquals(90900L, mgr.installedVersionCode("dxvk"))

        // Revoked newer version: fallback, 9.9 stays.
        val revoked = updater.update(
            indexEnvelope(
                2, "9.10", 91000, a2,
                revoked = listOf(
                    "{\"id\":\"dxvk\",\"reason\":\"regression\"," +
                        "\"version\":\"9.10\"}"
                )
            ), "dxvk", ComponentIndex.Channel.STABLE,
            androidApi = 34, nowEpochSec = now
        )
        assertEquals(
            SignedComponentUpdater.Kind.FALLBACK_INSTALLED, revoked.kind
        )
        assertTrue(revoked.detail.contains("revoked"))
        assertEquals("9.9", mgr.status("dxvk").activeVersion)

        // Downgrade offer: refused, 9.9 stays.
        val downgrade = updater.update(
            indexEnvelope(3, "1.0", 100, a1), "dxvk",
            ComponentIndex.Channel.STABLE, androidApi = 34, nowEpochSec = now
        )
        assertEquals(
            SignedComponentUpdater.Kind.FALLBACK_INSTALLED, downgrade.kind
        )
        assertTrue(downgrade.detail.contains("downgrade-refused"))
        assertEquals("9.9", mgr.status("dxvk").activeVersion)

        // Bad signature: fallback, state sequence does not advance.
        val forged = updater.update(
            indexEnvelope(4, "9.11", 91100, a2, signer = ecKeyPair()),
            "dxvk", ComponentIndex.Channel.STABLE,
            androidApi = 34, nowEpochSec = now
        )
        assertEquals(
            SignedComponentUpdater.Kind.FALLBACK_INSTALLED, forged.kind
        )
        assertTrue(forged.detail.startsWith("bad-signature"))
        assertEquals("9.9", mgr.status("dxvk").activeVersion)

        // Replay of an older accepted sequence: anti-rollback.
        val replay = updater.update(
            indexEnvelope(2, "9.10", 91000, a2), "dxvk",
            ComponentIndex.Channel.STABLE, androidApi = 34, nowEpochSec = now
        )
        assertEquals(
            SignedComponentUpdater.Kind.FALLBACK_INSTALLED, replay.kind
        )
        assertTrue(replay.detail.contains("sequence-rollback"))
        assertEquals("9.9", mgr.status("dxvk").activeVersion)
    }

    @Test fun `updater hash mismatch keeps installed version active`() {
        val root = tmp.newFolder("hash")
        val a1 = tarGz("v1")
        val a2 = tarGz("v2-longer")
        manager(root, a1).install(entry("1.0", a1))
        val pair = ecKeyPair()
        val mgr = manager(root, a2)
        val updater = SignedComponentUpdater(mgr, listOf(trusted(pair)))
        // Index claims a hash the downloaded bytes do not have.
        val lying = envelope(
            payloadJson(
                sequence = 1,
                components = listOf(
                    componentJson(
                        version = "9.9", versionCode = 90900,
                        sha256 = "c".repeat(64),
                        sizeBytes = a2.length(),
                        downloadUrl = entry("9.9", a2).downloadUrl!!
                    )
                )
            ), pair
        )
        val outcome = updater.update(
            lying, "dxvk", ComponentIndex.Channel.STABLE,
            androidApi = 34, nowEpochSec = now
        )
        assertEquals(
            SignedComponentUpdater.Kind.INSTALL_FAILED_FALLBACK,
            outcome.kind
        )
        assertTrue(outcome.detail.startsWith("sha256-mismatch"))
        assertEquals("1.0", mgr.status("dxvk").activeVersion)
    }
}
