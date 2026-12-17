package org.oceanlive.iccsim.core

/** A property value. [text] is how the bridge prints it after "OK ". */
sealed class Value {
    abstract val type: PType
    abstract fun text(): String

    data class I(val v: Int) : Value() {
        override val type get() = PType.INT32
        override fun text() = v.toString()
    }

    data class F(val v: Float) : Value() {
        override val type get() = PType.FLOAT
        override fun text() = v.toString()          // Java's Float.toString: 96.5, 21.0
    }

    class B(val v: ByteArray) : Value() {
        override val type get() = PType.BYTES
        override fun text() = v.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        override fun equals(other: Any?) = other is B && other.v.contentEquals(v)
        override fun hashCode() = v.contentHashCode()
        override fun toString() = "B(${text()})"
    }

    class V(val v: IntArray) : Value() {
        override val type get() = PType.INT32_VEC
        override fun text() = v.joinToString(",")
        override fun equals(other: Any?) = other is V && other.v.contentEquals(v)
        override fun hashCode() = v.contentHashCode()
        override fun toString() = "V(${text()})"
    }

    /** As a number (ints and floats; null for bytes and vectors). */
    fun number(): Double? = when (this) { is I -> v.toDouble(); is F -> v.toDouble(); else -> null }

    companion object {
        /** A plain number as a value of [type] (ints are rounded). */
        fun of(type: PType, n: Double): Value = when (type) {
            PType.FLOAT -> F(n.toFloat())
            PType.INT32 -> I(Math.round(n).toInt())
            PType.BYTES -> B(byteArrayOf(Math.round(n).toInt().toByte()))
            PType.INT32_VEC -> V(intArrayOf(Math.round(n).toInt()))
        }

        /** The zero value of [type]. */
        fun zero(type: PType): Value = when (type) {
            PType.INT32 -> I(0); PType.FLOAT -> F(0f); PType.BYTES -> B(ByteArray(0)); PType.INT32_VEC -> V(IntArray(0))
        }

        /** A JSON default (number, hex string, or array) as a value of [type]. */
        fun fromJson(type: PType, j: Any): Value = when (type) {
            PType.INT32 -> I((j as Number).toInt())
            PType.FLOAT -> F((j as Number).toFloat())
            PType.BYTES -> B(parseHex(j.toString()) ?: throw IllegalArgumentException("bad bytes default: $j"))
            PType.INT32_VEC -> {
                val a = j as? org.json.JSONArray ?: throw IllegalArgumentException("bad vector default: $j")
                V(IntArray(a.length()) { a.getInt(it) })
            }
        }

        /** Hex text ("0a1b", optional 0x) as bytes, or null when it isn't hex. */
        fun parseHex(s: String): ByteArray? {
            val t = s.trim().removePrefix("0x").removePrefix("0X")
            if (t.length % 2 != 0 || t.any { Character.digit(it, 16) < 0 }) return null
            return ByteArray(t.length / 2) { ((Character.digit(t[2 * it], 16) shl 4) or Character.digit(t[2 * it + 1], 16)).toByte() }
        }
    }
}
