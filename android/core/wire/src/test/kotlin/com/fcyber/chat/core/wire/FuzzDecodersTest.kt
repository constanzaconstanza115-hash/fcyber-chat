package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * Audit 25 (2026-12-28): every parser that reads bytes or text from another phone or from the relay
 * must answer "null" to garbage, never throw. A throw is a "poison" message: it is not acknowledged,
 * comes back on every connection, and is processed again and again. Random input plus random
 * mutations of valid encodings, fixed seed so a failure reproduces.
 */
class FuzzDecodersTest {
    private val rnd = Random(20261228)
    private val rounds = 4000

    private fun noThrow(name: String, input: Any, f: () -> Any?) {
        try { f() } catch (t: Throwable) {
            val shown = if (input is ByteArray) input.take(64).joinToString("") { "%02x".format(it) } else input.toString().take(200)
            fail<Unit>("$name threw ${t::class.simpleName}: ${t.message} on input $shown")
        }
    }

    private fun mutate(b: ByteArray): ByteArray {
        val out = b.copyOf()
        when (rnd.nextInt(5)) {
            0 -> if (out.isNotEmpty()) out[rnd.nextInt(out.size)] = rnd.nextInt(256).toByte()
            1 -> return out.copyOf(rnd.nextInt(out.size + 1)) // truncate
            2 -> return out + ByteArray(rnd.nextInt(1, 40)) { rnd.nextInt(256).toByte() } // trailing junk
            3 -> for (i in 0 until minOf(8, out.size)) out[rnd.nextInt(out.size)] = 0xFF.toByte() // big lengths
            else -> if (out.size > 4) { val i = rnd.nextInt(out.size - 4); for (k in 0 until 4) out[i + k] = 0 }
        }
        return out
    }

    private fun randomBytes(): ByteArray = ByteArray(rnd.nextInt(0, 600)) { rnd.nextInt(256).toByte() }

    private val byteDecoders: List<Pair<String, (ByteArray) -> Any?>> = listOf(
        "InnerWire.decodeInner" to { b -> InnerWire.decodeInner(b) },
        "GroupWire.decodeRosterRecord" to { b -> GroupWire.decodeRosterRecord(b) },
        "GroupWire.decodeLeaveRecord" to { b -> GroupWire.decodeLeaveRecord(b) },
        "FileWire.decode" to { b -> FileWire.decode(b) },
        "IntroWire.decodeIntro" to { b -> IntroWire.decodeIntro(b) },
        "CallWire.decode" to { b -> CallWire.decode(b) },
        "GroupCallWire.decode" to { b -> GroupCallWire.decode(b) },
        "BundleWire.parseBundle" to { b -> BundleWire.parseBundle(b) },
        "KeyxWire.parseEnvelope" to { b -> KeyxWire.parseEnvelope(b) },
        "KeyxWire.parseKeyRequestShape" to { b -> KeyxWire.parseKeyRequestShape(b) },
        "KeyxWire.parseKeyAnswer" to { b -> KeyxWire.parseKeyAnswer(b) },
    )

    private val textDecoders: List<Pair<String, (String) -> Any?>> = listOf(
        "QrWire.parseQr" to { s -> QrWire.parseQr(s) },
        "RelayWire.parseServerFrame" to { s -> RelayWire.parseServerFrame(s) },
        "RelayWireV2.parseServerFrame" to { s -> RelayWireV2.parseServerFrame(s) },
        "FlatJson.parseObject" to { s -> FlatJson.parseObject(s) },
    )

    private fun validSamples(): List<ByteArray> = listOf(
        FileWire.encode("informe.pdf", "application/pdf", ByteArray(300) { it.toByte() }),
        IntroWire.encode("Ana", ByteArray(32) { 7 }),
        IntroWire.encode("Luis"),
        CallWire.encode(CallWire.Kind.values().first(), ByteArray(16) { 1 }, "{\"sdp\":\"v=0\"}"),
        GroupCallWire.encode(GroupCallWire.Kind.values().first(), ByteArray(16) { 1 }, ByteArray(16) { 2 }, "{}"),
        InnerWire.encodeInner(
            InnerWire.Meta(mid = ByteArray(16) { 3 }, kind = InnerWire.Meta.Kind.TEXT, lang = InnerWire.Lang.ES, sent = 1_700_000_000_000,
                qmid = ByteArray(16) { 4 }, tl = 5, ql = 3, group = InnerWire.GroupRef(ByteArray(16) { 5 }, 2)),
            "hola!".toByteArray(), "ok?".toByteArray(),
        ),
        InnerWire.encodeInner(
            InnerWire.Meta(mid = ByteArray(16) { 6 }, kind = InnerWire.Meta.Kind.REACTION, lang = InnerWire.Lang.EN, sent = 1,
                qmid = null, tl = 20, ql = 0, group = null),
            ByteArray(16) { 9 } + "👍".toByteArray(), null,
        ),
    )

    @Test
    fun `byte parsers never throw on garbage`() {
        val samples = validSamples()
        for ((name, f) in byteDecoders) {
            repeat(rounds) {
                val input = if (rnd.nextBoolean()) randomBytes() else mutate(samples[rnd.nextInt(samples.size)])
                noThrow(name, input) { f(input) }
            }
            for (s in samples) repeat(rounds / 4) { val m = mutate(s); noThrow(name, m) { f(m) } }
        }
    }

    @Test
    fun `text parsers never throw on garbage`() {
        val seeds = listOf(
            "{\"t\":\"ok\"}", "{\"t\":\"deliver\",\"mid\":\"AAAA\",\"body\":\"AAAA\",\"age\":3}", "{\"a\":[1,2,{\"b\":null}],\"c\":-1.5e309}",
            "https://chat.fcybersecurity.com/add#v=1&a=Ana&i=AAAA&b=AAAA", "fcyberchat://add?x=1", "{\"t\":\"turn\",\"urls\":[\"turn:x\"]}",
        )
        val alphabet = "{}[]\":,\\/ 0123456789.eE+-abcdefghijklmnopqrstuvwxyz=&#?%\u0000‮😀"
        for ((name, f) in textDecoders) {
            repeat(rounds) {
                val input = if (rnd.nextBoolean()) {
                    String(CharArray(rnd.nextInt(0, 300)) { alphabet[rnd.nextInt(alphabet.length)] })
                } else {
                    val s = StringBuilder(seeds[rnd.nextInt(seeds.size)])
                    repeat(rnd.nextInt(1, 6)) {
                        val i = rnd.nextInt(s.length + 1)
                        when (rnd.nextInt(3)) {
                            0 -> s.insert(i, alphabet[rnd.nextInt(alphabet.length)])
                            1 -> if (i < s.length) s.deleteCharAt(i)
                            else -> if (i < s.length) s.setCharAt(i, alphabet[rnd.nextInt(alphabet.length)])
                        }
                    }
                    s.toString()
                }
                noThrow(name, input) { f(input) }
            }
        }
        // Deep nesting must not overflow the stack.
        val deep = "[".repeat(100_000)
        for ((name, f) in textDecoders) noThrow(name, "deep") { f("{\"a\":$deep") }
    }
}
