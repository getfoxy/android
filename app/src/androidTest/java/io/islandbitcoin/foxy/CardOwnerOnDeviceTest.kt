package io.islandbitcoin.foxy

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CardOwner
import io.islandbitcoin.foxy.keychain.NUT13
import io.islandbitcoin.foxy.keychain.P256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A card's owner key on the phone, through the phone's own
 * JCA providers (Conscrypt), not the desk JVM's (ENG-666): the first two cases of
 * iOS's tests/fixtures/card-owner-vectors.json, which the JVM's CardOwnerTest checks
 * in full. An Android phone restored from an iPhone's words must make the same key.
 * The two keys are the file's `pub` for those cases, under the "CashuCard/owner" tag
 * (Cashu Card 2.3); the ones here before were the older "FoxyCard/" tag's.
 */
@RunWith(AndroidJUnit4::class)
class CardOwnerOnDeviceTest {
    private val g = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"

    @Test
    fun theOwnerKeyIsTheIPhonesOnThePhone() {
        val first = NUT13.seed("abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about")
        val pub = CardOwner.publicKey(first, Bytes.fromHex(g)!!)
        assertEquals(
            "042e731aa95156f8327847844644f6b34cebfef2efa236644f94d0c86cacec2ced1574943582ed668cf5ef849302f35471ef79f3ad7c36b42fd9470ce8558b9df1",
            Bytes.hex(pub),
        )
        val second = NUT13.seed("legal winner thank year wave sausage worth useful legal winner thank yellow")
        assertEquals(
            "0426318cd315846b767f7aa240a8b93ff726b98cbc50c2709d90c19593b5802070b171d771191e65c687821287476696c6d4a4563219a1961b51ec2beb61b45eb8",
            Bytes.hex(CardOwner.publicKey(second, Bytes.fromHex("02fa05ed0a3649886270bacec5ddc1a3643009a759bee996f9a6ac060c9992a82e")!!)),
        )
        // a proof made here verifies against that key, and only for what was asked
        val request = CardOwner.SignRequest(Bytes.fromHex(g)!!, CardOwner.Label.LOAD, ByteArray(16) { it.toByte() }, ByteArray(0))
        val sig = CardOwner.signature(request, first)
        val message = CardOwner.message(request.label, request.nonce, request.value)
        assertTrue(P256.verify(pub, message, sig))
        assertFalse(P256.verify(pub, message + byteArrayOf(0), sig))
    }
}
